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

    @Test fun manifestDeclaresNoStaticShortcut() {
        val info = app.packageManager.getActivityInfo(
            android.content.ComponentName(app, MainActivity::class.java), android.content.pm.PackageManager.GET_META_DATA,
        )
        assertTrue(info.metaData?.containsKey("android.app.shortcuts") != true)
    }
}
