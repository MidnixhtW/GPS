package org.privatenav.app.voice

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.core.settings.Units
import org.privatenav.core.voice.ClipIds
import org.privatenav.core.voice.CueManeuver
import org.privatenav.core.voice.CueModifier
import org.privatenav.core.voice.ManeuverCue
import org.privatenav.core.voice.VoiceMode
import org.robolectric.RobolectricTestRunner
import uniffi.ferrostar.SpokenInstruction
import java.util.UUID

class FakePlayer : ControllableClipPlayer {
    val played = mutableListOf<List<String>>()
    var stops = 0
    override fun play(clips: List<String>) { played += clips }
    override fun stop() { stops++ }
    private val m = MutableStateFlow(false)
    override val muted: StateFlow<Boolean> = m
    override fun setMuted(m: Boolean) { this.m.value = m }
}

@RunWith(RobolectricTestRunner::class)
class AssetClipsTest {
    // The shipping voice is the recorded en-us one; the player uses it unless told otherwise.
    @Test fun playerDefaultsToTheRecordedVoice() = assertEquals("voice/en-us", AssetClipPlayer.SHIPPING_VOICE_DIR)

    // A missing clip fails the build instead of going silent on the road.
    @Test fun everyClipIsInTheShippingVoice() {
        val files = ApplicationProvider.getApplicationContext<Application>().assets.list(AssetClipPlayer.SHIPPING_VOICE_DIR)!!.toSet()
        val missing = ClipIds.ALL.filter { "$it.wav" !in files }
        assertTrue("missing clips: $missing", missing.isEmpty())
    }
}

class ClipInstructionObserverTest {
    private fun instruction(id: UUID = UUID.randomUUID()) = SpokenInstruction("Turn left", null, 150.0, id)

    @Test fun observerHonorsMode() {
        var mode = VoiceMode.ALL
        val player = FakePlayer()
        var haptics = 0
        val o = ClipInstructionObserver(player, { ManeuverCue(CueManeuver.TURN, CueModifier.LEFT) }, { Units.MILES }, { mode }, onManeuver = { haptics++ })
        o.onSpokenInstructionTrigger(instruction())
        assertEquals(listOf(listOf("turn_left", "in_500_feet")), player.played)
        mode = VoiceMode.ALERTS_ONLY; o.onSpokenInstructionTrigger(instruction())
        mode = VoiceMode.OFF; o.onSpokenInstructionTrigger(instruction())
        assertEquals(1, player.played.size)
        // The haptic turn cue fires on every maneuver cue, voice on or off (audit I2).
        assertEquals(3, haptics)
    }

    @Test fun mutedPlaysNothingButStillVibrates() {
        val player = FakePlayer()
        var haptics = 0
        val o = ClipInstructionObserver(player, { ManeuverCue(CueManeuver.TURN, CueModifier.LEFT) }, { Units.MILES }, { VoiceMode.ALL }, onManeuver = { haptics++ })
        o.setMuted(true); o.onSpokenInstructionTrigger(instruction())
        assertTrue(player.played.isEmpty()); assertTrue(o.isMuted)
        assertEquals(1, haptics)
    }
}
