package org.privatenav.core.reports

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.privatenav.core.geo.Geo
import org.privatenav.core.geo.LatLng
import org.privatenav.core.hub.Report
import org.privatenav.core.hub.ReportSource
import org.privatenav.core.hub.ReportType

sealed interface ReportFlowState {
    data object Idle : ReportFlowState
    data class Choosing(val at: LatLng) : ReportFlowState
    data class Pending(val type: ReportType, val at: LatLng) : ReportFlowState
    /** The undo window is over and the request is on its way: Undo is no longer offered. */
    data class Sending(val type: ReportType) : ReportFlowState
    data class Sent(val type: ReportType) : ReportFlowState
    data object Canceled : ReportFlowState
    data class Failed(val type: ReportType) : ReportFlowState
}

/**
 * One-tap reporting with Undo. The position is captured when the sheet opens. A chosen report waits on the
 * phone for 5 s and is sent once after that; Undo during the wait means nothing is ever sent. A failed send
 * is reported once and never retried.
 */
class ReportFlow(
    private val scope: CoroutineScope,
    private val send: suspend (ReportType, LatLng) -> String,
    private val onSent: (Report) -> Unit,
    private val nowMinute: () -> Long,
) {
    private val _state = MutableStateFlow<ReportFlowState>(ReportFlowState.Idle)
    val state: StateFlow<ReportFlowState> = _state.asStateFlow()
    private var job: Job? = null

    fun open(at: LatLng) {
        if (_state.value is ReportFlowState.Pending || _state.value is ReportFlowState.Sending) return
        job?.cancel()
        _state.value = ReportFlowState.Choosing(at)
        job = scope.launch {
            delay(CHOOSE_TIMEOUT_MS)
            if (_state.value is ReportFlowState.Choosing) _state.value = ReportFlowState.Idle
        }
    }

    /** True while a chosen report waits out its Undo window (nothing sent yet). */
    fun pending(): Boolean = _state.value is ReportFlowState.Pending

    /**
     * Hands-free: straight to the Undo window for [type] at [at], with no sheet. Ignored while a report is already
     * pending or sending (the caller turns that press into Undo).
     */
    fun quick(type: ReportType, at: LatLng) {
        if (_state.value is ReportFlowState.Pending || _state.value is ReportFlowState.Sending) return
        job?.cancel()
        startPending(type, at)
    }

    fun choose(type: ReportType) {
        val choosing = _state.value as? ReportFlowState.Choosing ?: return
        job?.cancel()
        startPending(type, choosing.at)
    }

    private fun startPending(type: ReportType, at: LatLng) {
        _state.value = ReportFlowState.Pending(type, at)
        job = scope.launch {
            delay(UNDO_WINDOW_MS)
            if (_state.value != ReportFlowState.Pending(type, at)) return@launch
            _state.value = ReportFlowState.Sending(type)
            val id = try {
                send(type, at)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                null
            }
            if (id == null) {
                show(ReportFlowState.Failed(type), FAILED_MS)
            } else {
                val minute = nowMinute()
                val p = Geo.roundForReport(at)
                onSent(Report(id, type, p.lat, p.lon, ReportSource.USER, minute, minute))
                show(ReportFlowState.Sent(type), SENT_MS)
            }
        }
    }

    fun undo() {
        if (_state.value !is ReportFlowState.Pending) return
        job?.cancel()
        _state.value = ReportFlowState.Canceled
        job = scope.launch { show(ReportFlowState.Canceled, CANCELED_MS) }
    }

    fun cancel() {
        if (_state.value !is ReportFlowState.Choosing) return
        job?.cancel()
        _state.value = ReportFlowState.Idle
    }

    private suspend fun show(s: ReportFlowState, ms: Long) {
        _state.value = s
        delay(ms)
        if (_state.value == s) _state.value = ReportFlowState.Idle
    }

    companion object {
        const val CHOOSE_TIMEOUT_MS = 10_000L
        const val UNDO_WINDOW_MS = 5_000L
        const val SENT_MS = 2_000L
        const val CANCELED_MS = 2_000L
        const val FAILED_MS = 3_000L
    }
}
