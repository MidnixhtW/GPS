package org.privatenav.core.nav

/**
 * Hands-free report trigger: two volume-down presses within [windowMs] (each still changes the volume), or one
 * headset-button press. The caller decides what a trigger means (a new report, or Undo while one is pending).
 */
class HandsFreeTrigger(private val nowMs: () -> Long, private val windowMs: Long = WINDOW_MS) {
    private var lastDownMs: Long? = null

    /** True when this press completes a double press. */
    fun onVolumeDown(): Boolean {
        val now = nowMs()
        val last = lastDownMs
        return if (last != null && now - last in 0..windowMs) {
            lastDownMs = null
            true
        } else {
            lastDownMs = now
            false
        }
    }

    fun onHeadsetHook(): Boolean {
        lastDownMs = null
        return true
    }

    companion object {
        const val WINDOW_MS = 600L
    }
}
