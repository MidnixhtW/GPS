package org.privatenav.core.testing

import org.privatenav.core.pack.createForTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.privatenav.core.pack.CatalogEntry
import org.privatenav.core.pack.Manifest
import org.privatenav.core.pack.PackFormat
import org.privatenav.core.pack.SignatureVerifier
import org.privatenav.core.pack.TrustedKey
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import kotlin.random.Random

/**
 * Tiny signed packs for tests, signed with an Ed25519 key generated at run time (never written anywhere). Files are
 * random bytes except the style, a small tar holding `style.json` (and a sprite and a glyph range).
 */
class FixturePacks(val keyId: String = "fixture") {
    private val priv: Ed25519PrivateKeyParameters
    val publicKey: ByteArray

    init {
        val pair = Ed25519KeyPairGenerator().apply { init(Ed25519KeyGenerationParameters(SecureRandom())) }.generateKeyPair()
        priv = pair.private as Ed25519PrivateKeyParameters
        publicKey = (pair.public as Ed25519PublicKeyParameters).encoded
    }

    val trustedKey: TrustedKey get() = TrustedKey(keyId, Base64.getEncoder().encodeToString(publicKey), "Fixture key")

    fun verifier(): SignatureVerifier = SignatureVerifier(mapOf(keyId to publicKey))

    /** A `.sig` file over [bytes] (with another key id when [asKeyId] is given, e.g. to fake an unknown signer). */
    fun sign(bytes: ByteArray, asKeyId: String = keyId): ByteArray {
        val sig = Ed25519Signer().apply { init(true, priv); update(bytes, 0, bytes.size) }.generateSignature()
        return """{"alg":"ed25519","key_id":"$asKeyId","sig":"${Base64.getEncoder().encodeToString(sig)}"}""".encodeToByteArray()
    }

    class Built(
        val manifest: Manifest,
        val manifestBytes: ByteArray,
        val sigBytes: ByteArray,
        /** Release assets by `url` name, as published (gzip where the manifest says so). */
        val assets: Map<String, ByteArray>,
        val entry: CatalogEntry,
    ) {
        val dir: String get() = "pack-${manifest.id}-${manifest.version}"
    }

    /** The style shipped in fixture packs: a template with the placeholders LocalStyle rewrites. */
    val styleJson: String = """{"version":8,"name":"fixture","glyphs":"{glyphs}/{fontstack}/{range}.pbf","sprite":"{sprite}",
        |"sources":{"protomaps":{"type":"vector","url":"pmtiles://{tiles}","attribution":"© OpenStreetMap"}},
        |"layers":[{"id":"background","type":"background","paint":{"background-color":"#E7ECE5"}},
        |{"id":"water","type":"fill","source":"protomaps","source-layer":"water","paint":{"fill-color":"#AFD0E6"}}]}""".trimMargin()

    fun styleTar(json: String = styleJson): ByteArray = TarWriter()
        .add("style.json", json.encodeToByteArray())
        .add("sprites/sprite.json", "{}".encodeToByteArray())
        .add("fonts/Noto Sans Regular/0-255.pbf", ByteArray(16))
        .bytes()

    /**
     * One pack version. [seeds] changes the content of a role's file (same seed = same bytes across versions, so
     * an update with one changed seed changes only that file).
     */
    fun pack(
        id: String = "georgia",
        name: String = "Georgia",
        version: String = "2027-01-02",
        builtAt: String = "${version}T04:40:00Z",
        seeds: Map<String, Int> = emptyMap(),
        valhallaVersion: String = "3.9.3",
        bbox: List<Double> = listOf(-86.0, 30.1, -80.6, 35.2),
        /** The routing area's box (coverage plus the buffer); the coverage box when not given. */
        routingBbox: List<Double> = bbox,
        style: ByteArray = styleTar(),
        size: Int = 4_000,
        /** Exact contents for some roles, replacing the seeded bytes. */
        raw: Map<String, ByteArray> = emptyMap(),
    ): Built {
        fun poly(b: List<Double>): String {
            val (w, s, e, n) = b
            return """{"type":"Polygon","coordinates":[[[$w,$s],[$e,$s],[$e,$n],[$w,$n],[$w,$s]]]}"""
        }
        val roles = listOf(
            Triple("tiles", "tiles.pmtiles", false), Triple("routing", "valhalla/tiles.tar", true),
            Triple("traffic", "valhalla/traffic.tar", true), Triple("admins", "valhalla/admins.sqlite", true),
            Triple("search", "search.sqlite", true), Triple("data", "data.sqlite", true), Triple("style", "style.tar", true),
            Triple("hub", "segments.csv", true), Triple("license", "LICENSE-DATA.txt", false),
        )
        val assets = LinkedHashMap<String, ByteArray>()
        val files = roles.joinToString(",") { (role, file, gz) ->
            val raw = raw[role] ?: when (role) {
                "style" -> style
                "license" -> "© OpenStreetMap contributors (ODbL)\n".encodeToByteArray()
                // Real, empty databases from the shared schema (the install check opens them); the seed is in meta.
                "search", "data" -> database(role, seeds[role] ?: 0)
                else -> Random((seeds[role] ?: 0) * 31 + role.hashCode()).nextBytes(size)
            }
            val url = "$id-${file.replace('/', '-')}" + if (gz) ".gz" else ""
            val published = if (gz) gzip(raw) else raw
            assets[url] = published
            val extra = if (gz) ""","compression":"gzip","unpacked_bytes":${raw.size},"unpacked_sha256":"${sha(raw)}"""" else ""
            val phone = if (role == "hub") ""","phone":false""" else ""
            """{"role":"$role","name":"$file","url":"$url","bytes":${published.size},"sha256":"${sha(published)}"$extra$phone}"""
        }
        val manifestBytes = """{"format":1,"id":"$id","name":"$name","version":"$version","built_at":"$builtAt",
            |"osm_timestamp":"$builtAt","pipeline_commit":"fixture","valhalla_version":"$valhallaVersion",
            |"coverage":${poly(bbox)},"routing_area":${poly(routingBbox)},"features":{"camera_alerts":true},
            |"probe":{"from":[33.7,-84.4],"to":[33.71,-84.38],"segments":["9f2c4e6a8b0d1f35"]},
            |"attribution":"© OpenStreetMap contributors (ODbL).","files":[$files]}""".trimMargin().encodeToByteArray()
        val manifest = PackFormat.parseManifest(manifestBytes)
        val download = manifest.phoneFiles.sumOf { it.bytes }
        val entry = CatalogEntry(id, name, version, "../pack-$id-$version/manifest.json", download,
            manifest.phoneFiles.sumOf { it.bytes + it.installedBytes } * 11 / 10, bbox)
        return Built(manifest, manifestBytes, sign(manifestBytes), assets, entry)
    }

    /** An empty `<role>.sql` database whose meta holds [seed], so different seeds give different bytes. */
    private fun database(role: String, seed: Int): ByteArray {
        val schema = FixturePacks::class.java.getResourceAsStream("/pack-fixtures/$role.sql")!!.use { it.readBytes().decodeToString() }
        val f = java.io.File.createTempFile("fixture-$role", ".sqlite")
        try {
            f.delete()
            org.privatenav.core.pack.PackDb.createForTest(f, schema).use { db ->
                db.exec("INSERT INTO meta(k, v) VALUES ('format', '1'), ('seed', ?)", listOf(seed.toString()))
            }
            return f.readBytes()
        } finally {
            f.delete()
        }
    }

    fun catalog(packs: List<Built>, updated: String = "2027-01-02T05:00:00Z"): ByteArray {
        val entries = packs.joinToString(",") { b ->
            val e = b.entry
            """{"id":"${e.id}","name":"${e.name}","version":"${e.version}","manifest":"${e.manifest}",
                |"download_bytes":${e.downloadBytes},"disk_bytes":${e.diskBytes},"bbox":[${e.bbox.joinToString(",")}]}""".trimMargin()
        }
        return """{"format":1,"updated":"$updated","packs":[$entries]}""".encodeToByteArray()
    }

    /** A `.pnpack`: manifest.json, manifest.json.sig, then each phone file by its url name. */
    fun pnpack(b: Built): ByteArray {
        val t = TarWriter().add("manifest.json", b.manifestBytes).add("manifest.json.sig", b.sigBytes)
        b.manifest.phoneFiles.forEach { f -> t.add(f.url, b.assets[f.url]!!) }
        return t.bytes()
    }

    /**
     * Serves a catalog at /packs/catalog.json and each pack at /pack-<id>-<version>/, with HTTP Range support. Paths in
     * [throttled] are sent slowly; [requests] records every path asked for, with its Range header.
     */
    class Server(val web: MockWebServer) : Dispatcher() {
        val files = Collections.synchronizedMap(HashMap<String, ByteArray>())
        val throttled = Collections.synchronizedSet(HashSet<String>())
        val requests: MutableList<Pair<String, String?>> = Collections.synchronizedList(ArrayList())

        init { web.dispatcher = this }

        val catalogUrl: String get() = web.url("/packs/catalog.json").newBuilder().host("127.0.0.1").build().toString()

        /** Publishes under [prefix] (e.g. "/mirror": a second source on the same server, at /mirror/packs/catalog.json). */
        fun publish(fx: FixturePacks, packs: List<Built>, updated: String = "2027-01-02T05:00:00Z", catalogSig: ByteArray? = null, prefix: String = "") {
            val cat = fx.catalog(packs, updated)
            files["$prefix/packs/catalog.json"] = cat
            files["$prefix/packs/catalog.json.sig"] = catalogSig ?: fx.sign(cat)
            packs.forEach { b ->
                files["$prefix/${b.dir}/manifest.json"] = b.manifestBytes
                files["$prefix/${b.dir}/manifest.json.sig"] = b.sigBytes
                b.assets.forEach { (url, bytes) -> files["$prefix/${b.dir}/$url"] = bytes }
            }
        }

        /** Requests for pack files (not catalog or manifest). */
        fun fileRequests(): List<Pair<String, String?>> = requests.filter { (p, _) -> !p.endsWith(".json") && !p.endsWith(".sig") }

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.url.encodedPath
            val range = request.headers["Range"]
            requests += path to range
            val body = files[path] ?: return MockResponse.Builder().code(404).build()
            val b = MockResponse.Builder()
            val m = range?.let { Regex("""bytes=(\d+)-""").matchEntire(it) }
            val (code, slice) = if (m != null) {
                val start = m.groupValues[1].toInt()
                b.addHeader("Content-Range", "bytes $start-${body.size - 1}/${body.size}")
                206 to body.copyOfRange(start, body.size)
            } else {
                200 to body
            }
            b.code(code).body(Buffer().write(slice))
            if (path in throttled) b.throttleBody(256, 40, TimeUnit.MILLISECONDS)
            return b.build()
        }
    }

    companion object {
        fun sha(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

        fun gzip(b: ByteArray): ByteArray = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray()
    }
}
