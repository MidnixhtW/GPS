package org.privatenav.core.nav

/**
 * Hands-free report gesture on the volume keys: an isolated double press of volume-down. That is two presses
 * within [windowMs], no volume press in the [quietBeforeMs] before the first, and none in the [quietAfterMs] after
 * the second. Tapping volume-down several times to turn music down therefore never reports. Every press still
 * changes the volume; this class only watches.
 *
 * A press that cancels a pending report ([onCancelPress]) counts for the quiet periods, but can't start a pair.
 */
class HandsFreeTrigger(
    private val nowMs: () -> Long,
    private val windowMs: Long = WINDOW_MS,
    private val quietBeforeMs: Long = QUIET_BEFORE_MS,
    private val quietAfterMs: Long = QUIET_AFTER_MS,
) {
    private class Press(val atMs: Long, val pairable: Boolean)

    private var last: Press? = null
    private var beforeLast: Press? = null
    private var candidateMs: Long? = null

    /**
     * Records a volume press. When it completes a possible double press, returns the delay after which [confirm]
     * says whether the double stayed isolated; otherwise null.
     */
    fun onVolumePress(down: Boolean): Long? {
        val now = nowMs()
        val first = last
        val before = beforeLast
        push(Press(now, pairable = down))
        candidateMs = null
        if (!down || first == null || !first.pairable || now - first.atMs !in 0..windowMs) return null
        if (before != null && first.atMs - before.atMs <= quietBeforeMs) return null
        candidateMs = now
        return quietAfterMs
    }

    /** Records a press used to cancel a pending report. */
    fun onCancelPress() {
        push(Press(nowMs(), pairable = false))
        candidateMs = null
    }

    /** True once, when the last double press is still the last volume press [quietAfterMs] later. */
    fun confirm(): Boolean {
        val c = candidateMs ?: return false
        if (nowMs() - c < quietAfterMs || last?.atMs != c) return false
        candidateMs = null
        return true
    }

    private fun push(p: Press) {
        beforeLast = last
        last = p
    }

    companion object {
        const val WINDOW_MS = 600L
        const val QUIET_BEFORE_MS = 1_000L
        const val QUIET_AFTER_MS = 600L
    }
}
