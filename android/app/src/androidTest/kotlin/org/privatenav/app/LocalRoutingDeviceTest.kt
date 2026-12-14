package org.privatenav.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.routing.EngineCache
import org.privatenav.app.routing.LocalRouteProvider
import org.privatenav.app.routing.MobileValhallaEngine
import org.privatenav.app.routing.toWaypoints
import org.privatenav.core.geo.LatLng
import org.privatenav.core.pack.CatalogSeen
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.pack.PackInstaller
import org.privatenav.core.pack.PackStore
import org.privatenav.core.pack.SignatureVerifier
import org.privatenav.core.pack.TrustedKey
import org.privatenav.core.pack.importTar
import org.privatenav.core.routing.LocalValhallaConfig
import org.privatenav.core.routing.RouteOptions
import org.privatenav.core.routing.ValhallaOptions
import org.privatenav.core.settings.Units
import uniffi.ferrostar.GeographicCoordinate
import uniffi.ferrostar.UserLocation
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.math.abs

/**
 * Spec §12 check 2, on a device or emulator: the committed fixture pack (tools/make-fixture-pack.sh) installs through
 * the normal import path, and valhalla-mobile routes on it through Ferrostar's real adapter. The distance matches the
 * same trip routed by pyvalhalla (server mode) within 5 %.
 */
@RunWith(AndroidJUnit4::class)
class LocalRoutingDeviceTest {
    private val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(app.cacheDir, "fixture-${UUID.randomUUID()}")

    @After fun cleanUp() {
        root.deleteRecursively()
    }

    private fun json(stream: () -> java.io.InputStream): JsonObject = stream().use { Json.parseToJsonElement(it.readBytes().decodeToString()).jsonObject }

    private fun install(): InstalledPack = runBlocking {
        val k = json { testAssets.open("fixture-pack/test-key.json") }
        val key = TrustedKey(k["key_id"]!!.jsonPrimitive.content, k["public_key"]!!.jsonPrimitive.content, k["label"]!!.jsonPrimitive.content)
        val store = PackStore(File(root, "packs"))
        val seen = object : CatalogSeen {
            override fun get(url: String): String? = null
            override fun put(url: String, updated: String) {}
        }
        val installer = PackInstaller(
            store, { SignatureVerifier.withTrusted(listOf(key)) }, { error("the fixture is imported, never downloaded") }, { Long.MAX_VALUE }, seen,
            // As the app installs: refused unless the tiles' Valhalla major.minor is the bundled engine's.
            engineValhallaVersion = org.privatenav.app.routing.EngineVersions.VALHALLA,
        )
        testAssets.open("fixture-pack/fixture.pnpack").use { installer.importTar(it) }
    }

    private fun config(pack: InstalledPack): File {
        val base = json { app.assets.open("valhalla-base.json") }
        val traffic = File(root, "traffic/${pack.id}@${pack.version}.tar").apply { parentFile!!.mkdirs() }
        pack.trafficPristine.copyTo(traffic, overwrite = true)
        return LocalValhallaConfig.write(base, pack, traffic, File(root, "valhalla"))
    }

    @Test fun routesOnFixture() = runBlocking {
        val pack = install()
        val cfg = config(pack)
        val expected = json { testAssets.open("fixture-pack/expected-route.json") }
        val from = expected["from"]!!.jsonArray.let { LatLng(it[0].jsonPrimitive.double, it[1].jsonPrimitive.double) }
        val to = expected["to"]!!.jsonArray.let { LatLng(it[0].jsonPrimitive.double, it[1].jsonPrimitive.double) }
        val serverDistance = expected["distance_m"]!!.jsonPrimitive.double

        val engines = EngineCache { MobileValhallaEngine(cfg) }
        val provider = LocalRouteProvider(engines, { pack }, { n -> ValhallaOptions.build(RouteOptions(), emptyList(), Units.KILOMETERS, n).toString() })
        val here = UserLocation(GeographicCoordinate(from.lat, from.lon), 5.0, null, Instant.now(), null)
        val routes = provider.getRoutes(here, listOf(to).toWaypoints())
        assertTrue("a route", routes.isNotEmpty())
        val d = routes.first().distance
        assertTrue("on-device $d m vs server $serverDistance m", abs(d - serverDistance) <= 0.05 * serverDistance)
        engines.close(pack.id)
    }

    /** Request parity on the device: a closure (exclude_polygons) is honoured by the native engine. */
    @Test fun closureIsHonouredOnDevice() = runBlocking {
        val pack = install()
        val cfg = config(pack)
        val expected = json { testAssets.open("fixture-pack/expected-route.json") }
        val from = expected["from"]!!.jsonArray.let { LatLng(it[0].jsonPrimitive.double, it[1].jsonPrimitive.double) }
        val to = expected["to"]!!.jsonArray.let { LatLng(it[0].jsonPrimitive.double, it[1].jsonPrimitive.double) }
        val serverDistance = expected["distance_m"]!!.jsonPrimitive.double
        val closure = LatLng((from.lat + to.lat) / 2, (from.lon + to.lon) / 2) // mid-way along way 100
        val engines = EngineCache { MobileValhallaEngine(cfg) }
        val provider = LocalRouteProvider(engines, { pack }, { n -> ValhallaOptions.build(RouteOptions(), listOf(closure), Units.KILOMETERS, n).toString() })
        val here = UserLocation(GeographicCoordinate(from.lat, from.lon), 5.0, null, Instant.now(), null)
        val avoided = try {
            val d = provider.getRoutes(here, listOf(to).toWaypoints()).first().distance
            abs(d - serverDistance) > 0.05 * serverDistance
        } catch (_: org.privatenav.app.routing.EngineRouteException) {
            true // no way around the closure on the fixture: also honoured
        }
        assertTrue("the closed stretch of way 100 is avoided", avoided)
        engines.close(pack.id)
    }

    /** The install check (spec §7.7) passes on a good pack with the real engine. */
    @Test fun probePassesOnFixture() = runBlocking {
        val pack = install()
        val cfg = config(pack)
        val engines = EngineCache { MobileValhallaEngine(cfg) }
        assertEquals(org.privatenav.app.packs.PackProbe.Result.OK, org.privatenav.app.packs.PackProbe.run(engines, pack))
        assertTrue("the native engine loaded", engines.available)
        engines.close(pack.id)
    }

    /**
     * Spec §12 check 4: the traffic probe (spec §7.4) on the real engine and the pack's real traffic file. Prints the
     * mode for VERIFY-v2.md; any mode passes, but the probe must finish, leave the probe segments zeroed, and leave
     * routing working.
     */
    @Test fun trafficProbeFindsAMode() = runBlocking {
        val pack = install()
        val cfg = config(pack)
        val traffic = File(root, "traffic/${pack.id}@${pack.version}.tar")
        val engines = EngineCache { MobileValhallaEngine(cfg) }
        val dbs = org.privatenav.core.pack.PackDbCache("data")
        org.privatenav.core.traffic.TrafficTar(traffic).use { tar ->
            val probe = org.privatenav.app.traffic.TrafficProbe(
                engines, { tar }, { p, key -> dbs.of(p)?.let { org.privatenav.core.pack.PackData(it).segment(key)?.edgeId } },
            )
            val mode = probe.run(pack)
            android.util.Log.i("TrafficProbeDevice", "traffic mode on this device: ${mode.key}")
            val edges = pack.manifest.probe!!.segments.mapNotNull { k -> dbs.of(pack)?.let { org.privatenav.core.pack.PackData(it).segment(k)?.edgeId } }
            assertTrue("the fixture's probe segments are in its data", edges.isNotEmpty())
            for (e in edges) assertEquals("probe segment zeroed after", 0L, tar.read(e))
            // Routing still works after the probe.
            assertEquals(org.privatenav.app.packs.PackProbe.Result.OK, org.privatenav.app.packs.PackProbe.run(engines, pack))
        }
        dbs.retain(emptyList())
        engines.close(pack.id)
    }

    @Test fun configHasNoTileUrl() {
        val pack = install()
        val text = config(pack).readText()
        fun keys(e: JsonElement): List<String> = when (e) {
            is JsonObject -> e.keys.toList() + e.values.flatMap(::keys)
            is JsonArray -> e.flatMap(::keys)
            else -> emptyList()
        }
        val all = keys(Json.parseToJsonElement(text))
        assertFalse(text.contains("tile_url"))
        assertTrue(all.none { it.startsWith("tile_url") })
        assertFalse("no statsd", all.contains("statsd"))
    }
}
