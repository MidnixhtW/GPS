package org.privatenav.app.routing

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.stateIn
import org.privatenav.app.AppGraph
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline
import org.privatenav.core.speeds.Fix
import uniffi.ferrostar.TripState

/** The trip being driven (production: Ferrostar; tests: driven by hand). */
interface DriveSource {
    val drive: StateFlow<DriveState>
    val fixes: Flow<Fix>
    /** The route currently followed (changes on reroute or switch). */
    val routeLine: StateFlow<Polyline?>
    /** Stops not reached yet, final destination last. */
    fun remainingStops(): List<LatLng>
    fun replace(route: RouteSummary)
    fun stop()
}

class EngineDriveSource(private val graph: AppGraph, scope: CoroutineScope) : DriveSource {
    private val engine = graph.navigationEngine

    override val drive: StateFlow<DriveState> = engine.viewModel.navigationUiState
        .map { it.toDriveState(graph.settings.value.units) }
        .stateIn(scope, SharingStarted.Eagerly, DriveState())

    override val fixes: Flow<Fix> = drive
        .mapNotNull { d ->
            val at = d.position ?: return@mapNotNull null
            Fix(at, d.speedKmh?.div(3.6), d.courseDeg, d.accuracyM ?: 100.0, d.fixTimeMs ?: graph.nowMs())
        }
        .distinctUntilChanged { a, b -> a.timeMs == b.timeMs && a.at == b.at }

    override val routeLine: StateFlow<Polyline?> = engine.viewModel.navigationUiState
        .map { s -> s.routeGeometry?.takeIf { it.size >= 2 }?.let { g -> Polyline(g.map { it.toLatLng() }) } }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, null)

    override fun remainingStops(): List<LatLng> =
        (engine.core.state.value.tripState as? TripState.Navigating)?.remainingWaypoints?.map { it.coordinate.toLatLng() }
            ?: graph.tripStops.value.map { it.at }

    override fun replace(route: RouteSummary) = engine.replace(route)

    override fun stop() = engine.stop()
}
