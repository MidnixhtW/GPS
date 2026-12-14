package org.privatenav.core.nav

import org.privatenav.core.geo.LatLng

enum class CoverageEvent { LEFT, RETURNED }

/** Tracks whether the user is inside coverage; flips only after [confirmFixes] fixes in a row on the other side. */
class CoverageTracker(private val contains: (LatLng) -> Boolean, private val confirmFixes: Int = 3) {
    constructor(coverage: org.privatenav.core.geo.Coverage, confirmFixes: Int = 3) : this(coverage::contains, confirmFixes)

    var inside: Boolean = true
        private set
    private var started = false
    private var streak = 0

    fun update(p: LatLng): CoverageEvent? {
        val now = contains(p)
        if (!started) {
            started = true
            inside = now
            return null
        }
        if (now == inside) {
            streak = 0
            return null
        }
        streak++
        if (streak < confirmFixes) return null
        streak = 0
        inside = now
        return if (now) CoverageEvent.RETURNED else CoverageEvent.LEFT
    }
}
