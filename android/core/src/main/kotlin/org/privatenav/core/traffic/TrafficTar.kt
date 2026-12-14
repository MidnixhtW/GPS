package org.privatenav.core.traffic

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** A traffic file that is not laid out as Valhalla's `valhalla_build_extract --with-traffic` writes it. */
class TrafficTarException(message: String) : IOException(message)

/**
 * Valhalla's live-traffic file (`traffic.tar`) of an installed pack, modified in place: a port of the hub's writer,
 * `hub/src/traffic/file.rs` (`TrafficFile`), line for line where it matters, so both write the same bytes
 * (`TrafficTarTest` checks golden files the hub's own code wrote: `bundle/tests/test_traffic_golden.py`).
 *
 * Layout (file.rs): a ustar archive whose first member is `index.bin`, a list of 16-byte little-endian entries
 * `<data offset u64, tile id u32, size u32>`; each tile's data is a 32-byte header (`last_update u64` at +8, edge
 * count `u32` at +16, `traffic_tile_version u32` at +20, which must be 3) and then one 8-byte speed word per edge.
 *
 * The on-device router maps the same file and reads it as it routes, so every change is one aligned 8-byte write at
 * a slot's own offset (the hub uses atomic stores into its mapping; here each word goes through the file channel in
 * one positional write, which the kernel's page cache makes visible to the mapping). That a reader of the mapping
 * never sees half a word is assumed, not guaranteed: an aligned 8-byte `pwrite` within one page is copied whole on
 * Linux/Android in practice, and VERIFY-v2 check 4 checks it on a device. The file is never truncated,
 * resized, replaced or renamed here. Thread-safe (live speeds and the traffic probe may write at once).
 */
class TrafficTar(file: File) : Closeable {
    private val raf = RandomAccessFile(file, "rw")
    private val channel: FileChannel = raf.channel
    private val length: Long = raf.length()
    private val tiles: Map<Int, Tile>
    private val word = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)

    private data class Tile(val offset: Long, val edges: Int)

    init {
        tiles = try {
            parseIndex()
        } catch (e: Exception) {
            raf.close()
            throw e as? TrafficTarException ?: TrafficTarException("traffic file unreadable: ${e.javaClass.simpleName}")
        }
    }

    /** Number of tiles listed in `index.bin`. */
    val tileCount: Int get() = tiles.size

    private fun read(at: Long, n: Int): ByteBuffer {
        val b = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
        while (b.hasRemaining()) {
            if (channel.read(b, at + b.position()) < 0) throw TrafficTarException("traffic file too short")
        }
        return b.flip()
    }

    private fun ensure(ok: Boolean, message: () -> String) {
        if (!ok) throw TrafficTarException(message())
    }

    /** file.rs `parse_index`. */
    private fun parseIndex(): Map<Int, Tile> {
        ensure(length >= BLOCK) { "traffic file too short" }
        val header = read(0, BLOCK).array()
        val nameEnd = (0 until 100).firstOrNull { header[it] == 0.toByte() } ?: 100
        ensure(String(header, 0, nameEnd, Charsets.US_ASCII) == "index.bin") { "first tar member must be index.bin" }
        val sizeText = String(header, 124, 12, Charsets.US_ASCII).trim { it == '\u0000' || it == ' ' }
        val size = sizeText.toLongOrNull(8) ?: throw TrafficTarException("bad index.bin size")
        ensure(size % INDEX_ENTRY == 0L) { "index.bin size is not a whole number of entries" }
        ensure(BLOCK + size <= length) { "index.bin runs past the end of the file" }
        val index = read(BLOCK.toLong(), size.toInt())
        val out = HashMap<Int, Tile>()
        repeat((size / INDEX_ENTRY).toInt()) {
            val offset = index.long
            val tileId = index.int
            val len = index.int.toLong() and 0xFFFF_FFFFL
            ensure(offset >= 0 && offset % 8 == 0L) { "tile $tileId: data offset not 8-byte aligned" }
            ensure(len >= TILE_HEADER && offset + len <= length) { "tile $tileId: data runs past the end of the file" }
            val h = read(offset, TILE_HEADER)
            val edges = h.getInt(16)
            val version = h.getInt(20)
            ensure(version == TRAFFIC_TILE_VERSION) {
                "tile $tileId: traffic_tile_version $version, expected $TRAFFIC_TILE_VERSION"
            }
            ensure(edges >= 0 && len == TILE_HEADER + 8L * edges) { "tile $tileId: size $len does not match $edges edges" }
            ensure(out.put(tileId, Tile(offset, edges)) == null) { "tile $tileId listed twice in index.bin" }
        }
        return out
    }

    /** file.rs `slot`: the byte offset of [edgeId]'s speed word, or null when its tile or local id isn't in the file. */
    private fun slot(edgeId: Long): Long? {
        val (tileId, local) = edgeRef(edgeId)
        val tile = tiles[tileId] ?: return null
        return if (local < tile.edges) tile.offset + TILE_HEADER + 8L * local else null
    }

    /** True when [edgeId] has a speed slot in this file. */
    fun hasEdge(edgeId: Long): Boolean = slot(edgeId) != null

    private fun store(at: Long, value: Long) {
        check(at % 8 == 0L && at + 8 <= length)
        word.clear()
        word.putLong(value).flip()
        while (word.hasRemaining()) channel.write(word, at + word.position())
    }

    /** Current word for [edgeId] (0 when unset or not in the file); file.rs `get`. */
    @Synchronized fun read(edgeId: Long): Long = slot(edgeId)?.let { read(it, 8).long } ?: 0L

    /**
     * Writes [edgeId]'s speed: [speedKmh] encoded as [encodeSpeed], or zero (unknown speed) for null. Edges not in
     * the file are ignored (file.rs `set`).
     */
    @Synchronized fun write(edgeId: Long, speedKmh: Int?) {
        val at = slot(edgeId) ?: return
        store(at, speedKmh?.let(::encodeSpeed) ?: 0L)
    }

    /** Records the time of the latest write in the header of [edgeId]'s tile (file.rs `touch`, by tile). */
    @Synchronized fun touch(edgeId: Long, unixSecs: Long) {
        val tile = tiles[edgeRef(edgeId).first] ?: return
        store(tile.offset + 8, unixSecs)
    }

    /** Zeroes every speed slot (unknown speed) in every tile; file.rs `clear_all`. Last-update stamps stay. */
    @Synchronized fun zeroAll() {
        for (t in tiles.values) {
            val zeros = ByteBuffer.allocate(8 * t.edges)
            val start = t.offset + TILE_HEADER
            while (zeros.hasRemaining()) channel.write(zeros, start + zeros.position())
        }
    }

    /** Writes the changes through to storage (file.rs `flush`; the router already sees them). */
    @Synchronized fun flush() = channel.force(false)

    /** Test support: offset of the last-update word in [edgeId]'s tile header. */
    internal fun headerWordOf(edgeId: Long): Long = tiles.getValue(edgeRef(edgeId).first).offset + 8

    @Synchronized override fun close() = raf.close()

    companion object {
        /** `traffic_tile_version` Valhalla 3.x requires in every tile header. */
        const val TRAFFIC_TILE_VERSION = 3
        private const val BLOCK = 512
        private const val TILE_HEADER = 32
        private const val INDEX_ENTRY = 16

        /**
         * A speed as a Valhalla `TrafficSpeed` word, as file.rs `encode_speed`: overall speed and speed1 =
         * round(km/h / 2) with km/h clamped to [2, 252], breakpoint1 = 255 (one subsegment for the whole edge),
         * congestion unknown. Never 0, because an overall speed of 0 means the road is closed.
         */
        fun encodeSpeed(kmh: Int): Long {
            val e = Math.round(kmh.coerceIn(2, 252) / 2.0) // half away from zero, as Rust's f64::round for positives
            return e or (e shl 7) or (255L shl 28)
        }

        /** hub/src/traffic/mod.rs `edge_ref`: a Valhalla GraphId (level 3 bits, tile 22, id 21) as (tile id, local id). */
        fun edgeRef(graphId: Long): Pair<Int, Int> {
            val level = graphId and 0x7
            val tile = (graphId shr 3) and 0x3F_FFFF
            val local = (graphId shr 25) and 0x1F_FFFF
            return ((tile shl 3) or level).toInt() to local.toInt()
        }
    }
}
