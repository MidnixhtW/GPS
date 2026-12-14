package org.privatenav.app.ui.preview

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.routing.RouteSummary
import org.privatenav.app.testing.FakeHub
import org.privatenav.app.testing.FakeRouteSource
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.reply
import org.privatenav.app.testing.summary
import org.privatenav.app.testing.testGraph
import org.privatenav.app.testing.testServer
import org.privatenav.app.ui.theme.PrivateNavTheme
import org.privatenav.core.geo.LatLng
import org.privatenav.core.hub.HubException
import org.privatenav.core.places.Place
import org.privatenav.core.places.PlaceKind
import org.privatenav.core.routing.RouteOptions
import org.privatenav.core.routing.ValhallaOptions
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoutePreviewTest {
    @get:Rule val compose = createComposeRule()

    private val start = LatLng(33.749, -84.388)
    private val end = LatLng(33.785, -84.373)
    private val lineA = listOf(start, LatLng(33.767, -84.388), end)
    private val lineB = listOf(start, LatLng(33.749, -84.373), end)
    private var reportsJson = "[]"
    private val hub = FakeHub { r -> if (r.url.encodedPath == "/v1/reports") reply(200, reportsJson) else reply(404) }
    private val graph = testGraph()
    private val fake = FakeRouteSource(graph)
    private var started: RouteSummary? = null
    private val dest = Place("d", "Piedmont Park", null, end, PlaceKind.RECENT)

    private fun place(i: Int) = Place("p$i", "Stop $i", null, LatLng(33.7 + i * 0.01, -84.4), PlaceKind.RECENT)

    private fun vm(coverage: String? = null): RoutePreviewViewModel {
        runBlocking {
            val s = if (coverage == null) testServer(base = hub.base) else testServer(base = hub.base, coverage = coverage)
            graph.serverRepository.add(s, makePrimary = true)
        }
        return RoutePreviewViewModel(graph, fake, dest, onGo = { r, _ -> started = r }, here = { start })
    }

    private fun RoutePreviewViewModel.loadAndWait() {
        load()
        awaitTrue { !state.value.loading && !state.value.refreshing && (state.value.cards.isNotEmpty() || state.value.error != null) }
    }

    @After fun close() = hub.close()

    private fun report(id: String, type: String, at: LatLng) =
        """{"id":"$id","type":"$type","lat":${at.lat},"lon":${at.lon},"source":"user","created_minute":1,"last_confirmed_minute":1}"""

    @Test fun cardsTaggedAndSorted() {
        val vm = vm()
        fake.routes = listOf(summary(lineA, 900.0), summary(lineB, 720.0))
        vm.loadAndWait()
        with(vm.state.value) {
            assertEquals(listOf(12, 15), cards.map { it.minutes })
            assertEquals("Fastest", cards[0].tag)
            assertEquals("+3 min", cards[1].tag)
        }
    }

    @Test fun closureTriggersSecondRequest() {
        reportsJson = "[${report("c1", "closed", LatLng(33.749, -84.380))}]"
        val vm = vm()
        fake.routes = listOf(summary(lineB, 600.0), summary(lineA, 700.0))
        vm.loadAndWait()
        assertEquals(2, fake.calls)
        assertTrue(fake.closuresSeen[0].isEmpty())
        assertEquals(listOf(LatLng(33.749, -84.380)), fake.closuresSeen[1])
        val opts = ValhallaOptions.build(RouteOptions(), fake.closuresSeen[1], graph.settings.value.units, 1).toString()
        assertTrue(opts.contains("exclude_polygons"))
    }

    @Test fun reportChips() {
        reportsJson = "[${report("x1", "crash", LatLng(33.749, -84.380))}]"
        val vm = vm()
        fake.routes = listOf(summary(lineB, 600.0), summary(lineA, 700.0))
        vm.loadAndWait()
        assertEquals(listOf("1 crash reported"), vm.state.value.cards[0].chips)
        assertEquals(listOf("No reports."), vm.state.value.cards[1].chips)
    }

    /** Owner audit R4: the options sheet has a scrim, and system back closes the sheet before leaving preview. */
    @Test fun backClosesOptionsSheetFirst() {
        val vm = vm()
        fake.routes = listOf(summary(lineA, 600.0))
        vm.loadAndWait()
        var leftPreview = 0
        var dispatcher: androidx.activity.OnBackPressedDispatcher? = null
        compose.setContent {
            dispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            // Stands in for MainActivity's router back handler, registered before the screen.
            androidx.activity.compose.BackHandler { leftPreview++ }
            PrivateNavTheme(false) { RoutePreviewScreen(vm, { Box(it) }, { leftPreview++ }, {}, {}) }
        }
        compose.onNodeWithContentDescription("Route options").performClick()
        compose.onNodeWithText("Avoid tolls").assertIsDisplayed()
        compose.onNodeWithTag("options-scrim").assertExists()

        compose.runOnIdle { dispatcher!!.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithText("Avoid tolls").assertDoesNotExist()
        assertEquals("back only closed the sheet", 0, leftPreview)

        compose.runOnIdle { dispatcher!!.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, leftPreview)
    }

    @Test fun tappingTheScrimClosesOptionsSheet() {
        val vm = vm()
        fake.routes = listOf(summary(lineA, 600.0))
        vm.loadAndWait()
        compose.setContent { PrivateNavTheme(false) { RoutePreviewScreen(vm, { Box(it) }, {}, {}, {}) } }
        compose.onNodeWithContentDescription("Route options").performClick()
        compose.onNodeWithTag("options-scrim").performTouchInput { click(androidx.compose.ui.geometry.Offset(10f, 10f)) }
        compose.waitForIdle()
        compose.onNodeWithText("Avoid tolls").assertDoesNotExist()
    }

    /** Owner audit R5: with approximate location only, preview says precise location is needed. */
    @Test fun approximateOnlyPreviewAsksForPreciseLocation() {
        vm()
        org.robolectric.Shadows.shadowOf(graph.app).grantPermissions(android.Manifest.permission.ACCESS_COARSE_LOCATION)
        val vm = RoutePreviewViewModel(graph, fake, dest, onGo = { _, _ -> }, here = { null })
        vm.loadAndWait()
        assertEquals(PreviewError.NO_LOCATION, vm.state.value.error)
        compose.setContent { PrivateNavTheme(false) { RoutePreviewScreen(vm, { Box(it) }, {}, {}, {}) } }
        compose.onNodeWithText("Precise location is off. Turn it on in settings to get directions.").assertIsDisplayed()
        compose.onNodeWithText("Location is off. Turn it on to get directions.").assertDoesNotExist()
    }

    @Test fun outsideBanner() {
        // Coverage covering only the southern half of the route.
        val half = """{"type":"Polygon","coordinates":[[[-85.0,33.0],[-84.0,33.0],[-84.0,33.76],[-85.0,33.76],[-85.0,33.0]]]}"""
        val vm = vm(coverage = half)
        fake.routes = listOf(summary(lineA, 600.0))
        vm.loadAndWait()
        assertTrue(vm.state.value.outside)
        compose.setContent { PrivateNavTheme(false) { RoutePreviewScreen(vm, { Box(it) }, {}, {}, {}) } }
        compose.onNodeWithText("Part of this trip is outside Georgia Community's area").assertExists()
    }

    /** P2 review minor 10: a route from the phone's map keeps rerouting past the hub's edge; only reports and traffic stop. */
    @Test fun outsideBannerForALocalRoute() {
        org.privatenav.app.testing.installFixturePack(graph.packStore, org.privatenav.core.testing.FixturePacks())
        awaitTrue { graph.packManager.registry.value.packs.isNotEmpty() }
        val half = """{"type":"Polygon","coordinates":[[[-85.0,33.0],[-84.0,33.0],[-84.0,33.76],[-85.0,33.76],[-85.0,33.0]]]}"""
        val vm = vm(coverage = half)
        fake.routes = listOf(summary(lineA, 600.0))
        vm.loadAndWait()
        assertTrue(vm.state.value.outside)
        compose.setContent { PrivateNavTheme(false) { RoutePreviewScreen(vm, { Box(it) }, {}, {}, {}) } }
        compose.onNodeWithText("Part of this trip is outside Georgia Community's area").assertExists()
        compose.onNodeWithText("Directions and rerouting keep working there, from your map on this phone. Reports and traffic stop at the edge.").assertExists()
        compose.onNodeWithText("Directions keep working there. Reports, traffic and rerouting stop at the edge.").assertDoesNotExist()
    }

    @Test fun outsideBannerForAServerRouteKeepsV1Copy() {
        val half = """{"type":"Polygon","coordinates":[[[-85.0,33.0],[-84.0,33.0],[-84.0,33.76],[-85.0,33.76],[-85.0,33.0]]]}"""
        val vm = vm(coverage = half)
        fake.routes = listOf(summary(lineA, 600.0))
        vm.loadAndWait()
        compose.setContent { PrivateNavTheme(false) { RoutePreviewScreen(vm, { Box(it) }, {}, {}, {}) } }
        compose.onNodeWithText("Directions keep working there. Reports, traffic and rerouting stop at the edge.").assertExists()
    }

    @Test fun insideHasNoBanner() {
        val vm = vm()
        fake.routes = listOf(summary(lineA, 600.0))
        vm.loadAndWait()
        assertFalse(vm.state.value.outside)
    }

    @Test fun serverErrorCopy() {
        val vm = vm()
        fake.fail = HubException(HubException.Kind.UNREACHABLE)
        vm.loadAndWait()
        assertEquals(PreviewError.SERVER_DIDNT_ANSWER, vm.state.value.error)
        compose.setContent { PrivateNavTheme(false) { RoutePreviewScreen(vm, { Box(it) }, {}, {}, {}) } }
        compose.onNodeWithText("Couldn't find a route. Georgia Community didn't answer.").assertIsDisplayed()
        compose.onNodeWithText("Try again").assertExists()
    }

    @Test fun noRouteCopy() {
        val vm = vm()
        fake.routes = emptyList()
        vm.loadAndWait()
        assertEquals(PreviewError.NO_ROUTE, vm.state.value.error)
    }

    @Test fun outsideMapsMessage() {
        org.privatenav.app.testing.installFixturePack(graph.packStore, org.privatenav.core.testing.FixturePacks(), org.privatenav.core.testing.FixturePacks().pack())
        val vm = vm()
        fake.fail = org.privatenav.app.routing.OutsideMapsException()
        vm.loadAndWait()
        assertEquals(PreviewError.OUTSIDE_MAPS, vm.state.value.error)
        assertEquals("Georgia", vm.state.value.outsideMapsName)
        runBlocking { graph.settingsStore.update { it.copy(units = org.privatenav.core.settings.Units.MILES) } }
        awaitTrue { graph.settings.value.units == org.privatenav.core.settings.Units.MILES }
        compose.setContent { PrivateNavTheme(false) { RoutePreviewScreen(vm, { Box(it) }, {}, {}, {}) } }
        compose.onNodeWithText("This trip goes outside your maps. Directions work within Georgia and up to about 15 miles past its border.").assertIsDisplayed()
        compose.onNodeWithText("Couldn't find a route", substring = true).assertDoesNotExist()
        runBlocking { graph.settingsStore.update { it.copy(units = org.privatenav.core.settings.Units.KILOMETERS) } }
        awaitTrue { graph.settings.value.units == org.privatenav.core.settings.Units.KILOMETERS }
        compose.waitForIdle()
        compose.onNodeWithText("This trip goes outside your maps. Directions work within Georgia and up to about 25 km past its border.").assertIsDisplayed()
    }

    @Test fun aBrokenMapPointsAtMaps() {
        val pack = org.privatenav.app.testing.installFixturePack(graph.packStore, org.privatenav.core.testing.FixturePacks(), org.privatenav.core.testing.FixturePacks().pack())
        val vm = vm()
        var openedMaps = 0
        compose.setContent { PrivateNavTheme(false) { RoutePreviewScreen(vm, { Box(it) }, {}, {}, {}, onOpenMaps = { openedMaps++ }) } }
        fake.fail = org.privatenav.app.routing.LocalRoutingUnavailableException(pack.copy(routingBroken = true))
        vm.loadAndWait()
        assertEquals(PreviewError.MAP_CANT_ROUTE, vm.state.value.error)
        compose.waitForIdle()
        compose.onNodeWithText("Your Georgia map couldn't give directions. Open Maps to update it or download it again.").assertIsDisplayed()
        compose.onNodeWithText("didn't answer", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Open Maps").performClick()
        assertEquals(1, openedMaps)
    }

    @Test fun aOneOffLocalFailureOffersTryAgainNotARedownload() {
        val pack = org.privatenav.app.testing.installFixturePack(graph.packStore, org.privatenav.core.testing.FixturePacks(), org.privatenav.core.testing.FixturePacks().pack())
        val vm = vm()
        compose.setContent { PrivateNavTheme(false) { RoutePreviewScreen(vm, { Box(it) }, {}, {}, {}) } }
        fake.fail = org.privatenav.app.routing.LocalRoutingException(pack, "engine failed")
        vm.loadAndWait()
        assertEquals(PreviewError.LOCAL_FAILED, vm.state.value.error)
        compose.waitForIdle()
        compose.onNodeWithText("Couldn't get directions from your Georgia map. Try again.").assertIsDisplayed()
        compose.onNodeWithText("Open Maps", substring = true).assertDoesNotExist()
        fake.fail = null
        fake.routes = listOf(summary(lineA, 600.0))
        compose.onNodeWithText("Try again").performClick()
        awaitTrue { vm.state.value.cards.isNotEmpty() }
    }

    @Test fun routingWithAServerInsteadNeedsATapAndShowsWhatItSees() {
        val pack = org.privatenav.app.testing.installFixturePack(graph.packStore, org.privatenav.core.testing.FixturePacks(), org.privatenav.core.testing.FixturePacks().pack())
        val vm = vm() // a full server whose area holds the start
        compose.setContent { PrivateNavTheme(false) { RoutePreviewScreen(vm, { Box(it) }, {}, {}, {}) } }
        fake.fail = org.privatenav.app.routing.LocalRoutingUnavailableException(pack)
        vm.loadAndWait()
        compose.waitForIdle()
        awaitTrue { !vm.state.value.loading }
        val before = fake.calls
        assertEquals(null, graph.routeProvider.serverForTrip)
        compose.onNodeWithText("Route with Georgia Community instead").performClick()
        // The disclosure first; nothing has changed yet.
        compose.onNodeWithText("Georgia Community sees where you are, your stops and where you're going. While you drive, it gets your spot again if you leave the route or when the app checks for a faster way. Only for this trip.").assertIsDisplayed()
        assertEquals(null, graph.routeProvider.serverForTrip)
        assertEquals(before, fake.calls)
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(null, graph.routeProvider.serverForTrip)
        compose.onNodeWithText("Route with Georgia Community instead").performClick()
        fake.fail = null
        fake.routes = listOf(summary(lineA, 600.0))
        compose.onNodeWithText("Route with Georgia Community").performClick()
        awaitTrue { vm.state.value.cards.isNotEmpty() }
        assertEquals("Georgia Community", graph.routeProvider.serverForTrip?.info?.name)
        assertEquals(before + 1, fake.calls)
        // A new preview starts without it.
        RoutePreviewViewModel(graph, fake, dest, onGo = { _, _ -> }, here = { start })
        assertEquals(null, graph.routeProvider.serverForTrip)
    }

    @Test fun noServerOfferWithoutAFullServerForTheStart() {
        val pack = org.privatenav.app.testing.installFixturePack(graph.packStore, org.privatenav.core.testing.FixturePacks(), org.privatenav.core.testing.FixturePacks().pack())
        val vm = RoutePreviewViewModel(graph, fake, dest, onGo = { _, _ -> }, here = { start })
        fake.fail = org.privatenav.app.routing.LocalRoutingUnavailableException(pack)
        vm.loadAndWait()
        assertEquals(null, vm.state.value.serverInstead)
        compose.setContent { PrivateNavTheme(false) { RoutePreviewScreen(vm, { Box(it) }, {}, {}, {}) } }
        compose.onNodeWithText("instead", substring = true).assertDoesNotExist()
    }

    @Test fun anEngineThatCantRunOnThisPhoneSaysSo() {
        val pack = org.privatenav.app.testing.installFixturePack(graph.packStore, org.privatenav.core.testing.FixturePacks(), org.privatenav.core.testing.FixturePacks().pack())
        val vm = vm()
        compose.setContent { PrivateNavTheme(false) { RoutePreviewScreen(vm, { Box(it) }, {}, {}, {}) } }
        for (failure in listOf<Exception>(
            org.privatenav.app.routing.LocalRoutingUnavailableException(pack),
            org.privatenav.app.routing.EngineUnavailableException(UnsatisfiedLinkError("libvalhalla-wrapper.so")),
        )) {
            fake.fail = failure
            vm.loadAndWait()
            assertEquals(PreviewError.ENGINE_UNAVAILABLE, vm.state.value.error)
            compose.waitForIdle()
            compose.onNodeWithText("Directions from your maps aren't working on this phone. The map and search still work.").assertIsDisplayed()
            compose.onNodeWithText("didn't answer", substring = true).assertDoesNotExist()
        }
    }

    @Test fun noServerNameIsNeverLeftBlank() {
        val vm = RoutePreviewViewModel(graph, fake, dest, onGo = { _, _ -> }, here = { start })
        fake.fail = java.io.IOException("timeout")
        vm.loadAndWait()
        assertEquals(PreviewError.SERVER_DIDNT_ANSWER, vm.state.value.error)
        compose.setContent { PrivateNavTheme(false) { RoutePreviewScreen(vm, { Box(it) }, {}, {}, {}) } }
        compose.onNodeWithText("Couldn't find a route. The server didn't answer.").assertIsDisplayed()
    }

    @Test fun stopsCappedAtFive() {
        val vm = vm()
        fake.routes = listOf(summary(lineA, 600.0))
        repeat(7) { vm.addStop(place(it)) }
        assertEquals(5, vm.state.value.stops.size)
        assertEquals(dest, vm.state.value.stops.last())
    }

    @Test fun moveStop() {
        val vm = vm()
        fake.routes = listOf(summary(lineA, 600.0))
        vm.addStop(place(1)); vm.addStop(place(2))
        // stops: Stop 1, Stop 2, Piedmont Park
        vm.moveStop(2, 0)
        assertEquals(listOf("Piedmont Park", "Stop 1", "Stop 2"), vm.state.value.stops.map { it.name })
        awaitTrue { fake.calls >= 1 && !vm.state.value.loading }
        assertEquals(vm.state.value.stops.map { it.at }, fake.stopsSeen.last())
    }

    @Test fun avoidTollsPersistsAndReroutes() {
        val vm = vm()
        fake.routes = listOf(summary(lineA, 600.0))
        vm.loadAndWait()
        vm.setOptions(RouteOptions(avoidTolls = true))
        awaitTrue { fake.calls == 2 }
        assertTrue(runBlocking { graph.settingsStore.current() }.routeOptions.avoidTolls)
        assertTrue(graph.settings.value.routeOptions.avoidTolls)
    }

    @Test fun goStartsSelected() {
        val vm = vm()
        fake.routes = listOf(summary(lineA, 900.0), summary(lineB, 720.0))
        vm.loadAndWait()
        vm.select(1)
        vm.go()
        assertEquals(900.0, started!!.durationS, 0.0)
        assertEquals(listOf(dest), graph.tripStops.value)
    }
}
