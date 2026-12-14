package org.privatenav.app.traffic

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.testing.FakeDriveSource
import org.privatenav.app.testing.FakeHub
import org.privatenav.app.testing.FakePlayer
import org.privatenav.app.testing.FakeRouteSource
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.idle
import org.privatenav.app.testing.installFixturePack
import org.privatenav.app.testing.reply
import org.privatenav.app.testing.testGraph
import org.privatenav.app.testing.testServer
import org.privatenav.app.ui.map.MapViewModel
import org.privatenav.app.ui.nav.NavigationViewModel
import org.privatenav.core.geo.BBox
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline
import org.privatenav.core.geo.Tile12
import org.privatenav.core.speeds.Fix
import org.privatenav.core.speeds.SegmentKey
import org.privatenav.core.testing.FixtureData
import org.privatenav.core.testing.FixturePacks
import org.privatenav.core.testing.SyntheticTraffic
import org.robolectric.RobolectricTestRunner

/**
 * P6 re-review I1: the live-traffic lookup rethrows bugs (core), but the app never crashes on a best-effort traffic
 * write. The tile's speeds are dropped, the failure is counted, and the map and the driving screen keep working.
 */
@RunWith(RobolectricTestRunner::class)
class TrafficLookupFailureTest {
    private var now = 1_000_000_000L
    private val start = LatLng(33.74, -84.388)
    private val shape = listOf(start, LatLng(33.745, -84.388))
    private val key = SegmentKey.of(4242, shape)
    private val hub = FakeHub { r ->
        when {
            r.url.encodedPath == "/v1/speeds" -> reply(200, """[{"segment":"$key","speed_kmh":20}]""")
            r.url.encodedPath == "/v1/reports" -> reply(200, """[{"id":"r1","type":"police","lat":33.742,"lon":-84.388,"source":"user","created_minute":16666,"last_confirmed_minute":16666}]""")
            else -> reply(200, "[]")
        }
    }
    private val graph = testGraph(nowMs = { now })

    @After fun close() = hub.close()

    private fun setUp() {
        val fx = FixturePacks()
        val data = FixtureData.bytes(listOf(FixtureData.Seg(key, 4242, 0, 21784, "primary", shape)))
        val built = fx.pack(raw = mapOf("data" to data, "traffic" to SyntheticTraffic.bytes(listOf(21784 to 4))))
        installFixturePack(graph.packStore, fx, built)
        runBlocking {
            graph.packManager.startUp()
            graph.serverRepository.add(testServer(base = hub.base), makePrimary = true)
        }
        awaitTrue { graph.serverRepository.registry.value.servers.isNotEmpty() && graph.packManager.registry.value.packs.isNotEmpty() }
        val p = graph.packManager.registry.value.packs.single()
        runBlocking { graph.settingsStore.update { it.copy(trafficModes = mapOf("${p.id}@${p.version}" to TrafficMode.LIVE.key)) } }
        awaitTrue { graph.settings.value.trafficModes.isNotEmpty() }
        graph.onSegmentLookup = { throw IllegalArgumentException("a bug in the lookup") }
    }

    @Test fun hubSpeedsSwallowAndCountALookupBug() {
        setUp()
        runBlocking { graph.onHubSpeeds(Tile12.of(start), listOf(org.privatenav.core.hub.TileSpeed(segment = key, speedKmh = 20))) }
        assertEquals(1, graph.liveTrafficErrors.get())
    }

    @Test fun mapKeepsWorking() {
        setUp()
        val vm = MapViewModel(graph, debounceMs = 10, toastMs = 60_000)
        vm.onViewport(BBox(-84.395, 33.735, -84.38, 33.75))
        awaitTrue { graph.liveTrafficErrors.get() > 0 }
        // The same refresh still shows the traffic line (from the hub's answer) and the next one still runs.
        awaitTrue { vm.state.value.traffic.isNotEmpty() }
        val before = hub.paths.size
        vm.onViewport(BBox(-84.396, 33.735, -84.381, 33.75))
        awaitTrue { hub.paths.size > before }
    }

    @Test fun drivingKeepsWorking() {
        setUp()
        val drive = FakeDriveSource(Polyline(listOf(start, LatLng(33.77, -84.388))))
        val vm = NavigationViewModel(graph, drive, FakeRouteSource(), nowMs = { now }, player = FakePlayer(), tickMs = 0, recheckMs = 0)
        vm.start(); idle()
        now += 1_000
        runBlocking { vm.onFix(Fix(start, 14.0, 0.0, 5.0, now)) }
        idle()
        runBlocking { vm.refreshAndRecheck() }
        assertTrue(graph.liveTrafficErrors.get() > 0)
        // Reports along the route still arrive, and a report can still be started.
        assertTrue(graph.reportRepository.reports.value.isNotEmpty())
        runBlocking { vm.refreshAndRecheck() }
        assertTrue(vm.state.value.reportVisible)
    }
}
