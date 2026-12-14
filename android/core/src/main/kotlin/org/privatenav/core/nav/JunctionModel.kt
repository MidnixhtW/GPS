package org.privatenav.core.nav

/** Which way the road to take leaves the junction. */
enum class Branch { LEFT, RIGHT, STRAIGHT }

/** One lane: its arrows (OSM/Valhalla words such as "straight", "slight right") and whether to use it. */
data class JLane(val directions: List<String>, val use: Boolean)

/** A simplified junction view, drawn on the phone from the route's lane data. */
data class JunctionModel(val lanes: List<JLane>, val branch: Branch)

/**
 * Builds the junction view for a maneuver, or null when there's nothing worth drawing (fewer than 2 lanes, or
 * lane lists that don't line up). [modifier] is the maneuver's direction ("right", "slight left", ...).
 */
fun junctionModel(laneDirs: List<List<String>>, laneUse: List<Boolean>, modifier: String?): JunctionModel? {
    if (laneDirs.size < 2 || laneDirs.size != laneUse.size) return null
    val m = modifier?.lowercase().orEmpty()
    val branch = when {
        "left" in m -> Branch.LEFT
        "right" in m -> Branch.RIGHT
        else -> Branch.STRAIGHT
    }
    return JunctionModel(laneDirs.zip(laneUse) { d, u -> JLane(d, u) }, branch)
}
