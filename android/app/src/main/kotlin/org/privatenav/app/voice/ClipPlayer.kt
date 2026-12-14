package org.privatenav.app.voice

import kotlinx.coroutines.flow.StateFlow

/** Plays a phrase: clip ids back to back. */
fun interface ClipPlayer {
    fun play(clips: List<String>)
}

interface ControllableClipPlayer : ClipPlayer {
    /** A tone or prompt that must not cut off a turn instruction (overspeed, report sent, prompts). */
    fun playAlert(clips: List<String>) = play(clips)
    fun stop()
    val muted: StateFlow<Boolean>
    fun setMuted(m: Boolean)
}

/** Raw audio out: plays one phrase, replacing any phrase playing, and calls [onDone] only if it plays to the end. */
interface PhraseOutput {
    fun play(clips: List<String>, onDone: () -> Unit)
    fun stop()
}
