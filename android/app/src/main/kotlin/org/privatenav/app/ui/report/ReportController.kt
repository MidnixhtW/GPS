package org.privatenav.app.ui.report

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import org.privatenav.app.AppGraph
import org.privatenav.core.geo.LatLng
import org.privatenav.core.hub.HubException
import org.privatenav.core.hub.ReportType
import org.privatenav.core.reports.ReportFlow
import org.privatenav.core.reports.ReportFlowState

/**
 * The view model's handle on one-tap reporting. The [ReportFlow] runs in the view model's scope, so a pending
 * report survives configuration changes and is sent exactly once. The report goes to the server whose area
 * covers the spot; with no such server nothing is sent and the driver sees the failure card.
 */
class ReportController(
    private val graph: AppGraph,
    scope: CoroutineScope,
    private val position: () -> LatLng?,
    private val tone: () -> Unit,
) {
    private val flow = ReportFlow(
        scope = scope,
        send = { type, at ->
            val hub = graph.hubFor(at) ?: throw HubException(HubException.Kind.UNREACHABLE)
            hub.submitReport(type, at)
        },
        onSent = graph.reportRepository::addOwn,
        nowMinute = { graph.nowMs() / 60_000 },
    )
    val state: StateFlow<ReportFlowState> = flow.state

    /** Opens the sheet at the current position. Returns false when there is no fix yet. */
    fun open(): Boolean {
        val at = position() ?: return false
        flow.open(at)
        return true
    }

    fun choose(type: ReportType) {
        if (state.value !is ReportFlowState.Choosing) return
        flow.choose(type)
        tone()
    }

    /** Hands-free: straight to the 5 s Undo window at the current position. False with no fix (nothing starts). */
    fun quick(type: ReportType): Boolean {
        val at = position() ?: return false
        flow.quick(type, at)
        return flow.pending()
    }

    /** True while a report waits out its Undo window. */
    fun pending(): Boolean = flow.pending()

    fun undo() = flow.undo()
    fun cancel() = flow.cancel()
}
