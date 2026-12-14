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
import org.privatenav.app.testing.pass
import okhttp3.HttpUrl.Companion.toHttpUrl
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

    private fun show(server: org.privatenav.core.server.Server? = testServer(base = hub.base)) {
        if (server != null) runBlocking { graph.serverRepository.add(server, makePrimary = true) }
        vm = SearchViewModel(graph, router, debounceMs = 10)
        compose.setContent { PrivateNavTheme(false) { SearchScreen(vm) {} } }
    }

    /** An installed pack whose search.sqlite holds the hand-written Georgia rows. */
    private fun installPack() {
        val fx = org.privatenav.core.testing.FixturePacks()
        val pack = org.privatenav.app.testing.installFixturePack(graph.packStore, fx, fx.pack())
        org.privatenav.core.testing.SearchFixtures.write(pack.file("search").apply { delete() }, org.privatenav.core.testing.SearchFixtures.GEORGIA)
    }

    private fun hubOnly(): org.privatenav.core.server.Server {
        val info = org.privatenav.app.testing.serverInfo("Georgia Hub", hub.base)
        return org.privatenav.core.server.Server.from(hub.base, info.copy(services = info.services.copy(routing = null)))!!
    }

    private fun type(q: String) {
        compose.runOnIdle { vm.setQuery("") }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput(q)
        awaitTrue { vm.results.value.let { it is SearchUi.Results || it is SearchUi.NoResults || it is SearchUi.NoLocalResults || it is SearchUi.Offline } }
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

    // Spec §7.3, §7.6: with a pack, search runs on the phone; the server is asked only when the user taps for it.
    @Test fun withPackSearchIsLocal() {
        installPack()
        show()
        type("piedmont hosp")
        compose.onNodeWithText("Piedmont Hospital").assertIsDisplayed()
        compose.onNodeWithText("Hospital, Atlanta").assertIsDisplayed()
        type("peachtree")
        pass(300)
        assertEquals(emptyList<String>(), hub.paths)
    }

    @Test fun noteSaysStaysOnPhone() {
        installPack()
        show()
        compose.onNodeWithText("Searches stay on this phone.").assertIsDisplayed()
        assertEquals(0, compose.onAllNodes(hasText("Searches go to Georgia Community and nowhere else. Nothing you search is saved.")).fetchSemanticsNodes().size)
    }

    @Test fun noLocalResultOffersServer() {
        installPack()
        show()
        type("zzzz")
        compose.onNodeWithText("No places match \"zzzz\" in your maps. Check the spelling, or try a nearby street or town.").assertIsDisplayed()
        compose.onNodeWithText("Sends what you typed to Georgia Community").assertIsDisplayed()
        pass(300)
        assertEquals("never automatic", emptyList<String>(), hub.paths)
        compose.onNodeWithText("Search Georgia Community instead").performClick()
        awaitTrue { vm.results.value is SearchUi.Results || vm.results.value is SearchUi.NoResults }
        compose.waitForIdle()
        assertEquals(1, hub.paths.size)
        val url = "http://x${hub.paths.single()}".toHttpUrl()
        assertEquals(setOf("q", "limit", "lang"), url.queryParameterNames)
        assertEquals("zzzz", url.queryParameter("q"))
        // The answer is the server's, and the note says where this search went.
        compose.onNodeWithText("Searches go to Georgia Community and nowhere else. Nothing you search is saved.").assertIsDisplayed()
        // Typing again searches the phone again.
        type("piedmont park")
        compose.onNodeWithText("Searches stay on this phone.").assertIsDisplayed()
        pass(300)
        assertEquals(1, hub.paths.size)
    }

    @Test fun localResultsOfferNoServerRow() {
        installPack()
        show()
        type("piedmont")
        assertEquals(0, compose.onAllNodes(hasText("Search Georgia Community instead")).fetchSemanticsNodes().size)
    }

    @Test fun noPackUsesServerAsV1() {
        show()
        type("piedmont")
        compose.onNodeWithText("Piedmont Park").assertIsDisplayed()
        compose.onNodeWithText("Searches go to Georgia Community and nowhere else. Nothing you search is saved.").assertIsDisplayed()
        assertEquals(listOf("/search/api?q=piedmont&limit=10&lang=en"), hub.paths)
    }

    @Test fun hubOnlyNeverSearched() {
        installPack()
        show(hubOnly())
        type("zzzz")
        assertEquals(0, compose.onAllNodes(hasText("Search Georgia Hub instead")).fetchSemanticsNodes().size)
        compose.onNodeWithText("No places match \"zzzz\" in your maps. Check the spelling, or try a nearby street or town.").assertIsDisplayed()
        pass(300)
        assertEquals(emptyList<String>(), hub.paths)
    }

    @Test fun hubOnlyWithoutPackNeverSearched() {
        show(hubOnly())
        compose.onNode(hasSetTextAction()).performTextInput("piedmont")
        awaitTrue { vm.results.value is SearchUi.Unavailable }
        compose.waitForIdle()
        compose.onNodeWithText("Download a map to search on this phone.").assertIsDisplayed()
        pass(300)
        assertEquals(emptyList<String>(), hub.paths)
    }

    // Review Focus 5: what's typed never reaches SQLite as syntax.
    @Test fun operatorsTypedLocallyNeverCrash() {
        installPack()
        show()
        for (q in listOf("\"", "*", "-", "NEAR", "AND", "(", "a:b", "piedmont*", "\"piedmont\"", "NEAR(piedmont park)")) {
            compose.runOnIdle { vm.setQuery("") }
            assertEquals(SearchUi.Empty, vm.results.value)
            compose.runOnIdle { vm.setQuery(q) }
            awaitTrue { vm.results.value is SearchUi.Results || vm.results.value is SearchUi.NoLocalResults || vm.results.value is SearchUi.Unavailable }
            assertTrue(q, vm.results.value !is SearchUi.Unavailable)
        }
        assertEquals("no SQL error may be swallowed", 0, graph.localSearchErrors.get())
        // "piedmont*" and "\"piedmont\"" are plain words: they find Piedmont.
        compose.runOnIdle { vm.setQuery("") }
        compose.runOnIdle { vm.setQuery("\"piedmont\" hosp*") }
        awaitTrue { vm.results.value is SearchUi.Results }
        assertEquals("Piedmont Hospital", (vm.results.value as SearchUi.Results).items.first().result.name)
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
