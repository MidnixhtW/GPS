package org.privatenav.core.pack

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Tile12
import org.privatenav.core.geo.decodePolyline6
import org.privatenav.core.speeds.SegmentKey
import org.privatenav.core.map.LocalStyle
import org.privatenav.core.search.LocalSearch
import java.io.File

/**
 * The cross-language check (plan Task 35): the pipeline's own fixture pack, built by `python -m privatenav_setup.pack`
 * and packed by tools/make-pnpack.sh, is read by the Kotlin side. Runs only with `-PfixturePack=<dir>`, which
 * bundle/tests/test_pack_kotlin_reads.py passes (the folder holds fixture.pnpack and test-key.json); skipped otherwise.
 */
class PipelineFixtureTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dir: File? = System.getProperty("fixturePack")?.takeIf { it.isNotBlank() }?.let(::File)

    @Before fun needsPipelinePack() {
        assumeTrue("set -PfixturePack=<dir> (bundle/tests/test_pack_kotlin_reads.py builds it)", dir != null)
    }

    private val seen = object : CatalogSeen {
        override fun get(url: String): String? = null
        override fun put(url: String, updated: String) = Unit
    }

    private fun install(): InstalledPack = runBlocking {
        val k = Json.parseToJsonElement(File(dir, "test-key.json").readText()).jsonObject
        val key = TrustedKey(k["key_id"]!!.jsonPrimitive.content, k["public_key"]!!.jsonPrimitive.content, k["label"]!!.jsonPrimitive.content)
        val installer = PackInstaller(
            PackStore(File(tmp.root, "packs")), { SignatureVerifier.withTrusted(listOf(key)) }, { error("imported, never downloaded") },
            { Long.MAX_VALUE }, seen,
            // The app's engine check (app EngineVersions.VALHALLA): the pipeline's tiles must be Valhalla 3.9.x.
            engineValhallaVersion = "3.9.3",
        )
        File(dir, "fixture.pnpack").inputStream().use { installer.importTar(it) }
    }

    @Test fun installsPipelinePack() {
        val p = install()
        assertEquals("fixture", p.id)
        assertEquals("2026-12-14", p.version)
        for (f in p.manifest.phoneFiles) {
            assertTrue("${f.role} installed", p.file(f.role).exists())
        }
        assertFalse("the hub's segment list stays off the phone", p.manifest.phoneFiles.any { it.role == "hub" })
        assertTrue(PackDbCheck.ok(p.file("search"), "search"))
        assertTrue(PackDbCheck.ok(p.file("data"), "data"))
    }

    @Test fun localSearchFindsFixturePoi() {
        val p = install()
        val errors = mutableListOf<Exception>()
        PackDb.open(p.file("search")).use { db ->
            val s = LocalSearch({ listOf(db) }) { _, e -> errors += e }
            val near = LatLng(33.75, -84.39)
            val poi = s.search("piedmont hosp", near).first()
            assertEquals("Piedmont Hospital", poi.name)
            // With no number typed, the street comes before its addresses (P4 fix round 2).
            val street = s.search("south ave", near).first()
            assertEquals("South Ave", street.name)
            assertEquals("Street, Fixtureville", street.detail)
            assertEquals("123 South Ave", s.search("123 south avenue", near).first().name)
            for (q in listOf("i 75", "I-75", "interstate 75")) assertEquals(q, "I-75", s.search(q, near).first().name)
            assertEquals("Ponce Ave", s.search("highway 78", near).first().name)
        }
        assertEquals(emptyList<Exception>(), errors)
    }

    @Test fun packDataSegmentsMatchKeys() {
        // Every key in data.sqlite recomputes with SegmentKey from its way id and polyline6 shape (a duplicate within
        // the build takes "|n" on the same text, packs/README.md), and PackData reads every segment back by tile and key.
        val p = install()
        PackDb.open(p.file("data")).use { db ->
            val rows = db.query("SELECT key, way_id, shape FROM segments") { st -> Triple(st.getText(0), st.getLong(1), st.getText(2)) }
            assertTrue("the fixture has segments", rows.isNotEmpty())
            val data = PackData(db)
            for ((key, way, shape) in rows) {
                val text = SegmentKey.text(way, decodePolyline6(shape))
                val ok = key == SegmentKey.of(way, decodePolyline6(shape)) ||
                    (1..9).any { n -> key == sha16("$text|$n") }
                assertTrue("key $key recomputes", ok)
                assertEquals(key, data.segment(key)!!.segment.key)
            }
            val tiles = db.query("SELECT DISTINCT tile_x, tile_y FROM segment_tiles") { st -> Tile12(st.getLong(0).toInt(), st.getLong(1).toInt()) }
            assertEquals(rows.map { it.first }.toSet(), tiles.flatMap { data.segmentsInTile(it) }.map { it.key }.toSet())
            val placeTiles = db.query("SELECT DISTINCT tile_x, tile_y FROM places") { st -> Tile12(st.getLong(0).toInt(), st.getLong(1).toInt()) }
            assertTrue("the fixture has places", placeTiles.flatMap { data.placesInTile(it) }.isNotEmpty())
        }
    }

    private fun sha16(text: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)

    @Test fun styleBuildsWithoutHttp() {
        val p = install()
        val template = Json.parseToJsonElement(File(p.styleDir, "style.json").readText()).jsonObject
        val style: JsonObject = LocalStyle.build(template, p)
        val text = style.toString()
        assertFalse("no web URL in the built style", Regex("https?://").containsMatchIn(text.replace(Regex("\"attribution\":\"[^\"]*\""), "")))
        assertEquals("file://${p.styleDir.absolutePath}/fonts/{fontstack}/{range}.pbf", style["glyphs"]!!.jsonPrimitive.content)
        assertTrue(text.contains("pmtiles://file://${p.file("tiles").absolutePath}"))
        assertTrue("the sprite is in the pack", File(p.styleDir, "sprites/sprite.json").isFile)
        val fonts = File(p.styleDir, "fonts").listFiles()!!.filter { it.isDirectory }
        assertTrue("font stacks shipped", fonts.isNotEmpty())
        assertTrue(fonts.all { File(it, "0-255.pbf").isFile })
    }
}
