package org.privatenav.core.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.privatenav.core.geo.LatLng
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.pack.PackRegistry
import org.privatenav.core.server.Server
import org.privatenav.core.server.ServerInfo
import org.privatenav.core.server.ServerJson
import org.privatenav.core.server.ServerRegistry
import org.privatenav.core.testing.FixturePacks
import java.io.File

class RouteChoiceTest {
    private val fx = FixturePacks()
    private fun installed(b: FixturePacks.Built) = InstalledPack(b.manifest.id, b.manifest.version, File("/x/${b.dir}"), b.manifest)

    // Georgia's coverage, and its routing area: the coverage plus a buffer (here about 0.3°).
    private val georgia = installed(fx.pack(bbox = listOf(-85.6, 30.4, -80.8, 35.0), routingBbox = listOf(-85.9, 30.1, -80.5, 35.3)))
    private val packs = PackRegistry(listOf(georgia))

    private val atlanta = LatLng(33.75, -84.39)
    private val savannah = LatLng(32.08, -81.09)
    private val chattanooga = LatLng(35.05, -85.31) // past the border, inside the buffer
    private val nashville = LatLng(36.16, -86.78) // outside the routing area

    private fun server(name: String, box: List<Double>, full: Boolean = true): Server {
        val (w, s, e, n) = box
        val base = "https://$name.example"
        val services = if (full) """{"routing":"$base/r","tiles":"$base/t","search":"$base/s"}""" else """{"tiles":"$base/t","search":"$base/s"}"""
        return Server.from(
            base,
            ServerJson.decodeFromString(
                ServerInfo.serializer(),
                """{"name":"$name","version":"1","coverage":{"type":"Polygon","coordinates":[[[$w,$s],[$e,$s],[$e,$n],[$w,$n],[$w,$s]]]},
                   "services":$services,"privacy":{"access_logs":false,"accounts":false}}""",
            ),
        )!!
    }

    private val southeast = server("southeast", listOf(-91.0, 29.0, -79.0, 37.5))
    private val hub = server("hub", listOf(-91.0, 29.0, -79.0, 37.5), full = false)

    @Test fun insidePackIsLocal() {
        assertEquals(RouteChoice.Local(georgia), chooseRoute(packs, ServerRegistry(emptyList()), listOf(atlanta, savannah)))
        // Past the border but inside the buffer the tiles were cut with: still local.
        assertEquals(RouteChoice.Local(georgia), chooseRoute(packs, ServerRegistry(emptyList()), listOf(atlanta, chattanooga)))
    }

    @Test fun localWinsOverServer() {
        assertEquals(RouteChoice.Local(georgia), chooseRoute(packs, ServerRegistry(listOf(southeast)), listOf(atlanta, savannah)))
    }

    @Test fun stopOutsidePackFallsBackOrRefuses() {
        val trip = listOf(atlanta, savannah, nashville)
        assertEquals(RouteChoice.Server(southeast), chooseRoute(packs, ServerRegistry(listOf(southeast)), trip))
        assertEquals(RouteChoice.Server(southeast), chooseRoute(packs, ServerRegistry(listOf(hub, southeast)), trip))
        assertEquals(RouteChoice.Outside, chooseRoute(packs, ServerRegistry(listOf(hub)), trip))
        assertEquals(RouteChoice.Outside, chooseRoute(packs, ServerRegistry(emptyList()), trip))
        // A reroute that drifted past the buffer: the same rule from the current position.
        assertEquals(RouteChoice.Outside, chooseRoute(packs, ServerRegistry(listOf(hub)), listOf(nashville, atlanta)))
        // A full server that doesn't cover where the trip starts doesn't get it either.
        val texas = server("texas", listOf(-106.6, 25.8, -93.5, 36.5))
        assertEquals(RouteChoice.Outside, chooseRoute(packs, ServerRegistry(listOf(texas)), trip))
    }

    @Test fun hubOnlyServerNeverRoutes() {
        assertFalse(hub.isFull)
        assertTrue(southeast.isFull)
        for (registry in listOf(packs, PackRegistry.EMPTY)) {
            for (trip in listOf(listOf(atlanta, savannah, nashville), listOf(nashville, atlanta), listOf(atlanta))) {
                val c = chooseRoute(registry, ServerRegistry(listOf(hub)), trip)
                assertTrue("$trip -> $c", c !is RouteChoice.Server)
            }
        }
    }

    @Test fun withNoPackTheV1ServerRulesHold() {
        // No pack on the phone: routing is v1's, the full server for the start, else the primary full server.
        val ny = server("ny", listOf(-75.0, 40.0, -73.0, 41.5))
        assertEquals(RouteChoice.Server(southeast), chooseRoute(PackRegistry.EMPTY, ServerRegistry(listOf(ny, southeast)), listOf(atlanta, savannah)))
        assertEquals(RouteChoice.Server(ny), chooseRoute(PackRegistry.EMPTY, ServerRegistry(listOf(hub, ny)), listOf(atlanta, savannah)))
        assertEquals(RouteChoice.Outside, chooseRoute(PackRegistry.EMPTY, ServerRegistry(emptyList()), listOf(atlanta)))
    }

    @Test fun localUnavailableNeverGoesToAServerOnItsOwn() {
        // A pack covers the trip: it never leaves the phone automatically, even with a full server saved (spec §4).
        val trip = listOf(atlanta, savannah)
        val broken = { _: InstalledPack -> false }
        assertEquals(RouteChoice.LocalUnavailable(georgia), chooseRoute(packs, ServerRegistry(listOf(southeast)), trip, broken))
        assertEquals(RouteChoice.LocalUnavailable(georgia.copy(routingBroken = true)),
            chooseRoute(PackRegistry(listOf(georgia.copy(routingBroken = true))), ServerRegistry(listOf(southeast)), trip))
        assertEquals(RouteChoice.LocalUnavailable(georgia), chooseRoute(packs, ServerRegistry(listOf(hub)), trip, broken))
        assertEquals(RouteChoice.LocalUnavailable(georgia), chooseRoute(packs, ServerRegistry(emptyList()), trip, broken))
        // A pack marked routing-broken at install is skipped the same way.
        val marked = georgia.copy(routingBroken = true)
        assertEquals(RouteChoice.LocalUnavailable(marked), chooseRoute(PackRegistry(listOf(marked)), ServerRegistry(emptyList()), trip))
    }

    @Test fun rerouteAllowedAnywhereInTheRoutingArea() {
        // Chattanooga is past Georgia's border (not in its coverage) but inside the buffer: rerouting works there.
        assertFalse(packs.covers(chattanooga))
        assertTrue(canRerouteFrom(packs, ServerRegistry(emptyList()), chattanooga))
        assertTrue(canRerouteFrom(packs, ServerRegistry(emptyList()), atlanta))
        assertFalse(canRerouteFrom(packs, ServerRegistry(emptyList()), nashville))
        assertFalse(canRerouteFrom(packs, ServerRegistry(listOf(hub)), nashville))
        // Servers keep the v1 rule: rerouting only inside a full server's area.
        assertTrue(canRerouteFrom(PackRegistry.EMPTY, ServerRegistry(listOf(southeast)), nashville))
        val ny = server("ny", listOf(-75.0, 40.0, -73.0, 41.5))
        assertFalse(canRerouteFrom(PackRegistry.EMPTY, ServerRegistry(listOf(ny)), atlanta))
    }
}
