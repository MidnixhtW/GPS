package org.privatenav.app.routing

import com.stadiamaps.ferrostar.core.CustomRouteProvider
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.privatenav.core.pack.InstalledPack
import uniffi.ferrostar.Route
import uniffi.ferrostar.RouteAdapter
import uniffi.ferrostar.RouteRequest
import uniffi.ferrostar.UserLocation
import uniffi.ferrostar.Waypoint
import uniffi.ferrostar.WellKnownRouteProvider
import java.io.IOException

/** Builds a Valhalla `/route` body and parses its OSRM-format reply (production: Ferrostar's own adapter). */
interface RouteCodec : AutoCloseable {
    fun requestBody(location: UserLocation, waypoints: List<Waypoint>): String
    fun parse(reply: ByteArray): List<Route>
}

/**
 * Ferrostar's Valhalla adapter, used only for its request body and its parser. The URL is a placeholder that is never
 * fetched: the body goes to the on-device engine.
 */
class FerrostarValhallaCodec(optionsJson: String) : RouteCodec {
    private val adapter = RouteAdapter.fromWellKnownRouteProvider(WellKnownRouteProvider.Valhalla(UNUSED_URL, "auto", optionsJson))

    override fun requestBody(location: UserLocation, waypoints: List<Waypoint>): String {
        val req = adapter.generateRequest(location, waypoints) as? RouteRequest.HttpPost ?: throw IOException("unexpected route request kind")
        return req.body.decodeToString()
    }

    override fun parse(reply: ByteArray): List<Route> = adapter.parseResponse(reply)

    override fun close() = adapter.destroy()

    companion object {
        const val UNUSED_URL = "http://local.invalid/route"
    }
}

/**
 * On-device routing with [pack] failed (the engine threw, or its library or Ferrostar's adapter couldn't load). The
 * user is pointed at the map, never at a server: nothing was sent.
 */
open class LocalRoutingException(val pack: InstalledPack?, message: String, cause: Throwable? = null) : IOException(message, cause)

/** The native engine can't load on this phone ([EngineCache.available] is now false for the process). */
class EngineUnavailableException(cause: Throwable) : LocalRoutingException(null, "on-device routing engine unavailable", cause)

/** Valhalla answered with an error (its `error_code`, for instance 442 "no path could be found"). */
class EngineRouteException(code: Int, message: String) : RouteHttpException(code, message)

/**
 * Routes on the phone (spec §7.1): the same request body Ferrostar would send to a server, built with the same
 * options lambda, goes to the pack's Valhalla engine; its reply is parsed by the same adapter. Nothing touches the
 * network. Throws [NoRouterException] when there is no pack to route with.
 *
 * [beforeRoute] is the live-traffic step (spec §7.4): the probe on the first route of a pack version with a hub
 * saved, and in "reopen" mode the engine reopened when speeds changed (at most every 2 minutes). Whatever it throws is
 * ignored: routing then goes on as without traffic.
 */
class LocalRouteProvider(
    private val engines: EngineCache,
    private val pack: () -> InstalledPack?,
    private val optionsJson: (stopCount: Int) -> String,
    private val beforeRoute: suspend (InstalledPack) -> Unit = {},
    private val codec: (optionsJson: String) -> RouteCodec = ::FerrostarValhallaCodec,
) : CustomRouteProvider {
    override suspend fun getRoutes(userLocation: UserLocation, waypoints: List<Waypoint>): List<Route> {
        val p = pack() ?: throw NoRouterException()
        try {
            beforeRoute(p)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        } catch (_: LinkageError) {
        }
        val c = try {
            codec(optionsJson(waypoints.size))
        } catch (e: LinkageError) {
            throw LocalRoutingException(p, "route adapter unavailable", e)
        }
        c.use {
            val reply = try {
                val body = c.requestBody(userLocation, waypoints)
                engines.use(p) { it.route(body) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: LocalRoutingException) {
                throw e
            } catch (e: Exception) {
                throw LocalRoutingException(p, "on-device routing failed", e)
            } catch (e: LinkageError) {
                throw LocalRoutingException(p, "route adapter unavailable", e)
            }
            errorCode(reply)?.let { (code, msg) -> throw EngineRouteException(code, msg) }
            return try {
                c.parse(reply.encodeToByteArray())
            } catch (e: Exception) {
                throw LocalRoutingException(p, "couldn't read the engine's reply", e)
            } catch (e: LinkageError) {
                throw LocalRoutingException(p, "route adapter unavailable", e)
            }
        }
    }

    /** Valhalla's error JSON: `{"error_code": 442, "error": "...", ...}`; null for a route reply. */
    private fun errorCode(reply: String): Pair<Int, String>? {
        if (!reply.contains("\"error_code\"")) return null
        val o = try {
            Json.parseToJsonElement(reply) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return null
        val code = o["error_code"]?.jsonPrimitive?.intOrNull ?: return null
        return code to (o["error"]?.jsonPrimitive?.content ?: "Valhalla error $code")
    }
}
