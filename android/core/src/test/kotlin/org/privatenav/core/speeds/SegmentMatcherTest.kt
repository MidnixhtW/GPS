package org.privatenav.core.speeds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline

class SegmentMatcherTest {
    // Eastbound, ~185 m.
    private val seg = Segment(SegmentId(1, 0), "residential", Polyline(listOf(LatLng(33.749, -84.388), LatLng(33.749, -84.386))))
    private fun fix(dLatM: Double = 0.0, course: Double? = 92.0, speed: Double? = 10.0, acc: Double = 5.0) =
        Fix(LatLng(33.749 + dLatM / 111_195.0, -84.387), speed, course, acc, 0)

    @Test fun matchesDirectedSegment() {
        assertEquals(seg, SegmentMatcher.match(fix(5.0), listOf(seg)))
        assertNull(SegmentMatcher.match(fix(5.0, course = 270.0), listOf(seg)))
        assertNull(SegmentMatcher.match(fix(30.0), listOf(seg)))
    }

    @Test fun noMatchWhenStopped() = assertNull(SegmentMatcher.match(fix(speed = 0.5), listOf(seg)))

    @Test fun noMatchWithoutCourseOrWhenInaccurate() {
        assertNull(SegmentMatcher.match(fix(course = null), listOf(seg)))
        assertNull(SegmentMatcher.match(fix(acc = 40.0), listOf(seg)))
    }

    @Test fun nearestWins() {
        val near = Segment(SegmentId(2, 0), "residential", Polyline(listOf(LatLng(33.74902, -84.388), LatLng(33.74902, -84.386))))
        assertEquals(near, SegmentMatcher.match(fix(2.0), listOf(seg, near)))
    }
}
