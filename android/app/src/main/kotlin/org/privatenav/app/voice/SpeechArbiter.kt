package org.privatenav.app.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The one voice of the app. Turn instructions are the core safety function, so they have priority (audit R6):
 * - an instruction plays at once, cutting short an alert or an older instruction;
 * - an alert (overspeed, report tone, prompts) plays at once only when no instruction is playing; otherwise
 *   it waits and plays right after the instruction ends. Only the latest waiting alert is kept.
 * Mute and stop drop anything waiting.
 */
class SpeechArbiter(private val out: PhraseOutput) : ControllableClipPlayer {
    private val _muted = MutableStateFlow(false)
    override val muted: StateFlow<Boolean> = _muted.asStateFlow()

    private var instructionPlaying = false
    private var waitingAlert: List<String>? = null
    private var token = 0

    @Synchronized override fun play(clips: List<String>) {
        if (_muted.value || clips.isEmpty()) return
        instructionPlaying = true
        start(clips, instruction = true)
    }

    @Synchronized override fun playAlert(clips: List<String>) {
        if (_muted.value || clips.isEmpty()) return
        if (instructionPlaying) {
            waitingAlert = clips
        } else {
            start(clips, instruction = false)
        }
    }

    @Synchronized override fun stop() {
        token++
        instructionPlaying = false
        waitingAlert = null
        out.stop()
    }

    override fun setMuted(m: Boolean) {
        _muted.value = m
        if (m) stop()
    }

    private fun start(clips: List<String>, instruction: Boolean) {
        val mine = ++token
        out.play(clips) { finished(mine, instruction) }
    }

    @Synchronized private fun finished(mine: Int, instruction: Boolean) {
        if (mine != token) return
        if (instruction) instructionPlaying = false
        val next = waitingAlert ?: return
        waitingAlert = null
        if (!_muted.value) start(next, instruction = false)
    }
}
