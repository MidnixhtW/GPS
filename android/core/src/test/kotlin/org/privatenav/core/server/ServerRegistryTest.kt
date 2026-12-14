package org.privatenav.core.server

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.privatenav.core.geo.LatLng

class ServerRegistryTest {
    private fun server(name: String, minLon: Double, maxLon: Double, full: Boolean = true): Server {
        val cov = Json.parseToJsonElement("""{"type":"Polygon","coordinates":[[[$minLon,0],[$maxLon,0],[$maxLon,1],[$minLon,1],[$minLon,0]]]}""").jsonObject
        val services = if (full) Services("https://$name.example/r", "https://$name.example/t", "https://$name.example/s") else Services()
        val info = ServerInfo(name, "1", cov, services, Privacy(false, false))
        return Server.from("https://$name.example", info)!!
    }

    @Test fun registryPrefersPrimaryThenOthers() {
        val a = server("a", 0.0, 1.0)
        val b = server("b", 1.0, 2.0)
        val r = ServerRegistry(listOf(a, b))
        assertEquals(a, r.serverFor(LatLng(0.5, 0.5)))
        assertEquals(b, r.serverFor(LatLng(0.5, 1.5)))
        assertNull(r.serverFor(LatLng(0.5, 5.0)))
        assertEquals(a, r.serverFor(null))
    }

    @Test fun coverageIsTheUnionOfAllServers() {
        val a = server("a", 0.0, 1.0)
        val b = server("b", 1.0, 2.0)
        val r = ServerRegistry(listOf(a, b))
        val line = org.privatenav.core.geo.Polyline(listOf(LatLng(0.5, 0.2), LatLng(0.5, 1.8)))
        assertEquals(0.0, r.coverage!!.fractionOutside(line), 0.0)
        assertTrue(a.coverage.fractionOutside(line) > 0.0)
        assertNull(ServerRegistry(emptyList()).coverage)
    }

    @Test fun servingFallsBackToPrimary() {
        val a = server("a", 0.0, 1.0)
        val b = server("b", 1.0, 2.0)
        val r = ServerRegistry(listOf(a, b))
        assertEquals(b, r.servingAt(LatLng(0.5, 1.5)))
        assertEquals(a, r.servingAt(LatLng(0.5, 9.0)))
        assertEquals(a, r.servingAt(null))
    }

    @Test fun hubOnlyNeverServing() {
        val hub = server("hub", 0.0, 2.0, full = false)
        val a = server("a", 1.0, 2.0)
        val r = ServerRegistry(listOf(hub, a))
        // Map tiles, routes and search come from full servers only; a hub-only primary is skipped.
        assertEquals(a, r.fullServerFor(LatLng(0.5, 1.5)))
        assertNull(r.fullServerFor(LatLng(0.5, 0.5)))
        assertEquals(a, r.fullServerFor(null))
        assertEquals(a, r.servingAt(LatLng(0.5, 0.5)))
        assertEquals(a, r.servingAt(null))
        assertNull(ServerRegistry(listOf(hub)).servingAt(LatLng(0.5, 0.5)))
        // Reports and speeds go to any hub, hub-only first when it is first in the user's order.
        assertEquals(hub, r.hubFor(LatLng(0.5, 1.5)))
        assertEquals(hub, r.hubFor(LatLng(0.5, 0.5)))
        assertEquals(hub, r.hubFor(null))
        assertNull(r.hubFor(LatLng(0.5, 5.0)))
    }

    @Test fun healthNeedsTwoFailures() {
        val h = ServerHealth()
        h.onFailure(); assertTrue(h.reachable.value)
        h.onFailure(); assertFalse(h.reachable.value)
        h.onSuccess(); assertTrue(h.reachable.value)
    }
}
