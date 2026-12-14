package org.privatenav.core.poi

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
import org.privatenav.core.testing.ok
import org.privatenav.core.testing.res

class PoiTilesTest {
    private val server = MockWebServer()
    @Before fun start() = server.start()
    @After fun stop() = server.close()

    @Test fun parsesPlaceTileAndSkipsUnknownKinds() {
        val places = parsePoiTile(res("place-tile.json"))
        assertEquals(
            listOf(PoiKind.FUEL, PoiKind.CHARGING, PoiKind.PARKING, PoiKind.SPEED_CAMERA, PoiKind.RED_LIGHT_CAMERA),
            places.map { it.kind },
        )
        assertEquals(Poi(PoiKind.FUEL, LatLng(33.75123, -84.38988), "Peach Fuel", null, emptyList()), places[0])
        assertEquals(listOf("ccs", "type2"), places[1].sockets)
        assertEquals(50, places[3].maxKmh)
    }

    @Test fun fetchesByVersionAndCaches() = runTest {
        server.enqueue(ok(res("place-tile.json")))
        val cache = PoiTileCache(OkHttpClient())
        val base = server.url("/places").toString()
        assertEquals(5, cache.places(base, Tile12(1, 2)).size)
        assertEquals(5, cache.places(base, Tile12(1, 2)).size)
        assertEquals(1, server.requestCount)
        assertEquals("/places/12/1/2.json", server.takeRequest().url.encodedPath)
    }

    @Test fun missingTileIsEmpty() = runTest {
        server.enqueue(code(404))
        assertTrue(PoiTileCache(OkHttpClient()).places(server.url("/p").toString(), Tile12(1, 2)).isEmpty())
    }

    @Test fun malformedTileIsEmpty() = runTest {
        server.enqueue(ok("{not json"))
        assertTrue(PoiTileCache(OkHttpClient()).places(server.url("/p").toString(), Tile12(1, 2)).isEmpty())
    }

    @Test fun failuresAreRememberedFor60Seconds() = runTest {
        repeat(3) { server.enqueue(code(503)) }
        var now = 0L
        val cache = PoiTileCache(OkHttpClient(), nowMs = { now })
        val base = server.url("/p").toString()
        repeat(5) { assertTrue(cache.places(base, Tile12(1, 2)).isEmpty()); now += 1_000 }
        assertEquals(1, server.requestCount)
        now += PoiTileCache.FAILURE_TTL_MS
        cache.places(base, Tile12(1, 2))
        assertEquals(2, server.requestCount)
    }
}
