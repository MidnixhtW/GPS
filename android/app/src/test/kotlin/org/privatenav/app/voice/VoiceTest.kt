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
    @Test fun everyClipHasAPlaceholder() {
        val files = ApplicationProvider.getApplicationContext<Application>().assets.list("voice/placeholder")!!.toSet()
        ClipIds.ALL.forEach { assertTrue(it, "$it.wav" in files) }
    }
}

class ClipInstructionObserverTest {
    private fun instruction() = SpokenInstruction("Turn left", null, 150.0, UUID.randomUUID())

    @Test fun observerHonorsMode() {
        var mode = VoiceMode.ALL
        val player = FakePlayer()
        var haptics = 0
        val o = ClipInstructionObserver(player, { ManeuverCue(CueManeuver.TURN, CueModifier.LEFT) }, { Units.MILES }, { mode }) { haptics++ }
        o.onSpokenInstructionTrigger(instruction())
        assertEquals(listOf(listOf("turn_left", "in_500_feet")), player.played)
        assertEquals(1, haptics)
        mode = VoiceMode.ALERTS_ONLY; o.onSpokenInstructionTrigger(instruction())
        mode = VoiceMode.OFF; o.onSpokenInstructionTrigger(instruction())
        assertEquals(1, player.played.size)
    }

    @Test fun mutedPlaysNothing() {
        val player = FakePlayer()
        val o = ClipInstructionObserver(player, { ManeuverCue(CueManeuver.TURN, CueModifier.LEFT) }, { Units.MILES }, { VoiceMode.ALL })
        o.setMuted(true); o.onSpokenInstructionTrigger(instruction())
        assertTrue(player.played.isEmpty()); assertTrue(o.isMuted)
    }
}
