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
    private var probe: suspend (InstalledPack) -> PackProbe.Result = { PackProbe.Result.OK }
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
            probe = { probe(it) },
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

    @Test fun downloadRefusesWhenTheSourceChangedSinceTheSheet() = runBlocking {
        accept()
        val shown = manager.source()
        settingsStore.update { it.copy(packSourceUrl = server.catalogUrl.replace("/packs/", "/mirror/")) }
        withTimeout(5_000) { settings.first { it.packSourceUrl!!.contains("/mirror/") } }
        accept()
        try {
            manager.download(fx.pack().entry, overMobileData = true, shown = shown); fail()
        } catch (_: PackManager.DisclosureNeeded) {
        }
        assertTrue(WorkManager.getInstance(context).getWorkInfosForUniqueWork(PackManager.workName("georgia")).get().isEmpty())
    }

    @Test fun downloadThenRegistryHasPack() = runBlocking {
        server.publish(fx, listOf(fx.pack()))
        accept()
        val entry = manager.availablePacks().single()
        manager.download(entry, overMobileData = true)
        WorkManagerTestInitHelper.getTestDriver(context)!!.setAllConstraintsMet(workInfo("georgia").id)
        withTimeout(20_000) { manager.registry.first { !it.isEmpty } }
        assertEquals("georgia", manager.registry.value.packAt(atlanta)?.id)
        // The registry is refreshed just before the job goes back to Idle.
        withTimeout(5_000) { manager.job.first { it == PackJob.Idle } }
        withTimeout(5_000) { while (!workInfo("georgia").state.isFinished) delay(20) }
        assertEquals(WorkInfo.State.SUCCEEDED, workInfo("georgia").state)
        withTimeout(5_000) { settings.first { it.lastPackId == "georgia" } }
        Unit
    }

    /**
     * First run (spec §15.1): the bundled snapshot names the pack but may be out of date. A download started from it
     * contacts no one until its worker runs (on Wi-Fi), and the worker then installs what the live signed catalog lists.
     */
    @Test fun snapshotDownloadReadsTheLiveCatalogWhenItRuns() = runBlocking {
        val live = fx.pack(version = "2027-02-01")
        server.publish(fx, listOf(live))
        val stale = fx.pack().entry // the snapshot's 2027-01-02, no longer published
        accept()
        manager.download(stale, overMobileData = false, fromSnapshot = true)
        assertEquals(0, server.requests.size)
        WorkManagerTestInitHelper.getTestDriver(context)!!.setAllConstraintsMet(workInfo("georgia").id)
        withTimeout(20_000) { manager.registry.first { !it.isEmpty } }
        assertEquals("2027-02-01", manager.registry.value.packs.single().version)
        assertTrue(server.requests.first().first.endsWith("catalog.json"))
    }

    @Test fun wifiOnlyConstraintUnmetered() = runBlocking {
        val entry = fx.pack().entry
        accept()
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

    // P3 review I1, spec §7.2: the check opens every database, so a sound header over a damaged body is caught.
    @Test fun anUpdateWhoseDatabaseOnlyLooksRightRollsBack() = runBlocking {
        server.publish(fx, listOf(fx.pack(version = "2027-01-02")))
        accept()
        assertTrue(manager.runInstall(manager.availablePacks().single()) {})
        val headerOnly = "SQLite format 3\u0000".encodeToByteArray() + ByteArray(8192) { 7 }
        for ((i, role) in listOf("search", "data").withIndex()) {
            val version = "2027-0${i + 2}-02"
            server.publish(fx, listOf(fx.pack(version = version, raw = mapOf(role to headerOnly))), updated = "${version}T05:00:00Z")
            assertFalse(role, manager.runInstall(manager.availablePacks().single()) {})
            assertEquals(PackJob.RolledBack("georgia", "2027-01-02"), manager.job.value)
            assertEquals("2027-01-02", manager.store.current("georgia")!!.version)
        }
    }

    @Test fun aDatabaseWithTheWrongSchemaFailsTheBasicCheck() = runBlocking {
        server.publish(fx, listOf(fx.pack()))
        accept()
        assertTrue(manager.runInstall(manager.availablePacks().single()) {})
        val p = manager.store.current("georgia")!!
        p.file("data").copyTo(p.file("search"), overwrite = true)
        assertFalse(PackChecks.basic(p))
    }

    @Test fun downloadRefusesAnUndisclosedSource() = runBlocking {
        try {
            manager.download(fx.pack().entry, overMobileData = true); fail()
        } catch (_: PackManager.DisclosureNeeded) {
        }
        assertTrue(WorkManager.getInstance(context).getWorkInfosForUniqueWork(PackManager.workName("georgia")).get().isEmpty())
        assertEquals(0, server.requests.size)
    }

    @Test fun queuedDownloadNeverContactsANewSource() = runBlocking {
        server.publish(fx, listOf(fx.pack()))
        server.publish(fx, listOf(fx.pack()), prefix = "/mirror")
        accept()
        val entry = manager.availablePacks().single()
        manager.download(entry, overMobileData = false) // waits for Wi-Fi
        val queued = workInfo("georgia").id
        // The user switches to another source (and even accepts its sheet) before Wi-Fi comes back.
        manager.changeSource(server.catalogUrl.replace("/packs/", "/mirror/packs/"))
        withTimeout(5_000) { settings.first { it.packSourceUrl!!.contains("/mirror/") } }
        accept()
        runCatching { WorkManagerTestInitHelper.getTestDriver(context)!!.setAllConstraintsMet(queued) }
        withTimeout(5_000) { while (!workInfo("georgia").state.isFinished) delay(20) }
        assertEquals(WorkInfo.State.CANCELLED, workInfo("georgia").state)
        assertTrue("nothing from the new source: ${server.requests}", server.requests.none { it.first.startsWith("/mirror") })
        assertTrue(manager.registry.value.isEmpty)
        assertEquals(PackJob.Idle, manager.job.value)
    }

    @Test fun workerRefusesASourceOtherThanTheOneItWasQueuedFor() = runBlocking {
        server.publish(fx, listOf(fx.pack()))
        accept()
        val entry = manager.availablePacks().single()
        val bound = manager.source().catalogUrl.toString()
        val before = server.requests.size
        // Bound to another source than the current one: refused before any request.
        assertFalse(manager.runInstall(entry, sourceUrl = "https://example.org/packs/catalog.json") {})
        // Bound to the current source, but its disclosure was withdrawn: refused too.
        settingsStore.update { it.copy(disclosedSources = emptyList()) }
        withTimeout(5_000) { settings.first { it.disclosedSources.isEmpty() } }
        assertFalse(manager.runInstall(entry, sourceUrl = bound) {})
        assertEquals(before, server.requests.size)
        assertTrue(manager.registry.value.isEmpty)
    }

    @Test fun failedImportEndsTheJob() = runBlocking {
        val b = fx.pack()
        val bad = fx.pnpack(b).also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() } // a damaged file
        val f = File(context.cacheDir, "bad-${UUID.randomUUID()}.pnpack").apply { writeBytes(bad) }
        try {
            manager.import(android.net.Uri.fromFile(f)); fail()
        } catch (_: java.io.IOException) {
        }
        assertFalse("no stuck progress card: ${manager.job.value}", manager.job.value is PackJob.Running)
        assertTrue(manager.registry.value.isEmpty)
    }

    @Test fun startUpChecksAPackLeftUnconfirmed() = runBlocking {
        server.publish(fx, listOf(fx.pack(version = "2027-01-02")))
        accept()
        assertTrue(manager.runInstall(manager.availablePacks().single()) {})
        // The app was killed while checking 2027-02-02: committed, never confirmed.
        val v2 = fx.pack(version = "2027-02-02", seeds = mapOf("search" to 1))
        org.privatenav.app.testing.installFixturePack(File(context.filesDir, "$name-packs"), fx, v2)
        File(context.filesDir, "$name-packs/georgia/2027-03-03.staging").mkdirs() // a leftover
        check = { it.version != "2027-02-02" }
        manager.startUp()
        assertEquals("2027-01-02", manager.store.current("georgia")!!.version)
        assertTrue(manager.store.unconfirmed().isEmpty())
        assertFalse(File(context.filesDir, "$name-packs/georgia/2027-02-02").exists())
        assertFalse(File(context.filesDir, "$name-packs/georgia/2027-03-03.staging").exists())
        assertEquals("2027-01-02", manager.registry.value.packAt(atlanta)!!.version)
        // Spec §7.2: "The new Georgia map didn't pass its checks. Still using the map from {date}." (final review, P1 M6)
        assertEquals(PackJob.RolledBack("georgia", "2027-01-02"), manager.job.value)
    }

    @Test fun startUpConfirmsAPackThatPassesItsCheck() = runBlocking {
        org.privatenav.app.testing.installFixturePack(File(context.filesDir, "$name-packs"), fx, fx.pack())
        manager.startUp()
        assertTrue(manager.store.unconfirmed().isEmpty())
        assertEquals("2027-01-02", manager.store.current("georgia")!!.version)
        withTimeout(5_000) { settings.first { it.lastPackId == "georgia" } }
        Unit
    }

    @Test fun startUpChecksEvenWhileADownloadOfThatPackWaitsForWifi() = runBlocking {
        org.privatenav.app.testing.installFixturePack(File(context.filesDir, "$name-packs"), fx, fx.pack())
        server.publish(fx, listOf(fx.pack(version = "2027-02-02", seeds = mapOf("search" to 1))), updated = "2027-02-02T05:00:00Z")
        accept()
        manager.download(manager.availablePacks().single(), overMobileData = false) // queued, waiting for Wi-Fi
        assertEquals(WorkInfo.State.ENQUEUED, workInfo("georgia").state)
        val checked = mutableListOf<String>()
        check = { checked += it.version; true }
        manager.startUp()
        assertEquals(listOf("2027-01-02"), checked)
        assertTrue(manager.store.unconfirmed().isEmpty())
        manager.cancel("georgia")
    }

    @Test fun aFailedUpdateOverANeverCheckedInstallChecksTheRestoredVersion() = runBlocking {
        val root = File(context.filesDir, "$name-packs")
        // A first install whose check was cut short, then an update committed on top of it.
        org.privatenav.app.testing.installFixturePack(root, fx, fx.pack())
        org.privatenav.app.testing.installFixturePack(root, fx, fx.pack(version = "2027-02-02", seeds = mapOf("search" to 1)))
        val checked = mutableListOf<String>()
        check = { checked += it.version; it.version != "2027-02-02" }
        manager.startUp()
        assertEquals(listOf("2027-02-02", "2027-01-02"), checked)
        assertEquals("2027-01-02", manager.store.current("georgia")!!.version)
        assertTrue(manager.store.unconfirmed().isEmpty())
    }

    @Test fun aProbeThatFailsOnAnUpdateRollsBack() = runBlocking {
        server.publish(fx, listOf(fx.pack(version = "2027-01-02")))
        accept()
        assertTrue(manager.runInstall(manager.availablePacks().single()) {})
        probe = { if (it.version == "2027-02-02") PackProbe.Result.FAILED else PackProbe.Result.OK }
        server.publish(fx, listOf(fx.pack(version = "2027-02-02", seeds = mapOf("search" to 1))), updated = "2027-02-02T05:00:00Z")
        assertFalse(manager.runInstall(manager.availablePacks().single()) {})
        assertEquals(PackJob.RolledBack("georgia", "2027-01-02"), manager.job.value)
        assertEquals("2027-01-02", manager.store.current("georgia")!!.version)
        assertFalse(manager.store.current("georgia")!!.routingBroken)
    }

    @Test fun aProbeThatFailsOnAFirstInstallKeepsTheMapWithoutLocalRouting() = runBlocking {
        server.publish(fx, listOf(fx.pack()))
        accept()
        probe = { PackProbe.Result.FAILED }
        assertTrue(manager.runInstall(manager.availablePacks().single()) {})
        val p = manager.store.current("georgia")!!
        assertTrue(p.routingBroken)
        assertTrue(manager.store.unconfirmed().isEmpty())
        assertTrue(manager.registry.value.packAt(atlanta)!!.routingBroken)
    }

    @Test fun anEngineThatCantLoadNeverFailsAMapsCheck() = runBlocking {
        server.publish(fx, listOf(fx.pack()))
        accept()
        probe = { PackProbe.Result.NO_ENGINE }
        assertTrue(manager.runInstall(manager.availablePacks().single()) {})
        assertFalse(manager.store.current("georgia")!!.routingBroken)
        assertTrue(manager.store.unconfirmed().isEmpty())
    }

    @Test fun theProbeRunsOnlyAfterTheBasicCheckPasses() = runBlocking {
        server.publish(fx, listOf(fx.pack()))
        accept()
        var probed = 0
        probe = { probed++; PackProbe.Result.OK }
        check = { false }
        assertFalse(manager.runInstall(manager.availablePacks().single()) {})
        assertEquals(0, probed)
    }

    /**
     * Final review, P2 M1: one interrupted probe (the low-memory killer, an app update, a swipe-kill) is not taken for a
     * native crash. The next start probes once more, so a first install is not left without local routing for good.
     */
    @Test fun aProbeInterruptedOnceRunsAgainOnAFirstInstall() = runBlocking {
        val p = org.privatenav.app.testing.installFixturePack(File(context.filesDir, "$name-packs"), fx, fx.pack())
        manager.store.beginProbe(p) // the last process died inside the probe
        var probed = 0
        probe = { probed++; PackProbe.Result.OK }
        manager.startUp()
        assertEquals(1, probed)
        assertFalse(manager.store.current("georgia")!!.routingBroken)
        assertTrue(manager.store.unconfirmed().isEmpty())
        assertFalse(manager.store.probeInterrupted(manager.store.current("georgia")!!))
    }

    @Test fun aProbeThatKilledTheAppTwiceIsNeverRunAgainOnAFirstInstall() = runBlocking {
        val p = org.privatenav.app.testing.installFixturePack(File(context.filesDir, "$name-packs"), fx, fx.pack())
        // Two processes died inside the native probe (a crash no catch can see): a third run would crash again.
        manager.store.beginProbe(p)
        manager.store.beginProbe(p)
        var probed = 0
        probe = { probed++; PackProbe.Result.OK }
        manager.startUp()
        assertEquals("not run again: that would crash again", 0, probed)
        assertTrue(manager.store.current("georgia")!!.routingBroken)
        assertTrue(manager.store.unconfirmed().isEmpty())
        assertFalse(manager.store.probeInterrupted(manager.store.current("georgia")!!))
    }

    @Test fun aProbeThatKilledTheAppTwiceRollsAnUpdateBack() = runBlocking {
        val root = File(context.filesDir, "$name-packs")
        org.privatenav.app.testing.installFixturePack(root, fx, fx.pack())
        manager.store.confirm("georgia")
        val v2 = org.privatenav.app.testing.installFixturePack(root, fx, fx.pack(version = "2027-02-02", seeds = mapOf("search" to 1)))
        manager.store.beginProbe(v2)
        manager.store.beginProbe(v2)
        val probed = mutableListOf<String>()
        probe = { probed += it.version; PackProbe.Result.OK }
        manager.startUp()
        assertTrue(probed.isEmpty())
        assertEquals("2027-01-02", manager.store.current("georgia")!!.version)
        assertFalse(manager.store.current("georgia")!!.routingBroken)
        assertTrue(manager.store.unconfirmed().isEmpty())
    }

    @Test fun theProbeMarkerIsSetWhileTheProbeRuns() = runBlocking {
        server.publish(fx, listOf(fx.pack()))
        accept()
        var markedDuring = false
        probe = { markedDuring = manager.store.probeInterrupted(it); PackProbe.Result.OK }
        assertTrue(manager.runInstall(manager.availablePacks().single()) {})
        assertTrue(markedDuring)
        assertFalse(manager.store.probeInterrupted(manager.store.current("georgia")!!))
    }

    // P2 re-review 2, I2: stopping the install worker during "Checking the new map" (Cancel, lost Wi-Fi, the system)
    // is not a failed check. Nothing is rolled back or marked routing-broken; the version stays unchecked for next start.
    @Test fun cancellingTheProbeOnAnUpdateNeitherRollsBackNorConfirms() = runBlocking {
        val root = File(context.filesDir, "$name-packs")
        org.privatenav.app.testing.installFixturePack(root, fx, fx.pack())
        manager.store.confirm("georgia")
        val v2 = org.privatenav.app.testing.installFixturePack(root, fx, fx.pack(version = "2027-02-02", seeds = mapOf("search" to 1)))
        probe = { throw kotlinx.coroutines.CancellationException("worker stopped") }
        assertCancelled { manager.checkAndConfirm(v2) }
        assertEquals("2027-02-02", manager.store.current("georgia")!!.version)
        assertFalse(manager.store.current("georgia")!!.routingBroken)
        assertEquals(listOf("2027-02-02"), manager.store.unconfirmed().map { it.version })
        assertFalse(manager.store.probeInterrupted(v2))
        // The next start checks it again.
        probe = { PackProbe.Result.OK }
        manager.startUp()
        assertEquals("2027-02-02", manager.store.current("georgia")!!.version)
        assertTrue(manager.store.unconfirmed().isEmpty())
    }

    @Test fun cancellingTheProbeOnAFirstInstallNeverMarksItRoutingBroken() = runBlocking {
        val p = org.privatenav.app.testing.installFixturePack(File(context.filesDir, "$name-packs"), fx, fx.pack())
        probe = { throw kotlinx.coroutines.CancellationException("worker stopped") }
        assertCancelled { manager.checkAndConfirm(p) }
        assertFalse(manager.store.current("georgia")!!.routingBroken)
        assertEquals(listOf("2027-01-02"), manager.store.unconfirmed().map { it.version })
        assertFalse(manager.store.probeInterrupted(p))
    }

    @Test fun cancellingTheBasicCheckNeitherRollsBackNorConfirms() = runBlocking {
        val root = File(context.filesDir, "$name-packs")
        org.privatenav.app.testing.installFixturePack(root, fx, fx.pack())
        manager.store.confirm("georgia")
        val v2 = org.privatenav.app.testing.installFixturePack(root, fx, fx.pack(version = "2027-02-02", seeds = mapOf("search" to 1)))
        check = { throw kotlinx.coroutines.CancellationException("worker stopped") }
        assertCancelled { manager.checkAndConfirm(v2) }
        assertEquals("2027-02-02", manager.store.current("georgia")!!.version)
        assertEquals(listOf("2027-02-02"), manager.store.unconfirmed().map { it.version })
    }

    private suspend fun assertCancelled(block: suspend () -> Unit) {
        try {
            block()
            fail("expected the cancellation to be rethrown")
        } catch (_: kotlinx.coroutines.CancellationException) {
        }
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
