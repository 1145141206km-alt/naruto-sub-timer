package com.example.narutosubtimer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import java.util.Locale
import kotlin.math.abs

/**
 * 前台服务：在游戏画面上显示一个可拖动的替身倒计时悬浮球。
 * 单击悬浮球开始/停止计时，长按复位。状态来自 TimerCore，自动识别触发时也会同步倒计时。
 */
class FloatingTimerService : Service(), TimerCore.Listener {

    companion object {
        const val ACTION_STOP = "com.example.narutosubtimer.STOP"
        const val KEY_CD = "cd_seconds"
        const val KEY_X = "overlay_x"
        const val KEY_Y = "overlay_y"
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

        private val C_ACCENT = 0xFFFF7A1A.toInt()
        private val C_TEXT = 0xFFF4F7FB.toInt()
        private val C_GOOD = 0xFF35D6A4.toInt()
        private val C_DANGER = 0xFFFF5A52.toInt()
    }

    private lateinit var windowManager: WindowManager
    private lateinit var overlay: TextView
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var prefs: android.content.SharedPreferences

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
        showOverlay()
        TimerCore.addListener(this)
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
            .setContentTitle("替身计时")
            .setContentText("游戏内显示替身倒计时")
            .setOngoing(true)
            .setContentIntent(pi)
            .addAction(0, "关闭悬浮窗", stopPi)
            .build()
    }

    private fun showOverlay() {
        overlay = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 26f
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xF2161D28.toInt())
                setStroke(dp(3), C_ACCENT)
            }
            setOnTouchListener { _, event -> handleTouch(event) }
        }

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        params = WindowManager.LayoutParams(
            dp(88),
            dp(88),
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
            onTimerChanged()
        } catch (e: Exception) {
            stopSelf()
        }
    }

    private fun updateOverlayRect() {
        val size = dp(88)
        overlayRect = intArrayOf(params.x, params.y, params.x + size, params.y + size)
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
            when (TimerCore.mode()) {
                TimerCore.RUNNING -> {
                    val left = TimerCore.remainMs()
                    overlay.text = String.format(Locale.US, "%.1f\n秒", left / 1000.0)
                    overlay.textSize = 24f
                    overlay.setTextColor(if (left <= 3000L) C_DANGER else C_TEXT)
                }
                TimerCore.DONE -> {
                    overlay.text = "好了"
                    overlay.textSize = 24f
                    overlay.setTextColor(C_GOOD)
                }
                else -> {
                    overlay.text = String.format(Locale.US, "%.0f\n秒", TimerCore.cdSeconds().toDouble())
                    overlay.textSize = 24f
                    overlay.setTextColor(C_ACCENT)
                }
            }
        }
    }

    private fun dp(v: Int): Int =
        (v * resources.displayMetrics.density + 0.5f).toInt()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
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
