package org.privatenav.core.speeds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline

class SpeedSamplerTest {
    // A: eastbound ~185 m; B continues east.
    private val a = Segment(SegmentId(1, 0), "residential", Polyline(listOf(LatLng(33.749, -84.388), LatLng(33.749, -84.386))))
    private val b = Segment(SegmentId(1, 1), "residential", Polyline(listOf(LatLng(33.749, -84.386), LatLng(33.749, -84.384))))
    private fun lonAt(fraction: Double, seg: Segment) = seg.line.pointAt(seg.line.lengthM * fraction)
    private fun fix(p: LatLng, t: Long, acc: Double = 5.0) = Fix(p, 10.0, 90.0, acc, t)

    @Test fun emitsAfterLeavingSegment() {
        val s = SpeedSampler()
        var t = 0L
        listOf(0.05, 0.25, 0.45, 0.65, 0.85).forEach { f -> assertNull(s.onFix(fix(lonAt(f, a), t), a, 600.0)); t += 3_000 }
        val done = s.onFix(fix(lonAt(0.1, b), t), b, 800.0)!!
        assertEquals(SegmentId(1, 0), done.id)
        assertEquals(36.0, done.speedKmh, 0.0)
        assertEquals(800.0, done.passedAtOdometerM, 0.0)
        assertEquals(600.0, done.enteredAtOdometerM, 0.0)
        assertEquals(12_000L, done.passedAtMs)
    }

    @Test fun ignoresInaccurateFixesAndGaps() {
        val s = SpeedSampler()
        var t = 0L
        listOf(0.05, 0.25).forEach { f -> s.onFix(fix(lonAt(f, a), t), a, 600.0); t += 3_000 }
        assertNull(s.onFix(fix(lonAt(0.45, a), t, acc = 300.0), null, 600.0)); t += 3_000
        listOf(0.65, 0.85).forEach { f -> s.onFix(fix(lonAt(f, a), t), a, 600.0); t += 3_000 }
        assertNull(s.onFix(fix(lonAt(0.1, b), t), b, 800.0))

        val g = SpeedSampler()
        t = 0L
        listOf(0.05, 0.25).forEach { f -> g.onFix(fix(lonAt(f, a), t), a, 600.0); t += 3_000 }
        t += 15_000
        listOf(0.45, 0.65, 0.85).forEach { f -> g.onFix(fix(lonAt(f, a), t), a, 600.0); t += 3_000 }
        // After the gap only 0.45..0.85 (40 %) was seen: nothing emitted.
        assertNull(g.onFix(fix(lonAt(0.1, b), t), b, 800.0))
    }

    @Test fun recordsOdometerWhenTheSegmentWasEntered() {
        val s = SpeedSampler()
        var t = 0L
        var odo = 250.0
        listOf(0.05, 0.25, 0.45, 0.65, 0.85).forEach { f -> s.onFix(fix(lonAt(f, a), t), a, odo); t += 3_000; odo += 50.0 }
        val done = s.onFix(fix(lonAt(0.1, b), t), b, 520.0)!!
        assertEquals(250.0, done.enteredAtOdometerM, 0.0)
        assertEquals(520.0, done.passedAtOdometerM, 0.0)
    }

    @Test fun needsHalfTheSegment() {
        val s = SpeedSampler()
        var t = 0L
        listOf(0.1, 0.25, 0.4).forEach { f -> s.onFix(fix(lonAt(f, a), t), a, 600.0); t += 1_000 }
        assertNull(s.onFix(fix(lonAt(0.1, b), t), b, 800.0))
    }
}
