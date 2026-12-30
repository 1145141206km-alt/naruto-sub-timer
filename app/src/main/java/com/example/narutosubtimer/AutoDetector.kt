package com.example.narutosubtimer

import android.content.Context
import android.graphics.Bitmap
import android.content.Intent
import android.graphics.Point
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Display

/**
 * 用系统录屏（MediaProjection）抓画面，交给 SmokeDetector 判断敌人有没有用替身。
 * 触发后直接启动全局倒计时（TimerCore），主界面和悬浮窗都会同步显示。
 */
class AutoDetector private constructor(
    private val appCtx: Context,
    private val projection: MediaProjection
) {
    interface StopListener {
        fun onStopped()
    }

    companion object {
        private const val MAX_SIDE = 1600
        private const val MIN_FRAME_GAP_MS = 33L
        const val KEY_SENS = "sensitivity"
        const val KEY_MY_SIDE = "my_side"

        private var sInstance: AutoDetector? = null
        private var sStopListener: StopListener? = null

        var lastWhite = 0f
            private set
        var lastBlob = 0f
            private set
        var frameCount = 0L
            private set
        var lastError: String? = null
            private set
        var lastTriggerAt = 0L
            private set
        var gameTop = 0
            private set
        var gameBottom = 0
            private set
        var captureW = 0
            private set
        var captureH = 0
            private set
        var lastEnemyScore = 0
            private set
        var lastEnemyReason = ""
            private set
        var lastChakraL = 0
            private set
        var lastChakraR = 0
            private set
        var lastRedX = -1f
            private set
        var lastRedY = -1f
            private set
        var lastBlueX = -1f
            private set
        var lastBlueY = -1f
            private set
        /** 由名字 OCR 判断出的我方方位：EnemyDetector.SIDE_LEFT / SIDE_RIGHT；未识别出为 -1。 */
        var lastMySide = -1
            private set
        var lastSideDetected = false
            private set
        var lastOcrLeft = ""
            private set
        var lastOcrRight = ""
            private set
        var lastOcrRuns = 0L
            private set
        const val KEY_MY_NAME = NameSideDetector.KEY_MY_NAME

        fun setMyName(name: String) {
            NameSideDetector.setMyName(name)
        }

        /** 手动指定我方方位优先于 OCR；-1 恢复按名字自动。 */
        fun setManualSide(side: Int) {
            sInstance?.setManualSide(side)
        }


        fun setStopListener(l: StopListener?) {
            sStopListener = l
        }

        fun isRunning(): Boolean {
            val a = sInstance
            return a != null && a.active
        }

        fun setSensitivity(level: Int) {
            sInstance?.detector?.setSensitivity(level)
        }

        fun setChakraRoi(left: FloatArray?, right: FloatArray?) {
            sInstance?.enemy?.setChakraRoi(left, right)
        }

        /** 抓取当前最新一帧游戏画面（用于截图识别名字和查克拉）。 */
        fun requestScreenshot(cb: (Bitmap?) -> Unit) {
            val a = sInstance
            if (a == null || !a.active) {
                cb(null)
            } else {
                a.shotCallback = cb
            }
        }

        fun start(c: Context?, resultCode: Int, data: Intent?): Boolean {
            if (sInstance != null) return true
            if (c == null || data == null) return false
            try {
                val mpm = c.applicationContext
                    .getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
                    ?: return false
                val mp = mpm.getMediaProjection(resultCode, data) ?: return false
                val a = AutoDetector(c.applicationContext, mp)
                if (!a.begin()) {
                    try { mp.stop() } catch (_: Exception) {}
                    return false
                }
                sInstance = a
                return true
            } catch (e: Exception) {
                lastError = e.javaClass.simpleName
                return false
            }
        }

        fun stop() {
            val a = sInstance ?: return
            a.mainHandler.post {
                val cur = sInstance
                if (cur != null) cur.shutdown(true)
            }
        }
    }

    private val detector = SmokeDetector()
    private val enemy = EnemyDetector()
    private val nameSide = NameSideDetector.createIfNeeded(appCtx)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var displayManager: DisplayManager? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var reader: ImageReader? = null
    private var vd: VirtualDisplay? = null
    private var lastRotation = -1
    private var dispW = 0
    private var dispH = 0
    private var capW = 0
    private var capH = 0
    private var lastFrameAt = 0L
    private var active = false
    private var destroyed = false
    @Volatile private var shotCallback: ((Bitmap?) -> Unit)? = null
    @Volatile private var manualSide = -1

    fun setManualSide(side: Int) {
        manualSide = side
        if (side == EnemyDetector.SIDE_LEFT || side == EnemyDetector.SIDE_RIGHT) {
            enemy.setMySideFromName(side)
        } else {
            enemy.setMySide(-1)
        }
    }

    @Volatile private var pendingEventAtMs = 0L

    private val triggerRun = Runnable {
        if (TimerCore.mode() != TimerCore.RUNNING) {
            val now = SystemClock.elapsedRealtime()
            val offset = if (pendingEventAtMs > 0L) (now - pendingEventAtMs).coerceIn(0L, 1500L) else 0L
            TimerCore.start(byAuto = true, elapsedOffsetMs = offset)
            lastTriggerAt = now
        }
    }

    private val imageListener = ImageReader.OnImageAvailableListener { r ->
        var image: Image? = null
        try {
            image = r.acquireLatestImage()
        } catch (_: Exception) {
        }
        if (image == null) return@OnImageAvailableListener
        try {
            val now = SystemClock.elapsedRealtime()
            if (now - lastFrameAt < MIN_FRAME_GAP_MS) return@OnImageAvailableListener
            lastFrameAt = now
            val plane = image.planes[0]
            val buf = plane.buffer
            val w = image.width
            val h = image.height
            if (w < 32 || h < 32) return@OnImageAvailableListener
            val shotCb = shotCallback
            if (shotCb != null) {
                shotCallback = null
                try {
                    val bmp = bufferToBitmap(buf, w, h, plane.rowStride, plane.pixelStride)
                    mainHandler.post { shotCb(bmp) }
                } catch (e: Exception) {
                    mainHandler.post { shotCb(null) }
                }
            }
            val res = detector.analyze(
                buf, w, h, plane.rowStride, plane.pixelStride, now, overlayRect()
            )
            frameCount++
            lastWhite = detector.lastWhite
            lastBlob = detector.lastBlob
            gameTop = res.top
            gameBottom = res.bottom
            val nameSideResult = nameSide.feed(
                buf, w, h, plane.rowStride, plane.pixelStride,
                res.top, res.bottom, now
            )
            if (manualSide == EnemyDetector.SIDE_LEFT || manualSide == EnemyDetector.SIDE_RIGHT) {
                enemy.setMySideFromName(manualSide)
            } else if (nameSideResult >= 0) {
                enemy.setMySideFromName(nameSideResult)
            } else if (!enemy.sideDetected) {
                // 名字还没识别出来时，不要用任何颜色去猜敌我：关闭查克拉方位判定，避免误判
                enemy.setMySide(-1)
            }
            val er = enemy.analyze(
                buf, w, h, plane.rowStride, plane.pixelStride, now,
                res.top, res.bottom, res.triggered
            )
            if (er.valid) {
                lastEnemyScore = er.score
                lastEnemyReason = er.reason
                lastChakraL = er.chakraLeft
                lastChakraR = er.chakraRight
                lastRedX = er.redX
                lastRedY = er.redY
                lastBlueX = er.blueX
                lastBlueY = er.blueY
                lastMySide = if (enemy.sideDetected) enemy.mySide else -1
                lastSideDetected = enemy.sideDetected
                lastOcrLeft = NameSideDetector.lastLeftText
                lastOcrRight = NameSideDetector.lastRightText
                lastOcrRuns = NameSideDetector.ocrRuns
            }
            if (er.triggered) {
                lastTriggerAt = now
                pendingEventAtMs = er.eventAtMs
                mainHandler.post(triggerRun)
            }
        } catch (e: Exception) {
            lastError = e.javaClass.simpleName
        } finally {
            try { image.close() } catch (_: Exception) {}
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            mainHandler.post { shutdown(false) }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY || destroyed) return
            val rot = currentRotation()
            if (rot != lastRotation) {
                mainHandler.post { if (!destroyed) applyCapture() }
            }
        }
    }

    private fun begin(): Boolean {
        return try {
            TimerCore.attach(appCtx)
            captureThread = HandlerThread("naruto-capture").also { it.start() }
            captureHandler = Handler(captureThread!!.looper)
            detector.setSensitivity(prefs().getInt(KEY_SENS, SmokeDetector.SENS_MID))
            enemy.setChakraRoi(
                ChakraCounter.decode(prefs().getString(ChakraCounter.KEY_ROI_LEFT, null)),
                ChakraCounter.decode(prefs().getString(ChakraCounter.KEY_ROI_RIGHT, null))
            )
            manualSide = prefs().getInt("manual_side", -1)
            if (manualSide == EnemyDetector.SIDE_LEFT || manualSide == EnemyDetector.SIDE_RIGHT) {
                enemy.setMySideFromName(manualSide)
            }
            projection.registerCallback(projectionCallback, mainHandler)
            displayManager = appCtx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val dm = displayManager ?: return false
            lastRotation = currentRotation()
            applyCapture()
            if (vd == null || reader == null) return false
            dm.registerDisplayListener(displayListener, mainHandler)
            active = true
            true
        } catch (e: Exception) {
            lastError = e.javaClass.simpleName
            false
        }
    }

    private fun prefs() = appCtx.getSharedPreferences("sub_timer", Context.MODE_PRIVATE)

    private fun currentRotation(): Int {
        return try {
            val d = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
            d?.rotation ?: 0
        } catch (e: Exception) {
            0
        }
    }

    @Suppress("DEPRECATION")
    private fun applyCapture() {
        try {
            val d = displayManager?.getDisplay(Display.DEFAULT_DISPLAY) ?: return
            val size = Point()
            d.getRealSize(size)
            val rw = Math.max(1, size.x)
            val rh = Math.max(1, size.y)
            val longSide = Math.max(rw, rh)
            val scale = if (longSide > MAX_SIDE) MAX_SIDE.toFloat() / longSide else 1f
            val cw = (Math.max(64, Math.round(rw * scale)) and -2)
            val ch = (Math.max(64, Math.round(rh * scale)) and -2)
            dispW = rw
            dispH = rh
            capW = cw
            capH = ch
            captureW = cw
            captureH = ch
            val dpi = appCtx.resources.displayMetrics.densityDpi

            val old = reader
            val nr = ImageReader.newInstance(cw, ch, PixelFormat.RGBA_8888, 2)
            nr.setOnImageAvailableListener(imageListener, captureHandler)
            if (vd == null) {
                vd = projection.createVirtualDisplay(
                    "naruto-detect", cw, ch, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    nr.surface, null, mainHandler
                )
            } else {
                try { vd?.setSurface(null) } catch (_: Exception) {}
                if (old != null) {
                    try {
                        old.setOnImageAvailableListener(null, null)
                        old.close()
                    } catch (_: Exception) {}
                }
                vd?.resize(cw, ch, dpi)
                vd?.setSurface(nr.surface)
            }
            reader = nr
            lastRotation = currentRotation()
        } catch (e: Exception) {
            lastError = e.javaClass.simpleName
        }
    }

    /** 悬浮窗在录屏画面里的矩形（已缩放到采集分辨率）。 */
    private fun overlayRect(): IntArray? {
        val r = FloatingTimerService.overlayScreenRect() ?: return null
        val dw = dispW
        val dh = dispH
        val cw = capW
        val ch = capH
        if (dw <= 0 || dh <= 0 || cw <= 0 || ch <= 0) return null
        val sx = cw.toFloat() / dw
        val sy = ch.toFloat() / dh
        return intArrayOf(
            Math.round(r[0] * sx), Math.round(r[1] * sy),
            Math.round(r[2] * sx), Math.round(r[3] * sy)
        )
    }

    private fun bufferToBitmap(
        buf: java.nio.ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int
    ): Bitmap {
        val px = IntArray(width * height)
        for (y in 0 until height) {
            val base = y * rowStride
            val off = y * width
            for (x in 0 until width) {
                val i = base + x * pixelStride
                val r = buf.get(i).toInt() and 0xFF
                val g = buf.get(i + 1).toInt() and 0xFF
                val b = buf.get(i + 2).toInt() and 0xFF
                px[off + x] = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(px, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun shutdown(callProjectionStop: Boolean) {
        if (destroyed) return
        destroyed = true
        active = false
        try { displayManager?.unregisterDisplayListener(displayListener) } catch (_: Exception) {}
        try {
            reader?.setOnImageAvailableListener(null, null)
            reader?.close()
        } catch (_: Exception) {}
        try { vd?.release() } catch (_: Exception) {}
        if (callProjectionStop) {
            try { projection.stop() } catch (_: Exception) {}
        }
        try { captureThread?.quitSafely() } catch (_: Exception) {}
        NameSideDetector.destroy()
        if (sInstance === this) sInstance = null
        sStopListener?.onStopped()
    }
}
