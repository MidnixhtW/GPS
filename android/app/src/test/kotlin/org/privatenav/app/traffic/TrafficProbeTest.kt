package org.privatenav.app.traffic

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.privatenav.app.routing.EngineCache
import org.privatenav.app.routing.ValhallaEngine
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.pack.PackFormat
import org.privatenav.core.testing.FixturePacks
import org.privatenav.core.testing.SyntheticTraffic
import org.privatenav.core.traffic.TrafficTar
import java.io.File

class TrafficProbeTest {
    @get:Rule val tmp = TemporaryFolder()

    private val pack = FixturePacks().pack().let { b ->
        InstalledPack("georgia", "2027-01-02", File("/nonexistent"), PackFormat.parseManifest(b.manifestBytes))
    }
    private val probeKey = pack.manifest.probe!!.segments.single()
    private val edge = SyntheticTraffic.edgeId(21784, 1)
    private val file by lazy { tmp.newFile("traffic.tar").also { it.writeBytes(SyntheticTraffic.bytes(listOf(21784 to 4))) } }
    private val tar by lazy { TrafficTar(file) }

    @After fun close() = tar.close()

    /** How a fake engine sees the traffic file: never, only when (re)opened, or at every route. */
    private enum class Sees { NEVER, AT_OPEN, LIVE }

    private inner class Engine(private val sees: Sees) : ValhallaEngine {
        private val atOpen = speedNow()
        val requests = mutableListOf<String>()

        private fun speedNow(): Long = TrafficTar(file).use { it.read(edge) }

        override fun route(requestJson: String): String {
            requests += requestJson
            val slow = when (sees) {
                Sees.NEVER -> false
                Sees.AT_OPEN -> atOpen != 0L
                Sees.LIVE -> speedNow() != 0L
            }
            val time = if (slow) 400.0 else 100.0
            return """{"trip":{"legs":[{"summary":{"time":$time}}],"summary":{"length":1.5,"time":$time},"status":0}}"""
        }

        override fun close() {}
    }

    private val engines = mutableListOf<Engine>()

    private fun cache(sees: Sees) = EngineCache { Engine(sees).also { engines += it } }

    private fun probe(cache: EngineCache, edgeFor: (String) -> Long? = { if (it == probeKey) edge else null }) =
        TrafficProbe(cache, { tar }, { _, key -> edgeFor(key) })

    @Test fun liveWhenSeenImmediately() = runBlocking {
        assertEquals(TrafficMode.LIVE, probe(cache(Sees.LIVE)).run(pack))
        // Live speeds apply only with the current time: every probe route asks for it.
        val body = Json.parseToJsonElement(engines.first().requests.first()).jsonObject
        assertEquals("0", body["date_time"]!!.jsonObject["type"].toString())
    }

    @Test fun reopenWhenSeenAfterReopen() = runBlocking {
        assertEquals(TrafficMode.REOPEN, probe(cache(Sees.AT_OPEN)).run(pack))
        assertTrue("reopened at least once", engines.size >= 2)
    }

    @Test fun offWhenNeverSeen() = runBlocking {
        assertEquals(TrafficMode.OFF, probe(cache(Sees.NEVER)).run(pack))
    }

    @Test fun noProbeMeansReopen() = runBlocking {
        val bare = pack.copy(manifest = pack.manifest.copy(probe = null))
        assertEquals(TrafficMode.REOPEN, probe(cache(Sees.LIVE)).run(bare))
        // A probe whose segments the pack doesn't hold can't be run either.
        assertEquals(TrafficMode.REOPEN, probe(cache(Sees.LIVE)) { null }.run(pack))
        assertEquals(0L, tar.read(edge))
    }

    @Test fun probeSegmentsZeroedAfter() = runBlocking {
        for (sees in Sees.values()) {
            probe(cache(sees)).run(pack)
            assertEquals(sees.name, 0L, tar.read(edge))
        }
        // In reopen mode the engine is opened again after zeroing, so the 5 km/h never reaches a real route.
        engines.clear()
        val c = cache(Sees.AT_OPEN)
        probe(c).run(pack)
        val route = c.use(pack) { it.route("{}") }
        assertTrue(route, route.contains("\"time\":100.0"))
    }

    @Test fun liveSpeedsAreRestoredAfterTheProbeZeroes() = runBlocking {
        // A live speed already on a probe edge is written back once the probe has zeroed its own 5 km/h.
        for (sees in Sees.values()) {
            val seen = mutableListOf<Pair<Set<Long>, Long>>()
            TrafficProbe(cache(sees), { tar }, { _, key -> if (key == probeKey) edge else null }) { _, edges ->
                seen += edges to tar.read(edge)
            }.run(pack)
            assertEquals(sees.name, listOf(setOf(edge) to 0L), seen)
        }
    }

    @Test fun exceptionMeansOffAndRoutingStillWorks() = runBlocking {
        var calls = 0
        val flaky = EngineCache {
            object : ValhallaEngine {
                override fun route(requestJson: String): String {
                    calls++
                    if (calls == 2) throw IllegalStateException("actor gone")
                    return """{"trip":{"legs":[{"summary":{"time":100}}],"summary":{"time":100},"status":0}}"""
                }
                override fun close() {}
            }
        }
        assertEquals(TrafficMode.OFF, probe(flaky).run(pack))
        assertEquals(0L, tar.read(edge))
        // The engine still routes afterwards.
        assertTrue(flaky.use(pack) { it.route("{}") }.contains("\"status\":0"))
        // A traffic file that can't be opened is OFF too, and nothing is thrown.
        val broken = TrafficProbe(cache(Sees.LIVE), { throw java.io.IOException("no file") }, { _, _ -> edge })
        assertEquals(TrafficMode.OFF, broken.run(pack))
    }

    @Test fun reopenModeReopensAtMostEvery2MinutesAndOnlyAfterAChange() {
        val min = 60_000L
        // Nothing changed since the last reopen: never.
        assertEquals(false, TrafficReopen.due(TrafficMode.REOPEN, changedSinceMs = 0, lastReopenMs = 0, nowMs = 10 * min))
        assertEquals(false, TrafficReopen.due(TrafficMode.REOPEN, changedSinceMs = 5 * min, lastReopenMs = 6 * min, nowMs = 10 * min))
        // Changed, but reopened less than 2 minutes ago: not yet.
        assertEquals(false, TrafficReopen.due(TrafficMode.REOPEN, changedSinceMs = 9 * min, lastReopenMs = 8 * min + 1, nowMs = 10 * min))
        assertEquals(true, TrafficReopen.due(TrafficMode.REOPEN, changedSinceMs = 9 * min, lastReopenMs = 8 * min, nowMs = 10 * min))
        // Other modes never reopen for traffic.
        for (m in listOf(TrafficMode.LIVE, TrafficMode.OFF, null)) {
            assertEquals(false, TrafficReopen.due(m, changedSinceMs = 9 * min, lastReopenMs = 0, nowMs = 10 * min))
        }
    }
}
