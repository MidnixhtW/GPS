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

/**
 * One place: what it is, where, its OSM name (or brand), a camera's limit, a charger's sockets, and a camera's
 * direction (the direction of travel it enforces, degrees from north) when OSM tags one.
 */
data class Poi(
    val kind: PoiKind,
    val at: LatLng,
    val name: String?,
    val maxKmh: Int?,
    val sockets: List<String>,
    val dirDeg: Int? = null,
)

/** A place tile file: `<places>/12/<x>/<y>.json` (the `places` URL already ends in the map version). */
@Serializable
private data class PoiTile(val version: String? = null, val places: List<Entry> = emptyList()) {
    @Serializable
    data class Entry(val k: String, val lat: Double, val lon: Double, val n: String? = null, val m: Int? = null, val s: List<String> = emptyList(), val d: Int? = null)
}

fun parsePoiTile(json: String): List<Poi> =
    ServerJson.decodeFromString(PoiTile.serializer(), json).places.mapNotNull { e -> poiOf(e.k, e.lat, e.lon, e.n, e.m, e.s, e.d) }

/**
 * One place from its place-tile fields, with the checks every source shares (server place tiles and a pack's
 * data.sqlite, so both give the same [Poi]): an unknown kind or a position off the globe is dropped; a name is cut at
 * 80 characters, a limit outside 5-250 km/h, a direction outside 0-359 and sockets past the 8th are left out.
 */
fun poiOf(k: String, lat: Double, lon: Double, n: String?, m: Int?, s: List<String>, d: Int?): Poi? {
    val kind = PoiKind.of(k) ?: return null
    if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
    return Poi(kind, LatLng(lat, lon), n?.take(MAX_NAME), m?.takeIf { it in 5..250 }, s.take(8), d?.takeIf { it in 0..359 })
}

private const val MAX_NAME = 80

/** The result of asking for one place tile. */
sealed interface PoiFetch {
    /** The tile's places; a tile the server doesn't have (404) is found and empty. */
    data class Found(val places: List<Poi>) : PoiFetch

    /** The server can't be reached or answered with a server error: stop for this refresh. */
    data object Unreachable : PoiFetch

    /** The server answered, but not with a usable tile: skip it and ask again next refresh. */
    data object Bad : PoiFetch
}

/**
 * Fetches place tiles. Nothing is kept here: the trip's own cache lives in ReportRepository and is cleared when a
 * trip begins, so a later trip asks for its whole plan and reveals nothing about earlier ones.
 */
class PoiTileFetcher(private val http: OkHttpClient) {
    suspend fun places(base: String, tile: Tile12): PoiFetch {
        val url = "${base.trimEnd('/')}/${tile.path}.json"
        return withContext(Dispatchers.IO) {
            try {
                http.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
                    when {
                        resp.code == 404 -> PoiFetch.Found(emptyList())
                        resp.code >= 500 || resp.code == 429 -> PoiFetch.Unreachable
                        !resp.isSuccessful -> PoiFetch.Bad
                        else -> try { PoiFetch.Found(parsePoiTile(resp.body.string())) } catch (_: Exception) { PoiFetch.Bad }
                    }
                }
            } catch (_: IOException) {
                PoiFetch.Unreachable
            }
        }
    }
}
