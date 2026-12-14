package org.privatenav.core.geo

import kotlin.math.cos
import kotlin.math.sqrt

data class Projection(val alongM: Double, val offsetM: Double, val segmentIndex: Int, val bearingDeg: Double)

/** A line on the map with lengths in meters. Projection uses a local equirectangular approximation per segment. */
class Polyline(val points: List<LatLng>) {
    private val cumulative: DoubleArray = DoubleArray(points.size).also { c ->
        for (i in 1 until points.size) c[i] = c[i - 1] + Geo.distanceM(points[i - 1], points[i])
    }

    val lengthM: Double get() = if (points.isEmpty()) 0.0 else cumulative.last()

    fun project(p: LatLng): Projection {
        require(points.isNotEmpty()) { "empty polyline" }
        if (points.size == 1) return Projection(0.0, Geo.distanceM(points[0], p), 0, 0.0)
        var best: Projection? = null
        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            val mPerDegLat = Math.toRadians(1.0) * Geo.EARTH_RADIUS_M
            val mPerDegLon = mPerDegLat * cos(Math.toRadians((a.lat + b.lat) / 2))
            val bx = (b.lon - a.lon) * mPerDegLon
            val by = (b.lat - a.lat) * mPerDegLat
            val px = (p.lon - a.lon) * mPerDegLon
            val py = (p.lat - a.lat) * mPerDegLat
            val len2 = bx * bx + by * by
            val t = if (len2 == 0.0) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
            val dx = px - t * bx
            val dy = py - t * by
            val offset = sqrt(dx * dx + dy * dy)
            if (best == null || offset < best.offsetM) {
                val segLen = cumulative[i + 1] - cumulative[i]
                best = Projection(cumulative[i] + t * segLen, offset, i, Geo.bearingDeg(a, b))
            }
        }
        return best!!
    }

    fun pointAt(alongM: Double): LatLng {
        require(points.isNotEmpty()) { "empty polyline" }
        if (alongM <= 0.0 || points.size == 1) return points.first()
        if (alongM >= lengthM) return points.last()
        var i = cumulative.indexOfFirst { it >= alongM }
        if (i <= 0) i = 1
        val segLen = cumulative[i] - cumulative[i - 1]
        val t = if (segLen == 0.0) 0.0 else (alongM - cumulative[i - 1]) / segLen
        val a = points[i - 1]
        val b = points[i]
        return LatLng(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t)
    }

    fun slice(fromM: Double, toM: Double): Polyline {
        if (points.isEmpty()) return this
        val from = fromM.coerceIn(0.0, lengthM)
        val to = toM.coerceIn(from, lengthM)
        val out = ArrayList<LatLng>()
        out += pointAt(from)
        for (i in points.indices) if (cumulative[i] > from && cumulative[i] < to) out += points[i]
        out += pointAt(to)
        return Polyline(out)
    }
}
