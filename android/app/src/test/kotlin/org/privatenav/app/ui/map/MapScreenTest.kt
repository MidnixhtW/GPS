package org.privatenav.app.ui.map

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.ui.theme.PrivateNavTheme
import org.privatenav.core.hub.Report
import org.privatenav.core.hub.ReportSource
import org.privatenav.core.hub.ReportType
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MapScreenTest {
    @get:Rule val compose = createComposeRule()

    private val base = MapUiState(
        serverName = "Georgia Community", reachable = true, hasLocation = true, gpsOn = true, reports = emptyList(),
        traffic = emptyList(), selected = null, ownIds = emptySet(), insideCoverage = true, tripEnded = false, toast = null,
    )
    private val userCrash = Report("r1", ReportType.CRASH, 33.75, -84.39, ReportSource.USER, 1_000, 1_008)
    private val officialClosure = Report("o1", ReportType.CLOSED, 33.75, -84.39, ReportSource.OFFICIAL, 1_000, 1_000)
    private var state by mutableStateOf(base)

    private var selected: Report? = null

    private fun show(s: MapUiState = base) {
        state = s
        compose.setContent { PrivateNavTheme(false) { MapContent(state = state, map = { Box(it.testTag("map")) }, nowMinute = 1_012, onSelect = { selected = it }) } }
    }

    @Test fun mapReportsReachableByTalkBack() {
        show(base.copy(reports = listOf(userCrash, officialClosure)))
        val node = compose.onNodeWithTag("map").fetchSemanticsNode()
        val actions = node.config[androidx.compose.ui.semantics.SemanticsActions.CustomActions]
        assertEquals(listOf("Crash report. Open details.", "Road closed report. Open details."), actions.map { it.label })
        compose.runOnIdle { actions[0].action() }
        assertEquals(userCrash, selected)
    }

    @Test fun serverChipNamesServer() {
        show()
        compose.onNodeWithContentDescription("Connected to Georgia Community. See what we send.").assertIsDisplayed()
        compose.onNodeWithText("Where to?").assertIsDisplayed()
        compose.onNodeWithText("© OpenStreetMap contributors").assertIsDisplayed()
    }

    @Test fun unreachableBanner() {
        show(base.copy(reachable = false))
        compose.onNodeWithText("Can't reach Georgia Community").assertIsDisplayed()
        compose.onNodeWithText("Try again").assertHasClickAction()
    }

    @Test fun noLocationShowsLocationOffBanner() {
        show(base.copy(hasLocation = false))
        compose.onNodeWithText("Location is off. Turn it on to see where you are and get directions.").assertIsDisplayed()
        compose.onNodeWithText("Open settings").assertHasClickAction()
    }

    /** Owner audit R5: approximate-only location says precise location is needed, not "Location is off". */
    @Test fun approximateOnlyAsksForPreciseLocation() {
        show(base.copy(hasLocation = false, approximateOnly = true))
        compose.onNodeWithText("Precise location is off. Private Nav needs it to show where you are and guide you. Turn it on in settings.")
            .assertIsDisplayed()
        compose.onNodeWithText("Location is off. Turn it on to see where you are and get directions.").assertDoesNotExist()
        compose.onNodeWithText("Open settings").assertHasClickAction()
    }

    @Test fun reportHiddenOutsideCoverage() {
        show(base.copy(insideCoverage = false))
        compose.onNodeWithContentDescription("Report something on the road").assertDoesNotExist()
    }

    @Test fun noHubNoReportButtonOnMap() {
        show(base.copy(serverName = null, hubConfigured = false, packName = "Georgia"))
        compose.onNodeWithContentDescription("Report something on the road").assertDoesNotExist()
    }

    @Test fun chipShowsPackOnPhone() {
        show(base.copy(serverName = null, hubConfigured = false, packName = "Georgia"))
        compose.onNodeWithContentDescription("Georgia map, on this phone. See what we send.").assertHasClickAction()
        compose.onNodeWithContentDescription("Connected to Georgia Community. See what we send.").assertDoesNotExist()
    }

    @Test fun chipShowsPackAndHub() {
        var opened = 0
        compose.setContent {
            PrivateNavTheme(false) {
                MapContent(state = base.copy(packName = "Georgia"), map = { Box(it.testTag("map")) }, nowMinute = 1_012, onWhatWeSend = { opened++ })
            }
        }
        compose.onNodeWithContentDescription("Georgia map, on this phone. Hub: Georgia Community. See what we send.").performClick()
        assertEquals(1, opened)
        compose.onNodeWithContentDescription("Report something on the road").assertHasClickAction()
    }

    /** No map installed: exactly the v1.1 chip and controls. */
    @Test fun withHubEverythingAsV11() {
        show()
        compose.onNodeWithContentDescription("Connected to Georgia Community. See what we send.").assertHasClickAction()
        compose.onNodeWithContentDescription("Report something on the road").assertHasClickAction()
    }

    @Test fun migrationCardCopyAndButtons() {
        var get = 0
        var dismissed = 0
        compose.setContent {
            PrivateNavTheme(false) {
                MapContent(
                    state = base.copy(notice = MapNotice.Migration("Georgia")), map = { Box(it.testTag("map")) }, nowMinute = 1_012,
                    onNoticeAction = { get++ }, onNoticeDismiss = { dismissed++ },
                )
            }
        }
        compose.onNodeWithText("Maps can now run on this phone. Download the Georgia map so your searches and routes stay here.").assertIsDisplayed()
        compose.onNodeWithText("Get the map").performClick()
        compose.onNodeWithText("Not now").performClick()
        assertEquals(1, get)
        assertEquals(1, dismissed)
    }

    @Test fun staleNoticeCopyAndButtons() {
        var check = 0
        compose.setContent {
            PrivateNavTheme(false) {
                MapContent(
                    state = base.copy(packName = "Georgia", notice = MapNotice.Stale("Georgia", "January")), map = { Box(it.testTag("map")) },
                    nowMinute = 1_012, onNoticeAction = { check++ },
                )
            }
        }
        compose.onNodeWithText("Your Georgia map is from January.").assertIsDisplayed()
        compose.onNodeWithText("Not now").assertHasClickAction()
        compose.onNodeWithText("Check for updates").performClick()
        assertEquals(1, check)
    }

    @Test fun reportShownInside() {
        show()
        compose.onNodeWithContentDescription("Report something on the road").assertHasClickAction()
    }

    @Test fun officialHasNoVoteButtons() {
        show(base.copy(selected = officialClosure))
        compose.onNodeWithText("Gone").assertDoesNotExist()
        compose.onNodeWithText("From official sources.").assertIsDisplayed()
        compose.onNodeWithText("Road closed").assertIsDisplayed()
    }

    @Test fun userReportDetails() {
        show(base.copy(selected = userCrash))
        compose.onNodeWithText("Reported 12 min ago. Last confirmed 4 min ago.").assertIsDisplayed()
        compose.onNodeWithText("From drivers.").assertIsDisplayed()
        compose.onNodeWithText("Still there?").assertIsDisplayed()
        compose.onNodeWithText("Gone").assertHasClickAction()
        compose.onNodeWithText("Yes").assertHasClickAction()
    }

    @Test fun ownReportHasNoVote() {
        show(base.copy(selected = userCrash, ownIds = setOf("r1")))
        compose.onNodeWithText("Still there?").assertDoesNotExist()
    }

    @Test fun tripEndedOffersResume() {
        show(base.copy(tripEnded = true))
        compose.onNodeWithText("Trip ended").assertIsDisplayed()
        compose.onNodeWithText("Resume").assertHasClickAction()
    }
}
