package org.privatenav.core.theme

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/** Recolors the server's day map style for night. Only paint colors change; sources and URLs are untouched. */
object NightStyle {
    const val LAND = "#131B18"
    const val WATER = "#10263A"
    const val PARK = "#17281E"
    const val HIGHWAY = "#4A3F22"
    const val MINOR = "#222D28"
    const val ROAD = "#34413B"
    const val TEXT = "#A9B5AF"

    private val parkWords = Regex("park|wood|grass|forest")
    private val minorWords = Regex("minor|other|service|link")

    fun apply(style: JsonObject): JsonObject {
        val layers = style["layers"] as? JsonArray ?: return style
        return JsonObject(style + ("layers" to JsonArray(layers.map { (it as? JsonObject)?.let(::recolor) ?: it })))
    }

    private fun recolor(layer: JsonObject): JsonObject {
        val id = layer.str("id") ?: return layer
        val type = layer.str("type")
        val sourceLayer = layer.str("source-layer")
        val colors: Map<String, String> = when {
            type == "background" -> mapOf("background-color" to LAND)
            type == "symbol" -> mapOf("text-color" to TEXT, "text-halo-color" to LAND)
            sourceLayer == "earth" && type == "fill" -> mapOf("fill-color" to LAND)
            sourceLayer == "water" && type == "fill" -> mapOf("fill-color" to WATER)
            sourceLayer == "water" && type == "line" -> mapOf("line-color" to WATER)
            sourceLayer == "landuse" && type == "fill" && parkWords.containsMatchIn(id) -> mapOf("fill-color" to PARK)
            sourceLayer == "roads" && type == "line" -> mapOf(
                "line-color" to when {
                    "casing" in id -> LAND
                    "highway" in id -> HIGHWAY
                    minorWords.containsMatchIn(id) -> MINOR
                    else -> ROAD
                },
            )
            else -> emptyMap()
        }
        if (colors.isEmpty()) return layer
        val paint = (layer["paint"] as? JsonObject).orEmpty()
        val newPaint: Map<String, JsonElement> = paint + colors.mapValues { JsonPrimitive(it.value) }
        return JsonObject(layer + ("paint" to JsonObject(newPaint)))
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.jsonPrimitive?.content
}
