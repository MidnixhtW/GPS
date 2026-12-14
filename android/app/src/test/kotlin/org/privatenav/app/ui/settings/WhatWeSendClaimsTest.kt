package org.privatenav.app.ui.settings

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.AppRouter
import org.privatenav.app.Screen
import org.privatenav.app.testing.FakeHub
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.installFixturePack
import org.privatenav.app.testing.pass
import org.privatenav.app.testing.serverInfo
import org.privatenav.app.testing.testGraph
import org.privatenav.app.ui.map.MapViewModel
import org.privatenav.app.ui.search.SearchUi
import org.privatenav.app.ui.search.SearchViewModel
import org.privatenav.app.ui.theme.PrivateNavTheme
import org.privatenav.core.geo.BBox
import org.privatenav.core.server.Server
import org.privatenav.core.testing.FixturePacks
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What We Send against what the app actually sends: for each state the screen is read, then the map is browsed and a
 * search typed, and every request the saved server got is checked against a row that discloses it (review C1, I1).
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h2400dp")
class WhatWeSendClaimsTest {
    @get:Rule val compose = createComposeRule()
    private val hub = FakeHub()
    private val graph = testGraph()
    private val box = BBox(-84.40, 33.74, -84.38, 33.76)

    @After fun close() = hub.close()

    private fun hubOnly(): Server {
        val info = serverInfo("Georgia Community", hub.base)
        return Server.from(hub.base, info.copy(services = info.services.copy(routing = null, tiles = null, search = null)))!!
    }

    private fun installPack() {
        installFixturePack(graph.packManager.store, FixturePacks())
        runBlocking { graph.packManager.startUp() }
        awaitTrue { graph.packManager.registry.value.packs.isNotEmpty() }
    }

    private fun screenTexts(): String {
        val vm = SettingsViewModel(graph)
        compose.setContent { PrivateNavTheme(false) { WhatWeSendScreen(vm, onBack = {}) } }
        compose.waitForIdle()
        return compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
            .flatMap { n -> n.config[SemanticsProperties.Text].map { it.text } }.joinToString("\n")
    }

    /** Browses the map and types a search; returns every request the server got. */
    private fun browseAndSearch(): List<String> {
        val map = MapViewModel(graph, debounceMs = 20, toastMs = 60_000)
        map.onViewport(box)
        pass(300)
        val search = SearchViewModel(graph, AppRouter(Screen.Search()), debounceMs = 10)
        search.setQuery("piedmont")
        awaitTrue { search.results.value !is SearchUi.Empty && search.results.value !is SearchUi.Loading }
        pass(200)
        return hub.paths.toList()
    }

    private fun assertDisclosed(paths: List<String>, text: String) {
        for (p in paths) {
            when {
                p.startsWith("/v1/reports?tile=") || p.startsWith("/v1/speeds?tile=") ->
                    assertTrue("$p but the screen doesn't say the squares on screen go to the hub:\n$text", text.contains("map squares you're looking at") || text.contains("Which map squares you're looking at"))
                else -> throw AssertionError("request $p is not disclosed for this state:\n$text")
            }
        }
    }

    @Test fun packAndHub() {
        installPack()
        runBlocking { graph.serverRepository.add(hubOnly(), makePrimary = true) }
        val text = screenTexts()
        val paths = browseAndSearch()
        assertTrue("browsing the map reaches the hub", paths.any { it.startsWith("/v1/reports?tile=") })
        assertDisclosed(paths, text)
        assertFalse(paths.any { it.startsWith("/search") })
    }

    @Test fun noPackHubOnly() {
        runBlocking { graph.serverRepository.add(hubOnly(), makePrimary = true) }
        val text = screenTexts()
        val paths = browseAndSearch()
        assertTrue(paths.any { it.startsWith("/v1/reports?tile=") })
        assertDisclosed(paths, text)
        // The search row says nothing is sent, and nothing was.
        assertTrue(text.contains("When you search\nNothing is sent."))
        assertFalse(paths.any { it.startsWith("/search") })
    }

    @Test fun packNoHub() {
        installPack()
        val text = screenTexts()
        assertFalse(text.contains("To show reports"))
        assertEquals(emptyList<String>(), browseAndSearch())
    }

    /**
     * Map + full server (re-review Minor 4): browsing and typing stay local; only the tap sends the search, and only a
     * trip outside the maps is routed by the server, as the rows say. (A server route can't run on the JVM, Ferrostar's
     * adapter is native, so the trip is checked against the same chooser the route provider uses.)
     */
    @Test fun packAndFullServer() {
        installPack()
        // A full server whose area is past the map's northern edge (Chattanooga), so a trip there leaves the map.
        val north = """{"type":"Polygon","coordinates":[[[-85.6,35.3],[-85.0,35.3],[-85.0,35.8],[-85.6,35.8],[-85.6,35.3]]]}"""
        val full = Server.from(hub.base, serverInfo("Georgia Community", hub.base, coverage = north))!!
        runBlocking { graph.serverRepository.add(full, makePrimary = true) }
        val text = screenTexts()
        val paths = browseAndSearch()
        assertDisclosed(paths, text)
        assertFalse("typing searches the map on the phone", paths.any { it.startsWith("/search") })

        // The tap: one search request, disclosed by the search row.
        val search = SearchViewModel(graph, AppRouter(Screen.Search()), debounceMs = 10)
        search.setQuery("chattanooga")
        pass(100)
        search.searchServerInstead()
        awaitTrue { hub.paths.any { it.startsWith("/search") } }
        assertTrue(text, text.contains("Only a tap on \"Search Georgia Community instead\" sends what you typed to Georgia Community."))

        // Trips: inside the map, the phone; outside it, the full server, with reroutes, as the route row says.
        val inside = listOf(org.privatenav.core.geo.LatLng(33.75, -84.39), org.privatenav.core.geo.LatLng(33.80, -84.35))
        val outside = listOf(org.privatenav.core.geo.LatLng(35.5, -85.3), org.privatenav.core.geo.LatLng(35.6, -85.2))
        fun choose(points: List<org.privatenav.core.geo.LatLng>) =
            org.privatenav.core.services.chooseRoute(graph.packManager.registry.value, graph.serverRepository.registry.value, points)
        assertTrue(choose(inside) is org.privatenav.core.services.RouteChoice.Local)
        assertEquals(full.address, (choose(outside) as org.privatenav.core.services.RouteChoice.Server).server.address)
        assertTrue(text, text.contains("Nothing leaves this phone when the trip is inside your maps."))
        assertTrue(text, text.contains("Outside them, Georgia Community gets your start, stops and destination."))
        assertTrue(text, text.contains("While you drive outside them, it gets your spot again if you leave the route or when the app checks for a faster way."))
    }
}
