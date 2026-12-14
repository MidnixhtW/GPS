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

    @Test fun fetchesByVersion() = runTest {
        server.enqueue(ok(res("place-tile.json")))
        val found = PoiTileFetcher(OkHttpClient()).places(server.url("/places").toString(), Tile12(1, 2))
        assertEquals(5, (found as PoiFetch.Found).places.size)
        assertEquals("/places/12/1/2.json", server.takeRequest().url.encodedPath)
    }

    @Test fun nothingIsKeptBetweenCallsSoEachTripAsksItsWholePlan() = runTest {
        repeat(2) { server.enqueue(ok(res("place-tile.json"))) }
        val f = PoiTileFetcher(OkHttpClient())
        val base = server.url("/places").toString()
        f.places(base, Tile12(1, 2))
        f.places(base, Tile12(1, 2))
        assertEquals(2, server.requestCount)
    }

    @Test fun missingTileIsAnEmptyResult() = runTest {
        server.enqueue(code(404))
        assertEquals(PoiFetch.Found(emptyList()), PoiTileFetcher(OkHttpClient()).places(server.url("/p").toString(), Tile12(1, 2)))
    }

    @Test fun malformedTileIsBadNotEmpty() = runTest {
        server.enqueue(ok("{not json"))
        assertEquals(PoiFetch.Bad, PoiTileFetcher(OkHttpClient()).places(server.url("/p").toString(), Tile12(1, 2)))
    }

    @Test fun serverErrorIsUnreachable() = runTest {
        server.enqueue(code(503))
        assertEquals(PoiFetch.Unreachable, PoiTileFetcher(OkHttpClient()).places(server.url("/p").toString(), Tile12(1, 2)))
    }

    @Test fun networkFailureIsUnreachable() = runTest {
        val base = server.url("/p").toString()
        server.close()
        assertEquals(PoiFetch.Unreachable, PoiTileFetcher(OkHttpClient()).places(base, Tile12(1, 2)))
    }

    @Test fun cameraDirectionIsRead() {
        val json = """{"places":[{"k":"speed_camera","lat":33.75,"lon":-84.39,"d":90},{"k":"speed_camera","lat":33.75,"lon":-84.39,"d":400},{"k":"speed_camera","lat":33.75,"lon":-84.39}]}"""
        assertEquals(listOf(90, null, null), parsePoiTile(json).map { it.dirDeg })
    }
}
