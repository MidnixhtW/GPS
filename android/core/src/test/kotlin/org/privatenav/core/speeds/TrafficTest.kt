package org.privatenav.core.speeds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline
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
        val lines = trafficLines(segs, listOf(TileSpeed(null, 100, 0, 10), TileSpeed(null, 200, 0, 69), TileSpeed(null, 999, 0, 1)))
        assertEquals(listOf(TrafficLevel.JAM), lines.map { it.level })
    }

    private val a = Polyline(listOf(LatLng(33.749, -84.388), LatLng(33.749, -84.387)))
    private val b = Polyline(listOf(LatLng(33.750, -84.388), LatLng(33.750, -84.387)))

    @Test fun matchesByKey() {
        // Pack segments carry keys; a v2 hub's speeds carry keys. The (way, index) of a pack segment means nothing to
        // the hub, so a key speed never matches by it, and a key on both sides wins over a clashing (way, index).
        val segs = listOf(Segment(SegmentId(1, 0), "residential", a, key = "aaaaaaaaaaaaaaaa"),
            Segment(SegmentId(2, 0), "residential", b, key = "bbbbbbbbbbbbbbbb"))
        val lines = trafficLines(segs, listOf(TileSpeed("bbbbbbbbbbbbbbbb", 1, 0, 5), TileSpeed("cccccccccccccccc", 1, 0, 5)))
        assertEquals(listOf(b), lines.map { it.line })
    }

    @Test fun fallsBackToWayIndexForOldServers() {
        // An old full server's tiles have no "k", and a v1 hub sends way_id/index only.
        val segs = listOf(Segment(SegmentId(1, 0), "residential", a), Segment(SegmentId(2, 0), "residential", b, key = "bbbbbbbbbbbbbbbb"))
        val lines = trafficLines(segs, listOf(TileSpeed(wayId = 1, index = 0, speedKmh = 5), TileSpeed("dddddddddddddddd", 2, 0, 5)))
        // Way 1 matches by (way, index). Way 2 has a key and so does the speed, and they differ: no match.
        assertEquals(listOf(a), lines.map { it.line })
    }

    @Test fun keyedSegmentNeverMatchesAKeylessRow() {
        // A keyed (pack) segment's (way, index) come from another build than a v1 hub's: spec §6.4 option C, unsafe.
        val segs = listOf(Segment(SegmentId(2, 0), "residential", b, key = "bbbbbbbbbbbbbbbb"))
        assertEquals(emptyList<TrafficLine>(), trafficLines(segs, listOf(TileSpeed(wayId = 2, index = 0, speedKmh = 5))))
    }

    @Test fun sentinelRowsNeverMatchByWayIndex() {
        // Final review I2: a v2 hub gives a pack-only row way 0 / index 0 (for v1.1 apps). Even an old server's keyless
        // segment numbered (0, 0) never takes it; its key still matches a keyed segment.
        val segs = listOf(Segment(SegmentId(0, 0), "residential", a), Segment(SegmentId(5, 0), "residential", b, key = "bbbbbbbbbbbbbbbb"))
        val lines = trafficLines(segs, listOf(TileSpeed("cccccccccccccccc", 0, 0, 5), TileSpeed("bbbbbbbbbbbbbbbb", 0, 0, 5)))
        assertEquals(listOf(b), lines.map { it.line })
    }

    @Test fun segmentTileReadsKey() {
        val json = """{"version":"v","segments":[{"w":1,"i":0,"k":"aaaaaaaaaaaaaaaa","c":"primary","g":"o_{j_A~hs}_D?_|B"},""" +
            """{"w":2,"i":0,"c":"primary","g":"o_{j_A~hs}_D?_|B"}]}"""
        assertEquals(listOf("aaaaaaaaaaaaaaaa", null), parseSegmentTile(json).map { it.key })
    }
}
