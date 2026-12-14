package org.privatenav.core.search

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.privatenav.core.geo.LatLng
import java.io.IOException

data class SearchResult(val name: String, val detail: String?, val at: LatLng)

/**
 * Search through the server's Photon geocoder. Sends only the words typed: no position, no bounding box.
 * Throws [IOException] when the server can't be reached or answers badly.
 */
class PhotonClient(private val http: OkHttpClient, private val searchBase: String) {
    suspend fun search(query: String): List<SearchResult> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val url = "${searchBase.trimEnd('/')}/api".toHttpUrl().newBuilder()
            .addQueryParameter("q", q)
            .addQueryParameter("limit", "10")
            .addQueryParameter("lang", "en")
            .build()
        val body = withContext(Dispatchers.IO) {
            http.newCall(Request.Builder().url(url).get().build()).execute().use { r ->
                if (!r.isSuccessful) throw IOException("search ${r.code}")
                r.body.string()
            }
        }
        return try {
            parse(body)
        } catch (e: IllegalArgumentException) {
            throw IOException("bad search response", e)
        } catch (e: ClassCastException) {
            throw IOException("bad search response", e)
        }
    }

    companion object {
        fun parse(json: String): List<SearchResult> {
            val root = Json.parseToJsonElement(json) as JsonObject
            val features = root["features"] as? JsonArray ?: return emptyList()
            return features.mapNotNull { f ->
                val o = f as? JsonObject ?: return@mapNotNull null
                val coords = ((o["geometry"] as? JsonObject)?.get("coordinates") as? JsonArray) ?: return@mapNotNull null
                if (coords.size < 2) return@mapNotNull null
                val props = o["properties"] as? JsonObject ?: JsonObject(emptyMap())
                fun p(k: String) = (props[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
                val street = listOfNotNull(p("housenumber"), p("street")).joinToString(" ").takeIf { it.isNotBlank() }
                val name = p("name") ?: street ?: return@mapNotNull null
                val detail = listOfNotNull(p("city"), p("state")).distinct().joinToString(", ").takeIf { it.isNotBlank() }
                SearchResult(name, detail, LatLng((coords[1] as JsonPrimitive).double, (coords[0] as JsonPrimitive).double))
            }
        }
    }
}
