package org.privatenav.app.ui.nav

import org.privatenav.core.voice.CueManeuver
import org.privatenav.core.voice.CueModifier
import org.privatenav.core.voice.ManeuverCue

/** Turn sign wording for a maneuver ("Turn right", "Take the exit on the left", …). */
fun maneuverText(cue: ManeuverCue?): String {
    if (cue == null) return "Continue"
    val m = cue.modifier
    fun side(): String? = when (m) {
        CueModifier.LEFT, CueModifier.SLIGHT_LEFT, CueModifier.SHARP_LEFT -> "left"
        CueModifier.RIGHT, CueModifier.SLIGHT_RIGHT, CueModifier.SHARP_RIGHT -> "right"
        else -> null
    }
    return when (cue.maneuver) {
        CueManeuver.ARRIVE -> if (cue.finalArrival) "Arrive at your destination" else "Arrive at your stop"
        CueManeuver.DEPART -> "Head out"
        CueManeuver.TURN, CueManeuver.END_OF_ROAD -> when (m) {
            CueModifier.LEFT -> "Turn left"
            CueModifier.RIGHT -> "Turn right"
            CueModifier.SLIGHT_LEFT -> "Bear left"
            CueModifier.SLIGHT_RIGHT -> "Bear right"
            CueModifier.SHARP_LEFT -> "Sharp left"
            CueModifier.SHARP_RIGHT -> "Sharp right"
            CueModifier.UTURN -> "Make a U-turn"
            CueModifier.STRAIGHT, null -> "Continue straight"
        }
        CueManeuver.CONTINUE -> when (m) {
            CueModifier.UTURN -> "Make a U-turn"
            CueModifier.SLIGHT_LEFT, CueModifier.SLIGHT_RIGHT -> "Keep ${side()}"
            CueModifier.LEFT, CueModifier.RIGHT, CueModifier.SHARP_LEFT, CueModifier.SHARP_RIGHT -> "Turn ${side()}"
            else -> "Continue"
        }
        CueManeuver.MERGE -> side()?.let { "Merge $it" } ?: "Merge"
        CueManeuver.ON_RAMP -> side()?.let { "Take the ramp on the $it" } ?: "Take the ramp"
        CueManeuver.OFF_RAMP -> side()?.let { "Take the exit on the $it" } ?: "Take the exit"
        CueManeuver.FORK -> side()?.let { "Keep $it" } ?: "Keep straight"
        CueManeuver.ROUNDABOUT -> cue.roundaboutExit?.let { "At the roundabout, take the ${ordinal(it)} exit" } ?: "Enter the roundabout"
        CueManeuver.OTHER -> "Continue"
    }
}

fun ordinal(n: Int): String {
    val suffix = if (n % 100 in 11..13) "th" else when (n % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }
    return "$n$suffix"
}

/** Arrow rotation in degrees for the sign and lane glyphs (0 = straight up). */
fun arrowDegrees(m: CueModifier?): Float = when (m) {
    CueModifier.LEFT -> -90f
    CueModifier.RIGHT -> 90f
    CueModifier.SLIGHT_LEFT -> -45f
    CueModifier.SLIGHT_RIGHT -> 45f
    CueModifier.SHARP_LEFT -> -135f
    CueModifier.SHARP_RIGHT -> 135f
    CueModifier.UTURN -> 180f
    CueModifier.STRAIGHT, null -> 0f
}

/** Lane direction strings from OSRM/Valhalla ("left", "slight right", "straight", "uturn", …). */
fun laneDegrees(direction: String?): Float = when (direction?.lowercase()) {
    "left" -> -90f
    "right" -> 90f
    "slight left" -> -45f
    "slight right" -> 45f
    "sharp left" -> -135f
    "sharp right" -> 135f
    "uturn" -> 180f
    else -> 0f
}

/** "Use the middle lane", "Use the left 2 lanes", … for TalkBack. */
fun laneAdvice(active: List<Boolean>): String? {
    val idx = active.indices.filter { active[it] }
    if (idx.isEmpty() || idx.size == active.size) return null
    val n = active.size
    return when {
        idx.size == 1 -> when (val i = idx[0]) {
            0 -> "Use the left lane"
            n - 1 -> "Use the right lane"
            else -> if (n % 2 == 1 && i == n / 2) "Use the middle lane" else "Use the ${ordinal(i + 1)} lane from the left"
        }
        idx.first() == 0 && idx.last() == idx.size - 1 -> "Use the left ${idx.size} lanes"
        idx.last() == n - 1 && idx.first() == n - idx.size -> "Use the right ${idx.size} lanes"
        else -> "Use lanes " + idx.joinToString(", ") { (it + 1).toString() } + " from the left"
    }
}
