package org.privatenav.app.ui.map

import android.location.Location
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.privatenav.app.AppGraph
import org.privatenav.app.R
import org.privatenav.app.location.LocationAccess
import org.privatenav.app.location.LocationPermission
import org.privatenav.core.geo.BBox
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Tile12
import org.privatenav.core.hub.HubException
import org.privatenav.core.hub.Report
import org.privatenav.core.speeds.TrafficLine
import org.privatenav.core.speeds.trafficLines

/** A quiet card above the bottom controls, each shown once; neither contacts anyone by itself. */
sealed interface MapNotice {
    /** v1.1 users after the update (spec §10): servers saved, no map yet. */
    data class Migration(val mapName: String) : MapNotice
    /** The map is more than 60 days old, computed on the phone (spec §6.6, §7.8). */
    data class Stale(val mapName: String, val month: String) : MapNotice
}

data class MapUiState(
    val serverName: String?,
    val reachable: Boolean,
    val hasLocation: Boolean,
    val gpsOn: Boolean,
    val reports: List<Report>,
    val traffic: List<TrafficLine>,
    val selected: Report?,
    val ownIds: Set<String>,
    val insideCoverage: Boolean,
    val tripEnded: Boolean,
    val toast: String?,
    /** Only approximate location is granted: say precise location is needed (audit R5). */
    val approximateOnly: Boolean = false,
    /** The saved parking spot (this phone only), and whether its sheet is open. */
    val parkingSpot: org.privatenav.core.places.ParkingSpot? = null,
    val parkingOpen: Boolean = false,
    /** Where Directions to the spot goes, for the sheet's note; null when nothing can route it (no server named). */
    val parkingNote: ParkingNote? = null,
    /** A server is saved (every saved server is a hub, spec §7.3). Without one: no Report button or traffic (§7.8). */
    val hubConfigured: Boolean = true,
    /** The installed map the chip names ("Georgia map, on this phone"); null with none (the v1 server chip). */
    val packName: String? = null,
    val notice: MapNotice? = null,
)

/** The parking sheet's note: a map on this phone holds the spot, or Directions sends it to a full server. */
enum class ParkingNote { ON_PHONE, SERVER }

class MapViewModel(
    private val graph: AppGraph,
    private val debounceMs: Long = 1_000,
    private val toastMs: Long = 3_000,
    private val player: org.privatenav.app.voice.ClipPlayer = graph.clipPlayer,
) : ViewModel() {
    /** One-tap reporting at the last fix; the tone is skipped when voice is off. */
    val report = org.privatenav.app.ui.report.ReportController(
        graph, viewModelScope,
        position = { graph.gps.lastFix },
        tone = {
            if (graph.settings.value.voiceMode != org.privatenav.core.voice.VoiceMode.OFF) player.play(listOf("report_sent_tone"))
        },
    )

    private val local = MutableStateFlow(Local())

    private data class Local(
        val traffic: List<TrafficLine> = emptyList(),
        val selected: Report? = null,
        val toast: String? = null,
        val permission: Boolean = false,
        val approximate: Boolean = false,
        val position: LatLng? = null,
        val parkingOpen: Boolean = false,
        val notice: MapNotice? = null,
    )

    /** The phone's GPS position while the map is shown; never sent anywhere by this screen. */
    private val _location = MutableStateFlow<Location?>(null)
    val location: StateFlow<Location?> = _location.asStateFlow()

    private val infra = combine(
        graph.serverRepository.registry,
        graph.serverHealth.reachable,
        graph.gps.gpsEnabled,
        graph.endedTrip,
    ) { reg, reachable, gps, ended -> Infra(reg.primary?.info?.name, reg, reachable, gps, ended != null) }

    private data class Infra(
        val name: String?,
        val registry: org.privatenav.core.server.ServerRegistry,
        val reachable: Boolean,
        val gps: Boolean,
        val ended: Boolean,
    )

    private val reportsAndOwn = combine(graph.reportRepository.reports, graph.reportRepository.ownIds) { r, o -> r to o }

    /** The map under the last fix, else the last one used, else the first installed. */
    private val packs = combine(graph.packManager.registry, graph.settings) { reg, s -> reg to s.lastPackId }

    private fun parkingNote(reg: org.privatenav.core.pack.PackRegistry, servers: org.privatenav.core.server.ServerRegistry, at: LatLng) =
        when {
            reg.packAt(at) != null -> ParkingNote.ON_PHONE
            servers.servingAt(at) != null -> ParkingNote.SERVER
            else -> null
        }

    private fun packName(reg: org.privatenav.core.pack.PackRegistry, lastId: String?, at: LatLng?): String? =
        (at?.let { reg.packAt(it) } ?: reg.packs.firstOrNull { it.id == lastId } ?: reg.packs.firstOrNull())?.manifest?.name

    val state: StateFlow<MapUiState> = combine(
        infra,
        reportsAndOwn,
        local,
        graph.parkingSpot,
        packs,
    ) { i, (reports, own), l, parking, (reg, lastId) ->
        MapUiState(
            serverName = i.name,
            reachable = i.reachable,
            hasLocation = l.permission && i.gps,
            gpsOn = i.gps,
            reports = reports,
            traffic = l.traffic,
            selected = l.selected,
            ownIds = own,
            insideCoverage = l.position?.let { i.registry.covers(it) } ?: (i.registry.primary != null),
            tripEnded = i.ended,
            toast = l.toast,
            approximateOnly = l.approximate,
            parkingSpot = parking,
            parkingOpen = l.parkingOpen && parking != null,
            parkingNote = parking?.let { parkingNote(reg, i.registry, it.at) },
            hubConfigured = i.registry.servers.isNotEmpty(),
            packName = packName(reg, lastId, l.position),
            notice = l.notice,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, initial())

    private fun initial() = MapUiState(
        serverName = graph.serverRepository.registry.value.primary?.info?.name,
        reachable = true, hasLocation = false, gpsOn = false, reports = emptyList(), traffic = emptyList(),
        selected = null, ownIds = emptySet(), insideCoverage = true, tripEnded = false, toast = null,
        hubConfigured = graph.hasHub(),
        packName = packName(graph.packManager.registry.value, graph.settings.value.lastPackId, null),
    )

    private var viewportJob: Job? = null
    private var lastViewport: BBox? = null
    private var toastJob: Job? = null

    /** Records whether location permission is granted. Called by the screen. */
    fun onPermission(access: LocationAccess = LocationPermission.access(graph.app)) {
        graph.gps.refreshEnabled()
        local.value = local.value.copy(permission = access == LocationAccess.PRECISE, approximate = access == LocationAccess.APPROXIMATE)
    }

    /**
     * Follows the GPS while the caller runs: the screen calls this only while the map is on top and the app
     * is started, so the GPS listener is gone in the background and while another screen (search, preview,
     * navigation with its own listener) is shown.
     */
    suspend fun followGps() {
        local.first { it.permission }
        graph.gps.locationUpdates(1_000).collect { loc ->
            _location.value = loc
            local.value = local.value.copy(position = LatLng(loc.latitude, loc.longitude))
        }
    }

    /** "Not now" on a notice (it was already marked shown when it appeared). */
    fun dismissNotice() {
        local.value = local.value.copy(notice = null)
    }

    /** Decides once, from the saved settings (not defaults still loading), whether a notice shows; marks it shown. */
    private suspend fun pickNotice() {
        val s = graph.settingsStore.current()
        if (!s.onboarded) return
        val reg = graph.packManager.registry.value
        if (reg.packs.isEmpty()) {
            if (s.migrationCardShown || s.serverAddresses.isEmpty()) return
            val name = graph.packSnapshot.firstOrNull()?.name ?: return
            local.value = local.value.copy(notice = MapNotice.Migration(name))
            graph.settingsStore.update { it.copy(migrationCardShown = true) }
            return
        }
        val pack = reg.packs.firstOrNull { it.id == s.lastPackId } ?: reg.packs.maxBy { it.manifest.builtAt }
        val key = "${pack.id}@${pack.version}"
        if (s.staleNoticeShownFor == key) return
        val built = runCatching { java.time.Instant.parse(pack.manifest.builtAt).toEpochMilli() }.getOrNull() ?: return
        val now = graph.nowMs()
        if (now - built <= STALE_MS) return
        val month = org.privatenav.app.ui.maps.MapsFormat.month(pack.manifest.builtAt, now) ?: return
        local.value = local.value.copy(notice = MapNotice.Stale(pack.manifest.name, month))
        graph.settingsStore.update { it.copy(staleNoticeShownFor = key) }
    }

    init {
        viewModelScope.launch { pickNotice() }
        // "Trip ended [Resume]" lasts 8 s; after that the trip's stops are dropped from memory too.
        viewModelScope.launch {
            graph.endedTrip.collectLatest { ended ->
                if (ended != null) {
                    delay(RESUME_MS)
                    graph.endedTrip.value = null
                    graph.tripStops.value = emptyList()
                }
            }
        }
    }

    fun openParking() {
        local.value = local.value.copy(parkingOpen = true, selected = null)
    }

    fun closeParking() {
        local.value = local.value.copy(parkingOpen = false)
    }

    /** "Forget": deletes the spot's file on this phone. */
    fun forgetParking() {
        graph.forgetParking()
        local.value = local.value.copy(parkingOpen = false)
        toast(graph.app.getString(R.string.parking_forgotten))
    }

    /** "Directions": the spot as the trip's destination, for route preview. An ordinary route request. */
    fun parkingDirections(): org.privatenav.core.places.Place? {
        val spot = graph.parkingSpot.value ?: return null
        val place = org.privatenav.core.places.Place(
            "parking", graph.app.getString(R.string.parking_title), null, spot.at, org.privatenav.core.places.PlaceKind.RECENT,
        )
        local.value = local.value.copy(parkingOpen = false)
        graph.tripStops.value = listOf(place)
        return place
    }

    /** "Resume": the stops still ahead of the ended trip, for route preview. Null when it has expired. */
    fun resume(): org.privatenav.core.places.Place? {
        val stops = graph.endedTrip.value ?: return null
        graph.tripStops.value = stops
        graph.endedTrip.value = null
        return stops.lastOrNull()
    }

    /** Debounced: reports for the viewport and, when the server publishes segments, traffic for it. */
    fun onViewport(b: BBox) {
        lastViewport = b
        viewportJob?.cancel()
        viewportJob = viewModelScope.launch {
            delay(debounceMs)
            graph.reportRepository.refreshForViewport(b)
            refreshTraffic(b)
        }
    }

    private suspend fun refreshTraffic(b: BBox) {
        // No hub, no traffic colors (spec §7.8); the hub lookup below would find none anyway.
        if (!graph.hasHub()) return run { local.value = local.value.copy(traffic = emptyList()) }
        val tiles = Tile12.covering(b)
        if (tiles.size > MAX_TRAFFIC_TILES) return
        val at = local.value.position
        val lines = mutableListOf<TrafficLine>()
        for (t in tiles) {
            try {
                // From the pack covering the tile, else the server's segment tiles (spec §7.3).
                val segs = graph.segments(at, t)
                if (segs.isEmpty()) continue
                // Pack segments: speeds from the hub covering us; server segments: from that server (Task 40).
                val hub = graph.speedHub(at, t) ?: break
                val speeds = hub.speedsInTile(t)
                graph.onHubSpeeds(t, speeds)
                lines += trafficLines(segs, speeds)
            } catch (e: HubException) {
                if (e.kind == HubException.Kind.UNREACHABLE || e.kind == HubException.Kind.RATE_LIMITED) break
            }
        }
        local.value = local.value.copy(traffic = lines)
    }

    fun select(r: Report?) {
        local.value = local.value.copy(selected = r)
    }

    /** Answers "Still there?" for the selected report, once. */
    fun vote(stillThere: Boolean) {
        val r = local.value.selected ?: return
        local.value = local.value.copy(selected = null)
        viewModelScope.launch {
            val hub = graph.hubFor(r.at) ?: return@launch
            try {
                hub.vote(r.id, stillThere)
                toast(graph.app.getString(if (stillThere) R.string.thanks_still_there else R.string.thanks_gone))
            } catch (e: HubException) {
                // NOT_FOUND: the report is already gone; close silently. Other failures are not retried.
            }
        }
    }

    private fun toast(text: String) {
        toastJob?.cancel()
        local.value = local.value.copy(toast = text)
        toastJob = viewModelScope.launch {
            delay(toastMs)
            local.value = local.value.copy(toast = null)
        }
    }

    /** "Try again": re-checks the servers, then asks for reports again (success marks the server reachable). */
    fun retry() {
        viewModelScope.launch {
            graph.serverRepository.refresh()
            lastViewport?.let { graph.reportRepository.refreshForViewport(it) }
        }
    }

    fun dismissTripEnded() {
        graph.endedTrip.value = null
        graph.tripStops.value = emptyList()
    }

    companion object {
        const val MAX_TRAFFIC_TILES = 16
        const val RESUME_MS = 8_000L
        /** "More than 60 days old" (spec §6.6). */
        const val STALE_MS = 60L * 86_400_000
    }
}
