package org.privatenav.core.reports

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.privatenav.core.geo.BBox
import org.privatenav.core.geo.Polyline
import org.privatenav.core.geo.Tile12
import org.privatenav.core.hub.HubClient
import org.privatenav.core.hub.HubException
import org.privatenav.core.hub.Report
import org.privatenav.core.hub.ReportType
import org.privatenav.core.server.ServerHealth
import kotlin.random.Random

/**
 * Reports near the user, fetched one zoom-12 tile per request (never by route shape).
 * Route refreshes add decoy tiles; viewport refreshes don't (the tile server already sees the viewport).
 */
class ReportRepository(
    private val hub: () -> HubClient?,
    private val health: ServerHealth,
    private val nowMs: () -> Long,
    private val random: Random,
    private val maxAgeMs: Long = 180_000,
) {
    private data class TileResult(val fetchedMs: Long, val reports: List<Report>)

    private val mutex = Mutex()
    private val tiles = HashMap<Tile12, TileResult>()
    private val own = LinkedHashMap<String, Report>()

    private val _reports = MutableStateFlow<List<Report>>(emptyList())
    val reports: StateFlow<List<Report>> = _reports.asStateFlow()
    private val _ownIds = MutableStateFlow<Set<String>>(emptySet())
    val ownIds: StateFlow<Set<String>> = _ownIds.asStateFlow()

    suspend fun refreshForRoute(route: Polyline) {
        fetch(TilePlanner.withDecoys(Tile12.along(route), random))
    }

    suspend fun refreshForViewport(view: BBox) {
        val t = Tile12.covering(view)
        if (t.size > MAX_VIEWPORT_TILES) return
        fetch(t)
    }

    fun addOwn(report: Report) {
        synchronized(own) { own[report.id] = report }
        publish()
    }

    fun clear() {
        synchronized(own) { own.clear() }
        synchronized(tiles) { tiles.clear() }
        publish()
    }

    private suspend fun fetch(planned: List<Tile12>) = mutex.withLock {
        val client = hub() ?: return@withLock
        for (tile in planned) {
            val cached = synchronized(tiles) { tiles[tile] }
            if (cached != null && nowMs() - cached.fetchedMs < maxAgeMs) continue
            try {
                val result = client.reportsInTile(tile)
                synchronized(tiles) { tiles[tile] = TileResult(nowMs(), result) }
                health.onSuccess()
            } catch (e: HubException) {
                when (e.kind) {
                    HubException.Kind.UNREACHABLE -> { health.onFailure(); break }
                    HubException.Kind.RATE_LIMITED -> break
                    else -> health.onSuccess()
                }
            }
        }
        publish()
    }

    private fun publish() {
        val now = nowMs()
        val nowMinute = now / 60_000
        val merged = LinkedHashMap<String, Report>()
        synchronized(tiles) {
            tiles.entries.removeAll { now - it.value.fetchedMs > KEEP_TILE_MS }
            tiles.values.forEach { r -> r.reports.forEach { merged[it.id] = it } }
        }
        synchronized(own) {
            own.values.removeAll { nowMinute - it.createdMinute >= ttlMinutes(it.type) }
            own.values.forEach { merged.putIfAbsent(it.id, it) }
            _ownIds.value = own.keys.toSet()
        }
        _reports.value = merged.values.toList()
    }

    companion object {
        const val MAX_VIEWPORT_TILES = 16
        /** Tile results older than this are no longer shown (a refresh fetches them again). */
        const val KEEP_TILE_MS = 15 * 60_000L

        fun ttlMinutes(type: ReportType): Long = when (type) {
            ReportType.CLOSED, ReportType.CONSTRUCTION -> 240
            else -> 120
        }
    }
}
