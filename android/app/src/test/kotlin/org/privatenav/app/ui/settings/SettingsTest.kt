package org.privatenav.app.ui.settings

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.testing.FakeChecker
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.testGraph
import org.privatenav.app.testing.testServer
import org.privatenav.app.ui.theme.PrivateNavTheme
import org.privatenav.core.geo.LatLng
import org.privatenav.core.nav.OverspeedMode
import org.privatenav.core.places.Place
import org.privatenav.core.places.PlaceKind
import org.privatenav.core.server.CheckResult
import org.privatenav.core.settings.Units
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class SettingsTest {
    @get:Rule val compose = createComposeRule()

    private val georgia = testServer()
    private val triCounty = testServer(name = "Tri-County Nav", base = "https://tri.example.org", segments = true)
    private val checker = FakeChecker { a ->
        when (a) {
            georgia.address -> CheckResult.Found(georgia)
            triCounty.address -> CheckResult.Found(triCounty)
            else -> CheckResult.NotPrivateNav
        }
    }
    private val graph = testGraph(checker)
    private val vm = SettingsViewModel(graph)

    private fun withPrimary() {
        runBlocking { graph.serverRepository.add(georgia, makePrimary = true) }
        awaitTrue { vm.servers.value.isNotEmpty() }
    }

    private fun settings() = graph.settings.value

    private fun showWws() = compose.setContent { PrivateNavTheme(false) { WhatWeSendScreen(vm, onBack = {}) } }
    private fun showSettings() = compose.setContent { PrivateNavTheme(false) { SettingsScreen(vm, {}, {}, {}) } }
    private fun showServers() = compose.setContent { PrivateNavTheme(false) { ServersScreen(vm, onBack = {}) } }

    @Test fun whatWeSendNamesServerAndHost() {
        withPrimary()
        showWws()
        compose.onNodeWithText(
            "Everything goes to one place: Georgia Community (georgia.privatenav.example). Nothing goes to anyone else.",
        ).assertExists()
        compose.onNodeWithText("rounded to about 30 feet", substring = true).assertExists()
        compose.onNodeWithText("Never the first or last third of a mile of a trip. You can turn this off.", substring = true).assertExists()
        compose.onNodeWithText("Sharing road speeds is on.").assertExists()
    }

    @Test fun whatWeSendMetric() {
        withPrimary()
        vm.set { it.copy(units = Units.KILOMETERS, shareSpeeds = false) }
        awaitTrue { settings().units == Units.KILOMETERS }
        showWws()
        compose.onNodeWithText("rounded to about 10 meters", substring = true).assertExists()
        compose.onNodeWithText("first or last 500 meters", substring = true).assertExists()
        compose.onNodeWithText("Sharing road speeds is off.").assertExists()
    }

    @Test fun neverSentBox() {
        withPrimary()
        showWws()
        compose.onNodeWithText("Anything to advertisers, analytics or Google.").assertExists()
        compose.onNodeWithText("Choose a server run by people you trust.", substring = true).assertExists()
    }

    // Audit I8 / privacy I7: What We Send says exactly what this build sends, with the decided copy.
    @Test fun whatWeSendRouteStopsAndSegmentTiles() {
        withPrimary()
        showWws()
        compose.onNodeWithText("Your start point, any stops, and where you're going. The server needs them to find the way.", substring = true).assertExists()
        compose.onNodeWithText("To match your speed to a road, which map squares you drive through.", substring = true).assertExists()
        compose.onNodeWithText("30 seconds to 15 minutes later", substring = true).assertExists()
        compose.onNodeWithText("says it's set to keep no logs", substring = true).assertExists()
    }

    @Test fun whatWeSendHidesSegmentTilesWhenSharingOff() {
        withPrimary()
        vm.set { it.copy(shareSpeeds = false) }
        awaitTrue { !settings().shareSpeeds }
        showWws()
        compose.onNodeWithText("which map squares you drive through", substring = true).assertDoesNotExist()
    }

    @Test fun whatWeSendNamesEveryServer() {
        withPrimary()
        runBlocking { graph.serverRepository.add(triCounty, makePrimary = false) }
        awaitTrue { vm.servers.value.size == 2 }
        showWws()
        compose.onNodeWithText(
            "Everything goes to the servers you chose, and each one only while you're inside its area: " +
                "Georgia Community (georgia.privatenav.example), Tri-County Nav (tri.example.org). Nothing goes to anyone else.",
        ).assertExists()
    }

    @Test fun whatWeSendLogsOnServer() {
        runBlocking { graph.serverRepository.add(testServer(logsOff = false), makePrimary = true) }
        awaitTrue { vm.servers.value.isNotEmpty() }
        showWws()
        compose.onNodeWithText(
            "Georgia Community doesn't say its logs are off, so it may keep your searches and route requests. Choose a server run by people you trust.",
        ).assertExists()
        compose.onNodeWithText("says it's set to keep no logs", substring = true).assertDoesNotExist()
    }

    @Test fun recentsOffClearsThem() {
        val p = Place("r1", "Krog Street Market", null, LatLng(33.757, -84.364), PlaceKind.RECENT)
        vm.set { it.copy(rememberRecents = true) }
        awaitTrue { settings().rememberRecents }
        runBlocking { graph.placesStore.addRecent(p, true) }
        assertTrue(graph.placesStore.places.value.any { it.kind == PlaceKind.RECENT })
        vm.set { it.copy(rememberRecents = false) }
        awaitTrue { !settings().rememberRecents && graph.placesStore.places.value.none { it.kind == PlaceKind.RECENT } }
    }

    @Test fun shareSpeedsSwitch() {
        withPrimary()
        showSettings()
        compose.onNode(hasText("Share road speeds") and hasClickAction(), useUnmergedTree = false).performScrollTo().assertIsOn().performClick()
        awaitTrue { !settings().shareSpeeds }
        compose.onNode(hasText("Share road speeds") and hasClickAction()).assertIsOff()
    }

    /** Spec §7.8: with no hub the speed-sharing and hands-free rows are hidden, not greyed out. */
    @Test fun noHubNoShareSpeedsRow() {
        showSettings()
        compose.onNodeWithText("Remember recent places").performScrollTo()
        compose.onNodeWithText("Share road speeds").assertDoesNotExist()
        compose.onNodeWithText("Hands-free report").assertDoesNotExist()
    }

    /** Spec §7.8: the Server section becomes Hub; a full server still appears in the same list. */
    @Test fun serverSectionReadsHub() {
        withPrimary()
        showSettings()
        compose.onNodeWithText("Hub").performScrollTo()
        compose.onNodeWithText("Server").assertDoesNotExist()
        compose.onNodeWithText("Georgia Community").performScrollTo()
    }

    @Test fun noHubSettingsShowsAddAHub() {
        var opened = 0
        compose.setContent { PrivateNavTheme(false) { SettingsScreen(vm, {}, onServers = { opened++ }, {}) } }
        compose.onNodeWithText("Reports and traffic").performScrollTo()
        compose.onNodeWithText("Add a hub").performClick()
        assertEquals(1, opened)
    }

    @Test fun withHubEverythingAsV11() {
        withPrimary()
        showSettings()
        compose.onNodeWithText("Hands-free report").performScrollTo()
        compose.onNode(hasText("Share road speeds") and hasClickAction()).performScrollTo()
        compose.onNodeWithText("Add a hub").assertDoesNotExist()
        compose.onNodeWithText("Georgia Community").performScrollTo()
    }

    @Test fun speedAlertOptions() {
        showSettings()
        assertEquals(OverspeedMode.VISUAL_AND_TONE, settings().overspeed)
        compose.onNodeWithText("On screen and sound").performScrollTo().assertIsSelected()
        compose.onNodeWithText("On screen").performScrollTo().performClick()
        awaitTrue { settings().overspeed == OverspeedMode.VISUAL }
        compose.onNodeWithText("On screen").assertIsSelected()
    }

    @Test fun routeOptionsAndAbout() {
        showSettings()
        compose.onNodeWithText("Avoid tolls").performScrollTo().performClick()
        awaitTrue { settings().routeOptions.avoidTolls }
        compose.onNodeWithText("Calm, US English").performScrollTo().assertExists()
        compose.onNodeWithText("Map data: © OpenStreetMap contributors").performScrollTo().assertExists()
        compose.onNodeWithText("Source code: GPL-3.0", substring = true).performScrollTo().assertExists()
    }

    @Test fun communityAddShowsAdded() {
        withPrimary()
        checker.checked.clear()
        runBlocking { graph.serverRepository.remove(georgia.address) }
        awaitTrue { vm.servers.value.isEmpty() }
        showServers()
        compose.onNodeWithText("Add").performScrollTo().performClick()
        awaitTrue { vm.servers.value.any { it.address == georgia.address } }
        assertEquals(listOf(georgia.address), checker.checked)
        compose.onNodeWithText("Added").performScrollTo().assertExists()
        compose.onNodeWithText("This list comes with the app. Adding a server contacts only that server.").performScrollTo().assertExists()
    }

    /** Spec §15.7: the community list says which entries are full servers and which are hubs only. */
    @Test fun communityListShowsKind() {
        // The bundled list's entry (full), and a hub-only entry, in one page.
        val hub = org.privatenav.core.server.CommunityEntry("Macon Hub", "https://hub.example.org", "Macon, Georgia", kotlinx.serialization.json.buildJsonObject {}, kind = "hub")
        compose.setContent {
            PrivateNavTheme(false) {
                androidx.compose.foundation.layout.Column {
                    (vm.community + hub).forEach { CommunityRow(it, added = false, checking = false, error = null, onAdd = {}) }
                }
            }
        }
        compose.onNodeWithText("Full server: maps, search, routes, reports and traffic").assertExists()
        compose.onNodeWithText("Hub: reports and traffic only").assertExists()
    }

    @Test fun addByAddressShowsFoundCard() {
        withPrimary()
        showServers()
        compose.onNodeWithText("Server address").performTextInput(triCounty.address)
        compose.onNodeWithText("Check").performClick()
        awaitTrue { vm.check.value is CheckResult.Found }
        compose.onNodeWithText("Covers Georgia.").assertExists()
        compose.onNodeWithText("Logs off.").assertExists()
        compose.onNodeWithText("Add this server").performClick()
        awaitTrue { vm.servers.value.size == 2 }
        assertEquals(georgia.address, vm.servers.value.first().address) // adding never changes the primary
        assertEquals(listOf(triCounty.address), checker.checked.filter { it != georgia.address })
    }

    @Test fun notAServerMessage() {
        showServers()
        compose.onNodeWithText("Server address").performTextInput("https://example.com")
        compose.onNodeWithText("Check").performClick()
        awaitTrue { vm.check.value == CheckResult.NotPrivateNav }
        compose.onNodeWithText("That address isn't a Private Nav server.").assertExists()
        assertFalse(vm.servers.value.any { it.address == "https://example.com" })
    }
}
