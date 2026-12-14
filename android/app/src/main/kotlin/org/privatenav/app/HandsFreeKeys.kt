package org.privatenav.app

import android.view.KeyEvent
import org.privatenav.core.nav.HandsFreeTrigger

/** What hands-free presses act on: the driving screen's report flow. */
interface HandsFreeTarget {
    /** A hands-free or shortcut report is waiting out its 5 s Undo window. */
    fun pending(): Boolean

    /** Cancels the pending report; true when there was one to cancel. */
    fun cancel(): Boolean

    /** Starts a report; true when one was started (false on the arrival card, with no fix, or outside the area). */
    fun start(fromShortcut: Boolean): Boolean
}

/** The shortcut toggles: a tap while a report is pending cancels it, otherwise it reports a hazard. */
fun HandsFreeTarget.shortcut(): Boolean = if (pending()) cancel() else start(fromShortcut = true)

/**
 * Turns key presses into hands-free reports while the driving screen is shown and the setting is on ([target]
 * non-null).
 * - An isolated double press of volume-down starts a report once the quiet gap after it has passed ([schedule]).
 * - While a report is pending, any single press of volume-down, volume-up or the headset button cancels it, which is what
 *   "Press again to cancel" says.
 * - Volume keys are never consumed, so the volume always changes. The headset button is consumed only when it
 *   started or canceled something, so otherwise play/pause still works.
 */
class HandsFreeKeys(
    private val trigger: HandsFreeTrigger,
    private val target: () -> HandsFreeTarget?,
    private val schedule: (delayMs: Long, run: () -> Unit) -> Unit,
) {
    /** Returns true when the key was handled here and must not reach the system. */
    fun onKeyDown(keyCode: Int, repeatCount: Int): Boolean {
        if (repeatCount > 0) return false
        val t = target() ?: return false
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_UP -> {
                if (t.pending()) {
                    t.cancel()
                    trigger.onCancelPress()
                } else {
                    trigger.onVolumePress(down = keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)?.let { delay ->
                        schedule(delay) {
                            val now = target()
                            if (now != null && !now.pending() && trigger.confirm()) now.start(fromShortcut = false)
                        }
                    }
                }
                false
            }
            KeyEvent.KEYCODE_HEADSETHOOK -> {
                trigger.onCancelPress()
                if (t.pending()) t.cancel() else t.start(fromShortcut = false)
            }
            else -> false
        }
    }
}
