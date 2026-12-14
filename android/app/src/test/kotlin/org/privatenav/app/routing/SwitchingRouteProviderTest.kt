package org.privatenav.app.routing

import com.stadiamaps.ferrostar.core.CustomRouteProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.privatenav.app.testing.ferrostarRoute
import org.privatenav.app.testing.testServer
import org.privatenav.core.geo.LatLng
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.pack.PackFormat
import org.privatenav.core.services.RouteChoice
import org.privatenav.core.testing.FixturePacks
import uniffi.ferrostar.GeographicCoordinate
import uniffi.ferrostar.Route
import uniffi.ferrostar.UserLocation
import uniffi.ferrostar.Waypoint
import java.io.File
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

class SwitchingRouteProviderTest {
    private val pack = FixturePacks().pack().let { b ->
        InstalledPack("georgia", "2027-01-02", File("/nonexistent"), PackFormat.parseManifest(b.manifestBytes))
    }
    private val server = testServer()
    private val atlanta = LatLng(33.75, -84.39)
    private val nashville = LatLng(36.16, -86.78)

    private class Recording(val name: String) : CustomRouteProvider {
        val calls = mutableListOf<List<LatLng>>()
        override suspend fun getRoutes(userLocation: UserLocation, waypoints: List<Waypoint>): List<Route> {
            calls += listOf(LatLng(userLocation.coordinates.lat, userLocation.coordinates.lng)) + waypoints.map { LatLng(it.coordinate.lat, it.coordinate.lng) }
            return listOf(ferrostarRoute(listOf(LatLng(0.0, 0.0), LatLng(0.0, 0.01)), 1.0, 1.0, name))
        }
    }

    private var choice: RouteChoice = RouteChoice.Local(pack)
    private val seen = mutableListOf<List<LatLng>>()
    private val local = Recording("local")
    private val remote = Recording("server")
    private var now = 0L
    private val provider = SwitchingRouteProvider(
        choose = { pts -> seen += pts; choice },
        local = { p -> assertEquals(pack, p); local },
        server = { s -> assertEquals(server, s); remote },
        nowMs = { now },
    )

    private fun at(p: LatLng) = UserLocation(GeographicCoordinate(p.lat, p.lon), 5.0, null, Instant.ofEpochMilli(1_000), null)

    @Test fun eachRequestGoesWhereItsChoiceSays() = runBlocking {
        val stops = listOf(nashville).toWaypoints()
        assertEquals("local", provider.getRoutes(at(atlanta), stops).single().steps.first().roadName)
        assertEquals(listOf(atlanta, nashville), seen.single())
        choice = RouteChoice.Server(server)
        assertEquals("server", provider.getRoutes(at(atlanta), stops).single().steps.first().roadName)
        assertEquals(1, local.calls.size)
        assertEquals(1, remote.calls.size)
    }

    @Test fun outsideSendsNothing() = runBlocking {
        choice = RouteChoice.Outside
        try {
            provider.getRoutes(at(atlanta), listOf(nashville).toWaypoints()); fail()
        } catch (_: OutsideMapsException) {
        }
        assertTrue(local.calls.isEmpty())
        assertTrue(remote.calls.isEmpty())
        assertFalse("never reroutes outside the maps", provider.allowReroute(atlanta, listOf(nashville)))
    }

    @Test fun rerouteFloor5sLocal15sServer() {
        // On the phone: a reroute at most every 5 s.
        assertEquals(5.seconds, provider.floorFor(atlanta, listOf(nashville)))
        assertTrue(provider.allowReroute(atlanta, listOf(nashville)))
        now = 4_000
        assertFalse(provider.allowReroute(atlanta, listOf(nashville)))
        now = 5_000
        assertTrue(provider.allowReroute(atlanta, listOf(nashville)))
        // Drifted to where a server would answer: its position is sent at most every 15 s (privacy floor).
        choice = RouteChoice.Server(server)
        assertEquals(15.seconds, provider.floorFor(atlanta, listOf(nashville)))
        now = 11_000
        assertFalse(provider.allowReroute(atlanta, listOf(nashville)))
        now = 19_999
        assertFalse(provider.allowReroute(atlanta, listOf(nashville)))
        now = 20_000
        assertTrue(provider.allowReroute(atlanta, listOf(nashville)))
        now = 34_000
        assertFalse(provider.allowReroute(atlanta, listOf(nashville)))
        // Back inside the pack: 5 s again.
        choice = RouteChoice.Local(pack)
        now = 25_000
        assertTrue(provider.allowReroute(atlanta, listOf(nashville)))
    }

    @Test fun anEngineThatCantLoadNeverSendsTheTripToAServer() = runBlocking {
        val failing = object : CustomRouteProvider {
            var calls = 0
            override suspend fun getRoutes(userLocation: UserLocation, waypoints: List<Waypoint>): List<Route> {
                calls++
                choice = RouteChoice.LocalUnavailable(pack) // what the chooser says from now on
                throw EngineUnavailableException(UnsatisfiedLinkError("libvalhalla-wrapper.so"))
            }
        }
        val p = SwitchingRouteProvider(choose = { choice }, local = { failing }, server = { remote }, nowMs = { now })
        try {
            p.getRoutes(at(atlanta), listOf(nashville).toWaypoints()); fail()
        } catch (_: EngineUnavailableException) {
        }
        try {
            p.getRoutes(at(atlanta), listOf(nashville).toWaypoints()); fail()
        } catch (_: LocalRoutingUnavailableException) {
        }
        assertEquals(1, failing.calls)
        assertTrue("never sent to a server on its own (spec §4)", remote.calls.isEmpty())
    }

    @Test fun aServerRoutesATripOnlyAfterTheUserTapsForIt() = runBlocking {
        choice = RouteChoice.LocalUnavailable(pack)
        val stops = listOf(nashville).toWaypoints()
        try {
            provider.getRoutes(at(atlanta), stops); fail()
        } catch (_: LocalRoutingUnavailableException) {
        }
        assertTrue(remote.calls.isEmpty())
        assertFalse(provider.allowReroute(atlanta, listOf(nashville)))
        // The user tapped "Route with {server} instead" and accepted what it sees: this trip only.
        provider.useServerForTrip(server)
        assertEquals("server", provider.getRoutes(at(atlanta), stops).single().steps.first().roadName)
        assertEquals(1, remote.calls.size)
        assertEquals(15.seconds, provider.floorFor(atlanta, listOf(nashville)))
        assertTrue(provider.allowReroute(atlanta, listOf(nashville)))
        // Never outside that server's area.
        try {
            provider.getRoutes(at(nashville), listOf(atlanta).toWaypoints()); fail()
        } catch (_: LocalRoutingUnavailableException) {
        }
        assertEquals(1, remote.calls.size)
        // The next trip starts without it.
        provider.endServerTrip()
        try {
            provider.getRoutes(at(atlanta), stops); fail()
        } catch (_: LocalRoutingUnavailableException) {
        }
        assertEquals(1, remote.calls.size)
    }

    @Test fun theTapOnlyStandsInForLocalRoutingThatCantRun() = runBlocking {
        provider.useServerForTrip(server)
        choice = RouteChoice.Local(pack)
        provider.getRoutes(at(atlanta), listOf(nashville).toWaypoints())
        assertEquals(1, local.calls.size)
        assertTrue(remote.calls.isEmpty())
        choice = RouteChoice.Outside
        try {
            provider.getRoutes(at(atlanta), listOf(nashville).toWaypoints()); fail()
        } catch (_: OutsideMapsException) {
        }
        assertTrue(remote.calls.isEmpty())
    }

    @Test fun localUnavailableSendsNothingAndNeverReroutes() = runBlocking {
        choice = RouteChoice.LocalUnavailable(pack)
        try {
            provider.getRoutes(at(atlanta), listOf(nashville).toWaypoints()); fail()
        } catch (e: LocalRoutingUnavailableException) {
            assertEquals(pack, e.pack)
        }
        assertTrue(local.calls.isEmpty())
        assertTrue(remote.calls.isEmpty())
        assertFalse(provider.allowReroute(atlanta, listOf(nashville)))
    }

    @Test fun aNewTripStartsWithoutTheLastTripsFloor() {
        choice = RouteChoice.Server(server)
        assertTrue(provider.allowReroute(atlanta, listOf(nashville)))
        now = 1_000
        assertFalse(provider.allowReroute(atlanta, listOf(nashville)))
        provider.newTrip()
        assertTrue("the first reroute of a new trip isn't held by the previous trip's", provider.allowReroute(atlanta, listOf(nashville)))
    }
}
