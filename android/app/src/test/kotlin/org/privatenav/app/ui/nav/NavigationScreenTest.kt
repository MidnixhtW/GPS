package org.privatenav.app.ui.nav

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.performClick
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.routing.DriveState
import org.privatenav.app.routing.Lane
import org.privatenav.app.ui.theme.PrivateNavTheme
import org.privatenav.core.hub.Report
import org.privatenav.core.hub.ReportSource
import org.privatenav.core.hub.ReportType
import org.privatenav.core.nav.Prompt
import org.privatenav.core.voice.CueManeuver
import org.privatenav.core.voice.CueModifier
import org.privatenav.core.voice.ManeuverCue
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NavigationScreenTest {
    @get:Rule val compose = createComposeRule()

    private val drive = DriveState(
        cue = ManeuverCue(CueManeuver.TURN, CueModifier.RIGHT),
        distanceToManeuverM = 152.4,
        street = "Ponce de Leon Ave",
        remainingS = 720.0,
        remainingM = 5_000.0,
        speedKmh = 54.7,
        limitKmh = 56.33,
        navigating = true,
    )
    private val base = NavUi(drive = drive, serverName = "Georgia Community", destinationName = "Krog Street Market")
    private val crash = Report("c1", ReportType.CRASH, 33.75, -84.39, ReportSource.USER, 1_000, 1_008)

    private fun show(s: NavUi = base, onLeft: () -> Unit = {}, onRight: () -> Unit = {}) {
        compose.setContent {
            PrivateNavTheme(false) {
                NavContent(s, map = { Box(it) }, nowMs = 0L, onPromptLeft = onLeft, onPromptRight = onRight)
            }
        }
    }

    @Test fun turnSignSemantics() {
        show()
        compose.onNodeWithContentDescription("Next turn: in 500 feet, turn right onto Ponce de Leon Ave").assertIsDisplayed()
    }

    @Test fun speedSemantics() {
        show()
        compose.onNodeWithContentDescription("Your speed 34 miles per hour. Speed limit 35.").assertIsDisplayed()
    }

    // Audit minor 5: overspeed isn't told by color alone.
    @Test fun overspeedSaidInLabel() {
        show(base.copy(overspeed = true))
        compose.onNodeWithContentDescription("Your speed 34 miles per hour. Speed limit 35. Over the speed limit.").assertIsDisplayed()
    }

    @Test fun laneRowShowsActive() {
        val lanes = listOf(
            Lane(listOf("left"), false, null),
            Lane(listOf("straight", "right"), true, "right"),
            Lane(listOf("right"), false, null),
        )
        show(base.copy(drive = drive.copy(lanes = lanes)))
        compose.onNodeWithContentDescription("Use the middle lane").assertIsDisplayed()
        compose.onAllNodesWithTag("lane").assertCountEquals(3)
        compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Use this lane")).assertCountEquals(1)
    }

    @Test fun promptButtonsEqualSize() {
        var answer: Boolean? = null
        show(base.copy(prompt = Prompt.StillThere(crash, 400.0), promptSecondsLeft = 10), onLeft = { answer = false }, onRight = { answer = true })
        compose.onNodeWithText("Still there?").assertIsDisplayed()
        val left = compose.onNodeWithTag("prompt-left").assertHeightIsAtLeast(72.dp).getBoundsInRoot()
        val right = compose.onNodeWithTag("prompt-right").assertHeightIsAtLeast(72.dp).getBoundsInRoot()
        assertEquals((left.right - left.left).value, (right.right - right.left).value, 0.5f)
        assertEquals((left.bottom - left.top).value, (right.bottom - right.top).value, 0.5f)
        compose.onNodeWithTag("prompt-timer").assertIsDisplayed()
        compose.onNodeWithTag("prompt-right").performClick()
        assertEquals(true, answer)
    }

    @Test fun reducedMotionHidesTimer() {
        compose.setContent {
            PrivateNavTheme(false) {
                NavContent(base.copy(prompt = Prompt.StillThere(crash, 400.0), promptSecondsLeft = 6), map = { Box(it) }, nowMs = 0L, reducedMotion = true)
            }
        }
        compose.onNodeWithTag("prompt-timer").assertDoesNotExist()
    }

    @Test fun outsideHidesReportButton() {
        show(base.copy(reportVisible = false, pill = Pill.OUTSIDE_AREA))
        compose.onNodeWithContentDescription("Report something on the road").assertDoesNotExist()
    }

    /**
     * Spec §7.8: driving with no hub shows no Report button and no "outside your server's area" pill, from the first
     * frame (before any fix) and after fixes; nothing hints that something is missing.
     */
    @Test fun noHubNoReportButtonWhileDriving() {
        val graph = org.privatenav.app.testing.testGraph()
        val fake = org.privatenav.app.testing.FakeDriveSource(
            org.privatenav.core.geo.Polyline(listOf(org.privatenav.core.geo.LatLng(33.74, -84.388), org.privatenav.core.geo.LatLng(33.77, -84.388))),
        )
        val vm = NavigationViewModel(graph, fake, org.privatenav.app.testing.FakeRouteSource(), player = org.privatenav.app.testing.FakePlayer(), tickMs = 0, recheckMs = 0)
        vm.start()
        org.privatenav.app.testing.idle()
        assertEquals(false, vm.state.value.reportVisible)
        assertEquals(null, vm.state.value.pill)
        var t = 1_000L
        repeat(4) {
            t += 1_000
            kotlinx.coroutines.runBlocking { vm.onFix(org.privatenav.core.speeds.Fix(org.privatenav.core.geo.LatLng(33.75, -84.388), 14.0, 0.0, 5.0, t)) }
        }
        assertEquals(false, vm.state.value.reportVisible)
        assertEquals(null, vm.state.value.pill)
        assertEquals(null, vm.state.value.prompt)
        show(vm.state.value.copy(drive = drive))
        compose.onNodeWithContentDescription("Report something on the road").assertDoesNotExist()
        compose.onNodeWithText("Outside your server's area").assertDoesNotExist()
    }

    @Test fun reportButtonInside() {
        show()
        compose.onNodeWithContentDescription("Report something on the road").assertHasClickAction()
    }

    @Test fun reportButtonHiddenWhileCardShows() {
        var canceled = false
        compose.setContent {
            PrivateNavTheme(false) {
                NavContent(base, map = { Box(it) }, nowMs = 0L, reportHidden = true, onScrim = { canceled = true })
            }
        }
        compose.onNodeWithContentDescription("Report something on the road").assertDoesNotExist()
        compose.onNodeWithContentDescription("Next turn: in 500 feet, turn right onto Ponce de Leon Ave").assertIsDisplayed()
        compose.onNodeWithContentDescription("Cancel").performClick()
        assertTrue(canceled)
    }

    @Test fun arrivedCopy() {
        show(base.copy(arrived = true))
        compose.onNodeWithText("You've arrived").assertIsDisplayed()
        compose.onNodeWithText("Krog Street Market").assertIsDisplayed()
        compose.onNodeWithText("Done").assertHasClickAction()
    }

    // Audit I1: every driving prompt uses the bottom spot, in the trip bar's place; the turn sign stays on top.
    @Test fun promptsTakeTheTripBarsPlaceAtTheBottom() {
        listOf(
            Prompt.StillThere(crash, 400.0),
            Prompt.FasterRoute(org.privatenav.core.nav.RouteChoice("r"), 5, org.privatenav.core.nav.FasterReason.CLOSURE),
            Prompt.LeftArea("Georgia Community"),
        ).also { prompts ->
            var ui by androidx.compose.runtime.mutableStateOf(base.copy(prompt = prompts.first(), promptSecondsLeft = 10))
            compose.setContent { PrivateNavTheme(false) { NavContent(ui, map = { Box(it) }, nowMs = 0L) } }
            prompts.forEach { prompt ->
            ui = base.copy(prompt = prompt, promptSecondsLeft = 10)
            compose.waitForIdle()
            val sign = compose.onNodeWithContentDescription("Next turn: in 500 feet, turn right onto Ponce de Leon Ave").getBoundsInRoot()
            val answer = compose.onNodeWithTag("prompt-right").getBoundsInRoot()
            val root = compose.onRoot().getBoundsInRoot()
            assertTrue("$prompt answer is in the lower half", answer.top > (root.bottom - root.top) / 2)
            assertTrue(answer.top > sign.bottom)
            compose.onNodeWithContentDescription("End trip").assertDoesNotExist()
            }
        }
    }

    @Test fun tripBarBackWithoutPrompt() {
        show()
        compose.onNodeWithContentDescription("End trip").assertIsDisplayed()
    }

    // Audit I10: trip details use drive-m (20 sp), not the 14 sp label.
    @Test fun tripDetailsAre20sp() {
        show()
        val node = compose.onNodeWithText("3.1 mi", substring = true).fetchSemanticsNode()
        val layout = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(layout)
        assertEquals(20f, layout.first().layoutInput.style.fontSize.value, 0.01f)
    }
}
