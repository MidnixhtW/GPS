package org.privatenav.app.ui.settings

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.testGraph
import org.privatenav.app.testing.testServer
import org.privatenav.app.ui.theme.PrivateNavTheme
import org.privatenav.core.hub.ReportType
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class V11SettingsTest {
    @get:Rule val compose = createComposeRule()

    private val graph = testGraph()
    private val vm = SettingsViewModel(graph)

    private fun withServer(cameras: Boolean?) {
        runBlocking { graph.serverRepository.add(testServer(cameras = cameras), makePrimary = true) }
        awaitTrue { vm.servers.value.isNotEmpty() }
    }

    private fun showSettings() = compose.setContent { PrivateNavTheme(false) { SettingsScreen(vm, {}, {}, {}) } }
    private fun row(label: String) = compose.onNode(hasText(label) and hasClickAction()).performScrollTo()

    @Test fun cameraAlertsOffByDefaultAndCanBeTurnedOn() {
        withServer(cameras = true)
        showSettings()
        row("Camera alerts").assertIsEnabled().assertIsOff().performClick()
        awaitTrue { graph.settings.value.cameraAlerts }
    }

    @Test fun cameraAlertsDisabledWhenTheServerSaysNo() {
        withServer(cameras = false)
        showSettings()
        row("Camera alerts").assertIsNotEnabled().assertIsOff()
        compose.onNodeWithText("Georgia Community doesn't offer camera alerts in its area.").performScrollTo().assertExists()
    }

    @Test fun oldServerWithoutFeaturesDisablesCameraAlerts() {
        withServer(cameras = null)
        showSettings()
        row("Camera alerts").assertIsNotEnabled()
    }

    @Test fun junctionViewOnByDefault() {
        withServer(cameras = null)
        showSettings()
        row("Junction view").assertIsOn().performClick()
        awaitTrue { !graph.settings.value.junctionView }
    }

    @Test fun handsFreeSwitchAndType() {
        withServer(cameras = null)
        showSettings()
        compose.onNodeWithText("Report type").assertDoesNotExist()
        row("Hands-free report").assertIsOff().performClick()
        awaitTrue { graph.settings.value.handsFreeReport }
        compose.onNodeWithText("Report type").performScrollTo().assertExists()
        compose.onNodeWithText("Hazard").performScrollTo().assertIsSelected()
        compose.onNodeWithText("Police").performScrollTo().performClick()
        awaitTrue { graph.settings.value.handsFreeType == ReportType.POLICE }
        assertEquals(ReportType.POLICE, graph.settings.value.handsFreeType)
    }

    @Test fun whatWeSendCoversPlacesAndParking() {
        withServer(cameras = true)
        compose.setContent { PrivateNavTheme(false) { WhatWeSendScreen(vm, onBack = {}) } }
        compose.onNodeWithText("fuel, charging, parking and cameras along your route", substring = true).performScrollTo().assertExists()
        compose.onNodeWithText("Your saved parking spot, unless you ask for directions to it. Then it goes to your server like any destination.").performScrollTo().assertExists()
        compose.onNodeWithText("It stays on this phone", substring = true).assertDoesNotExist()
    }
}
