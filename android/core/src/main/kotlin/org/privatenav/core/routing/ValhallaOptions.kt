package org.privatenav.core.routing

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.privatenav.core.geo.LatLng
import org.privatenav.core.settings.Units
import kotlin.math.cos

/**
 * Extra keys Ferrostar merges into its Valhalla /route request (it sets format, costing, locations,
 * instructions and speed-limit filters itself). `date_time.type = 0` makes live speeds apply; closures go
 * as `exclude_polygons`.
 */
object ValhallaOptions {
    const val MAX_STOPS = 5
    const val CLOSURE_HALF_DEG = 0.0003

    fun build(options: RouteOptions, closures: List<LatLng>, units: Units, stopCount: Int): JsonObject = buildJsonObject {
        putJsonObject("costing_options") {
            putJsonObject("auto") {
                put("use_tolls", if (options.avoidTolls) 0.0 else 0.5)
                put("use_highways", if (options.avoidHighways) 0.0 else 1.0)
                put("use_ferry", if (options.avoidFerries) 0.0 else 0.5)
            }
        }
        putJsonObject("date_time") { put("type", 0) }
        put("units", if (units == Units.MILES) "miles" else "kilometers")
        put("language", "en-US")
        if (stopCount == 1) put("alternates", 2)
        if (closures.isNotEmpty()) {
            putJsonArray("exclude_polygons") {
                closures.forEach { c ->
                    val dLat = CLOSURE_HALF_DEG
                    val dLon = CLOSURE_HALF_DEG / cos(Math.toRadians(c.lat))
                    addJsonArray {
                        listOf(
                            c.lon - dLon to c.lat - dLat, c.lon + dLon to c.lat - dLat,
                            c.lon + dLon to c.lat + dLat, c.lon - dLon to c.lat + dLat,
                            c.lon - dLon to c.lat - dLat,
                        ).forEach { (lon, lat) -> addJsonArray { add(lon); add(lat) } }
                    }
                }
            }
        }
    }
}
