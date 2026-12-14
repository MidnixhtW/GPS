package org.privatenav.app.routing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.privatenav.app.voice.ClipInstructionObserver
import org.privatenav.app.voice.FakePlayer
import org.privatenav.core.settings.Units
import org.privatenav.core.voice.VoiceMode
import uniffi.ferrostar.GeographicCoordinate
import uniffi.ferrostar.ManeuverModifier
import uniffi.ferrostar.ManeuverType
import uniffi.ferrostar.RouteDeviation
import uniffi.ferrostar.RouteStep
import uniffi.ferrostar.SpokenInstruction
import uniffi.ferrostar.TripProgress
import uniffi.ferrostar.TripState
import uniffi.ferrostar.TripSummary
import uniffi.ferrostar.UserLocation
import uniffi.ferrostar.VisualInstruction
import uniffi.ferrostar.VisualInstructionContent
import uniffi.ferrostar.Waypoint
import uniffi.ferrostar.WaypointKind
import java.time.Instant
import java.util.Date
import java.util.UUID

/**
 * Build review C2: Ferrostar calls the spoken-instruction observer before it publishes the new trip state.
 * A fake core reproduces that order: the trigger for the new step arrives while the state still shows the
 * step just completed (a left turn). The cue must be the new step's (a right turn), never the old one.
 */
class VoiceCueOrderingTest {
    private fun c(lat: Double, lng: Double) = GeographicCoordinate(lat, lng)
    private val loc = UserLocation(c(33.749, -84.388), 5.0, null, Instant.ofEpochMilli(1_000), null)

    private fun visual(mod: ManeuverModifier, trigger: Double) =
        VisualInstruction(VisualInstructionContent("Street", ManeuverType.TURN, mod, null, null, emptyList()), null, null, trigger)

    private fun step(spoken: List<SpokenInstruction>, visual: VisualInstruction) =
        RouteStep(listOf(c(0.0, 0.0), c(0.0, 0.01)), 500.0, 60.0, "Street", emptyList(), "", listOf(visual), spoken, emptyList(), emptyList(), null, null)

    private val leftSpoken = SpokenInstruction("Turn left in 500 feet", null, 150.0, UUID.randomUUID())
    private val rightSpoken = SpokenInstruction("Turn right in 500 feet", null, 150.0, UUID.randomUUID())
    private val leftStep = step(listOf(leftSpoken), visual(ManeuverModifier.LEFT, 400.0))
    private val rightStep = step(listOf(rightSpoken), visual(ManeuverModifier.RIGHT, 400.0))
    private val arriveStep = step(emptyList(), visual(ManeuverModifier.STRAIGHT, 0.0))

    private fun nav(steps: List<RouteStep>, spoken: SpokenInstruction?) = TripState.Navigating(
        0uL, loc, loc, steps, listOf(Waypoint(c(1.0, 1.0), WaypointKind.BREAK, null)),
        TripProgress(150.0, 1_000.0, 120.0, 20.0), TripSummary(0.0, 0.0, Date(), null), RouteDeviation.NoDeviation,
        steps.first().visualInstructions.first(), spoken, null,
    )

    /** The fake core: its published state, and the work posted to the "main looper". */
    private var published: TripState = nav(listOf(leftStep, rightStep, arriveStep), leftSpoken)
    private val posted = ArrayDeque<Runnable>()

    @Test fun cueIsReadAfterTheStateUpdateNotBefore() {
        val player = FakePlayer()
        // The old way read the view model's current cue at trigger time: the step just completed.
        val stale = (published as TripState.Navigating).visualInstruction!!.primaryContent.maneuverModifier
        assertEquals(ManeuverModifier.LEFT, stale)

        val o = ClipInstructionObserver(player, { id -> cueForUtterance(published, id) }, { Units.MILES }, { VoiceMode.ALL }, post = { posted += it })
        // Ferrostar's order: trigger first …
        o.onSpokenInstructionTrigger(rightSpoken)
        assertTrue("nothing is spoken on the trigger thread", player.played.isEmpty())
        // … then the new state.
        published = nav(listOf(rightStep, arriveStep), rightSpoken)
        posted.removeFirst().run()
        assertEquals(listOf(listOf("turn_right", "in_500_feet")), player.played)
    }

    @Test fun matchesByUtteranceEvenIfTheStateHasNotMovedYet() {
        val player = FakePlayer()
        val o = ClipInstructionObserver(player, { id -> cueForUtterance(published, id) }, { Units.MILES }, { VoiceMode.ALL })
        o.onSpokenInstructionTrigger(rightSpoken) // state still on the left-turn step
        assertEquals(listOf(listOf("turn_right", "in_500_feet")), player.played)
    }

    @Test fun unknownUtteranceSaysNothing() {
        val player = FakePlayer()
        var haptics = 0
        val o = ClipInstructionObserver(player, { id -> cueForUtterance(published, id) }, { Units.MILES }, { VoiceMode.ALL }, onManeuver = { haptics++ })
        o.onSpokenInstructionTrigger(SpokenInstruction("?", null, 150.0, UUID.randomUUID()))
        assertTrue(player.played.isEmpty())
        assertEquals(0, haptics)
    }
}
