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
        val installer = PackInstaller(store, { SignatureVerifier.withTrusted(listOf(key)) }, { error("the fixture is imported, never downloaded") }, { Long.MAX_VALUE }, seen)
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
