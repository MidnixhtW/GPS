package org.privatenav.core.speeds

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Tile12
import org.privatenav.core.testing.code
import org.privatenav.core.testing.encodePolyline6
import org.privatenav.core.testing.ok
import org.privatenav.core.testing.res

class SegmentTilesTest {
    private val server = MockWebServer()
    @Before fun start() = server.start()
    @After fun stop() = server.close()

    @Test fun parsesSegmentTile() {
        val segs = parseSegmentTile(res("segment-tile.json"))
        assertEquals(SegmentId(100, 0), segs.first().id)
        assertEquals("residential", segs.first().roadClass)
        assertEquals(3, segs.size)
    }

    @Test fun encoderRoundTrips() {
        val pts = listOf(LatLng(33.749, -84.388), LatLng(33.75, -84.38))
        assertEquals(pts, org.privatenav.core.geo.decodePolyline6(encodePolyline6(pts)))
    }

    @Test fun fetchesByVersionAndCaches() = runTest {
        server.enqueue(ok(res("segment-tile.json")))
        val cache = SegmentTileCache(OkHttpClient())
        val base = server.url("/segments").toString()
        assertEquals(3, cache.segments(base, "v1", Tile12(1, 2)).size)
        assertEquals(3, cache.segments(base, "v1", Tile12(1, 2)).size)
        assertEquals(1, server.requestCount)
        assertEquals("/segments/v1/12/1/2.json", server.takeRequest().url.encodedPath)
    }

    @Test fun missingTileIsEmpty() = runTest {
        server.enqueue(code(404))
        assertTrue(SegmentTileCache(OkHttpClient()).segments(server.url("/s").toString(), "v1", Tile12(1, 2)).isEmpty())
    }

    @Test fun failuresAreCachedFor60Seconds() = runTest {
        repeat(3) { server.enqueue(code(503)) }
        var now = 0L
        val cache = SegmentTileCache(OkHttpClient(), nowMs = { now })
        val base = server.url("/s").toString()
        repeat(5) { assertTrue(cache.segments(base, "v1", Tile12(1, 2)).isEmpty()); now += 1_000 }
        assertEquals(1, server.requestCount)
        now += SegmentTileCache.FAILURE_TTL_MS
        cache.segments(base, "v1", Tile12(1, 2))
        assertEquals(2, server.requestCount)
    }

    @Test fun cachedOnlyNeverTouchesTheNetwork() = runTest {
        server.enqueue(ok(res("segment-tile.json")))
        val cache = SegmentTileCache(OkHttpClient())
        val base = server.url("/segments").toString()
        assertEquals(null, cache.cached(base, "v1", Tile12(1, 2)))
        assertEquals(0, server.requestCount)
        cache.segments(base, "v1", Tile12(1, 2))
        assertEquals(3, cache.cached(base, "v1", Tile12(1, 2))!!.size)
    }
}
