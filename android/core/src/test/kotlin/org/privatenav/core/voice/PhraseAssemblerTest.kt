package org.privatenav.core.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.privatenav.core.hub.ReportType
import org.privatenav.core.settings.Units
import org.privatenav.core.voice.CueManeuver.ARRIVE
import org.privatenav.core.voice.CueManeuver.FORK
import org.privatenav.core.voice.CueManeuver.ROUNDABOUT
import org.privatenav.core.voice.CueManeuver.TURN
import org.privatenav.core.voice.CueModifier.LEFT
import org.privatenav.core.voice.CueModifier.RIGHT
import java.io.File

class PhraseAssemblerTest {
    @Test fun turnLeftIn500Feet() = assertEquals(listOf("turn_left", "in_500_feet"), PhraseAssembler.maneuver(ManeuverCue(TURN, LEFT), 150.0, Units.MILES))
    @Test fun metric1Km() = assertEquals(listOf("keep_right", "in_1_kilometer"), PhraseAssembler.maneuver(ManeuverCue(FORK, RIGHT), 1_050.0, Units.KILOMETERS))
    // Far from any clip: never a bare "Turn right" (it would sound like "now"); the largest clip not past the turn.
    @Test fun farFromClipUsesLargestClipBelow() = assertEquals(listOf("turn_right", "in_1_mile"), PhraseAssembler.maneuver(ManeuverCue(TURN, RIGHT), 2_600.0, Units.MILES))
    @Test fun miles250m() = assertEquals(listOf("turn_left", "in_500_feet"), PhraseAssembler.maneuver(ManeuverCue(TURN, LEFT), 250.0, Units.MILES))
    @Test fun km700m() = assertEquals(listOf("turn_left", "in_500_meters"), PhraseAssembler.maneuver(ManeuverCue(TURN, LEFT), 700.0, Units.KILOMETERS))
    @Test fun nearTurnWithoutClipIsBare() = assertEquals(listOf("turn_left"), PhraseAssembler.maneuver(ManeuverCue(TURN, LEFT), 100.0, Units.MILES))
    @Test fun noClipBelowSaysNothing() = assertEquals(emptyList<String>(), PhraseAssembler.maneuver(ManeuverCue(TURN, LEFT), 125.0, Units.MILES))
    @Test fun nowIsManeuverOnly() = assertEquals(listOf("turn_right"), PhraseAssembler.maneuver(ManeuverCue(TURN, RIGHT), 30.0, Units.MILES))
    @Test fun roundaboutThird() = assertEquals(listOf("roundabout_exit_3", "in_quarter_mile"), PhraseAssembler.maneuver(ManeuverCue(ROUNDABOUT, null, 3), 400.0, Units.MILES))
    @Test fun roundaboutNinthSaysNothing() = assertEquals(emptyList<String>(), PhraseAssembler.maneuver(ManeuverCue(ROUNDABOUT, null, 9), 400.0, Units.MILES))
    @Test fun arriveAtStop() = assertEquals(listOf("arrived_at_stop"), PhraseAssembler.maneuver(ManeuverCue(ARRIVE, null, finalArrival = false), null, Units.MILES))
    @Test fun arriveNotSaidEarly() = assertEquals(emptyList<String>(), PhraseAssembler.maneuver(ManeuverCue(ARRIVE, null), 400.0, Units.MILES))
    @Test fun stillThereCrash() = assertEquals(listOf("crash_reported_ahead", "still_there"), PhraseAssembler.stillThere(ReportType.CRASH))

    @Test fun everyOutputIsAKnownClip() {
        val out = mutableSetOf<String>()
        for (m in CueManeuver.entries) for (mod in CueModifier.entries + listOf(null)) for (exit in listOf<Int?>(null) + (1..9)) for (fin in listOf(true, false)) {
            var d = 0.0
            while (d <= 4_000.0) {
                for (u in Units.entries) out += PhraseAssembler.maneuver(ManeuverCue(m, mod, exit, fin), d, u)
                d += 25.0
            }
            for (u in Units.entries) out += PhraseAssembler.maneuver(ManeuverCue(m, mod, exit, fin), null, u)
        }
        ReportType.entries.forEach { out += PhraseAssembler.hazardAhead(it); out += PhraseAssembler.stillThere(it) }
        out += PhraseAssembler.rerouting() + PhraseAssembler.leftArea() + PhraseAssembler.backInArea() + PhraseAssembler.overspeed() +
            PhraseAssembler.fasterRoute() + PhraseAssembler.reportSent()
        assertTrue((out - ClipIds.ALL).toString(), ClipIds.ALL.containsAll(out))
    }

    @Test fun clipIdsFileMatches() = assertEquals(File("../voice/clip-ids.txt").readLines().filter { it.isNotBlank() }.toSet(), ClipIds.ALL)

    @Test fun cameraPhrases() {
        assertEquals(listOf("speed_camera_ahead"), PhraseAssembler.camera(org.privatenav.core.poi.PoiKind.SPEED_CAMERA))
        assertEquals(listOf("red_light_camera_ahead"), PhraseAssembler.camera(org.privatenav.core.poi.PoiKind.RED_LIGHT_CAMERA))
    }

    @Test fun handsFreePhrases() {
        assertEquals(listOf("report_type_hazard", "report_sending_undo"), PhraseAssembler.handsFree(org.privatenav.core.hub.ReportType.HAZARD))
        assertEquals(listOf("report_type_closed", "report_sending_undo"), PhraseAssembler.handsFree(org.privatenav.core.hub.ReportType.CLOSED))
        assertEquals(listOf("report_canceled"), PhraseAssembler.reportCanceled())
        org.privatenav.core.hub.ReportType.entries.forEach { t -> assertTrue(PhraseAssembler.handsFree(t).all { it in ClipIds.ALL }) }
    }
}
