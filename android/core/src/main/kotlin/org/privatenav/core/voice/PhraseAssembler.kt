package org.privatenav.core.voice

import org.privatenav.core.hub.ReportType
import org.privatenav.core.settings.Units
import kotlin.math.abs

enum class VoiceMode { ALL, ALERTS_ONLY, OFF }

/**
 * Builds spoken phrases from bundled clips: distance, then maneuver ("In 500 feet, turn left"), matching how the
 * clips are recorded (distance clips end on a comma). No street names (v1). When unsure, says less rather than
 * something wrong.
 */
object PhraseAssembler {
    /** Distance clips snap only within this fraction of the clip's value. */
    const val SNAP_TOLERANCE = 0.15
    const val NOW_M = 60.0
    /** Beyond this, a maneuver is never spoken without a distance (a bare "Turn left" sounds like "now"). */
    const val BARE_MAX_M = 120.0

    private val milesClips = listOf(152.4 to "in_500_feet", 304.8 to "in_1000_feet", 402.3 to "in_quarter_mile",
        804.7 to "in_half_mile", 1609.3 to "in_1_mile", 3218.7 to "in_2_miles")
    private val kmClips = listOf(100.0 to "in_100_meters", 200.0 to "in_200_meters", 300.0 to "in_300_meters",
        500.0 to "in_500_meters", 1000.0 to "in_1_kilometer", 2000.0 to "in_2_kilometers")

    fun maneuver(cue: ManeuverCue, distanceM: Double?, units: Units): List<String> {
        if (cue.maneuver == CueManeuver.ARRIVE) {
            if (distanceM != null && distanceM >= NOW_M) return emptyList()
            return listOf(if (cue.finalArrival) "arrived" else "arrived_at_stop")
        }
        val clip = maneuverClip(cue) ?: return emptyList()
        val dist = distanceClip(distanceM, units)
        if (dist == null && distanceM != null && distanceM > BARE_MAX_M) {
            // Nothing snaps: say the largest distance not past the turn ("in 500 meters" at 700 m), else nothing.
            val table = if (units == Units.MILES) milesClips else kmClips
            val below = table.lastOrNull { it.first <= distanceM }?.second ?: return emptyList()
            return listOf(below, clip)
        }
        return listOfNotNull(dist, clip)
    }

    fun distanceClip(distanceM: Double?, units: Units): String? {
        if (distanceM == null || distanceM < NOW_M) return null
        val table = if (units == Units.MILES) milesClips else kmClips
        return table.map { (v, id) -> id to abs(distanceM - v) / v }
            .filter { it.second <= SNAP_TOLERANCE }
            .minByOrNull { it.second }?.first
    }

    private fun side(m: CueModifier?): Int = when (m) {
        CueModifier.LEFT, CueModifier.SLIGHT_LEFT, CueModifier.SHARP_LEFT -> -1
        CueModifier.RIGHT, CueModifier.SLIGHT_RIGHT, CueModifier.SHARP_RIGHT -> 1
        else -> 0
    }

    private fun maneuverClip(cue: ManeuverCue): String? {
        val m = cue.modifier
        if (m == CueModifier.UTURN && cue.maneuver in setOf(CueManeuver.TURN, CueManeuver.CONTINUE, CueManeuver.END_OF_ROAD)) return "make_uturn"
        return when (cue.maneuver) {
            CueManeuver.TURN -> when (m) {
                CueModifier.LEFT -> "turn_left"
                CueModifier.RIGHT -> "turn_right"
                CueModifier.SLIGHT_LEFT -> "turn_slight_left"
                CueModifier.SLIGHT_RIGHT -> "turn_slight_right"
                CueModifier.SHARP_LEFT -> "turn_sharp_left"
                CueModifier.SHARP_RIGHT -> "turn_sharp_right"
                CueModifier.STRAIGHT -> "continue_straight"
                else -> null
            }
            CueManeuver.CONTINUE -> when (side(m)) { -1 -> "keep_left"; 1 -> "keep_right"; else -> "continue_straight" }
            CueManeuver.FORK -> when (side(m)) { -1 -> "keep_left"; 1 -> "keep_right"; else -> "continue_straight" }
            CueManeuver.MERGE, CueManeuver.ON_RAMP -> when (side(m)) { -1 -> "merge_left"; 1 -> "merge_right"; else -> "merge" }
            CueManeuver.OFF_RAMP -> if (side(m) < 0) "take_exit_left" else "take_exit_right"
            CueManeuver.END_OF_ROAD -> when (side(m)) { -1 -> "at_end_turn_left"; 1 -> "at_end_turn_right"; else -> null }
            CueManeuver.ROUNDABOUT -> cue.roundaboutExit?.takeIf { it in 1..8 }?.let { "roundabout_exit_$it" }
            CueManeuver.ARRIVE, CueManeuver.DEPART, CueManeuver.OTHER -> null
        }
    }

    fun hazardAhead(type: ReportType): List<String> = listOf(
        when (type) {
            ReportType.CRASH -> "crash_reported_ahead"
            ReportType.POLICE -> "police_reported_ahead"
            ReportType.HAZARD -> "hazard_reported_ahead"
            ReportType.CLOSED -> "road_closed_ahead"
            ReportType.CONSTRUCTION -> "construction_ahead"
            ReportType.STALLED -> "stalled_car_ahead"
        },
    )

    fun stillThere(type: ReportType): List<String> = hazardAhead(type) + "still_there"
    fun rerouting(): List<String> = listOf("rerouting")
    fun leftArea(): List<String> = listOf("left_area")
    fun backInArea(): List<String> = listOf("back_in_area")
    fun overspeed(): List<String> = listOf("overspeed_tone")
    fun fasterRoute(): List<String> = listOf("faster_route_found")
    fun reportSent(): List<String> = listOf("report_sent_tone")
    fun camera(kind: org.privatenav.core.poi.PoiKind): List<String> =
        listOf(if (kind == org.privatenav.core.poi.PoiKind.RED_LIGHT_CAMERA) "red_light_camera_ahead" else "speed_camera_ahead")

    /** "Hazard. Sending in 5 seconds; press again to cancel." */
    fun handsFree(type: ReportType): List<String> = listOf("report_type_${type.name.lowercase()}", "report_sending_undo")
    fun reportCanceled(): List<String> = listOf("report_canceled")
}
