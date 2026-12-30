package com.example.narutosubtimer

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * 全 App 共用的倒计时状态：主界面、悬浮窗和自动识别都读写同一份状态。
 * 自动识别到敌方替身后调用 start()，所有界面同步显示倒计时。
 */
object TimerCore {
    const val READY = 0
    const val RUNNING = 1
    const val DONE = 2

    interface Listener {
        fun onTimerChanged()
    }

    private const val PREFS = "sub_timer"
    private const val KEY_CD = "cd_seconds"
    const val DEFAULT_CD = 15
    const val MIN_CD = 5
    const val MAX_CD = 30

    private val handler = Handler(Looper.getMainLooper())
    private val listeners = ArrayList<Listener>()
    private var appCtx: Context? = null
    private var mode = READY
    private var cdSeconds = DEFAULT_CD
    private var durationMs = DEFAULT_CD * 1000L
    private var remainMs = durationMs
    private var endAt = 0L
    private var doneAt = 0L

    /** 最近一次开始计时的原因：true = 自动识别到敌方替身。 */
    var lastStartByAuto = false
        private set
    var lastStartAt = 0L
        private set

    private val ticker = object : Runnable {
        override fun run() {
            if (mode != RUNNING) return
            val left = endAt - SystemClock.elapsedRealtime()
            if (left <= 0L) {
                finish()
                return
            }
            remainMs = left
            notifyListeners()
            handler.postDelayed(this, 50L)
        }
    }

    fun attach(c: Context) {
        if (appCtx == null) {
            appCtx = c.applicationContext
            refreshSettings()
        }
    }

    fun prefs(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun addListener(l: Listener) {
        if (!listeners.contains(l)) listeners.add(l)
        l.onTimerChanged()
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    fun refreshSettings() {
        val ctx = appCtx ?: return
        val v = prefs(ctx).getInt(KEY_CD, DEFAULT_CD).coerceIn(MIN_CD, MAX_CD)
        cdSeconds = v
        if (mode != RUNNING) {
            durationMs = v * 1000L
            remainMs = durationMs
            notifyListeners()
        }
    }

    fun mode(): Int = mode

    fun cdSeconds(): Int = cdSeconds

    fun durationMs(): Long = durationMs

    fun remainMs(): Long {
        if (mode == RUNNING) {
            val left = endAt - SystemClock.elapsedRealtime()
            return if (left > 0L) left else 0L
        }
        return remainMs
    }

    fun doneAt(): Long = doneAt

    fun start(byAuto: Boolean = false, elapsedOffsetMs: Long = 0L) {
        val ctx = appCtx ?: return
        cdSeconds = prefs(ctx).getInt(KEY_CD, DEFAULT_CD).coerceIn(MIN_CD, MAX_CD)
        durationMs = cdSeconds * 1000L
        val now = SystemClock.elapsedRealtime()
        val offset = elapsedOffsetMs.coerceIn(0L, (durationMs - 100L).coerceAtLeast(0L))
        remainMs = durationMs - offset
        endAt = now + durationMs - offset
        mode = RUNNING
        doneAt = 0L
        lastStartByAuto = byAuto
        lastStartAt = now - offset
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        notifyListeners()
    }

    fun cancel() {
        val ctx = appCtx ?: return
        handler.removeCallbacks(ticker)
        mode = READY
        cdSeconds = prefs(ctx).getInt(KEY_CD, DEFAULT_CD).coerceIn(MIN_CD, MAX_CD)
        durationMs = cdSeconds * 1000L
        remainMs = durationMs
        doneAt = 0L
        notifyListeners()
    }

    private fun finish() {
        handler.removeCallbacks(ticker)
        mode = DONE
        remainMs = 0L
        doneAt = SystemClock.elapsedRealtime()
        notifyListeners()
    }

    private fun notifyListeners() {
        // 用快照遍历，避免监听器在回调中增删自己导致 ConcurrentModificationException
        val snapshot = listeners.toTypedArray()
        for (l in snapshot) {
            l.onTimerChanged()
        }
    }
}
