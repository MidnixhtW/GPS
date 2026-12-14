package org.privatenav.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.privatenav.core.nav.OverspeedMode
import org.privatenav.core.server.ServerJson

class SettingsTest {
    @Test fun usMiles() { assertEquals(Units.MILES, defaultUnits("US")); assertEquals(Units.KILOMETERS, defaultUnits("DE")) }

    @Test fun settingsDefaults() {
        val s = Settings(units = Units.MILES)
        assertTrue(s.shareSpeeds); assertFalse(s.rememberRecents); assertEquals(OverspeedMode.VISUAL_AND_TONE, s.overspeed); assertEquals(ThemeMode.AUTO, s.theme)
    }

    @Test fun roundTrips() {
        val s = Settings(units = Units.KILOMETERS, serverAddresses = listOf("https://a.example"))
        assertEquals(s, ServerJson.decodeFromString(Settings.serializer(), ServerJson.encodeToString(Settings.serializer(), s)))
    }

    @Test fun v11Defaults() {
        val s = Settings(units = Units.MILES)
        assertFalse(s.cameraAlerts); assertFalse(s.handsFreeReport); assertTrue(s.junctionView)
        assertEquals(org.privatenav.core.hub.ReportType.HAZARD, s.handsFreeType)
    }

    @Test fun settingsStoredByV1DecodeWithV11Defaults() {
        val v1 = """{"onboarded":true,"serverAddresses":["https://a.example"],"units":"MILES","shareSpeeds":false}"""
        val s = ServerJson.decodeFromString(Settings.serializer(), v1)
        assertTrue(s.onboarded); assertFalse(s.shareSpeeds)
        assertFalse(s.cameraAlerts); assertFalse(s.handsFreeReport); assertTrue(s.junctionView)
    }
}
