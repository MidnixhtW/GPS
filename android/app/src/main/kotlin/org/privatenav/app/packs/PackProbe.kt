package org.privatenav.app.packs

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.privatenav.app.routing.EngineCache
import org.privatenav.app.routing.EngineUnavailableException
import org.privatenav.core.pack.InstalledPack

/**
 * The install check's route (spec §7.7 "routed the probe once"): the manifest's probe pair, routed once on the phone
 * with no traffic writes. It catches an engine that can't read the pack's tiles (another Valhalla, a bad extract)
 * before the pack is confirmed. A pack without a probe must still open its engine.
 */
object PackProbe {
    enum class Result {
        /** Routed (or, with no probe pair, the engine opened). */
        OK,

        /** The engine refused the pack or found no route between the probe points. */
        FAILED,

        /** The native engine can't load on this phone: not the pack's fault. */
        NO_ENGINE,
    }

    suspend fun run(engines: EngineCache, pack: InstalledPack): Result = attempt(engines, pack, retry = true)

    /**
     * Valhalla's own answer decides (an error reply, no legs, or the actor refusing the config). Any other failure,
     * such as an I/O error writing the engine's config, is tried once more before it counts: a failed probe on a first
     * install turns directions off for that version.
     */
    private suspend fun attempt(engines: EngineCache, pack: InstalledPack, retry: Boolean): Result {
        val probe = pack.manifest.probe
        val reply = try {
            engines.use(pack) { e -> if (probe == null) null else e.route(request(probe.from, probe.to)) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: EngineUnavailableException) {
            return Result.NO_ENGINE
        } catch (_: IllegalStateException) {
            return Result.FAILED // valhalla-mobile: the actor couldn't be created on this config and these tiles
        } catch (_: Exception) {
            return if (retry) attempt(engines, pack, retry = false) else Result.FAILED
        } ?: return Result.OK
        return if (routed(reply)) Result.OK else Result.FAILED
    }

    /** A plain Valhalla `/route` request (its own JSON reply), from and to as [lat, lon]. */
    internal fun request(from: List<Double>, to: List<Double>): String = buildJsonObject {
        put("locations", buildJsonArray {
            for (p in listOf(from, to)) add(buildJsonObject { put("lat", p[0]); put("lon", p[1]) })
        })
        put("costing", "auto")
        put("directions_type", "none")
    }.toString()

    /** Valhalla's reply has a trip with status 0 and at least one leg; an error reply has an `error_code`. */
    private fun routed(reply: String): Boolean {
        val o = try {
            Json.parseToJsonElement(reply) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return false
        if ("error_code" in o) return false
        val trip = o["trip"] as? JsonObject ?: return false
        val status = trip["status"]?.jsonPrimitive?.intOrNull
        val legs = trip["legs"] as? kotlinx.serialization.json.JsonArray
        return status == 0 && !legs.isNullOrEmpty()
    }
}
