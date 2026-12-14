package org.privatenav.app.a11y

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class TargetSizeTest {
    @get:Rule val compose = createComposeRule()
    private val f = A11yFixtures()

    @org.junit.After fun closeFixtures() = f.close()
    private var screen: @Composable () -> Unit by mutableStateOf({})

    private fun clickables(content: @Composable () -> Unit): List<SemanticsNode> {
        screen = content
        compose.waitForIdle()
        val nodes = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        assertTrue("screen shows no clickable", nodes.isNotEmpty())
        return nodes
    }

    private fun describe(n: SemanticsNode) = n.config.toString().take(160)

    @Test fun everyClickableAtLeast48dp() {
        compose.setContent { Themed { screen() } }
        val min = with(compose.density) { 48.dp.roundToPx() } - 1
        var checked = 0
        val bad = (f.planning + f.driving).flatMap { (name, content) ->
            clickables(content).also { checked += it.size }.filter { it.size.width < min || it.size.height < min }.map { "$name: ${it.size} ${describe(it)}" }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
        println("A11Y checked $checked clickables")
    }

    @Test fun drivingClickablesAtLeast64dp() {
        compose.setContent { Themed { screen() } }
        val min = with(compose.density) { 64.dp.roundToPx() } - 1
        val bad = f.driving.flatMap { (name, content) ->
            clickables(content).filter { it.size.height < min }.map { "$name: ${it.size} ${describe(it)}" }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
        screen = f.driving.getValue("navigating")
        compose.onNodeWithContentDescription("Report something on the road").assertWidthIsAtLeast(88.dp)
    }
}
