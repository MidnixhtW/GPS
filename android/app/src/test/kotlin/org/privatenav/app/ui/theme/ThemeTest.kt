package org.privatenav.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ThemeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun guideColorDay() {
        var primary = Color.Unspecified
        var palette = PnColors.Night
        compose.setContent { PrivateNavTheme(false) { primary = MaterialTheme.colorScheme.primary; palette = LocalPnPalette.current } }
        compose.waitForIdle()
        assertEquals(Color(0xFF0A6B45), primary)
        assertEquals(PnColors.Day, palette)
    }

    @Test fun guideColorNight() {
        var primary = Color.Unspecified
        compose.setContent { PrivateNavTheme(true) { primary = MaterialTheme.colorScheme.primary } }
        compose.waitForIdle()
        assertEquals(Color(0xFF0B5E3D), primary)
    }

    @Test fun typeRoles() {
        assertEquals(48f, PnType.driveXl.fontSize.value)
        assertEquals(800, PnType.driveXl.fontWeight!!.weight)
        assertEquals(16f, PnType.body.fontSize.value)
        assertEquals("tnum", PnType.label.fontFeatureSettings)
    }
}
