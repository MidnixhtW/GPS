package org.privatenav.core.map

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.pack.PackFormatException
import java.util.Locale

/**
 * The map style of an installed pack (spec §7.5): the pipeline's template with its placeholders pointed at files
 * under the pack. Nothing in the result may reach the network: any http(s) URL, or any scheme other than
 * `file://` and `pmtiles://file://`, is refused.
 */
object LocalStyle {
    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*://")
    private val WEB = Regex("https?://", RegexOption.IGNORE_CASE)

    /** Rewrites pmtiles://{tiles}, {glyphs} and {sprite} to file:// paths under the pack. Throws [PackFormatException] on any http(s) URL left. */
    fun build(template: JsonObject, pack: InstalledPack): JsonObject {
        val tiles = pack.file("tiles").absolutePath
        val style = pack.styleDir.absolutePath
        val swaps = listOf(
            "pmtiles://{tiles}" to "pmtiles://file://$tiles",
            "{glyphs}" to "file://$style/fonts",
            "{sprite}" to "file://$style/sprites/sprite",
        )
        val sources = template["sources"] as? JsonObject
        return JsonObject(
            template.mapValues { (k, v) ->
                if (k == "sources" && sources != null) {
                    JsonObject(sources.mapValues { (_, src) -> if (src is JsonObject) source(src, swaps) else rewrite(src, swaps) })
                } else {
                    rewrite(v, swaps)
                }
            },
        )
    }

    /** A source's `attribution` string is shown, never loaded, so a link in it is allowed; everything else is checked. */
    private fun source(src: JsonObject, swaps: List<Pair<String, String>>): JsonObject =
        JsonObject(src.mapValues { (k, v) -> if (k == "attribution" && v is JsonPrimitive && v.isString) v else rewrite(v, swaps) })

    private fun rewrite(e: JsonElement, swaps: List<Pair<String, String>>): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.mapValues { (_, v) -> rewrite(v, swaps) })
        is JsonArray -> JsonArray(e.map { rewrite(it, swaps) })
        is JsonPrimitive -> if (!e.isString) e else {
            var s = e.content
            for ((from, to) in swaps) s = s.replace(from, to)
            check(s)
            JsonPrimitive(s)
        }
    }

    private fun check(s: String) {
        val t = s.trim()
        if (WEB.containsMatchIn(t)) throw PackFormatException("pack style has a web URL")
        if (SCHEME.containsMatchIn(t)) {
            val lower = t.lowercase(Locale.ROOT)
            if (!lower.startsWith("file://") && !lower.startsWith("pmtiles://file://")) throw PackFormatException("pack style URL scheme refused")
        }
    }
}
