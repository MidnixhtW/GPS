package org.privatenav.core.nav

/**
 * A recheck is a route request from the current position, so it tells the router where you are: only inside
 * coverage with the server reachable, at most every [minIntervalMs], and only when something changed on the
 * remaining route (a new closure or crash, or ≥ 500 m more slow traffic than at the last check).
 */
class RecheckPolicy(private val nowMs: () -> Long, private val minIntervalMs: Long = 180_000) {
    private var lastCheckMs: Long? = null
    private var slowAtLastCheckM = 0.0
    private var lastSlowSeenM = 0.0

    fun shouldRecheck(newClosureOnRoute: Boolean, newCrashOnRoute: Boolean, slowOnRouteM: Double, inside: Boolean, reachable: Boolean): Boolean {
        lastSlowSeenM = slowOnRouteM
        if (!inside || !reachable) return false
        val last = lastCheckMs
        if (last != null && nowMs() - last < minIntervalMs) return false
        return newClosureOnRoute || newCrashOnRoute || slowOnRouteM - slowAtLastCheckM >= SLOW_DELTA_M
    }

    fun markChecked() {
        lastCheckMs = nowMs()
        slowAtLastCheckM = lastSlowSeenM
    }

    companion object {
        const val SLOW_DELTA_M = 500.0
    }
}
