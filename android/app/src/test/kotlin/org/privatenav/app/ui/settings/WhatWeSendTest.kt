package org.privatenav.app.ui.settings

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsProperties
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.testGraph
import org.privatenav.app.ui.theme.PrivateNavTheme
import org.privatenav.core.settings.Units
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Spec §8.2: each What We Send row shows only when its condition holds; the screen never says more or less than is sent. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h2400dp")
class WhatWeSendTest {
    @get:Rule val compose = createComposeRule()

    private val hub = WwsServer("Georgia Community", "georgia.privatenav.example", logsOff = true, full = false)
    private val full = WwsServer("Georgia Community", "georgia.privatenav.example", logsOff = true, full = true)

    private fun show(servers: List<WwsServer>, packName: String? = "Georgia", shareSpeeds: Boolean = true, host: String = "GitHub") =
        compose.setContent {
            PrivateNavTheme(false) { WhatWeSendContent(servers, Units.MILES, shareSpeeds, {}, downloadHost = host, packName = packName) }
        }

    /** Every text on the screen, in order (the title bar's back button has no text). */
    private fun texts(): List<String> = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
        .fetchSemanticsNodes().flatMap { n -> n.config[SemanticsProperties.Text].map { it.text } }

    private val download = "GitHub sees your internet address, which map (Georgia) and when. Nothing about your trips."
    private val local = "Nothing leaves this phone."
    private val routeLocal = "Nothing leaves this phone when the trip is inside your maps."
    private val never = listOf(
        "Never sent",
        "Your name, phone number or email. There is no account.",
        "Any ID for you or this phone.",
        "Your trip history. The app doesn't keep one.",
        "Your searches and routes, when they're inside your maps.",
        "Anything to advertisers, analytics or Google.",
        "Your saved parking spot. Directions to it are handled like any trip.",
    )
    private val tiles = "Map squares along your route plus a few random ones nearby, so the list doesn't trace where you're going."
    /** v1.1 disclosed it and it is still true: the hub gets the squares on screen, for their reports and traffic. */
    private val viewport = "The map squares you're looking at go too, for the reports and traffic on them."
    private val drive = "A piece of road and your speed on it. Each one is sent alone, 30 seconds to 15 minutes later. " +
        "Never the first or last third of a mile of a trip. You can turn this off."

    @Test fun packNoHub() {
        show(emptyList())
        assertEquals(
            listOf(
                "What We Send",
                "Your map, searches and routes stay on this phone. The app goes online only when you download or update a map.",
                "When you download or update a map", download,
                "When you search", local,
                "When you plan a route", routeLocal,
                "To draw the map", local,
            ) + never,
            texts(),
        )
    }

    @Test fun packAndHub() {
        show(listOf(hub))
        assertEquals(
            listOf(
                "What We Send",
                "Your map, searches and routes stay on this phone. Reports and traffic go to Georgia Community (georgia.privatenav.example).",
                "When you download or update a map", download,
                "When you search", local,
                "When you plan a route", routeLocal,
                "To draw the map", local,
                "To show reports and traffic", "$tiles $viewport",
                "When you report", "What it is, where (rounded to about 30 feet), and when (rounded to the minute).",
                "While you drive", drive, "Sharing road speeds is on.",
                "When you answer \"Still there?\"", "Which report, and your answer.",
            ) + never + listOf(
                "What the hub could see",
                "Georgia Community sees the reports you send, your votes, the map squares you look at, and map squares around " +
                    "your route plus random ones. It never gets your searches or routes.",
                "Georgia Community says it's set to keep no logs, but whoever runs it could change that. Choose one run by people you trust.",
            ),
            texts(),
        )
    }

    @Test fun packHubSpeedsOffHasNoDriveRow() {
        show(listOf(hub), shareSpeeds = false)
        compose.onNodeWithText("While you drive").assertDoesNotExist()
        compose.onNodeWithText("To show reports and traffic").assertExists()
    }

    @Test fun packHubAndFullServer() {
        show(listOf(full))
        val t = texts()
        assertEquals(
            "Your map, searches and routes stay on this phone while you're inside your maps. " +
                "Reports, traffic and trips outside your maps go to Georgia Community (georgia.privatenav.example).",
            t[1],
        )
        assertEquals(
            "Nothing leaves this phone when the trip is inside your maps. Outside them, Georgia Community gets your start, stops " +
                "and destination. While you drive outside them, it gets your spot again if you leave the route or when the app " +
                "checks for a faster way. So does a tap on \"Route with Georgia Community instead\".",
            t[t.indexOf("When you plan a route") + 1],
        )
        // The optional server search is only ever a tap, and the screen says what it sends.
        assertEquals(
            "Nothing leaves this phone. Only a tap on \"Search Georgia Community instead\" sends what you typed to Georgia Community.",
            t[t.indexOf("When you search") + 1],
        )
        assertEquals(
            "Georgia Community sees the reports you send, your votes, the map squares you look at, and map squares around your " +
                "route plus random ones. For trips outside your maps it also sees your route requests, and it sees a search only " +
                "when you tap to send it.",
            t[t.indexOf("What the server could see") + 1],
        )
        compose.onNodeWithText("To match your speed to a road, which map squares you drive through.", substring = true).assertExists()
    }

    /** Trips outside the maps go only to full servers; reports and traffic to every saved server (review Minor 4). */
    @Test fun packHubPlusOtherFullServerNamesEachForWhatItGets() {
        show(listOf(hub, WwsServer("Tri-County Nav", "tri.example.org", logsOff = true, full = true)))
        assertEquals(
            "Your map, searches and routes stay on this phone while you're inside your maps. Reports and traffic go to " +
                "Georgia Community (georgia.privatenav.example), Tri-County Nav (tri.example.org). Trips outside your maps go to " +
                "Tri-County Nav (tri.example.org).",
            texts()[1],
        )
    }

    /**
     * No map yet and only a hub (for instance while the first download waits for Wi-Fi): a hub is never searched,
     * routed or asked for map tiles, so those rows say nothing is sent; it gets reports and the squares on screen.
     */
    @Test fun noPackHubOnly() {
        show(listOf(hub), packName = null)
        assertEquals(
            listOf(
                "What We Send",
                "Only reports, your votes and the map squares you look at go to Georgia Community (georgia.privatenav.example). " +
                    "Search, routes and the map need a map on this phone or a full server, so nothing is sent for them.",
                "When you download or update a map", "GitHub sees your internet address, which map and when. Nothing about your trips.",
                "When you search", "Nothing is sent.",
                "When you plan a route", "Nothing is sent.",
                "To draw the map", "Nothing is sent.",
                "To show reports", "The map squares you're looking at, for the reports on them.",
                "When you report", "What it is, where (rounded to about 30 feet), and when (rounded to the minute).",
                "When you answer \"Still there?\"", "Which report, and your answer.",
                "Never sent",
                "Your name, phone number or email. There is no account.",
                "Any ID for you or this phone.",
                "Your trip history. The app doesn't keep one.",
                "Anything to advertisers, analytics or Google.",
                "Your saved parking spot. Directions to it are handled like any trip.",
                "What the hub could see",
                "Georgia Community sees the reports you send, your votes, the map squares you look at, and map squares around " +
                    "your route plus random ones. It never gets your searches or routes.",
                "Georgia Community says it's set to keep no logs, but whoever runs it could change that. Choose one run by people you trust.",
            ),
            texts(),
        )
    }

    /** No map installed: the v1.1 screen, plus the always-shown download row (spec §8.2). */
    @Test fun noPackFullServer() {
        show(listOf(full), packName = null)
        assertEquals(
            listOf(
                "What We Send",
                "Everything goes to one place: Georgia Community (georgia.privatenav.example). Nothing goes to anyone else.",
                "When you download or update a map", "GitHub sees your internet address, which map and when. Nothing about your trips.",
                "When you search", "The words you type, as you type them.",
                "When you plan a route",
                "Your start point, any stops, and where you're going. The server needs them to find the way. While you drive, it gets " +
                    "your spot again if you leave the route or when the app checks for a faster way.",
                "To draw the map", "Which map squares you're looking at, for the map and the traffic on it.",
                "To show reports",
                "Map squares along your route plus a few random ones nearby, so the list doesn't trace where you're going. The same " +
                    "squares bring fuel, charging, parking and cameras along your route.",
                "When you report", "What it is, where (rounded to about 30 feet), and when (rounded to the minute).",
                "While you drive", "$drive To match your speed to a road, which map squares you drive through.", "Sharing road speeds is on.",
                "When you answer \"Still there?\"", "Which report, and your answer.",
                "Never sent",
                "Your name, phone number or email. There is no account.",
                "Any ID for you or this phone.",
                "Your trip history. The app doesn't keep one.",
                "Anything to advertisers, analytics or Google.",
                "Your saved parking spot, unless you ask for directions to it. Then it goes to your server like any destination.",
                "What the server could see", "The server sees your searches and route requests when you make them.",
                "Georgia Community says it's set to keep no logs, but whoever runs it could change that. Choose a server run by people you trust.",
            ),
            texts(),
        )
    }

    @Test fun customSourceNamesHost() {
        val graph = testGraph()
        runBlocking { graph.settingsStore.update { it.copy(packSourceUrl = "https://maps.example.org/packs/") } }
        awaitTrue { graph.settings.value.packSourceUrl != null }
        val vm = SettingsViewModel(graph)
        compose.setContent { PrivateNavTheme(false) { WhatWeSendScreen(vm, onBack = {}) } }
        compose.onNodeWithText("maps.example.org sees your internet address, which map and when. Nothing about your trips.").assertExists()
        compose.onNodeWithText("GitHub", substring = true).assertDoesNotExist()
    }

    @Test fun githubSourceSaysGitHub() {
        val vm = SettingsViewModel(testGraph())
        compose.setContent { PrivateNavTheme(false) { WhatWeSendScreen(vm, onBack = {}) } }
        compose.onNodeWithText("GitHub sees your internet address, which map and when. Nothing about your trips.").assertExists()
    }
}
