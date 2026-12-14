package org.privatenav.app.voice

import com.stadiamaps.ferrostar.core.SpokenInstructionObserver
import kotlinx.coroutines.flow.StateFlow
import org.privatenav.core.settings.Units
import org.privatenav.core.voice.ManeuverCue
import org.privatenav.core.voice.PhraseAssembler
import org.privatenav.core.voice.VoiceMode
import uniffi.ferrostar.SpokenInstruction

/**
 * Speaks Ferrostar's instruction triggers with bundled clips instead of text-to-speech: maneuver + distance,
 * only in [VoiceMode.ALL]. Alerts (hazards, still there, left area, overspeed) are played by the navigation
 * view model in ALL and ALERTS_ONLY. [onManeuverPlayed] lets the screen add a haptic cue.
 */
class ClipInstructionObserver(
    private val player: ControllableClipPlayer,
    private val currentCue: () -> ManeuverCue?,
    private val units: () -> Units,
    private val mode: () -> VoiceMode,
    private val onManeuverPlayed: () -> Unit = {},
) : SpokenInstructionObserver {
    override fun onSpokenInstructionTrigger(spokenInstruction: SpokenInstruction) {
        if (mode() != VoiceMode.ALL || player.muted.value) return
        val cue = currentCue() ?: return
        val clips = PhraseAssembler.maneuver(cue, spokenInstruction.triggerDistanceBeforeManeuver, units())
        if (clips.isEmpty()) return
        player.play(clips)
        onManeuverPlayed()
    }

    override fun stopAndClearQueue() = player.stop()

    override fun setMuted(isMuted: Boolean) = player.setMuted(isMuted)

    override val muteState: StateFlow<Boolean> get() = player.muted
}
