package org.privatenav.core.speeds

import org.junit.Assert.assertEquals
import org.junit.Test
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline

class SlowMetersTest {
    private val route = Polyline(listOf(LatLng(33.74, -84.388), LatLng(33.77, -84.388)))

    @Test fun countsOnlySlowLinesOnTheRoute() {
        val on = Polyline(listOf(LatLng(33.75, -84.388), LatLng(33.755, -84.388)))
        val off = Polyline(listOf(LatLng(33.75, -84.30), LatLng(33.755, -84.30)))
        val m = slowMetersOn(route, listOf(TrafficLine(on, TrafficLevel.JAM), TrafficLine(off, TrafficLevel.SLOW)))
        assertEquals(on.lengthM, m, 1.0)
    }
}
