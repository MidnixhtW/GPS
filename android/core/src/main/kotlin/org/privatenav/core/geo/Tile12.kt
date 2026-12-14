package org.privatenav.core.geo

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

data class BBox(val minLon: Double, val minLat: Double, val maxLon: Double, val maxLat: Double) {
    fun contains(p: LatLng): Boolean = p.lat in minLat..maxLat && p.lon in minLon..maxLon
    val center: LatLng get() = LatLng((minLat + maxLat) / 2, (minLon + maxLon) / 2)
}

/** A zoom-12 Web Mercator tile, same formula as the hub's geo.rs. */
data class Tile12(val x: Int, val y: Int) {
    val path: String get() = "$ZOOM/$x/$y"

    fun bbox(): BBox = BBox(lonOf(x), latOf(y + 1), lonOf(x + 1), latOf(y))

    companion object {
        const val ZOOM = 12
        const val N = 1 shl ZOOM
        private const val MAX_LAT = 85.0511

        fun of(p: LatLng): Tile12 {
            val lat = p.lat.coerceIn(-MAX_LAT, MAX_LAT)
            val latR = Math.toRadians(lat)
            val x = floor((p.lon + 180.0) / 360.0 * N)
            val y = floor((1.0 - ln(tan(latR) + 1.0 / cos(latR)) / PI) / 2.0 * N)
            return Tile12(x.toInt().coerceIn(0, N - 1), y.toInt().coerceIn(0, N - 1))
        }

        fun covering(b: BBox): List<Tile12> {
            val nw = of(LatLng(b.maxLat, b.minLon))
            val se = of(LatLng(b.minLat, b.maxLon))
            val out = ArrayList<Tile12>()
            for (x in nw.x..se.x) for (y in nw.y..se.y) out += Tile12(x, y)
            return out
        }

        fun along(line: Polyline, stepM: Double = 100.0): Set<Tile12> {
            val out = LinkedHashSet<Tile12>()
            if (line.points.isEmpty()) return out
            var d = 0.0
            while (d < line.lengthM) {
                out += of(line.pointAt(d))
                d += stepM
            }
            line.points.forEach { out += of(it) }
            return out
        }

        private fun lonOf(x: Int): Double = x.toDouble() / N * 360.0 - 180.0
        private fun latOf(y: Int): Double = Math.toDegrees(atan(sinh(PI * (1 - 2.0 * y / N))))
    }
}
