package org.privatenav.core.services

import org.privatenav.core.geo.LatLng
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.pack.PackRegistry
import org.privatenav.core.server.ServerRegistry

/** Where one route request goes (spec §7.3). */
sealed interface RouteChoice {
    /** On the phone, with this pack's engine. Nothing is sent. */
    data class Local(val pack: InstalledPack) : RouteChoice

    /** To this full server, as in v1 (with v1's disclosures). */
    data class Server(val server: org.privatenav.core.server.Server) : RouteChoice

    /** Neither: "This trip goes outside your maps…". Nothing is sent. */
    data object Outside : RouteChoice
}

/**
 * Spec §7.3, per request (a reroute or a faster-route check passes the current position first). [points] are the
 * start, then every stop.
 * 1. One pack's routing area holds every point: [RouteChoice.Local].
 * 2. Else the first full server (user order) whose area holds the start, the v1 rule: [RouteChoice.Server]. With no
 *    pack on the phone at all, v1's fallback to the primary full server also holds, so server-only use is unchanged.
 * 3. Else [RouteChoice.Outside].
 * Hub-only servers (no routing service) are never chosen.
 */
fun chooseRoute(packs: PackRegistry, servers: ServerRegistry, points: List<LatLng>): RouteChoice {
    if (points.isEmpty()) return RouteChoice.Outside
    packs.packForTrip(points)?.let { return RouteChoice.Local(it) }
    val full = ServerRegistry(servers.servers.filter { it.isFull })
    full.serverFor(points.first())?.let { return RouteChoice.Server(it) }
    if (packs.isEmpty) full.primary?.let { return RouteChoice.Server(it) }
    return RouteChoice.Outside
}
