package com.example.narutosubtimer

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.nio.ByteBuffer

/**
 * 用离线中文 OCR 读取游戏 HUD 顶部左右两侧的名字，
 * 根据用户输入的「我方名字」判断我方在左边还是右边。
 *
 * 不再用红蓝圈颜色判断敌我：颜色只作为瞬移/位移的辅助线索。
 */
class NameSideDetector private constructor() {

    companion object {
        const val KEY_MY_NAME = "my_name"
        private const val OCR_INTERVAL_MS = 700L

        @Volatile var lastLeftText = ""
            private set
        @Volatile var lastRightText = ""
            private set
        @Volatile var lastMySide = -1
            private set
        @Volatile var lastMatchedName = ""
            private set
        @Volatile var lastError: String? = null
            private set
        @Volatile var ocrRuns = 0L
            private set
        @Volatile var configuredName = ""
            private set

        private var sInstance: NameSideDetector? = null

        fun createIfNeeded(context: android.content.Context): NameSideDetector {
            val prefs = context.getSharedPreferences("sub_timer", android.content.Context.MODE_PRIVATE)
            val name = prefs.getString(KEY_MY_NAME, "") ?: ""
            configuredName = normalize(name)
            if (sInstance == null) sInstance = NameSideDetector().also { it.setMyName(configuredName) }
            return sInstance!!
        }

        fun setMyName(name: String) {
            configuredName = normalize(name)
            sInstance?.setMyName(configuredName)
        }

        fun reset() {
            lastLeftText = ""
            lastRightText = ""
            lastMySide = -1
            lastMatchedName = ""
            sInstance?.resetState()
        }

        fun destroy() {
            sInstance?.close()
            sInstance = null
            lastMySide = -1
        }

        fun normalize(s: String): String =
            s.trim().replace(Regex("[\\s()（）\\[\\]【】·、,，。.!！?？_\\-]"), "")
    }

    private val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    private val thread = HandlerThread("naruto-ocr").also { it.start() }
    private val handler = Handler(thread.looper)

    @Volatile private var myName = ""
    private var lastRunAt = -1_000_000_000L
    private var running = false
    private var sideCand = -1
    private var sideCandCount = 0
    private var confirmedSide = -1

    fun setMyName(name: String) {
        myName = normalize(name)
        resetState()
    }

    private fun resetState() {
        sideCand = -1
        sideCandCount = 0
        confirmedSide = -1
        lastRunAt = -1_000_000_000L
        lastMySide = -1
        lastMatchedName = ""
    }

    /**
     * 每帧调用；内部限制约 700ms 跑一次 OCR，异步执行，不阻塞抓帧线程。
     * @return 已确认的我方方位（EnemyDetector.SIDE_LEFT / SIDE_RIGHT），未确认返回 -1
     */
    fun feed(
        buf: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        gameTop: Int,
        gameBottom: Int,
        nowMs: Long
    ): Int {
        if (myName.isEmpty() || width < 64 || height < 64 || gameBottom <= gameTop) return confirmedSide
        if (running || nowMs - lastRunAt < OCR_INTERVAL_MS) return confirmedSide
        lastRunAt = nowMs
        running = true
        try {
            val pixels = cropTopBand(buf, width, height, rowStride, pixelStride, gameTop, gameBottom)
            val ow = pixels.first
            val oh = pixels.second
            val argb = pixels.third
            handler.post {
                try {
                    runOcr(argb, ow, oh)
                } catch (e: Exception) {
                    lastError = e.javaClass.simpleName
                } finally {
                    running = false
                }
            }
        } catch (e: Exception) {
            running = false
            lastError = e.javaClass.simpleName
        }
        return confirmedSide
    }

    private fun cropTopBand(
        buf: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        gameTop: Int,
        gameBottom: Int
    ): Triple<Int, Int, IntArray> {
        val bandH = gameBottom - gameTop
        val y0 = gameTop.coerceAtLeast(0)
        val y1 = (gameTop + bandH * 0.18f).toInt().coerceAtMost(height)
        val cropH = (y1 - y0).coerceAtLeast(12)
        val scale = (900f / width).coerceIn(1.0f, 2.5f)
        val ow = (width * scale).toInt()
        val oh = (cropH * scale).toInt()
        val pixels = IntArray(ow * oh)
        val stepX = width / ow.toFloat()
        val stepY = cropH / oh.toFloat()
        for (oy in 0 until oh) {
            val sy = (y0 + oy * stepY).toInt().coerceAtMost(height - 1)
            val base = sy * rowStride
            for (ox in 0 until ow) {
                val sx = (ox * stepX).toInt().coerceAtMost(width - 1)
                val i = base + sx * pixelStride
                val r = buf.get(i).toInt() and 0xFF
                val g = buf.get(i + 1).toInt() and 0xFF
                val b = buf.get(i + 2).toInt() and 0xFF
                pixels[oy * ow + ox] = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
            }
        }
        return Triple(ow, oh, pixels)
    }

    private fun runOcr(argb: IntArray, ow: Int, oh: Int) {
        val bitmap = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(argb, 0, ow, 0, 0, ow, oh)
        val image = InputImage.fromBitmap(bitmap, 0)
        recognizer.process(image)
            .addOnSuccessListener { result ->
                val sbL = StringBuilder()
                val sbR = StringBuilder()
                for (block in result.textBlocks) {
                    for (line in block.lines) {
                        val text = line.text
                        if (text.isBlank()) continue
                        val box = line.boundingBox
                        val cx: Float = if (box != null) box.centerX() else ow / 2f
                        if (cx < ow / 2f) sbL.append(text).append(' ') else sbR.append(text).append(' ')
                    }
                }
                val left = sbL.toString().trim()
                val right = sbR.toString().trim()
                lastLeftText = left
                lastRightText = right
                ocrRuns++
                val side = decideSide(left, right, myName)
                if (side >= 0) {
                    lastMatchedName = myName
                    if (side != sideCand) {
                        sideCand = side
                        sideCandCount = 1
                    } else {
                        sideCandCount++
                    }
                    if (sideCandCount >= 2) {
                        confirmedSide = side
                        lastMySide = side
                    }
                }
                bitmap.recycle()
            }
            .addOnFailureListener { e ->
                lastError = e.javaClass.simpleName
                bitmap.recycle()
            }
    }

    /** 我方名字出现在左侧文本 → SIDE_LEFT；右侧文本 → SIDE_RIGHT。 */
    private fun decideSide(left: String, right: String, myName: String): Int {
        val l = normalize(left)
        val r = normalize(right)
        val lScore = matchScore(l, myName)
        val rScore = matchScore(r, myName)
        if (lScore <= 0f && rScore <= 0f) return -1
        return if (lScore >= rScore) EnemyDetector.SIDE_LEFT else EnemyDetector.SIDE_RIGHT
    }

    private fun matchScore(haystack: String, needle: String): Float {
        if (haystack.isEmpty() || needle.isEmpty()) return 0f
        if (haystack.contains(needle)) return 1f
        if (needle.length < 2) return 0f
        var best = 0
        for (i in needle.indices) {
            for (j in i + 1..needle.length) {
                val sub = needle.substring(i, j)
                if (sub.length <= best) continue
                if (haystack.contains(sub)) best = sub.length
            }
        }
        val ratio = best.toFloat() / needle.length
        return if (ratio >= 0.7f) ratio else 0f
    }

    private fun close() {
        try { recognizer.close() } catch (_: Exception) {}
        try { thread.quitSafely() } catch (_: Exception) {}
    }
}
