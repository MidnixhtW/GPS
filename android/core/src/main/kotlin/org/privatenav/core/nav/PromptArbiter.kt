package org.privatenav.core.nav

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.privatenav.core.hub.Report

enum class PromptKind(val priority: Int) { LEFT_AREA(3), STILL_THERE(2), FASTER_ROUTE(1) }

enum class FasterReason { CLOSURE, CRASH, TRAFFIC }

/** Opaque handle for an offered route; the app maps it to its own route object. */
data class RouteChoice(val id: String)

sealed interface Prompt {
    val kind: PromptKind
    val subject: String

    data class LeftArea(val serverName: String) : Prompt {
        override val kind get() = PromptKind.LEFT_AREA
        override val subject get() = "left-area"
    }

    data class StillThere(val report: Report, val reportAlongM: Double) : Prompt {
        override val kind get() = PromptKind.STILL_THERE
        override val subject get() = report.id
    }

    data class FasterRoute(val route: RouteChoice, val savesMin: Int, val reason: FasterReason) : Prompt {
        override val kind get() = PromptKind.FASTER_ROUTE
        override val subject get() = route.id
    }
}

/**
 * One driving prompt at a time, in one spot. Priority: left area > still there > faster route. Nothing new
 * is shown within [quietBeforeManeuverM] of a maneuver. A shown prompt isn't preempted, except by
 * LEFT_AREA. A waiting "Still there?" whose report is already behind is dropped. A prompt with no answer
 * for [timeoutMs] closes; closing sends nothing and keeps the route.
 */
class PromptArbiter(
    private val nowMs: () -> Long,
    private val timeoutMs: Long = 10_000,
    private val quietBeforeManeuverM: Double = 300.0,
) {
    private val _current = MutableStateFlow<Prompt?>(null)
    val current: StateFlow<Prompt?> = _current.asStateFlow()

    /** When the current prompt was shown (for a countdown), or null. */
    var shownAtMs: Long? = null
        private set

    private val waiting = ArrayList<Prompt>()

    @Synchronized fun offer(p: Prompt) {
        val dup = { q: Prompt -> q.kind == p.kind && q.subject == p.subject }
        if (_current.value?.let(dup) == true || waiting.any(dup)) return
        waiting += p
    }

    @Synchronized fun answer() {
        _current.value = null
        shownAtMs = null
    }

    @Synchronized fun clear() {
        waiting.clear()
        answer()
    }

    /** Removes waiting and shown prompts of [kind] (e.g. a LeftArea notice once back inside). */
    @Synchronized fun withdraw(kind: PromptKind) {
        waiting.removeAll { it.kind == kind }
        if (_current.value?.kind == kind) answer()
    }

    @Synchronized fun tick(distanceToManeuverM: Double?, alongM: Double?) {
        if (alongM != null) waiting.removeAll { it is Prompt.StillThere && it.reportAlongM < alongM }
        val shown = _current.value
        val shownAt = shownAtMs
        if (shown != null && shownAt != null && nowMs() - shownAt >= timeoutMs) answer()
        if (distanceToManeuverM != null && distanceToManeuverM < quietBeforeManeuverM) return
        val next = waiting.maxByOrNull { it.kind.priority } ?: return
        val cur = _current.value
        if (cur == null || (next.kind == PromptKind.LEFT_AREA && cur.kind != PromptKind.LEFT_AREA)) {
            waiting.remove(next)
            _current.value = next
            shownAtMs = nowMs()
        }
    }
}
