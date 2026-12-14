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

@RunWith(RobolectricTestRunner::class)
class OnboardingTest {
    @get:Rule val compose = createComposeRule()

    private val checker = FakeChecker()
    private val graph = testGraph(checker)
    private lateinit var router: AppRouter

    private fun show(start: Screen) {
        router = AppRouter(start)
        val vm = OnboardingViewModel(graph, router)
        compose.setContent {
            PrivateNavTheme(false) {
                val stack by router.stack.collectAsState()
                when (stack.last()) {
                    Screen.Welcome -> WelcomeScreen { router.go(Screen.ChooseServer) }
                    Screen.ChooseServer -> ChooseServerScreen(vm)
                    Screen.AllowLocation -> AllowLocationScreen(vm) {}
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
        assertEquals(Screen.ChooseServer, router.current)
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
        show(Screen.AllowLocation)
        compose.onNodeWithText("Share road speeds").assertIsOn()
    }

    @Test fun notNowFinishesWithoutLocation() {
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
