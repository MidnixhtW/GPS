package org.privatenav.core.speeds

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.privatenav.core.hub.HubException
import org.privatenav.core.hub.SpeedItem
import kotlin.random.Random

/**
 * Privacy rule 5: each speed item is its own request, sent 30 s to 5 min (uniform) after the segment was
 * passed, never for a segment entered within the first 500 m of a trip or passed within its last 500 m
 * (an item waits until 500 m more have been driven, so it can leave up to 15 min later), dropped (never queued for later) when it can't be
 * sent: sharing off, outside coverage, not navigating, send failure, or older than the hub's 15 min window. An item
 * is the segment's stable key and the speed; a segment without a key is never sent.
 *
 * A hub from before v2 (one whose info lacks `features.speeds`, see [takesKeys]) answers a key item with 400
 * ([HubException.Kind.REJECTED], spec §10): from then on nothing more is sent to that hub until the next trip, so an
 * old hub costs one refused request per trip. A v2 hub refuses single items for its own reasons ("unknown segment"
 * for a key from a pack version it lacks, "speed rejected" above the road-class cap): that drops the one item only.
 * Rate limits and unreachable hubs drop only the one item too.
 */
class SpeedUploadQueue(
    private val scope: CoroutineScope,
    private val random: Random,
    private val nowMs: () -> Long,
    private val canSend: () -> Boolean,
    /** True when the hub at the given address publishes `features.speeds` (a v2 hub that takes key items). */
    private val takesKeys: (String?) -> Boolean = { false },
    /** Sends one item to the server at the given address (the one whose area covered the segment). */
    private val send: suspend (SpeedItem, String?) -> Unit,
) {
    private val odometer = MutableStateFlow(0.0)
    private val jobs = LinkedHashSet<Job>()
    private val stopped = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val pendingFor = HashMap<Job, String>() // guarded by jobs

    /** True once the hub at [server] refused a key item this trip (see the class comment). */
    fun stoppedForTrip(server: String?): Boolean = stopped.contains(server ?: NO_SERVER)

    internal val trackedJobs: Int get() = synchronized(jobs) { jobs.size + pendingFor.size }

    val pendingCount: Int get() = synchronized(jobs) { jobs.count { it.isActive } }

    fun tripStarted() {
        dropAll()
        stopped.clear()
        odometer.value = 0.0
    }

    fun onOdometer(meters: Double) {
        odometer.value = meters
    }

    fun onCompleted(c: CompletedSegment) {
        if (c.enteredAtOdometerM < TRIP_TRIM_M) return
        // Only keys go on the wire (spec §6.4). A segment without one (an old full server's tiles) is never sent.
        val key = c.key?.takeIf(SegmentKey::isValid) ?: return
        if (stoppedForTrip(c.server)) return
        val dueMs = c.passedAtMs + random.nextLong(MIN_DELAY_MS, MAX_DELAY_MS + 1)
        val job = scope.launch {
            delay((dueMs - nowMs()).coerceAtLeast(0))
            val remaining = c.passedAtMs + MAX_AGE_MS - nowMs()
            if (remaining <= 0) return@launch
            withTimeoutOrNull(remaining) { odometer.first { it - c.passedAtOdometerM >= TRIP_TRIM_M } } ?: return@launch
            if (nowMs() - c.passedAtMs > MAX_AGE_MS || !canSend() || stoppedForTrip(c.server)) return@launch
            try {
                send(SpeedItem(key, c.speedKmh), c.server)
            } catch (e: CancellationException) {
                throw e
            } catch (e: HubException) {
                // Dropped: never retried, never queued. A v1 hub refusing a key item can't take any: stop for this trip.
                if (e.kind == HubException.Kind.REJECTED && !takesKeys(c.server)) stopForTrip(c.server)
            } catch (_: Exception) {
                // Dropped: never retried, never queued.
            }
        }
        synchronized(jobs) {
            jobs.removeAll { !it.isActive }
            jobs += job
            pendingFor[job] = c.server ?: NO_SERVER
        }
        // Registered after the bookkeeping: on a job that already finished it runs at once, so nothing stays tracked.
        job.invokeOnCompletion { synchronized(jobs) { jobs.remove(job); pendingFor.remove(job) } }
    }

    fun tripEnded() = dropAll()

    private fun stopForTrip(server: String?) {
        val name = server ?: NO_SERVER
        stopped += name
        // Items already waiting for that hub are dropped now.
        val waiting = synchronized(jobs) { pendingFor.filterValues { it == name }.keys.toList() }
        waiting.forEach { it.cancel() }
    }

    private fun dropAll() {
        val all = synchronized(jobs) { jobs.toList().also { jobs.clear(); pendingFor.clear() } }
        all.forEach { it.cancel() }
    }

    companion object {
        const val TRIP_TRIM_M = 500.0
        const val MIN_DELAY_MS = 30_000L
        const val MAX_DELAY_MS = 300_000L
        const val MAX_AGE_MS = 900_000L
        private const val NO_SERVER = ""
    }
}
