package org.privatenav.app.packs

import android.content.Context
import android.content.res.XmlResourceParser
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.R
import org.privatenav.app.data.SettingsStore
import org.privatenav.core.geo.LatLng
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.pack.PackStore
import org.privatenav.core.settings.Settings
import org.privatenav.core.testing.FixturePacks
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class PackManagerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val web = MockWebServer().also { it.start() }
    private val server = FixturePacks.Server(web)
    private val fx = FixturePacks()
    private val name = "t-" + UUID.randomUUID()
    private val settingsStore = SettingsStore(context, name)
    private lateinit var settings: StateFlow<Settings>
    private var check: suspend (InstalledPack) -> Boolean = PackChecks::basic
    private val atlanta = LatLng(33.75, -84.39)

    private val manager by lazy {
        PackManager(
            context = context,
            store = PackStore(File(context.filesDir, "$name-packs")),
            settingsStore = settingsStore,
            settings = settings,
            scope = scope,
            allowCleartextLocal = true,
            freeBytes = { Long.MAX_VALUE },
            check = { check(it) },
        )
    }

    @Before fun setUp() = runBlocking {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setWorkerFactory(PackWorker.Factory { manager }).setExecutor(SynchronousExecutor()).build(),
        )
        settingsStore.update { it.copy(packSourceUrl = server.catalogUrl, trustedKeys = listOf(fx.trustedKey)) }
        settings = settingsStore.settings.stateIn(scope, SharingStarted.Eagerly, settingsStore.current())
        withTimeout(5_000) { settings.first { it.packSourceUrl == server.catalogUrl } }
        Unit
    }

    @After fun tearDown() {
        scope.cancel()
        web.close()
    }

    private suspend fun accept() {
        manager.acceptDisclosure(manager.source())
        withTimeout(5_000) { settings.first { !manager.needsDisclosure(manager.source()) } }
    }

    private fun workInfo(id: String): WorkInfo = WorkManager.getInstance(context).getWorkInfosForUniqueWork(PackManager.workName(id)).get().single()

    @Test fun availablePacksRefusesBeforeDisclosure() = runBlocking {
        server.publish(fx, listOf(fx.pack()))
        assertTrue(manager.needsDisclosure(manager.source()))
        try {
            manager.availablePacks(); fail()
        } catch (_: PackManager.DisclosureNeeded) {
        }
        assertEquals(0, server.requests.size)
        accept()
        assertEquals(listOf("georgia"), manager.availablePacks().map { it.id })
    }

    @Test fun downloadThenRegistryHasPack() = runBlocking {
        server.publish(fx, listOf(fx.pack()))
        accept()
        val entry = manager.availablePacks().single()
        manager.download(entry, overMobileData = true)
        WorkManagerTestInitHelper.getTestDriver(context)!!.setAllConstraintsMet(workInfo("georgia").id)
        withTimeout(20_000) { manager.registry.first { !it.isEmpty } }
        assertEquals("georgia", manager.registry.value.packAt(atlanta)?.id)
        assertEquals(PackJob.Idle, manager.job.value)
        withTimeout(5_000) { while (!workInfo("georgia").state.isFinished) delay(20) }
        assertEquals(WorkInfo.State.SUCCEEDED, workInfo("georgia").state)
        withTimeout(5_000) { settings.first { it.lastPackId == "georgia" } }
        Unit
    }

    @Test fun wifiOnlyConstraintUnmetered() = runBlocking {
        val entry = fx.pack().entry
        assertTrue(settings.value.wifiOnly)
        manager.download(entry, overMobileData = false)
        assertEquals(NetworkType.UNMETERED, workInfo("georgia").constraints.requiredNetworkType)
        manager.cancel("georgia")
        manager.download(entry, overMobileData = true)
        assertEquals(NetworkType.CONNECTED, workInfo("georgia").constraints.requiredNetworkType)
        manager.cancel("georgia")
        assertEquals(0, server.requests.size)
    }

    @Test fun failedCheckRollsBackAndReportsKeptVersion() = runBlocking {
        server.publish(fx, listOf(fx.pack(version = "2027-01-02")))
        accept()
        assertTrue(manager.runInstall(manager.availablePacks().single()) {})
        check = { it.version != "2027-02-02" }
        server.publish(fx, listOf(fx.pack(version = "2027-02-02", seeds = mapOf("search" to 1))), updated = "2027-02-02T05:00:00Z")
        assertFalse(manager.runInstall(manager.availablePacks().single()) {})
        assertEquals(PackJob.RolledBack("georgia", "2027-01-02"), manager.job.value)
        assertEquals("2027-01-02", manager.store.current("georgia")!!.version)
        assertNull(manager.store.previous("georgia"))
        assertEquals("2027-01-02", manager.registry.value.packAt(atlanta)!!.version)
    }

    @Test fun deleteRemovesFilesAndRegistryEntry() = runBlocking {
        server.publish(fx, listOf(fx.pack()))
        accept()
        assertTrue(manager.runInstall(manager.availablePacks().single()) {})
        val dir = manager.store.current("georgia")!!.dir
        assertTrue(dir.isDirectory)
        manager.delete("georgia")
        assertFalse(dir.exists())
        assertNull(manager.store.current("georgia"))
        assertTrue(manager.registry.value.isEmpty)
        withTimeout(5_000) { settings.first { it.lastPackId == null } }
        Unit
    }

    @Test fun badDatabaseFailsTheBasicCheck() = runBlocking {
        server.publish(fx, listOf(fx.pack()))
        accept()
        assertTrue(manager.runInstall(manager.availablePacks().single()) {})
        val p = manager.store.current("georgia")!!
        assertTrue(PackChecks.basic(p))
        p.file("search").writeBytes(ByteArray(64))
        assertFalse(PackChecks.basic(p))
    }

    @Test fun backupRulesExcludePacks() {
        for (res in listOf(R.xml.backup_rules, R.xml.data_extraction_rules)) {
            val p: XmlResourceParser = context.resources.getXml(res)
            var found = 0
            while (p.next() != XmlResourceParser.END_DOCUMENT) {
                if (p.eventType == XmlResourceParser.START_TAG && p.name == "exclude" &&
                    p.getAttributeValue(null, "domain") == "file" && p.getAttributeValue(null, "path") == "packs"
                ) found++
            }
            assertTrue("packs excluded in $res", found >= 1)
        }
    }
}
