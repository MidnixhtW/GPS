package org.privatenav.core.hub

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.privatenav.core.geo.Geo
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Tile12
import org.privatenav.core.server.ServerJson
import java.io.IOException

/**
 * Talks to one hub. Every call is a single, self-contained request: no tokens, no cookies, nothing that
 * ties one request to another. Responses are never logged.
 */
class HubClient(
    private val http: OkHttpClient,
    private val baseUrl: String,
    /** A fresh, never-reused client per submission (see [org.privatenav.core.net.SubmitHttp]). */
    private val submitHttp: () -> OkHttpClient = { http },
) {
    private val base = baseUrl.trimEnd('/')
    private val jsonType = "application/json".toMediaType()

    @Serializable private data class Created(val id: String)

    suspend fun reportsInTile(tile: Tile12): List<Report> {
        val url = "$base/v1/reports".toHttpUrl().newBuilder().addQueryParameter("tile", tile.path).build()
        val body = execute(Request.Builder().url(url).get().build(), notFoundIsEmpty = false) ?: return emptyList()
        return decode { ServerJson.decodeFromString(ListSerializer(Report.serializer()), body) }
    }

    /** Sends exactly {"type","lat","lon"}, with lat/lon rounded to 4 decimals here whatever the caller passes. */
    suspend fun submitReport(type: ReportType, at: LatLng): String {
        val p = Geo.roundForReport(at)
        val json = buildJsonObject {
            put("type", ServerJson.encodeToJsonElement(ReportType.serializer(), type))
            put("lat", p.lat)
            put("lon", p.lon)
        }.toString()
        val body = execute(Request.Builder().url("$base/v1/reports").post(json.toRequestBody(jsonType)).build(), client = submitHttp())
            ?: throw HubException(HubException.Kind.BAD_RESPONSE)
        return decode { ServerJson.decodeFromString(Created.serializer(), body).id }
    }

    suspend fun vote(reportId: String, stillThere: Boolean) {
        val json = buildJsonObject { put("still_there", stillThere) }.toString()
        val url = "$base/v1/reports".toHttpUrl().newBuilder().addPathSegment(reportId).addPathSegment("vote").build()
        execute(Request.Builder().url(url).post(json.toRequestBody(jsonType)).build(), client = submitHttp())
    }

    /** One speed item per request, never batched. */
    suspend fun submitSpeed(item: SpeedItem) {
        val json = ServerJson.encodeToString(SpeedItem.serializer(), item)
        execute(Request.Builder().url("$base/v1/speeds").post(json.toRequestBody(jsonType)).build(), client = submitHttp())
    }

    /** Published speeds in one tile. A hub without this route (404) has no traffic: empty list. */
    suspend fun speedsInTile(tile: Tile12): List<TileSpeed> {
        val url = "$base/v1/speeds".toHttpUrl().newBuilder().addQueryParameter("tile", tile.path).build()
        val body = execute(Request.Builder().url(url).get().build(), notFoundIsEmpty = true) ?: return emptyList()
        return decode { ServerJson.decodeFromString(ListSerializer(TileSpeed.serializer()), body) }
    }

    /** Returns the body, or null for 204/empty, or null for 404 when [notFoundIsEmpty]. */
    private suspend fun execute(request: Request, notFoundIsEmpty: Boolean = false, client: OkHttpClient = http): String? = withContext(Dispatchers.IO) {
        try {
            client.newCall(request).execute().use { resp ->
                when {
                    resp.code == 404 && notFoundIsEmpty -> null
                    resp.code == 404 -> throw HubException(HubException.Kind.NOT_FOUND)
                    resp.code == 429 -> throw HubException(HubException.Kind.RATE_LIMITED)
                    resp.code in 400..499 -> throw HubException(HubException.Kind.REJECTED)
                    resp.code >= 500 -> throw HubException(HubException.Kind.UNREACHABLE)
                    resp.code == 204 -> null
                    else -> resp.body.string().ifEmpty { null }
                }
            }
        } catch (e: HubException) {
            throw e
        } catch (_: IOException) {
            throw HubException(HubException.Kind.UNREACHABLE)
        }
    }

    private inline fun <T> decode(block: () -> T): T = try {
        block()
    } catch (_: Exception) {
        throw HubException(HubException.Kind.BAD_RESPONSE)
    }
}
