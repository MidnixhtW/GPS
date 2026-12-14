package org.privatenav.core.nav

import org.privatenav.core.settings.Units
import kotlin.math.roundToInt

enum class OverspeedMode { OFF, VISUAL, VISUAL_AND_TONE }

data class OverspeedState(val over: Boolean, val playTone: Boolean)

/**
 * Speed alert: over = more than 5 mph (8 km/h) above the posted limit for ≥ 3 s. The tone plays once per
 * episode; an episode ends after 10 s at or below limit + margin. No limit sign means no alert (never a guess).
 */
class OverspeedMonitor(private val units: () -> Units, private val mode: () -> OverspeedMode) {
    private var overSinceMs: Long? = null
    private var belowSinceMs: Long? = null
    private var inEpisode = false
    private var toneDone = false

    fun update(speedKmh: Double?, limitKmh: Double?, nowMs: Long): OverspeedState {
        val m = mode()
        if (m == OverspeedMode.OFF) {
            reset()
            return OverspeedState(false, false)
        }
        val margin = if (units() == Units.MILES) MARGIN_MILES_KMH else MARGIN_KM_KMH
        val isOver = speedKmh != null && limitKmh != null && speedKmh > limitKmh + margin
        if (isOver) {
            belowSinceMs = null
            val since = overSinceMs ?: nowMs.also { overSinceMs = it }
            if (nowMs - since >= SUSTAIN_MS) {
                inEpisode = true
                val tone = m == OverspeedMode.VISUAL_AND_TONE && !toneDone
                if (tone) toneDone = true
                return OverspeedState(true, tone)
            }
            return OverspeedState(false, false)
        }
        overSinceMs = null
        if (inEpisode) {
            val below = belowSinceMs ?: nowMs.also { belowSinceMs = it }
            if (nowMs - below >= EPISODE_END_MS) {
                inEpisode = false
                toneDone = false
                belowSinceMs = null
            }
        }
        return OverspeedState(false, false)
    }

    fun reset() {
        overSinceMs = null
        belowSinceMs = null
        inEpisode = false
        toneDone = false
    }

    companion object {
        const val MARGIN_MILES_KMH = 8.05
        const val MARGIN_KM_KMH = 8.0
        const val SUSTAIN_MS = 3_000L
        const val EPISODE_END_MS = 10_000L
    }
}

/** Speed for display, rounded, in mph or km/h. */
fun displaySpeed(kmh: Double, units: Units): Int =
    if (units == Units.MILES) (kmh / 1.609344).roundToInt() else kmh.roundToInt()
