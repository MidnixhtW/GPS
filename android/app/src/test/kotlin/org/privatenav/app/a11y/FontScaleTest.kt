package org.privatenav.app.a11y

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.foundation.layout.Box
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.ui.nav.NavContent
import org.privatenav.app.ui.theme.PnType
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FontScaleTest {
    @get:Rule val compose = createComposeRule()
    private val f = A11yFixtures()

    @org.junit.After fun closeFixtures() = f.close()

    private fun layout(tag: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(results)
        return results.single()
    }

    @Test fun planningScalesTo200() {
        compose.setContent { Themed(fontScale = 2f) { f.planning.getValue("settings")() } }
        compose.onNodeWithText("What we send").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Remember recent places").performScrollTo().assertIsDisplayed()
    }

    @Test fun drivingCappedAt130() {
        compose.setContent { Themed(fontScale = 2f) { f.driving.getValue("navigating")() } }
        val r = layout("turn-distance")
        assertEquals(1.3f, r.layoutInput.density.fontScale, 0.001f)
        assertEquals(PnType.driveXl.fontSize, r.layoutInput.style.fontSize)
    }

    @Test fun streetEllipsizedDistanceNot() {
        val long = "Martin Luther King Junior Drive Southwest Service Road and Frontage Lane Extension"
        compose.setContent {
            Themed(fontScale = 1.3f) {
                NavContent(f.navUi.copy(drive = f.drive.copy(street = long, distanceToManeuverM = 1_609.0)), map = { Box(it) }, nowMs = 0L)
            }
        }
        val street = layout("turn-street")
        assertEquals(1, street.lineCount)
        assertEquals(true, street.isLineEllipsized(0))
        val distance = layout("turn-distance")
        assertEquals(1, distance.lineCount)
        assertFalse(distance.isLineEllipsized(0))
        assertEquals(distance.layoutInput.text.length, distance.getLineEnd(0, visibleEnd = true))
        assertTrue(distance.size.width <= distance.layoutInput.constraints.maxWidth)
    }
}
