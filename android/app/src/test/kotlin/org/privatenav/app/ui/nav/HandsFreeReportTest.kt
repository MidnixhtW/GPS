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
import org.privatenav.app.HandsFreeTarget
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

    /** Spec §7.8: no hub, no hands-free report: the keys are left to the phone and the shortcut reports nothing. */
    @Test fun noHubHandsFreeKeysIgnored() {
        runBlocking { graph.settingsStore.update { it.copy(handsFreeReport = true) } }
        awaitTrue { graph.settings.value.handsFreeReport }
        val vm = NavigationViewModel(graph, drive, FakeRouteSource(), nowMs = { now }, player = player, tickMs = 0, recheckMs = 0)
            .also { it.start(); idle() }
        graph.registerHandsFree(vm.handsFreeTarget())
        try {
            org.junit.Assert.assertNull(graph.handsFreeKeyTarget())
            assertFalse(vm.handsFreeStart(fromShortcut = false))
            vm.fix(inside)
            vm.handsFree()
            vm.handsFree(fromShortcut = true)
            assertFalse(vm.report.pending())
            assertTrue(player.alerts.isEmpty())
            assertFalse(vm.state.value.reportVisible)
        } finally {
            graph.registerHandsFree(null)
        }
    }

    @Test fun withHubHandsFreeKeysReachTheTarget() {
        val vm = vm()
        graph.registerHandsFree(vm.handsFreeTarget())
        try {
            org.junit.Assert.assertNotNull(graph.handsFreeKeyTarget())
        } finally {
            graph.registerHandsFree(null)
        }
    }

    @Test fun shortcutReportsAHazardEvenWithTheSettingOff() {
        val vm = vm(on = false)
        vm.fix(inside)
        vm.handsFree(fromShortcut = true)
        assertEquals(ReportType.HAZARD, (vm.report.state.value as ReportFlowState.Pending).type)
    }

    // --- keys ------------------------------------------------------------------------------------

    private var keyNow = 0L
    private var onDriving = true
    private val due = ArrayList<Pair<Long, () -> Unit>>()

    /** A target that records what the keys asked for; [startWorks] says whether a start does anything. */
    private inner class FakeTarget : HandsFreeTarget {
        var pending = false
        var startWorks = true
        val log = ArrayList<String>()
        override fun pending() = pending
        override fun cancel(): Boolean { log += "cancel"; pending = false; return true }
        override fun start(fromShortcut: Boolean): Boolean {
            log += if (fromShortcut) "shortcut" else "start"
            if (startWorks) pending = true
            return startWorks
        }
    }

    private val target = FakeTarget()
    private val keys = HandsFreeKeys(HandsFreeTrigger({ keyNow }), { if (onDriving) target else null }) { delay, run ->
        due += (keyNow + delay) to run
    }

    /** Presses [code] after [gapMs] and runs any confirmation that has come due. Returns whether the key was eaten. */
    private fun press(code: Int, gapMs: Long = 0, repeat: Int = 0): Boolean {
        advance(gapMs)
        return keys.onKeyDown(code, repeat)
    }

    private fun advance(ms: Long) {
        val until = keyNow + ms
        while (true) {
            val next = due.filter { it.first <= until }.minByOrNull { it.first } ?: break
            due.remove(next)
            keyNow = next.first
            next.second()
        }
        keyNow = until
    }

    private val down = KeyEvent.KEYCODE_VOLUME_DOWN

    @Test fun anIsolatedDoubleVolumeDownStartsAReportAndNeverEatsTheKey() {
        assertFalse(press(down, 5_000))
        assertFalse(press(down, 400))
        assertTrue(target.log.isEmpty()) // not yet: a third press could still follow
        advance(600)
        assertEquals(listOf("start"), target.log)
    }

    @Test fun sixQuickTapsToTurnMusicDownReportNothing() {
        repeat(6) { i -> assertFalse(press(down, if (i == 0) 5_000 else 200)) }
        advance(3_000)
        assertTrue(target.log.isEmpty())
    }

    @Test fun twoQuickTapsThenAThirdAfterAPauseReportNothing() {
        press(down, 5_000); press(down, 300); press(down, 500)
        advance(3_000)
        assertTrue(target.log.isEmpty())
    }

    @Test fun whilePendingOneVolumeDownCancels() {
        target.pending = true
        assertFalse(press(down, 5_000))
        assertEquals(listOf("cancel"), target.log)
        advance(3_000)
        assertEquals(listOf("cancel"), target.log) // the cancel press doesn't start anything
    }

    @Test fun whilePendingVolumeUpCancelsAndStillChangesTheVolume() {
        target.pending = true
        assertFalse(press(KeyEvent.KEYCODE_VOLUME_UP, 5_000))
        assertEquals(listOf("cancel"), target.log)
    }

    @Test fun whilePendingTheHeadsetButtonCancels() {
        target.pending = true
        assertTrue(press(KeyEvent.KEYCODE_HEADSETHOOK, 5_000))
        assertEquals(listOf("cancel"), target.log)
    }

    @Test fun cancelThenAQuickPressDoesNotStartAgain() {
        target.pending = true
        press(down, 5_000)
        press(down, 300)
        advance(3_000)
        assertEquals(listOf("cancel"), target.log)
    }

    @Test fun slowPressesAndHeldKeysDoNotTrigger() {
        press(down, 5_000)
        press(down, 700)
        press(down, 50, repeat = 3) // auto-repeat of a held key
        advance(3_000)
        assertTrue(target.log.isEmpty())
    }

    @Test fun headsetButtonStartsAtOnceAndIsHandled() {
        assertTrue(press(KeyEvent.KEYCODE_HEADSETHOOK, 5_000))
        assertEquals(listOf("start"), target.log)
    }

    /** M3: when a press does nothing (arrived, no fix, outside the area), play/pause still reaches the system. */
    @Test fun headsetButtonThatDoesNothingIsLeftToTheSystem() {
        target.startWorks = false
        assertFalse(press(KeyEvent.KEYCODE_HEADSETHOOK, 5_000))
    }

    @Test fun offTheDrivingScreenKeysAreLeftAlone() {
        onDriving = false
        assertFalse(press(down, 5_000))
        assertFalse(press(down, 100))
        assertFalse(press(KeyEvent.KEYCODE_HEADSETHOOK, 100))
        advance(3_000)
        assertTrue(target.log.isEmpty())
    }

    /** Key level through the real view model: double press starts the report, one more press cancels it. */
    @Test fun keysDriveTheRealReportFlow() {
        val vm = vm()
        vm.fix(inside)
        graph.registerHandsFree(vm.handsFreeTarget())
        val real = HandsFreeKeys(HandsFreeTrigger({ keyNow }), { graph.handsFreeKeyTarget() }) { delay, run -> due += (keyNow + delay) to run }
        advance(5_000)
        real.onKeyDown(down, 0); advance(300); real.onKeyDown(down, 0); advance(700)
        assertEquals(ReportType.POLICE, (vm.report.state.value as ReportFlowState.Pending).type)
        advance(1_000)
        assertFalse(real.onKeyDown(down, 0))
        assertEquals(ReportFlowState.Canceled, vm.report.state.value)
        graph.registerHandsFree(null)
    }

    /** N1: a report made in the Report sheet is canceled only by its own Undo, never by a volume nudge. */
    @Test fun aVolumePressDuringASheetReportLeavesItAlone() {
        val vm = vm()
        vm.fix(inside)
        graph.registerHandsFree(vm.handsFreeTarget())
        val real = HandsFreeKeys(HandsFreeTrigger({ keyNow }), { graph.handsFreeKeyTarget() }) { delay, run -> due += (keyNow + delay) to run }
        assertTrue(vm.report.open())
        vm.report.choose(ReportType.CRASH)
        advance(5_000)
        assertFalse(real.onKeyDown(down, 0))
        assertFalse(real.onKeyDown(KeyEvent.KEYCODE_VOLUME_UP, 0))
        assertFalse(real.onKeyDown(KeyEvent.KEYCODE_HEADSETHOOK, 0))
        assertEquals(ReportType.CRASH, (vm.report.state.value as ReportFlowState.Pending).type)
        graph.registerHandsFree(null)
    }

    @Test fun aShortcutTapDuringASheetReportLeavesItAlone() {
        val vm = vm()
        vm.fix(inside)
        graph.registerHandsFree(vm.handsFreeTarget())
        assertTrue(vm.report.open())
        vm.report.choose(ReportType.CRASH)
        graph.shortcutReport(tripRunning = true)
        assertEquals(ReportType.CRASH, (vm.report.state.value as ReportFlowState.Pending).type)
        graph.registerHandsFree(null)
    }

    @Test fun theShortcutStillCancelsItsOwnReport() {
        val vm = vm(on = false)
        vm.fix(inside)
        graph.registerHandsFree(vm.handsFreeTarget())
        graph.shortcutReport(tripRunning = true)
        assertEquals(ReportType.HAZARD, (vm.report.state.value as ReportFlowState.Pending).type)
        graph.shortcutReport(tripRunning = true)
        assertEquals(ReportFlowState.Canceled, vm.report.state.value)
        graph.registerHandsFree(null)
    }

    @Test fun shortcutTappedJustBeforeTheDrivingScreenStillReports() {
        graph.shortcutReport(tripRunning = true)
        now += 3_000
        graph.registerHandsFree(target)
        assertEquals(listOf("shortcut"), target.log)
        graph.registerHandsFree(null)
        graph.registerHandsFree(target)
        assertEquals(listOf("shortcut"), target.log)
    }

    @Test fun staleShortcutIsDropped() {
        graph.shortcutReport(tripRunning = true)
        now += 11_000
        graph.registerHandsFree(target)
        assertTrue(target.log.isEmpty())
    }

    /** Review fix: with no trip running the shortcut only opens the app; a trip started soon after must not report. */
    @Test fun shortcutWithoutATripIsNotKept() {
        graph.shortcutReport(tripRunning = false)
        now += 2_000
        graph.registerHandsFree(target)
        assertTrue(target.log.isEmpty())
    }

    /** Review fix: with the setting off, keys on the driving screen are left alone (headset play/pause keeps working). */
    @Test fun keysAreLeftAloneWhenTheSettingIsOff() {
        vm(on = false)
        graph.registerHandsFree(target)
        assertEquals(null, graph.handsFreeKeyTarget())
        runBlocking { graph.settingsStore.update { it.copy(handsFreeReport = true) } }
        awaitTrue { graph.settings.value.handsFreeReport }
        assertTrue(graph.handsFreeKeyTarget() != null)
        graph.registerHandsFree(null)
        assertEquals(null, graph.handsFreeKeyTarget())
    }
}
