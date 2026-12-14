package org.privatenav.core.speeds

import org.privatenav.core.geo.Geo

/** Matches a fix to the directed segment it is driving on, or null when unsure. */
object SegmentMatcher {
    const val MAX_OFFSET_M = 20.0
    const val MAX_COURSE_DIFF_DEG = 45.0
    const val MIN_SPEED_MPS = 1.0
    const val MAX_ACCURACY_M = 25.0

    fun match(fix: Fix, candidates: List<Segment>): Segment? {
        val speed = fix.speedMps ?: return null
        val course = fix.courseDeg ?: return null
        if (speed < MIN_SPEED_MPS || fix.accuracyM > MAX_ACCURACY_M) return null
        return candidates.asSequence()
            .map { it to it.line.project(fix.at) }
            .filter { (_, p) -> p.offsetM <= MAX_OFFSET_M && Geo.angleDiffDeg(course, p.bearingDeg) <= MAX_COURSE_DIFF_DEG }
            .minByOrNull { (_, p) -> p.offsetM }
            ?.first
    }
}
