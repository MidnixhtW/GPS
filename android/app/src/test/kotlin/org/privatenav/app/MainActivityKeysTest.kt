package org.privatenav.app

import android.view.KeyEvent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The activity's key hook is the public onKeyDown (lint forbids overriding androidx's restricted dispatchKeyEvent). */
@RunWith(RobolectricTestRunner::class)
class MainActivityKeysTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val graph get() = (compose.activity.application as PrivateNavApp).graph

    @After fun clear() = graph.registerHandsFree(null)

    @Test fun headsetButtonReachesTheHandlerWhenTheSettingIsOn() {
        var calls = 0
        runBlocking { graph.settingsStore.update { it.copy(handsFreeReport = true) } }
        compose.waitUntil(5_000) { graph.settings.value.handsFreeReport }
        graph.registerHandsFree { calls++ }
        val handled = compose.activity.onKeyDown(KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_HEADSETHOOK))
        assertTrue(handled)
        assertEquals(1, calls)
    }

    @Test fun headsetButtonIsLeftAloneWhenTheSettingIsOff() {
        var calls = 0
        runBlocking { graph.settingsStore.update { it.copy(handsFreeReport = false) } }
        compose.waitUntil(5_000) { !graph.settings.value.handsFreeReport }
        graph.registerHandsFree { calls++ }
        compose.activity.onKeyDown(KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_HEADSETHOOK))
        assertEquals(0, calls)
        assertFalse(graph.handsFreeKeyHandler() != null)
    }
}
