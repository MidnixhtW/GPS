package org.privatenav.app

import android.view.KeyEvent
import org.privatenav.core.nav.HandsFreeTrigger

/**
 * Turns key presses into hands-free report triggers while the driving screen is shown ([handler] non-null).
 * Volume keys are never consumed, so both presses of a double press still change the volume. The headset button
 * is consumed when it triggers, so it doesn't also play or pause music.
 */
class HandsFreeKeys(private val trigger: HandsFreeTrigger, private val handler: () -> (() -> Unit)?) {
    /** Returns true when the key was handled here and must not reach the system. */
    fun onKeyDown(keyCode: Int, repeatCount: Int): Boolean {
        if (repeatCount > 0) return false
        val h = handler() ?: return false
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (trigger.onVolumeDown()) h()
                false
            }
            KeyEvent.KEYCODE_HEADSETHOOK -> {
                if (trigger.onHeadsetHook()) h()
                true
            }
            else -> false
        }
    }
}
