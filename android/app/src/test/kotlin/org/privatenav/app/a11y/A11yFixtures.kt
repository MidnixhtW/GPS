package org.privatenav.app.a11y

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.runBlocking
import org.privatenav.app.AppRouter
import org.privatenav.app.Screen
import org.privatenav.app.routing.DriveState
import org.privatenav.app.routing.Lane
import org.privatenav.app.testing.FakeRouteSource
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.summary
import org.privatenav.app.testing.testGraph
import org.privatenav.app.testing.testServer
import org.privatenav.app.ui.map.MapContent
import org.privatenav.app.ui.map.MapUiState
import org.privatenav.app.ui.nav.NavContent
import org.privatenav.app.ui.nav.NavUi
import org.privatenav.app.ui.onboarding.AllowLocationScreen
import org.privatenav.app.ui.onboarding.ChooseServerScreen
import org.privatenav.app.ui.onboarding.OnboardingViewModel
import org.privatenav.app.ui.onboarding.WelcomeScreen
import org.privatenav.app.ui.preview.RoutePreviewScreen
import org.privatenav.app.ui.preview.RoutePreviewViewModel
import org.privatenav.app.ui.report.ReportSheet
import org.privatenav.app.ui.search.SearchScreen
import org.privatenav.app.ui.search.SearchViewModel
import org.privatenav.app.packs.PackJob
import org.privatenav.app.testing.installFixturePack
import org.privatenav.app.ui.maps.DisclosureUi
import org.privatenav.app.ui.maps.MapsContent
import org.privatenav.app.ui.maps.MapsUi
import org.privatenav.app.ui.maps.MapsViewModel
import org.privatenav.app.ui.maps.PackDetailsContent
import org.privatenav.app.ui.maps.SourceContent
import org.privatenav.app.ui.maps.TrustedKeysContent
import org.privatenav.core.pack.InstallProgress
import org.privatenav.core.testing.FixturePacks
import org.privatenav.app.ui.settings.ServersScreen
import org.privatenav.app.ui.settings.SettingsScreen
import org.privatenav.app.ui.settings.SettingsViewModel
import org.privatenav.app.ui.settings.WhatWeSendScreen
import org.privatenav.app.ui.theme.PrivateNavTheme
import org.privatenav.core.geo.LatLng
import org.privatenav.core.hub.Report
import org.privatenav.core.hub.ReportSource
import org.privatenav.core.hub.ReportType
import org.privatenav.core.nav.Prompt
import org.privatenav.core.places.Place
import org.privatenav.core.places.PlaceKind
import org.privatenav.core.reports.ReportFlowState
import org.privatenav.core.voice.CueManeuver
import org.privatenav.core.voice.CueModifier
import org.privatenav.core.voice.ManeuverCue

/** Every screen with representative state, for rules that must hold everywhere. */
class A11yFixtures : java.io.Closeable {
    /** Stands in for the server so nothing leaves the test. */
    private val hub = org.privatenav.app.testing.FakeHub { org.privatenav.app.testing.reply(200, "[]") }
    val graph = testGraph()
    private val router = AppRouter(Screen.Welcome)
    private val onboarding = OnboardingViewModel(graph, router)
    private val settings = SettingsViewModel(graph)
    private val search = SearchViewModel(graph, router)
    private val start = LatLng(33.749, -84.388)
    private val end = LatLng(33.785, -84.373)
    private val routes = FakeRouteSource(graph).apply {
        routes = listOf(
            summary(listOf(start, LatLng(33.767, -84.388), end), 900.0),
            summary(listOf(start, LatLng(33.749, -84.373), end), 720.0),
        )
    }
    private val preview: RoutePreviewViewModel

    init {
        runBlocking { graph.serverRepository.add(testServer(base = hub.base), makePrimary = true) }
        awaitTrue { settings.servers.value.isNotEmpty() }
        preview = RoutePreviewViewModel(graph, routes, Place("d", "Piedmont Park", null, end, PlaceKind.RECENT), onGo = { _, _ -> }, here = { start })
        preview.load()
        awaitTrue { preview.state.value.cards.isNotEmpty() && !preview.state.value.refreshing }
    }

    override fun close() = hub.close()

    val crash = Report("c1", ReportType.CRASH, 33.75, -84.39, ReportSource.USER, 1_000, 1_008)

    val drive = DriveState(
        cue = ManeuverCue(CueManeuver.TURN, CueModifier.RIGHT),
        distanceToManeuverM = 152.4,
        street = "Ponce de Leon Ave",
        lanes = listOf(Lane(listOf("left"), false, null), Lane(listOf("right"), true, "right")),
        remainingS = 720.0,
        remainingM = 5_000.0,
        speedKmh = 54.7,
        limitKmh = 56.33,
        navigating = true,
    )
    val navUi = NavUi(drive = drive, serverName = "Georgia Community", destinationName = "Krog Street Market")
    val navWithPrompt = navUi.copy(prompt = Prompt.StillThere(crash, 400.0), promptSecondsLeft = 8)

    private val mapState = MapUiState(
        serverName = "Georgia Community", reachable = false, hasLocation = false, gpsOn = true, reports = listOf(crash),
        traffic = emptyList(), selected = null, ownIds = emptySet(), insideCoverage = true, tripEnded = true, toast = null,
    )

    private val fx = FixturePacks()
    private val built = fx.pack()
    private val pack = installFixturePack(kotlin.io.path.createTempDirectory("a11y-packs").toFile(), fx, built)
    private val mapsUi = MapsUi(
        installed = listOf(pack),
        available = listOf(built.entry),
        job = PackJob.Running(built.entry.id, InstallProgress.Downloading("tiles", 40, 100)),
        jobEntry = built.entry,
    )

    val planning: Map<String, @Composable () -> Unit> = linkedMapOf(
        "welcome" to { WelcomeScreen(onStart = {}) },
        "choose" to { ChooseServerScreen(onboarding) },
        "get-map" to { org.privatenav.app.ui.onboarding.GetMapScreen(onboarding, onOtherSource = {}) },
        "reports-traffic" to { org.privatenav.app.ui.onboarding.ReportsTrafficScreen(onboarding) },
        "location" to { AllowLocationScreen(onboarding, onWhatWeSend = {}) },
        "map" to { MapContent(state = mapState, map = { Box(it) }, nowMinute = 1_012) },
        "map-details" to { MapContent(state = mapState.copy(selected = crash), map = { Box(it) }, nowMinute = 1_012) },
        "map-pack-hub" to { MapContent(state = mapState.copy(packName = "Georgia"), map = { Box(it) }, nowMinute = 1_012) },
        "map-pack-no-hub" to { MapContent(state = mapState.copy(packName = "Georgia", serverName = null, hubConfigured = false), map = { Box(it) }, nowMinute = 1_012) },
        "map-notice" to { MapContent(state = mapState.copy(notice = org.privatenav.app.ui.map.MapNotice.Migration("Georgia")), map = { Box(it) }, nowMinute = 1_012) },
        "map-stale" to { MapContent(state = mapState.copy(packName = "Georgia", notice = org.privatenav.app.ui.map.MapNotice.Stale("Georgia", "January")), map = { Box(it) }, nowMinute = 1_012) },
        "search" to { SearchScreen(search, onBack = {}) },
        "preview" to { RoutePreviewScreen(preview, map = { Box(it) }, onBack = {}, onAddStop = {}, onAddServer = {}) },
        "settings" to { SettingsScreen(settings, {}, {}, {}) },
        "servers" to { ServersScreen(settings, onBack = {}) },
        "what-we-send" to { WhatWeSendScreen(settings, onBack = {}) },
        "report-sheet" to { ReportSheet(ReportFlowState.Choosing(start), {}, {}, {}, driving = false) },
        "maps" to { MapsContent(mapsUi) {} },
        "maps-sheet" to { MapsContent(MapsUi(sheet = DisclosureUi("GitHub", true, built.entry))) {} },
        "maps-sheet-list" to { MapsContent(MapsUi(sheet = DisclosureUi("example.org", false, null))) {} },
        "pack-details" to { PackDetailsContent(pack, MapsViewModel.PINNED, built.entry, {}, {}, {}) },
        "source" to { SourceContent(null, {}) { true } },
        "trusted-keys" to { TrustedKeysContent(listOf(fx.trustedKey), {}, { _, _, _ -> true }, {}) },
    )

    val driving: Map<String, @Composable () -> Unit> = linkedMapOf(
        "navigating" to { NavContent(navUi, map = { Box(it) }, nowMs = 0L) },
        "navigating-prompt" to { NavContent(navWithPrompt, map = { Box(it) }, nowMs = 0L) },
        "navigating-report" to {
            NavContent(
                navUi, map = { Box(it) }, nowMs = 0L, reportHidden = true,
                reportOverlay = { ReportSheet(ReportFlowState.Choosing(start), {}, {}, {}, driving = true) },
            )
        },
        "navigating-sent" to {
            NavContent(
                navUi, map = { Box(it) }, nowMs = 0L, reportHidden = true,
                reportOverlay = { ReportSheet(ReportFlowState.Pending(ReportType.CRASH, start), {}, {}, {}, driving = true) },
            )
        },
    )
}

@Composable
fun Themed(fontScale: Float? = null, content: @Composable () -> Unit) = PrivateNavTheme(false) {
    if (fontScale == null) {
        content()
    } else {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale), content = content)
    }
}
