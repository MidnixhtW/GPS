package org.privatenav.app.ui.nav

import android.view.KeyEvent
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.HandsFreeKeys
import org.privatenav.app.testing.FakeDriveSource
import org.privatenav.app.testing.FakeHub
import org.privatenav.app.testing.FakePlayer
import org.privatenav.app.testing.FakeRouteSource
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.idle
import org.privatenav.app.testing.pass
import org.privatenav.app.testing.testGraph
import org.privatenav.app.testing.testServer
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline
import org.privatenav.core.hub.ReportType
import org.privatenav.core.nav.HandsFreeTrigger
import org.privatenav.core.reports.ReportFlowState
import org.privatenav.core.speeds.Fix
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HandsFreeReportTest {
    private var now = 1_000_000_000L
    private val hub = FakeHub()
    private val graph = testGraph(nowMs = { now })
    private val drive = FakeDriveSource(Polyline(listOf(LatLng(33.74, -84.388), LatLng(33.77, -84.388))))
    private val player = FakePlayer()
    private val inside = LatLng(33.75, -84.388)
    private val outside = LatLng(35.5, -84.388)

    @After fun close() = hub.close()

    private fun vm(on: Boolean = true, type: ReportType = ReportType.POLICE): NavigationViewModel {
        runBlocking {
            graph.settingsStore.update { it.copy(handsFreeReport = on, handsFreeType = type) }
            graph.serverRepository.add(testServer(base = hub.base), makePrimary = true)
        }
        awaitTrue { graph.settings.value.handsFreeReport == on && graph.settings.value.handsFreeType == type }
        return NavigationViewModel(graph, drive, FakeRouteSource(), nowMs = { now }, player = player, tickMs = 0, recheckMs = 0)
            .also { it.start(); idle() }
    }

    private fun NavigationViewModel.fix(at: LatLng) {
        now += 1_000
        runBlocking { onFix(Fix(at, 14.0, 0.0, 5.0, now)) }
        idle()
    }

    @Test fun pressStartsAPendingReportAndSaysSo() {
        val vm = vm()
        vm.fix(inside)
        vm.handsFree()
        assertEquals(ReportType.POLICE, (vm.report.state.value as ReportFlowState.Pending).type)
        assertEquals(listOf("report_type_police", "report_sending_undo"), player.alerts.last())
    }

    @Test fun secondPressWhilePendingIsUndo() {
        val vm = vm()
        vm.fix(inside)
        vm.handsFree()
        vm.handsFree()
        assertEquals(ReportFlowState.Canceled, vm.report.state.value)
        assertEquals(listOf("report_canceled"), player.alerts.last())
        pass(300)
        assertEquals(0, hub.bodies.count { it.contains("\"type\"") })
    }

    @Test fun settingOffDoesNothing() {
        val vm = vm(on = false)
        vm.fix(inside)
        vm.handsFree()
        assertEquals(ReportFlowState.Idle, vm.report.state.value)
        assertTrue(player.alerts.isEmpty())
    }

    @Test fun noFixDoesNothing() {
        val vm = vm()
        vm.handsFree()
        assertEquals(ReportFlowState.Idle, vm.report.state.value)
        assertTrue(player.alerts.isEmpty())
    }

    @Test fun outsideTheAreaDoesNothing() {
        val vm = vm()
        vm.fix(inside)
        repeat(3) { vm.fix(outside) }
        vm.dismissLeftArea()
        player.alerts.clear()
        vm.handsFree()
        assertEquals(ReportFlowState.Idle, vm.report.state.value)
        assertTrue(player.alerts.isEmpty())
    }

    @Test fun shortcutReportsAHazardEvenWithTheSettingOff() {
        val vm = vm(on = false)
        vm.fix(inside)
        vm.handsFree(fromShortcut = true)
        assertEquals(ReportType.HAZARD, (vm.report.state.value as ReportFlowState.Pending).type)
    }

    // --- keys ------------------------------------------------------------------------------------

    private var keyNow = 0L
    private var calls = 0
    private var onDriving = true
    private val keys = HandsFreeKeys(HandsFreeTrigger({ keyNow })) { if (onDriving) ({ calls++ }) else null }

    @Test fun volumeDownTwiceWithin600msTriggersAndNeverEatsTheKey() {
        assertFalse(keys.onKeyDown(KeyEvent.KEYCODE_VOLUME_DOWN, 0))
        keyNow += 400
        assertFalse(keys.onKeyDown(KeyEvent.KEYCODE_VOLUME_DOWN, 0))
        assertEquals(1, calls)
    }

    @Test fun slowPressesAndHeldKeysDoNotTrigger() {
        keys.onKeyDown(KeyEvent.KEYCODE_VOLUME_DOWN, 0)
        keyNow += 700
        keys.onKeyDown(KeyEvent.KEYCODE_VOLUME_DOWN, 0)
        keyNow += 50
        keys.onKeyDown(KeyEvent.KEYCODE_VOLUME_DOWN, 3) // auto-repeat of a held key
        assertEquals(0, calls)
    }

    @Test fun headsetButtonTriggersOnceAndIsHandled() {
        assertTrue(keys.onKeyDown(KeyEvent.KEYCODE_HEADSETHOOK, 0))
        assertEquals(1, calls)
    }

    @Test fun offTheDrivingScreenKeysAreLeftAlone() {
        onDriving = false
        assertFalse(keys.onKeyDown(KeyEvent.KEYCODE_VOLUME_DOWN, 0))
        keyNow += 100
        assertFalse(keys.onKeyDown(KeyEvent.KEYCODE_VOLUME_DOWN, 0))
        assertFalse(keys.onKeyDown(KeyEvent.KEYCODE_HEADSETHOOK, 0))
        assertEquals(0, calls)
    }

    @Test fun shortcutTappedJustBeforeTheDrivingScreenStillReports() {
        val seen = mutableListOf<Boolean>()
        graph.shortcutReport(tripRunning = true)
        now += 3_000
        graph.registerHandsFree { seen += it }
        assertEquals(listOf(true), seen)
        graph.registerHandsFree(null)
        graph.registerHandsFree { seen += it }
        assertEquals(listOf(true), seen)
    }

    @Test fun staleShortcutIsDropped() {
        val seen = mutableListOf<Boolean>()
        graph.shortcutReport(tripRunning = true)
        now += 11_000
        graph.registerHandsFree { seen += it }
        assertTrue(seen.isEmpty())
    }

    /** Review fix: with no trip running the shortcut only opens the app; a trip started soon after must not report. */
    @Test fun shortcutWithoutATripIsNotKept() {
        val seen = mutableListOf<Boolean>()
        graph.shortcutReport(tripRunning = false)
        now += 2_000
        graph.registerHandsFree { seen += it }
        assertTrue(seen.isEmpty())
    }

    /** Review fix: with the setting off, keys on the driving screen are left alone (headset play/pause keeps working). */
    @Test fun keysAreLeftAloneWhenTheSettingIsOff() {
        vm(on = false)
        graph.registerHandsFree { }
        assertEquals(null, graph.handsFreeKeyHandler())
        runBlocking { graph.settingsStore.update { it.copy(handsFreeReport = true) } }
        awaitTrue { graph.settings.value.handsFreeReport }
        assertTrue(graph.handsFreeKeyHandler() != null)
        graph.registerHandsFree(null)
        assertEquals(null, graph.handsFreeKeyHandler())
    }
}
