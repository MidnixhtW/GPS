package org.privatenav.core.poi

import org.privatenav.core.geo.Geo
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline

/** A place found for the driver: how far along the route (null near the destination), off it, and in a line. */
data class Found(val poi: Poi, val aheadM: Double?, val offsetM: Double, val distanceM: Double)

/** Finds fuel, charging and parking among the trip's places. Runs on the phone; nothing is sent. */
object AlongRoute {
    const val MAX_OFFSET_M = 400.0
    const val PARKING_RADIUS_M = 600.0
    const val LIMIT = 3

    /** Places of [kind] ahead of [alongM] within [maxOffsetM] of the route, nearest along the route first. */
    fun ahead(line: Polyline, alongM: Double, places: List<Poi>, kind: PoiKind, maxOffsetM: Double = MAX_OFFSET_M, limit: Int = LIMIT): List<Found> {
        if (line.points.size < 2) return emptyList()
        val here = line.pointAt(alongM)
        return places.asSequence()
            .filter { it.kind == kind }
            .mapNotNull { p ->
                val proj = line.project(p.at)
                val ahead = proj.alongM - alongM
                if (ahead > 0.0 && proj.offsetM <= maxOffsetM) Found(p, ahead, proj.offsetM, Geo.distanceM(here, p.at)) else null
            }
            .sortedBy { it.aheadM }
            .take(limit)
            .toList()
    }

    /** Parking within [radiusM] of [dest], nearest first. */
    fun parkingNear(dest: LatLng, places: List<Poi>, radiusM: Double = PARKING_RADIUS_M, limit: Int = LIMIT): List<Found> =
        places.asSequence()
            .filter { it.kind == PoiKind.PARKING }
            .map { p -> Geo.distanceM(dest, p.at).let { d -> Found(p, null, d, d) } }
            .filter { it.distanceM <= radiusM }
            .sortedBy { it.distanceM }
            .take(limit)
            .toList()
}
