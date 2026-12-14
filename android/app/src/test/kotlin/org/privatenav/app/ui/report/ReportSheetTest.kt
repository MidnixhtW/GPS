package org.privatenav.app.ui.report

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.testing.FakeHub
import org.privatenav.app.testing.FakePlayer
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.reply
import org.privatenav.app.testing.testGraph
import org.privatenav.app.testing.testServer
import org.privatenav.app.ui.map.MapViewModel
import org.privatenav.app.ui.theme.PrivateNavTheme
import org.privatenav.core.geo.LatLng
import org.privatenav.core.hub.ReportType
import org.privatenav.core.reports.ReportFlowState
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class ReportSheetTest {
    @get:Rule val compose = createComposeRule()

    private var failPosts = false
    private val hub = FakeHub { r ->
        when {
            r.method == "POST" && r.url.encodedPath == "/v1/reports" ->
                if (failPosts) reply(503) else reply(201, """{"id":"own-1"}""")
            else -> reply(200, "[]")
        }
    }
    private val graph = testGraph()
    private val player = FakePlayer()
    private lateinit var vm: MapViewModel
    private var generation by mutableIntStateOf(0)

    private fun posts() = hub.paths.indices.count { hub.paths[it] == "/v1/reports" && hub.bodies[it].isNotEmpty() }

    /** Moves the main looper's clock, which drives the flow's delays, in small steps. */
    private fun advance(ms: Long) {
        var left = ms
        while (left > 0) {
            val step = minOf(100L, left)
            ShadowLooper.idleMainLooper(step, TimeUnit.MILLISECONDS)
            left -= step
        }
        compose.waitForIdle()
    }

    private fun open(driving: Boolean = false) {
        runBlocking { graph.serverRepository.add(testServer(base = hub.base), makePrimary = true) }
        graph.gps.lastFix = LatLng(33.7490, -84.3880)
        vm = MapViewModel(graph, player = player)
        compose.setContent {
            PrivateNavTheme(false) {
                key(generation) {
                    val s by vm.report.state.collectAsState()
                    ReportSheet(s, vm.report::choose, vm.report::cancel, vm.report::undo, driving = driving)
                }
            }
        }
        assertTrue(vm.report.open())
        compose.waitForIdle()
    }

    private fun tap(label: String) = compose.onNodeWithContentDescription(label).performClick()

    @After fun close() = hub.close()

    @Test fun sixTilesInOrder() {
        open()
        compose.onNodeWithText("Report").assertExists()
        compose.onNodeWithText("At the spot where you opened this").assertExists()
        val labels = compose.onAllNodes(hasClickAction() and SemanticsMatcher("starts with Report ") { n ->
            n.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }?.firstOrNull()?.startsWith("Report ") == true
        }).fetchSemanticsNodes().map { it.config[SemanticsProperties.ContentDescription].first() }
        assertEquals(
            listOf("Report crash", "Report police", "Report hazard", "Report road closed", "Report construction", "Report stalled car"),
            labels,
        )
    }

    @Test fun undoWithinFiveSecondsSendsNothing() {
        open()
        tap("Report crash")
        compose.onNodeWithText("Crash reported").assertExists()
        assertEquals(listOf("report_sent_tone"), player.played.single())
        advance(3_000)
        compose.onNodeWithText("Undo").performClick()
        compose.onNodeWithText("Report canceled").assertExists()
        advance(10_000)
        Thread.sleep(200)
        assertEquals(0, posts())
    }

    @Test fun sendsAfterUndoWindowAndShowsOwnBadge() {
        open()
        tap("Report police")
        advance(5_100)
        awaitTrue { posts() == 1 }
        awaitTrue { graph.reportRepository.reports.value.any { it.type == ReportType.POLICE && it.id == "own-1" } }
        val body = hub.bodies[hub.paths.indexOf("/v1/reports")]
        assertTrue(body, body.contains("\"police\""))
        advance(10_000)
        assertEquals(1, posts())
    }

    @Test fun failedSendShowsMessageOnce() {
        failPosts = true
        open()
        tap("Report hazard")
        advance(5_100)
        awaitTrue { vm.report.state.value is ReportFlowState.Failed }
        compose.onNodeWithText("Couldn't send report. Check your connection.").assertExists()
        advance(10_000)
        assertEquals(1, posts())
    }

    @Test fun pendingReportSurvivesRecreate() {
        open()
        tap("Report crash")
        advance(2_000)
        generation++ // the UI is torn down and rebuilt; the view model and its flow stay
        compose.waitForIdle()
        compose.onNodeWithText("Crash reported").assertExists()
        advance(4_000)
        awaitTrue { posts() == 1 }
        advance(5_000)
        assertEquals(1, posts())
    }

    @Test fun sheetClosesAfter10s() {
        open()
        advance(10_100)
        compose.onNodeWithText("At the spot where you opened this").assertDoesNotExist()
        assertEquals(0, posts())
    }

    @Test fun cancelClosesWithoutSending() {
        open()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("At the spot where you opened this").assertDoesNotExist()
        assertTrue(vm.report.state.value is ReportFlowState.Idle)
        assertFalse(player.played.isNotEmpty())
    }

    @Test fun drivingTargetSizes() {
        open(driving = true)
        compose.onNodeWithText("Cancel").assertHeightIsAtLeast(64.dp)
        tap("Report crash")
        compose.onNodeWithText("Undo").assertHeightIsAtLeast(64.dp)
    }
}
