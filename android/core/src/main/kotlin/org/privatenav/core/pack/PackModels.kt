package org.privatenav.core.pack

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import org.privatenav.core.server.ServerJson
import java.io.IOException

/** Signed list of the packs a source offers (`catalog.json`, spec §7.2). */
@Serializable
data class Catalog(val format: Int, val updated: String, val packs: List<CatalogEntry>)

@Serializable
data class CatalogEntry(
    val id: String,
    val name: String,
    val version: String,
    /** The manifest's URL, relative to the catalog (or absolute). */
    val manifest: String,
    @SerialName("download_bytes") val downloadBytes: Long,
    /** Space the install needs while it runs (download plus unpacked plus margin). */
    @SerialName("disk_bytes") val diskBytes: Long,
    /** [west, south, east, north]. */
    val bbox: List<Double>,
)

/** One pack version's signed description (`manifest.json`, spec §7.2). */
@Serializable
data class Manifest(
    val format: Int,
    val id: String,
    val name: String,
    val version: String,
    @SerialName("built_at") val builtAt: String,
    @SerialName("osm_timestamp") val osmTimestamp: String,
    @SerialName("pipeline_commit") val pipelineCommit: String,
    @SerialName("valhalla_version") val valhallaVersion: String,
    val coverage: JsonObject,
    @SerialName("routing_area") val routingArea: JsonObject,
    val features: PackFeatures = PackFeatures(),
    val probe: Probe? = null,
    val attribution: String,
    val files: List<PackFile>,
) {
    fun file(role: String): PackFile? = files.firstOrNull { it.role == role }

    /** The files the phone installs; `phone: false` files (the hub's segment list) are skipped. */
    val phoneFiles: List<PackFile> get() = files.filter { it.phone }
}

@Serializable
data class PackFeatures(@SerialName("camera_alerts") val cameraAlerts: Boolean = false)

/** The traffic probe pair: from/to as [lat, lon]; segment keys to slow down (spec §7.4). */
@Serializable
data class Probe(val from: List<Double>, val to: List<Double>, val segments: List<String>)

@Serializable
data class PackFile(
    val role: String,
    /** Where it is installed, relative to the version directory. */
    val name: String,
    /** The release asset, relative to the manifest. */
    val url: String,
    val bytes: Long,
    val sha256: String,
    val compression: String = "none",
    @SerialName("unpacked_bytes") val unpackedBytes: Long? = null,
    @SerialName("unpacked_sha256") val unpackedSha256: String? = null,
    val phone: Boolean = true,
) {
    val gzip: Boolean get() = compression == "gzip"

    /** Hash of the file as installed on the phone (after unpacking). */
    val installedSha256: String get() = if (gzip) unpackedSha256!! else sha256

    val installedBytes: Long get() = if (gzip) unpackedBytes!! else bytes
}

/** A `*.sig` file: an Ed25519 signature over the exact bytes of the signed file. */
@Serializable
data class PackSignature(val alg: String, @SerialName("key_id") val keyId: String, val sig: String)

class PackFormatException(msg: String) : IOException(msg)

/** Strict parsing: JSON decoding, then every rule both languages share (packs/README.md). */
object PackFormat {
    const val FORMAT = 1

    /**
     * Orders pack versions "YYYY-MM-DD[-N]": by date, then by build number, a plain date being build 1 (so `D` and
     * `D-1` are equal, `D-2` is newer), as the pipeline orders them (packs/schema/order-vectors.json). Not as strings.
     */
    fun compareVersions(a: String, b: String): Int {
        fun split(v: String): Pair<String, Int> = v.take(10) to (if (v.length > 10) v.drop(11).toIntOrNull() ?: 1 else 1)
        val (da, na) = split(a)
        val (db, nb) = split(b)
        return compareValuesBy(da to na, db to nb, { it.first }, { it.second })
    }
    const val MAX_BYTES = 2L * 1024 * 1024 * 1024 - 1          // release assets are under 2 GiB
    const val MAX_UNPACKED_BYTES = 8L * 1024 * 1024 * 1024
    val ROLES = setOf("tiles", "routing", "traffic", "admins", "search", "data", "style", "hub", "license")

    private val SHA = Regex("^[0-9a-f]{64}$")
    private val ID = Regex("^[a-z0-9][a-z0-9-]{0,63}$")
    private val VERSION = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}(-[0-9]{1,4})?$")
    private val SEGMENT = Regex("^[A-Za-z0-9_][A-Za-z0-9._-]{0,99}$")
    // Inner spaces (font stacks: "Noto Sans Regular") and an inner @ (MapLibre's "sprite@2x.json") are allowed in archive entries.
    private val ENTRY_SEGMENT = Regex("^[A-Za-z0-9_](?:[A-Za-z0-9._ @-]{0,98}[A-Za-z0-9._-])?$")
    private val KEY = Regex("^[0-9a-f]{16}$")
    private val UTC_TIME = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$")

    /**
     * The only time form catalogs and manifests use (`YYYY-MM-DDTHH:MM:SSZ`, the schema's), so the app's instant
     * comparison and the hub's string comparison agree (packs/schema/order-vectors.json).
     */
    fun isUtcTime(s: String): Boolean = UTC_TIME.matches(s) && runCatching { java.time.Instant.parse(s) }.isSuccess
    private val RESERVED = setOf("manifest.json", "manifest.json.sig", "current", "style")

    fun parseCatalog(bytes: ByteArray): Catalog {
        val c = decode(Catalog.serializer(), bytes)
        check(c.format == FORMAT) { "catalog format ${c.format}" }
        check(isUtcTime(c.updated)) { "catalog updated" }
        c.packs.forEach { e ->
            checkId(e.id, e.version)
            check(e.name.isNotBlank()) { "pack name" }
            check(e.manifest.isNotBlank()) { "manifest url" }
            check(e.downloadBytes >= 0 && e.diskBytes >= 0) { "pack sizes" }
            check(e.bbox.size == 4 && e.bbox.all { it.isFinite() }) { "bbox" }
        }
        return c
    }

    fun parseManifest(bytes: ByteArray): Manifest {
        val m = decode(Manifest.serializer(), bytes)
        check(m.format == FORMAT) { "manifest format ${m.format}" }
        checkId(m.id, m.version)
        check(m.name.isNotBlank() && isUtcTime(m.builtAt) && m.attribution.isNotBlank()) { "manifest fields" }
        check(m.files.isNotEmpty()) { "no files" }
        m.files.forEach(::checkFile)
        check(m.files.map { it.name }.toSet().size == m.files.size) { "duplicate file name" }
        check(m.files.map { it.url }.toSet().size == m.files.size) { "duplicate file url" }
        m.probe?.let { p ->
            check(p.from.size == 2 && p.to.size == 2) { "probe points" }
            check(p.segments.all { KEY.matches(it) }) { "probe segment key" }
        }
        return m
    }

    fun parseSignature(bytes: ByteArray): PackSignature {
        val s = decode(PackSignature.serializer(), bytes)
        check(s.alg.isNotBlank() && s.keyId.isNotBlank() && s.sig.isNotBlank()) { "signature fields" }
        return s
    }

    /** True for a relative path inside the pack: no leading slash, no backslash, no empty, "." or ".." segment. */
    fun safeName(name: String): Boolean {
        if (name.isEmpty() || name.length > 200) return false
        return name.split('/').all { SEGMENT.matches(it) && it != "." && it != ".." }
    }

    /**
     * An entry name inside an archive: [safeName] rules, but a segment may also hold inner spaces, as font stack
     * folders do (`fonts/Noto Sans Regular/0-255.pbf`).
     */
    fun safeEntryName(name: String): Boolean {
        if (name.isEmpty() || name.length > 200) return false
        return name.split('/').all { ENTRY_SEGMENT.matches(it) && it != "." && it != ".." }
    }

    private fun checkId(id: String, version: String) {
        check(ID.matches(id)) { "pack id" }
        check(VERSION.matches(version)) { "pack version" }
    }

    private fun checkFile(f: PackFile) {
        check(f.role in ROLES) { "unknown role ${f.role}" }
        check(safeName(f.name) && f.name !in RESERVED) { "bad file name" }
        check(safeName(f.url) && '/' !in f.url && f.url !in RESERVED) { "bad file url" }
        check(SHA.matches(f.sha256)) { "bad sha256" }
        check(f.bytes in 0..MAX_BYTES) { "bad bytes" }
        when (f.compression) {
            "none" -> Unit
            "gzip" -> {
                val ub = f.unpackedBytes
                val us = f.unpackedSha256
                check(ub != null && us != null) { "gzip without unpacked fields" }
            }
            else -> throw PackFormatException("unknown compression ${f.compression}")
        }
        f.unpackedBytes?.let { check(it in 0..MAX_UNPACKED_BYTES) { "bad unpacked bytes" } }
        f.unpackedSha256?.let { check(SHA.matches(it)) { "bad unpacked sha256" } }
    }

    private inline fun check(ok: Boolean, msg: () -> String) {
        if (!ok) throw PackFormatException(msg())
    }

    private fun <T> decode(s: kotlinx.serialization.KSerializer<T>, bytes: ByteArray): T = try {
        ServerJson.decodeFromString(s, bytes.decodeToString())
    } catch (e: SerializationException) {
        throw PackFormatException("bad json: ${e.message?.take(80)}")
    } catch (e: IllegalArgumentException) {
        throw PackFormatException("bad json: ${e.message?.take(80)}")
    }
}
