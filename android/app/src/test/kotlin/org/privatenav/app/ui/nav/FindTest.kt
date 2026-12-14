package org.privatenav.app.ui.nav

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.testing.FakeDriveSource
import org.privatenav.app.testing.FakeHub
import org.privatenav.app.testing.FakePlayer
import org.privatenav.app.testing.FakeRouteSource
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.idle
import org.privatenav.app.testing.reply
import org.privatenav.app.testing.summary
import org.privatenav.app.testing.testGraph
import org.privatenav.app.testing.testServer
import org.privatenav.app.ui.theme.PrivateNavTheme
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline
import org.privatenav.core.places.Place
import org.privatenav.core.places.PlaceKind
import org.privatenav.core.poi.Found
import org.privatenav.core.poi.Poi
import org.privatenav.core.poi.PoiKind
import org.privatenav.core.speeds.Fix
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FindTest {
    @get:Rule val compose = createComposeRule()

    private var now = 1_000_000_000L
    private val fuel = LatLng(33.7600, -84.3884)
    private val parking = LatLng(33.7695, -84.3890)
    private var placesJson = """{"places":[
        {"k":"fuel","lat":${fuel.lat},"lon":${fuel.lon},"n":"Corner Fuel"},
        {"k":"parking","lat":${parking.lat},"lon":${parking.lon}}]}"""
    private val hub = FakeHub { r ->
        when {
            r.url.encodedPath.startsWith("/places/") -> reply(200, placesJson)
            r.url.encodedPath == "/v1/reports" -> reply(200, "[]")
            else -> reply(404)
        }
    }
    private val graph = testGraph(nowMs = { now })
    private val start = LatLng(33.740, -84.388)
    private val mid = LatLng(33.755, -84.388)
    private val end = LatLng(33.770, -84.388)
    private val line = Polyline(listOf(start, mid, end))
    private val drive = FakeDriveSource(line)
    private val routes = FakeRouteSource()
    private val inside = LatLng(33.75, -84.388)

    @After fun close() = hub.close()

    private fun vm(): NavigationViewModel {
        runBlocking {
            graph.serverRepository.add(testServer(base = hub.base, places = true), makePrimary = true)
            graph.reportRepository.refreshForRoute(line)
        }
        graph.tripStops.value = listOf(Place("d", "Krog Street Market", null, end, PlaceKind.RECENT))
        drive.stops = listOf(end)
        drive.drive.value = drive.drive.value.copy(alongM = 1_100.0, position = inside)
        return NavigationViewModel(graph, drive, routes, nowMs = { now }, player = FakePlayer(), tickMs = 0, recheckMs = 0)
            .also { it.start(); idle(); runBlocking { it.onFix(Fix(inside, 14.0, 0.0, 5.0, now)) }; idle() }
    }

    @Test fun findOpensTheMenu() {
        val vm = vm()
        vm.openFind()
        assertEquals(FindUi.Menu, vm.state.value.find)
        vm.closeFind()
        assertNull(vm.state.value.find)
    }

    @Test fun fuelListsStationsAhead() {
        val vm = vm()
        awaitTrue { graph.reportRepository.places.value.size == 2 }
        vm.openFind()
        vm.findList(PoiKind.FUEL)
        val list = vm.state.value.find as FindUi.Results
        assertEquals(PoiKind.FUEL, list.kind)
        assertEquals(listOf("Corner Fuel"), list.items.map { it.poi.name })
        assertTrue(list.items.single().aheadM!! > 0.0)
    }

    @Test fun choosingFuelAddsAStopAndReroutes() {
        val vm = vm()
        awaitTrue { graph.reportRepository.places.value.size == 2 }
        routes.routes = listOf(summary(listOf(inside, fuel, end), 600.0))
        vm.openFind()
        vm.findList(PoiKind.FUEL)
        val station = (vm.state.value.find as FindUi.Results).items.single()
        vm.chooseStop(station)
        awaitTrue { drive.replaced.size == 1 }
        assertEquals(listOf(fuel, end), routes.stopsSeen.last())
        assertNull(vm.state.value.find)
        assertEquals(listOf("Corner Fuel", "Krog Street Market"), graph.tripStops.value.map { it.name })
        awaitTrue { vm.state.value.toast == "Stop added: Corner Fuel" }
    }

    /** M8: a double tap on a row (or a tap on a row left over from before) adds the stop once. */
    @Test fun choosingTheSameStationTwiceAddsItOnce() {
        val vm = vm()
        awaitTrue { graph.reportRepository.places.value.size == 2 }
        routes.routes = listOf(summary(listOf(inside, fuel, end), 600.0))
        vm.openFind()
        vm.findList(PoiKind.FUEL)
        val station = (vm.state.value.find as FindUi.Results).items.single()
        vm.chooseStop(station)
        vm.chooseStop(station)
        awaitTrue { drive.replaced.size == 1 }
        idle()
        assertEquals(1, routes.calls)
        assertEquals(listOf("Corner Fuel", "Krog Street Market"), graph.tripStops.value.map { it.name })
    }

    @Test fun choosingParkingReplacesTheLastStop() {
        val vm = vm()
        awaitTrue { graph.reportRepository.places.value.size == 2 }
        drive.stops = listOf(mid, end)
        routes.routes = listOf(summary(listOf(inside, mid, parking), 600.0))
        vm.openFind()
        vm.findList(PoiKind.PARKING)
        val spot = (vm.state.value.find as FindUi.Results).items.single()
        assertNull(spot.aheadM)
        vm.chooseStop(spot)
        awaitTrue { drive.replaced.size == 1 }
        assertEquals(listOf(mid, parking), routes.stopsSeen.last())
        assertEquals("Parking", graph.tripStops.value.last().name)
        assertEquals("Parking", vm.state.value.destinationName)
    }

    @Test fun noChargersGivesAnEmptyList() {
        val vm = vm()
        awaitTrue { graph.reportRepository.places.value.size == 2 }
        vm.openFind()
        vm.findList(PoiKind.CHARGING)
        assertTrue((vm.state.value.find as FindUi.Results).items.isEmpty())
    }

    @Test fun tenSecondsWithoutAChoiceCloses() {
        val vm = vm()
        vm.openFind()
        now += 9_000
        vm.tick()
        assertEquals(FindUi.Menu, vm.state.value.find)
        vm.findList(PoiKind.FUEL)
        now += 9_000
        vm.tick()
        assertTrue(vm.state.value.find is FindUi.Results)
        now += 1_001
        vm.tick()
        assertNull(vm.state.value.find)
    }

    @Test fun failedRerouteKeepsTheRoute() {
        val vm = vm()
        awaitTrue { graph.reportRepository.places.value.size == 2 }
        routes.fail = java.io.IOException("down")
        vm.openFind()
        vm.findList(PoiKind.FUEL)
        vm.chooseStop((vm.state.value.find as FindUi.Results).items.single())
        awaitTrue { vm.state.value.toast == "Couldn't add the stop. Try again." }
        assertTrue(drive.replaced.isEmpty())
        assertEquals(listOf("Krog Street Market"), graph.tripStops.value.map { it.name })
    }

    // --- screen ----------------------------------------------------------------------------------

    private fun show(s: NavUi, onFind: () -> Unit = {}) {
        compose.setContent {
            PrivateNavTheme(false) { NavContent(s, map = { Box(it) }, nowMs = 0L, onFind = onFind) }
        }
    }

    @Test fun findButtonIsLabelledAndLarge() {
        var opened = false
        show(NavUi(reportVisible = true), onFind = { opened = true })
        compose.onNodeWithContentDescription("Find along the route")
            .assertHasClickAction().assertHeightIsAtLeast(64.dp).assertWidthIsAtLeast(64.dp).performClick()
        assertTrue(opened)
    }

    @Test fun menuHasFourLabelledTiles() {
        show(NavUi(find = FindUi.Menu))
        compose.onNodeWithText("Along the route").assertIsDisplayed()
        for (label in listOf("Find fuel", "Find charging", "Find parking", "Heads-up display")) {
            compose.onNodeWithContentDescription(label).assertHasClickAction().assertHeightIsAtLeast(64.dp)
        }
    }

    @Test fun emptyFuelCopy() {
        show(NavUi(find = FindUi.Results(PoiKind.FUEL, emptyList())))
        compose.onNodeWithText("No fuel stations found along the next part of your route.").assertIsDisplayed()
    }

    @Test fun rowsShowNameDistanceAndSockets() {
        val charger = Found(Poi(PoiKind.CHARGING, fuel, null, null, listOf("ccs", "type2")), 1_931.0, 20.0, 1_931.0)
        show(NavUi(find = FindUi.Results(PoiKind.CHARGING, listOf(charger))))
        compose.onNodeWithContentDescription("Charging station, 1.2 miles ahead, CCS, Type 2. Add as a stop.")
            .assertHasClickAction().assertHeightIsAtLeast(72.dp)
    }

    @Test fun outsideTheAreaSaysSo() {
        show(NavUi(serverName = "Georgia Community", find = FindUi.Results(PoiKind.FUEL, emptyList(), outside = true)))
        compose.onNodeWithText("You're outside Georgia Community's area, so there's nothing to show here.").assertIsDisplayed()
    }
}
