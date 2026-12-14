package org.privatenav.app.traffic

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.installFixturePack
import org.privatenav.app.testing.testGraph
import org.privatenav.app.testing.testServer
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Tile12
import org.privatenav.core.hub.TileSpeed
import org.privatenav.core.testing.FixturePacks
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.atomic.AtomicInteger

/** Live-traffic work (data.sqlite lookups, traffic file writes, fsync) never runs on the caller's thread (review I3). */
@RunWith(RobolectricTestRunner::class)
class HubSpeedsThreadTest {
    @Test fun hubSpeedsAreWrittenOffTheCallersThreadOneAtATime() {
        val graph = testGraph()
        installFixturePack(graph.packStore, FixturePacks())
        runBlocking { graph.serverRepository.add(testServer(), makePrimary = true) }
        awaitTrue { graph.serverRepository.registry.value.servers.isNotEmpty() }
        val caller = Thread.currentThread()
        val threads = java.util.Collections.synchronizedList(mutableListOf<Thread>())
        val inside = AtomicInteger()
        var overlapped = false
        graph.onTrafficWork = {
            threads += Thread.currentThread()
            if (inside.incrementAndGet() > 1) overlapped = true
            Thread.sleep(20)
            inside.decrementAndGet()
        }
        val tile = Tile12.of(LatLng(32.65, -83.3))
        runBlocking {
            (1..4).map { async { graph.onHubSpeeds(tile, listOf(TileSpeed(segment = "9f2c4e6a8b0d1f35", speedKmh = 20))) } }.awaitAll()
        }
        assertEquals(4, threads.size)
        assertTrue("never on the caller's thread", threads.none { it == caller })
        assertTrue("tile updates are serialized", !overlapped)
    }
}
