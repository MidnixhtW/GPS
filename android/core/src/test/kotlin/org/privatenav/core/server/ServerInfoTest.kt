package org.privatenav.core.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.privatenav.core.testing.res

class ServerInfoTest {
    @Test fun parsesFullInfo() {
        val i = ServerJson.decodeFromString(ServerInfo.serializer(), res("info.json"))
        assertEquals("https://nav.example.org/segments", i.services.segments)
        assertFalse(i.privacy.accessLogs)
        assertEquals("georgia", i.mapData!!.state)
        assertEquals("https://nav.example.org/places/georgia-202612140000", i.services.places)
        assertTrue(i.features.cameraAlerts)
    }

    @Test fun parsesPlan1Info() {
        val i = ServerJson.decodeFromString(ServerInfo.serializer(), res("info-minimal.json"))
        assertNull(i.services.segments)
        assertNull(i.mapData)
        // A server from before v1.1: no places, and camera alerts are not offered.
        assertNull(i.services.places)
        assertFalse(i.features.cameraAlerts)
        val s = Server.from("https://hub.example.org", i)!!
        // Only the server's own host is ever allowlisted, whatever its service URLs say.
        assertEquals(setOf("hub.example.org"), s.hosts)
        assertFalse(s.hasSegments)
        assertTrue(s.logsOff)
    }

    @Test fun hubOnlyParses() {
        val i = ServerJson.decodeFromString(
            ServerInfo.serializer(),
            """{"name":"Tiny hub","version":"0.5.0","coverage":{"type":"Polygon","coordinates":[[[0,0],[1,0],[1,1],[0,1],[0,0]]]},
               "services":{"packs":"https://hub.example.org/packs/catalog.json"},
               "privacy":{"access_logs":false,"accounts":false},"features":{"camera_alerts":false,"speeds":true,"reports":true}}""",
        )
        assertNull(i.services.routing)
        assertNull(i.services.tiles)
        assertNull(i.services.search)
        assertEquals("https://hub.example.org/packs/catalog.json", i.services.packs)
        assertTrue(i.features.speeds && i.features.reports)
        val s = Server.from("https://hub.example.org", i)!!
        assertFalse(s.isFull)
        assertTrue(s.isHub)
        assertFalse(s.hasSegments)
    }

    @Test fun v1InfoIsFull() {
        for (name in listOf("info.json", "info-minimal.json")) {
            val i = ServerJson.decodeFromString(ServerInfo.serializer(), res(name))
            val s = Server.from("https://nav.example.org", i)!!
            assertTrue(name, s.isFull)
            assertTrue(name, s.isHub)
            // v1 servers say nothing of speeds and reports: the flags read false, and nothing is gated on them.
            assertFalse(name, i.features.speeds || i.features.reports)
            assertNull(name, i.services.packs)
        }
    }
}
