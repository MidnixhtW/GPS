package org.privatenav.core.voice

enum class CueManeuver { TURN, CONTINUE, MERGE, ON_RAMP, OFF_RAMP, FORK, END_OF_ROAD, ROUNDABOUT, ARRIVE, DEPART, OTHER }

enum class CueModifier { UTURN, SHARP_RIGHT, RIGHT, SLIGHT_RIGHT, STRAIGHT, SLIGHT_LEFT, LEFT, SHARP_LEFT }

/** The next maneuver, independent of Ferrostar's types, for voice and the turn sign. */
data class ManeuverCue(
    val maneuver: CueManeuver,
    val modifier: CueModifier?,
    val roundaboutExit: Int? = null,
    val finalArrival: Boolean = true,
)
