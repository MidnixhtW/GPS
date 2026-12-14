package org.privatenav.app.a11y

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class LabelsTest {
    @get:Rule val compose = createComposeRule()
    private val f = A11yFixtures()

    @org.junit.After fun closeFixtures() = f.close()
    private var screen: @Composable () -> Unit by mutableStateOf({})

    @Test fun everyClickableHasAName() {
        compose.setContent { Themed { screen() } }
        val bad = (f.planning + f.driving).flatMap { (name, content) ->
            screen = content
            compose.waitForIdle()
            compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().filterNot { n ->
                n.config.contains(SemanticsProperties.ContentDescription) || n.config.contains(SemanticsProperties.Text)
            }.map { "$name: ${it.config}" }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun designLabels() {
        compose.setContent { Themed { f.driving.getValue("navigating")() } }
        listOf(
            "End trip", "Show whole route", "Voice guidance on. Tap to mute.", "Report something on the road",
            "Next turn: in 500 feet, turn right onto Ponce de Leon Ave", "Use the right lane",
            "Your speed 34 miles per hour. Speed limit 35.",
        ).forEach { compose.onNodeWithContentDescription(it).assertExists() }
    }

    @Test fun planningLabels() {
        compose.setContent { Themed { f.planning.getValue("map")() } }
        compose.onNodeWithContentDescription("Connected to Georgia Community. See what we send.").assertExists()
        compose.onNodeWithContentDescription("Report something on the road").assertExists()
    }
}
