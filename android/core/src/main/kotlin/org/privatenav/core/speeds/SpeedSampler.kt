package org.privatenav.core.speeds

import kotlin.math.roundToLong

/**
 * One driven segment. [enteredAtOdometerM] is the trip odometer when the segment was first matched (the
 * start trim is checked against it); [passedAtOdometerM] when the match moved off it. [server] is the
 * address of the server whose area covered the segment: the item goes there and nowhere else.
 */
data class CompletedSegment(
    val id: SegmentId,
    val speedKmh: Double,
    val enteredAtOdometerM: Double,
    val passedAtOdometerM: Double,
    val passedAtMs: Long,
    val server: String? = null,
    /** The segment's stable key; null for an old full server's segment, which is then never reported. */
    val key: String? = null,
)

/**
 * Turns matched fixes into one average speed per driven segment. A segment is emitted when the match moves
 * off it, only with ≥ 3 samples covering ≥ 50 % of its length. A fix gap > 10 s or an inaccurate fix
 * (> 25 m) throws the current segment away: bad fixes never produce a speed.
 */
class SpeedSampler {
    private class Current(val segment: Segment, val firstAlongM: Double, val enteredAtOdometerM: Double, val server: String?) {
        val samples = ArrayList<Double>()
        var lastAlongM = firstAlongM
        var lastMs = 0L
    }

    private var current: Current? = null
    private var lastFixMs: Long? = null

    fun onFix(fix: Fix, matched: Segment?, odometerM: Double, server: String? = null): CompletedSegment? {
        val gap = lastFixMs?.let { fix.timeMs - it > MAX_GAP_MS } ?: false
        lastFixMs = fix.timeMs
        if (fix.accuracyM > MAX_ACCURACY_M || gap) {
            current = null
            return null
        }
        val cur = current
        if (cur != null && matched != null && matched.id == cur.segment.id) {
            cur.samples += fix.speedMps ?: 0.0
            cur.lastAlongM = matched.line.project(fix.at).alongM
            cur.lastMs = fix.timeMs
            return null
        }
        val done = cur?.let { finish(it, odometerM) }
        current = matched?.let { m ->
            Current(m, m.line.project(fix.at).alongM, odometerM, server).also {
                it.samples += fix.speedMps ?: 0.0
                it.lastMs = fix.timeMs
            }
        }
        return done
    }

    /** Forget everything (trip end). */
    fun reset() {
        current = null
        lastFixMs = null
    }

    private fun finish(c: Current, odometerM: Double): CompletedSegment? {
        if (c.samples.size < MIN_SAMPLES) return null
        val length = c.segment.line.lengthM
        if (length <= 0.0 || (c.lastAlongM - c.firstAlongM) / length < MIN_COVERAGE) return null
        val kmh = (c.samples.average() * 3.6 * 10).roundToLong() / 10.0
        return CompletedSegment(c.segment.id, kmh, c.enteredAtOdometerM, odometerM, c.lastMs, c.server, c.segment.key)
    }

    companion object {
        const val MIN_SAMPLES = 3
        const val MIN_COVERAGE = 0.5
        const val MAX_GAP_MS = 10_000L
        const val MAX_ACCURACY_M = 25.0
    }
}
