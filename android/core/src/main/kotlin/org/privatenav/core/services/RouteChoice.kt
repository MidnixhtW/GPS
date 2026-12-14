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

    /**
     * A pack holds the trip but can't route it on this phone (the engine didn't load, or the pack failed its probe
     * route), and no full server covers the start. Nothing is sent.
     */
    data class LocalUnavailable(val pack: InstalledPack) : RouteChoice

    /** Neither: "This trip goes outside your maps…". Nothing is sent. */
    data object Outside : RouteChoice
}

/**
 * Spec §7.3, per request (a reroute or a faster-route check passes the current position first). [points] are the
 * start, then every stop.
 * 1. One pack's routing area holds every point: [RouteChoice.Local], if that pack can route here ([canRouteLocally]
 *    and not marked routing-broken). If it can't, a full server as in 2, else [RouteChoice.LocalUnavailable].
 * 2. Else the first full server (user order) whose area holds the start, the v1 rule: [RouteChoice.Server]. With no
 *    pack on the phone at all, v1's fallback to the primary full server also holds, so server-only use is unchanged.
 * 3. Else [RouteChoice.Outside].
 * Hub-only servers (no routing service) are never chosen.
 */
fun chooseRoute(
    packs: PackRegistry,
    servers: ServerRegistry,
    points: List<LatLng>,
    canRouteLocally: (InstalledPack) -> Boolean = { true },
): RouteChoice {
    if (points.isEmpty()) return RouteChoice.Outside
    val full = ServerRegistry(servers.servers.filter { it.isFull })
    packs.packForTrip(points)?.let { p ->
        if (!p.routingBroken && canRouteLocally(p)) return RouteChoice.Local(p)
        return full.serverFor(points.first())?.let { RouteChoice.Server(it) } ?: RouteChoice.LocalUnavailable(p)
    }
    full.serverFor(points.first())?.let { return RouteChoice.Server(it) }
    if (packs.isEmpty) full.primary?.let { return RouteChoice.Server(it) }
    return RouteChoice.Outside
}

/**
 * Whether navigation may reroute from [here] at all (spec §7.3 "Reroute: same rule"): anywhere inside a pack's routing
 * area (its coverage plus the buffer), or inside a full server's area (v1). Where the reroute then goes is
 * [chooseRoute]'s answer for the remaining trip.
 */
fun canRerouteFrom(packs: PackRegistry, servers: ServerRegistry, here: LatLng): Boolean =
    packs.packForTrip(listOf(here)) != null || ServerRegistry(servers.servers.filter { it.isFull }).covers(here)
