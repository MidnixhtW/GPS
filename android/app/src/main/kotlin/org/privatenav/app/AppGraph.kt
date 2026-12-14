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
import org.privatenav.app.data.ServerChecker
import org.privatenav.app.data.ServerRepository
import org.privatenav.app.data.SettingsStore
import org.privatenav.app.data.asChecker
import org.privatenav.app.location.GpsLocationProvider
import org.privatenav.app.map.MapStyleLoader
import org.privatenav.core.places.Place
import org.privatenav.app.routing.DriveSource
import org.privatenav.app.routing.EngineDriveSource
import org.privatenav.app.routing.NavigationEngine
import org.privatenav.app.voice.AssetClipPlayer
import org.privatenav.core.geo.LatLng
import org.privatenav.core.hub.HubClient
import org.privatenav.core.net.HostAllowlist
import org.privatenav.core.net.privateNavHttpClient
import org.privatenav.core.places.PlacesStore
import org.privatenav.core.reports.ReportRepository
import org.privatenav.core.routing.ValhallaOptions
import org.privatenav.core.server.CommunityEntry
import org.privatenav.core.server.Discovery
import org.privatenav.core.server.parseCommunityList
import org.privatenav.core.server.ServerHealth
import org.privatenav.core.settings.Settings
import org.privatenav.core.speeds.SegmentTileCache
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** The single owner of the app's long-lived objects. Everything that touches the network uses [http]. */
class AppGraph(
    val app: Application,
    settingsName: String = "settings",
    checker: ServerChecker? = null,
    val nowMs: () -> Long = System::currentTimeMillis,
) {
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

    /** Checks one server address, contacting only that address. */
    val checker: ServerChecker = checker ?: discovery.asChecker()

    val settingsStore = SettingsStore(app, settingsName)
    val settings: StateFlow<Settings> =
        settingsStore.settings.stateIn(scope, SharingStarted.Eagerly, settingsStore.defaultSettings)

    val placesStore = PlacesStore(File(app.filesDir, if (settingsName == "settings") "places.json" else "$settingsName-places.json"))

    /** The community server list bundled with the app. Reading it contacts no one. */
    val community: List<CommunityEntry> by lazy {
        try {
            parseCommunityList(app.assets.open("community.json").bufferedReader().use { it.readText() })
        } catch (_: java.io.IOException) {
            emptyList()
        }
    }
    val serverRepository = ServerRepository(settingsStore, this.checker, allowlist)
    val serverHealth = ServerHealth()

    val reportRepository = ReportRepository(
        hub = { hubFor(gps.lastFix) },
        health = serverHealth,
        nowMs = nowMs,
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

    /**
     * The hub of the server whose area contains [p] (the primary when the position is unknown); null
     * outside every saved server's area, so nothing is sent there.
     */
    fun hubFor(p: LatLng?): HubClient? = serverRepository.registry.value.serverFor(p)?.let { HubClient(http, it.address) }

    val mapStyles = MapStyleLoader(http)

    /** Set when a trip is ended early: the stops left, for "Trip ended [Resume]" on the map. Memory only. */
    val endedTrip = MutableStateFlow<List<Place>?>(null)

    /** Stops of the trip being previewed or driven. Memory only; cleared when the trip ends or arrives. */
    val tripStops = MutableStateFlow<List<Place>>(emptyList())

    /** Set while route preview waits for search to pick an extra stop. */
    val stopPicker = MutableStateFlow<((Place) -> Unit)?>(null)

    val clipPlayer = AssetClipPlayer(app)

    /** The Ferrostar trip as the navigation screen sees it (one for the app's lifetime). */
    val driveSource: DriveSource by lazy { EngineDriveSource(this, scope) }
    val segmentTiles = SegmentTileCache(http)

    private var mapHttpInstalled = false

    /**
     * Must run before the first map is shown: MapLibre then fetches tiles, styles and glyphs through the
     * same guarded client, with its request logging off. (Separate from init because MapLibre's classes
     * load native code, which unit tests cannot.)
     */
    @Synchronized
    fun installMapHttp() {
        if (mapHttpInstalled) return
        HttpRequestUtil.setOkHttpClient(http)
        HttpRequestUtil.setLogEnabled(false)
        HttpRequestUtil.setPrintRequestUrlOnFailure(false)
        mapHttpInstalled = true
    }

    init {
        scope.launch { serverRepository.load() }
    }
}
