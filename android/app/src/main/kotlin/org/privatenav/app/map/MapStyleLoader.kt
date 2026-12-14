package org.privatenav.app.map

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import org.maplibre.compose.style.BaseStyle
import org.privatenav.core.theme.NightStyle
import java.io.IOException

/**
 * Loads the server's map style once per URL and recolors it for night on the phone. The style's own
 * glyph, sprite and tile URLs are left as they are; the client's allowlist still guards them.
 */
class MapStyleLoader(private val http: OkHttpClient) {
    private val mutex = Mutex()
    private val cache = HashMap<String, JsonObject>()

    suspend fun load(styleUrl: String, dark: Boolean): BaseStyle {
        val day = mutex.withLock { cache[styleUrl] } ?: fetch(styleUrl).also { s -> mutex.withLock { cache[styleUrl] = s } }
        return BaseStyle.Json(if (dark) NightStyle.apply(day) else day)
    }

    private suspend fun fetch(url: String): JsonObject = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("style ${r.code}")
            val body = r.body.string()
            try {
                Json.parseToJsonElement(body).jsonObject
            } catch (e: IllegalArgumentException) {
                throw IOException("bad style", e)
            }
        }
    }
}
