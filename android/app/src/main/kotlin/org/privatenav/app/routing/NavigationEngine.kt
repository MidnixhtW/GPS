package org.privatenav.app.routing

import android.content.Context
import android.location.Location
import com.stadiamaps.ferrostar.composeui.notification.DefaultForegroundNotificationBuilder
import com.stadiamaps.ferrostar.core.AlternativeRouteProcessor
import com.stadiamaps.ferrostar.core.CorrectiveAction
import com.stadiamaps.ferrostar.core.DefaultNavigationViewModel
import com.stadiamaps.ferrostar.core.FerrostarCore
import com.stadiamaps.ferrostar.core.RouteDeviationHandler
import com.stadiamaps.ferrostar.core.SpokenInstructionObserver
import com.stadiamaps.ferrostar.core.annotation.valhalla.valhallaExtendedOSRMAnnotationPublisher
import com.stadiamaps.ferrostar.core.http.OkHttpClientProvider.Companion.toOkHttpClientProvider
import com.stadiamaps.ferrostar.core.location.toUserLocation
import com.stadiamaps.ferrostar.core.service.FerrostarForegroundServiceManager
import okhttp3.OkHttpClient
import org.privatenav.app.location.GpsLocationProvider
import org.privatenav.core.geo.LatLng
import uniffi.ferrostar.CourseFiltering
import uniffi.ferrostar.NavigationControllerConfig
import uniffi.ferrostar.RouteDeviation
import uniffi.ferrostar.RouteDeviationTracking
import uniffi.ferrostar.TripState
import uniffi.ferrostar.WaypointAdvanceMode
import uniffi.ferrostar.stepAdvanceDistanceEntryAndExit
import uniffi.ferrostar.stepAdvanceDistanceToEndOfStep

/**
 * Ferrostar wired to [routes]: on the phone inside a pack, else the user's full server (spec §7.3). Rerouting after a
 * deviation happens only where a route could come from ([insideCoverage]: a pack's routing area or a full server's area) and where [routes] allows it; faster routes are never
 * switched to silently (they're offered by the trip logic).
 */
class NavigationEngine(
    context: Context,
    http: OkHttpClient,
    private val location: GpsLocationProvider,
    private val routes: SwitchingRouteProvider,
    private val insideCoverage: () -> Boolean,
) {
    val core: FerrostarCore = FerrostarCore(
        customRouteProvider = routes,
        httpClient = http.toOkHttpClientProvider(),
        locationProvider = location,
        navigationControllerConfig = NavigationControllerConfig(
            WaypointAdvanceMode.WaypointWithinRange(100.0),
            stepAdvanceDistanceEntryAndExit(30u, 5u, 32u),
            stepAdvanceDistanceToEndOfStep(10u, 32u),
            RouteDeviationTracking.StaticThreshold(15u, 50.0),
            CourseFiltering.SNAP_TO_ROUTE,
        ),
        foregroundServiceManager = FerrostarForegroundServiceManager(
            context.applicationContext,
            DefaultForegroundNotificationBuilder(context.applicationContext),
        ),
    ).also { core ->
        // Privacy M4: an off-route driver sends a position to a server at most every 15 s. On the phone the floor is
        // 5 s (spec §7.3). Ferrostar checks its floor before asking the handler, so the handler sets the floor for the
        // request a reroute from here would make, and [SwitchingRouteProvider.allowReroute] enforces it as well.
        core.minimumTimeBeforeRecalculation = SwitchingRouteProvider.LOCAL_FLOOR
        core.deviationHandler = RouteDeviationHandler { c, _, remaining ->
            val here = location.lastFix
            val stops = remaining.map { LatLng(it.coordinate.lat, it.coordinate.lng) }
            if (here == null) {
                c.minimumTimeBeforeRecalculation = SwitchingRouteProvider.SERVER_FLOOR
                CorrectiveAction.DoNothing
            } else {
                c.minimumTimeBeforeRecalculation = routes.floorFor(here, stops)
                if (insideCoverage() && routes.allowReroute(here, stops)) CorrectiveAction.GetNewRoutes(remaining) else CorrectiveAction.DoNothing
            }
        }
        core.alternativeRouteProcessor = AlternativeRouteProcessor { c, routes ->
            val trip = c.state.value.tripState
            val deviating = trip is TripState.Navigating && trip.deviation is RouteDeviation.Deviation
            if (deviating && routes.isNotEmpty()) c.replaceRoute(routes.first())
        }
    }

    val viewModel: DefaultNavigationViewModel = DefaultNavigationViewModel(core, valhallaExtendedOSRMAnnotationPublisher())

    fun setSpokenObserver(observer: SpokenInstructionObserver?) {
        core.spokenInstructionObserver = observer
    }

    suspend fun routes(from: Location, stops: List<LatLng>): List<RouteSummary> =
        core.getRoutes(from.toUserLocation(), stops.toWaypoints()).map { it.toSummary() }

    fun start(route: RouteSummary) {
        routes.newTrip()
        core.startNavigation(route.route)
    }

    fun replace(route: RouteSummary) = core.replaceRoute(route.route)

    fun stop() = core.stopNavigation()

    suspend fun lastLocation(): Location? = location.lastLocation()
}
