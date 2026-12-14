package org.privatenav.app.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A clip output that plays until the test says the phrase finished. */
class FakeOutput : PhraseOutput {
    val started = mutableListOf<List<String>>()
    var stops = 0
    private var done: (() -> Unit)? = null
    val playing: List<String>? get() = if (done != null) started.last() else null

    override fun play(clips: List<String>, onDone: () -> Unit) {
        started += clips
        done = onDone
    }

    override fun stop() {
        stops++
        done = null
    }

    /** The phrase playing now reaches its end. */
    fun finish() {
        val d = done ?: return
        done = null
        d()
    }
}

/** Owner audit R6: alert tones (overspeed, report) never cut off a turn instruction. */
class SpeechArbiterTest {
    private val out = FakeOutput()
    private val speech = SpeechArbiter(out)
    private val turn = listOf("in_500_feet", "turn_left")

    @Test fun overspeedToneWaitsForTheTurnInstruction() {
        speech.play(turn)
        speech.playAlert(listOf("overspeed_tone"))
        assertEquals("the instruction keeps playing", turn, out.playing)
        assertEquals(0, out.stops)
        out.finish()
        assertEquals(listOf("overspeed_tone"), out.playing)
        assertEquals(listOf(turn, listOf("overspeed_tone")), out.started)
    }

    @Test fun reportToneWaitsToo_andOnlyTheLatestAlertIsKept() {
        speech.play(turn)
        speech.playAlert(listOf("overspeed_tone"))
        speech.playAlert(listOf("report_sent_tone"))
        out.finish()
        out.finish()
        assertEquals(listOf(turn, listOf("report_sent_tone")), out.started)
    }

    @Test fun instructionCutsAnAlertShort() {
        speech.playAlert(listOf("overspeed_tone"))
        speech.play(turn)
        assertEquals(turn, out.playing)
    }

    @Test fun alertPlaysAtOnceWhenNothingElseDoes() {
        speech.playAlert(listOf("report_sent_tone"))
        assertEquals(listOf("report_sent_tone"), out.playing)
    }

    @Test fun newerInstructionReplacesOlderOne() {
        speech.play(turn)
        speech.play(listOf("turn_right"))
        assertEquals(listOf("turn_right"), out.playing)
    }

    @Test fun stopAndMuteDropAWaitingAlert() {
        speech.play(turn)
        speech.playAlert(listOf("overspeed_tone"))
        speech.stop()
        out.finish()
        assertEquals(listOf(turn), out.started)

        speech.play(turn)
        speech.playAlert(listOf("overspeed_tone"))
        speech.setMuted(true)
        assertTrue(speech.muted.value)
        out.finish()
        speech.play(turn)
        speech.playAlert(listOf("overspeed_tone"))
        assertEquals(listOf(turn, turn), out.started)
    }
}
