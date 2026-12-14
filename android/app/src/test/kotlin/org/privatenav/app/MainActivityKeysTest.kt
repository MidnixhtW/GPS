package org.privatenav.app

import android.content.Intent
import android.view.KeyEvent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** Records what the activity's keys and shortcut asked for. */
private class RecordingTarget(var pending: Boolean = false) : HandsFreeTarget {
    val log = ArrayList<String>()
    override fun pending() = pending
    override fun cancel(): Boolean { log += "cancel"; pending = false; return true }
    override fun start(fromShortcut: Boolean): Boolean { log += if (fromShortcut) "shortcut" else "start"; return true }
}

/** The activity's key hook is the public onKeyDown (lint forbids overriding androidx's restricted dispatchKeyEvent). */
@RunWith(RobolectricTestRunner::class)
class MainActivityKeysTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val graph get() = (compose.activity.application as PrivateNavApp).graph

    @After fun clear() = graph.registerHandsFree(null)

    /** With a hub saved: hands-free report needs one (spec §7.8). */
    private fun setting(on: Boolean) {
        runBlocking {
            if (graph.serverRepository.registry.value.servers.isEmpty()) {
                graph.serverRepository.add(org.privatenav.app.testing.testServer(), makePrimary = true)
            }
            graph.settingsStore.update { it.copy(handsFreeReport = on) }
        }
        compose.waitUntil(5_000) { graph.settings.value.handsFreeReport == on }
    }

    private fun down(code: Int) = compose.activity.onKeyDown(code, KeyEvent(KeyEvent.ACTION_DOWN, code))

    @Test fun headsetButtonReachesTheTargetWhenTheSettingIsOn() {
        setting(true)
        val t = RecordingTarget().also { graph.registerHandsFree(it) }
        assertTrue(down(KeyEvent.KEYCODE_HEADSETHOOK))
        assertEquals(listOf("start"), t.log)
    }

    @Test fun headsetButtonIsLeftAloneWhenTheSettingIsOff() {
        setting(false)
        val t = RecordingTarget().also { graph.registerHandsFree(it) }
        assertFalse(down(KeyEvent.KEYCODE_HEADSETHOOK))
        assertTrue(t.log.isEmpty())
        assertNull(graph.handsFreeKeyTarget())
    }

    /** Volume keys always go on to the system, also when they cancel a pending report. */
    @Test fun volumeKeysAreNeverConsumed() {
        setting(true)
        val t = RecordingTarget(pending = true).also { graph.registerHandsFree(it) }
        assertFalse(down(KeyEvent.KEYCODE_VOLUME_DOWN))
        assertEquals(listOf("cancel"), t.log)
        assertFalse(down(KeyEvent.KEYCODE_VOLUME_UP))
        assertFalse(down(KeyEvent.KEYCODE_VOLUME_DOWN))
    }
}

/** I4: the "Report hazard" shortcut intent is acted on once, never again when the task comes back from Recents. */
@RunWith(RobolectricTestRunner::class)
class MainActivityShortcutTest {
    private val graph get() = ApplicationProvider.getApplicationContext<PrivateNavApp>().graph

    @After fun clear() = graph.registerHandsFree(null)

    private fun shortcut(flags: Int = 0) =
        Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java)
            .setAction(ACTION_REPORT_HAZARD)
            .addFlags(flags)

    @Test fun theShortcutReportsOnceAndIsThenCleared() {
        val t = RecordingTarget().also { graph.registerHandsFree(it) }
        val activity = Robolectric.buildActivity(MainActivity::class.java, shortcut()).create().get()
        assertEquals(listOf("shortcut"), t.log)
        assertNull(activity.intent.action)
    }

    @Test fun reopeningFromRecentsDoesNotReport() {
        val t = RecordingTarget().also { graph.registerHandsFree(it) }
        Robolectric.buildActivity(MainActivity::class.java, shortcut(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)).create()
        assertTrue(t.log.isEmpty())
    }
}
