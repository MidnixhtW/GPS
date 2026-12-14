package org.privatenav.app.map

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.privatenav.core.geo.Coverage
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline
import org.privatenav.core.hub.Report
import org.privatenav.core.speeds.TrafficLine

/** GeoJSON for the map's own layers, built on the phone. */
object MapGeoJson {
    private fun pos(p: LatLng) = buildJsonArray { add(JsonPrimitive(p.lon)); add(JsonPrimitive(p.lat)) }

    private fun collection(features: List<JsonObject>) = buildJsonObject {
        put("type", "FeatureCollection")
        put("features", JsonArray(features))
    }.toString()

    fun reports(reports: List<Report>): String = collection(
        reports.map { r ->
            buildJsonObject {
                put("type", "Feature")
                put("geometry", buildJsonObject { put("type", "Point"); put("coordinates", pos(r.at)) })
                put("properties", buildJsonObject { put("id", r.id); put("type", r.type.name.lowercase()) })
            }
        },
    )

    /** The saved parking spot, drawn only on this phone's map. */
    fun parking(at: LatLng): String = collection(
        listOf(
            buildJsonObject {
                put("type", "Feature")
                put("geometry", buildJsonObject { put("type", "Point"); put("coordinates", pos(at)) })
                put("properties", buildJsonObject { put("kind", "parking") })
            },
        ),
    )

    fun lines(lines: List<Polyline>, props: (Int) -> Map<String, String> = { emptyMap() }): String = collection(
        lines.mapIndexedNotNull { i, l ->
            if (l.points.size < 2) return@mapIndexedNotNull null
            buildJsonObject {
                put("type", "Feature")
                put("geometry", buildJsonObject { put("type", "LineString"); put("coordinates", JsonArray(l.points.map(::pos))) })
                put("properties", buildJsonObject { props(i).forEach { (k, v) -> put(k, v) } })
            }
        },
    )

    fun traffic(lines: List<TrafficLine>): String = lines(lines.map { it.line }) { i -> mapOf("level" to lines[i].level.name.lowercase()) }

    /** The world with the coverage polygons cut out as holes: shaded to show where the server doesn't reach. */
    fun outside(coverage: Coverage): String {
        val world = listOf(LatLng(-85.0, -180.0), LatLng(-85.0, 180.0), LatLng(85.0, 180.0), LatLng(85.0, -180.0), LatLng(-85.0, -180.0))
        val rings = buildJsonArray {
            add(JsonArray(world.map(::pos)))
            coverage.rings.forEach { polygon -> polygon.firstOrNull()?.let { outer -> add(JsonArray(outer.map(::pos))) } }
        }
        val edges = coverage.rings.mapNotNull { it.firstOrNull() }.map { Polyline(it) }
        return buildJsonObject {
            put("type", "FeatureCollection")
            put(
                "features",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("type", "Feature")
                            put("geometry", buildJsonObject { put("type", "Polygon"); put("coordinates", rings) })
                            put("properties", buildJsonObject { put("kind", "outside") })
                        },
                    )
                    edges.forEach { e ->
                        add(
                            buildJsonObject {
                                put("type", "Feature")
                                put("geometry", buildJsonObject { put("type", "LineString"); put("coordinates", JsonArray(e.points.map(::pos))) })
                                put("properties", buildJsonObject { put("kind", "edge") })
                            },
                        )
                    }
                },
            )
        }.toString()
    }
}
