package org.privatenav.app.voice

import kotlinx.coroutines.flow.StateFlow

/** Plays a phrase: clip ids back to back. */
fun interface ClipPlayer {
    fun play(clips: List<String>)
}

interface ControllableClipPlayer : ClipPlayer {
    fun stop()
    val muted: StateFlow<Boolean>
    fun setMuted(m: Boolean)
}
