package org.privatenav.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The "map update available" notification's tap opens Settings › Maps (never over the driving screen). */
class OpenMapsIntentTest {
    @Test fun opensSettingsThenMaps() {
        val r = AppRouter(Screen.Map)
        assertTrue(r.openMaps())
        assertEquals(listOf(Screen.Map, Screen.Settings, Screen.Maps), r.stack.value)
    }

    @Test fun alreadyOnMapsStaysThere() {
        val r = AppRouter(Screen.Map).apply { go(Screen.Settings); go(Screen.Maps) }
        assertTrue(r.openMaps())
        assertEquals(listOf(Screen.Map, Screen.Settings, Screen.Maps), r.stack.value)
    }

    @Test fun neverOverTheDrivingScreenOrFirstRun() {
        val nav = AppRouter(Screen.Map).apply { go(Screen.Navigating) }
        assertFalse(nav.openMaps())
        assertEquals(listOf(Screen.Map, Screen.Navigating), nav.stack.value)
        val welcome = AppRouter(Screen.Welcome)
        assertFalse(welcome.openMaps())
        assertEquals(listOf(Screen.Welcome), welcome.stack.value)
    }
}
