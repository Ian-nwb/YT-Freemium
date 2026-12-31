package com.freetube.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.time.LocalDate

/** Counts time spent watching Shorts per day and reports when the daily limit is used up. */
class ShortsLimit(
    context: Context,
    private val isWatching: () -> Boolean,
    private val onReached: () -> Unit
) {
    private val prefs = context.getSharedPreferences("freetube_shorts", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            if (isWatching()) {
                usedSeconds += TICK_S
                if (isUsedUp) onReached()
            }
            handler.postDelayed(this, TICK_S * 1000L)
        }
    }

    /** 0 means no limit. */
    var minutes: Int
        get() = prefs.getInt("minutes", 0)
        set(value) = prefs.edit().putInt("minutes", value).putInt("extra", 0).apply()

    private var usedSeconds: Int
        get() {
            startNewDayIfNeeded()
            return prefs.getInt("used", 0)
        }
        set(value) = prefs.edit().putInt("used", value).apply()

    val isUsedUp: Boolean
        get() {
            val used = usedSeconds
            return minutes > 0 && used >= (minutes + prefs.getInt("extra", 0)) * 60
        }

    fun start() {
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, TICK_S * 1000L)
    }

    fun stop() = handler.removeCallbacks(tick)

    /** Counts from now, so it always gives the full extra time. */
    fun addFiveMinutes() {
        val used = usedSeconds
        prefs.edit().putInt("extra", (used + 59) / 60 + 5 - minutes).apply()
    }

    private fun startNewDayIfNeeded() {
        val today = LocalDate.now().toString()
        if (prefs.getString("day", null) != today) {
            prefs.edit().putString("day", today).putInt("used", 0).putInt("extra", 0).apply()
        }
    }

    private companion object {
        const val TICK_S = 5
    }
}
