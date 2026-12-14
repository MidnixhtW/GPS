package org.privatenav.core.routing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.privatenav.core.pack.InstalledPack
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The config for the on-device Valhalla engine (spec §7.1, §4): the app's base config (assets/valhalla-base.json)
 * with the pack's files filled in. It never fetches anything: every `tile_url*` key is removed at any depth, and so is
 * `statsd` (metrics over UDP). Logging is off. `tile_dir` points into the pack and is never created; with a tile
 * extract Valhalla reads only that.
 */
object LocalValhallaConfig {
    const val MAX_CACHE_BYTES = 134_217_728L
    private val OFF = JsonObject(mapOf("type" to JsonPrimitive("")))
    private val json = Json { prettyPrint = false }

    fun build(base: JsonObject, pack: InstalledPack, trafficFile: File): JsonObject {
        val clean = scrub(base) as JsonObject
        val mjolnir = (clean["mjolnir"] as? JsonObject).orEmpty() + mapOf(
            "tile_extract" to JsonPrimitive(pack.file("routing").absolutePath),
            "traffic_extract" to JsonPrimitive(trafficFile.absolutePath),
            "admin" to JsonPrimitive(pack.file("admins").absolutePath),
            "tile_dir" to JsonPrimitive(File(pack.dir, "valhalla/tiles").absolutePath),
            "max_cache_size" to JsonPrimitive(MAX_CACHE_BYTES),
            "use_lru_mem_cache" to JsonPrimitive(true),
            "logging" to OFF,
        )
        return JsonObject(clean - "statsd" + mapOf("mjolnir" to JsonObject(mjolnir), "logging" to OFF))
    }

    /** Writes the config to dir/<id>@<version>.json (replaced atomically) and returns the file. */
    fun write(base: JsonObject, pack: InstalledPack, trafficFile: File, dir: File): File {
        val c = build(base, pack, trafficFile)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("can't create $dir")
        val out = File(dir, "${pack.id}@${pack.version}.json")
        val tmp = File(dir, "${out.name}.tmp")
        tmp.writeText(json.encodeToString(JsonObject.serializer(), c))
        Files.move(tmp.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        return out
    }

    private fun scrub(e: JsonElement): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.filterKeys { !it.startsWith("tile_url") }.mapValues { (_, v) -> scrub(v) })
        is JsonArray -> JsonArray(e.map(::scrub))
        else -> e
    }

    private fun JsonObject?.orEmpty(): Map<String, JsonElement> = this ?: emptyMap()
}
