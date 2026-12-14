package org.privatenav.app.ui.map

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
import org.privatenav.app.testing.testGraph
import org.privatenav.app.testing.testServer
import org.privatenav.app.ui.nav.NavContent
import org.privatenav.app.ui.nav.NavUi
import org.privatenav.app.ui.nav.NavigationViewModel
import org.privatenav.app.ui.theme.PrivateNavTheme
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline
import org.privatenav.core.places.ParkingSpot
import org.privatenav.core.speeds.Fix
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ParkingSpotTest {
    @get:Rule val compose = createComposeRule()

    private var now = 1_000_000_000L
    private val hub = FakeHub()
    private val graph = testGraph(nowMs = { now })
    private val here = LatLng(33.7695, -84.3882)

    @After fun close() = hub.close()

    private fun arrived(): NavigationViewModel {
        runBlocking { graph.serverRepository.add(testServer(base = hub.base), makePrimary = true) }
        val drive = FakeDriveSource(Polyline(listOf(LatLng(33.74, -84.388), here)))
        val vm = NavigationViewModel(graph, drive, FakeRouteSource(), nowMs = { now }, player = FakePlayer(), tickMs = 0, recheckMs = 0)
        vm.start(); idle()
        runBlocking { vm.onFix(Fix(here, 0.0, 0.0, 5.0, now)) }
        drive.drive.value = drive.drive.value.copy(arrived = true, position = here)
        idle()
        return vm
    }

    @Test fun saveOnArrivalStoresTheSpotOnThePhone() {
        val vm = arrived()
        assertTrue(vm.state.value.arrived)
        vm.saveParking()
        assertEquals(ParkingSpot(here, now), graph.parkingStore.load())
        assertEquals(here, graph.parkingSpot.value?.at)
        assertTrue(vm.state.value.parkingSaved)
        awaitTrue { vm.state.value.toast == "Parking spot saved on this phone." }
        // Nothing about the spot went to the server.
        assertTrue(hub.paths.none { it.contains("park") })
    }

    @Test fun arrivalCardOffersSave() {
        var saved = false
        compose.setContent {
            PrivateNavTheme(false) {
                NavContent(NavUi(arrived = true, destinationName = "Krog Street Market"), map = { Box(it) }, nowMs = 0L, onSaveParking = { saved = true })
            }
        }
        compose.onNodeWithText("Save parking spot").assertHasClickAction().assertHeightIsAtLeast(64.dp).performClick()
        assertTrue(saved)
    }

    @Test fun arrivalCardHidesSaveOnceSaved() {
        compose.setContent {
            PrivateNavTheme(false) { NavContent(NavUi(arrived = true, parkingSaved = true), map = { Box(it) }, nowMs = 0L) }
        }
        compose.onNodeWithText("Save parking spot").assertDoesNotExist()
    }

    private fun mapVm(): MapViewModel {
        runBlocking { graph.serverRepository.add(testServer(base = hub.base), makePrimary = true) }
        return MapViewModel(graph, debounceMs = 50, toastMs = 60_000)
    }

    @Test fun mapShowsTheSpotAndForgetClearsIt() {
        graph.saveParking(here)
        val vm = mapVm()
        awaitTrue { vm.state.value.parkingSpot?.at == here }
        vm.openParking()
        awaitTrue { vm.state.value.parkingOpen }
        vm.forgetParking()
        awaitTrue { vm.state.value.parkingSpot == null && !vm.state.value.parkingOpen }
        assertNull(graph.parkingStore.load())
    }

    @Test fun directionsGoToTheSpot() {
        graph.saveParking(here)
        val vm = mapVm()
        awaitTrue { vm.state.value.parkingSpot != null }
        val place = vm.parkingDirections()
        assertNotNull(place)
        assertEquals(here, place!!.at)
        assertEquals("Your parking spot", place.name)
        assertEquals(listOf(place), graph.tripStops.value)
    }

    private fun installPack() {
        org.privatenav.app.testing.installFixturePack(graph.packManager.store, org.privatenav.core.testing.FixturePacks())
        runBlocking { graph.packManager.startUp() }
        awaitTrue { graph.packManager.registry.value.packs.isNotEmpty() }
    }

    /** Minor (P6 review): the sheet says where Directions goes: the phone inside a map, else a full server. */
    @Test fun noteFollowsWhereDirectionsGo() {
        graph.saveParking(here)
        val vm = mapVm()
        awaitTrue { vm.state.value.parkingSpot != null }
        awaitTrue { vm.state.value.parkingNote == ParkingNote.SERVER }
        installPack()
        awaitTrue { vm.state.value.parkingNote == ParkingNote.ON_PHONE }
    }

    @Test fun noMapAndOnlyAHubNamesNoServer() {
        graph.saveParking(here)
        val info = org.privatenav.app.testing.serverInfo("Georgia Community", hub.base)
        val hubOnly = org.privatenav.core.server.Server.from(
            hub.base, info.copy(services = info.services.copy(routing = null, tiles = null, search = null)),
        )!!
        runBlocking { graph.serverRepository.add(hubOnly, makePrimary = true) }
        val vm = MapViewModel(graph, debounceMs = 50, toastMs = 60_000)
        awaitTrue { vm.state.value.parkingSpot != null && vm.state.value.hubConfigured }
        Thread.sleep(200)
        assertNull(vm.state.value.parkingNote)
    }

    @Test fun sheetShowsTheOnPhoneNoteOrNone() {
        var note by androidx.compose.runtime.mutableStateOf<ParkingNote?>(ParkingNote.ON_PHONE)
        compose.setContent {
            PrivateNavTheme(false) {
                MapContent(mapState(ParkingSpot(here, now), true).copy(parkingNote = note), map = { Box(it) }, nowMinute = 0L)
            }
        }
        compose.onNodeWithText("Directions to it stay on this phone inside your maps.").assertIsDisplayed()
        compose.onNodeWithText("Directions sends it to your server like any destination.").assertDoesNotExist()
        note = null
        compose.onNodeWithText("Directions to it stay on this phone inside your maps.").assertDoesNotExist()
        compose.onNodeWithText("your server", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Stored only on this phone.", substring = true).assertIsDisplayed()
    }

    private fun mapState(spot: ParkingSpot?, open: Boolean) = MapUiState(
        serverName = "Georgia Community", reachable = true, hasLocation = true, gpsOn = true, reports = emptyList(),
        traffic = emptyList(), selected = null, ownIds = emptySet(), insideCoverage = true, tripEnded = false, toast = null,
        parkingSpot = spot, parkingOpen = open, parkingNote = ParkingNote.SERVER,
    )

    @Test fun mapOffersTheSpotToTalkBack() {
        var opened = false
        compose.setContent {
            PrivateNavTheme(false) { MapContent(mapState(ParkingSpot(here, now), false), map = { Box(it) }, nowMinute = 0L, onParking = { opened = true }) }
        }
        compose.onNodeWithContentDescription("Your parking spot").assertHasClickAction().assertHeightIsAtLeast(48.dp).performClick()
        assertTrue(opened)
    }

    @Test fun sheetSaysItStaysOnThePhone() {
        var forgot = false
        var directions = false
        compose.setContent {
            PrivateNavTheme(false) {
                MapContent(
                    mapState(ParkingSpot(here, now), true), map = { Box(it) }, nowMinute = 0L,
                    onForgetParking = { forgot = true }, onParkingDirections = { directions = true },
                )
            }
        }
        compose.onNodeWithText("Your parking spot").assertIsDisplayed()
        compose.onNodeWithText("Stored only on this phone.", substring = true).assertIsDisplayed()
        // I1: said before routing, because Directions sends the spot like any destination.
        compose.onNodeWithText("Directions sends it to your server like any destination.").assertIsDisplayed()
        compose.onNodeWithText("Forget").assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("Directions").assertHeightIsAtLeast(48.dp).performClick()
        assertTrue(forgot && directions)
    }

    @Test fun noSpotNoBadge() {
        compose.setContent {
            PrivateNavTheme(false) { MapContent(mapState(null, false), map = { Box(it) }, nowMinute = 0L) }
        }
        compose.onNodeWithContentDescription("Your parking spot").assertDoesNotExist()
        compose.onNodeWithText("Stored only on this phone.", substring = true).assertDoesNotExist()
    }

    @Test fun parkingFeatureForTheMap() {
        val json = org.privatenav.app.map.MapGeoJson.parking(here)
        assertTrue(json.contains("[-84.3882,33.7695]"))
        assertTrue(json.contains("\"kind\":\"parking\""))
    }
}
