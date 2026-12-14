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
}
