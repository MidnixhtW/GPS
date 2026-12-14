package org.privatenav.app

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SmokeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun launchesToWelcome() {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Directions that don't track you")).fetchSemanticsNodes().isNotEmpty() }
    }
}
