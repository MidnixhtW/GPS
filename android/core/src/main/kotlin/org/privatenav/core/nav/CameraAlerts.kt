package org.privatenav.core.nav

import org.privatenav.core.geo.Polyline
import org.privatenav.core.poi.Poi

/** A camera on the route ahead: what it is and how far along the route it is. */
data class CameraAlert(val poi: Poi, val aheadM: Double)

/**
 * Camera alerts, computed on the phone from the place tiles already fetched for the trip. A camera counts when it is
 * 0 to [ALERT_AHEAD_M] ahead and either tagged for the route's direction of travel (within [MAX_TURN_DEG]) and
 * within [MAX_OFFSET_M] of the line, or untagged and within [UNTAGGED_OFFSET_M], so a camera for the other
 * carriageway or a cross street stays quiet. Each camera is announced once per trip.
 */
class CameraAlerts {
    private val alerted = HashSet<Poi>()

    /** The nearest camera ahead on the route, or null. */
    fun next(line: Polyline, alongM: Double, places: List<Poi>): CameraAlert? {
        if (line.points.size < 2) return null
        return places.asSequence()
            .filter { it.kind.isCamera }
            .mapNotNull { p ->
                val proj = line.project(p.at)
                val ahead = proj.alongM - alongM
                if (ahead > 0.0 && ahead <= ALERT_AHEAD_M && faces(p, proj.offsetM, proj.bearingDeg)) CameraAlert(p, ahead) else null
            }
            .minByOrNull { it.aheadM }
    }

    private fun faces(p: Poi, offsetM: Double, routeBearingDeg: Double): Boolean {
        val dir = p.dirDeg ?: return offsetM <= UNTAGGED_OFFSET_M
        if (offsetM > MAX_OFFSET_M) return false
        val diff = Math.floorMod((dir - routeBearingDeg).toInt(), 360).let { if (it > 180) 360 - it else it }
        return diff <= MAX_TURN_DEG
    }

    /** [next], but only the first time that camera comes up this trip. */
    fun newAlert(line: Polyline, alongM: Double, places: List<Poi>): CameraAlert? {
        val a = next(line, alongM, places) ?: return null
        return if (alerted.add(a.poi)) a else null
    }

    fun reset() = alerted.clear()

    companion object {
        const val MAX_OFFSET_M = 30.0
        const val UNTAGGED_OFFSET_M = 15.0
        const val MAX_TURN_DEG = 60
        const val ALERT_AHEAD_M = 500.0
    }
}
