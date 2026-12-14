package org.privatenav.app.traffic

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.privatenav.app.routing.EngineCache
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.traffic.TrafficTar
import java.io.IOException

/**
 * How this phone's on-device router takes live speeds for one pack version (spec §7.4), stored in
 * `Settings.trafficModes` under "id@version" as [key].
 */
enum class TrafficMode(val key: String) {
    /** Speeds written to the traffic file are seen by the next route. */
    LIVE("live"),

    /** Seen only after the engine is opened again: routes reopen it at most every 2 minutes when speeds changed. */
    REOPEN("reopen"),

    /** Never seen: no speeds are written. Routing works as without traffic. */
    OFF("off"),
    ;

    companion object {
        fun of(key: String?): TrafficMode? = entries.firstOrNull { it.key == key }
    }
}

/**
 * The per-device traffic probe (spec §7.4): about a second, no request. Steps:
 * 1. route the manifest's probe pair (d0);
 * 2. write 5 km/h on the probe segments into the working traffic file;
 * 3. route again (d1): d1 ≥ 1.5 × d0 is [TrafficMode.LIVE];
 * 4. else reopen the engine and route again (d2): d2 ≥ 1.5 × d0 is [TrafficMode.REOPEN], else [TrafficMode.OFF];
 * 5. zero the probe segments, write back any live speed held for them ([restore]), and reopen once more if the
 *    engine read the file at open.
 * A pack with no probe (or none of its probe segments in the pack) is [TrafficMode.REOPEN]; any failure is
 * [TrafficMode.OFF], with the probe segments zeroed, so routing goes on as without traffic.
 */
class TrafficProbe(
    private val engines: EngineCache,
    private val traffic: (InstalledPack) -> TrafficTar,
    private val edgeFor: (InstalledPack, String) -> Long?,
    /** Called with the probe edges once zeroed, so live speeds already on them are written back. */
    private val restore: (InstalledPack, Set<Long>) -> Unit = { _, _ -> },
) {
    suspend fun run(pack: InstalledPack): TrafficMode {
        val probe = pack.manifest.probe ?: return TrafficMode.REOPEN
        val tar = try {
            traffic(pack)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return TrafficMode.OFF
        }
        val edges = probe.segments.mapNotNull { edgeFor(pack, it) }.filter(tar::hasEdge)
        if (edges.isEmpty()) return TrafficMode.REOPEN
        val request = request(probe.from, probe.to)
        var reopened = false
        return try {
            val d0 = duration(pack, request)
            edges.forEach { tar.write(it, SLOW_KMH) }
            tar.flush()
            val d1 = duration(pack, request)
            if (d1 >= SLOWER * d0) {
                TrafficMode.LIVE
            } else {
                engines.reopen(pack)
                reopened = true
                val d2 = duration(pack, request)
                if (d2 >= SLOWER * d0) TrafficMode.REOPEN else TrafficMode.OFF
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            TrafficMode.OFF
        } finally {
            try {
                edges.forEach { tar.write(it, null) }
                tar.flush()
                restore(pack, edges.toSet())
                // An engine that read the file when it opened still holds the 5 km/h: open it again on the zeroed file.
                if (reopened) engines.reopen(pack)
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun duration(pack: InstalledPack, request: String): Double {
        val reply = engines.use(pack) { it.route(request) }
        val trip = (Json.parseToJsonElement(reply) as? JsonObject)?.get("trip") as? JsonObject
            ?: throw IOException("no trip in the probe reply")
        val summary = trip["summary"] as? JsonObject ?: throw IOException("no summary in the probe reply")
        return summary["time"]?.jsonPrimitive?.doubleOrNull?.takeIf { it > 0 } ?: throw IOException("no time in the probe reply")
    }

    companion object {
        /** The speed written on the probe segments (spec §7.4 step 2). */
        const val SLOW_KMH = 5
        private const val SLOWER = 1.5

        /** A plain Valhalla `/route` request at the current time (live speeds apply only then), [lat, lon] points. */
        internal fun request(from: List<Double>, to: List<Double>): String = buildJsonObject {
            put("locations", buildJsonArray {
                for (p in listOf(from, to)) add(buildJsonObject { put("lat", p[0]); put("lon", p[1]) })
            })
            put("costing", "auto")
            put("directions_type", "none")
            putJsonObject("date_time") { put("type", 0) }
        }.toString()
    }
}

/** The "reopen" mode's rule (spec §7.4 "refreshes every 2 min"). */
object TrafficReopen {
    const val INTERVAL_MS = 120_000L

    /** Reopen before a route when speeds changed since the last reopen and that was at least [INTERVAL_MS] ago. */
    fun due(mode: TrafficMode?, changedSinceMs: Long, lastReopenMs: Long, nowMs: Long): Boolean =
        mode == TrafficMode.REOPEN && changedSinceMs > lastReopenMs && nowMs - lastReopenMs >= INTERVAL_MS
}
