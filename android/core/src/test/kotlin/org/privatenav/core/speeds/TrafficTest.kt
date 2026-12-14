package org.privatenav.core.speeds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.privatenav.core.hub.TileSpeed
import org.privatenav.core.testing.res

class TrafficTest {
    @Test fun trafficLevels() {
        assertEquals(TrafficLevel.JAM, TrafficClassifier.level("residential", 10))
        assertEquals(TrafficLevel.SLOW, TrafficClassifier.level("primary", 40))
        assertNull(TrafficClassifier.level("primary", 60))
        assertEquals(TrafficLevel.JAM, TrafficClassifier.level("service_other", 5))
    }

    @Test fun linesJoinBySegment() {
        val segs = parseSegmentTile(res("segment-tile.json"))
        val lines = trafficLines(segs, listOf(TileSpeed(100, 0, 10), TileSpeed(200, 0, 69), TileSpeed(999, 0, 1)))
        assertEquals(listOf(TrafficLevel.JAM), lines.map { it.level })
    }
}
