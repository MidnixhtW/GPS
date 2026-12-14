package org.privatenav.app.ui.preview

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.privatenav.app.AppGraph
import org.privatenav.app.routing.RouteHttpException
import org.privatenav.app.routing.RouteSource
import org.privatenav.app.routing.RouteSummary
import org.privatenav.core.format.Distances
import org.privatenav.core.geo.LatLng
import org.privatenav.core.hub.ReportType
import org.privatenav.core.places.Place
import org.privatenav.core.routing.RouteOptions
import org.privatenav.core.routing.ValhallaOptions
import org.privatenav.core.routing.closuresOn
import org.privatenav.core.routing.reportsOn
import kotlin.math.max
import kotlin.math.roundToInt

enum class PreviewError {
    SERVER_DIDNT_ANSWER, NO_ROUTE, NO_LOCATION, OUTSIDE_MAPS,

    /** On-device routing failed with this map (named in [PreviewUi.outsideMapsName]); points at Maps. */
    MAP_CANT_ROUTE,

    /** The on-device engine can't run on this phone. Nothing was sent. */
    ENGINE_UNAVAILABLE,

    /** On-device routing failed this once (named map); Try again. */
    LOCAL_FAILED,
}

data class RouteCardUi(
    val minutes: Int,
    val tag: String,
    val distanceText: String,
    val via: String?,
    val chips: List<String>,
    val summary: RouteSummary,
)

data class PreviewUi(
    val stops: List<Place>,
    val loading: Boolean = false,
    /** Routes are shown; reports and chips along them are still being fetched. */
    val refreshing: Boolean = false,
    val cards: List<RouteCardUi> = emptyList(),
    val selected: Int = 0,
    val outside: Boolean = false,
    /** The server whose area the selected route leaves (for "Part of this trip is outside <name>'s area"). */
    val outsideOf: String? = null,
    /** The outside-the-area routes come from a map on this phone, so only reports and traffic stop at the edge. */
    val outsideLocal: Boolean = false,
    val error: PreviewError? = null,
    /** The map named by OUTSIDE_MAPS and MAP_CANT_ROUTE. */
    val outsideMapsName: String? = null,
    /** A full server whose area holds the start, offered by tap when the maps can't route ("Route with {server} instead"). */
    val serverInstead: String? = null,
    /** Its disclosure is showing; nothing is sent until the user accepts it. */
    val serverDisclosure: Boolean = false,
    val options: RouteOptions = RouteOptions(),
)

class RoutePreviewViewModel(
    private val graph: AppGraph,
    private val routeSource: RouteSource,
    destination: Place,
    private val onGo: (RouteSummary, List<Place>) -> Unit,
    private val here: suspend () -> LatLng? = { graph.gps.lastFix ?: graph.gps.lastLocation()?.let { LatLng(it.latitude, it.longitude) } },
) : ViewModel() {
    private val _state = MutableStateFlow(
        PreviewUi(
            stops = graph.tripStops.value.takeIf { it.lastOrNull() == destination } ?: listOf(destination),
            options = graph.settings.value.routeOptions,
        ),
    )
    val state: StateFlow<PreviewUi> = _state.asStateFlow()

    val serverName: String? get() = graph.serverRepository.registry.value.primary?.info?.name

    /** The Units setting, for copy that names a distance. */
    val units: StateFlow<org.privatenav.core.settings.Units> = graph.settings
        .map { it.units }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, graph.settings.value.units)

    init {
        // A new trip: report-tile decoys are drawn afresh and then kept for the whole trip (privacy rule 3).
        graph.reportRepository.beginTrip()
        // A server the user tapped for the last trip is never used for this one without a new tap.
        graph.routeProvider.endServerTrip()
    }

    private var offered: org.privatenav.core.server.Server? = null

    /** "Route with {server} instead": shows what the server sees first. */
    fun askServerInstead() {
        if (offered != null) _state.value = _state.value.copy(serverDisclosure = true)
    }

    fun cancelServerInstead() {
        _state.value = _state.value.copy(serverDisclosure = false)
    }

    /** The user accepted the disclosure: this trip routes with that server where the maps can't. */
    fun confirmServerInstead() {
        val s = offered ?: return
        graph.routeProvider.useServerForTrip(s)
        _state.value = _state.value.copy(serverDisclosure = false, serverInstead = null)
        load()
    }

    /** The full server whose area holds the start (v1's rule), if any: only ever offered, never used on its own. */
    private fun offerServer(from: LatLng?) {
        offered = from?.let { p -> graph.serverRepository.registry.value.fullServerFor(p) }
        _state.value = _state.value.copy(serverInstead = offered?.info?.name)
    }

    private var job: Job? = null
    private var started = false

    /** Loads routes once (the screen calls this; later changes re-route by themselves). */
    fun start() {
        if (started) return
        started = true
        load()
    }

    fun load() {
        job?.cancel()
        job = viewModelScope.launch { route() }
    }

    /** The routes shown came from a map on this phone: rerouting then works up to the map's edge, not the hub's. */
    private var routedLocally = false

    private suspend fun route() {
        _state.value = _state.value.copy(loading = true, error = null, serverInstead = null, serverDisclosure = false)
        val from = here()
        if (from == null) {
            _state.value = _state.value.copy(loading = false, cards = emptyList(), error = PreviewError.NO_LOCATION)
            return
        }
        val stops = _state.value.stops.map { it.at }
        graph.closures.value = emptyList()
        try {
            // A trip one pack holds is routed on the phone, unless the user tapped a server for it (spec §7.3).
            routedLocally = graph.routeProvider.serverForTrip == null && graph.packManager.registry.value.packForTrip(listOf(from) + stops) != null
            var routes = routeSource.routes(from, stops)
            if (routes.isEmpty()) return fail(PreviewError.NO_ROUTE)
            // Routes first; reports and chips follow, so a slow hub never holds the routes back.
            show(routes)
            _state.value = _state.value.copy(refreshing = true)
            routes.forEach { graph.reportRepository.refreshForRoute(it.line) }
            val fastest = routes.minBy { it.durationS }
            val closures = closuresOn(fastest.line, graph.reportRepository.reports.value)
            if (closures.isNotEmpty()) {
                graph.closures.value = closures
                val second = routeSource.routes(from, stops)
                if (second.isNotEmpty()) {
                    routes = second
                    show(routes)
                    routes.forEach { graph.reportRepository.refreshForRoute(it.line) }
                }
            }
            show(routes, keepSelection = true)
            _state.value = _state.value.copy(refreshing = false)
        } catch (e: CancellationException) {
            throw e
        } catch (_: org.privatenav.app.routing.OutsideMapsException) {
            // Spec §7.3: no pack holds the whole trip and no full server covers it. Nothing was sent.
            val packs = graph.packManager.registry.value
            val name = (packs.packAt(from) ?: packs.packs.firstOrNull())?.manifest?.name
            _state.value = _state.value.copy(loading = false, refreshing = false, cards = emptyList(), error = PreviewError.OUTSIDE_MAPS, outsideMapsName = name)
        } catch (e: org.privatenav.app.routing.LocalRoutingUnavailableException) {
            // Nothing was sent. A pack that failed its probe at install is the map's fault; otherwise the engine's.
            if (e.pack.routingBroken) failLocal(e.pack, PreviewError.MAP_CANT_ROUTE) else fail(PreviewError.ENGINE_UNAVAILABLE)
            offerServer(from)
        } catch (_: org.privatenav.app.routing.EngineUnavailableException) {
            fail(PreviewError.ENGINE_UNAVAILABLE)
            offerServer(from)
        } catch (e: org.privatenav.app.routing.LocalRoutingException) {
            failLocal(e.pack, PreviewError.LOCAL_FAILED)
        } catch (_: org.privatenav.app.routing.EngineRouteException) {
            // The on-device engine answered: there is no route (for instance Valhalla's 442).
            fail(PreviewError.NO_ROUTE)
        } catch (e: RouteHttpException) {
            // Only "bad request" / "not found" mean there is no route; 429 and 5xx mean the server didn't answer.
            fail(if (e.code == 400 || e.code == 404) PreviewError.NO_ROUTE else PreviewError.SERVER_DIDNT_ANSWER)
        } catch (_: Exception) {
            fail(PreviewError.SERVER_DIDNT_ANSWER)
        }
    }

    private fun failLocal(pack: org.privatenav.core.pack.InstalledPack?, error: PreviewError) {
        _state.value = _state.value.copy(
            loading = false, refreshing = false, cards = emptyList(), error = error,
            outsideMapsName = pack?.manifest?.name,
        )
    }

    private fun fail(e: PreviewError) {
        _state.value = _state.value.copy(loading = false, refreshing = false, cards = emptyList(), error = e)
    }

    private fun show(routes: List<RouteSummary>, keepSelection: Boolean = false) {
        val reports = graph.reportRepository.reports.value
        val units = graph.settings.value.units
        val sorted = routes.sortedBy { it.durationS }.take(3)
        val m0 = minutes(sorted.first().durationS)
        val cards = sorted.mapIndexed { i, r ->
            val m = minutes(r.durationS)
            RouteCardUi(
                minutes = m,
                tag = if (i == 0) "Fastest" else "+${max(0, m - m0)} min",
                distanceText = Distances.short(r.distanceM, units),
                via = r.viaName,
                chips = chips(reportsOn(r.line, reports)),
                summary = r,
            )
        }
        val selected = if (keepSelection) _state.value.selected.coerceIn(0, cards.size - 1) else 0
        _state.value = _state.value.copy(loading = false, cards = cards, selected = selected, error = null)
        updateOutside()
    }

    /** "Outside" means outside every saved server's area (their union); the banner names the area it leaves. */
    private fun updateOutside() {
        val s = _state.value
        val line = s.cards.getOrNull(s.selected)?.summary?.line
        val registry = graph.serverRepository.registry.value
        val coverage = registry.coverage
        val outside = line != null && coverage != null && coverage.fractionOutside(line) > 0.0
        var leaving: String? = null
        if (outside && line != null) {
            var d = 0.0
            var last: String? = null
            while (d <= line.lengthM) {
                val here = registry.serverFor(line.pointAt(d))
                if (here == null) { leaving = last; break }
                last = here.info.name
                d += 100.0
            }
        }
        _state.value = s.copy(outside = outside, outsideOf = leaving ?: registry.primary?.info?.name, outsideLocal = routedLocally)
    }

    fun select(i: Int) {
        if (i !in _state.value.cards.indices) return
        _state.value = _state.value.copy(selected = i)
        updateOutside()
    }

    fun addStop(p: Place) {
        val s = _state.value.stops
        if (s.size >= ValhallaOptions.MAX_STOPS) return
        _state.value = _state.value.copy(stops = s.dropLast(1) + p + s.last())
        load()
    }

    fun moveStop(from: Int, to: Int) {
        val s = _state.value.stops.toMutableList()
        if (from !in s.indices || to !in s.indices || from == to) return
        s.add(to, s.removeAt(from))
        _state.value = _state.value.copy(stops = s)
        load()
    }

    fun removeStop(i: Int) {
        val s = _state.value.stops
        if (s.size <= 1 || i !in s.indices) return
        _state.value = _state.value.copy(stops = s.filterIndexed { j, _ -> j != i })
        load()
    }

    /** Saves the avoid options and routes again with them. */
    fun setOptions(o: RouteOptions) {
        _state.value = _state.value.copy(options = o)
        job?.cancel()
        job = viewModelScope.launch {
            graph.settingsStore.update { it.copy(routeOptions = o) }
            graph.settings.first { it.routeOptions == o }
            route()
        }
    }

    /** Asks search for another stop. */
    fun requestStop() {
        graph.stopPicker.value = { p -> addStop(p) }
    }

    fun go() {
        val s = _state.value
        val card = s.cards.getOrNull(s.selected) ?: return
        // A new trip replaces any ended one: its "Trip ended [Resume]" must not come back later (audit R1).
        graph.endedTrip.value = null
        graph.tripStops.value = s.stops
        onGo(card.summary, s.stops)
    }

    companion object {
        fun minutes(durationS: Double): Int = max(1, (durationS / 60.0).roundToInt())

        fun chips(counts: Map<ReportType, Int>): List<String> {
            if (counts.isEmpty()) return listOf("No reports.")
            return ReportType.entries.mapNotNull { t ->
                val n = counts[t] ?: return@mapNotNull null
                when (t) {
                    ReportType.CRASH -> if (n == 1) "1 crash reported" else "$n crashes reported"
                    ReportType.POLICE -> "Police reported"
                    ReportType.HAZARD -> if (n == 1) "1 hazard reported" else "$n hazards reported"
                    ReportType.CLOSED -> "Road closed"
                    ReportType.CONSTRUCTION -> "Construction"
                    ReportType.STALLED -> if (n == 1) "Stalled car reported" else "$n stalled cars reported"
                }
            }
        }
    }
}
