package org.privatenav.app.routing

import com.stadiamaps.ferrostar.core.NavigationUiState
import com.stadiamaps.ferrostar.core.measurement.MeasurementSpeedUnit
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline
import org.privatenav.core.settings.Units
import org.privatenav.core.voice.CueManeuver
import org.privatenav.core.voice.CueModifier
import org.privatenav.core.voice.ManeuverCue
import uniffi.ferrostar.GeographicCoordinate
import uniffi.ferrostar.ManeuverModifier
import uniffi.ferrostar.ManeuverType
import uniffi.ferrostar.Route
import uniffi.ferrostar.RouteDeviation
import uniffi.ferrostar.TripState
import uniffi.ferrostar.VisualInstructionContent
import uniffi.ferrostar.Waypoint
import uniffi.ferrostar.WaypointKind

data class RouteSummary(val route: Route, val durationS: Double, val distanceM: Double, val line: Polyline, val viaName: String?)

data class Lane(val directions: List<String>, val active: Boolean, val activeDirection: String?)

data class DriveState(
    val cue: ManeuverCue? = null,
    val distanceToManeuverM: Double? = null,
    val street: String? = null,
    val lanes: List<Lane> = emptyList(),
    val remainingS: Double? = null,
    val remainingM: Double? = null,
    val speedKmh: Double? = null,
    val limitKmh: Double? = null,
    val offRoute: Boolean = false,
    val arrived: Boolean = false,
    val alongM: Double? = null,
    val position: LatLng? = null,
    val courseDeg: Double? = null,
    val accuracyM: Double? = null,
    val fixTimeMs: Long? = null,
    val navigating: Boolean = false,
    val recalculating: Boolean = false,
)

fun GeographicCoordinate.toLatLng() = LatLng(lat, lng)
fun LatLng.toFerrostar() = GeographicCoordinate(lat, lon)
fun List<LatLng>.toWaypoints(): List<Waypoint> = map { Waypoint(it.toFerrostar(), WaypointKind.BREAK) }

fun Route.toSummary(): RouteSummary {
    val via = steps.filter { !it.roadName.isNullOrBlank() }
        .groupBy { it.roadName!! }
        .maxByOrNull { (_, s) -> s.sumOf { it.distance } }
        ?.key
    return RouteSummary(
        route = this,
        durationS = steps.sumOf { it.duration },
        distanceM = distance,
        line = Polyline(geometry.map { it.toLatLng() }),
        viaName = via,
    )
}

private val exitOrdinal = Regex("""(\d+)(?:st|nd|rd|th) exit""", RegexOption.IGNORE_CASE)
private val exitWords = listOf("first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth", "tenth")
private val exitWord = Regex("""\b(${exitWords.joinToString("|")}) exit""", RegexOption.IGNORE_CASE)

internal fun roundaboutExitFrom(text: String?): Int? {
    if (text == null) return null
    exitOrdinal.find(text)?.let { return it.groupValues[1].toIntOrNull() }
    exitWord.find(text)?.let { return exitWords.indexOf(it.groupValues[1].lowercase()) + 1 }
    return null
}

fun VisualInstructionContent.toCue(finalArrival: Boolean, roundaboutExit: Int?): ManeuverCue {
    val modifier = when (maneuverModifier) {
        ManeuverModifier.U_TURN -> CueModifier.UTURN
        ManeuverModifier.SHARP_RIGHT -> CueModifier.SHARP_RIGHT
        ManeuverModifier.RIGHT -> CueModifier.RIGHT
        ManeuverModifier.SLIGHT_RIGHT -> CueModifier.SLIGHT_RIGHT
        ManeuverModifier.STRAIGHT -> CueModifier.STRAIGHT
        ManeuverModifier.SLIGHT_LEFT -> CueModifier.SLIGHT_LEFT
        ManeuverModifier.LEFT -> CueModifier.LEFT
        ManeuverModifier.SHARP_LEFT -> CueModifier.SHARP_LEFT
        null -> null
    }
    val maneuver = when (maneuverType) {
        ManeuverType.TURN, ManeuverType.NEW_NAME -> CueManeuver.TURN
        ManeuverType.CONTINUE -> CueManeuver.CONTINUE
        ManeuverType.MERGE -> CueManeuver.MERGE
        ManeuverType.ON_RAMP -> CueManeuver.ON_RAMP
        ManeuverType.OFF_RAMP -> CueManeuver.OFF_RAMP
        ManeuverType.FORK -> CueManeuver.FORK
        ManeuverType.END_OF_ROAD -> CueManeuver.END_OF_ROAD
        ManeuverType.ROUNDABOUT, ManeuverType.ROTARY, ManeuverType.ROUNDABOUT_TURN -> CueManeuver.ROUNDABOUT
        ManeuverType.ARRIVE -> CueManeuver.ARRIVE
        ManeuverType.DEPART -> CueManeuver.DEPART
        ManeuverType.NOTIFICATION, ManeuverType.EXIT_ROUNDABOUT, ManeuverType.EXIT_ROTARY, null -> CueManeuver.OTHER
    }
    return ManeuverCue(maneuver, modifier, if (maneuver == CueManeuver.ROUNDABOUT) roundaboutExit else null, finalArrival)
}

/** Maps Ferrostar's UI state to what our screens and trip logic need. [units] is kept for display callers. */
@Suppress("UNUSED_PARAMETER")
fun NavigationUiState.toDriveState(units: Units, routeLengthM: Double? = null): DriveState {
    val trip = tripState
    val navigating = trip as? TripState.Navigating
    val visual = visualInstruction
    val finalArrival = (navigating?.remainingWaypoints?.size ?: 0) <= 1
    // The banner on step i announces the maneuver that starts step i + 1.
    val nextStep = remainingSteps?.getOrNull(1) ?: remainingSteps?.firstOrNull()
    val exit = nextStep?.roundaboutExitNumber?.toInt()
        ?: roundaboutExitFrom(nextStep?.instruction)
        ?: roundaboutExitFrom(visual?.primaryContent?.text)
    val cue = visual?.primaryContent?.toCue(finalArrival, exit)
    val lanes = visual?.subContent?.laneInfo.orEmpty().map { Lane(it.directions, it.active, it.activeDirection) }
    val limit = currentAnnotation?.speedLimit?.value(MeasurementSpeedUnit.KilometersPerHour)
    val loc = location
    val remaining = progress?.distanceRemaining
    val total = routeLengthM ?: routeGeometry?.takeIf { it.size >= 2 }?.let { g -> Polyline(g.map { it.toLatLng() }).lengthM }
    return DriveState(
        cue = cue,
        distanceToManeuverM = progress?.distanceToNextManeuver,
        street = visual?.primaryContent?.text?.takeIf { it.isNotBlank() },
        lanes = lanes,
        remainingS = progress?.durationRemaining,
        remainingM = remaining,
        speedKmh = loc?.speed?.value?.let { it * 3.6 },
        limitKmh = limit,
        offRoute = routeDeviation is RouteDeviation.Deviation,
        arrived = trip is TripState.Complete,
        alongM = if (total != null && remaining != null) (total - remaining).coerceAtLeast(0.0) else null,
        position = loc?.coordinates?.toLatLng(),
        courseDeg = loc?.courseOverGround?.degrees?.toInt()?.toDouble(),
        accuracyM = loc?.horizontalAccuracy,
        fixTimeMs = loc?.timestamp?.toEpochMilli(),
        navigating = navigating != null,
        recalculating = isCalculatingNewRoute == true,
    )
}

/**
 * The maneuver an utterance announces, looked up by [utteranceId] among the trip's remaining steps (so it
 * doesn't matter whether [trip] is the state from just before or just after Ferrostar advanced a step).
 * The instruction belongs to step i and announces the maneuver at its end; the roundabout exit comes from
 * step i + 1. Null when no remaining step carries the utterance.
 */
fun cueForUtterance(trip: TripState?, utteranceId: java.util.UUID): ManeuverCue? {
    val nav = trip as? TripState.Navigating ?: return null
    val steps = nav.remainingSteps
    val i = steps.indexOfFirst { s -> s.spokenInstructions.any { it.utteranceId == utteranceId } }
    if (i < 0) return null
    val step = steps[i]
    val spoken = step.spokenInstructions.first { it.utteranceId == utteranceId }
    val visual = step.visualInstructions
        .filter { it.triggerDistanceBeforeManeuver >= spoken.triggerDistanceBeforeManeuver }
        .minByOrNull { it.triggerDistanceBeforeManeuver }
        ?: step.visualInstructions.firstOrNull()
        ?: return null
    val next = steps.getOrNull(i + 1)
    val exit = next?.roundaboutExitNumber?.toInt() ?: roundaboutExitFrom(next?.instruction) ?: roundaboutExitFrom(visual.primaryContent.text)
    val finalArrival = nav.remainingWaypoints.size <= 1
    return visual.primaryContent.toCue(finalArrival, exit)
}
