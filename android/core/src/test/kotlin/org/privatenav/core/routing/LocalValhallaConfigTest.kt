package org.privatenav.core.routing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.pack.PackFormat
import org.privatenav.core.testing.FixturePacks
import java.io.File

class LocalValhallaConfigTest {
    @get:Rule val tmp = TemporaryFolder()

    private val pack by lazy {
        val b = FixturePacks().pack()
        InstalledPack("georgia", "2027-01-02", File(tmp.root, "packs/georgia/2027-01-02"), PackFormat.parseManifest(b.manifestBytes))
    }
    private val traffic by lazy { File(tmp.root, "traffic/georgia@2027-01-02.tar") }

    /** The shape valhalla_build_config writes, with the network and logging keys a careless base could carry. */
    private val base = Json.parseToJsonElement(
        """{"mjolnir":{"tile_dir":"/data/valhalla","tile_extract":"/data/valhalla/tiles.tar","traffic_extract":"/data/valhalla/traffic.tar",
           "admin":"/data/valhalla/admin.sqlite","max_cache_size":1000000000,"use_lru_mem_cache":false,"tile_url":"http://x",
           "tile_url_gz":true,"logging":{"type":"std_out","color":true},"data_processing":{"use_admin_db":true}},
           "loki":{"actions":["route"],"nested":[{"tile_url":"http://y"}]},
           "logging":{"type":"std_out","color":true,"file_name":"path_to_some_file.log"},
           "statsd":{"host":"stats.example","port":8125},
           "thor":{"logging":{"type":"std_out"}}}""",
    ).jsonObject

    private fun JsonObject.at(path: String): JsonElement? =
        path.split('.').fold(this as JsonElement?) { e, k -> (e as? JsonObject)?.get(k) }

    private fun keysEverywhere(e: JsonElement): List<String> = when (e) {
        is JsonObject -> e.keys.toList() + e.values.flatMap(::keysEverywhere)
        is JsonArray -> e.flatMap(::keysEverywhere)
        else -> emptyList()
    }

    @Test fun pathsPointIntoPack() {
        val c = LocalValhallaConfig.build(base, pack, traffic)
        assertEquals(File(pack.dir, "valhalla/tiles.tar").absolutePath, c.at("mjolnir.tile_extract")!!.jsonPrimitive.content)
        assertEquals(traffic.absolutePath, c.at("mjolnir.traffic_extract")!!.jsonPrimitive.content)
        assertEquals(File(pack.dir, "valhalla/admins.sqlite").absolutePath, c.at("mjolnir.admin")!!.jsonPrimitive.content)
        assertEquals(File(pack.dir, "valhalla/tiles").absolutePath, c.at("mjolnir.tile_dir")!!.jsonPrimitive.content)
        assertFalse("tile_dir is never created", File(pack.dir, "valhalla/tiles").exists())
        // Everything else of the base is kept.
        assertTrue(c.at("mjolnir.data_processing.use_admin_db")!!.jsonPrimitive.boolean)
    }

    @Test fun neverHasTileUrl() {
        val c = LocalValhallaConfig.build(base, pack, traffic)
        assertTrue(keysEverywhere(c).none { it.startsWith("tile_url") })
        assertFalse("no statsd host to send metrics to", keysEverywhere(c).contains("host"))
        val written = LocalValhallaConfig.write(base, pack, traffic, File(tmp.root, "engine"))
        assertTrue(written.isFile)
        assertFalse(written.readText().contains("tile_url"))
        assertEquals(c, Json.parseToJsonElement(written.readText()))
    }

    @Test fun loggingOff() {
        val c = LocalValhallaConfig.build(base, pack, traffic)
        assertEquals(Json.parseToJsonElement("""{"type":""}"""), c.at("logging"))
        assertEquals(Json.parseToJsonElement("""{"type":""}"""), c.at("mjolnir.logging"))
    }

    @Test fun cacheSize() {
        val c = LocalValhallaConfig.build(base, pack, traffic)
        assertEquals(134217728L, c.at("mjolnir.max_cache_size")!!.jsonPrimitive.long)
        assertTrue(c.at("mjolnir.use_lru_mem_cache")!!.jsonPrimitive.boolean)
    }

    @Test fun shippedBaseHasNoTileUrl() {
        val shipped = File("../app/src/main/assets/valhalla-base.json")
        assertTrue("run from android/core", shipped.isFile)
        val c = Json.parseToJsonElement(shipped.readText()).jsonObject
        assertTrue(keysEverywhere(c).none { it.startsWith("tile_url") })
        assertTrue(keysEverywhere(LocalValhallaConfig.build(c, pack, traffic)).none { it.startsWith("tile_url") })
    }
}
