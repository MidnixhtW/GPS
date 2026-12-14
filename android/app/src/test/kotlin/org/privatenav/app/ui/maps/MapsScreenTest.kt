package org.privatenav.app.ui.maps

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.work.NetworkType
import androidx.work.WorkManager
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.a11y.Themed
import org.privatenav.app.packs.PackJob
import org.privatenav.app.packs.PackManager
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.pass
import org.privatenav.app.testing.initTestWorkManager
import org.privatenav.app.testing.installFixturePack
import org.privatenav.app.testing.testGraph
import org.privatenav.app.ui.settings.WhatWeSendContent
import org.privatenav.core.pack.CatalogEntry
import org.privatenav.core.settings.Units
import org.privatenav.core.testing.FixturePacks
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class MapsScreenTest {
    @get:Rule val compose = createComposeRule()
    private val web = MockWebServer().also { it.start() }
    private val server = FixturePacks.Server(web)
    private val fx = FixturePacks()
    private val graph = testGraph()
    private var reads = 0

    @Before fun setUp() {
        initTestWorkManager(graph)
        server.publish(fx, listOf(fx.pack()))
    }

    @After fun tearDown() = web.close()

    private fun useMockSource(url: String = server.catalogUrl) = runBlocking {
        graph.settingsStore.update { it.copy(packSourceUrl = url, trustedKeys = listOf(fx.trustedKey)) }
        awaitTrue { graph.settings.value.packSourceUrl == url }
    }

    private fun vm() = MapsViewModel(graph, fetchCatalog = { reads++; graph.packManager.availablePacks() })

    private fun show(vm: MapsViewModel) = compose.setContent { Themed { MapsScreen(vm, {}, {}, {}, {}) } }

    private val big = CatalogEntry("georgia", "Georgia", "2027-01-02", "../pack-georgia-2027-01-02/manifest.json", 905_000_000, 1_350_000_000, listOf(-86.0, 30.1, -80.6, 35.2))

    @Test fun disclosureShownBeforeFirstCatalogRead() {
        val vm = vm()
        show(vm)
        compose.onNodeWithText("Get maps").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Get maps from GitHub").assertIsDisplayed()
        compose.onNodeWithText("What GitHub sees:", substring = true).assertExists()
        compose.onNodeWithText("Don't want that? Download from another source, or import a map file you got some other way.").assertExists()
        assertEquals(0, reads)
        assertEquals(0, web.requestCount)
    }

    @Test fun acceptingDisclosureListsPacks() {
        useMockSource()
        val vm = vm()
        show(vm)
        compose.onNodeWithText("Get maps").performClick()
        compose.waitForIdle()
        assertEquals(0, web.requestCount)
        compose.onNodeWithText("See the maps").performClick()
        awaitTrue(10_000) { vm.state.value.available != null || vm.state.value.listFailed }
        assertFalse("catalog read failed", vm.state.value.listFailed)
        compose.waitForIdle()
        compose.onNodeWithText("Georgia").assertExists()
        assertEquals(1, reads)
        assertTrue(server.requests.any { it.first == "/packs/catalog.json" })
    }

    @Test fun customSourceDisclosureNamesHost() {
        useMockSource()
        show(vm())
        compose.onNodeWithText("Get maps").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Get maps from 127.0.0.1").assertExists()
        compose.onNodeWithText("What 127.0.0.1 sees:", substring = true).assertExists()
        assertEquals(0, web.requestCount)
    }

    @Test fun sourceChangeShowsDisclosureAgain() {
        useMockSource()
        val vm = vm()
        vm.acceptAndList().let { j -> awaitTrue { j.isCompleted } }
        assertEquals(1, reads)
        assertTrue(vm.setSource(server.catalogUrl.replace("/packs/", "/mirror/")))
        awaitTrue { graph.settings.value.packSourceUrl!!.contains("/mirror/") }
        val before = web.requestCount
        show(vm)
        compose.onNodeWithText("Get maps").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Get maps from 127.0.0.1").assertExists()
        assertEquals(before, web.requestCount)
        assertEquals(1, reads)
    }

    /** Final review Minor 1: the download accepts the source the sheet named, never one the setting changed to since. */
    @Test fun downloadAcceptsTheSourceTheSheetShowed() {
        useMockSource()
        val shownUrl = graph.packManager.source().catalogUrl.toString()
        val vm = vm()
        val entry = fx.pack().entry
        vm.choose(entry)
        awaitTrue { vm.state.value.sheet != null }
        useMockSource(server.catalogUrl.replace("/packs/", "/mirror/"))
        val otherUrl = graph.packManager.source().catalogUrl.toString()
        vm.download(entry, overMobileData = false).let { j -> awaitTrue { j.isCompleted } }
        assertTrue(shownUrl in graph.settings.value.disclosedSources)
        assertFalse("a host the sheet never named isn't accepted", otherUrl in graph.settings.value.disclosedSources)
        val wm = WorkManager.getInstance(ApplicationProvider.getApplicationContext())
        assertTrue("nothing queued", wm.getWorkInfosForUniqueWork(PackManager.workName("georgia")).get().isEmpty())
        // The sheet again, for the source now set.
        assertEquals(otherUrl, vm.state.value.sheet?.source?.catalogUrl?.toString())
        assertEquals(0, web.requestCount)
    }

    /** Final review, P1 M4: saving the source already set changes nothing (a queued download goes on). */
    @Test fun savingTheSameSourceKeepsAQueuedDownload() {
        useMockSource()
        val vm = vm()
        vm.download(fx.pack().entry, overMobileData = false).let { j -> awaitTrue { j.isCompleted } }
        val wm = WorkManager.getInstance(ApplicationProvider.getApplicationContext())
        var done = false
        assertTrue(vm.setSource(" ${server.catalogUrl} ") { done = true })
        awaitTrue { done }
        pass(200)
        assertTrue("still queued", wm.getWorkInfosForUniqueWork(PackManager.workName("georgia")).get().any { !it.state.isFinished })
        vm.cancel("georgia")
    }

    /** Final review, P1 M4: the dialog closes only once the new source is saved (and old downloads cancelled). */
    @Test fun aNewSourceIsSavedBeforeTheDialogCloses() {
        useMockSource()
        val vm = vm()
        val other = server.catalogUrl.replace("/packs/", "/mirror/")
        var sourceWhenDone: String? = null
        assertTrue(vm.setSource(other) { sourceWhenDone = graph.settings.value.packSourceUrl })
        awaitTrue { sourceWhenDone != null }
        assertEquals(other, sourceWhenDone)
    }

    @Test fun freeSpaceTextFromManifest() {
        compose.setContent { Themed { MapsContent(MapsUi(sheet = DisclosureUi("GitHub", true, big))) {} } }
        compose.onNodeWithText("Download the Georgia map").assertExists()
        compose.onNodeWithText("About 900 MB. Needs about 1.4 GB free while it installs.").assertExists()
        compose.onNodeWithText(
            "What GitHub sees: the download comes from GitHub (owned by Microsoft). Like any website, it sees your phone's internet address (IP), " +
                "that you downloaded the Georgia map, and when. It doesn't see your searches, routes or where you are. Those stay on this phone.",
        ).assertExists()
        assertEquals("900 MB", MapsFormat.approx(905_000_000))
        assertEquals("1.4 GB", MapsFormat.approx(1_350_000_000))
    }

    @Test fun downloadOverMobileDataNeedsExplicitTap() {
        val events = mutableListOf<MapsEvent>()
        compose.setContent { Themed { MapsContent(MapsUi(sheet = DisclosureUi("GitHub", true, big))) { events += it } } }
        compose.onNodeWithText("Download over Wi-Fi").performClick()
        compose.onNodeWithText("Download now, using mobile data").performScrollTo().performClick()
        assertEquals(listOf<MapsEvent>(MapsEvent.Download(big, false), MapsEvent.Download(big, true)), events)

        // Through the view model: Wi-Fi waits for an unmetered network; only the mobile-data button lifts that.
        useMockSource()
        val vm = vm()
        val entry = fx.pack().entry
        vm.download(entry, overMobileData = false).let { j -> awaitTrue { j.isCompleted } }
        val wm = WorkManager.getInstance(ApplicationProvider.getApplicationContext())
        assertEquals(NetworkType.UNMETERED, wm.getWorkInfosForUniqueWork(PackManager.workName("georgia")).get().single().constraints.requiredNetworkType)
        assertTrue(graph.settings.value.wifiOnly)
        vm.cancel("georgia")
        vm.download(entry, overMobileData = true).let { j -> awaitTrue { j.isCompleted } }
        assertEquals(NetworkType.CONNECTED, wm.getWorkInfosForUniqueWork(PackManager.workName("georgia")).get().single().constraints.requiredNetworkType)
        assertTrue("the setting is unchanged", graph.settings.value.wifiOnly)
        vm.cancel("georgia")
    }

    @Test fun checkForUpdatesReadsTheCatalogOnlyAfterTheSheet() {
        useMockSource()
        installFixturePack(graph.packManager.store, fx)
        runBlocking { graph.packManager.startUp() }
        val vm = vm()
        show(vm)
        compose.onNodeWithText("Check for updates").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Get maps from 127.0.0.1").assertExists()
        assertEquals(0, web.requestCount)
        compose.onNodeWithText("See the maps").performClick()
        awaitTrue { reads == 1 && vm.state.value.checkedAt != null }
        compose.waitForIdle()
        val today = java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("MMMM d, yyyy", java.util.Locale.US))
        compose.onNodeWithText("Last checked $today. Your map is up to date.").performScrollTo().assertExists()
    }

    @Test fun failedImportNamesTheReasonAndEndsTheJob() {
        // No trusted user key: the fixture's signature isn't trusted.
        val f = File(ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir, "x-${System.nanoTime()}.pnpack").apply { writeBytes(fx.pnpack(fx.pack())) }
        val vm = vm()
        show(vm)
        vm.import(android.net.Uri.fromFile(f)).let { j -> awaitTrue { j.isCompleted } }
        assertEquals(MapsMessage.ImportFailed(org.privatenav.core.pack.PackInstallException.Reason.BAD_SIGNATURE), vm.state.value.message)
        assertFalse(vm.state.value.job is PackJob.Running)
        compose.waitForIdle()
        compose.onNodeWithText("This map isn't signed by a key the app trusts, so it wasn't installed. Your current map is unchanged.").assertExists()
        compose.onNodeWithText("Download the  map", substring = true).assertDoesNotExist()
    }

    /** Final review Minor 3: a file the app may no longer read (a revoked or foreign URI) is a failed import, not a crash. */
    @Test fun importOfAFileThatCantBeReadSaysSo() {
        val uri = android.net.Uri.parse("content://org.example.revoked/map.pnpack")
        val resolver = ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver
        org.robolectric.Shadows.shadowOf(resolver).registerInputStreamSupplier(uri) { throw SecurityException("permission revoked") }
        val vm = vm()
        val job = vm.import(uri)
        awaitTrue { job.isCompleted }
        assertFalse("not failed with an exception", job.isCancelled)
        assertEquals(MapsMessage.ImportFailed(null), vm.state.value.message)
        assertFalse(vm.state.value.job is PackJob.Running)
    }

    @Test fun rolledBackMessage() {
        val pack = installFixturePack(File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "rb-${System.nanoTime()}"), fx)
        compose.setContent { Themed { MapsContent(MapsUi(installed = listOf(pack), job = PackJob.RolledBack("georgia", "2027-01-02"))) {} } }
        compose.onNodeWithText("Update not installed").assertExists()
        compose.onNodeWithText("The new Georgia map didn't pass its checks. Still using the map from January 2, 2027.").assertExists()
    }

    /** P2 re-review N6: a map that failed its directions check at install says so here, not only on route preview. */
    @Test fun routingBrokenMapSaysSo() {
        val pack = installFixturePack(File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "rb-${System.nanoTime()}"), fx)
        val state = mutableStateOf(MapsUi(installed = listOf(pack)))
        compose.setContent { Themed { MapsContent(state.value) {} } }
        val line = "This map can't give directions on this phone. The map and search still work. Update it or download it again."
        compose.onNodeWithText(line).assertDoesNotExist()
        state.value = MapsUi(installed = listOf(pack.copy(routingBroken = true)))
        compose.onNodeWithText(line).assertExists()
    }

    @Test fun engineUnavailableSaysSo() {
        val pack = installFixturePack(File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "eu-${System.nanoTime()}"), fx)
        val state = mutableStateOf(MapsUi(installed = listOf(pack)))
        compose.setContent { Themed { MapsContent(state.value) {} } }
        val line = "Directions from your maps aren't working on this phone. The map and search still work."
        compose.onNodeWithText(line).assertDoesNotExist()
        state.value = MapsUi(installed = listOf(pack), engineAvailable = false)
        compose.onNodeWithText(line).assertExists()
    }

    @Test fun failureMessages() {
        val ui = MapsUi(job = PackJob.Failed("georgia", org.privatenav.core.pack.PackInstallException.Reason.NOT_ENOUGH_SPACE), jobEntry = big)
        val state = mutableStateOf(ui)
        compose.setContent { Themed { MapsContent(state.value) {} } }
        compose.onNodeWithText("Not enough space. The Georgia map needs about 1.4 GB free while it installs. Free up space and try again.").assertExists()
        state.value = ui.copy(job = PackJob.Failed("georgia", org.privatenav.core.pack.PackInstallException.Reason.BAD_SIGNATURE))
        compose.onNodeWithText("Map not installed").assertExists()
        compose.onNodeWithText("This map isn't signed by a key the app trusts, so it wasn't installed. Your current map is unchanged.").assertExists()
        state.value = ui.copy(job = PackJob.Running("georgia", org.privatenav.core.pack.InstallProgress.Downloading("tiles.pmtiles", 340_000_000, 905_000_000)))
        compose.onNodeWithText("Downloading. 340 MB of 905 MB.").assertExists()
        state.value = ui.copy(job = PackJob.Paused("georgia"))
        compose.onNodeWithText("Paused. It will pick up where it stopped.").assertExists()
    }

    @Test fun trustedKeyAddShowsWarning() {
        val added = mutableListOf<Triple<String, String, String>>()
        compose.setContent { Themed { TrustedKeysContent(emptyList(), {}, onAdd = { a, b, c -> added += Triple(a, b, c); c.length == 44 }, onRemove = {}) } }
        compose.onNodeWithText("Private Nav").assertExists()
        compose.onNodeWithText("Only add a key from someone you trust.", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Add a key").performClick()
        compose.onNodeWithText(
            "Only add a key from someone you trust. The app installs any map signed with a trusted key. A map can show wrong roads or send you the wrong way.",
        ).assertExists()
        compose.onNodeWithText("Name").performTextInput("Mine")
        compose.onNodeWithText("Key id").performTextInput("k1")
        compose.onNodeWithText("Public key").performTextInput("short")
        compose.onNodeWithText("Trust this key").performScrollTo().performClick()
        compose.onNodeWithText("That isn't a public key.", substring = true).assertExists()
        assertEquals(1, added.size)
    }

    @Test fun addKeyValidatesInViewModel() {
        val vm = vm()
        assertFalse(vm.addKey("Mine", "k1", "AAAA"))
        assertFalse(vm.addKey("Mine", "pn-placeholder", java.util.Base64.getEncoder().encodeToString(fx.publicKey)))
        assertTrue(vm.addKey("Mine", "k1", java.util.Base64.getEncoder().encodeToString(fx.publicKey)))
        awaitTrue { graph.settings.value.trustedKeys.size == 1 }
        vm.removeKey("k1")
        awaitTrue { graph.settings.value.trustedKeys.isEmpty() }
    }

    @Test fun downloadThatCannotStartShowsTheSheetAgainInsteadOfCrashing() {
        useMockSource()
        // Settings that never show the accepted sheet: acceptDisclosure gives up after its wait, download() refuses.
        val frozen = kotlinx.coroutines.flow.MutableStateFlow(graph.settings.value)
        val manager = PackManager(
            context = ApplicationProvider.getApplicationContext(),
            store = graph.packStore,
            settingsStore = graph.settingsStore,
            settings = frozen,
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default),
            allowCleartextLocal = true,
        )
        val vm = MapsViewModel(graph, manager = manager, fetchCatalog = { emptyList() })
        val job = vm.download(fx.pack().entry, overMobileData = false)
        awaitTrue(10_000) { job.isCompleted }
        assertFalse("not failed with an exception", job.isCancelled)
        assertEquals("georgia", vm.state.value.sheet?.entry?.id)
        assertEquals(0, web.requestCount)
    }

    @Test fun downloadThatFailsToQueueSaysSoInsteadOfCrashing() {
        useMockSource()
        val manager = PackManager(
            context = ApplicationProvider.getApplicationContext(),
            store = graph.packStore,
            settingsStore = graph.settingsStore,
            settings = graph.settings,
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default),
            allowCleartextLocal = true,
            workManager = { throw IllegalStateException("WorkManager is not initialized") },
        )
        val vm = MapsViewModel(graph, manager = manager, fetchCatalog = { emptyList() })
        val job = vm.download(fx.pack().entry, overMobileData = false)
        awaitTrue(10_000) { job.isCompleted }
        assertFalse("not failed with an exception", job.isCancelled)
        assertEquals(MapsMessage.DownloadNotStarted, vm.state.value.message)
        assertEquals(null, vm.state.value.sheet)
        show(vm)
        compose.onNodeWithText("Couldn't start the download. Try again.").assertExists()
    }

    // --- optional update checks (spec §6.6) ---------------------------------------------------------

    private val wm get() = WorkManager.getInstance(ApplicationProvider.getApplicationContext())
    private fun updateWork() = wm.getWorkInfosForUniqueWork(org.privatenav.app.packs.UpdateCheckWorker.WORK).get()

    @Test fun autoCheckOffByDefaultNoWorkEnqueued() {
        useMockSource()
        runBlocking { graph.packManager.acceptDisclosure(graph.packManager.source()) }
        pass(300)
        assertFalse(graph.settings.value.autoUpdateChecks)
        assertTrue(updateWork().none { !it.state.isFinished })
        assertEquals(0, web.requestCount)
    }

    @Test fun autoCheckOnEnqueuesUnmeteredMonthly() {
        useMockSource()
        runBlocking { graph.packManager.acceptDisclosure(graph.packManager.source()) }
        val vm = vm()
        vm.setAutoUpdate(true)
        awaitTrue { graph.settings.value.autoUpdateChecks && updateWork().any { !it.state.isFinished } }
        val w = updateWork().single { !it.state.isFinished }
        assertEquals(NetworkType.UNMETERED, w.constraints.requiredNetworkType)
        assertTrue(w.constraints.requiresBatteryNotLow())
        assertEquals(30L * 86_400_000, w.periodicityInfo!!.repeatIntervalMillis)
        // Spec §6.6: "once every 30 days"; the first check is a period away, not the moment the switch goes on.
        assertEquals(30L * 86_400_000, w.initialDelayMillis)
        assertEquals("turning it on contacts no one", 0, web.requestCount)
        // Off cancels it.
        vm.setAutoUpdate(false)
        awaitTrue { !graph.settings.value.autoUpdateChecks && updateWork().all { it.state.isFinished } }
    }

    @Test fun autoCheckNeedsDisclosedSource() {
        useMockSource()
        val vm = vm()
        show(vm)
        compose.onNodeWithText("Check automatically").performScrollTo().performClick()
        compose.waitForIdle()
        // The sheet first; the setting stays off and nothing is scheduled or fetched until it is accepted.
        compose.onNodeWithText("Get maps from 127.0.0.1").assertExists()
        pass(200)
        assertFalse(graph.settings.value.autoUpdateChecks)
        assertTrue(updateWork().none { !it.state.isFinished })
        assertEquals(0, web.requestCount)
        compose.onNodeWithText("See the maps").performClick()
        awaitTrue { graph.settings.value.autoUpdateChecks && updateWork().any { !it.state.isFinished } }

        // A later source change that isn't disclosed yet: the scheduled check does nothing and contacts no one.
        assertTrue(vm.setSource(server.catalogUrl.replace("/packs/", "/mirror/")))
        awaitTrue { graph.settings.value.packSourceUrl!!.contains("/mirror/") }
        val before = web.requestCount
        assertEquals(emptyList<CatalogEntry>(), runBlocking { graph.packManager.backgroundUpdateCheck() })
        assertEquals(before, web.requestCount)
    }

    @Test fun autoCheckSubtitleNamesHost() {
        compose.setContent { Themed { MapsContent(MapsUi(sourceLabel = "GitHub")) {} } }
        compose.onNodeWithText("Once a month on Wi-Fi. Each check tells GitHub your internet address.").performScrollTo().assertExists()
    }

    /** The worker reads the catalog and offers the update in a notification; it never downloads on its own. */
    @Test fun updateCheckOnlyReadsTheCatalogAndNotifies() {
        useMockSource()
        installFixturePack(graph.packManager.store, fx, fx.pack(version = "2026-12-01"))
        runBlocking {
            graph.packManager.startUp()
            graph.packManager.acceptDisclosure(graph.packManager.source())
            graph.settingsStore.update { it.copy(autoUpdateChecks = true) }
        }
        awaitTrue { graph.settings.value.autoUpdateChecks && graph.packManager.registry.value.packs.isNotEmpty() }
        val worker = androidx.work.testing.TestListenableWorkerBuilder<org.privatenav.app.packs.UpdateCheckWorker>(ApplicationProvider.getApplicationContext())
            .setWorkerFactory(org.privatenav.app.packs.PackWorker.Factory { graph.packManager })
            .build()
        assertEquals(androidx.work.ListenableWorker.Result.success(), runBlocking { worker.doWork() })
        val paths = server.requests.map { it.first }
        assertTrue(paths.toString(), paths.isNotEmpty() && paths.all { it.startsWith("/packs/catalog") })
        assertTrue(wm.getWorkInfosForUniqueWork(PackManager.workName("georgia")).get().isEmpty())
        val nm = ApplicationProvider.getApplicationContext<android.content.Context>().getSystemService(android.app.NotificationManager::class.java)
        val posted = org.robolectric.Shadows.shadowOf(nm).allNotifications
        assertEquals(1, posted.size)
        assertEquals("Georgia map update available", posted.single().extras.getString(android.app.Notification.EXTRA_TITLE))
        // Its own quiet channel, apart from download progress; a tap opens Settings › Maps.
        assertEquals(org.privatenav.app.packs.UpdateCheckWorker.CHANNEL, posted.single().channelId)
        assertEquals("Map updates", nm.getNotificationChannel(org.privatenav.app.packs.UpdateCheckWorker.CHANNEL).name.toString())
        assertEquals(android.app.NotificationManager.IMPORTANCE_LOW, nm.getNotificationChannel(org.privatenav.app.packs.UpdateCheckWorker.CHANNEL).importance)
        val tap = org.robolectric.Shadows.shadowOf(posted.single().contentIntent).savedIntent
        assertEquals(org.privatenav.app.ACTION_OPEN_MAPS, tap.action)
        assertEquals(org.privatenav.app.MainActivity::class.java.name, tap.component?.className)
        assertEquals("2026-12-01", graph.packManager.registry.value.packs.single().version)
    }

    @Test fun whatWeSendHasDownloadRow() {
        val pack = mutableStateOf<String?>(null)
        compose.setContent { Themed { WhatWeSendContent(emptyList(), Units.MILES, true, {}, downloadHost = "GitHub", packName = pack.value) } }
        compose.onNodeWithText("When you download or update a map").assertExists()
        compose.onNodeWithText("GitHub sees your internet address, which map and when. Nothing about your trips.").assertExists()
        pack.value = "Georgia"
        compose.onNodeWithText("GitHub sees your internet address, which map (Georgia) and when. Nothing about your trips.").assertExists()
    }

    @Test fun settingsHasMapsRow() {
        var opened = false
        compose.setContent {
            Themed {
                org.privatenav.app.ui.settings.SettingsContent(
                    org.privatenav.core.settings.Settings(units = Units.MILES), null, { _ -> Unit }, {}, {}, {}, packName = "Georgia", onMaps = { opened = true },
                )
            }
        }
        compose.onNodeWithText("Georgia map, on this phone").assertExists()
        compose.onNodeWithText("Maps").performClick()
        assertTrue(opened)
    }
}
