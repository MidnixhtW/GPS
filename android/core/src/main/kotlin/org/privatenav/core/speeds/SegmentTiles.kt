package org.privatenav.core.speeds

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline
import org.privatenav.core.geo.Tile12
import org.privatenav.core.geo.decodePolyline6
import org.privatenav.core.server.ServerJson
import java.io.IOException

/** One GPS fix, as the trip logic sees it. */
data class Fix(val at: LatLng, val speedMps: Double?, val courseDeg: Double?, val accuracyM: Double, val timeMs: Long)

/** A road segment: an OSM way section in one travel direction, as the server's segment index numbers them. */
data class SegmentId(val wayId: Long, val index: Int)

data class Segment(val id: SegmentId, val roadClass: String, val line: Polyline)

/** A segment tile file: `<segments>/<version>/12/<x>/<y>.json`. */
@Serializable
data class SegmentTile(val version: String, val segments: List<Entry>) {
    @Serializable
    data class Entry(val w: Long, val i: Int, val c: String, val g: String)
}

fun parseSegmentTile(json: String): List<Segment> =
    ServerJson.decodeFromString(SegmentTile.serializer(), json).segments.mapNotNull { e ->
        val pts = try { decodePolyline6(e.g) } catch (_: Exception) { return@mapNotNull null }
        if (pts.size < 2) null else Segment(SegmentId(e.w, e.i), e.c, Polyline(pts))
    }

/**
 * Fetches and keeps segment tiles in memory (LRU). Files are immutable per map-data version, so the key is
 * version + tile. A missing tile (404) is an empty list. Network errors return empty and are not cached.
 */
class SegmentTileCache(private val http: OkHttpClient, private val maxTiles: Int = 64) {
    private val cache = object : LinkedHashMap<String, List<Segment>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Segment>>?) = size > maxTiles
    }

    suspend fun segments(base: String, version: String, tile: Tile12): List<Segment> {
        val key = "$version/${tile.path}"
        synchronized(cache) { cache[key] }?.let { return it }
        val url = "${base.trimEnd('/')}/$version/${tile.path}.json"
        val result = withContext(Dispatchers.IO) {
            try {
                http.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
                    when {
                        resp.code == 404 -> emptyList()
                        !resp.isSuccessful -> null
                        else -> try { parseSegmentTile(resp.body.string()) } catch (_: Exception) { null }
                    }
                }
            } catch (_: IOException) {
                null
            }
        } ?: return emptyList()
        synchronized(cache) { cache[key] = result }
        return result
    }
}
