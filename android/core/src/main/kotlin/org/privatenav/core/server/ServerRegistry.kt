package org.privatenav.core.server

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
}
