package org.privatenav.app.ui.search

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.AppRouter
import org.privatenav.app.Screen
import org.privatenav.app.testing.FakeHub
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.reply
import org.privatenav.app.testing.testGraph
import org.privatenav.app.testing.testServer
import org.privatenav.app.ui.theme.PrivateNavTheme
import org.privatenav.core.geo.LatLng
import org.privatenav.core.places.Place
import org.privatenav.core.places.PlaceKind
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SearchScreenTest {
    @get:Rule val compose = createComposeRule()

    private val photon = """{"type":"FeatureCollection","features":[
        {"type":"Feature","geometry":{"type":"Point","coordinates":[-84.3733,33.7851]},"properties":{"name":"Piedmont Park","city":"Atlanta","state":"Georgia"}},
        {"type":"Feature","geometry":{"type":"Point","coordinates":[-86.8,33.5]},"properties":{"name":"Piedmont","state":"Alabama"}}]}"""
    private val hold = java.util.concurrent.CountDownLatch(1)
    private val hub = FakeHub { r -> if (r.url.queryParameter("q") == "slow") { hold.await(10, java.util.concurrent.TimeUnit.SECONDS); reply(200, photon) } else if (r.url.queryParameter("q") == "zzzz") reply(200, """{"type":"FeatureCollection","features":[]}""") else reply(200, photon) }
    private val graph = testGraph()
    private val router = AppRouter(Screen.Search())
    private lateinit var vm: SearchViewModel

    private fun show() {
        runBlocking { graph.serverRepository.add(testServer(base = hub.base), makePrimary = true) }
        vm = SearchViewModel(graph, router, debounceMs = 10)
        compose.setContent { PrivateNavTheme(false) { SearchScreen(vm) {} } }
    }

    private fun type(q: String) {
        compose.onNode(hasSetTextAction()).performTextInput(q)
        awaitTrue { vm.results.value is SearchUi.Results || vm.results.value is SearchUi.NoResults || vm.results.value is SearchUi.Offline }
        compose.waitForIdle()
    }

    @After fun close() {
        hold.countDown()
        hub.close()
    }

    /** Owner audit R3: "Searching…" is a polite live region while results load (WCAG 4.1.3). */
    @Test fun searchingIsAnnouncedPolitely() {
        show()
        compose.onNode(hasSetTextAction()).performTextInput("slow")
        awaitTrue { vm.results.value is SearchUi.Loading }
        compose.waitForIdle()
        compose.onNode(hasText("Searching…") and SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertIsDisplayed()
        hold.countDown()
        awaitTrue { vm.results.value is SearchUi.Results }
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodes(hasText("Searching…")).fetchSemanticsNodes().size)
    }

    @Test fun noteNamesServer() {
        show()
        compose.onNodeWithText("Searches go to Georgia Community and nowhere else. Nothing you search is saved.").assertIsDisplayed()
        compose.onNodeWithText("Search for an address or place. Nothing you search is saved.").assertIsDisplayed()
    }

    @Test fun outsideResultMarked() {
        show()
        type("piedmont")
        compose.onNodeWithText("Piedmont Park").assertIsDisplayed()
        assertEquals(1, compose.onAllNodes(hasText("Outside Georgia Community's area")).fetchSemanticsNodes().size)
        assertEquals(listOf("/search/api?q=piedmont&limit=10&lang=en"), hub.paths)
    }

    @Test fun noResultsCopy() {
        show()
        type("zzzz")
        compose.onNodeWithText("No places match \"zzzz\". Check the spelling, or try a nearby street or town.").assertIsDisplayed()
    }

    @Test fun recentsNotStoredWhenOff() {
        show()
        type("piedmont")
        compose.onNodeWithText("Piedmont Park").performClick()
        assertTrue(router.current is Screen.Preview)
        Thread.sleep(200)
        assertTrue(graph.placesStore.places.value.none { it.kind == PlaceKind.RECENT })
    }

    @Test fun recentsStoredWhenOn() {
        runBlocking { graph.settingsStore.update { it.copy(rememberRecents = true) } }
        awaitTrue { graph.settings.value.rememberRecents }
        show()
        type("piedmont")
        compose.onNodeWithText("Piedmont Park").performClick()
        awaitTrue { graph.placesStore.places.value.any { it.kind == PlaceKind.RECENT } }
    }

    @Test fun homeShownWhenEmpty() {
        runBlocking { graph.placesStore.save(Place("h", "12 Oak St", "Atlanta", LatLng(33.7, -84.4), PlaceKind.HOME)) }
        show()
        compose.onNodeWithText("Home").assertIsDisplayed()
        compose.onNodeWithText("12 Oak St").assertIsDisplayed()
    }

    @Test fun saveAsHome() {
        show()
        type("piedmont")
        compose.onNodeWithContentDescription("More options for Piedmont Park").performClick()
        compose.onNodeWithText("Save as Home").performClick()
        awaitTrue { graph.placesStore.places.value.any { it.kind == PlaceKind.HOME && it.name == "Piedmont Park" } }
    }

    // Audit I6: every saved place, Home and Work included, can be erased from the phone.
    @Test fun homeAndWorkCanBeRemoved() {
        runBlocking {
            graph.placesStore.save(Place("h", "12 Oak St", "Atlanta", LatLng(33.7, -84.4), PlaceKind.HOME))
            graph.placesStore.save(Place("w", "1 Peachtree", "Atlanta", LatLng(33.75, -84.39), PlaceKind.WORK))
        }
        show()
        compose.onNodeWithContentDescription("Remove 12 Oak St").performClick()
        compose.onNodeWithContentDescription("Remove 1 Peachtree").performClick()
        awaitTrue { graph.placesStore.places.value.isEmpty() }
    }

    // Audit minor 14: a favorite at Home's coordinates no longer replaces Home.
    @Test fun favoriteAtHomeKeepsHome() {
        show()
        type("piedmont")
        val row = (vm.results.value as SearchUi.Results).items.first()
        vm.save(row, PlaceKind.HOME)
        awaitTrue { graph.placesStore.places.value.size == 1 }
        vm.save(row, PlaceKind.FAVORITE)
        awaitTrue { graph.placesStore.places.value.size == 2 }
        assertEquals(setOf(PlaceKind.HOME, PlaceKind.FAVORITE), graph.placesStore.places.value.map { it.kind }.toSet())
    }
}
