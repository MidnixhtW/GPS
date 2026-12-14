package org.privatenav.core.geo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Tile12Test {
    // Hub geo.rs test value (the plan text said 1087, a typo; the hub asserts 1205/1540).
    @Test fun tileMatchesHub() = assertEquals(Tile12(1205, 1540), Tile12.of(LatLng(40.7128, -74.0060)))

    @Test fun tilePath() = assertEquals("12/1087/1540", Tile12(1087, 1540).path)

    @Test fun bboxContainsItsOwnCenter() {
        val t = Tile12.of(LatLng(33.749, -84.388))
        assertEquals(t, Tile12.of(t.bbox().center))
    }

    @Test fun coveringAndAlong() {
        val t = Tile12.of(LatLng(33.749, -84.388))
        val b = t.bbox()
        assertEquals(listOf(t), Tile12.covering(BBox(b.minLon + 0.001, b.minLat + 0.001, b.maxLon - 0.001, b.maxLat - 0.001)))
        val line = Polyline(listOf(b.center, LatLng(b.center.lat, b.center.lon + 0.12)))
        val along = Tile12.along(line)
        assertTrue(along.size >= 2)
        assertTrue(t in along)
    }
}
