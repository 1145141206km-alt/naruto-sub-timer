package com.example.narutosubtimer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import java.util.Locale
import kotlin.math.abs

/**
 * 前台服务：在游戏画面上显示一个可拖动的横向替身倒计时条。
 * 单击开始/停止计时，长按复位。大小和颜色可在主界面调整，立即生效。
 * 状态来自 TimerCore，自动识别触发时也会同步倒计时。
 */
class FloatingTimerService : Service(), TimerCore.Listener {

    companion object {
        const val ACTION_STOP = "com.example.narutosubtimer.STOP"
        const val ACTION_RELOAD = "com.example.narutosubtimer.RELOAD"
        const val KEY_CD = "cd_seconds"
        const val KEY_X = "overlay_x"
        const val KEY_Y = "overlay_y"
        const val KEY_SIZE = "overlay_size_dp"
        const val KEY_COLOR = "overlay_color"
        const val DEFAULT_SIZE = 88
        const val MIN_SIZE = 56
        const val MAX_SIZE = 150
        const val DEFAULT_COLOR = 0xFF8FB8FF.toInt()
        const val DEFAULT_CD = TimerCore.DEFAULT_CD
        const val MIN_CD = TimerCore.MIN_CD
        const val MAX_CD = TimerCore.MAX_CD
        private const val CHANNEL_ID = "sub_timer_overlay"
        private const val NOTI_ID = 1001

        @Volatile
        var isRunning = false
            private set

        private var overlayRect: IntArray? = null

        /** 悬浮窗在屏幕上的矩形，供自动识别排除这块区域。 */
        fun overlayScreenRect(): IntArray? = overlayRect?.clone()

        /** 从任何界面通知正在运行的悬浮窗重新读取大小/颜色。 */
        fun reloadStyle(context: Context) {
            if (!isRunning) return
            try {
                context.startService(
                    Intent(context, FloatingTimerService::class.java).setAction(ACTION_RELOAD)
                )
            } catch (_: Exception) {
            }
        }

        private val C_TEXT = 0xFFF4F7FB.toInt()
        private val C_GOOD = 0xFF35D6A4.toInt()
    }

    private lateinit var windowManager: WindowManager
    private lateinit var overlay: TextView
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var prefs: android.content.SharedPreferences

    private var sizeDp = DEFAULT_SIZE
    private var color = DEFAULT_COLOR

    private val handler = Handler(Looper.getMainLooper())
    private var downX = 0f
    private var downY = 0f
    private var startX = 0
    private var startY = 0
    private var moved = false
    private var longPressed = false

    private val longPressRunnable = Runnable {
        longPressed = true
        TimerCore.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        prefs = getSharedPreferences("sub_timer", Context.MODE_PRIVATE)
        TimerCore.attach(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createChannel()
        startForeground(NOTI_ID, buildNotification())
        loadStyle()
        showOverlay()
        TimerCore.addListener(this)
    }

    private fun loadStyle() {
        sizeDp = prefs.getInt(KEY_SIZE, DEFAULT_SIZE).coerceIn(MIN_SIZE, MAX_SIZE)
        color = prefs.getInt(KEY_COLOR, DEFAULT_COLOR)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "悬浮计时",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "替身倒计时悬浮窗运行提示"
                    setShowBadge(false)
                    enableVibration(false)
                    setSound(null, null)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pi = PendingIntent.getActivity(this, 1, openIntent, flags)
        val stopIntent = Intent(this, FloatingTimerService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(this, 2, stopIntent, flags)

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setPriority(Notification.PRIORITY_LOW)
        }
        @Suppress("DEPRECATION")
        return builder
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("大肥鱼替身计时")
            .setContentText("大肥鱼帮你盯着敌方替身倒计时")
            .setOngoing(true)
            .setContentIntent(pi)
            .addAction(0, "关闭悬浮窗", stopPi)
            .build()
    }

    private fun makeBackground(): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(18).toFloat()
            setColor(color)
        }

    private fun textColorFor(bg: Int): Int {
        val lum = Color.red(bg) * 0.299 + Color.green(bg) * 0.587 + Color.blue(bg) * 0.114
        return if (lum > 165.0) 0xFF101418.toInt() else 0xFFFFFFFF.toInt()
    }

    private fun showOverlay() {
        overlay = TextView(this).apply {
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            background = makeBackground()
            includeFontPadding = false
            setSingleLine(true)
            setPadding(dp(8), 0, dp(8), 0)
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.whale_girl_overlay, 0, 0, 0)
            compoundDrawablePadding = dp(4)
            setOnTouchListener { _, event -> handleTouch(event) }
        }

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        params = WindowManager.LayoutParams(
            dp(widthDp()),
            dp(sizeDp),
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt(KEY_X, 24)
            y = prefs.getInt(KEY_Y, 260)
        }

        try {
            windowManager.addView(overlay, params)
            updateOverlayRect()
            applyOverlayStyle()
        } catch (e: Exception) {
            stopSelf()
        }
    }

    private fun widthDp(): Int {
        val screenDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val maxWidth = (screenDp - 16f).toInt().coerceAtLeast(96)
        return (sizeDp * 2.3f).toInt().coerceAtLeast(120).coerceAtMost(maxWidth)
    }

    private fun updateOverlayRect() {
        val w = dp(widthDp())
        val h = dp(sizeDp)
        overlayRect = intArrayOf(params.x, params.y, params.x + w, params.y + h)
    }

    private fun updateOverlaySize() {
        params.width = dp(widthDp())
        params.height = dp(sizeDp)
        try {
            windowManager.updateViewLayout(overlay, params)
        } catch (_: Exception) {
        }
        updateOverlayRect()
    }

    private fun applyOverlayStyle() {
        if (!::overlay.isInitialized) return
        overlay.background = makeBackground()
        onTimerChanged()
    }

    private fun handleTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                startX = params.x
                startY = params.y
                moved = false
                longPressed = false
                handler.postDelayed(longPressRunnable, 600L)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (!moved && (abs(dx) > 8f || abs(dy) > 8f)) {
                    moved = true
                    handler.removeCallbacks(longPressRunnable)
                }
                if (moved) {
                    params.x = (startX + dx).toInt().coerceAtLeast(0)
                    params.y = (startY + dy).toInt().coerceAtLeast(0)
                    try {
                        windowManager.updateViewLayout(overlay, params)
                    } catch (_: Exception) {
                    }
                    updateOverlayRect()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPressRunnable)
                if (moved) {
                    prefs.edit()
                        .putInt(KEY_X, params.x)
                        .putInt(KEY_Y, params.y)
                        .apply()
                } else if (!longPressed) {
                    toggleTimer()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressRunnable)
                if (moved) {
                    prefs.edit()
                        .putInt(KEY_X, params.x)
                        .putInt(KEY_Y, params.y)
                        .apply()
                }
                return true
            }
            else -> return false
        }
    }

    private fun toggleTimer() {
        if (TimerCore.mode() == TimerCore.RUNNING) {
            TimerCore.cancel()
        } else {
            TimerCore.start(byAuto = false)
        }
    }

    override fun onTimerChanged() {
        handler.post {
            if (!::overlay.isInitialized) return@post
            overlay.setTextColor(textColorFor(color))
            // 正常字体大小：默认约 16sp，随悬浮条大小轻微变化
            overlay.textSize = (sizeDp * 0.19f).coerceIn(13f, 24f)
            when (TimerCore.mode()) {
                TimerCore.RUNNING -> {
                    val left = TimerCore.remainMs()
                    overlay.text = String.format(Locale.US, "%.1f 秒", left / 1000.0)
                }
                TimerCore.DONE -> {
                    overlay.text = "好了"
                }
                else -> {
                    overlay.text = String.format(Locale.US, "%.0f 秒", TimerCore.cdSeconds().toDouble())
                }
            }
        }
    }

    private fun dp(v: Int): Int =
        (v * resources.displayMetrics.density + 0.5f).toInt()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RELOAD -> {
                loadStyle()
                updateOverlaySize()
                applyOverlayStyle()
                return START_STICKY
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        TimerCore.removeListener(this)
        handler.removeCallbacksAndMessages(null)
        overlayRect = null
        try {
            if (::overlay.isInitialized) {
                windowManager.removeView(overlay)
            }
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

}
