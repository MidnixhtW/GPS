package org.privatenav.app

import org.privatenav.app.ui.settings.ServersScreen
import org.privatenav.app.ui.settings.SettingsScreen
import org.privatenav.app.ui.settings.SettingsViewModel
import org.privatenav.app.ui.settings.WhatWeSendScreen
import org.privatenav.app.ui.report.ReportSheet
import org.privatenav.app.ui.report.hidesReportButton
import org.privatenav.core.reports.ReportFlowState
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
import androidx.compose.runtime.LaunchedEffect
import org.privatenav.app.map.showWhole
import org.privatenav.app.ui.nav.NavigationScreen
import org.privatenav.app.ui.nav.NavigationViewModel
import org.privatenav.app.voice.ClipInstructionObserver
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
        Screen.Navigating -> NavRoute(graph, router)
        Screen.Settings -> SettingsScreen(
            settingsVm(graph),
            onBack = { router.back() },
            onServers = { router.go(Screen.Servers) },
            onWhatWeSend = { router.go(Screen.WhatWeSend) },
        )
        Screen.Servers -> ServersScreen(settingsVm(graph), onBack = { router.back() })
        Screen.WhatWeSend -> WhatWeSendScreen(settingsVm(graph), onBack = { router.back() })
    }
}

@Composable
private fun settingsVm(graph: AppGraph): SettingsViewModel =
    viewModel(key = "settings", factory = factory { SettingsViewModel(graph) })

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
            )
        },
        nowMinute = { graph.nowMs() / 60_000 },
        onSearch = { router.go(Screen.Search) },
        onSettings = { router.go(Screen.Settings) },
        onWhatWeSend = { router.go(Screen.WhatWeSend) },
        onReport = { vm.report.open() },
        onLocate = { mapState.recenter(isNavigating = false) },
        onResume = {
            graph.endedTrip.value?.lastOrNull()?.let { router.go(Screen.Preview(it)) }
        },
        overlay = { ReportSheet(reportState, vm.report::choose, vm.report::cancel, vm.report::undo, driving = false) },
        reportHidden = reportState.hidesReportButton(),
        onScrim = if (reportState is ReportFlowState.Choosing) vm.report::cancel else null,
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
    val selectedLine = s.cards.getOrNull(s.selected)?.summary?.line
    LaunchedEffect(selectedLine) { mapState.showWhole(selectedLine) }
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

@Composable
private fun NavRoute(graph: AppGraph, router: AppRouter) {
    val engine = graph.navigationEngine
    val vm: NavigationViewModel = viewModel(
        key = "nav",
        factory = factory {
            NavigationViewModel(
                graph, graph.driveSource, EngineRouteSource(graph),
                onExit = { router.replaceAll(Screen.Map) },
            ).also { nav ->
                engine.setSpokenObserver(
                    ClipInstructionObserver(
                        graph.clipPlayer,
                        currentCue = { nav.state.value.drive.cue },
                        units = { graph.settings.value.units },
                        mode = { graph.settings.value.voiceMode },
                        onManeuverPlayed = nav::maneuverPlayed,
                    ),
                )
                nav.start()
            }
        },
    )
    val mapState = rememberNavigationMapState()
    val ui by engine.viewModel.navigationUiState.collectAsState()
    val reports by graph.reportRepository.reports.collectAsState()
    val line by graph.driveSource.routeLine.collectAsState()
    val reportState by vm.report.state.collectAsState()
    val view = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(vm) {
        vm.haptics.collect { view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) }
    }
    NavigationScreen(
        vm = vm,
        map = { m -> LiveMap(graph, mapState, uiState = ui, modifier = m, reports = reports) },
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
