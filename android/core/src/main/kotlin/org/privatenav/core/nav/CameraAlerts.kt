package org.privatenav.core.nav

import org.privatenav.core.geo.Polyline
import org.privatenav.core.poi.Poi

/** A camera on the route ahead: what it is and how far along the route it is. */
data class CameraAlert(val poi: Poi, val aheadM: Double)

/**
 * Camera alerts, computed on the phone from the place tiles already fetched for the trip. A camera counts when it is
 * 0 to [ALERT_AHEAD_M] ahead and within [MAX_OFFSET_M] of the route line. An OSM direction is read only as the road's
 * axis (mappers tag the lens or the traffic, either way along it), so the one camera it silences is one roughly
 * across the route ([AXIS_TOLERANCE_DEG] either side of perpendicular is a cross street). A missed real camera is
 * worse than an occasional alert for the other carriageway. Each camera is announced once per trip.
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
                if (ahead > 0.0 && ahead <= ALERT_AHEAD_M && proj.offsetM <= MAX_OFFSET_M && alongTheRoute(p, line, proj)) {
                    CameraAlert(p, ahead)
                } else {
                    null
                }
            }
            .minByOrNull { it.aheadM }
    }

    /**
     * Untagged cameras always count. A tagged one counts when its axis matches the route's heading, either on the
     * segment it projects onto or over the [HEADING_BACK_M] of route before that point, so a camera at a turn that
     * enforces the approach still alerts.
     */
    private fun alongTheRoute(p: Poi, line: Polyline, proj: org.privatenav.core.geo.Projection): Boolean {
        val dir = p.dirDeg ?: return true
        val back = org.privatenav.core.geo.Geo.bearingDeg(line.pointAt(maxOf(0.0, proj.alongM - HEADING_BACK_M)), line.pointAt(proj.alongM))
        return sameAxis(dir.toDouble(), proj.bearingDeg) || (proj.alongM > 1.0 && sameAxis(dir.toDouble(), back))
    }

    private fun sameAxis(a: Double, b: Double): Boolean {
        val diff = Math.floorMod(Math.round(a - b).toInt(), 360).let { if (it > 180) 360 - it else it }
        return diff <= AXIS_TOLERANCE_DEG || diff >= 180 - AXIS_TOLERANCE_DEG
    }

    /** [next], but only the first time that camera comes up this trip. */
    fun newAlert(line: Polyline, alongM: Double, places: List<Poi>): CameraAlert? {
        val a = next(line, alongM, places) ?: return null
        return if (alerted.add(a.poi)) a else null
    }

    fun reset() = alerted.clear()

    companion object {
        const val MAX_OFFSET_M = 30.0
        const val AXIS_TOLERANCE_DEG = 60
        const val HEADING_BACK_M = 50.0
        const val ALERT_AHEAD_M = 500.0
    }
}
