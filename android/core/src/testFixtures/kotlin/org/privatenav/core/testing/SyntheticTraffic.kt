package org.privatenav.core.testing

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A ustar traffic file laid out like `valhalla_build_extract --with-traffic`, with `edges` empty speed slots in each
 * `(tileId, edges)` tile: a port of the hub's `traffic::file::testing::synthetic_tar_bytes`.
 */
object SyntheticTraffic {
    private const val BLOCK = 512

    /** A Valhalla GraphId for local edge [local] of tile [tileId] (hub `edge_ref` in reverse). */
    fun edgeId(tileId: Int, local: Int): Long = tileId.toLong() or (local.toLong() shl 25)

    private fun header(name: String, size: Int): ByteArray {
        val h = ByteArray(BLOCK)
        fun put(at: Int, s: String) = s.toByteArray(Charsets.US_ASCII).copyInto(h, at)
        put(0, name)
        put(100, "0000644\u0000"); put(108, "0000000\u0000"); put(116, "0000000\u0000")
        put(124, "%011o\u0000".format(size)); put(136, "00000000000\u0000"); put(148, "        ")
        h[156] = '0'.code.toByte()
        put(257, "ustar\u0000"); put(263, "00")
        val sum = h.sumOf { it.toInt() and 0xFF }
        put(148, "%06o\u0000 ".format(sum))
        return h
    }

    private fun pad(b: ByteArray): ByteArray = b.copyOf((b.size + BLOCK - 1) / BLOCK * BLOCK)

    fun bytes(tiles: List<Pair<Int, Int>>): ByteArray {
        val indexSize = 16 * tiles.size
        var offset = BLOCK + (indexSize + BLOCK - 1) / BLOCK * BLOCK
        val index = ByteBuffer.allocate(indexSize).order(ByteOrder.LITTLE_ENDIAN)
        val members = ArrayList<ByteArray>()
        for ((tileId, edges) in tiles) {
            val size = 32 + 8 * edges
            index.putLong((offset + BLOCK).toLong()).putInt(tileId).putInt(size)
            val level = tileId and 7
            val id = tileId shr 3
            val data = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
            data.putLong(tileId.toLong()).putLong(0).putInt(edges).putInt(3).putInt(0).putInt(0)
            val m = pad(header("%d/%03d/%03d.gph".format(level, id / 1000, id % 1000), size) + data.array())
            offset += m.size
            members += m
        }
        val out = ByteArrayOutputStream()
        out.write(pad(header("index.bin", indexSize) + index.array()))
        members.forEach(out::write)
        out.write(ByteArray(2 * BLOCK))
        return out.toByteArray()
    }
}
