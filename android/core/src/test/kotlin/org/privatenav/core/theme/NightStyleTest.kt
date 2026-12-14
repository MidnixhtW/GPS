package org.privatenav.core.theme

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.privatenav.core.testing.res

class NightStyleTest {
    private val style: JsonObject = Json.parseToJsonElement(res("style.json")).jsonObject

    private fun JsonObject.layer(id: String) = this["layers"]!!.jsonArray.map { it.jsonObject }.first { it["id"]!!.jsonPrimitive.content == id }
    private fun JsonObject.paint(id: String, key: String) = layer(id)["paint"]!!.jsonObject[key]!!.jsonPrimitive.content

    @Test fun nightRecolors() {
        val out = NightStyle.apply(style)
        assertEquals("#10263A", out.paint("water", "fill-color"))
        assertEquals("#4A3F22", out.paint("roads_highway", "line-color"))
        assertEquals("#A9B5AF", out.paint("places", "text-color"))
        assertEquals("#131B18", out.paint("places", "text-halo-color"))
        assertEquals("#131B18", out.paint("background", "background-color"))
        assertEquals("#131B18", out.paint("earth", "fill-color"))
        assertEquals("#17281E", out.paint("landuse_park", "fill-color"))
        assertEquals("#222D28", out.paint("roads_minor", "line-color"))
        assertEquals("#34413B", out.paint("roads_primary", "line-color"))
        assertEquals("#131B18", out.paint("roads_highway_casing", "line-color"))
    }

    @Test fun nightKeepsSourcesAndUnknownLayers() {
        val out = NightStyle.apply(style)
        assertEquals(style["sources"], out["sources"])
        assertEquals(style["glyphs"], out["glyphs"])
        assertEquals(style.layer("custom"), out.layer("custom"))
        assertEquals(style.layer("landuse_hospital"), out.layer("landuse_hospital"))
        assertEquals(5.0, out.layer("roads_highway")["paint"]!!.jsonObject["line-width"]!!.jsonPrimitive.content.toDouble(), 0.0)
    }

    @Test fun neverAddsUrls() {
        val out = NightStyle.apply(style).toString()
        val urls = Regex("https?://[^\"]+").findAll(out).map { it.value }.toSet()
        assertEquals(Regex("https?://[^\"]+").findAll(style.toString()).map { it.value }.toSet(), urls)
        assertFalse(out.contains("mapbox"))
    }

    @Test fun inputUnchanged() {
        val before = style.toString()
        NightStyle.apply(style)
        assertEquals(before, style.toString())
    }
}
