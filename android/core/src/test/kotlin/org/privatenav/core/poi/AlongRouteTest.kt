package org.privatenav.core.poi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline
import org.privatenav.core.nav.CameraAlerts

/** A 3 km line due east near Atlanta, and helpers to place things along and beside it. */
private val line = Polyline(listOf(LatLng(33.75, -84.40), LatLng(33.75, -84.40 + 3_000 / 92_600.0)))
private const val M_PER_DEG_LAT = 111_195.0

private fun at(alongM: Double, offsetM: Double = 0.0): LatLng =
    line.pointAt(alongM).let { LatLng(it.lat + offsetM / M_PER_DEG_LAT, it.lon) }

private fun poi(kind: PoiKind, alongM: Double, offsetM: Double = 0.0, name: String? = null, dirDeg: Int? = null) =
    Poi(kind, at(alongM, offsetM), name, null, emptyList(), dirDeg)

class CameraAlertsTest {
    @Test fun cameraAheadOnTheRouteAlertsOnce() {
        val alerts = CameraAlerts()
        val cam = poi(PoiKind.SPEED_CAMERA, 1_200.0, 10.0)
        val a = alerts.newAlert(line, 1_000.0, listOf(cam))!!
        assertEquals(cam, a.poi)
        assertEquals(200.0, a.aheadM, 5.0)
        assertNull(alerts.newAlert(line, 1_050.0, listOf(cam)))
        // Still the one to show until it's passed.
        assertEquals(cam, alerts.next(line, 1_050.0, listOf(cam))!!.poi)
    }

    @Test fun cameraFacingTheRouteDirectionAlertsAFewMetersOff() {
        // The line runs due east (90°); a camera tagged for eastbound traffic, 25 m off, counts.
        assertEquals(200.0, CameraAlerts().newAlert(line, 1_000.0, listOf(poi(PoiKind.SPEED_CAMERA, 1_200.0, 25.0, dirDeg = 80)))!!.aheadM, 5.0)
    }

    /** N2: a direction is read as an axis: lens or traffic, either way along the road still alerts. */
    @Test fun cameraTaggedTheOtherWayAlongTheRoadStillAlerts() {
        assertEquals(200.0, CameraAlerts().newAlert(line, 1_000.0, listOf(poi(PoiKind.SPEED_CAMERA, 1_200.0, 0.0, dirDeg = 270)))!!.aheadM, 5.0)
        assertEquals(200.0, CameraAlerts().newAlert(line, 1_000.0, listOf(poi(PoiKind.SPEED_CAMERA, 1_200.0, 0.0, dirDeg = 130)))!!.aheadM, 5.0)
    }

    @Test fun cameraForACrossStreetIsIgnored() {
        assertNull(CameraAlerts().newAlert(line, 1_000.0, listOf(poi(PoiKind.RED_LIGHT_CAMERA, 1_200.0, 5.0, dirDeg = 0))))
        assertNull(CameraAlerts().newAlert(line, 1_000.0, listOf(poi(PoiKind.RED_LIGHT_CAMERA, 1_200.0, 5.0, dirDeg = 160))))
    }

    /** N2: untagged cameras keep the 30 m reach (poles beside wide roads, offset imagery). */
    @Test fun cameraWithoutADirectionAlertsWithin30m() {
        assertEquals(PoiKind.SPEED_CAMERA, CameraAlerts().newAlert(line, 1_000.0, listOf(poi(PoiKind.SPEED_CAMERA, 1_200.0, 25.0)))!!.poi.kind)
        assertNull(CameraAlerts().newAlert(line, 1_000.0, listOf(poi(PoiKind.SPEED_CAMERA, 1_200.0, 35.0))))
    }

    /**
     * N2: heading north, turn right at the light. The camera (enforcing the northbound approach) is mapped on the
     * corner, nearer the eastbound segment, so the nearest segment alone says 90° off. It must still alert.
     */
    @Test fun cameraAtATurnStillAlerts() {
        val corner = LatLng(33.75 + 1_000 / M_PER_DEG_LAT, -84.40)
        val mPerDegLon = 92_600.0
        val turn = Polyline(listOf(LatLng(33.75, -84.40), corner, LatLng(corner.lat, corner.lon + 1_000 / mPerDegLon)))
        val cam = Poi(PoiKind.RED_LIGHT_CAMERA, LatLng(corner.lat + 8 / M_PER_DEG_LAT, corner.lon + 10 / mPerDegLon), null, null, emptyList(), 0)
        val a = CameraAlerts().newAlert(turn, 800.0, listOf(cam))
        assertEquals(cam, a?.poi)
    }

    @Test fun cameraOnAParallelRoadIsIgnored() {
        assertNull(CameraAlerts().newAlert(line, 1_000.0, listOf(poi(PoiKind.SPEED_CAMERA, 1_200.0, 40.0))))
    }

    @Test fun cameraBehindIsIgnored() {
        assertNull(CameraAlerts().newAlert(line, 1_000.0, listOf(poi(PoiKind.RED_LIGHT_CAMERA, 900.0))))
    }

    @Test fun cameraTooFarAheadWaits() {
        val alerts = CameraAlerts()
        val cam = poi(PoiKind.SPEED_CAMERA, 1_700.0)
        assertNull(alerts.newAlert(line, 1_000.0, listOf(cam)))
        assertEquals(cam, alerts.newAlert(line, 1_250.0, listOf(cam))!!.poi)
    }

    @Test fun nearestCameraWinsAndOtherKindsAreIgnored() {
        val near = poi(PoiKind.RED_LIGHT_CAMERA, 1_100.0)
        val far = poi(PoiKind.SPEED_CAMERA, 1_400.0)
        val fuel = poi(PoiKind.FUEL, 1_050.0)
        assertEquals(near, CameraAlerts().next(line, 1_000.0, listOf(far, fuel, near))!!.poi)
    }

    @Test fun resetRearms() {
        val alerts = CameraAlerts()
        val cam = poi(PoiKind.SPEED_CAMERA, 1_200.0)
        alerts.newAlert(line, 1_000.0, listOf(cam))
        alerts.reset()
        assertEquals(cam, alerts.newAlert(line, 1_000.0, listOf(cam))!!.poi)
    }
}

class AlongRouteTest {
    @Test fun fuelAheadSortedByDistanceAlongTheRoute() {
        val a = poi(PoiKind.FUEL, 2_000.0, 100.0, "A")
        val b = poi(PoiKind.FUEL, 1_500.0, 300.0, "B")
        val c = poi(PoiKind.FUEL, 2_500.0, 0.0, "C")
        val d = poi(PoiKind.FUEL, 2_800.0, 0.0, "D")
        val found = AlongRoute.ahead(line, 1_000.0, listOf(a, b, c, d), PoiKind.FUEL)
        assertEquals(listOf("B", "A", "C"), found.map { it.poi.name })
        assertEquals(500.0, found[0].aheadM!!, 5.0)
        assertEquals(300.0, found[0].offsetM, 5.0)
    }

    @Test fun farFromTheRouteBehindAndOtherKindsExcluded() {
        val off = poi(PoiKind.CHARGING, 2_000.0, 500.0)
        val behind = poi(PoiKind.CHARGING, 500.0)
        val fuel = poi(PoiKind.FUEL, 2_000.0)
        assertTrue(AlongRoute.ahead(line, 1_000.0, listOf(off, behind, fuel), PoiKind.CHARGING).isEmpty())
    }

    @Test fun parkingNearTheDestination() {
        val dest = line.points.last()
        val near = poi(PoiKind.PARKING, 2_900.0, 50.0, "near")
        val nearer = poi(PoiKind.PARKING, 2_980.0, 0.0, "nearer")
        val far = poi(PoiKind.PARKING, 2_300.0, 0.0, "far")
        val fuel = poi(PoiKind.FUEL, 2_990.0)
        val found = AlongRoute.parkingNear(dest, listOf(near, far, fuel, nearer))
        assertEquals(listOf("nearer", "near"), found.map { it.poi.name })
        assertNull(found[0].aheadM)
        assertEquals(20.0, found[0].distanceM, 5.0)
    }
}
