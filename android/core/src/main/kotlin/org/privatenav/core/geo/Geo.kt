package org.privatenav.core.geo

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

object Geo {
    const val EARTH_RADIUS_M = 6_371_008.8

    /** Haversine distance in meters. */
    fun distanceM(a: LatLng, b: LatLng): Double {
        val p1 = Math.toRadians(a.lat)
        val p2 = Math.toRadians(b.lat)
        val dPhi = p2 - p1
        val dLambda = Math.toRadians(b.lon - a.lon)
        val h = sin(dPhi / 2).let { it * it } + cos(p1) * cos(p2) * sin(dLambda / 2).let { it * it }
        return 2 * EARTH_RADIUS_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    /** Initial bearing from [a] to [b], 0..360 degrees clockwise from north. */
    fun bearingDeg(a: LatLng, b: LatLng): Double {
        val p1 = Math.toRadians(a.lat)
        val p2 = Math.toRadians(b.lat)
        val dLambda = Math.toRadians(b.lon - a.lon)
        val y = sin(dLambda) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dLambda)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    /** Smallest difference between two bearings, 0..180. */
    fun angleDiffDeg(a: Double, b: Double): Double {
        val d = abs(((a - b) % 360.0 + 360.0) % 360.0)
        return if (d > 180.0) 360.0 - d else d
    }

    /** Rounds to 4 decimals (~10 m), half away from zero, like the hub. Decimal-exact. */
    fun roundForReport(p: LatLng): LatLng = LatLng(round4(p.lat), round4(p.lon))

    private fun round4(v: Double): Double =
        BigDecimal(v.toString()).setScale(4, RoundingMode.HALF_UP).toDouble()
}
