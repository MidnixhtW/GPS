package org.privatenav.app.routing

import com.stadiamaps.ferrostar.core.NavigationUiState
import com.stadiamaps.ferrostar.core.annotation.AnnotationWrapper
import com.stadiamaps.ferrostar.core.annotation.Speed
import com.stadiamaps.ferrostar.core.annotation.SpeedUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.privatenav.core.geo.LatLng
import org.privatenav.core.settings.Units
import org.privatenav.core.voice.CueManeuver
import org.privatenav.core.voice.CueModifier
import uniffi.ferrostar.BoundingBox
import uniffi.ferrostar.GeographicCoordinate
import uniffi.ferrostar.LaneInfo
import uniffi.ferrostar.ManeuverModifier
import uniffi.ferrostar.ManeuverType
import uniffi.ferrostar.Route
import uniffi.ferrostar.RouteDeviation
import uniffi.ferrostar.RouteStep
import uniffi.ferrostar.TripProgress
import uniffi.ferrostar.UserLocation
import uniffi.ferrostar.VisualInstruction
import uniffi.ferrostar.VisualInstructionContent
import uniffi.ferrostar.WaypointKind
import java.time.Instant

class FerrostarMappingTest {
    private fun c(lat: Double, lng: Double) = GeographicCoordinate(lat, lng)
    private fun step(road: String?, distance: Double, duration: Double, instruction: String = "", exit: UByte? = null) =
        RouteStep(listOf(c(0.0, 0.0), c(0.0, 0.01)), distance, duration, road, emptyList(), instruction, emptyList(), emptyList(), null, emptyList(), null, exit)

    private fun route(distance: Double, duration: Double, geometry: List<GeographicCoordinate>, firstStepRoad: String) =
        Route(geometry, BoundingBox(c(0.0, 0.0), c(0.0, 0.01)), distance, emptyList(), listOf(step(firstStepRoad, distance, duration)))

    private fun content(type: ManeuverType, mod: ManeuverModifier?, text: String = "Ponce de Leon Ave", lanes: List<LaneInfo>? = null) =
        VisualInstructionContent(text, type, mod, null, lanes, emptyList())

    private fun ui(
        visual: VisualInstruction?,
        speedMps: Double? = null,
        annotation: AnnotationWrapper<*>? = null,
        steps: List<RouteStep>? = null,
    ) = NavigationUiState.empty().copy(
        location = UserLocation(c(33.749, -84.388), 5.0, null, Instant.ofEpochMilli(1_000), speedMps?.let { uniffi.ferrostar.Speed(it, null) }),
        visualInstruction = visual,
        progress = TripProgress(152.4, 9_900.0, 840.0, 20.0),
        routeDeviation = RouteDeviation.NoDeviation,
        currentAnnotation = annotation,
        remainingSteps = steps,
    )

    @Test fun routeSummary() {
        val r = route(9_900.0, 840.0, listOf(c(0.0, 0.0), c(0.0, 0.01)), "Ponce de Leon Ave")
        val s = r.toSummary()
        assertEquals(840.0, s.durationS, 0.0); assertEquals(9_900.0, s.distanceM, 0.0)
        assertEquals("Ponce de Leon Ave", s.viaName); assertEquals(2, s.line.points.size)
    }

    @Test fun driveStateFromUiState() {
        val lanes = listOf(LaneInfo(false, listOf("left"), null), LaneInfo(true, listOf("right"), "right"))
        val v = VisualInstruction(content(ManeuverType.TURN, ManeuverModifier.RIGHT), null, content(ManeuverType.TURN, ManeuverModifier.RIGHT, "", lanes), 152.4)
        val d = ui(v, 15.6, AnnotationWrapper(null, Speed.Value(35.0, SpeedUnit.MILES_PER_HOUR))).toDriveState(Units.MILES)
        assertEquals(CueManeuver.TURN, d.cue!!.maneuver); assertEquals(CueModifier.RIGHT, d.cue!!.modifier)
        assertEquals(152.4, d.distanceToManeuverM!!, 0.0)
        assertEquals(2, d.lanes.size); assertTrue(d.lanes[1].active); assertEquals("right", d.lanes[1].activeDirection)
        assertEquals(56.3, d.limitKmh!!, 0.1); assertEquals(56.2, d.speedKmh!!, 0.1)
        assertEquals("Ponce de Leon Ave", d.street)
        assertEquals(LatLng(33.749, -84.388), d.position)
    }

    @Test fun noLimitWhenMissing() {
        val v = VisualInstruction(content(ManeuverType.TURN, ManeuverModifier.LEFT), null, null, 100.0)
        assertNull(ui(v).toDriveState(Units.MILES).limitKmh)
        assertNull(ui(v, annotation = AnnotationWrapper(null, Speed.NoLimit)).toDriveState(Units.MILES).limitKmh)
    }

    @Test fun roundaboutExitFromNextStep() {
        val v = VisualInstruction(content(ManeuverType.ROUNDABOUT, null), null, null, 100.0)
        val steps = listOf(step("A", 1.0, 1.0), step("B", 1.0, 1.0, "Enter the roundabout and take the 3rd exit onto B."))
        val d = ui(v, steps = steps).toDriveState(Units.MILES)
        assertEquals(3, d.cue!!.roundaboutExit)
        assertEquals(2, roundaboutExitFrom("Take the second exit"))
        val numbered = listOf(step("A", 1.0, 1.0), step("B", 1.0, 1.0, "Enter the roundabout.", exit = 4u))
        assertEquals(4, ui(v, steps = numbered).toDriveState(Units.MILES).cue!!.roundaboutExit)
    }

    @Test fun stopsAreBreakWaypoints() =
        assertTrue(listOf(LatLng(1.0, 2.0), LatLng(3.0, 4.0)).toWaypoints().all { it.kind == WaypointKind.BREAK })
}
