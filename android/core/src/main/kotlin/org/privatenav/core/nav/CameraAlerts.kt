package org.privatenav.core.nav

import org.privatenav.core.geo.Polyline
import org.privatenav.core.poi.Poi

/** A camera on the route ahead: what it is and how far along the route it is. */
data class CameraAlert(val poi: Poi, val aheadM: Double)

/**
 * Camera alerts, computed on the phone from the place tiles already fetched for the trip. A camera counts when it
 * is within [MAX_OFFSET_M] of the route line and 0 to [ALERT_AHEAD_M] ahead. Each camera is announced once per trip.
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
                if (proj.offsetM <= MAX_OFFSET_M && ahead > 0.0 && ahead <= ALERT_AHEAD_M) CameraAlert(p, ahead) else null
            }
            .minByOrNull { it.aheadM }
    }

    /** [next], but only the first time that camera comes up this trip. */
    fun newAlert(line: Polyline, alongM: Double, places: List<Poi>): CameraAlert? {
        val a = next(line, alongM, places) ?: return null
        return if (alerted.add(a.poi)) a else null
    }

    fun reset() = alerted.clear()

    companion object {
        const val MAX_OFFSET_M = 30.0
        const val ALERT_AHEAD_M = 500.0
    }
}
