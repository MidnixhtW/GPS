package org.privatenav.core.speeds

import org.privatenav.core.geo.LatLng
import java.math.BigDecimal
import java.security.MessageDigest

/**
 * The stable segment key `pn-seg-v1` (spec §6.4, §7.2; packs/README.md): the first 16 hex characters of
 * `sha256("pn-seg-v1|{way_id}|{lat0},{lon0}|{lat1},{lon1}|{latN},{lonN}")` over the first, second and last point of the
 * directed edge's shape (a two-point shape repeats the last). Each coordinate is the integer `n = round(v·10⁶)`, the
 * polyline6 integer, written from that integer with exactly 6 decimals (`33.750055`, `-0.000001`, `0.000000`); a double
 * is never formatted. Python `segment_index.segment_key` and the hub compute the same key, checked against the shared
 * vectors in packs/schema/segment-key-vectors.json.
 *
 * Only shapes decoded from polyline6 (pack data, segment tiles) may go in, so `round` never meets a half-way value.
 * Duplicate keys within one build (`|n` suffixes) are settled by the pipeline, which writes the final key into the
 * pack; the app reads that key and never recomputes a suffix.
 */
object SegmentKey {
    const val PREFIX = "pn-seg-v1"

    fun of(wayId: Long, shape: List<LatLng>): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text(wayId, shape).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }.substring(0, 16)
    }

    /** The exact text that is hashed. */
    fun text(wayId: Long, shape: List<LatLng>): String {
        require(shape.size >= 2) { "a segment shape needs at least 2 points" }
        val pts = listOf(shape[0], shape[1], shape[shape.size - 1])
        return (listOf(PREFIX, wayId.toString()) + pts.map { "${coord(it.lat)},${coord(it.lon)}" }).joinToString("|")
    }

    /** `n = round(v·10⁶)` written as `n/10⁶` with 6 decimals from the integer; `-0.0` and tiny negatives give `0.000000`. */
    private fun coord(v: Double): String = BigDecimal.valueOf(Math.round(v * 1e6), 6).toPlainString()

    private val HEX16 = Regex("^[0-9a-f]{16}$")

    /** A well-formed key: 16 lowercase hex characters. */
    fun isValid(key: String): Boolean = HEX16.matches(key)
}
