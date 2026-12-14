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
    private fun server(name: String, minLon: Double, maxLon: Double): Server {
        val cov = Json.parseToJsonElement("""{"type":"Polygon","coordinates":[[[$minLon,0],[$maxLon,0],[$maxLon,1],[$minLon,1],[$minLon,0]]]}""").jsonObject
        val info = ServerInfo(name, "1", cov, Services("https://$name.example/r", "https://$name.example/t", "https://$name.example/s"), Privacy(false, false))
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

    @Test fun healthNeedsTwoFailures() {
        val h = ServerHealth()
        h.onFailure(); assertTrue(h.reachable.value)
        h.onFailure(); assertFalse(h.reachable.value)
        h.onSuccess(); assertTrue(h.reachable.value)
    }
}
