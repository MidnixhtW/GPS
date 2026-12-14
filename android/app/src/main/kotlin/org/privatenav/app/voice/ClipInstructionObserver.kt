package org.privatenav.app.voice

import com.stadiamaps.ferrostar.core.SpokenInstructionObserver
import kotlinx.coroutines.flow.StateFlow
import org.privatenav.core.settings.Units
import org.privatenav.core.voice.ManeuverCue
import org.privatenav.core.voice.PhraseAssembler
import org.privatenav.core.voice.VoiceMode
import uniffi.ferrostar.SpokenInstruction
import java.util.UUID

/**
 * Speaks Ferrostar's instruction triggers with bundled clips instead of text-to-speech: maneuver + distance,
 * only in [VoiceMode.ALL] and unmuted. Alerts (hazards, still there, left area, overspeed) are played by the
 * navigation view model in ALL and ALERTS_ONLY.
 *
 * Ferrostar fires the trigger before it publishes the new trip state, so the cue is not read on the spot:
 * the play is [post]ed (to the main looper) and [cueFor] then looks the instruction up by its utterance id in
 * the trip state as it is by then. An instruction that can't be matched is not spoken (say less rather than
 * something wrong). [onManeuver] fires for every matched maneuver cue whatever the voice mode or mute, so
 * the haptic turn cue also reaches drivers who keep the voice off.
 */
class ClipInstructionObserver(
    private val player: ControllableClipPlayer,
    private val cueFor: (UUID) -> ManeuverCue?,
    private val units: () -> Units,
    private val mode: () -> VoiceMode,
    private val onManeuver: () -> Unit = {},
    private val post: (Runnable) -> Unit = { it.run() },
) : SpokenInstructionObserver {
    override fun onSpokenInstructionTrigger(spokenInstruction: SpokenInstruction) {
        val id = spokenInstruction.utteranceId
        val distance = spokenInstruction.triggerDistanceBeforeManeuver
        post(Runnable { speak(id, distance) })
    }

    private fun speak(id: UUID, distanceM: Double) {
        val cue = cueFor(id) ?: return
        val clips = PhraseAssembler.maneuver(cue, distanceM, units())
        if (clips.isEmpty()) return
        onManeuver()
        if (mode() != VoiceMode.ALL || player.muted.value) return
        player.play(clips)
    }

    override fun stopAndClearQueue() = player.stop()

    override fun setMuted(isMuted: Boolean) = player.setMuted(isMuted)

    override val muteState: StateFlow<Boolean> get() = player.muted
}
