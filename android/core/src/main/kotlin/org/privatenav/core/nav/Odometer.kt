package org.privatenav.core.nav

import org.privatenav.core.geo.Geo
import org.privatenav.core.speeds.Fix

/** Distance driven this trip, from accurate fixes only; jumps implying > 70 m/s are ignored. */
class Odometer {
    var meters: Double = 0.0
        private set
    private var last: Fix? = null

    fun onFix(fix: Fix) {
        if (fix.accuracyM > MAX_ACCURACY_M) return
        val prev = last
        last = fix
        if (prev == null) return
        val dt = (fix.timeMs - prev.timeMs) / 1000.0
        if (dt <= 0) return
        val d = Geo.distanceM(prev.at, fix.at)
        if (d / dt > MAX_SPEED_MPS) return
        meters += d
    }

    fun reset() {
        meters = 0.0
        last = null
    }

    companion object {
        const val MAX_ACCURACY_M = 25.0
        const val MAX_SPEED_MPS = 70.0
    }
}
