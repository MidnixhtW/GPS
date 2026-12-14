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
import org.privatenav.core.poi.Poi
import org.privatenav.core.poi.PoiFetch
import org.privatenav.core.server.ServerHealth
import org.privatenav.core.speeds.TrafficLine
import kotlin.random.Random

/**
 * Reports near the user, fetched one zoom-12 tile per request (never by route shape).
 * Route refreshes add decoy tiles; viewport refreshes don't (the tile server already sees the viewport).
 * Decoys are drawn once per trip ([beginTrip]) and reused by every later refresh of that trip, so two
 * refreshes can't be intersected to recover the route (privacy rule 3). When the server publishes speeds,
 * [routeTraffic] is asked for the same planned tiles, in the same order, so traffic follows the same pattern.
 */
class ReportRepository(
    private val hub: () -> HubClient?,
    private val health: ServerHealth,
    private val nowMs: () -> Long,
    private val random: Random,
    private val maxAgeMs: Long = 180_000,
    private val routeTraffic: (suspend (Tile12) -> List<TrafficLine>)? = null,
    /** Places (fuel, charging, parking, cameras) for one planned tile; asked for the same tiles as reports. */
    private val routePlaces: (suspend (Tile12) -> PoiFetch)? = null,
) {
    private data class TileResult(val fetchedMs: Long, val reports: List<Report>)

    private val mutex = Mutex()
    private val tiles = HashMap<Tile12, TileResult>()
    private val own = LinkedHashMap<String, Report>()

    private val _reports = MutableStateFlow<List<Report>>(emptyList())
    val reports: StateFlow<List<Report>> = _reports.asStateFlow()
    private val _ownIds = MutableStateFlow<Set<String>>(emptySet())
    val ownIds: StateFlow<Set<String>> = _ownIds.asStateFlow()

    private val decoys = ArrayList<Tile12>()
    private val trafficTiles = HashMap<Tile12, TileTraffic>()
    private data class TileTraffic(val fetchedMs: Long, val lines: List<TrafficLine>)

    private val _traffic = MutableStateFlow<List<TrafficLine>>(emptyList())
    /** Traffic on the tiles of the current trip's route plan (route tiles plus decoys). */
    val traffic: StateFlow<List<TrafficLine>> = _traffic.asStateFlow()

    private val placeTiles = HashMap<Tile12, List<Poi>>()
    private val _places = MutableStateFlow<List<Poi>>(emptyList())
    /** Places on the tiles of the current trip's route plan (route tiles plus decoys). Cleared by [beginTrip]. */
    val places: StateFlow<List<Poi>> = _places.asStateFlow()

    /** Starts a new trip: forgets the decoys, route traffic and places of the previous one. */
    fun beginTrip() {
        synchronized(decoys) { decoys.clear() }
        synchronized(trafficTiles) { trafficTiles.clear() }
        _traffic.value = emptyList()
        synchronized(placeTiles) { placeTiles.clear() }
        _places.value = emptyList()
    }

    suspend fun refreshForRoute(route: Polyline) {
        val routeTiles = Tile12.along(route)
        if (routeTiles.isEmpty()) return
        val need = TilePlanner.decoyCount(routeTiles.size)
        val chosen = synchronized(decoys) {
            if (decoys.size < need) {
                decoys += TilePlanner.decoyCandidates(routeTiles, decoys.toSet(), random).take(need - decoys.size)
            }
            decoys.filter { it !in routeTiles }.take(need)
        }
        val planned = (routeTiles.toList().sortedWith(compareBy({ it.x }, { it.y })) + chosen).shuffled(random)
        fetch(planned)
        routeTraffic?.let { fetchTraffic(planned, it) }
        routePlaces?.let { fetchPlaces(planned, it) }
    }

    /**
     * Place tiles never change within a map version, so each planned tile is kept once found, for this trip only.
     * A bad tile is skipped and asked again next refresh; an unreachable server stops the loop, as for reports.
     */
    private suspend fun fetchPlaces(planned: List<Tile12>, get: suspend (Tile12) -> PoiFetch) {
        for (tile in planned) {
            if (synchronized(placeTiles) { tile in placeTiles }) continue
            when (val r = get(tile)) {
                is PoiFetch.Found -> synchronized(placeTiles) { placeTiles[tile] = r.places }
                PoiFetch.Bad -> continue
                PoiFetch.Unreachable -> break
            }
        }
        _places.value = synchronized(placeTiles) { placeTiles.values.flatten().distinct() }
    }

    private suspend fun fetchTraffic(planned: List<Tile12>, get: suspend (Tile12) -> List<TrafficLine>) {
        for (tile in planned) {
            val cached = synchronized(trafficTiles) { trafficTiles[tile] }
            if (cached != null && nowMs() - cached.fetchedMs < maxAgeMs) continue
            try {
                val lines = get(tile)
                synchronized(trafficTiles) { trafficTiles[tile] = TileTraffic(nowMs(), lines) }
            } catch (e: HubException) {
                if (e.kind == HubException.Kind.UNREACHABLE || e.kind == HubException.Kind.RATE_LIMITED) break
            }
        }
        val now = nowMs()
        _traffic.value = synchronized(trafficTiles) {
            trafficTiles.entries.removeAll { now - it.value.fetchedMs > KEEP_TILE_MS }
            trafficTiles.values.flatMap { it.lines }
        }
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
