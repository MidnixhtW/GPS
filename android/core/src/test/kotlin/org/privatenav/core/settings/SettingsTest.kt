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

    @Test fun v11JsonDecodesWithV2Defaults() {
        val v11 = """{"onboarded":true,"serverAddresses":["https://a.example"],"voiceMode":"ALL","units":"MILES","theme":"AUTO",
            |"shareSpeeds":true,"rememberRecents":false,"overspeed":"VISUAL_AND_TONE","cameraAlerts":true,
            |"handsFreeReport":false,"handsFreeType":"hazard","junctionView":true}""".trimMargin()
        val s = ServerJson.decodeFromString(Settings.serializer(), v11)
        assertTrue(s.onboarded); assertTrue(s.cameraAlerts)
        assertEquals(null, s.packSourceUrl)
        assertTrue(s.wifiOnly)
        assertFalse(s.autoUpdateChecks)
        assertEquals(emptyList<org.privatenav.core.pack.TrustedKey>(), s.trustedKeys)
        assertEquals(emptyList<String>(), s.disclosedSources)
        assertEquals(emptyMap<String, String>(), s.catalogSeen)
        assertEquals(null, s.lastPackId)
        assertEquals(emptyMap<String, String>(), s.trafficModes)
        assertFalse(s.migrationCardShown)
        assertEquals(null, s.staleNoticeShownFor)
    }

    @Test fun v2FieldsRoundTrip() {
        val s = Settings(
            units = Units.MILES, packSourceUrl = "https://mirror.example/packs/catalog.json", wifiOnly = false, autoUpdateChecks = true,
            trustedKeys = listOf(org.privatenav.core.pack.TrustedKey("k", "AAAA", "Mine")), disclosedSources = listOf("https://x.example/c.json"),
            catalogSeen = mapOf("u" to "2027-01-02T05:00:00Z"), lastPackId = "georgia", trafficModes = mapOf("georgia@2027-01-02" to "live"),
            migrationCardShown = true, staleNoticeShownFor = "georgia@2027-01-02", packsCheckedAt = 1_800_000_000_000,
        )
        assertEquals(s, ServerJson.decodeFromString(Settings.serializer(), ServerJson.encodeToString(Settings.serializer(), s)))
    }
}
