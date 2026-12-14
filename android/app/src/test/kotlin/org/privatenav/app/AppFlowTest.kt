package org.privatenav.app

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.testing.FakeDriveSource
import org.privatenav.app.testing.FakeHub
import org.privatenav.app.testing.FakePlayer
import org.privatenav.app.testing.FakeRouteSource
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.idle
import org.privatenav.app.testing.summary
import org.privatenav.app.testing.testGraph
import org.privatenav.app.testing.reply
import org.privatenav.app.testing.testServer
import org.privatenav.app.ui.map.MapViewModel
import org.privatenav.app.ui.nav.NavigationViewModel
import org.privatenav.app.ui.preview.RoutePreviewViewModel
import org.privatenav.app.ui.search.ResultRow
import org.privatenav.app.ui.search.SearchViewModel
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline
import org.privatenav.core.nav.PromptKind
import org.privatenav.core.places.Place
import org.privatenav.core.places.PlaceKind
import org.privatenav.core.search.SearchResult
import org.privatenav.core.speeds.Fix
import org.robolectric.RobolectricTestRunner

/**
 * Audit C1 / build C1, I2-I4: every screen's view models belong to its stack entry and are cleared when the
 * entry leaves the stack. These tests drive the router and the per-entry stores the way AppContent does.
 */
@RunWith(RobolectricTestRunner::class)
class AppFlowTest {
    private val hub = FakeHub()
    private var now = 1_000_000_000L
    private val graph = testGraph(nowMs = { now })
    private val stores = EntryStores()
    private val router = AppRouter(Screen.Map, stores)
    private val start = LatLng(33.740, -84.388)
    private val inside = LatLng(33.75, -84.388)
    private val outside = LatLng(35.5, -84.388)
    private val a = Place("a", "Stop A", null, LatLng(33.76, -84.388), PlaceKind.RECENT)
    private val b = Place("b", "Piedmont Park", null, LatLng(33.785, -84.373), PlaceKind.RECENT)
    private val routes = FakeRouteSource(graph).apply { routes = listOf(summary(listOf(start, b.at), 900.0)) }
    private val player = FakePlayer()
    private var drive = FakeDriveSource(Polyline(listOf(start, b.at)))

    init {
        runBlocking { graph.serverRepository.add(testServer(base = hub.base), makePrimary = true) }
    }

    @After fun close() = hub.close()

    private fun top() = router.currentEntry

    private fun nav(): NavigationViewModel = stores.get(top().id, "nav", NavigationViewModel::class) {
        NavigationViewModel(graph, drive, routes, nowMs = { now }, player = player, tickMs = 0, recheckMs = 0,
            onExit = { router.replaceAll(Screen.Map) }).also { it.start() }
    }

    private fun preview(): RoutePreviewViewModel {
        val dest = (top().screen as Screen.Preview).destination
        return stores.get(top().id, "preview", RoutePreviewViewModel::class) {
            RoutePreviewViewModel(graph, routes, dest, onGo = { _, _ -> router.replaceAll(Screen.Map); router.go(Screen.Navigating) }, here = { start })
        }
    }

    private fun search(): SearchViewModel {
        val pick = (top().screen as Screen.Search).pickStop
        return stores.get(top().id, "search", SearchViewModel::class) { SearchViewModel(graph, router, debounceMs = 0, pickStop = pick) }
    }

    private fun map(): MapViewModel = stores.get(top().id, "map", MapViewModel::class) { MapViewModel(graph) }

    private fun NavigationViewModel.fix(at: LatLng) {
        now += 1_000
        runBlocking { onFix(Fix(at, 14.0, 0.0, 5.0, now)) }
        idle()
    }

    @Test fun twoTripsInARow() {
        router.go(Screen.Navigating)
        val first = nav()
        drive.drive.value = drive.drive.value.copy(arrived = true)
        idle()
        assertTrue(first.state.value.arrived)
        first.done()
        assertEquals(Screen.Map, router.current)
        assertFalse("trip 1's view model is cleared", first.viewModelScope.isActive)

        drive = FakeDriveSource(Polyline(listOf(start, b.at)))
        router.go(Screen.Navigating)
        val second = nav()
        assertNotSame(first, second)
        assertFalse(second.state.value.arrived)
        // Trip 2's logic runs: leaving the area prompts.
        second.fix(inside)
        repeat(3) { second.fix(outside) }
        assertEquals(PromptKind.LEFT_AREA, second.state.value.prompt?.kind)
    }

    @Test fun resumeAfterEndPreviewsTheStopsLeftWithFreshRoutes() {
        graph.tripStops.value = listOf(a, b)
        router.go(Screen.Navigating)
        drive.stops = listOf(b.at) // stop A already reached
        nav().end()
        assertEquals(listOf(b), graph.endedTrip.value)
        assertEquals("Resume gets only the stops still ahead", listOf(b), graph.tripStops.value)

        val m = map()
        val dest = m.resume()!!
        router.go(Screen.Preview(dest))
        val p = preview()
        p.start()
        awaitTrue { p.state.value.cards.isNotEmpty() }
        assertEquals(listOf(b), p.state.value.stops)
        assertEquals(listOf(listOf(b.at)), routes.stopsSeen)
        assertNull(graph.endedTrip.value)
    }

    @Test fun sameDestinationTwiceIsRoutedAgain() {
        router.go(Screen.Preview(b))
        val first = preview()
        first.start()
        awaitTrue { first.state.value.cards.isNotEmpty() }
        router.back()
        assertFalse(first.viewModelScope.isActive)
        router.go(Screen.Preview(b))
        val second = preview()
        assertNotSame(first, second)
        second.start()
        awaitTrue { second.state.value.cards.isNotEmpty() }
        assertEquals(2, routes.calls)
    }

    @Test fun rotationKeepsTheSameViewModel() {
        router.go(Screen.Preview(b))
        assertSame(preview(), preview())
    }

    @Test fun backingOutOfAddStopDoesNotHijackLaterSearches() {
        router.go(Screen.Preview(b))
        val p = preview()
        p.requestStop()
        router.go(Screen.Search(pickStop = true))
        search()
        router.back() // no pick
        assertNull(graph.stopPicker.value)
        router.back() // leave preview too
        router.go(Screen.Search())
        val row = ResultRow(SearchResult("Cafe", null, LatLng(33.77, -84.39)), null, outside = false)
        search().pick(row)
        assertTrue(router.current is Screen.Preview)
        assertEquals("Cafe", (router.current as Screen.Preview).destination.name)
        assertEquals(listOf(b), p.state.value.stops)
    }

    @Test fun pickingAStopAddsItAndReturnsToPreview() {
        router.go(Screen.Preview(b))
        val p = preview()
        p.requestStop()
        router.go(Screen.Search(pickStop = true))
        search().pick(ResultRow(SearchResult("Cafe", null, LatLng(33.77, -84.39)), null, outside = false))
        assertTrue(router.current is Screen.Preview)
        assertSame(p, preview())
        assertEquals(listOf("Cafe", "Piedmont Park"), p.state.value.stops.map { it.name })
    }

    @Test fun tripEndedExpiresAfter8Seconds() {
        map()
        graph.tripStops.value = listOf(b)
        graph.endedTrip.value = listOf(b)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(7_000, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(listOf(b), graph.endedTrip.value)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(1_100, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertNull(graph.endedTrip.value)
        assertTrue(graph.tripStops.value.isEmpty())
    }

    /** Owner audit R1: a new trip started inside the 8 s window must not bring back the old "Trip ended". */
    @Test fun newTripWithin8SecondsOfEndShowsNoStaleTripEnded() {
        graph.tripStops.value = listOf(a, b)
        router.go(Screen.Navigating)
        nav().end()
        assertEquals(Screen.Map, router.current)
        assertTrue(map().state.value.tripEnded)

        // Within 8 s: a new destination, Go, drive, arrive.
        val c = Place("c", "Cafe", null, LatLng(33.77, -84.39), PlaceKind.RECENT)
        router.go(Screen.Preview(c))
        val p = preview()
        p.start()
        awaitTrue { p.state.value.cards.isNotEmpty() }
        assertEquals("trip 1's stops are not carried into trip 2", listOf(c), p.state.value.stops)
        drive = FakeDriveSource(Polyline(listOf(start, c.at)))
        p.go()
        assertNull("Go drops the ended trip", graph.endedTrip.value)
        val second = nav()
        drive.drive.value = drive.drive.value.copy(arrived = true)
        idle()
        assertTrue(second.state.value.arrived)
        second.done()

        assertEquals(Screen.Map, router.current)
        idle()
        assertFalse("no stale Trip ended after trip 2", map().state.value.tripEnded)
        assertNull(graph.endedTrip.value)
        assertTrue(graph.tripStops.value.isEmpty())
        assertNull(map().resume())
    }

    /** Owner audit R1: arriving drops any ended trip still in memory, however the trip was started. */
    @Test fun arrivingClearsAnEndedTrip() {
        router.go(Screen.Navigating)
        val n = nav()
        graph.endedTrip.value = listOf(a, b)
        graph.tripStops.value = listOf(a, b)
        drive.drive.value = drive.drive.value.copy(arrived = true)
        idle()
        assertTrue(n.state.value.arrived)
        assertNull(graph.endedTrip.value)
        assertTrue(graph.tripStops.value.isEmpty())
    }

    // --- Task 37: segments, places and cameras from the pack --------------------------------------------------------

    private val segShape = listOf(start, LatLng(33.745, -84.388))
    private val segKey = org.privatenav.core.speeds.SegmentKey.of(4242, segShape)

    /** A data.sqlite with one segment on the route's first tile and one fuel station there. */
    private fun dataDb(): ByteArray = org.privatenav.core.testing.FixtureData.bytes(
        listOf(org.privatenav.core.testing.FixtureData.Seg(segKey, 4242, 0, 99, "primary", segShape)),
        listOf(org.privatenav.core.testing.FixtureData.Place("fuel", LatLng(33.741, -84.388), "Pack Gas")),
    )

    private fun installPack(bbox: List<Double>, cameras: Boolean = true) {
        val fx = org.privatenav.core.testing.FixturePacks()
        var b = fx.pack(bbox = bbox, raw = mapOf("data" to dataDb()))
        if (!cameras) {
            val bytes = b.manifestBytes.decodeToString().replace(""""camera_alerts":true""", """"camera_alerts":false""").encodeToByteArray()
            b = org.privatenav.core.testing.FixturePacks.Built(
                org.privatenav.core.pack.PackFormat.parseManifest(bytes), bytes, fx.sign(bytes), b.assets, b.entry,
            )
        }
        org.privatenav.app.testing.installFixturePack(graph.packStore, fx, b)
    }

    private val atlantaPack = listOf(-84.6, 33.5, -84.2, 34.0)
    private val savannahPack = listOf(-81.3, 31.9, -80.9, 32.2)

    /** A trip and the map: route tiles (plus decoys), the speed matcher, and the viewport's traffic. */
    private fun driveAndLook() {
        runBlocking { graph.serverRepository.add(testServer(base = hub.base, segments = true, places = true), makePrimary = true) }
        hub.answer = { r ->
            if (r.url.encodedPath == "/v1/speeds") reply(200, """[{"segment":"$segKey","speed_kmh":5}]""") else reply(200, "[]")
        }
        graph.gps.lastFix = start
        runBlocking { graph.reportRepository.refreshForRoute(Polyline(listOf(start, b.at))) }
        router.go(Screen.Navigating)
        val n = nav()
        n.fix(start); n.fix(LatLng(33.742, -84.388))
        val m = map()
        m.onViewport(org.privatenav.core.geo.BBox(-84.39, 33.739, -84.386, 33.746))
        org.privatenav.app.testing.pass(300)
    }

    @Test fun insidePackNoSegmentOrPlaceRequests() {
        installPack(atlantaPack)
        driveAndLook()
        val paths = hub.paths.toList()
        assertTrue(paths.toString(), paths.isNotEmpty())
        assertTrue(paths.toString(), paths.all { it.startsWith("/v1/reports?") || it.startsWith("/v1/speeds?") })
        // The pack's own rows were used: its place along the route, and the hub's key speed on its segment.
        assertTrue(graph.reportRepository.places.value.any { it.name == "Pack Gas" })
        assertTrue(graph.reportRepository.traffic.value.isNotEmpty())
        // Speed reads still go out for the route's tiles plus decoys, the same tiles as the route's report reads.
        val reportTiles = paths.filter { it.startsWith("/v1/reports?") }.toSet()
        val speedTiles = paths.filter { it.startsWith("/v1/speeds?") }.map { it.replace("/v1/speeds?", "/v1/reports?") }.toSet()
        assertTrue("$reportTiles vs $speedTiles", reportTiles.size > 1 && speedTiles.containsAll(reportTiles))
    }

    @Test fun outsidePackUsesServerTiles() {
        installPack(savannahPack)
        driveAndLook()
        val paths = hub.paths.toList()
        assertTrue(paths.toString(), paths.any { it.startsWith("/segments/") })
        assertTrue(paths.toString(), paths.any { it.startsWith("/places/") })
        assertTrue(graph.reportRepository.places.value.none { it.name == "Pack Gas" })
    }

    @Test fun cameraAlertsOfferedByPackFeature() {
        // The server says no; inside a pack, the pack decides.
        runBlocking { graph.serverRepository.add(testServer(base = hub.base, cameras = false), makePrimary = true) }
        installPack(atlantaPack, cameras = true)
        assertEquals(org.privatenav.app.CameraOffer(true, "Georgia"), graph.cameraOffer(start))
        assertFalse("still off by default", graph.settings.value.cameraAlerts)
        // Outside every pack the server's answer stands.
        assertEquals(org.privatenav.app.CameraOffer(false, "Georgia Community"), graph.cameraOffer(LatLng(34.3, -84.9)))
    }

    @Test fun cameraAlertsNotOfferedByAPackThatSaysNo() {
        runBlocking { graph.serverRepository.add(testServer(base = hub.base, cameras = true), makePrimary = true) }
        installPack(atlantaPack, cameras = false)
        assertEquals(org.privatenav.app.CameraOffer(false, "Georgia"), graph.cameraOffer(start))
        // With no position known, the map shown in Settings decides.
        assertEquals(org.privatenav.app.CameraOffer(false, "Georgia"), graph.cameraOffer(null))
    }

    @Test fun externalStopLeavesTheDrivingScreen() {
        router.go(Screen.Navigating)
        nav()
        drive.drive.value = drive.drive.value.copy(navigating = false)
        idle()
        assertEquals(Screen.Map, router.current)
    }
}
