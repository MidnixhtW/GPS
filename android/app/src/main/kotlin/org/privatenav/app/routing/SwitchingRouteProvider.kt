package org.privatenav.app.routing

import com.stadiamaps.ferrostar.core.CustomRouteProvider
import org.privatenav.core.geo.LatLng
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.server.Server
import org.privatenav.core.services.RouteChoice
import uniffi.ferrostar.Route
import uniffi.ferrostar.UserLocation
import uniffi.ferrostar.Waypoint
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The trip leaves every installed map and no full server covers it (spec §7.3). Nothing was sent. */
class OutsideMapsException : IOException("this trip goes outside the maps on this phone")

/**
 * [pack] holds the trip but can't route on this phone (its probe failed at install, [InstalledPack.routingBroken], or
 * the engine didn't load), and no full server covers the start. Nothing was sent.
 */
class LocalRoutingUnavailableException(val pack: InstalledPack) : IOException("on-device routing unavailable for ${pack.id}")

/**
 * Picks, per request, where a route comes from (spec §7.3): the pack's engine on the phone, a full server, or
 * neither ([OutsideMapsException], nothing sent). Reroutes and faster-route checks go through here too, with the
 * current position first, so a trip that drifts out of a pack falls back to a server only if one covers it, and a
 * hub-only server is never asked.
 *
 * Off-route recalculation floors: 5 s on the phone (CPU and battery), 15 s whenever the request would go to a server
 * (the privacy floor, M4). [allowReroute] enforces the floor for the request it would make, so drifting from a pack
 * into a server's area never sends a position sooner than 15 s after the last reroute.
 */
class SwitchingRouteProvider(
    private val choose: (List<LatLng>) -> RouteChoice,
    private val local: (InstalledPack) -> CustomRouteProvider,
    private val server: (Server) -> CustomRouteProvider,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) : CustomRouteProvider {
    private val lock = Any()
    private var lastRerouteMs: Long? = null

    override suspend fun getRoutes(userLocation: UserLocation, waypoints: List<Waypoint>): List<Route> {
        val points = listOf(LatLng(userLocation.coordinates.lat, userLocation.coordinates.lng)) +
            waypoints.map { LatLng(it.coordinate.lat, it.coordinate.lng) }
        return when (val c = effective(points)) {
            is RouteChoice.Local -> local(c.pack).getRoutes(userLocation, waypoints)
            is RouteChoice.Server -> server(c.server).getRoutes(userLocation, waypoints)
            is RouteChoice.LocalUnavailable -> throw LocalRoutingUnavailableException(c.pack)
            RouteChoice.Outside -> throw OutsideMapsException()
        }
    }

    @Volatile private var tripServer: Server? = null

    /** The server the user tapped to route this trip with, after its disclosure; null otherwise. */
    val serverForTrip: Server? get() = tripServer

    /**
     * The user tapped "Route with {server} instead" and accepted what it sees: for this trip, requests that a pack holds
     * but can't route on the phone go to [s], and only where its area holds the current position. Nothing else changes.
     */
    fun useServerForTrip(s: Server) {
        tripServer = s
    }

    /** A new route preview: the tap is never carried over to another trip. */
    fun endServerTrip() {
        tripServer = null
    }

    /** The chooser's answer, with the user's tap standing in only where local routing can't run. */
    private fun effective(points: List<LatLng>): RouteChoice {
        val c = choose(points)
        val s = tripServer
        return if (c is RouteChoice.LocalUnavailable && s != null && s.isFull && s.coverage.contains(points.first())) RouteChoice.Server(s) else c
    }

    /** The recalculation floor for a reroute from [here] to [remaining]: 5 s on the phone, else 15 s. */
    fun floorFor(here: LatLng, remaining: List<LatLng>): Duration = floorOf(effective(listOf(here) + remaining))

    /**
     * Whether an off-route reroute from [here] may run now: never when it would be [RouteChoice.Outside], and only once
     * its floor has passed since the last reroute allowed. A true answer counts as a reroute.
     */
    fun allowReroute(here: LatLng, remaining: List<LatLng>): Boolean {
        val c = effective(listOf(here) + remaining)
        if (c == RouteChoice.Outside || c is RouteChoice.LocalUnavailable) return false
        val now = nowMs()
        synchronized(lock) {
            val last = lastRerouteMs
            if (last != null && now - last < floorOf(c).inWholeMilliseconds) return false
            lastRerouteMs = now
            return true
        }
    }

    /** A new trip: its first reroute isn't held back by the last trip's (which only ever erred on the safe side). */
    fun newTrip() {
        synchronized(lock) { lastRerouteMs = null }
    }

    companion object {
        val LOCAL_FLOOR = 5.seconds
        val SERVER_FLOOR = 15.seconds

        fun floorOf(c: RouteChoice): Duration = if (c is RouteChoice.Local) LOCAL_FLOOR else SERVER_FLOOR
    }
}
