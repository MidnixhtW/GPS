package org.privatenav.app.ui.map

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.location.LocationAccess
import org.privatenav.app.location.LocationPermission
import org.privatenav.app.testing.FakeHub
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.pass
import org.privatenav.app.testing.reply
import org.privatenav.app.testing.testGraph
import org.privatenav.app.testing.testServer
import org.privatenav.core.geo.BBox
import org.privatenav.core.hub.Report
import org.privatenav.core.hub.ReportSource
import org.privatenav.core.hub.ReportType
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MapViewModelTest {
    private val hub = FakeHub()
    private val graph = testGraph()
    private val userCrash = Report("r1", ReportType.CRASH, 33.75, -84.39, ReportSource.USER, 1_000, 1_000)
    private val smallBox = BBox(-84.40, 33.74, -84.38, 33.76)
    private val hugeBox = BBox(-86.0, 32.0, -82.0, 35.0)

    private fun vm(segments: Boolean = false): MapViewModel {
        runBlocking { graph.serverRepository.add(testServer(base = hub.base, segments = segments), makePrimary = true) }
        return MapViewModel(graph, debounceMs = 50, toastMs = 60_000)
    }

    @After fun close() = hub.close()

    /** Owner audit R5: Android 12+ lets the user grant only approximate location; the map tells them so. */
    @Test fun approximateOnlyIsNotLocation() {
        val vm = vm()
        vm.onPermission(LocationAccess.APPROXIMATE)
        awaitTrue { vm.state.value.approximateOnly }
        assertEquals(false, vm.state.value.hasLocation)
        vm.onPermission(LocationAccess.PRECISE)
        awaitTrue { !vm.state.value.approximateOnly }
        vm.onPermission(LocationAccess.NONE)
        awaitTrue { !vm.state.value.approximateOnly && !vm.state.value.hasLocation }
    }

    @Test fun permissionReadAsApproximateWhenOnlyCoarseGranted() {
        val app = graph.app
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.ACCESS_COARSE_LOCATION)
        assertEquals(LocationAccess.APPROXIMATE, LocationPermission.access(app))
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        assertEquals(LocationAccess.PRECISE, LocationPermission.access(app))
    }

    @Test fun voteGoneSendsOnceAndThanks() {
        hub.answer = { reply(204) }
        val vm = vm()
        vm.select(userCrash)
        vm.vote(false)
        awaitTrue { vm.state.value.toast != null }
        assertEquals("Thanks. Marked gone.", vm.state.value.toast)
        assertEquals(listOf("/v1/reports/r1/vote"), hub.paths)
        assertEquals("""{"still_there":false}""", hub.bodies.single())
        assertNull(vm.state.value.selected)
    }

    @Test fun voteOnMissingReportClosesSilently() {
        hub.answer = { reply(404) }
        val vm = vm()
        vm.select(userCrash)
        vm.vote(true)
        awaitTrue { hub.paths.size == 1 }
        pass(150)
        assertNull(vm.state.value.toast)
        assertNull(vm.state.value.selected)
    }

    @Test fun viewportRefreshUsesTilesOnly() {
        val vm = vm()
        vm.onViewport(smallBox)
        awaitTrue { hub.paths.isNotEmpty() }
        pass(200)
        assertTrue(hub.paths.toString(), hub.paths.all { it.startsWith("/v1/reports?tile=12/") || it.startsWith("/v1/speeds?tile=12/") })
    }

    private fun installPack() {
        val fx = org.privatenav.core.testing.FixturePacks()
        org.privatenav.app.testing.installFixturePack(graph.packManager.store, fx)
        runBlocking { graph.packManager.startUp() }
        awaitTrue { graph.packManager.registry.value.packs.isNotEmpty() }
    }

    /** Spec §7.8: with a map but no hub there is nothing to report to, so no Report button; the chip names the map. */
    @Test fun noHubNoReportButtonOnMap() {
        installPack()
        val vm = MapViewModel(graph, debounceMs = 50, toastMs = 60_000)
        awaitTrue { vm.state.value.packName == "Georgia" }
        assertEquals(false, vm.state.value.hubConfigured)
        assertNull(vm.state.value.serverName)
    }

    /** No hub: no traffic colors, and the viewport contacts no one. */
    @Test fun noHubNoTrafficLayer() {
        installPack()
        val vm = MapViewModel(graph, debounceMs = 50, toastMs = 60_000)
        vm.onViewport(smallBox)
        pass(300)
        assertTrue(vm.state.value.traffic.isEmpty())
        assertTrue(hub.paths.toString(), hub.paths.isEmpty())
    }

    /** A saved hub brings back the v1.1 controls, and the chip names both. */
    @Test fun withHubEverythingAsV11() {
        installPack()
        val vm = vm()
        awaitTrue { vm.state.value.packName == "Georgia" && vm.state.value.hubConfigured }
        assertEquals("Georgia Community", vm.state.value.serverName)
    }

    // --- notices (spec §10, §6.6) -------------------------------------------------------------------

    private fun MapViewModel.notice(): MapNotice? = state.value.notice

    /** A v1.1 user: onboarded, servers saved, no map, card not shown yet. */
    @Test fun migrationCardOnceForV11Users() {
        runBlocking {
            graph.settingsStore.update { it.copy(onboarded = true) }
            graph.serverRepository.add(testServer(base = hub.base), makePrimary = true)
        }
        val vm = MapViewModel(graph, debounceMs = 50, toastMs = 60_000)
        awaitTrue { vm.notice() != null }
        assertEquals(MapNotice.Migration("Georgia"), vm.notice())
        // Shown once: the next start of the map doesn't show it again, whatever the user did.
        awaitTrue { graph.settings.value.migrationCardShown }
        assertTrue(hub.paths.toString(), hub.paths.none { it.contains("pack") })
        vm.dismissNotice()
        assertNull(vm.notice())
        val again = MapViewModel(graph, debounceMs = 50, toastMs = 60_000)
        pass(200)
        assertNull(again.notice())
    }

    @Test fun migrationCardNotForFreshInstalls() {
        // A fresh v2 install goes through first run, which offers maps itself; finishing it marks the card done.
        val router = org.privatenav.app.AppRouter(org.privatenav.app.Screen.Welcome)
        val onboarding = org.privatenav.app.ui.onboarding.OnboardingViewModel(graph, router)
        runBlocking { graph.serverRepository.add(testServer(base = hub.base), makePrimary = true) }
        onboarding.finish()
        awaitTrue { graph.settings.value.onboarded }
        assertTrue(graph.settings.value.migrationCardShown)
        val vm = MapViewModel(graph, debounceMs = 50, toastMs = 60_000)
        pass(200)
        assertNull(vm.notice())
    }

    @Test fun migrationCardNotWithAMap() {
        runBlocking { graph.settingsStore.update { it.copy(onboarded = true) } }
        runBlocking { graph.serverRepository.add(testServer(base = hub.base), makePrimary = true) }
        installPack()
        val vm = MapViewModel(graph, debounceMs = 50, toastMs = 60_000)
        pass(200)
        assertNull(vm.notice())
    }

    @Test fun staleNoticeAfter60Days() {
        val built = java.time.Instant.parse("2027-01-02T04:40:00Z").toEpochMilli()
        var now = built + 59L * 86_400_000
        val g = testGraph(nowMs = { now })
        runBlocking { g.settingsStore.update { it.copy(onboarded = true, migrationCardShown = true) } }
        val fx = org.privatenav.core.testing.FixturePacks()
        org.privatenav.app.testing.installFixturePack(g.packManager.store, fx)
        runBlocking { g.packManager.startUp() }
        awaitTrue { g.packManager.registry.value.packs.isNotEmpty() }

        val early = MapViewModel(g, debounceMs = 50, toastMs = 60_000)
        pass(200)
        assertNull("59 days old: no notice", early.notice())

        now = built + 61L * 86_400_000
        val late = MapViewModel(g, debounceMs = 50, toastMs = 60_000)
        awaitTrue { late.notice() != null }
        assertEquals(MapNotice.Stale("Georgia", "January"), late.notice())
        awaitTrue { g.settings.value.staleNoticeShownFor == "georgia@2027-01-02" }

        // Once per version: the same map doesn't get it again.
        val again = MapViewModel(g, debounceMs = 50, toastMs = 60_000)
        pass(200)
        assertNull(again.notice())
    }

    @Test fun trafficUsesSegmentsAndSpeeds() {
        hub.answer = { r -> if (r.url.encodedPath.startsWith("/segments/")) reply(404) else reply(200, "[]") }
        val vm = vm(segments = true)
        vm.onViewport(smallBox)
        awaitTrue { hub.paths.any { it.startsWith("/segments/2026-12-01/12/") } }
        pass(200)
        assertTrue(hub.paths.toString(), hub.paths.all { it.startsWith("/v1/reports?tile=12/") || it.startsWith("/segments/2026-12-01/12/") || it.startsWith("/v1/speeds?tile=12/") })
    }

    @Test fun zoomedOutFetchesNothing() {
        val vm = vm(segments = true)
        vm.onViewport(hugeBox)
        pass(600)
        assertTrue(hub.paths.toString(), hub.paths.isEmpty())
    }

    @Test fun debounceKeepsOnlyLastViewport() {
        val vm = vm()
        repeat(5) { vm.onViewport(BBox(-90.0 + it, 30.0, -89.99 + it, 30.01)) }
        vm.onViewport(smallBox)
        awaitTrue { hub.paths.isNotEmpty() }
        pass(200)
        val tiles = hub.paths.map { it.substringAfter("tile=") }.toSet()
        assertTrue(tiles.size <= 4)
    }
}
