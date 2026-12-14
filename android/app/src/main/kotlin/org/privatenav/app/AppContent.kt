package org.privatenav.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.stadiamaps.ferrostar.core.NavigationUiState
import com.stadiamaps.ferrostar.core.location.toUserLocation
import com.stadiamaps.ferrostar.maplibreui.runtime.rememberNavigationMapState
import org.privatenav.app.map.LiveMap
import org.privatenav.app.map.showWhole
import org.privatenav.app.routing.EngineRouteSource
import org.privatenav.app.ui.map.MapScreen
import org.privatenav.app.ui.maps.MapsScreen
import org.privatenav.app.ui.maps.MapsViewModel
import org.privatenav.app.ui.maps.PackDetailsScreen
import org.privatenav.app.ui.maps.SourceScreen
import org.privatenav.app.ui.maps.TrustedKeysScreen
import org.privatenav.app.ui.map.MapViewModel
import org.privatenav.app.ui.nav.NavigationScreen
import org.privatenav.app.ui.nav.NavigationViewModel
import org.privatenav.app.ui.onboarding.AllowLocationScreen
import org.privatenav.app.ui.onboarding.ChooseServerScreen
import org.privatenav.app.ui.onboarding.GetMapScreen
import org.privatenav.app.ui.onboarding.ReportsTrafficScreen
import org.privatenav.app.ui.onboarding.OnboardingViewModel
import org.privatenav.app.ui.onboarding.WelcomeScreen
import org.privatenav.app.ui.preview.RoutePreviewScreen
import org.privatenav.app.ui.preview.RoutePreviewViewModel
import org.privatenav.app.ui.report.ReportSheet
import org.privatenav.app.ui.report.hidesReportButton
import org.privatenav.app.ui.search.SearchScreen
import org.privatenav.app.ui.search.SearchViewModel
import org.privatenav.app.ui.settings.ServersScreen
import org.privatenav.app.ui.settings.SettingsScreen
import org.privatenav.app.ui.settings.SettingsViewModel
import org.privatenav.app.ui.settings.WhatWeSendScreen
import org.privatenav.core.reports.ReportFlowState

/**
 * Renders the top entry of the router. Its view models come from that entry's own store ([EntryStores]),
 * so they are created fresh for every visit and cleared when the entry leaves the stack.
 */
@Composable
fun AppContent(graph: AppGraph, router: AppRouter, entry: Entry, stores: EntryStores) {
    CompositionLocalProvider(LocalViewModelStoreOwner provides stores.owner(entry.id)) {
        ScreenContent(graph, router, entry.screen)
    }
}

@Composable
private fun ScreenContent(graph: AppGraph, router: AppRouter, screen: Screen) {
    when (screen) {
        Screen.Welcome -> WelcomeScreen(onStart = { router.go(Screen.GetMap) })
        Screen.GetMap -> GetMapScreen(onboardingVm(graph, router), onOtherSource = { router.go(Screen.PackSource) })
        Screen.ChooseServer -> ChooseServerScreen(onboardingVm(graph, router))
        Screen.AllowLocation -> AllowLocationScreen(onboardingVm(graph, router), onWhatWeSend = { router.go(Screen.WhatWeSend) })
        Screen.ReportsTraffic -> ReportsTrafficScreen(onboardingVm(graph, router))
        Screen.Map -> MapRoute(graph, router)
        is Screen.Search -> SearchScreen(
            viewModel(key = "search", factory = factory { SearchViewModel(graph, router, pickStop = screen.pickStop) }),
            onBack = { router.back() },
        )
        is Screen.Preview -> PreviewRoute(graph, router, screen)
        Screen.Navigating -> NavRoute(graph, router)
        Screen.Settings -> SettingsScreen(
            settingsVm(graph),
            onBack = { router.back() },
            onServers = { router.go(Screen.Servers) },
            onWhatWeSend = { router.go(Screen.WhatWeSend) },
            onMaps = { router.go(Screen.Maps) },
        )
        Screen.Maps -> MapsScreen(
            mapsVm(graph), onBack = { router.back() }, onDetails = { router.go(Screen.PackDetails(it)) },
            onSource = { router.go(Screen.PackSource) }, onTrustedKeys = { router.go(Screen.TrustedKeys) },
            checkOnOpen = { graph.checkMapsOnOpen.also { graph.checkMapsOnOpen = false } },
        )
        is Screen.PackDetails -> PackDetailsScreen(mapsVm(graph), screen.id, onBack = { router.back() })
        Screen.PackSource -> SourceScreen(mapsVm(graph), onBack = { router.back() })
        Screen.TrustedKeys -> TrustedKeysScreen(mapsVm(graph), onBack = { router.back() })
        Screen.Servers -> ServersScreen(settingsVm(graph), onBack = { router.back() })
        Screen.WhatWeSend -> WhatWeSendScreen(settingsVm(graph), onBack = { router.back() })
    }
}

@Composable
private fun settingsVm(graph: AppGraph): SettingsViewModel =
    viewModel(key = "settings", factory = factory { SettingsViewModel(graph) })

@Composable
private fun mapsVm(graph: AppGraph): MapsViewModel =
    viewModel(key = "maps", factory = factory { MapsViewModel(graph) })

@Composable
private fun onboardingVm(graph: AppGraph, router: AppRouter): OnboardingViewModel =
    viewModel(key = "onboarding", factory = factory { OnboardingViewModel(graph, router) })

@Composable
private fun MapRoute(graph: AppGraph, router: AppRouter) {
    val vm: MapViewModel = viewModel(key = "map", factory = factory { MapViewModel(graph) })
    val mapState = rememberNavigationMapState()
    val state by vm.state.collectAsState()
    val location by vm.location.collectAsState()
    val reportState by vm.report.state.collectAsState()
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
                parking = state.parkingSpot?.at,
                onParkingTap = vm::openParking,
            )
        },
        nowMinute = { graph.nowMs() / 60_000 },
        onSearch = { router.go(Screen.Search()) },
        onSettings = { router.go(Screen.Settings) },
        onWhatWeSend = { router.go(Screen.WhatWeSend) },
        onReport = { vm.report.open() },
        onLocate = { mapState.recenter(isNavigating = false) },
        onResume = { vm.resume()?.let { router.go(Screen.Preview(it)) } },
        onParkingDirections = { router.go(Screen.Preview(it)) },
        onOpenMaps = { graph.checkMapsOnOpen = true; router.go(Screen.Maps) },
        overlay = { ReportSheet(reportState, vm.report::choose, vm.report::cancel, vm.report::undo, driving = false) },
        reportHidden = reportState.hidesReportButton(),
        onScrim = if (reportState is ReportFlowState.Choosing) vm.report::cancel else null,
    )
}

@Composable
private fun PreviewRoute(graph: AppGraph, router: AppRouter, screen: Screen.Preview) {
    val vm: RoutePreviewViewModel = viewModel(
        key = "preview",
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
    val selectedLine = s.cards.getOrNull(s.selected)?.summary?.line
    LaunchedEffect(selectedLine) { mapState.showWhole(selectedLine) }
    RoutePreviewScreen(
        vm = vm,
        map = { m ->
            val sel = s.cards.getOrNull(s.selected)
            LiveMap(
                graph, mapState, uiState = null, modifier = m,
                reports = graph.reportRepository.reports.collectAsState().value,
                traffic = graph.reportRepository.traffic.collectAsState().value,
                route = sel?.summary?.line,
                alternatives = s.cards.filterIndexed { i, _ -> i != s.selected }.map { it.summary.line },
            )
        },
        onBack = { router.back() },
        onAddStop = { router.go(Screen.Search(pickStop = true)) },
        onAddServer = { router.go(Screen.Servers) },
        onOpenMaps = { router.go(Screen.Maps) },
    )
}

@Composable
private fun NavRoute(graph: AppGraph, router: AppRouter) {
    val engine = graph.navigationEngine
    val vm: NavigationViewModel = viewModel(
        key = "nav",
        factory = factory {
            NavigationViewModel(
                graph, graph.driveSource, EngineRouteSource(graph),
                onExit = { router.replaceAll(Screen.Map) },
            ).also { it.start() }
        },
    )
    val mapState = rememberNavigationMapState()
    val ui by engine.viewModel.navigationUiState.collectAsState()
    val reports by graph.reportRepository.reports.collectAsState()
    val traffic by graph.reportRepository.traffic.collectAsState()
    val line by graph.driveSource.routeLine.collectAsState()
    val reportState by vm.report.state.collectAsState()
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(vm) {
        graph.registerHandsFree(vm.handsFreeTarget())
        onDispose { graph.registerHandsFree(null) }
    }
    LaunchedEffect(vm) {
        vm.haptics.collect { view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) }
    }
    NavigationScreen(
        vm = vm,
        map = { m -> LiveMap(graph, mapState, uiState = ui, modifier = m, reports = reports, traffic = traffic) },
        nowMs = graph.nowMs,
        onReport = { vm.report.open() },
        reportOverlay = { ReportSheet(reportState, vm.report::choose, vm.report::cancel, vm.report::undo, driving = true) },
        reportHidden = reportState.hidesReportButton(),
        onScrim = if (reportState is ReportFlowState.Choosing) vm.report::cancel else null,
        onOverview = {
            if (mapState.isTrackingUser) mapState.showWhole(line) else mapState.recenter(isNavigating = true)
        },
    )
}
