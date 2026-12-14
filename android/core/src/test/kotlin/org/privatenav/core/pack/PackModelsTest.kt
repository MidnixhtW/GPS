package org.privatenav.core.pack

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PackModelsTest {
    private fun resource(name: String): ByteArray =
        PackModelsTest::class.java.getResourceAsStream("/pack/$name")!!.use { it.readBytes() }

    private val manifestJson: JsonObject get() = Json.parseToJsonElement(resource("manifest.json").decodeToString()).jsonObject

    /** The example manifest with file 0 (tiles, none) or file 1 (routing, gzip) changed by [edit]. */
    private fun withFile(index: Int, edit: (MutableMap<String, JsonElement>) -> Unit): ByteArray {
        val m = manifestJson.toMutableMap()
        val files = m["files"]!!.jsonArray.toMutableList()
        val f = files[index].jsonObject.toMutableMap()
        edit(f)
        files[index] = JsonObject(f)
        m["files"] = JsonArray(files)
        return JsonObject(m).toString().encodeToByteArray()
    }

    private fun refuses(bytes: ByteArray) {
        assertThrows(PackFormatException::class.java) { PackFormat.parseManifest(bytes) }
    }

    @Test fun parsesExampleManifest() {
        val m = PackFormat.parseManifest(resource("manifest.json"))
        assertEquals("georgia", m.id)
        assertEquals("2027-01-02", m.version)
        assertTrue(m.features.cameraAlerts)
        assertTrue(m.phoneFiles.none { it.role == "hub" })
        assertEquals(m.files.size - 1, m.phoneFiles.size)
        val routing = m.file("routing")!!
        assertEquals(routing.unpackedSha256, routing.installedSha256)
        assertEquals(routing.unpackedBytes, routing.installedBytes)
        val tiles = m.file("tiles")!!
        assertEquals(tiles.sha256, tiles.installedSha256)
        assertEquals(tiles.bytes, tiles.installedBytes)
        assertNull(m.file("nope"))
        assertEquals(listOf("9f2c4e6a8b0d1f35"), m.probe!!.segments)
    }

    @Test fun parsesExampleCatalog() {
        val c = PackFormat.parseCatalog(resource("catalog.json"))
        assertEquals(1, c.format)
        assertEquals("../pack-georgia-2027-01-02/manifest.json", c.packs.single().manifest)
        assertEquals(905_000_000L, c.packs.single().downloadBytes)
    }

    @Test fun refusesFormat2() {
        val m = manifestJson.toMutableMap().also { it["format"] = JsonPrimitive(2) }
        refuses(JsonObject(m).toString().encodeToByteArray())
        val c = resource("catalog.json").decodeToString().replace("\"format\": 1", "\"format\": 2")
        assertThrows(PackFormatException::class.java) { PackFormat.parseCatalog(c.encodeToByteArray()) }
    }

    @Test fun refusesNameWithDotDotOrLeadingSlash() {
        for (field in listOf("name", "url")) {
            for (bad in listOf("../x", "a/../../x", "/etc/passwd", "a//b", "./x", "a\\b", "", "manifest.json")) {
                refuses(withFile(0) { it[field] = JsonPrimitive(bad) })
            }
        }
    }

    @Test fun refusesBadSha() {
        for (bad in listOf("abc", "A".repeat(64), "g".repeat(64), "0".repeat(63))) {
            refuses(withFile(0) { it["sha256"] = JsonPrimitive(bad) })
            refuses(withFile(1) { it["unpacked_sha256"] = JsonPrimitive(bad) })
        }
    }

    @Test fun refusesGzipWithoutUnpackedFields() {
        refuses(withFile(1) { it.remove("unpacked_sha256") })
        refuses(withFile(1) { it.remove("unpacked_bytes") })
    }

    @Test fun refusesUnknownCompression() {
        refuses(withFile(0) { it["compression"] = JsonPrimitive("zstd") })
    }

    @Test fun refusesUnknownRole() {
        refuses(withFile(0) { it["role"] = JsonPrimitive("script") })
    }

    @Test fun refusesNegativeOrHugeBytes() {
        refuses(withFile(0) { it["bytes"] = JsonPrimitive(-1) })
        refuses(withFile(0) { it["bytes"] = JsonPrimitive(2L * 1024 * 1024 * 1024) })
        refuses(withFile(1) { it["unpacked_bytes"] = JsonPrimitive(8L * 1024 * 1024 * 1024 + 1) })
        refuses(withFile(1) { it["unpacked_bytes"] = JsonPrimitive(-5) })
    }

    @Test fun refusesUnsafeIdOrVersion() {
        for ((k, v) in listOf("id" to "../georgia", "id" to "Georgia", "version" to "../1", "version" to "2027/01/02")) {
            refuses(JsonObject(manifestJson.toMutableMap().also { it[k] = JsonPrimitive(v) }).toString().encodeToByteArray())
        }
    }

    @Test fun refusesGarbage() {
        refuses("not json".encodeToByteArray())
        refuses("{}".encodeToByteArray())
        assertThrows(PackFormatException::class.java) { PackFormat.parseSignature("[]".encodeToByteArray()) }
    }

    @Test fun ignoresUnknownKeys() {
        val m = manifestJson.toMutableMap().also { it["future_field"] = JsonPrimitive("x") }
        val parsed = PackFormat.parseManifest(withFile(0) { it["also_new"] = JsonPrimitive(1) }.let {
            JsonObject(Json.parseToJsonElement(it.decodeToString()).jsonObject + ("future_field" to JsonPrimitive("x"))).toString().encodeToByteArray()
        })
        assertEquals("georgia", parsed.id)
        assertFalse(m.isEmpty())
    }

    @Test fun parsesSignature() {
        val s = PackFormat.parseSignature("""{"alg":"ed25519","key_id":"pn-2027a","sig":"AAAA","x":1}""".encodeToByteArray())
        assertEquals("pn-2027a", s.keyId)
    }

    @Test fun archiveEntryNamesAllowInnerSpacesOnly() {
        assertTrue(PackFormat.safeEntryName("fonts/Noto Sans Regular/0-255.pbf"))
        assertFalse(PackFormat.safeName("fonts/Noto Sans Regular/0-255.pbf"))
        listOf(" x", "x ", "a/ b", "../x", "/x", "a//b", "a/./b", "a\\b", "").forEach { assertFalse(it, PackFormat.safeEntryName(it)) }
    }

    /** MapLibre loads `<sprite>@2x.json` on high-density screens, so the pipeline's style.tar ships that name (P4 Task 35). */
    @Test fun archiveEntryNamesAllowHighDensitySprites() {
        assertTrue(PackFormat.safeEntryName("sprites/sprite@2x.json"))
        assertTrue(PackFormat.safeEntryName("sprites/sprite@2x.png"))
        listOf("@x", "a/@", "x@").forEach { assertFalse(it, PackFormat.safeEntryName(it)) }
    }

    @Test fun versionsCompareByDateThenBuildNumber() {
        assertTrue(PackFormat.compareVersions("2027-01-02-10", "2027-01-02-9") > 0)
        // A plain date is build 1, as in the pipeline (final review Minor 2).
        assertEquals(0, PackFormat.compareVersions("2027-01-02-1", "2027-01-02"))
        assertTrue(PackFormat.compareVersions("2027-02-01", "2027-01-31-99") > 0)
        assertEquals(0, PackFormat.compareVersions("2027-01-02", "2027-01-02"))
    }

    private val order = kotlinx.serialization.json.Json.parseToJsonElement(
        PackModelsTest::class.java.getResourceAsStream("/pack/order-vectors.json")!!.readBytes().decodeToString(),
    ).let { it as kotlinx.serialization.json.JsonObject }

    private fun strings(key: String) = (order[key] as kotlinx.serialization.json.JsonArray).map { (it as kotlinx.serialization.json.JsonPrimitive).content }

    /** The shared vectors in packs/schema/order-vectors.json, which the pipeline and the hub also test. */
    @Test fun versionOrderVectors() {
        for (v in order["versions"] as kotlinx.serialization.json.JsonArray) {
            val o = v as kotlinx.serialization.json.JsonObject
            val a = (o["a"] as kotlinx.serialization.json.JsonPrimitive).content
            val b = (o["b"] as kotlinx.serialization.json.JsonPrimitive).content
            val cmp = (o["cmp"] as kotlinx.serialization.json.JsonPrimitive).content.toInt()
            assertEquals("$a vs $b", cmp, Integer.signum(PackFormat.compareVersions(a, b)))
            assertEquals("$b vs $a", -cmp, Integer.signum(PackFormat.compareVersions(b, a)))
        }
    }

    @Test fun timeVectors() {
        strings("times_valid").forEach { assertTrue(it, PackFormat.isUtcTime(it)) }
        strings("times_invalid").forEach { assertFalse(it, PackFormat.isUtcTime(it)) }
    }

    @Test fun catalogAndManifestRefuseOtherTimeForms() {
        val catalog = """{"format":1,"updated":"2027-01-02T05:00:00+00:00","packs":[]}""".encodeToByteArray()
        assertThrows(PackFormatException::class.java) { PackFormat.parseCatalog(catalog) }
        val fx = org.privatenav.core.testing.FixturePacks()
        val good = fx.pack().manifestBytes.decodeToString()
        val bad = good.replace(Regex("\"built_at\":\"[^\"]+\""), "\"built_at\":\"2027-01-02 04:40:00Z\"")
        assertTrue(bad != good)
        assertThrows(PackFormatException::class.java) { PackFormat.parseManifest(bad.encodeToByteArray()) }
    }
}
