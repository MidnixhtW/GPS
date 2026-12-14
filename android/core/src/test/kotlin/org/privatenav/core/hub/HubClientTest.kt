package org.privatenav.core.hub

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Tile12
import org.privatenav.core.testing.code
import org.privatenav.core.testing.ok

class HubClientTest {
    private val server = MockWebServer()
    private lateinit var hub: HubClient

    @Before fun start() { server.start(); hub = HubClient(OkHttpClient(), server.url("/").toString()) }
    @After fun stop() = server.close()

    private suspend fun kindOf(block: suspend () -> Unit): HubException.Kind {
        try { block() } catch (e: HubException) { return e.kind }
        fail("expected HubException"); throw IllegalStateException()
    }

    @Test fun submitRoundsAndSendsOnlyThreeFields() = runTest {
        server.enqueue(MockResponse.Builder().code(201).body("""{"id":"r1"}""").build())
        assertEquals("r1", hub.submitReport(ReportType.CRASH, LatLng(33.749051, -84.388049)))
        val req = server.takeRequest()
        assertEquals("/v1/reports", req.url.encodedPath)
        assertEquals("POST", req.method)
        assertEquals(Json.parseToJsonElement("""{"type":"crash","lat":33.7491,"lon":-84.388}"""), Json.parseToJsonElement(req.body!!.utf8()))
    }

    @Test fun listsByTile() = runTest {
        server.enqueue(ok("""[{"id":"a","type":"closed","lat":1.0,"lon":2.0,"source":"official","created_minute":10,"last_confirmed_minute":12}]"""))
        val r = hub.reportsInTile(Tile12(1, 2)).single()
        assertEquals(ReportSource.OFFICIAL, r.source)
        assertEquals(ReportType.CLOSED, r.type)
        val u = server.takeRequest().url
        assertEquals("12/1/2", u.queryParameter("tile"))
        assertEquals(setOf("tile"), u.queryParameterNames)
    }

    @Test fun voteBody() = runTest {
        server.enqueue(code(204)); hub.vote("a", false)
        val req = server.takeRequest()
        assertEquals("/v1/reports/a/vote", req.url.encodedPath)
        assertEquals("""{"still_there":false}""", req.body!!.utf8())
    }

    @Test fun voteOnExpiredIsNotFound() = runTest {
        server.enqueue(code(404)); assertEquals(HubException.Kind.NOT_FOUND, kindOf { hub.vote("a", true) })
    }

    @Test fun submitSpeedSendsSegmentKeyOnly() = runTest {
        server.enqueue(code(204)); hub.submitSpeed(SpeedItem("45ad04f4d3e9dc90", 42.0))
        val req = server.takeRequest()
        assertEquals("/v1/speeds", req.url.encodedPath)
        assertEquals("""{"segment":"45ad04f4d3e9dc90","speed_kmh":42.0}""", req.body!!.utf8())
    }

    @Test fun speedRejected() = runTest {
        server.enqueue(code(400)); assertEquals(HubException.Kind.REJECTED, kindOf { hub.submitSpeed(SpeedItem("45ad04f4d3e9dc90", 400.0)) })
    }

    @Test fun speedsTile404IsEmpty() = runTest {
        server.enqueue(code(404)); assertEquals(emptyList<TileSpeed>(), hub.speedsInTile(Tile12(1, 2)))
    }

    @Test fun speedsTileParses() = runTest {
        // A v1 hub sends way_id/index only; a v2 hub sends the key, plus way_id/index for its own bundle's segments.
        server.enqueue(ok("""[{"way_id":7,"index":1,"speed_kmh":23},{"segment":"45ad04f4d3e9dc90","speed_kmh":30},""" +
            """{"segment":"e47bc9f5353369c2","way_id":8,"index":0,"speed_kmh":12}]"""))
        assertEquals(
            listOf(TileSpeed(wayId = 7, index = 1, speedKmh = 23), TileSpeed("45ad04f4d3e9dc90", speedKmh = 30),
                TileSpeed("e47bc9f5353369c2", 8, 0, 12)),
            hub.speedsInTile(Tile12(1, 2)),
        )
    }

    @Test fun rateLimited() = runTest {
        server.enqueue(code(429)); assertEquals(HubException.Kind.RATE_LIMITED, kindOf { hub.reportsInTile(Tile12(1, 2)) })
    }

    @Test fun badBody() = runTest {
        server.enqueue(ok("<html>")); assertEquals(HubException.Kind.BAD_RESPONSE, kindOf { hub.reportsInTile(Tile12(1, 2)) })
    }

    @Test fun unreachable() = runTest {
        server.close(); assertEquals(HubException.Kind.UNREACHABLE, kindOf { hub.reportsInTile(Tile12(1, 2)) })
        assertTrue(true)
    }
}
