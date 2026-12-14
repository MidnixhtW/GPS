package org.privatenav.core.geo

import org.junit.Assert.assertEquals
import org.junit.Test

class GeoTest {
    @Test fun distanceAtlantaToDecatur() =
        assertEquals(9_000.0, Geo.distanceM(LatLng(33.7490, -84.3880), LatLng(33.7748, -84.2963)), 300.0)

    @Test fun roundsReportTo4Decimals() =
        assertEquals(LatLng(33.7491, -84.3880), Geo.roundForReport(LatLng(33.74905, -84.38804)))

    @Test fun roundsNegativeHalfAwayFromZero() =
        assertEquals(LatLng(-1.0001, -73.0061), Geo.roundForReport(LatLng(-1.00005, -73.00606)))

    @Test fun bearingEast() = assertEquals(90.0, Geo.bearingDeg(LatLng(0.0, 0.0), LatLng(0.0, 1.0)), 1e-9)

    @Test fun angleDiffWraps() {
        assertEquals(20.0, Geo.angleDiffDeg(350.0, 10.0), 1e-9)
        assertEquals(180.0, Geo.angleDiffDeg(90.0, 270.0), 1e-9)
    }
}
