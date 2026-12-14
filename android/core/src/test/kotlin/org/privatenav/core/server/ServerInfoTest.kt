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
    }

    @Test fun parsesPlan1Info() {
        val i = ServerJson.decodeFromString(ServerInfo.serializer(), res("info-minimal.json"))
        assertNull(i.services.segments)
        assertNull(i.mapData)
        val s = Server.from("https://hub.example.org", i)!!
        // Only the server's own host is ever allowlisted, whatever its service URLs say.
        assertEquals(setOf("hub.example.org"), s.hosts)
        assertFalse(s.hasSegments)
        assertTrue(s.logsOff)
    }
}
