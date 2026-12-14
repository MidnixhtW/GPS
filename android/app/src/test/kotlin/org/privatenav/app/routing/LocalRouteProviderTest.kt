package org.privatenav.app.routing

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.privatenav.core.geo.LatLng
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.pack.PackFormat
import org.privatenav.core.routing.RouteOptions
import org.privatenav.core.routing.ValhallaOptions
import org.privatenav.core.settings.Units
import org.privatenav.core.testing.FixturePacks
import uniffi.ferrostar.GeographicCoordinate
import uniffi.ferrostar.Route
import uniffi.ferrostar.UserLocation
import uniffi.ferrostar.Waypoint
import java.io.File
import java.time.Instant

class LocalRouteProviderTest {
    private val pack = FixturePacks().pack().let { b ->
        InstalledPack("georgia", "2027-01-02", File("/nonexistent"), PackFormat.parseManifest(b.manifestBytes))
    }

    /** A captured `/route` reply in OSRM format (pyvalhalla on the fixture's tiles; tools/make-fixture-pack.sh). */
    private val reply: String = javaClass.classLoader!!.getResource("valhalla-osrm-response.json")!!.readText()

    private class RecordingEngine(var answer: String) : ValhallaEngine {
        val inputs = mutableListOf<String>()
        override fun route(requestJson: String): String = answer.also { inputs += requestJson }
        override fun close() {}
    }

    /**
     * Stands in for Ferrostar's Valhalla adapter, whose request builder and OSRM parser are native code that can't load
     * on the JVM (the real adapter is checked in the device test). It builds the body the way Ferrostar does (the
     * options merged into costing, locations and format osrm) and parses each OSRM route into a [Route].
     */
    private class FakeCodec(private val options: String) : RouteCodec {
        val parsed = mutableListOf<String>()
        override fun requestBody(location: UserLocation, waypoints: List<Waypoint>): String = buildJsonObject {
            Json.parseToJsonElement(options).jsonObject.forEach { (k, v) -> put(k, v) }
            put("costing", "auto")
            put("format", "osrm")
            put("locations", kotlinx.serialization.json.JsonArray((listOf(location.coordinates) + waypoints.map { it.coordinate }).map {
                buildJsonObject { put("lat", it.lat); put("lon", it.lng) }
            }))
        }.toString()

        override fun parse(reply: ByteArray): List<Route> {
            val text = reply.decodeToString().also { parsed += it }
            return Json.parseToJsonElement(text).jsonObject["routes"]!!.jsonArray.map { r ->
                val o = r.jsonObject
                org.privatenav.app.testing.ferrostarRoute(
                    listOf(LatLng(33.75, -84.39), LatLng(33.75, -84.38)),
                    o["distance"]!!.jsonPrimitive.double, o["duration"]!!.jsonPrimitive.double,
                )
            }
        }

        override fun close() {}
    }

    private val closure = LatLng(33.751, -84.386)
    private val options = { n: Int -> ValhallaOptions.build(RouteOptions(), listOf(closure), Units.MILES, n).toString() }
    private val engine = RecordingEngine(reply)
    private var current: InstalledPack? = pack
    private val codecs = mutableListOf<FakeCodec>()
    private val provider = LocalRouteProvider(EngineCache { engine }, { current }, options) { o -> FakeCodec(o).also { codecs += it } }

    private val here = UserLocation(GeographicCoordinate(33.75, -84.39), 5.0, null, Instant.ofEpochMilli(1_000), null)
    private val stops = listOf(LatLng(33.75, -84.38)).toWaypoints()

    @Test fun passesFerrostarBodyThrough() = runBlocking {
        provider.getRoutes(here, stops)
        val sent = engine.inputs.single()
        val codec = codecs.single()
        assertEquals("the codec's body, unchanged", codec.requestBody(here, stops), sent)
        // costing and format come from the codec (Ferrostar's adapter on a device); what matters here is that the
        // options, closures included, reach the engine unchanged.
        val body = Json.parseToJsonElement(sent).jsonObject
        assertEquals(Json.parseToJsonElement(options(1)).jsonObject["exclude_polygons"], body["exclude_polygons"])
        assertTrue(body["exclude_polygons"]!!.jsonArray.isNotEmpty())
    }

    @Test fun parsesEngineReply() = runBlocking {
        val routes = provider.getRoutes(here, stops)
        assertTrue(routes.isNotEmpty())
        assertEquals(reply, codecs.single().parsed.single())
        assertEquals(926.0, routes.first().distance, 0.5)
    }

    @Test fun engineErrorBecomesIOException() = runBlocking {
        engine.answer = """{"error_code":442,"error":"No path could be found for input","status_code":400,"status":"Bad Request"}"""
        try {
            provider.getRoutes(here, stops); fail()
        } catch (e: RouteHttpException) {
            assertEquals(442, e.code)
            assertTrue(e is EngineRouteException)
        }
    }

    @Test fun noPackThrowsNoRouter() = runBlocking {
        current = null
        try {
            provider.getRoutes(here, stops); fail()
        } catch (e: NoRouterException) {
            assertSame(NoRouterException::class.java, e.javaClass)
        }
        assertTrue(engine.inputs.isEmpty())
    }

    @Test fun engineCrashBecomesIOException() = runBlocking {
        val crashing = object : ValhallaEngine {
            override fun route(requestJson: String): String = throw IllegalStateException("native failure")
            override fun close() {}
        }
        val p = LocalRouteProvider(EngineCache { crashing }, { pack }, options) { o -> FakeCodec(o) }
        try {
            p.getRoutes(here, stops); fail()
        } catch (e: LocalRoutingException) {
            assertEquals("a local failure names the map, never a server", pack, e.pack)
        }
    }

    @Test fun nativeLoadFailureBecomesEngineUnavailable() = runBlocking {
        val p = LocalRouteProvider(EngineCache { throw UnsatisfiedLinkError("no libvalhalla-wrapper.so") }, { pack }, options) { o -> FakeCodec(o) }
        try {
            p.getRoutes(here, stops); fail()
        } catch (e: EngineUnavailableException) {
            assertTrue(e is LocalRoutingException)
        }
    }

    @Test fun codecThatCantLoadNeverCrashes() = runBlocking {
        val p = LocalRouteProvider(EngineCache { engine }, { pack }, options) { throw NoClassDefFoundError("uniffi/ferrostar/RouteAdapter") }
        try {
            p.getRoutes(here, stops); fail()
        } catch (_: LocalRoutingException) {
        }
        assertTrue(engine.inputs.isEmpty())
    }

    @Test fun trafficStepRunsBeforeTheRouteAndNeverBlocksIt() = runBlocking {
        val order = mutableListOf<String>()
        val p = LocalRouteProvider(EngineCache { engine }, { pack }, options, beforeRoute = { order += "traffic ${it.id}"; Unit }) { o -> FakeCodec(o) }
        p.getRoutes(here, stops)
        assertEquals(listOf("traffic ${pack.id}"), order)
        assertEquals(1, engine.inputs.size)
        // A traffic step that fails (probe, reopen) leaves routing as without traffic.
        val q = LocalRouteProvider(EngineCache { engine }, { pack }, options, beforeRoute = { throw java.io.IOException("traffic file gone") }) { o -> FakeCodec(o) }
        assertTrue(q.getRoutes(here, stops).isNotEmpty())
    }
}
