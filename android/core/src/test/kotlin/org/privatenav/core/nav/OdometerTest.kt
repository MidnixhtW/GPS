package org.privatenav.core.nav

import org.junit.Assert.assertEquals
import org.junit.Test
import org.privatenav.core.geo.LatLng
import org.privatenav.core.speeds.Fix

class OdometerTest {
    @Test fun odometerIgnoresJumps() {
        val o = Odometer()
        o.onFix(Fix(LatLng(0.0, 0.0), 10.0, 90.0, 5.0, 0))
        o.onFix(Fix(LatLng(0.0, 0.009), 10.0, 90.0, 5.0, 1_000))
        assertEquals(0.0, o.meters, 0.0)
    }

    @Test fun addsAccurateDistance() {
        val o = Odometer()
        o.onFix(Fix(LatLng(0.0, 0.0), 10.0, 90.0, 5.0, 0))
        o.onFix(Fix(LatLng(0.0, 0.0009), 10.0, 90.0, 5.0, 10_000))
        o.onFix(Fix(LatLng(0.0, 0.0018), 10.0, 90.0, 300.0, 20_000))
        assertEquals(100.0, o.meters, 1.0)
    }
}
