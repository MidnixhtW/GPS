package org.privatenav.app.ui.nav

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.testing.FakeDriveSource
import org.privatenav.app.testing.FakeHub
import org.privatenav.app.testing.FakePlayer
import org.privatenav.app.testing.FakeRouteSource
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.idle
import org.privatenav.app.testing.pass
import org.privatenav.app.testing.reply
import org.privatenav.app.testing.summary
import org.privatenav.app.testing.testGraph
import org.privatenav.app.testing.testServer
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline
import org.privatenav.core.nav.FasterReason
import org.privatenav.core.nav.Prompt
import org.privatenav.core.nav.PromptKind
import org.privatenav.core.speeds.CompletedSegment
import org.privatenav.core.speeds.Fix
import org.privatenav.core.speeds.SegmentId
import org.privatenav.core.voice.VoiceMode
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NavigationViewModelTest {
    private var now = 1_000_000_000L
    private var reportsJson = "[]"
    private val hub = FakeHub { r ->
        when {
            r.url.encodedPath == "/v1/reports" -> reply(200, reportsJson)
            r.url.encodedPath.endsWith("/vote") -> reply(204)
            else -> reply(404)
        }
    }
    private val graph = testGraph(nowMs = { now })
    // A straight 3.3 km route north through Atlanta.
    private val start = LatLng(33.740, -84.388)
    private val end = LatLng(33.770, -84.388)
    private val line = Polyline(listOf(start, LatLng(33.755, -84.388), end))
    private val drive = FakeDriveSource(line)
    private val routes = FakeRouteSource()
    private val player = FakePlayer()
    private val inside = LatLng(33.75, -84.388)
    private val outside = LatLng(35.5, -84.388)

    private fun vm(): NavigationViewModel {
        runBlocking { graph.serverRepository.add(testServer(base = hub.base), makePrimary = true) }
        return NavigationViewModel(graph, drive, routes, nowMs = { now }, player = player, tickMs = 0, recheckMs = 0).also { it.start(); idle() }
    }

    private fun NavigationViewModel.fix(at: LatLng, speedKmh: Double? = 50.0) {
        now += 1_000
        runBlocking { onFix(Fix(at, speedKmh?.div(3.6), 0.0, 5.0, now)) }
        idle()
    }

    private fun report(id: String, type: String, at: LatLng) =
        """{"id":"$id","type":"$type","lat":${at.lat},"lon":${at.lon},"source":"user","created_minute":1,"last_confirmed_minute":1}"""

    @After fun close() = hub.close()

    @Test fun leavingAreaPromptsAndSpeaks() {
        val vm = vm()
        vm.fix(inside)
        repeat(3) { vm.fix(outside) }
        assertEquals(PromptKind.LEFT_AREA, vm.state.value.prompt!!.kind)
        assertEquals(listOf("left_area"), player.played.last())
    }

    @Test fun outsideHidesReportAndStopsSpeeds() {
        val vm = vm()
        vm.fix(inside)
        assertTrue(vm.speedSharingAllowed())
        repeat(3) { vm.fix(outside) }
        vm.dismissLeftArea()
        assertFalse(vm.state.value.reportVisible)
        assertEquals(Pill.OUTSIDE_AREA, vm.state.value.pill)
        assertFalse(vm.speedSharingAllowed())
    }

    @Test fun backInAreaPill() {
        val vm = vm()
        vm.fix(inside)
        repeat(3) { vm.fix(outside) }
        repeat(3) { vm.fix(inside) }
        assertEquals(Pill.BACK_IN_AREA, vm.state.value.pill)
        assertNull(vm.state.value.prompt)
        assertEquals(listOf("back_in_area"), player.played.last())
        now += 5_000
        vm.tick()
        assertNull(vm.state.value.pill)
    }

    private fun stillThereSetup(): NavigationViewModel {
        // A crash 400 m ahead of the driver on the route.
        reportsJson = "[${report("c1", "crash", LatLng(33.7536, -84.388))}]"
        val vm = vm()
        runBlocking { graph.reportRepository.refreshForRoute(line) }
        drive.drive.value = drive.drive.value.copy(alongM = 1_100.0)
        vm.fix(inside)
        return vm
    }

    @Test fun stillThereAskedOncePerReport() {
        val vm = stillThereSetup()
        val p = vm.state.value.prompt
        assertTrue(p is Prompt.StillThere)
        assertEquals(listOf("hazard_crash", "ahead", "still_there").last(), player.played.last().last())
        vm.answerStillThere(true)
        awaitTrue { hub.paths.any { it.endsWith("/vote") } }
        assertEquals("""{"still_there":true}""", hub.bodies[hub.paths.indexOfFirst { it.endsWith("/vote") }])
        awaitTrue { vm.state.value.toast == "Thanks. Marked still there." }
        vm.fix(inside)
        vm.fix(inside)
        assertNull(vm.state.value.prompt)
        assertEquals(1, hub.paths.count { it.endsWith("/vote") })
    }

    @Test fun stillThereTimeoutSendsNothing() {
        val vm = stillThereSetup()
        assertTrue(vm.state.value.prompt is Prompt.StillThere)
        now += 10_001
        vm.tick()
        assertNull(vm.state.value.prompt)
        pass(200)
        assertEquals(0, hub.paths.count { it.endsWith("/vote") })
    }

    @Test fun fasterRouteOfferedNotSwitched() {
        reportsJson = "[${report("x1", "closed", LatLng(33.760, -84.388))}]"
        val vm = vm()
        vm.fix(inside)
        drive.drive.value = drive.drive.value.copy(alongM = 500.0, remainingS = 1_200.0, position = inside)
        drive.stops = listOf(end)
        val detour = listOf(inside, LatLng(33.76, -84.375), end)
        routes.routes = listOf(summary(detour, 900.0))
        runBlocking { vm.refreshAndRecheck() }
        idle()
        val p = vm.state.value.prompt as Prompt.FasterRoute
        assertEquals(5, p.savesMin)
        assertEquals(FasterReason.CLOSURE, p.reason)
        assertTrue(drive.replaced.isEmpty())
        assertEquals(listOf("faster_route_found"), player.played.last())
        vm.switchRoute()
        assertEquals(1, drive.replaced.size)
        assertEquals("Switched to faster route", vm.state.value.toast)
    }

    @Test fun noRecheckWithoutChange() {
        val vm = vm()
        vm.fix(inside)
        drive.drive.value = drive.drive.value.copy(alongM = 500.0, remainingS = 1_200.0, position = inside)
        drive.stops = listOf(end)
        repeat(4) {
            now += 180_000
            runBlocking { vm.refreshAndRecheck() }
        }
        assertEquals(0, routes.calls)
    }

    @Test fun overspeedToneOnce() {
        val vm = vm()
        drive.drive.value = drive.drive.value.copy(limitKmh = 56.3, speedKmh = 75.0)
        idle()
        repeat(6) { vm.fix(inside, 75.0) }
        assertTrue(vm.state.value.overspeed)
        assertEquals(1, player.played.count { it == listOf("overspeed_tone") })
        // Audit R6: the tone goes out as an alert, which waits for any turn instruction.
        assertEquals(listOf(listOf("overspeed_tone")), player.alerts)
    }

    @Test fun alertsOnlyModeKeepsAlerts() {
        runBlocking { graph.settingsStore.update { it.copy(voiceMode = VoiceMode.ALERTS_ONLY) } }
        awaitTrue { graph.settings.value.voiceMode == VoiceMode.ALERTS_ONLY }
        val vm = vm()
        vm.fix(inside)
        repeat(3) { vm.fix(outside) }
        assertEquals(listOf("left_area"), player.played.last())
    }

    @Test fun voiceOffSilencesAlerts() {
        runBlocking { graph.settingsStore.update { it.copy(voiceMode = VoiceMode.OFF) } }
        awaitTrue { graph.settings.value.voiceMode == VoiceMode.OFF }
        val vm = vm()
        vm.fix(inside)
        repeat(3) { vm.fix(outside) }
        assertTrue(player.played.isEmpty())
    }

    @Test fun endDropsPendingSpeeds() {
        val vm = vm()
        vm.queue.onOdometer(5_000.0)
        vm.queue.onCompleted(CompletedSegment(SegmentId(1, 0), 50.0, 800.0, 1_000.0, now, key = "45ad04f4d3e9dc90"))
        assertEquals(1, vm.queue.pendingCount)
        vm.end()
        assertEquals(0, vm.queue.pendingCount)
        assertTrue(drive.stopped)
    }

    @Test fun arrivalClearsTrip() {
        val vm = vm()
        drive.drive.value = drive.drive.value.copy(arrived = true)
        idle()
        assertTrue(vm.state.value.arrived)
        assertTrue(graph.tripStops.value.isEmpty())
    }

    @Test fun offRouteInsideSaysRerouting() {
        val vm = vm()
        vm.fix(inside)
        drive.drive.value = drive.drive.value.copy(offRoute = true)
        idle()
        assertEquals(Pill.REROUTING, vm.state.value.pill)
        assertEquals(listOf("rerouting"), player.played.last())
    }
}
