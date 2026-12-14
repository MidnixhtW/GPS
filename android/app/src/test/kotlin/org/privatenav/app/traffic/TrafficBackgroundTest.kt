package org.privatenav.app.traffic

import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.testing.FakeHub
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.installFixturePack
import org.privatenav.app.testing.reply
import org.privatenav.app.testing.testGraph
import org.privatenav.app.testing.testServer
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Tile12
import org.privatenav.core.hub.TileSpeed
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.speeds.SegmentKey
import org.privatenav.core.testing.FixtureData
import org.privatenav.core.testing.FixturePacks
import org.privatenav.core.testing.SyntheticTraffic
import org.robolectric.RobolectricTestRunner

/**
 * Final review I1: the background live-traffic writers (the 15-minute expiry timer and the no-hub clear) never crash
 * the app, a pack update or delete never closes the traffic file under a writer, and any other exception in the
 * app's background scope is counted and dropped.
 */
@RunWith(RobolectricTestRunner::class)
class TrafficBackgroundTest {
    private var now = 1_000_000_000L
    private val start = LatLng(33.74, -84.388)
    private val shape = listOf(start, LatLng(33.745, -84.388))
    private val key = SegmentKey.of(4242, shape)
    private val hub = FakeHub { reply(200, "[]") }
    private val graph = testGraph(nowMs = { now })

    @After fun close() = hub.close()

    /** A pack with live traffic on, holding one speed read 16 minutes ago (so the next expiry writes). */
    private fun packWithStaleSpeed(): InstalledPack {
        val fx = FixturePacks()
        val data = FixtureData.bytes(listOf(FixtureData.Seg(key, 4242, 0, 21784, "primary", shape)))
        installFixturePack(graph.packStore, fx, fx.pack(raw = mapOf("data" to data, "traffic" to SyntheticTraffic.bytes(listOf(21784 to 4)))))
        runBlocking {
            graph.packManager.startUp()
            graph.serverRepository.add(testServer(base = hub.base), makePrimary = true)
        }
        awaitTrue { graph.serverRepository.registry.value.servers.isNotEmpty() && graph.packManager.registry.value.packs.isNotEmpty() }
        val p = graph.packManager.registry.value.packs.single()
        runBlocking { graph.settingsStore.update { it.copy(trafficModes = mapOf("${p.id}@${p.version}" to TrafficMode.LIVE.key)) } }
        awaitTrue { graph.settings.value.trafficModes.isNotEmpty() }
        runBlocking { graph.onHubSpeeds(Tile12.of(start), listOf(TileSpeed(segment = key, speedKmh = 20))) }
        assertEquals(0, graph.liveTrafficErrors.get())
        now += 16 * 60_000L
        return p
    }

    @Test fun expiryWithItsFileClosedUnderItIsCountedNotThrown() {
        val p = packWithStaleSpeed()
        graph.onTrafficWork = { graph.closeTrafficUnderWriter(p) }
        runBlocking { graph.expireLiveTraffic() }
        assertEquals(1, graph.liveTrafficErrors.get())
        // The timer goes on: the next step runs too.
        graph.onTrafficWork = {}
        runBlocking { graph.expireLiveTraffic() }
    }

    @Test fun noHubClearWithItsFileClosedUnderItIsCountedNotThrown() {
        val p = packWithStaleSpeed()
        graph.onTrafficWork = { graph.closeTrafficUnderWriter(p) }
        runBlocking { graph.clearLiveTraffic() }
        assertEquals(1, graph.liveTrafficErrors.get())
    }

    /** A pack deleted while the expiry writes: its file is closed only once the write is done. */
    @Test fun aPackDeletedDuringExpiryWaitsForTheWrite() {
        val p = packWithStaleSpeed()
        graph.engineCache // starts the registry collector that drops a gone version's live traffic
        val version = "${p.id}@${p.version}"
        var deleting = false
        var openDuringWrite = false
        graph.onTrafficWork = {
            if (!deleting) {
                deleting = true
                graph.scope.launch { graph.packManager.delete(p.id) }
                val end = System.currentTimeMillis() + 5_000
                while (graph.packManager.registry.value.packs.isNotEmpty() && System.currentTimeMillis() < end) Thread.sleep(10)
                Thread.sleep(300) // without the lock, the registry collector closes the file now, under this write
                openDuringWrite = version in graph.liveTrafficVersions()
            }
        }
        runBlocking { graph.expireLiveTraffic() }
        assertEquals("the gone version's file stays open until the write is done", true, openDuringWrite)
        awaitTrue { version !in graph.liveTrafficVersions() }
        assertEquals(0, graph.liveTrafficErrors.get())
        assertEquals(0, graph.backgroundErrors.get())
    }

    @Test fun anExceptionInTheBackgroundScopeIsCountedAndDropped() {
        graph.scope.launch { throw IllegalStateException("a bug in background work") }
        awaitTrue { graph.backgroundErrors.get() == 1 }
        // The scope still runs later work.
        var ran = false
        graph.scope.launch { ran = true }
        awaitTrue { ran }
    }
}
