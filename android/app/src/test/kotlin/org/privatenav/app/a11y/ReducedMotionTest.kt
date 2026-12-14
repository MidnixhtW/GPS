package org.privatenav.app.a11y

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.ui.components.LocalReducedMotion
import org.privatenav.app.ui.components.reducedMotion
import org.privatenav.app.ui.nav.NavContent
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class ReducedMotionTest {
    @get:Rule val compose = createComposeRule()
    private val f = A11yFixtures()

    @org.junit.After fun closeFixtures() = f.close()

    @Test fun reducedMotionHidesTimerBar() {
        compose.setContent {
            Themed {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    NavContent(f.navWithPrompt, map = { Box(it) }, nowMs = 0L, reducedMotion = LocalReducedMotion.current)
                }
            }
        }
        compose.onNodeWithTag("prompt-timer").assertDoesNotExist()
        compose.onNodeWithTag("prompt-right").assertIsDisplayed()
    }

    @Test fun timerBarShownNormally() {
        compose.setContent { Themed { f.driving.getValue("navigating-prompt")() } }
        compose.onNodeWithTag("prompt-timer").assertIsDisplayed()
    }

    @Test fun readsAnimatorScale() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        Settings.Global.putFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        assertTrue(reducedMotion(ctx))
        Settings.Global.putFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        assertFalse(reducedMotion(ctx))
    }
}
