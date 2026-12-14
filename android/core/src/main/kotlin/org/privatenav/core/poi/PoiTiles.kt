package org.privatenav.core.poi

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Tile12
import org.privatenav.core.server.ServerJson
import java.io.IOException

/** Kinds of place in the server's place tiles (OSM data from the map build). */
enum class PoiKind(val wire: String) {
    FUEL("fuel"),
    CHARGING("charging"),
    PARKING("parking"),
    SPEED_CAMERA("speed_camera"),
    RED_LIGHT_CAMERA("red_light_camera");

    val isCamera: Boolean get() = this == SPEED_CAMERA || this == RED_LIGHT_CAMERA

    companion object {
        fun of(wire: String): PoiKind? = entries.firstOrNull { it.wire == wire }
    }
}

/** One place: what it is, where, its OSM name (or brand), a camera's limit and a charger's sockets. */
data class Poi(val kind: PoiKind, val at: LatLng, val name: String?, val maxKmh: Int?, val sockets: List<String>)

/** A place tile file: `<places>/12/<x>/<y>.json` (the `places` URL already ends in the map version). */
@Serializable
private data class PoiTile(val version: String? = null, val places: List<Entry> = emptyList()) {
    @Serializable
    data class Entry(val k: String, val lat: Double, val lon: Double, val n: String? = null, val m: Int? = null, val s: List<String> = emptyList())
}

fun parsePoiTile(json: String): List<Poi> =
    ServerJson.decodeFromString(PoiTile.serializer(), json).places.mapNotNull { e ->
        val kind = PoiKind.of(e.k) ?: return@mapNotNull null
        if (e.lat !in -90.0..90.0 || e.lon !in -180.0..180.0) return@mapNotNull null
        Poi(kind, LatLng(e.lat, e.lon), e.n?.take(MAX_NAME), e.m?.takeIf { it in 5..250 }, e.s.take(8))
    }

private const val MAX_NAME = 80

/**
 * Place tiles in memory (LRU). Files are immutable per map version, so the key is the URL. A missing tile (404)
 * is empty. A failed or malformed fetch is remembered for [FAILURE_TTL_MS], so a down server isn't asked again
 * on every refresh.
 */
class PoiTileCache(
    private val http: OkHttpClient,
    private val maxTiles: Int = 64,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val failedUntil = HashMap<String, Long>()
    private val cache = object : LinkedHashMap<String, List<Poi>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Poi>>?) = size > maxTiles
    }

    suspend fun places(base: String, tile: Tile12): List<Poi> {
        val url = "${base.trimEnd('/')}/${tile.path}.json"
        synchronized(cache) { cache[url] }?.let { return it }
        synchronized(failedUntil) {
            val until = failedUntil[url]
            if (until != null && nowMs() < until) return emptyList()
            failedUntil.remove(url)
        }
        val result = withContext(Dispatchers.IO) {
            try {
                http.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
                    when {
                        resp.code == 404 -> emptyList()
                        !resp.isSuccessful -> null
                        else -> try { parsePoiTile(resp.body.string()) } catch (_: Exception) { null }
                    }
                }
            } catch (_: IOException) {
                null
            }
        }
        if (result == null) {
            synchronized(failedUntil) { failedUntil[url] = nowMs() + FAILURE_TTL_MS }
            return emptyList()
        }
        synchronized(cache) { cache[url] = result }
        return result
    }

    companion object {
        const val FAILURE_TTL_MS = 60_000L
    }
}
