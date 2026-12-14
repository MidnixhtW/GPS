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
import org.privatenav.app.R
import org.privatenav.core.map.LocalStyle
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.pack.PackFormatException
import org.privatenav.core.services.MapSource
import org.privatenav.core.theme.NightStyle
import java.io.File
import java.io.IOException

/**
 * Loads the server's map style once per URL and recolors it for night on the phone. The style's own
 * glyph, sprite and tile URLs are left as they are; the client's allowlist still guards them. A pack's style is
 * read from its files and pointed at them ([LocalStyle]); it never reaches the network.
 */
class MapStyleLoader(private val http: OkHttpClient) {
    private val mutex = Mutex()
    private val cache = HashMap<String, JsonObject>()

    suspend fun load(styleUrl: String, dark: Boolean): BaseStyle {
        val day = mutex.withLock { cache[styleUrl] } ?: fetch(styleUrl).also { s -> mutex.withLock { cache[styleUrl] = s } }
        return BaseStyle.Json(if (dark) NightStyle.apply(day) else day)
    }

    /** The style of an installed pack. Throws [IOException] when it is missing, unreadable or names a web URL. */
    suspend fun loadLocal(pack: InstalledPack, dark: Boolean): BaseStyle {
        val key = "file://" + pack.dir.absolutePath
        val day = mutex.withLock { cache[key] } ?: withContext(Dispatchers.IO) {
            val text = File(pack.styleDir, "style.json").readText()
            val template = try {
                Json.parseToJsonElement(text).jsonObject
            } catch (e: IllegalArgumentException) {
                throw IOException("bad pack style", e)
            }
            try {
                LocalStyle.build(template, pack)
            } catch (e: PackFormatException) {
                throw IOException("pack style refused", e)
            }
        }.also { s -> mutex.withLock { cache[key] = s } }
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

    companion object {
        /** The label on the shaded area outside the map: the pack's name for a local map, else the server's. */
        fun outsideLabel(context: android.content.Context, source: MapSource, serverName: String?): String? = when (source) {
            is MapSource.Local -> context.getString(R.string.outside_pack, source.pack.manifest.name)
            is MapSource.Remote -> serverName?.let { context.getString(R.string.outside_area, it) }
            MapSource.None -> null
        }
    }
}
