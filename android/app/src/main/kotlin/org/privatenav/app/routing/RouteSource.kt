package org.privatenav.app.routing

import android.location.Location
import android.location.LocationManager
import org.privatenav.app.AppGraph
import org.privatenav.core.geo.LatLng

/** Where route alternatives come from (production: Ferrostar via the user's server; tests: a fake). */
interface RouteSource {
    suspend fun routes(from: LatLng, stops: List<LatLng>): List<RouteSummary>
}

class EngineRouteSource(private val graph: AppGraph) : RouteSource {
    override suspend fun routes(from: LatLng, stops: List<LatLng>): List<RouteSummary> {
        val fix = graph.gps.lastLocation()?.takeIf { it.latitude == from.lat && it.longitude == from.lon }
            ?: Location(LocationManager.GPS_PROVIDER).apply {
                latitude = from.lat
                longitude = from.lon
                time = graph.nowMs()
            }
        return graph.navigationEngine.routes(fix, stops)
    }
}
