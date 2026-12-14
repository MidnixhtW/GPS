package org.privatenav.app.traffic

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.routing.toWaypoints
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.installFixturePack
import org.privatenav.app.testing.testGraph
import org.privatenav.app.testing.testServer
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Tile12
import org.privatenav.core.hub.TileSpeed
import org.privatenav.core.testing.FixturePacks
import org.privatenav.core.testing.SyntheticTraffic
import org.robolectric.RobolectricTestRunner
import uniffi.ferrostar.GeographicCoordinate
import uniffi.ferrostar.UserLocation
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/** The traffic probe runs once per pack version, and no live-traffic write lands while it runs (P5 re-review 1, 2). */
@RunWith(RobolectricTestRunner::class)
class TrafficLockTest {
    private val atlanta = LatLng(33.75, -84.39)
    private val here = UserLocation(GeographicCoordinate(atlanta.lat, atlanta.lon), 5.0, null, Instant.ofEpochMilli(1_000), null)
    private val stops = listOf(LatLng(33.76, -84.38)).toWaypoints()

    /** A pack with a real traffic file whose probe keys aren't in its data: the probe ends "reopen" without routing. */
    private fun graphWithPackAndHub() = testGraph().also { graph ->
        val fx = FixturePacks()
        installFixturePack(graph.packStore, fx, fx.pack(raw = mapOf("traffic" to SyntheticTraffic.bytes(listOf(21784 to 4)))))
        runBlocking { graph.serverRepository.add(testServer(), makePrimary = true) }
        awaitTrue { graph.serverRepository.registry.value.servers.isNotEmpty() && graph.packManager.registry.value.packs.isNotEmpty() }
    }

    /** A route, ignoring the failure after the traffic step (Ferrostar's native adapter can't load on the JVM). */
    private suspend fun route(graph: org.privatenav.app.AppGraph) {
        try {
            graph.routeProvider.getRoutes(here, stops)
        } catch (_: Exception) {
        }
    }

    @Test fun twoRoutesAtOnceProbeOnce() {
        repeat(5) {
            val graph = graphWithPackAndHub()
            val runs = AtomicInteger()
            graph.onProbeRun = { runs.incrementAndGet(); delay(30) }
            runBlocking(Dispatchers.Default) { (1..2).map { async { route(graph) } }.awaitAll() }
            runBlocking { route(graph) }
            assertEquals("one probe per pack version", 1, runs.get())
        }
    }

    /**
     * P5 Minor 2, deterministically (review P6 Minor 9): the probed mode is read from memory, so a settings copy that
     * doesn't have it yet (here: has it removed) never starts a second probe for the same pack version.
     */
    @Test fun theProbedModeIsReadFromMemoryNotTheSettingsCopy() {
        val graph = graphWithPackAndHub()
        val runs = AtomicInteger()
        graph.onProbeRun = { runs.incrementAndGet() }
        runBlocking { route(graph) }
        assertEquals(1, runs.get())
        runBlocking { graph.settingsStore.update { it.copy(trafficModes = emptyMap()) } }
        awaitTrue { graph.settings.value.trafficModes.isEmpty() }
        runBlocking { route(graph) }
        assertEquals("the settings copy lacking the mode starts no second probe", 1, runs.get())
    }

    @Test fun hubSpeedsDuringTheProbeWaitForIt() {
        val graph = graphWithPackAndHub()
        val started = CompletableDeferred<Unit>()
        val probeEnded = java.util.concurrent.atomic.AtomicLong()
        graph.onProbeRun = {
            started.complete(Unit)
            delay(300)
            probeEnded.set(System.nanoTime())
        }
        val workAt = java.util.Collections.synchronizedList(mutableListOf<Long>())
        graph.onTrafficWork = { workAt += System.nanoTime() }
        val tile = Tile12.of(LatLng(32.65, -83.3))
        runBlocking(Dispatchers.Default) {
            val trip = async { route(graph) }
            started.await()
            graph.onHubSpeeds(tile, listOf(TileSpeed(segment = "9f2c4e6a8b0d1f35", speedKmh = 20)))
            trip.await()
        }
        assertEquals(TrafficMode.REOPEN, graph.trafficMode(graph.packManager.registry.value.packs.single()))
        assertEquals("the speeds are still written", 1, workAt.size)
        assertTrue("only after the probe finished", workAt.single() >= probeEnded.get() && probeEnded.get() != 0L)
    }

    /**
     * Final review Minor 4: a probe that throws (a file or database error, not a native crash) doesn't turn live
     * traffic off for good. The stored "off" is removed so a later route probes again, at most [AppGraph.MAX_PROBE_ERRORS]
     * times in a process; after that "off" stays.
     */
    @Test fun aProbeThatThrowsIsRetriedABoundedNumberOfTimes() {
        val graph = graphWithPackAndHub()
        val p = graph.packManager.registry.value.packs.single()
        val key = "${p.id}@${p.version}"
        val runs = AtomicInteger()
        graph.onProbeRun = { runs.incrementAndGet(); throw java.io.IOException("data.sqlite unavailable") }
        runBlocking { route(graph) }
        assertEquals(1, runs.get())
        awaitTrue { key !in graph.settings.value.trafficModes }
        assertEquals("unknown again, so the next route probes", null, graph.trafficMode(p))
        repeat(org.privatenav.app.AppGraph.MAX_PROBE_ERRORS + 1) { runBlocking { route(graph) } }
        assertEquals(org.privatenav.app.AppGraph.MAX_PROBE_ERRORS, runs.get())
        awaitTrue { graph.settings.value.trafficModes[key] == TrafficMode.OFF.key }
        assertEquals(TrafficMode.OFF, graph.trafficMode(p))
    }
}
