package com.example.narutosubtimer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * 前台服务：只负责自动识别敌方替身（系统录屏）。
 * 单独一个服务，避免安卓 14 上「没有录屏授权却声明了 mediaProjection 类型」导致崩溃。
 */
class AutoDetectService : Service() {

    companion object {
        const val ACTION_AUTO_START = "com.example.narutosubtimer.AUTO_START"
        const val ACTION_AUTO_STOP = "com.example.narutosubtimer.AUTO_STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "sub_timer_auto"
        private const val NOTI_ID = 1002
        const val KEY_AUTO = "auto_on"
        const val KEY_SENS = "sensitivity"

        @Volatile
        var isRunning = false
            private set
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        TimerCore.attach(this)
        isRunning = true
        createChannel()
        AutoDetector.setStopListener(object : AutoDetector.StopListener {
            override fun onStopped() {
                isRunning = false
                prefs().edit().putBoolean(KEY_AUTO, false).apply()
                try { stopForeground(true) } catch (_: Exception) {}
                stopSelf()
            }
        })
    }

    private fun prefs() = TimerCore.prefs(this)

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "自动识别",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "替身倒计时自动识别的运行提示"
                    setShowBadge(false)
                    enableVibration(false)
                    setSound(null, null)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun buildNotification(): Notification {
        val open = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openPi = PendingIntent.getActivity(this, 3, open, flags)
        val stop = Intent(this, AutoDetectService::class.java).apply {
            action = ACTION_AUTO_STOP
        }
        val stopPi = PendingIntent.getService(this, 4, stop, flags)

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setPriority(Notification.PRIORITY_LOW)
        }
        val text = if (AutoDetector.isRunning()) {
            "正在看画面，敌人用替身会自动计时"
        } else {
            "自动识别未在运行"
        }
        @Suppress("DEPRECATION")
        return builder
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("替身计时 · 自动识别")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openPi)
            .addAction(0, "关闭", stopPi)
            .build()
    }

    private fun enterForeground() {
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTI_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTI_ID, n)
        }
    }

    private fun updateNotification() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTI_ID, buildNotification())
        } catch (_: Exception) {
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (ACTION_AUTO_STOP == action) {
            stopAll()
            return START_NOT_STICKY
        }
        if (ACTION_AUTO_START == action) {
            enterForeground()
            prefs().edit().putBoolean(KEY_AUTO, true).apply()
            val code = intent?.getIntExtra(EXTRA_RESULT_CODE, -1) ?: -1
            val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent?.getParcelableExtra(EXTRA_RESULT_DATA)
            }
            AutoDetector.setSensitivity(prefs().getInt(KEY_SENS, SmokeDetector.SENS_MID))
            if (!AutoDetector.start(this, code, data)) {
                prefs().edit().putBoolean(KEY_AUTO, false).apply()
                isRunning = false
                try { stopForeground(true) } catch (_: Exception) {}
                stopSelf()
            } else {
                updateNotification()
            }
            return START_STICKY
        }
        // 系统重建服务（intent == null）时没有录屏授权，直接退出
        if (!AutoDetector.isRunning()) {
            prefs().edit().putBoolean(KEY_AUTO, false).apply()
            isRunning = false
            try { stopForeground(true) } catch (_: Exception) {}
            stopSelf()
            return START_NOT_STICKY
        }
        enterForeground()
        return START_STICKY
    }

    private fun stopAll() {
        prefs().edit().putBoolean(KEY_AUTO, false).apply()
        AutoDetector.stop()
        isRunning = false
        try { stopForeground(true) } catch (_: Exception) {}
        stopSelf()
    }

    override fun onDestroy() {
        AutoDetector.setStopListener(null)
        AutoDetector.stop()
        isRunning = false
        super.onDestroy()
    }
}
