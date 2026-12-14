package org.privatenav.app

import android.app.Application
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.testGraph
import org.privatenav.app.testing.testServer
import org.robolectric.RobolectricTestRunner

/** "Report hazard" is a hub feature (spec §7.8): the launcher shortcut exists only while a hub is saved. */
@RunWith(RobolectricTestRunner::class)
class ReportShortcutTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private fun ids() = ShortcutManagerCompat.getDynamicShortcuts(app).map { it.id }

    @Test fun shortcutIsPublishedOnlyWhileAHubIsSaved() {
        val graph = testGraph()
        Thread.sleep(300)
        assertTrue("no hub, no shortcut: ${ids()}", ids().isEmpty())

        val server = testServer()
        runBlocking { graph.serverRepository.add(server, makePrimary = true) }
        awaitTrue { ids() == listOf(REPORT_SHORTCUT_ID) }
        val s = ShortcutManagerCompat.getDynamicShortcuts(app).single()
        assertEquals(ACTION_REPORT_HAZARD, s.intent.action)
        assertEquals(MainActivity::class.java.name, s.intent.component?.className)
        assertEquals(app.getString(R.string.shortcut_report_short), s.shortLabel.toString())

        runBlocking { graph.serverRepository.remove(server.address) }
        awaitTrue { ids().isEmpty() }
    }

    /** Final review (P6 re-review 2 M3): a launcher that refuses is counted, never thrown. */
    @Test fun aRefusedSyncIsCounted() {
        val refusing = object : ReportShortcut.Launcher {
            override fun publish(context: android.content.Context, info: androidx.core.content.pm.ShortcutInfoCompat) =
                throw IllegalStateException("rate limited")
            override fun withdraw(context: android.content.Context, id: String, disabledMessage: String) =
                throw IllegalArgumentException("immutable")
        }
        val before = ReportShortcut.failures.get()
        ReportShortcut.sync(app, hub = true, launcher = refusing)
        ReportShortcut.sync(app, hub = false, launcher = refusing)
        assertEquals(before + 2, ReportShortcut.failures.get())
    }

    /** v1.1's manifest shortcut used "report_hazard"; a pinned copy of it is immutable, so v2 needs its own id. */
    @Test fun usesANewIdNotV11sManifestOne() = assertEquals("report_hazard_v2", REPORT_SHORTCUT_ID)

    /** A copy pinned to the home screen is disabled with no hub (it would open the app and do nothing). */
    @Test fun withdrawingDisablesPinnedCopiesAndPublishingEnablesThem() {
        val sm = app.getSystemService(android.content.pm.ShortcutManager::class.java)
        ReportShortcut.sync(app, hub = true)
        ShortcutManagerCompat.requestPinShortcut(app, ShortcutManagerCompat.getDynamicShortcuts(app).single(), null)
        awaitTrue { sm.pinnedShortcuts.any { it.id == REPORT_SHORTCUT_ID } }

        val log = mutableListOf<String>()
        val recording = object : ReportShortcut.Launcher {
            override fun publish(context: android.content.Context, info: androidx.core.content.pm.ShortcutInfoCompat) {
                log += "publish ${info.id}"; ReportShortcut.Compat.publish(context, info)
            }
            override fun withdraw(context: android.content.Context, id: String, disabledMessage: String) {
                log += "withdraw $id: $disabledMessage"; ReportShortcut.Compat.withdraw(context, id, disabledMessage)
            }
        }
        ReportShortcut.sync(app, hub = false, launcher = recording)
        assertTrue(ids().isEmpty())
        // Robolectric's ShortcutManager doesn't clear a disabled pinned shortcut's isEnabled flag: check the call.
        assertEquals(listOf("withdraw $REPORT_SHORTCUT_ID: Add a hub to report hazards."), log)
        ReportShortcut.sync(app, hub = true, launcher = recording)
        assertEquals("publish $REPORT_SHORTCUT_ID", log.last())
        // (Robolectric's pushDynamicShortcut only updates a pinned copy; the launcher's side is VERIFY-v2 §9 step 3.)
        assertTrue(sm.pinnedShortcuts.any { it.id == REPORT_SHORTCUT_ID })
    }

    @Test fun manifestDeclaresNoStaticShortcut() {
        val info = app.packageManager.getActivityInfo(
            android.content.ComponentName(app, MainActivity::class.java), android.content.pm.PackageManager.GET_META_DATA,
        )
        assertTrue(info.metaData?.containsKey("android.app.shortcuts") != true)
    }
}
