package org.privatenav.core.server

import org.privatenav.core.geo.Coverage
import org.privatenav.core.geo.LatLng

/** The user's servers in the user's order; the first is the primary. The app never picks one on its own. */
class ServerRegistry(val servers: List<Server>) {
    val primary: Server? get() = servers.firstOrNull()

    /** Primary for no position; otherwise the first server (primary first) whose coverage contains [p]; else null. */
    fun serverFor(p: LatLng?): Server? {
        if (p == null) return primary
        return servers.firstOrNull { it.coverage.contains(p) }
    }

    fun covers(p: LatLng): Boolean = servers.any { it.coverage.contains(p) }

    /**
     * The server to use for position-bearing requests the app makes anyway (routing, reroutes, map style and
     * tiles): the one whose area contains [p], else the primary.
     */
    fun servingAt(p: LatLng?): Server? = serverFor(p) ?: primary

    /** All saved servers' areas together (null with no server). */
    val coverage: Coverage? by lazy { Coverage.union(servers.map { it.coverage }) }
}
