package org.privatenav.core.map

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.pack.PackFormatException
import org.privatenav.core.testing.FixturePacks
import org.privatenav.core.theme.NightStyle
import java.io.File

class LocalStyleTest {
    private val fx = FixturePacks()
    private val built = fx.pack()
    private val dir = File("/data/user/0/org.privatenav.app/files/packs/georgia/2027-01-02")
    private val pack = InstalledPack("georgia", "2027-01-02", dir, built.manifest)

    private fun template(json: String = fx.styleJson): JsonObject = Json.parseToJsonElement(json).jsonObject

    @Test fun rewritesSourceToPmtilesFile() {
        val s = LocalStyle.build(template(), pack)
        val url = s["sources"]!!.jsonObject["protomaps"]!!.jsonObject["url"]!!.jsonPrimitive.content
        assertEquals("pmtiles://file://${dir.absolutePath}/tiles.pmtiles", url)
    }

    @Test fun rewritesGlyphsAndSprite() {
        val s = LocalStyle.build(template(), pack)
        assertEquals("file://${dir.absolutePath}/style/fonts/{fontstack}/{range}.pbf", s["glyphs"]!!.jsonPrimitive.content)
        assertEquals("file://${dir.absolutePath}/style/sprites/sprite", s["sprite"]!!.jsonPrimitive.content)
    }

    private fun refused(json: String) {
        assertThrows(PackFormatException::class.java) { LocalStyle.build(template(json), pack) }
    }

    @Test fun refusesHttpUrlInSource() =
        refused("""{"version":8,"sources":{"p":{"type":"vector","url":"https://tiles.example/x.json"}},"layers":[]}""")

    @Test fun refusesHttpTilesArray() =
        refused("""{"version":8,"sources":{"p":{"type":"vector","tiles":["http://tiles.example/{z}/{x}/{y}.pbf"]}},"layers":[]}""")

    @Test fun refusesHttpGlyphs() =
        refused("""{"version":8,"glyphs":"https://fonts.example/{fontstack}/{range}.pbf","sources":{},"layers":[]}""")

    @Test fun refusesHttpSprite() =
        refused("""{"version":8,"sprite":"HTTPS://sprites.example/s","sources":{},"layers":[]}""")

    @Test fun refusesHttpNestedInLayerExpression() =
        refused("""{"version":8,"sources":{},"layers":[{"id":"x","type":"raster","source":"p","paint":{"raster-opacity":1},
            |"metadata":{"a":[{"url":"https://img.example/x.png"}]}}]}""".trimMargin())

    @Test fun attributionExemptionIsOnlyTheSourceText() {
        // A key named "attribution" elsewhere (a layer's metadata, an object) doesn't hide a URL from the check.
        refused("""{"version":8,"sources":{},"layers":[{"id":"x","type":"background","metadata":{"attribution":"https://x.example/a.png"}}]}""")
        refused("""{"version":8,"sources":{"p":{"type":"vector","url":"pmtiles://{tiles}","attribution":{"url":"https://x.example/t.json"}}},"layers":[]}""")
    }

    @Test fun refusesOtherSchemes() =
        refused("""{"version":8,"sources":{"p":{"type":"vector","url":"mapbox://tiles"}},"layers":[]}""")

    @Test fun attributionLinkIsNotAUrlToLoad() {
        val s = LocalStyle.build(template(fx.styleJson.replace("© OpenStreetMap", """<a href=\"https://www.openstreetmap.org/copyright\">© OpenStreetMap</a>""")), pack)
        assertFalse(Json.encodeToString(JsonObject.serializer(), s).contains("{tiles}"))
    }

    @Test fun nightStyleStillApplies() {
        val s = LocalStyle.build(template(), pack)
        val night = NightStyle.apply(s)
        val bg = { o: JsonObject -> o["layers"]!!.jsonArray.first().jsonObject["paint"]!!.jsonObject["background-color"]!!.jsonPrimitive.content }
        assertEquals("#E7ECE5", bg(s))
        assertEquals(NightStyle.LAND, bg(night))
    }
}
