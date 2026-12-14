package org.privatenav.core.reports

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.privatenav.core.geo.LatLng
import org.privatenav.core.hub.HubException
import org.privatenav.core.hub.Report
import org.privatenav.core.hub.ReportType

@OptIn(ExperimentalCoroutinesApi::class)
class ReportFlowTest {
    private val p = LatLng(33.749051, -84.388049)
    private var sendCalls = 0
    private var sentAt: LatLng? = null
    private val sent = mutableListOf<Report>()
    private var fail = false

    private fun TestScope.flow() = ReportFlow(
        backgroundScope,
        send = { _, at -> sendCalls++; sentAt = at; if (fail) throw HubException(HubException.Kind.UNREACHABLE); "id1" },
        onSent = { sent += it },
        nowMinute = { 42 },
    )

    @Test fun undoSendsNothing() = runTest {
        val flow = flow()
        flow.open(p); flow.choose(ReportType.CRASH); advanceTimeBy(4_000); flow.undo()
        assertEquals(ReportFlowState.Canceled, flow.state.value)
        advanceTimeBy(10_000)
        assertEquals(0, sendCalls); assertEquals(ReportFlowState.Idle, flow.state.value)
    }

    @Test fun sendsAfterFiveSeconds() = runTest {
        val flow = flow()
        flow.open(p); flow.choose(ReportType.POLICE)
        advanceTimeBy(4_999); assertEquals(0, sendCalls)
        advanceTimeBy(2); assertEquals(1, sendCalls)
        assertEquals(ReportFlowState.Sent(ReportType.POLICE), flow.state.value)
        assertEquals(LatLng(33.7491, -84.388), sent.single().at)
        assertEquals(42, sent.single().createdMinute)
        advanceTimeBy(2_001); assertEquals(ReportFlowState.Idle, flow.state.value)
    }

    @Test fun usesPositionAtOpen() = runTest {
        val flow = flow()
        flow.open(LatLng(1.0, 1.0)); flow.choose(ReportType.HAZARD); advanceTimeBy(5_001)
        assertEquals(LatLng(1.0, 1.0), sentAt)
    }

    @Test fun choosingTimesOut() = runTest {
        val flow = flow()
        flow.open(p); advanceTimeBy(10_001)
        assertEquals(ReportFlowState.Idle, flow.state.value); assertEquals(0, sendCalls)
    }

    @Test fun cancelReturnsToIdle() = runTest {
        val flow = flow()
        flow.open(p); flow.cancel()
        assertEquals(ReportFlowState.Idle, flow.state.value)
        flow.choose(ReportType.CRASH); advanceTimeBy(6_000); assertEquals(0, sendCalls)
    }

    @Test fun failedSendReportsFailureOnce() = runTest {
        fail = true
        val flow = flow()
        flow.open(p); flow.choose(ReportType.CRASH); advanceTimeBy(5_001)
        assertEquals(ReportFlowState.Failed(ReportType.CRASH), flow.state.value)
        advanceTimeBy(60_000)
        assertEquals(1, sendCalls); assertEquals(ReportFlowState.Idle, flow.state.value)
    }
}
