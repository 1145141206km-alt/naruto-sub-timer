package com.example.narutosubtimer

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var timeText: TextView
    private lateinit var statusText: TextView
    private lateinit var startButton: Button
    private lateinit var overlayButton: Button
    private lateinit var prefs: SharedPreferences

    private val handler = Handler(Looper.getMainLooper())
    private var endAt = 0L
    private var running = false

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            val left = endAt - SystemClock.elapsedRealtime()
            if (left <= 0L) {
                running = false
                timeText.text = String.format(Locale.US, "%.1f", 0.0)
                statusText.text = "替身已就绪"
                startButton.text = "开始"
                return
            }
            timeText.text = String.format(Locale.US, "%.1f", left / 1000.0)
            handler.postDelayed(this, 50L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("sub_timer", MODE_PRIVATE)
        buildUi()
        requestNotificationPermissionIfNeeded()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(C_BG)
            setPadding(dp(20), dp(48), dp(20), dp(24))
        }

        val title = TextView(this).apply {
            text = "火影替身计时"
            setTextColor(C_TEXT)
            textSize = 24f
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        root.addView(title)

        timeText = TextView(this).apply {
            text = String.format(Locale.US, "%.1f", cdSeconds().toDouble())
            setTextColor(C_ACCENT)
            textSize = 72f
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        root.addView(timeText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(28) })

        statusText = TextView(this).apply {
            text = "替身可用"
            setTextColor(C_MUTED)
            textSize = 16f
            gravity = Gravity.CENTER
        }
        root.addView(statusText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        startButton = Button(this).apply {
            text = "开始"
            setTextColor(Color.WHITE)
            textSize = 18f
            background = roundedBackground(C_ACCENT, 14f)
            setOnClickListener { toggleTimer() }
        }
        root.addView(startButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(56)
        ).apply { topMargin = dp(36) })

        overlayButton = Button(this).apply {
            text = "开启悬浮窗"
            setTextColor(C_TEXT)
            textSize = 18f
            background = roundedBackground(C_CARD, 14f)
            setOnClickListener { toggleOverlay() }
        }
        root.addView(overlayButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(56)
        ).apply { topMargin = dp(12) })

        setContentView(root)
    }

    private fun toggleTimer() {
        if (running) {
            running = false
            handler.removeCallbacks(ticker)
            endAt = 0L
            timeText.text = String.format(Locale.US, "%.1f", cdSeconds().toDouble())
            statusText.text = "已取消"
            startButton.text = "开始"
            return
        }
        running = true
        endAt = SystemClock.elapsedRealtime() + cdSeconds() * 1000L
        statusText.text = "替身冷却中"
        startButton.text = "停止"
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    private fun toggleOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先允许悬浮窗权限", Toast.LENGTH_SHORT).show()
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
            return
        }
        val intent = Intent(this, FloatingTimerService::class.java)
        if (FloatingTimerService.isRunning) {
            stopService(intent)
            overlayButton.text = "开启悬浮窗"
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            overlayButton.text = "关闭悬浮窗"
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    private fun cdSeconds(): Int =
        prefs.getInt(FloatingTimerService.KEY_CD, FloatingTimerService.DEFAULT_CD)
            .coerceIn(FloatingTimerService.MIN_CD, FloatingTimerService.MAX_CD)

    private fun roundedBackground(color: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusDp * resources.displayMetrics.density
        }

    private fun dp(v: Int): Int =
        (v * resources.displayMetrics.density + 0.5f).toInt()

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        private val C_BG = 0xFF0B0F15.toInt()
        private val C_CARD = 0xFF1A2230.toInt()
        private val C_ACCENT = 0xFFFF7A1A.toInt()
        private val C_TEXT = 0xFFF4F7FB.toInt()
        private val C_MUTED = 0xFF8B97AA.toInt()
    }
}
