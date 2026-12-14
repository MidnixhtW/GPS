package org.privatenav.core.geo

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * A server's coverage area: a GeoJSON Polygon or MultiPolygon in [lon, lat] order. Holes are honored
 * (even-odd ray casting over every ring of a polygon).
 */
class Coverage private constructor(private val polygons: List<List<List<LatLng>>>) {
    val bbox: BBox = run {
        val all = polygons.flatMap { it.first() }
        BBox(all.minOf { it.lon }, all.minOf { it.lat }, all.maxOf { it.lon }, all.maxOf { it.lat })
    }

    /** Coverage rings as [lon, lat] lists, for drawing. */
    val rings: List<List<List<LatLng>>> get() = polygons

    fun contains(p: LatLng): Boolean {
        if (!bbox.contains(p)) return false
        return polygons.any { rings ->
            var inside = false
            for (ring in rings) if (inRing(ring, p)) inside = !inside
            inside
        }
    }

    fun fractionOutside(line: Polyline, stepM: Double = 100.0): Double {
        if (line.points.isEmpty()) return 0.0
        var total = 0
        var outside = 0
        var d = 0.0
        while (d <= line.lengthM) {
            total++
            if (!contains(line.pointAt(d))) outside++
            d += stepM
        }
        return if (total == 0) 0.0 else outside.toDouble() / total
    }

    companion object {
        /** One coverage made of all of [list]'s polygons; null when empty. */
        fun union(list: List<Coverage>): Coverage? = if (list.isEmpty()) null else Coverage(list.flatMap { it.polygons })

        fun parse(geojson: JsonObject): Coverage? = try {
            when ((geojson["type"] as? JsonPrimitive)?.content) {
                "Polygon" -> polygon(geojson["coordinates"] as JsonArray)?.let { Coverage(listOf(it)) }
                "MultiPolygon" -> {
                    val polys = (geojson["coordinates"] as JsonArray).map { polygon(it as JsonArray) }
                    if (polys.isEmpty() || polys.any { it == null }) null else Coverage(polys.map { it!! })
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }

        private fun polygon(rings: JsonArray): List<List<LatLng>>? {
            if (rings.isEmpty()) return null
            val parsed = rings.map { ring ->
                val pts = (ring as JsonArray).map { pos ->
                    val a = pos as JsonArray
                    val lon = (a[0] as JsonPrimitive).doubleOrNull ?: return null
                    val lat = (a[1] as JsonPrimitive).doubleOrNull ?: return null
                    if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
                    LatLng(lat, lon)
                }
                if (pts.size < 4) return null
                pts
            }
            return parsed
        }

        private fun inRing(ring: List<LatLng>, p: LatLng): Boolean {
            var inside = false
            var j = ring.size - 1
            for (i in ring.indices) {
                val a = ring[i]
                val b = ring[j]
                if ((a.lat > p.lat) != (b.lat > p.lat) &&
                    p.lon < (b.lon - a.lon) * (p.lat - a.lat) / (b.lat - a.lat) + a.lon
                ) inside = !inside
                j = i
            }
            return inside
        }
    }
}
