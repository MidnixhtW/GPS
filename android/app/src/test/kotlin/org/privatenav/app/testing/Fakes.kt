package org.privatenav.app.testing

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.privatenav.app.AppGraph
import org.privatenav.app.data.ServerChecker
import org.privatenav.core.server.CheckResult
import org.privatenav.core.server.Server
import org.privatenav.core.server.ServerInfo
import org.privatenav.core.server.ServerJson
import java.util.UUID

/** Records every address it is asked to check; answers from [answers] (default: Unreachable). */
class FakeChecker(var answers: (String) -> CheckResult = { CheckResult.Unreachable }) : ServerChecker {
    val checked = mutableListOf<String>()
    override suspend fun check(address: String): CheckResult {
        checked += address
        return answers(address)
    }
}

/** A square coverage around Atlanta. */
const val ATLANTA_SQUARE = """{"type":"Polygon","coordinates":[[[-85.0,33.0],[-84.0,33.0],[-84.0,34.5],[-85.0,34.5],[-85.0,33.0]]]}"""

fun serverInfo(
    name: String,
    base: String,
    logsOff: Boolean = true,
    coverage: String = ATLANTA_SQUARE,
    segments: Boolean = false,
    places: Boolean = false,
    cameras: Boolean? = null,
): ServerInfo =
    ServerJson.decodeFromString(
        ServerInfo.serializer(),
        """{"name":"$name","version":"1","coverage":$coverage,
           "services":{"routing":"$base/route-svc","tiles":"$base/tiles","search":"$base/search"${if (segments) ""","segments":"$base/segments"""" else ""}${if (places) ""","places":"$base/places/2026-12-01"""" else ""}},
           ${cameras?.let { """"features":{"camera_alerts":$it},""" } ?: ""}
           ${if (segments) """"map_data":{"version":"2026-12-01","state":"Georgia"},""" else ""}
           "privacy":{"access_logs":${!logsOff},"accounts":false}}""",
    )

fun testServer(
    name: String = "Georgia Community",
    base: String = "https://georgia.privatenav.example",
    logsOff: Boolean = true,
    coverage: String = ATLANTA_SQUARE,
    segments: Boolean = false,
    places: Boolean = false,
    cameras: Boolean? = null,
): Server = Server.from(base.trimEnd('/'), serverInfo(name, base.trimEnd('/'), logsOff, coverage, segments, places, cameras))!!

fun testGraph(checker: FakeChecker = FakeChecker(), nowMs: () -> Long = System::currentTimeMillis): AppGraph =
    AppGraph(ApplicationProvider.getApplicationContext<Application>(), "t-" + UUID.randomUUID(), checker, nowMs)

/** Waits for work that hops between the main looper and background threads (DataStore, Dispatchers.IO). */
fun awaitTrue(timeoutMs: Long = 5_000, condition: () -> Boolean) {
    val end = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < end) {
        // Advance the main looper's clock too, so delay() in viewModelScope moves on.
        org.robolectric.shadows.ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS)
        if (condition()) return
        Thread.sleep(20)
    }
    throw AssertionError("condition not met in $timeoutMs ms")
}

/** A MockWebServer playing a server's hub: records request paths, answers from [answer] (default: empty list). */
class FakeHub(var answer: (mockwebserver3.RecordedRequest) -> mockwebserver3.MockResponse = { mockwebserver3.MockResponse.Builder().code(200).body("[]").build() }) {
    val server = mockwebserver3.MockWebServer()
    val paths: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
    val bodies: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

    init {
        server.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest): mockwebserver3.MockResponse {
                paths += request.url.encodedPath + (request.url.query?.let { "?$it" } ?: "")
                bodies += request.body?.utf8() ?: ""
                return answer(request)
            }
        }
        server.start()
    }

    val base: String get() = server.url("/").toString().trimEnd('/')

    fun close() = server.close()
}

fun reply(code: Int, body: String = ""): mockwebserver3.MockResponse = mockwebserver3.MockResponse.Builder().code(code).body(body).build()

/** Lets real time pass for background work and the main looper's clock with it. */
fun pass(ms: Long) {
    val end = System.currentTimeMillis() + ms
    while (System.currentTimeMillis() < end) {
        org.robolectric.shadows.ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS)
        Thread.sleep(20)
    }
}

fun ferrostarRoute(points: List<org.privatenav.core.geo.LatLng>, distance: Double, duration: Double, road: String? = null): uniffi.ferrostar.Route {
    val geo = points.map { uniffi.ferrostar.GeographicCoordinate(it.lat, it.lon) }
    val step = uniffi.ferrostar.RouteStep(geo, distance, duration, road, emptyList(), "", emptyList(), emptyList(), null, emptyList(), null, null)
    return uniffi.ferrostar.Route(geo, uniffi.ferrostar.BoundingBox(geo.first(), geo.last()), distance, emptyList(), listOf(step))
}

/** A route summary along [points] taking [durationS]. */
fun summary(points: List<org.privatenav.core.geo.LatLng>, durationS: Double, distanceM: Double = 5_000.0, via: String? = null) =
    org.privatenav.app.routing.RouteSummary(ferrostarRoute(points, distanceM, durationS, via), durationS, distanceM, org.privatenav.core.geo.Polyline(points), via)

class FakeRouteSource(private val graph: AppGraph? = null) : org.privatenav.app.routing.RouteSource {
    var routes: List<org.privatenav.app.routing.RouteSummary> = emptyList()
    /** Answers per call (by call index); falls back to [routes]. */
    var answers: MutableList<List<org.privatenav.app.routing.RouteSummary>> = mutableListOf()
    var fail: Exception? = null
    val calls get() = stopsSeen.size
    val stopsSeen = mutableListOf<List<org.privatenav.core.geo.LatLng>>()
    val closuresSeen = mutableListOf<List<org.privatenav.core.geo.LatLng>>()

    override suspend fun routes(from: org.privatenav.core.geo.LatLng, stops: List<org.privatenav.core.geo.LatLng>): List<org.privatenav.app.routing.RouteSummary> {
        stopsSeen += stops
        closuresSeen += graph?.closures?.value ?: emptyList()
        fail?.let { throw it }
        return if (answers.isNotEmpty()) answers.removeAt(0) else routes
    }
}

class FakePlayer : org.privatenav.app.voice.ControllableClipPlayer {
    val played = mutableListOf<List<String>>()
    private val _muted = kotlinx.coroutines.flow.MutableStateFlow(false)
    override val muted: kotlinx.coroutines.flow.StateFlow<Boolean> = _muted
    val alerts = mutableListOf<List<String>>()
    override fun play(clips: List<String>) { played += clips }
    override fun playAlert(clips: List<String>) { alerts += clips; played += clips }
    override fun stop() {}
    override fun setMuted(m: Boolean) { _muted.value = m }
}

class FakeDriveSource(var line: org.privatenav.core.geo.Polyline? = null) : org.privatenav.app.routing.DriveSource {
    override val drive = kotlinx.coroutines.flow.MutableStateFlow(org.privatenav.app.routing.DriveState(navigating = true))
    override val fixes = kotlinx.coroutines.flow.MutableSharedFlow<org.privatenav.core.speeds.Fix>(extraBufferCapacity = 16)
    override val routeLine = kotlinx.coroutines.flow.MutableStateFlow(line)
    var stops: List<org.privatenav.core.geo.LatLng> = emptyList()
    val replaced = mutableListOf<org.privatenav.app.routing.RouteSummary>()
    var stopped = false
    override fun remainingStops() = stops
    override fun replace(route: org.privatenav.app.routing.RouteSummary) { replaced += route }
    override fun stop() { stopped = true }
}

fun idle() = org.robolectric.shadows.ShadowLooper.idleMainLooper()

/** A fixture pack committed into a store under [root] (files written straight to staging, as an install would). */
fun installFixturePack(
    root: java.io.File,
    fx: org.privatenav.core.testing.FixturePacks,
    b: org.privatenav.core.testing.FixturePacks.Built = fx.pack(),
): org.privatenav.core.pack.InstalledPack = installFixturePack(org.privatenav.core.pack.PackStore(root), fx, b)

/** The same into an existing store (committed, not confirmed: as if the app was killed during the check). */
fun installFixturePack(
    store: org.privatenav.core.pack.PackStore,
    fx: org.privatenav.core.testing.FixturePacks,
    b: org.privatenav.core.testing.FixturePacks.Built = fx.pack(),
): org.privatenav.core.pack.InstalledPack {
    val staging = store.staging(b.manifest.id, b.manifest.version)
    for (f in b.manifest.phoneFiles) {
        val raw = b.assets[f.url]!!
        java.io.File(staging, f.name).apply { parentFile!!.mkdirs() }
            .writeBytes(if (f.gzip) java.util.zip.GZIPInputStream(raw.inputStream()).readBytes() else raw)
    }
    return store.commit(b.manifest.id, b.manifest.version, b.manifestBytes, b.sigBytes)
}

/** Test WorkManager (synchronous executor) whose pack worker uses [graph]'s pack manager. */
fun initTestWorkManager(graph: AppGraph) {
    androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(
        ApplicationProvider.getApplicationContext(),
        androidx.work.Configuration.Builder()
            .setWorkerFactory(org.privatenav.app.packs.PackWorker.Factory { graph.packManager })
            .setExecutor(androidx.work.testing.SynchronousExecutor())
            .build(),
    )
}
