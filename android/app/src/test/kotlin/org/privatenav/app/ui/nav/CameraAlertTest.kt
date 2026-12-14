package org.privatenav.app.ui.nav

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.testing.FakeDriveSource
import org.privatenav.app.testing.FakeHub
import org.privatenav.app.testing.FakePlayer
import org.privatenav.app.testing.FakeRouteSource
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.idle
import org.privatenav.app.testing.reply
import org.privatenav.app.testing.testGraph
import org.privatenav.app.testing.testServer
import org.privatenav.app.ui.theme.PrivateNavTheme
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline
import org.privatenav.core.nav.CameraAlert
import org.privatenav.core.poi.Poi
import org.privatenav.core.poi.PoiKind
import org.privatenav.core.speeds.Fix
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CameraAlertTest {
    @get:Rule val compose = createComposeRule()

    private var now = 1_000_000_000L
    // A speed camera on the route, about 1,410 m from the start.
    private val camera = LatLng(33.7527, -84.388)
    private val hub = FakeHub { r ->
        when {
            r.url.encodedPath.startsWith("/places/") ->
                reply(200, """{"version":"2026-12-01","places":[{"k":"speed_camera","lat":${camera.lat},"lon":${camera.lon},"m":56}]}""")
            r.url.encodedPath == "/v1/reports" -> reply(200, "[]")
            else -> reply(404)
        }
    }
    private val graph = testGraph(nowMs = { now })
    private val start = LatLng(33.740, -84.388)
    private val end = LatLng(33.770, -84.388)
    private val line = Polyline(listOf(start, LatLng(33.755, -84.388), end))
    private val drive = FakeDriveSource(line)
    private val player = FakePlayer()
    private val inside = LatLng(33.75, -84.388)

    @After fun close() = hub.close()

    private fun vm(setting: Boolean, serverFlag: Boolean?): NavigationViewModel {
        runBlocking {
            graph.settingsStore.update { it.copy(cameraAlerts = setting) }
            graph.serverRepository.add(testServer(base = hub.base, places = true, cameras = serverFlag), makePrimary = true)
            graph.reportRepository.refreshForRoute(line)
        }
        awaitTrue { graph.settings.value.cameraAlerts == setting && graph.reportRepository.places.value.isNotEmpty() }
        return NavigationViewModel(graph, drive, FakeRouteSource(), nowMs = { now }, player = player, tickMs = 0, recheckMs = 0)
            .also { it.start(); idle() }
    }

    private fun NavigationViewModel.fixAt(alongM: Double) {
        drive.drive.value = drive.drive.value.copy(alongM = alongM)
        now += 1_000
        runBlocking { onFix(Fix(inside, 14.0, 0.0, 5.0, now)) }
        idle()
    }

    @Test fun cameraAheadShowsAndSpeaksOnce() {
        val vm = vm(setting = true, serverFlag = true)
        vm.fixAt(1_100.0)
        val a = vm.state.value.camera
        assertNotNull(a)
        assertEquals(PoiKind.SPEED_CAMERA, a!!.poi.kind)
        assertEquals(1, player.alerts.count { it == listOf("speed_camera_ahead") })
        vm.fixAt(1_200.0)
        vm.fixAt(1_300.0)
        assertNotNull(vm.state.value.camera)
        assertEquals(1, player.alerts.count { it == listOf("speed_camera_ahead") })
    }

    @Test fun passedCameraIsCleared() {
        val vm = vm(setting = true, serverFlag = true)
        vm.fixAt(1_100.0)
        assertNotNull(vm.state.value.camera)
        vm.fixAt(1_500.0)
        assertNull(vm.state.value.camera)
    }

    @Test fun settingOffMeansNoAlert() {
        val vm = vm(setting = false, serverFlag = true)
        vm.fixAt(1_100.0)
        assertNull(vm.state.value.camera)
        assertTrue(player.alerts.none { it == listOf("speed_camera_ahead") })
    }

    @Test fun serverFlagOffMeansNoAlert() {
        val vm = vm(setting = true, serverFlag = false)
        vm.fixAt(1_100.0)
        assertNull(vm.state.value.camera)
        assertTrue(player.alerts.none { it == listOf("speed_camera_ahead") })
    }

    @Test fun oldServerWithoutFeaturesMeansNoAlert() {
        val vm = vm(setting = true, serverFlag = null)
        vm.fixAt(1_100.0)
        assertNull(vm.state.value.camera)
    }

    @Test fun signShowsKindAndAnnouncesDistance() {
        val alert = CameraAlert(Poi(PoiKind.SPEED_CAMERA, camera, null, 56, emptyList()), 304.8)
        compose.setContent {
            PrivateNavTheme(false) { NavContent(NavUi(camera = alert, serverName = "Georgia Community"), map = { Box(it) }, nowMs = 0L) }
        }
        // The sign is read as one unit; its visible words are inside it.
        compose.onNodeWithContentDescription("Speed camera in 0.2 miles").assertIsDisplayed().assert(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
        )
    }

    @Test fun redLightSignLabel() {
        val alert = CameraAlert(Poi(PoiKind.RED_LIGHT_CAMERA, camera, null, null, emptyList()), 150.0)
        compose.setContent {
            PrivateNavTheme(false) { NavContent(NavUi(camera = alert), map = { Box(it) }, nowMs = 0L) }
        }
        compose.onNodeWithContentDescription("Red-light camera in 500 feet").assertIsDisplayed()
    }
}
