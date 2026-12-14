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
}
