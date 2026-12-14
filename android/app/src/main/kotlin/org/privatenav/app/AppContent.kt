package org.privatenav.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.stadiamaps.ferrostar.core.NavigationUiState
import com.stadiamaps.ferrostar.core.location.toUserLocation
import com.stadiamaps.ferrostar.maplibreui.runtime.rememberNavigationMapState
import org.privatenav.app.map.LiveMap
import org.privatenav.app.ui.map.MapScreen
import org.privatenav.app.ui.map.MapViewModel
import org.privatenav.app.routing.EngineRouteSource
import org.privatenav.app.ui.preview.RoutePreviewScreen
import org.privatenav.app.ui.preview.RoutePreviewViewModel
import org.privatenav.app.ui.onboarding.AllowLocationScreen
import org.privatenav.app.ui.search.SearchScreen
import org.privatenav.app.ui.search.SearchViewModel
import org.privatenav.app.ui.onboarding.ChooseServerScreen
import org.privatenav.app.ui.onboarding.OnboardingViewModel
import org.privatenav.app.ui.onboarding.WelcomeScreen

/** Renders the top screen of the router. */
@Composable
fun AppContent(graph: AppGraph, router: AppRouter, screen: Screen) {
    when (screen) {
        Screen.Welcome -> WelcomeScreen(onStart = { router.go(Screen.ChooseServer) })
        Screen.ChooseServer -> ChooseServerScreen(onboardingVm(graph, router))
        Screen.AllowLocation -> AllowLocationScreen(onboardingVm(graph, router), onWhatWeSend = { router.go(Screen.WhatWeSend) })
        Screen.Map -> MapRoute(graph, router)
        Screen.Search -> SearchScreen(
            viewModel(key = "search", factory = factory { SearchViewModel(graph, router) }),
            onBack = { router.back() },
        )
        is Screen.Preview -> PreviewRoute(graph, router, screen)
        else -> Box(Modifier.fillMaxSize()) { Text(screen.toString()) }
    }
}

@Composable
private fun onboardingVm(graph: AppGraph, router: AppRouter): OnboardingViewModel =
    viewModel(key = "onboarding", factory = factory { OnboardingViewModel(graph, router) })

@Composable
private fun MapRoute(graph: AppGraph, router: AppRouter) {
    val vm: MapViewModel = viewModel(key = "map", factory = factory { MapViewModel(graph) })
    val mapState = rememberNavigationMapState()
    val state by vm.state.collectAsState()
    val location by vm.location.collectAsState()
    MapScreen(
        vm = vm,
        map = { m ->
            LiveMap(
                graph, mapState,
                uiState = NavigationUiState.empty().copy(location = location?.toUserLocation()),
                modifier = m,
                reports = state.reports,
                traffic = state.traffic,
                onReportTap = vm::select,
                onViewport = vm::onViewport,
            )
        },
        nowMinute = { graph.nowMs() / 60_000 },
        onSearch = { router.go(Screen.Search) },
        onSettings = { router.go(Screen.Settings) },
        onWhatWeSend = { router.go(Screen.WhatWeSend) },
        onReport = {},
        onLocate = { mapState.recenter(isNavigating = false) },
        onResume = {
            graph.endedTrip.value?.lastOrNull()?.let { router.go(Screen.Preview(it)) }
        },
    )
}

@Composable
private fun PreviewRoute(graph: AppGraph, router: AppRouter, screen: Screen.Preview) {
    val vm: RoutePreviewViewModel = viewModel(
        key = "preview-${screen.destination.id}-${screen.destination.at}",
        factory = factory {
            RoutePreviewViewModel(graph, EngineRouteSource(graph), screen.destination, onGo = { route, _ ->
                graph.navigationEngine.start(route)
                router.replaceAll(Screen.Map)
                router.go(Screen.Navigating)
            })
        },
    )
    val mapState = rememberNavigationMapState()
    val s by vm.state.collectAsState()
    RoutePreviewScreen(
        vm = vm,
        map = { m ->
            val sel = s.cards.getOrNull(s.selected)
            LiveMap(
                graph, mapState, uiState = null, modifier = m,
                reports = graph.reportRepository.reports.collectAsState().value,
                route = sel?.summary?.line,
                alternatives = s.cards.filterIndexed { i, _ -> i != s.selected }.map { it.summary.line },
            )
        },
        onBack = { router.back() },
        onAddStop = { router.go(Screen.Search) },
        onAddServer = { router.go(Screen.Servers) },
    )
}
