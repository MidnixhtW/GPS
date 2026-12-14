package org.privatenav.app.ui.maps

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.runtime.mutableStateOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.a11y.Themed
import org.privatenav.app.traffic.TrafficMode
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.pack.PackFormat
import org.privatenav.core.testing.FixturePacks
import org.robolectric.RobolectricTestRunner
import java.io.File

/** The traffic row uses only spec §7.4's three answers; before the probe has run there is no row. */
@RunWith(RobolectricTestRunner::class)
class PackDetailsTrafficTest {
    @get:Rule val compose = createComposeRule()

    private val pack = FixturePacks().pack().let { b ->
        InstalledPack("georgia", "2027-01-02", File("/nonexistent"), PackFormat.parseManifest(b.manifestBytes))
    }

    @Test fun showsOnlyTheSpecsThreeAnswers() {
        val mode = mutableStateOf<TrafficMode?>(null)
        compose.setContent { Themed { PackDetailsContent(pack, MapsViewModel.PINNED, null, {}, {}, {}, traffic = mode.value) } }
        compose.onNodeWithText("Live traffic in routes").assertDoesNotExist()
        for ((m, text) in listOf(
            TrafficMode.LIVE to "On",
            TrafficMode.REOPEN to "On (refreshes every 2 min)",
            TrafficMode.OFF to "Not available on this phone",
        )) {
            mode.value = m
            compose.waitForIdle()
            compose.onNodeWithText("Live traffic in routes").assertIsDisplayed()
            compose.onNodeWithText(text).assertIsDisplayed()
        }
    }
}
