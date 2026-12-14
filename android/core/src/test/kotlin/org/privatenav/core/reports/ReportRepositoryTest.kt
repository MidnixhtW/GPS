package org.privatenav.core.reports

import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline
import org.privatenav.core.geo.Tile12
import org.privatenav.core.hub.HubClient
import org.privatenav.core.hub.Report
import org.privatenav.core.hub.ReportSource
import org.privatenav.core.hub.ReportType
import org.privatenav.core.server.ServerHealth
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

class ReportRepositoryTest {
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private var body = "[]"
    private var now = 0L
    private val health = ServerHealth()
    private lateinit var repo: ReportRepository

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return MockResponse.Builder().body(body).build()
            }
        }
        server.start()
        val hub = HubClient(OkHttpClient(), server.url("/").toString())
        repo = ReportRepository({ hub }, health, { now }, Random(3))
    }

    @After fun stop() = server.close()

    /** A line spanning exactly two zoom-12 tiles. */
    private fun twoTileLine(): Polyline {
        val t = Tile12.of(LatLng(33.749, -84.388)).bbox()
        val y = t.center.lat
        return Polyline(listOf(LatLng(y, t.center.lon), LatLng(y, t.maxLon + (t.maxLon - t.minLon) / 2)))
    }

    @Test fun oneRequestPerTile() = runTest {
        repo.refreshForRoute(twoTileLine())
        assertEquals(5, requests.size)
        requests.forEach { r ->
            assertEquals("/v1/reports", r.url.encodedPath)
            assertEquals(setOf("tile"), r.url.queryParameterNames)
            assertTrue(r.url.queryParameter("tile")!!.matches(Regex("12/\\d+/\\d+")))
            assertEquals("GET", r.method)
        }
        assertEquals(5, requests.map { it.url.queryParameter("tile") }.toSet().size)
    }

    @Test fun cachedTilesNotRefetched() = runTest {
        repo.refreshForRoute(twoTileLine())
        val first = requests.size
        now += 179_000
        repo.refreshForRoute(twoTileLine())
        val routeTiles = Tile12.along(twoTileLine()).size
        // Route tiles are cached; any new requests can only be fresh decoys.
        assertTrue(requests.size - first <= TilePlanner.decoyCount(routeTiles))
        val again = requests.drop(first).map { it.url.queryParameter("tile") }
        assertTrue(again.none { p -> Tile12.along(twoTileLine()).any { it.path == p } })
    }

    @Test fun mergesById() = runTest {
        body = """[{"id":"x","type":"crash","lat":33.749,"lon":-84.388,"source":"user","created_minute":0,"last_confirmed_minute":0}]"""
        repo.refreshForRoute(twoTileLine())
        assertEquals(listOf("x"), repo.reports.value.map { it.id })
    }

    @Test fun ownReportShownUntilTtl() = runTest {
        repo.addOwn(Report("mine", ReportType.CRASH, 1.0, 1.0, ReportSource.USER, 0, 0))
        now = 119 * 60_000L
        repo.refreshForRoute(twoTileLine())
        assertTrue(repo.reports.value.any { it.id == "mine" })
        assertEquals(setOf("mine"), repo.ownIds.value)
        now = 121 * 60_000L
        repo.refreshForRoute(twoTileLine())
        assertFalse(repo.reports.value.any { it.id == "mine" })
    }

    @Test fun closureOwnReportLasts4h() = runTest {
        repo.addOwn(Report("c", ReportType.CLOSED, 1.0, 1.0, ReportSource.USER, 0, 0))
        now = 200 * 60_000L
        repo.refreshForRoute(twoTileLine())
        assertTrue(repo.reports.value.any { it.id == "c" })
    }

    @Test fun unreachableMarksHealth() = runTest {
        server.close()
        repo.refreshForRoute(twoTileLine())
        now += 200_000
        repo.refreshForRoute(twoTileLine())
        assertFalse(health.reachable.value)
    }

    @Test fun viewportUsesNoDecoysAndCapsTiles() = runTest {
        val b = Tile12.of(LatLng(33.749, -84.388)).bbox()
        repo.refreshForViewport(b.copy(minLon = b.minLon + 0.001, maxLon = b.maxLon - 0.001, minLat = b.minLat + 0.001, maxLat = b.maxLat - 0.001))
        assertEquals(1, requests.size)
        repo.refreshForViewport(org.privatenav.core.geo.BBox(-85.0, 33.0, -84.0, 34.0))
        assertEquals(1, requests.size)
    }

    private fun tilesOf(rs: List<RecordedRequest>) = rs.filter { it.url.encodedPath == "/v1/reports" }.map { it.url.queryParameter("tile")!! }

    @Test fun decoysAreChosenOncePerTripAndReused() = runTest {
        repo.beginTrip()
        repo.refreshForRoute(twoTileLine())
        val first = tilesOf(requests).toSet()
        requests.clear()
        now += 181_000 // cache expired: every tile is asked again
        repo.refreshForRoute(twoTileLine())
        val second = tilesOf(requests).toSet()
        assertEquals(first, second)
    }

    @Test fun newTripDrawsNewDecoys() = runTest {
        val seen = mutableSetOf<Set<String>>()
        repeat(4) {
            repo.beginTrip()
            requests.clear()
            now += 181_000
            repo.refreshForRoute(twoTileLine())
            seen += tilesOf(requests).toSet()
        }
        assertTrue(seen.size > 1)
    }

    @Test fun shorterRemainingRouteKeepsASubsetOfTheSameDecoys() = runTest {
        repo.beginTrip()
        val line = twoTileLine()
        repo.refreshForRoute(line)
        val first = tilesOf(requests).toSet()
        requests.clear()
        now += 181_000
        repo.refreshForRoute(line.slice(line.lengthM * 0.9, line.lengthM))
        assertTrue(first.containsAll(tilesOf(requests)))
    }

    @Test fun routeTrafficUsesTheSameTilePlan() = runTest {
        val asked = CopyOnWriteArrayList<Tile12>()
        val r = ReportRepository({ HubClient(OkHttpClient(), server.url("/").toString()) }, health, { now }, Random(3),
            routeTraffic = { t -> asked += t; emptyList() })
        r.beginTrip()
        r.refreshForRoute(twoTileLine())
        assertEquals(tilesOf(requests).toSet(), asked.map { it.path }.toSet())
    }

    @Test fun placesFollowTheReportTilePlan() = runTest {
        val asked = ArrayList<Tile12>()
        val poi = org.privatenav.core.poi.Poi(org.privatenav.core.poi.PoiKind.FUEL, LatLng(33.75, -84.39), null, null, emptyList())
        val hub = HubClient(OkHttpClient(), server.url("/").toString())
        val r = ReportRepository({ hub }, health, { now }, Random(3), routePlaces = { t -> asked += t; listOf(poi) })
        r.refreshForRoute(twoTileLine())
        val reportTiles = requests.map { it.url.queryParameter("tile") }
        // Same tiles, same order, as the report requests: places add no request pattern of their own.
        assertEquals(reportTiles, asked.map { it.path })
        assertEquals(listOf(poi), r.places.value)
        r.beginTrip()
        assertTrue(r.places.value.isEmpty())
    }
}
