package org.privatenav.app

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.maplibre.android.module.http.HttpRequestUtil
import org.privatenav.app.data.ServerRepository
import org.privatenav.app.data.SettingsStore
import org.privatenav.app.data.asChecker
import org.privatenav.app.location.GpsLocationProvider
import org.privatenav.app.routing.NavigationEngine
import org.privatenav.app.voice.AssetClipPlayer
import org.privatenav.core.geo.LatLng
import org.privatenav.core.hub.HubClient
import org.privatenav.core.net.HostAllowlist
import org.privatenav.core.net.privateNavHttpClient
import org.privatenav.core.places.PlacesStore
import org.privatenav.core.reports.ReportRepository
import org.privatenav.core.routing.ValhallaOptions
import org.privatenav.core.server.Discovery
import org.privatenav.core.server.ServerHealth
import org.privatenav.core.settings.Settings
import org.privatenav.core.speeds.SegmentTileCache
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** The single owner of the app's long-lived objects. Everything that touches the network uses [http]. */
class AppGraph(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Hosts of the user's saved servers; nothing else can be contacted. */
    val allowlist = HostAllowlist()

    private val base: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    val http: OkHttpClient = privateNavHttpClient(allowlist, base)

    val discovery = Discovery(base, allowCleartextLocal = BuildConfig.DEBUG)

    val settingsStore = SettingsStore(app)
    val settings: StateFlow<Settings> =
        settingsStore.settings.stateIn(scope, SharingStarted.Eagerly, settingsStore.defaultSettings)

    val placesStore = PlacesStore(File(app.filesDir, "places.json"))
    val serverRepository = ServerRepository(settingsStore, discovery.asChecker(), allowlist)
    val serverHealth = ServerHealth()

    val reportRepository = ReportRepository(
        hub = { serverRepository.registry.value.primary?.let { HubClient(http, it.address) } },
        health = serverHealth,
        nowMs = System::currentTimeMillis,
        random = Random.Default,
    )

    val gps = GpsLocationProvider(app)

    /** Points of closures on the current route; the router avoids them. Set by route preview and navigation. */
    val closures = MutableStateFlow<List<LatLng>>(emptyList())

    val navigationEngine: NavigationEngine by lazy {
        NavigationEngine(
            context = app,
            http = http,
            location = gps,
            routerEndpoint = { serverRepository.registry.value.primary?.info?.services?.routing?.trimEnd('/')?.plus("/route") },
            optionsJson = { n -> ValhallaOptions.build(settings.value.routeOptions, closures.value, settings.value.units, n).toString() },
            insideCoverage = {
                val here = gps.lastFix
                here == null || serverRepository.registry.value.covers(here)
            },
        )
    }

    val clipPlayer = AssetClipPlayer(app)
    val segmentTiles = SegmentTileCache(http)

    init {
        // MapLibre fetches tiles, styles and glyphs through the same guarded client, with its logging off.
        HttpRequestUtil.setOkHttpClient(http)
        HttpRequestUtil.setLogEnabled(false)
        HttpRequestUtil.setPrintRequestUrlOnFailure(false)
        scope.launch { serverRepository.load() }
    }
}
