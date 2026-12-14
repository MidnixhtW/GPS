package org.privatenav.app

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
import org.privatenav.app.voice.SpeechArbiter
import org.privatenav.core.geo.LatLng
import org.privatenav.core.hub.HubClient
import org.privatenav.core.net.HostAllowlist
import org.privatenav.core.net.SubmitHttp
import org.privatenav.core.net.privateNavHttpClient
import org.privatenav.core.geo.Tile12
import org.privatenav.core.server.Server
import org.privatenav.core.speeds.Segment
import org.privatenav.core.speeds.TrafficLine
import org.privatenav.core.speeds.trafficLines
import org.privatenav.app.routing.cueForUtterance
import org.privatenav.app.voice.ClipInstructionObserver
import org.privatenav.core.places.PlacesStore
import org.privatenav.core.poi.Poi
import org.privatenav.core.poi.PoiFetch
import org.privatenav.core.poi.PoiTileFetcher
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
    /** Exceptions that reached [scope] uncaught (a bug in background work); counted and dropped, never crashing. */
    val backgroundErrors = java.util.concurrent.atomic.AtomicInteger()

    /**
     * The app's background scope. An exception no launch caught (a bug) is counted in [backgroundErrors] and dropped,
     * never crashing the app; only its class is logged, since a message can quote places or keys (final review I1).
     */
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
            backgroundErrors.incrementAndGet()
            try {
                android.util.Log.w("PrivateNav", "background work failed: ${e.javaClass.simpleName}")
            } catch (_: RuntimeException) {
                // android.util.Log isn't there (plain JVM): counting is enough.
            }
        },
    )

    /** Hosts of the user's saved servers; nothing else can be contacted. */
    val allowlist = HostAllowlist()

    private val base: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    val http: OkHttpClient = privateNavHttpClient(allowlist, base)

    /** Fresh, never-reused clients for speed items, votes and reports (privacy rule 5). Same allowlist. */
    val submitHttp = SubmitHttp(allowlist, base)

    val discovery = Discovery(base, allowCleartextLocal = BuildConfig.DEBUG)

    /** Checks one server address, contacting only that address. */
    val checker: ServerChecker = checker ?: discovery.asChecker()

    val settingsStore = SettingsStore(app, settingsName)
    val settings: StateFlow<Settings> =
        settingsStore.settings.stateIn(scope, SharingStarted.Eagerly, settingsStore.defaultSettings)

    val placesStore = PlacesStore(File(app.filesDir, if (settingsName == "settings") "places.json" else "$settingsName-places.json"))

    /** Set by the driving screen while it is shown: what hands-free presses act on. Null elsewhere (keys left alone). */
    @Volatile var handsFreeTarget: HandsFreeTarget? = null
        private set
    @Volatile private var shortcutAtMs: Long? = null

    /** The driving screen registers (or, with null, unregisters) its target; a shortcut tap just before counts. */
    fun registerHandsFree(target: HandsFreeTarget?) {
        handsFreeTarget = target
        val at = shortcutAtMs ?: return
        if (target == null) return
        shortcutAtMs = null
        if (nowMs() - at <= SHORTCUT_WAIT_MS) target.shortcut()
    }

    /**
     * The "Report hazard" shortcut: reports at once on the driving screen; while a running trip's screen opens, waits
     * up to 10 s. With no trip running it only opens the app, and nothing is kept for a trip started later.
     */
    fun shortcutReport(tripRunning: Boolean = tripRunning()) {
        val t = handsFreeTarget
        when {
            t != null -> t.shortcut()
            tripRunning -> shortcutAtMs = nowMs()
        }
    }

    /**
     * What volume keys and the headset button act on: only on the driving screen with "Hands-free report" on, and
     * only with a hub saved (spec §7.8: no hub, no reports; the keys are left to the phone).
     */
    fun handsFreeKeyTarget(): HandsFreeTarget? {
        val t = handsFreeTarget ?: return null
        return if (settings.value.handsFreeReport && hasHub()) t else null
    }

    /** "Remember where I parked": one spot, on this phone only, gone after 7 days. Never sent. */
    val parkingStore = org.privatenav.core.places.ParkingSpotStore(
        File(app.filesDir, if (settingsName == "settings") "parking.json" else "$settingsName-parking.json"),
        nowMs,
    )
    val parkingSpot = MutableStateFlow(parkingStore.load())

    fun saveParking(at: LatLng) {
        parkingSpot.value = parkingStore.save(at)
    }

    fun forgetParking() {
        parkingStore.forget()
        parkingSpot.value = null
    }

    /** The community server list bundled with the app. Reading it contacts no one. */
    val community: List<CommunityEntry> by lazy {
        try {
            parseCommunityList(app.assets.open("community.json").bufferedReader().use { it.readText() })
        } catch (_: java.io.IOException) {
            emptyList()
        }
    }
    /**
     * The maps first run lists (spec §15.1): a copy of the published catalog bundled with the app, for names and sizes
     * only. Reading it contacts no one; a download always reads the source's live signed catalog first.
     */
    val packSnapshot: List<org.privatenav.core.pack.CatalogEntry> by lazy {
        try {
            org.privatenav.core.pack.PackFormat.parseCatalog(app.assets.open("packs-catalog.json").use { it.readBytes() }).packs
        } catch (_: java.io.IOException) {
            emptyList()
        } catch (_: IllegalStateException) {
            emptyList()
        }
    }
    val serverRepository = ServerRepository(settingsStore, this.checker, allowlist)
    val serverHealth = ServerHealth()

    val gps = GpsLocationProvider(app)

    val segmentTiles = SegmentTileCache(http, nowMs = nowMs)

    val reportRepository = ReportRepository(
        hub = { hubFor(gps.lastFix) },
        health = serverHealth,
        nowMs = nowMs,
        random = Random.Default,
        routeTraffic = { tile -> trafficFor(gps.lastFix, tile) },
        routePlaces = { tile -> placesFor(gps.lastFix, tile) },
    )

    val placeTiles = PoiTileFetcher(http)

    /** One open data.sqlite per installed pack version; replaced or deleted versions are closed as they go. */
    private val dataDbs by lazy {
        org.privatenav.core.pack.PackDbCache("data").also { cache ->
            scope.launch { packManager.registry.collect { reg -> cache.retain(reg.packs) } }
        }
    }

    /** The installed pack whose coverage holds [tile]'s center (spec §7.3: segments, places and cameras). */
    private fun packFor(tile: Tile12): org.privatenav.core.pack.InstalledPack? = packManager.registry.value.packAt(tile.bbox().center)

    /**
     * True when [tile] is in no pack but [at] is inside one: its segments and places are then empty, and no server is
     * asked. A decoy tile past the pack's edge must not be the only kind of tile asked of a server, or the server could
     * tell the decoys from the route (privacy rule 3). A server is asked again once the phone is outside every pack.
     */
    private fun offPackFromInside(at: LatLng?, tile: Tile12): Boolean =
        packFor(tile) == null && at != null && packManager.registry.value.packAt(at) != null

    /** [p]'s data.sqlite reader; null when the file can't be opened (then nothing is read and nothing is asked). */
    fun packData(p: org.privatenav.core.pack.InstalledPack): org.privatenav.core.pack.PackData? =
        dataDbs.of(p)?.let { org.privatenav.core.pack.PackData(it) }

    /** Pack segments by "id@version/tile", so a fix never waits on SQLite (64 tiles). */
    private val localSegments = object : LinkedHashMap<String, List<Segment>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Segment>>?) = size > 64
    }

    /**
     * The segments of [tile] if already in memory, never touching disk or network; null when they must be loaded with
     * [segments]. Inside a pack they come from the pack; elsewhere from the segment tiles of the server covering [at].
     */
    fun cachedSegments(at: LatLng?, tile: Tile12): List<Segment>? {
        val pack = packFor(tile)
        if (pack != null) return synchronized(localSegments) { localSegments["${pack.id}@${pack.version}/${tile.path}"] }
        if (offPackFromInside(at, tile)) return emptyList()
        val server = serverRepository.registry.value.fullServerFor(at) ?: return emptyList()
        val base = server.info.services.segments ?: return emptyList()
        val version = server.info.mapData?.version ?: return emptyList()
        return segmentTiles.cached(base, version, tile)
    }

    /**
     * The segments of [tile] (spec §7.3): from the pack's data.sqlite when a pack covers the tile, so no segment tile
     * is asked for; none when [at] is inside a pack and the tile is not; else the v1 segment tiles of the server
     * covering [at] (none when it publishes none).
     */
    suspend fun segments(at: LatLng?, tile: Tile12): List<Segment> {
        val pack = packFor(tile)
        if (pack != null) {
            val key = "${pack.id}@${pack.version}/${tile.path}"
            synchronized(localSegments) { localSegments[key] }?.let { return it }
            val segs = withContext(Dispatchers.IO) {
                try {
                    packData(pack)?.segmentsInTile(tile)
                } catch (_: org.privatenav.core.pack.PackDbException) {
                    null
                } catch (_: IllegalStateException) {
                    null // closed under us: the pack was replaced or deleted
                }
            } ?: return emptyList()
            synchronized(localSegments) { localSegments[key] = segs }
            return segs
        }
        if (offPackFromInside(at, tile)) return emptyList()
        val server = serverRepository.registry.value.fullServerFor(at) ?: return emptyList()
        val base = server.info.services.segments ?: return emptyList()
        val version = server.info.mapData?.version ?: return emptyList()
        return segmentTiles.segments(base, version, tile)
    }

    /**
     * Places for one planned tile: from the pack covering it (spec §7.3; none when [at] is in a pack and the tile is
     * not), else from the server covering [at] (none when
     * it publishes no place tiles; skipped, and asked again next refresh, while no server covers where we are).
     */
    private suspend fun placesFor(at: LatLng?, tile: Tile12): PoiFetch {
        val pack = packFor(tile)
        if (pack != null) {
            return withContext(Dispatchers.IO) {
                try {
                    packData(pack)?.placesInTile(tile)?.let { PoiFetch.Found(it) } ?: PoiFetch.Bad
                } catch (_: org.privatenav.core.pack.PackDbException) {
                    PoiFetch.Bad
                } catch (_: IllegalStateException) {
                    PoiFetch.Bad
                }
            }
        }
        if (offPackFromInside(at, tile)) return PoiFetch.Found(emptyList())
        val server = serverRepository.registry.value.fullServerFor(at) ?: return PoiFetch.Bad
        val base = server.info.services.places ?: return PoiFetch.Found(emptyList())
        return placeTiles.places(base, tile)
    }

    /**
     * Traffic for one planned tile: its segments ([segments]) plus the speeds the hub covering [at] publishes for it.
     * Every planned tile's speeds are read, route tiles and decoys alike, even one with no segments: inside a pack the
     * hub sees no segment tile requests, so the speed reads alone must keep the decoy pattern (privacy rule 3). Only
     * with no pack and a server that publishes no segments is there no traffic to read.
     */
    private suspend fun trafficFor(at: LatLng?, tile: Tile12): List<TrafficLine> {
        val local = packFor(tile) != null || offPackFromInside(at, tile)
        val server = speedServerFor(at, local) ?: return emptyList()
        if (!local && (server.info.services.segments == null || server.info.mapData?.version == null)) return emptyList()
        val segs = segments(at, tile)
        val speeds = HubClient(http, server.address).speedsInTile(tile)
        onHubSpeeds(tile, speeds)
        return if (segs.isEmpty()) emptyList() else trafficLines(segs, speeds)
    }

    /**
     * Whose hub takes and publishes speeds for segments at [at]. With pack segments ([local]), any hub covering [at],
     * hub-only ones included (they know pack keys from the signed lists). Off-pack, the full server whose segment
     * tiles were used, so its own speeds match them.
     */
    private fun speedServerFor(at: LatLng?, local: Boolean): Server? =
        serverRepository.registry.value.let { if (local) it.hubFor(at) else it.fullServerFor(at) }

    /** The hub whose speeds go with [tile]'s segments seen from [at] (see [speedServerFor]). */
    fun speedHub(at: LatLng?, tile: Tile12): HubClient? =
        speedServerFor(at, packFor(tile) != null || offPackFromInside(at, tile))?.let { HubClient(http, it.address) }

    /** The server a speed item sampled at [at] goes to (see [speedServerFor]); null means nothing is sampled. */
    fun speedServerAt(at: LatLng): Server? {
        val tile = Tile12.of(at)
        return speedServerFor(at, packFor(tile) != null || offPackFromInside(at, tile))
    }

    /**
     * Whether camera alerts are offered at [at], and by whom (spec §7.3): inside a pack its `features.camera_alerts`
     * decides; elsewhere the server covering [at] (v1). With no position, the map Settings shows decides, else the primary.
     */
    fun cameraOffer(at: LatLng?): CameraOffer {
        val reg = packManager.registry.value
        val pack = if (at != null) reg.packAt(at) else reg.packs.firstOrNull { it.id == settings.value.lastPackId } ?: reg.packs.firstOrNull()
        if (pack != null) return CameraOffer(pack.manifest.features.cameraAlerts, pack.manifest.name)
        val server = serverRepository.registry.value.fullServerFor(at)
        return CameraOffer(server?.info?.features?.cameraAlerts == true, server?.info?.name)
    }

    /**
     * The server for position-bearing requests the app makes anyway (routes, reroutes, map style and tiles):
     * the full server whose area contains the last fix, else the first full server; never a hub-only one.
     */
    val serving: StateFlow<Server?> = combine(serverRepository.registry, gps.fixes) { reg, at -> reg.servingAt(at) }
        .distinctUntilChanged { a, b -> a?.address == b?.address && a?.info == b?.info }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /**
     * Whether any server is saved. Every saved server is a hub (spec §7.3); with none, the Report button, traffic
     * colors, "Share road speeds" and hands-free report are hidden (§7.8).
     */
    val hubConfigured: StateFlow<Boolean> = serverRepository.registry.map { it.servers.isNotEmpty() }
        .stateIn(scope, SharingStarted.Eagerly, serverRepository.registry.value.servers.isNotEmpty())

    /** [hubConfigured] read straight from the registry, for checks that must not lag a just-saved server. */
    fun hasHub(): Boolean = serverRepository.registry.value.servers.isNotEmpty()

    /** One event per maneuver cue (voice on or off): the driving screen turns it into a short vibration. */
    val maneuverCues = MutableSharedFlow<Unit>(extraBufferCapacity = 4)

    /** Points of closures on the current route; the router avoids them. Set by route preview and navigation. */
    val closures = MutableStateFlow<List<LatLng>>(emptyList())

    /** Route options for every request, local or server: read per call, so reroutes carry current closures. */
    private val optionsJson = { n: Int -> ValhallaOptions.build(settings.value.routeOptions, closures.value, settings.value.units, n).toString() }

    /** Engine configs and traffic working copies (spec §15.4). Not backed up; rebuilt from the pack when missing. */
    private val engineDir = File(app.noBackupFilesDir, if (settingsName == "settings") "valhalla" else "$settingsName-valhalla")
    private val valhallaBase by lazy {
        kotlinx.serialization.json.Json.parseToJsonElement(app.assets.open("valhalla-base.json").use { it.readBytes().decodeToString() })
            as kotlinx.serialization.json.JsonObject
    }
    private val trafficFresh = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * On-device Valhalla (spec §7.1): one engine per installed pack version. Each engine's traffic file is a working
     * copy of the pack's pristine one, made fresh the first time the engine opens in this process (so live speeds
     * written later never outlive the process). Engines of deleted or replaced packs are closed, and their files go.
     */
    val engineCache: org.privatenav.app.routing.EngineCache by lazy {
        org.privatenav.app.routing.EngineCache(::openEngine).also { cache ->
            scope.launch {
                packManager.registry.collect { reg ->
                    cache.retain(reg.packs)
                    val live = reg.packs.map { "${it.id}@${it.version}" }.toSet()
                    // A .tmp may be a config or traffic copy being written right now: those are left for its writer.
                    engineDir.listFiles().orEmpty()
                        .filter { it.isFile && !it.name.endsWith(".tmp") && it.name.removeSuffix(".json") !in live }.forEach { it.delete() }
                    File(engineDir, "traffic").listFiles().orEmpty()
                        .filter { !it.name.endsWith(".tmp") && it.name.removeSuffix(".tar") !in live }.forEach { it.delete() }
                    // A version whose copy was deleted gets a fresh one if it becomes live again (after a rollback).
                    trafficFresh.retainAll(live)
                    // Under the live-traffic lock, so a file is never closed under the expiry timer's or a tile's write.
                    trafficWork { dropLiveTraffic { it !in live } }
                }
            }
        }
    }

    /**
     * [p]'s traffic working copy (`noBackupFilesDir/<engines>/traffic/<id>@<version>.tar`), made fresh from the pack's
     * pristine file the first time this process needs it (engine or live speeds), so live speeds never outlive the
     * process (spec §8.3 rule 2: cleared at app start).
     */
    private fun trafficCopy(p: org.privatenav.core.pack.InstalledPack): File = synchronized(trafficFresh) {
        val key = "${p.id}@${p.version}"
        val traffic = File(engineDir, "traffic/$key.tar")
        if (trafficFresh.add(key) && p.trafficPristine.isFile) {
            traffic.parentFile?.mkdirs()
            val tmp = File(traffic.path + ".tmp")
            p.trafficPristine.copyTo(tmp, overwrite = true)
            java.nio.file.Files.move(tmp.toPath(), traffic.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
        traffic
    }

    /** One pack version's live speeds and its open working copy (opened when first written). */
    private inner class PackTraffic(val pack: org.privatenav.core.pack.InstalledPack) {
        private var open: org.privatenav.core.traffic.TrafficTar? = null
        private var failed = false
        private var closed = false

        @Synchronized fun tar(): org.privatenav.core.traffic.TrafficTar? {
            // Once dropped (the version was replaced or deleted), never reopened: that would recreate its working copy.
            if (open == null && !failed && !closed) {
                open = try {
                    trafficCopy(pack).takeIf { it.isFile }?.let { org.privatenav.core.traffic.TrafficTar(it) }
                } catch (_: java.io.IOException) {
                    failed = true // not a traffic file this code can write: traffic stays off for this pack version
                    null
                }
            }
            return open
        }

        @Synchronized fun close() {
            closed = true
            try {
                open?.close()
            } catch (_: java.io.IOException) {
                // Closing a file only being read back: nothing is lost.
            }
            open = null
        }

        // A data.sqlite that can't be opened right now throws, so LiveTraffic doesn't remember the key as missing.
        val live = org.privatenav.core.traffic.LiveTraffic({ tar() }, { key ->
            onSegmentLookup(key)
            (packData(pack) ?: throw java.io.IOException("data.sqlite unavailable")).segment(key)?.edgeId
        }, nowMs)
    }

    private val packTraffic = HashMap<String, PackTraffic>()

    /** The live speeds of [p]'s version (spec §7.1); created on first use. */
    fun liveTraffic(p: org.privatenav.core.pack.InstalledPack): org.privatenav.core.traffic.LiveTraffic =
        synchronized(packTraffic) { packTraffic.getOrPut("${p.id}@${p.version}") { PackTraffic(p) } }.live

    private fun dropLiveTraffic(gone: (String) -> Boolean) {
        val dropped = synchronized(packTraffic) { packTraffic.filterKeys(gone).also { packTraffic.keys.removeAll(it.keys) } }
        dropped.values.forEach { it.close() }
    }

    /**
     * Speeds just read from a hub for [tile] (route tiles and decoys alike, spec §8.3 rule 3): written into the
     * traffic copy of the pack covering the tile, and anything stale there is zeroed. Off-pack speeds touch no file.
     */
    suspend fun onHubSpeeds(tile: Tile12, speeds: List<org.privatenav.core.hub.TileSpeed>) {
        if (serverRepository.registry.value.servers.isEmpty()) return
        val pack = packFor(tile) ?: return
        // This phone's router never sees the file for this version (spec §7.4 "off"): nothing to write.
        if (trafficMode(pack) == org.privatenav.app.traffic.TrafficMode.OFF) return
        // data.sqlite lookups, file writes and an fsync: never on the caller's (often the main) thread, one at a time,
        // and never while the probe runs (it would overwrite or zero the probe's 5 km/h).
        trafficWork {
            if (trafficMode(pack) == org.privatenav.app.traffic.TrafficMode.OFF) return@trafficWork
            onTrafficWork()
            val live = liveTraffic(pack)
            // Best effort: a bug in the lookup or the write drops this tile's speeds and is counted (never logged with
            // keys or places). Map, preview and driving all reach here, and none of them may crash on traffic.
            try {
                live.update(speeds)
                live.expire()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                liveTrafficErrors.incrementAndGet()
            }
        }
    }

    /** The expiry timer's step: speeds not read again for 15 minutes are zeroed (spec §8.3 rule 2). */
    internal suspend fun expireLiveTraffic() = trafficWork {
        onTrafficWork()
        eachLiveTraffic { it.expire() }
    }

    /** With no hub saved: every pack's live speeds are zeroed. */
    internal suspend fun clearLiveTraffic() = trafficWork {
        onTrafficWork()
        eachLiveTraffic { it.clear() }
    }

    /**
     * Runs [op] on every pack version's live traffic. Like a tile's write, a failure (a bug, or a file error) is counted
     * and never logged, and the other versions and the timer go on (spec §8.3 rule 2 still holds after one failure).
     */
    private fun eachLiveTraffic(op: (org.privatenav.core.traffic.LiveTraffic) -> Unit) {
        for (t in synchronized(packTraffic) { packTraffic.values.toList() }) {
            try {
                op(t.live)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                liveTrafficErrors.incrementAndGet()
            }
        }
    }

    /** Test seam: closes [p]'s open traffic file under its writer, as a pack update or delete racing a write would. */
    internal fun closeTrafficUnderWriter(p: org.privatenav.core.pack.InstalledPack) {
        synchronized(packTraffic) { packTraffic["${p.id}@${p.version}"] }?.tar()?.close()
    }

    /** Test seam: the pack versions ("id@version") whose live traffic is held open. */
    internal fun liveTrafficVersions(): Set<String> = synchronized(packTraffic) { packTraffic.keys.toSet() }

    /** Where every live-traffic write runs: off the main thread, one at a time. */
    private val trafficIo = Dispatchers.IO.limitedParallelism(1)

    /**
     * Held for the whole of each live-traffic write and of the probe. [trafficIo] alone serializes only running code:
     * the probe suspends in the engine, and a tile update, the expiry timer or the no-hub clear could otherwise run
     * between its steps (P5 re-review 1).
     */
    private val trafficMutex = kotlinx.coroutines.sync.Mutex()

    private suspend fun <T> trafficWork(block: suspend () -> T): T = withContext(trafficIo) { trafficMutex.withLock { block() } }

    /** Test seam: called before each live-traffic segment lookup in data.sqlite. */
    internal var onSegmentLookup: (String) -> Unit = {}

    /** Live-traffic writes that failed unexpectedly (a bug, not an unreadable file); their tile's speeds were dropped. */
    val liveTrafficErrors = java.util.concurrent.atomic.AtomicInteger()

    /** Test seam: called where live-traffic work runs (on [trafficIo]). */
    internal var onTrafficWork: () -> Unit = {}

    /** Test seam: called as the traffic probe starts, inside its lock. */
    internal var onProbeRun: suspend () -> Unit = {}

    /**
     * Modes the probe found in this process, by "id@version", and versions being probed right now. Read before
     * [settings], whose copy of a stored mode arrives a moment after the write (P5 re-review 2).
     */
    private val probedModes = java.util.concurrent.ConcurrentHashMap<String, org.privatenav.app.traffic.TrafficMode>()
    private val probing = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * The traffic mode found for [p]'s version on this phone (spec §7.4); null until the probe ran, and while it runs
     * (the "off" stored meanwhile only guards against a crash inside the probe).
     */
    fun trafficMode(p: org.privatenav.core.pack.InstalledPack): org.privatenav.app.traffic.TrafficMode? {
        val key = "${p.id}@${p.version}"
        probedModes[key]?.let { return it }
        if (key in probing) return null
        return org.privatenav.app.traffic.TrafficMode.of(settings.value.trafficModes[key])
    }

    private val trafficProbe by lazy {
        org.privatenav.app.traffic.TrafficProbe(
            engineCache,
            { p -> synchronized(packTraffic) { packTraffic.getOrPut("${p.id}@${p.version}") { PackTraffic(p) } }.tar() ?: throw java.io.IOException("no traffic file") },
            { p, key -> packData(p)?.segment(key)?.edgeId },
            { p, edges -> liveTraffic(p).reapply(edges) },
        )
    }
    private val probeLock = kotlinx.coroutines.sync.Mutex()
    private val probeErrors = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val lastReopen = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Before each on-device route (spec §7.4): with a hub saved and this version's mode unknown, the probe runs once
     * (the mode is stored as "off" while it runs, so a native crash inside it is never repeated); in "reopen" mode
     * the engine is opened again when speeds changed, at most every 2 minutes.
     */
    private suspend fun trafficStep(p: org.privatenav.core.pack.InstalledPack) {
        if (serverRepository.registry.value.servers.isEmpty()) return
        val key = "${p.id}@${p.version}"
        // One probe at a time (a preview and a reroute can start together); the second sees the first's mode, from
        // memory, since the settings copy may not have caught up yet. Live-traffic writes wait for the probe.
        val mode = trafficMode(p) ?: probeLock.withLock {
            probedModes[key] ?: trafficMode(p) ?: trafficWork {
                probing += key
                val off = org.privatenav.app.traffic.TrafficMode.OFF
                try {
                    settingsStore.update { it.copy(trafficModes = it.trafficModes + (key to off.key)) }
                    onProbeRun()
                    val found = trafficProbe.run(p)
                    settingsStore.update { it.copy(trafficModes = it.trafficModes + (key to found.key)) }
                    probedModes[key] = found
                    lastReopen[key] = nowMs()
                    found
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    // A probe that threw (a file or database error) is not a native crash: the stored "off" is taken
                    // back so a later route probes again, a bounded number of times per process (final review
                    // Minor 4). This route goes without live speeds; after the last try "off" stays.
                    if (probeErrors.merge(key, 1, Int::plus)!! < MAX_PROBE_ERRORS) {
                        try {
                            settingsStore.update { it.copy(trafficModes = it.trafficModes - key) }
                        } catch (u: Exception) {
                            if (u is kotlinx.coroutines.CancellationException) throw u
                        }
                    } else {
                        probedModes[key] = off
                    }
                    off
                } finally {
                    probing -= key
                }
            }
        }
        val now = nowMs()
        if (org.privatenav.app.traffic.TrafficReopen.due(mode, liveTraffic(p).changedSinceMs, lastReopen[key] ?: 0L, now)) {
            engineCache.reopen(p)
            lastReopen[key] = now
        }
    }

    private fun openEngine(p: org.privatenav.core.pack.InstalledPack): org.privatenav.app.routing.ValhallaEngine {
        val traffic = trafficCopy(p)
        val config = org.privatenav.core.routing.LocalValhallaConfig.write(valhallaBase, p, traffic, engineDir)
        return org.privatenav.app.routing.MobileValhallaEngine(config)
    }

    /**
     * Where each route request goes (spec §7.3): the pack's engine when one pack holds the whole trip, else the full
     * server covering the start (v1 rules), else nowhere ("outside your maps"). Hub-only servers never route.
     */
    val routeProvider = org.privatenav.app.routing.SwitchingRouteProvider(
        choose = { points ->
            org.privatenav.core.services.chooseRoute(packManager.registry.value, serverRepository.registry.value, points) { engineCache.available }
        },
        // The pack is looked up again when the route runs, so an update confirmed in between never reopens the old one.
        local = { p ->
            org.privatenav.app.routing.LocalRouteProvider(
                engineCache, { packManager.registry.value.packs.firstOrNull { it.id == p.id } ?: p }, optionsJson, beforeRoute = ::trafficStep,
            )
        },
        server = { s ->
            org.privatenav.app.routing.PrivateNavRouteProvider(http, { s.info.services.routing?.trimEnd('/')?.plus("/route") }, optionsJson)
        },
    )

    private val engineLazy = lazy {
        NavigationEngine(
            context = app,
            http = http,
            location = gps,
            routes = routeProvider,
            // Rerouting works anywhere a route could come from (spec §7.3 "same rule"): a pack's routing area (its
            // coverage plus the buffer) or a full server's area. Where it goes is the route chooser's answer.
            insideCoverage = {
                val here = gps.lastFix
                here == null || org.privatenav.core.services.canRerouteFrom(packManager.registry.value, serverRepository.registry.value, here)
            },
        ).also { engine ->
            // Installed before any trip starts, so the first instruction of the first trip is spoken too.
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            engine.setSpokenObserver(
                ClipInstructionObserver(
                    clipPlayer,
                    cueFor = { id -> cueForUtterance(engine.core.state.value.tripState, id) },
                    units = { settings.value.units },
                    mode = { settings.value.voiceMode },
                    onManeuver = { maneuverCues.tryEmit(Unit) },
                    post = { r -> main.post(r) },
                ),
            )
        }
    }
    val navigationEngine: NavigationEngine by engineLazy

    /** True while Ferrostar is guiding a trip (only checked if the engine was ever created). */
    fun tripRunning(): Boolean =
        engineLazy.isInitialized() && engineLazy.value.core.state.value.tripState is uniffi.ferrostar.TripState.Navigating

    /**
     * The hub of the server whose area contains [p] (the primary when the position is unknown); null
     * outside every saved server's area, so nothing is sent there.
     */
    fun hubFor(p: LatLng?): HubClient? = serverRepository.registry.value.hubFor(p)?.let(::hubOf)

    /** The hub of the saved server at [address]; null when that server is no longer saved (nothing is sent). */
    fun hubAt(address: String?): HubClient? =
        serverRepository.registry.value.servers.firstOrNull { it.address == address }?.let(::hubOf)

    private fun hubOf(s: Server) = HubClient(http, s.address, submitHttp::newClient)

    val mapStyles = MapStyleLoader(http)

    /** Installed map packs (app-private files, never backed up) and their downloads. Separate client per source. */
    val packStore = org.privatenav.core.pack.PackStore(File(app.filesDir, if (settingsName == "settings") "packs" else "$settingsName-packs"))
    val packManager: org.privatenav.app.packs.PackManager by lazy {
        org.privatenav.app.packs.PackManager(
            context = app,
            store = packStore,
            settingsStore = settingsStore,
            settings = settings,
            scope = scope,
            allowCleartextLocal = BuildConfig.DEBUG,
            engineValhallaVersion = org.privatenav.app.routing.EngineVersions.VALHALLA,
            probe = { p -> org.privatenav.app.packs.PackProbe.run(engineCache, p) },
        )
    }

    /** One open search.sqlite per installed pack version; replaced or deleted versions are closed as they go. */
    private val searchDbs by lazy {
        org.privatenav.core.pack.PackDbCache("search").also { cache ->
            scope.launch { packManager.registry.collect { reg -> cache.retain(reg.packs) } }
        }
    }

    /** On-device search over every installed pack (spec §7.6). Never touches the network. */
    val localSearch = org.privatenav.core.search.LocalSearch(
        dbs = { searchDbs.current(packManager.registry.value.packs) },
        onError = { _, e ->
            localSearchErrors.incrementAndGet()
            // The error class only: SQLite's message can quote the query, and what was typed is never logged.
            android.util.Log.w("PrivateNav", "local search failed: ${e.cause?.javaClass?.simpleName ?: e.javaClass.simpleName}")
        },
    )

    /** SQL errors local search met in this process (a broken pack or a query bug); tests expect 0. */
    val localSearchErrors = java.util.concurrent.atomic.AtomicInteger()

    private val packsStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Once per process, from the first activity: [PackManager.startUp] in the background. */
    fun startPacks() {
        if (packsStarted.compareAndSet(false, true)) scope.launch { packManager.startUp() }
    }

    /** Set by a map notice's action: Settings › Maps starts "Get maps" / "Check for updates" when it opens. */
    @Volatile var checkMapsOnOpen: Boolean = false

    /** Set by the "map update available" notification's tap; the activity opens Settings › Maps and clears it. */
    val openMapsRequest = MutableStateFlow(false)

    /** Set when a trip is ended early: the stops left, for "Trip ended [Resume]" on the map. Memory only. */
    val endedTrip = MutableStateFlow<List<Place>?>(null)

    /** Stops of the trip being previewed or driven. Memory only; cleared when the trip ends or arrives. */
    val tripStops = MutableStateFlow<List<Place>>(emptyList())

    /** Set while route preview waits for search to pick an extra stop. */
    val stopPicker = MutableStateFlow<((Place) -> Unit)?>(null)

    /** All speech goes through the arbiter, so alerts never cut off a turn instruction (audit R6). */
    val clipPlayer = SpeechArbiter(AssetClipPlayer(app))

    /** The Ferrostar trip as the navigation screen sees it (one for the app's lifetime). */
    val driveSource: DriveSource by lazy { EngineDriveSource(this, scope) }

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
        // Native errors can carry tile URLs (coordinates): keep MapLibre's own logging off outside debug builds.
        org.maplibre.android.log.Logger.setVerbosity(
            if (BuildConfig.DEBUG) org.maplibre.android.log.Logger.WARN else org.maplibre.android.log.Logger.NONE,
        )
        mapHttpInstalled = true
    }

    init {
        scope.launch { serverRepository.load() }
        // "Check automatically": scheduled only while on and its source's sheet is accepted; cancelled when that
        // changes. At start with it off nothing is touched (a check left over finds the setting off and stops itself).
        scope.launch {
            var first = true
            settingsStore.settings
                .map { it.autoUpdateChecks && packManager.source(it).catalogUrl.toString() in it.disclosedSources }
                .distinctUntilChanged()
                .collect { on ->
                    if (on || !first) packManager.syncUpdateChecks(settingsStore.current())
                    first = false
                }
        }
        // The "Report hazard" launcher shortcut exists only while a hub is saved (spec §7.8).
        scope.launch { hubConfigured.collect { ReportShortcut.sync(app, it) } }
        // No hub configured: every pack's live speeds are zeroed, and none are written until a server is added.
        scope.launch {
            serverRepository.registry.collect { reg ->
                if (reg.servers.isEmpty()) clearLiveTraffic()
            }
        }
        // Speeds not read again for 15 minutes are zeroed even while no tile is fetched (spec §8.3 rule 2).
        scope.launch {
            while (true) {
                kotlinx.coroutines.delay(60_000)
                expireLiveTraffic()
            }
        }
    }

    companion object {
        const val SHORTCUT_WAIT_MS = 10_000L

        /** Probes of one pack version that may throw in a process before its traffic mode stays "off". */
        const val MAX_PROBE_ERRORS = 3
    }
}

/** Camera alerts are allowed here ([offered]); [by] names who says so (a pack or a server), for the Settings copy. */
data class CameraOffer(val offered: Boolean, val by: String?)
