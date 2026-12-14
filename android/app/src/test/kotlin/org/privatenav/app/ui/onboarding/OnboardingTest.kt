package org.privatenav.app.ui.onboarding

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasSetTextAction
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.AppRouter
import org.privatenav.app.Screen
import org.privatenav.app.testing.FakeChecker
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.testGraph
import org.privatenav.app.testing.testServer
import org.privatenav.app.ui.theme.PrivateNavTheme
import org.privatenav.core.server.CheckResult
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertFalse
import androidx.compose.ui.test.assertHasClickAction
import androidx.test.core.app.ApplicationProvider
import androidx.work.NetworkType
import androidx.work.WorkManager
import mockwebserver3.MockWebServer
import org.privatenav.app.testing.initTestWorkManager
import org.privatenav.core.testing.FixturePacks

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class OnboardingTest {
    @get:Rule val compose = createComposeRule()

    private val checker = FakeChecker()
    private val graph = testGraph(checker)
    private lateinit var router: AppRouter
    private val web = MockWebServer().also { it.start() }
    private val packServer = FixturePacks.Server(web)
    private val fx = FixturePacks()

    @Before fun setUp() {
        initTestWorkManager(graph)
        packServer.publish(fx, listOf(fx.pack()))
    }

    @After fun tearDown() = web.close()

    /** The pack source is the test's own server, so any request it gets is counted. */
    private fun useMockSource() = runBlocking {
        graph.settingsStore.update { it.copy(packSourceUrl = packServer.catalogUrl, trustedKeys = listOf(fx.trustedKey)) }
        awaitTrue { graph.settings.value.packSourceUrl == packServer.catalogUrl }
    }

    private var back: androidx.activity.OnBackPressedDispatcher? = null

    private fun show(start: Screen) {
        router = AppRouter(start)
        val vm = OnboardingViewModel(graph, router)
        compose.setContent {
            back = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            PrivateNavTheme(false) {
                val stack by router.stack.collectAsState()
                when (stack.last()) {
                    Screen.Welcome -> WelcomeScreen { router.go(Screen.GetMap) }
                    Screen.GetMap -> GetMapScreen(vm, onOtherSource = { router.go(Screen.PackSource) })
                    Screen.ChooseServer -> ChooseServerScreen(vm)
                    Screen.AllowLocation -> AllowLocationScreen(vm) {}
                    Screen.ReportsTraffic -> ReportsTrafficScreen(vm)
                    else -> Text("other screen")
                }
            }
        }
    }

    private fun settings() = runBlocking { graph.settingsStore.current() }

    @Test fun welcomeCopy() {
        show(Screen.Welcome)
        compose.onNodeWithText("Directions that don't track you").assertIsDisplayed()
        compose.onNodeWithText("No account, no phone number, no email.").assertIsDisplayed()
        compose.onNodeWithText("Get started").performClick()
        assertEquals(Screen.GetMap, router.current)
    }

    @Test fun welcomePromiseLine1() {
        show(Screen.Welcome)
        compose.onNodeWithText("Maps, search and directions run on this phone.").assertIsDisplayed()
    }

    /** Spec §7.8: Welcome, Get your map, Allow location, Reports and traffic (optional), then the map. */
    @Test fun order() {
        useMockSource()
        show(Screen.Welcome)
        compose.onNodeWithText("Get started").performClick()
        assertEquals(Screen.GetMap, router.current)
        compose.onNodeWithText("Georgia").performClick()
        compose.onNodeWithText("Get the Georgia map").performScrollTo().performClick()
        compose.onNodeWithText("Download over Wi-Fi").performScrollTo().performClick()
        awaitTrue { router.current == Screen.AllowLocation }
        compose.onNodeWithText("Not now").performScrollTo().performClick()
        awaitTrue { router.current == Screen.ReportsTraffic }
        compose.onNodeWithText("Not now").performScrollTo().performClick()
        assertEquals(listOf(Screen.Map), router.stack.value)
    }

    @Test fun getYourMapListsSnapshotWithoutNetwork() {
        useMockSource()
        show(Screen.GetMap)
        compose.onNodeWithText("Get your map").assertIsDisplayed()
        compose.onNodeWithText("Georgia").assertExists()
        compose.onNodeWithText("About 900 MB").assertExists()
        compose.onNodeWithText("This list comes with the app. Reading it contacts no one.").performScrollTo().assertExists()
        compose.onNodeWithText("Choose a map").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Georgia").performClick()
        compose.onNodeWithText("Get the Georgia map").performScrollTo().assertIsEnabled()
        assertEquals(0, web.requestCount)
    }

    @Test fun downloadGoesThroughDisclosure() {
        useMockSource()
        show(Screen.GetMap)
        compose.onNodeWithText("Georgia").performClick()
        compose.onNodeWithText("Get the Georgia map").performScrollTo().performClick()
        // The sheet first; nothing contacted, nothing queued.
        compose.onNodeWithText("Download the Georgia map").assertIsDisplayed()
        compose.onNodeWithText("Don't want that? Download from another source, or import a map file you got some other way.").assertExists()
        assertTrue(graph.packManager.needsDisclosure(graph.packManager.source()))
        assertEquals(org.privatenav.app.packs.PackJob.Idle, graph.packManager.job.value)
        compose.onNodeWithText("Download over Wi-Fi").performScrollTo().performClick()
        awaitTrue { router.current == Screen.AllowLocation }
        assertFalse(graph.packManager.needsDisclosure(graph.packManager.source()))
        val work = WorkManager.getInstance(ApplicationProvider.getApplicationContext()).getWorkInfosForUniqueWork("pack-georgia").get().single()
        assertEquals(NetworkType.UNMETERED, work.constraints.requiredNetworkType)
        // Queued for Wi-Fi: the source is contacted only when the download runs.
        assertEquals(0, web.requestCount)
    }

    @Test fun dismissingTheSheetContactsNoOne() {
        useMockSource()
        show(Screen.GetMap)
        compose.onNodeWithText("Georgia").performClick()
        compose.onNodeWithText("Get the Georgia map").performScrollTo().performClick()
        compose.runOnIdle { back!!.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithText("Download the Georgia map").assertDoesNotExist()
        assertEquals(Screen.GetMap, router.current)
        assertTrue(graph.packManager.needsDisclosure(graph.packManager.source()))
        assertEquals(0, web.requestCount)
    }

    /** Final review Minor 3: a file the app may no longer read is a failed import, not a crash. */
    @Test fun importOfAFileThatCantBeReadSaysSo() {
        val uri = android.net.Uri.parse("content://org.example.revoked/map.pnpack")
        val resolver = ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver
        org.robolectric.Shadows.shadowOf(resolver).registerInputStreamSupplier(uri) { throw SecurityException("permission revoked") }
        val vm = OnboardingViewModel(graph, AppRouter(Screen.GetMap))
        vm.import(uri)
        awaitTrue { vm.importFailed.value != null }
        assertEquals(OnboardingViewModel.ImportFailure(null), vm.importFailed.value)
    }

    @Test fun importPathAvailable() {
        show(Screen.GetMap)
        compose.onNodeWithText("Import a map file").performScrollTo().assertHasClickAction()
        compose.onNodeWithText("A .pnpack file you got some other way").assertExists()
    }

    @Test fun ownServerPathIsV1Flow() {
        checker.answers = { CheckResult.Found(testServer()) }
        show(Screen.GetMap)
        compose.onNodeWithText("I use my own server").performScrollTo().performClick()
        assertEquals(Screen.ChooseServer, router.current)
        compose.onNodeWithText("Georgia Community").performClick()
        compose.onNodeWithText("Use Georgia Community").performScrollTo().performClick()
        awaitTrue { router.current == Screen.AllowLocation }
        compose.onNodeWithText("It goes to Georgia Community", substring = true).assertExists()
        compose.onNodeWithText("Share road speeds").assertExists()
        compose.onNodeWithText("Not now").performScrollTo().performClick()
        // A server is a hub too: no Reports and traffic step.
        assertEquals(Screen.Map, router.stack.value.last())
        awaitTrue { settings().onboarded }
    }

    @Test fun reportsAndTrafficCopyAndNotNow() {
        show(Screen.ReportsTraffic)
        compose.onNodeWithText("Reports and traffic").assertIsDisplayed()
        compose.onNodeWithText("Optional").assertIsDisplayed()
        compose.onNodeWithText("Add a hub to see hazard reports and live traffic from other drivers. Optional. Everything else works without one.").assertIsDisplayed()
        compose.onNodeWithText("Community hubs").performScrollTo().assertExists()
        compose.onNodeWithText("Add by address").performScrollTo().assertExists()
        compose.onNodeWithText("This list comes with the app. Adding a hub contacts only that hub.").performScrollTo().assertExists()
        compose.onNodeWithText("Not now").performScrollTo().performClick()
        assertEquals(listOf(Screen.Map), router.stack.value)
        awaitTrue { settings().onboarded }
    }

    @Test fun finishingWithoutHubLeavesNoServer() {
        show(Screen.AllowLocation)
        // No server yet: nothing to say where location goes, and no speeds to share.
        compose.onNodeWithText("It goes to", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Share road speeds").assertDoesNotExist()
        compose.onNodeWithText("Not now").performScrollTo().performClick()
        awaitTrue { router.current == Screen.ReportsTraffic }
        compose.onNodeWithText("Not now").performScrollTo().performClick()
        assertEquals(Screen.Map, router.current)
        awaitTrue { settings().onboarded }
        assertTrue(graph.serverRepository.servers.value.isEmpty())
        assertTrue("no one contacted", checker.checked.isEmpty())
        assertEquals(0, web.requestCount)
    }

    @Test fun addingAHubContactsOnlyThatHubThenAsksAboutSpeeds() {
        checker.answers = { CheckResult.Found(testServer()) }
        show(Screen.ReportsTraffic)
        compose.onNodeWithText("Add").performScrollTo().performClick()
        awaitTrue { graph.serverRepository.servers.value.isNotEmpty() }
        assertEquals(listOf("https://georgia.privatenav.example"), checker.checked)
        compose.onNodeWithText("Added").performScrollTo().assertExists()
        compose.onNodeWithText("Share road speeds").performScrollTo().assertIsOn()
        compose.onNodeWithText("Done").performScrollTo().performClick()
        assertEquals(listOf(Screen.Map), router.stack.value)
        awaitTrue { settings().onboarded }
    }

    @Test fun chooseButtonDisabledUntilSelection() {
        show(Screen.ChooseServer)
        compose.onAllNodesWithText("Choose a server")[1].performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Georgia Community").performClick()
        compose.onNodeWithText("Use Georgia Community").performScrollTo().assertIsEnabled()
    }

    @Test fun choosingContactsOnlyThatServer() {
        checker.answers = { CheckResult.Found(testServer()) }
        show(Screen.ChooseServer)
        assertTrue(checker.checked.isEmpty())
        compose.onNodeWithText("Georgia Community").performClick()
        assertTrue("nothing contacted before confirm", checker.checked.isEmpty())
        compose.onNodeWithText("Use Georgia Community").performScrollTo().performClick()
        awaitTrue { router.current == Screen.AllowLocation }
        assertEquals(listOf("https://georgia.privatenav.example"), checker.checked)
        assertEquals(listOf("georgia.privatenav.example"), graph.serverRepository.servers.value.map { it.host })
        assertTrue(graph.allowlist.allows("georgia.privatenav.example"))
    }

    private fun checkOther(result: CheckResult): Unit {
        checker.answers = { result }
        compose.onNode(hasSetTextAction()).performScrollTo().performTextInput("bad.example")
        compose.onNodeWithText("Check").performScrollTo().performClick()
        compose.waitForIdle()
    }

    @Test fun anotherServerUnreachable() {
        show(Screen.ChooseServer)
        checkOther(CheckResult.Unreachable)
        compose.onNodeWithText("Couldn't reach that address. Check the spelling and try again.").assertExists()
        assertEquals(listOf("bad.example"), checker.checked)
    }

    @Test fun anotherServerNotPrivateNav() {
        show(Screen.ChooseServer)
        checkOther(CheckResult.NotPrivateNav)
        compose.onNodeWithText("That address isn't a Private Nav server.").assertExists()
    }

    @Test fun anotherServerLogsOn() {
        show(Screen.ChooseServer)
        checkOther(CheckResult.Found(testServer("Tri-County Nav", "https://tri.example", logsOff = false)))
        compose.onNodeWithText("This server doesn't say its logs are off. You can still add it.", substring = true).assertExists()
        compose.onNodeWithText("Use Tri-County Nav").performScrollTo().assertIsEnabled()
    }

    @Test fun speedSwitchDefaultsOn() {
        runBlocking { graph.serverRepository.add(testServer(), makePrimary = true) }
        awaitTrue { graph.serverRepository.servers.value.isNotEmpty() }
        show(Screen.AllowLocation)
        compose.onNodeWithText("Share road speeds").assertIsOn()
    }

    @Test fun notNowFinishesWithoutLocation() {
        runBlocking { graph.serverRepository.add(testServer(), makePrimary = true) }
        awaitTrue { graph.serverRepository.servers.value.isNotEmpty() }
        show(Screen.AllowLocation)
        compose.onNodeWithText("Not now").performScrollTo().performClick()
        assertEquals(Screen.Map, router.stack.value.last())
        awaitTrue { settings().onboarded }
        assertTrue(settings().shareSpeeds)
    }

    @Test fun routerBackRules() {
        val r = AppRouter(Screen.Map)
        assertEquals(false, r.back())
        r.go(Screen.Navigating)
        assertEquals(true, r.back())
        assertEquals(Screen.Navigating, r.current)
        r.replaceAll(Screen.Map); r.go(Screen.Search())
        assertTrue(r.back()); assertEquals(Screen.Map, r.current)
    }
}
