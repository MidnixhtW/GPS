package org.privatenav.app.ui.nav

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.routing.DriveState
import org.privatenav.app.routing.Lane
import org.privatenav.app.testing.FakeDriveSource
import org.privatenav.app.testing.FakeHub
import org.privatenav.app.testing.FakePlayer
import org.privatenav.app.testing.FakeRouteSource
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.idle
import org.privatenav.app.testing.testGraph
import org.privatenav.app.testing.testServer
import org.privatenav.app.ui.theme.PrivateNavTheme
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline
import org.privatenav.core.nav.Branch
import org.privatenav.core.voice.CueManeuver
import org.privatenav.core.voice.CueModifier
import org.privatenav.core.voice.ManeuverCue
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HudJunctionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val hub = FakeHub()
    private val graph = testGraph()
    private val drive = FakeDriveSource(Polyline(listOf(LatLng(33.74, -84.388), LatLng(33.77, -84.388))))
    private val lanes = listOf(
        Lane(listOf("left"), false, null),
        Lane(listOf("straight"), false, null),
        Lane(listOf("straight", "right"), true, "right"),
        Lane(listOf("right"), true, "right"),
    )
    private val rightTurn = DriveState(
        cue = ManeuverCue(CueManeuver.TURN, CueModifier.RIGHT),
        distanceToManeuverM = 400.0,
        lanes = lanes,
        speedKmh = 54.7,
        navigating = true,
    )

    @After fun close() = hub.close()

    private fun vm(junction: Boolean = true): NavigationViewModel {
        runBlocking {
            graph.settingsStore.update { it.copy(junctionView = junction) }
            graph.serverRepository.add(testServer(base = hub.base), makePrimary = true)
        }
        awaitTrue { graph.settings.value.junctionView == junction }
        return NavigationViewModel(graph, drive, FakeRouteSource(), player = FakePlayer(), tickMs = 0, recheckMs = 0)
            .also { it.start(); idle() }
    }

    @Test fun junctionShownWithinEightHundredMetersWithLanes() {
        val vm = vm()
        drive.drive.value = rightTurn
        idle()
        val j = vm.state.value.junction
        assertNotNull(j)
        assertEquals(Branch.RIGHT, j!!.branch)
        assertEquals(listOf(false, false, true, true), j.lanes.map { it.use })
        drive.drive.value = rightTurn.copy(distanceToManeuverM = 900.0)
        idle()
        assertNull(vm.state.value.junction)
    }

    @Test fun noJunctionWithOneLaneOrSettingOff() {
        val vm = vm()
        drive.drive.value = rightTurn.copy(lanes = lanes.take(1))
        idle()
        assertNull(vm.state.value.junction)
        val off = vm(junction = false)
        drive.drive.value = rightTurn
        idle()
        assertNull(off.state.value.junction)
    }

    @Test fun junctionCardReadsTheLaneSentence() {
        val j = org.privatenav.core.nav.junctionModel(lanes.map { it.directions }, lanes.map { it.active }, "right")
        compose.setContent {
            PrivateNavTheme(false) { NavContent(NavUi(drive = rightTurn, junction = j), map = { Box(it) }, nowMs = 0L) }
        }
        compose.onNodeWithTag("junction").assertIsDisplayed()
        compose.onNodeWithContentDescription("Junction: Use the right 2 lanes").assertIsDisplayed()
    }

    @Test fun hudEntersFromFindAndLeaves() {
        val vm = vm()
        vm.openFind()
        vm.enterHud()
        assertTrue(vm.state.value.hud)
        assertNull(vm.state.value.find)
        vm.exitHud()
        assertFalse(vm.state.value.hud)
    }

    @Test fun hudIsMirroredShowsDistanceAndSpeedAndTapLeaves() {
        var s by mutableStateOf(NavUi(drive = rightTurn, hud = true))
        compose.setContent {
            PrivateNavTheme(true) { NavContent(s, map = { Box(it) }, nowMs = 0L, onExitHud = { s = s.copy(hud = false) }) }
        }
        // A mirrored layer has flipped bounds, so "displayed" can't be measured; its scale is checked instead.
        compose.onNodeWithTag("hud-mirror", useUnmergedTree = true).assertExists()
        val scaleX = compose.onNodeWithTag("hud-mirror", useUnmergedTree = true).fetchSemanticsNode().config[HudMirrorKey]
        assertEquals(-1f, scaleX)
        compose.onNodeWithText("0.2 mi", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("34", useUnmergedTree = true).assertExists()
        assertEquals(1f, compose.activity.window.attributes.screenBrightness)
        compose.onNodeWithContentDescription("Heads-up display. Tap to leave.").performClick()
        compose.waitForIdle()
        assertFalse(s.hud)
        // Brightness goes back to the phone's own setting.
        assertEquals(android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE, compose.activity.window.attributes.screenBrightness)
    }
}
