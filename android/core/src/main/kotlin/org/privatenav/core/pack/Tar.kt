package org.privatenav.core.pack

import java.io.IOException
import java.io.InputStream

/**
 * A minimal POSIX ustar reader for pack archives (`style.tar`, `.pnpack`). Regular files and directories only: links,
 * devices, pax and GNU long-name headers are refused (the pipeline writes plain ustar). Every name is checked with
 * [PackFormat.safeEntryName], so no entry can point outside the directory it is unpacked into.
 */
class TarReader(private val input: InputStream) {
    data class Entry(val name: String, val size: Long, val isDirectory: Boolean)

    private var left = 0L      // bytes of the current entry not yet read
    private var padding = 0L
    private var done = false

    /** The next entry; its bytes are then read from [stream]. Unread bytes of the previous entry are skipped. */
    fun next(): Entry? {
        if (done) return null
        skipFully(left + padding)
        left = 0; padding = 0
        val h = ByteArray(512)
        if (!readBlock(h)) throw TarException("truncated archive")
        if (h.all { it == 0.toByte() }) { done = true; return null }
        checkSum(h)
        val magic = String(h, 257, 5, Charsets.US_ASCII)
        if (magic != "ustar") throw TarException("not a ustar archive")
        val prefix = str(h, 345, 155)
        val base = str(h, 0, 100)
        val raw = if (prefix.isEmpty()) base else "$prefix/$base"
        val type = h[156].toInt().toChar()
        val dir = type == '5'
        if (type != '0' && type != '\u0000' && !dir) throw TarException("entry type '$type' refused")
        val name = raw.removeSuffix("/")
        if (!PackFormat.safeEntryName(name)) throw TarException("unsafe entry name")
        val size = octal(h, 124, 12)
        if (size < 0 || (dir && size != 0L)) throw TarException("bad size")
        left = size
        padding = (512 - size % 512) % 512
        return Entry(name, size, dir)
    }

    /** The current entry's bytes. */
    val stream: InputStream = object : InputStream() {
        override fun read(): Int {
            val b = ByteArray(1)
            return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left == 0L) return -1
            val n = input.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) throw TarException("truncated entry")
            left -= n
            return n
        }
    }

    private fun readBlock(b: ByteArray): Boolean {
        var got = 0
        while (got < b.size) {
            val n = input.read(b, got, b.size - got)
            if (n < 0) return false
            got += n
        }
        return true
    }

    private fun skipFully(n: Long) {
        var rest = n
        val buf = ByteArray(8192)
        while (rest > 0) {
            val r = input.read(buf, 0, minOf(rest, buf.size.toLong()).toInt())
            if (r < 0) throw TarException("truncated archive")
            rest -= r
        }
    }

    private fun str(h: ByteArray, off: Int, len: Int): String {
        var end = off
        while (end < off + len && h[end] != 0.toByte()) end++
        return String(h, off, end - off, Charsets.UTF_8)
    }

    private fun octal(h: ByteArray, off: Int, len: Int): Long {
        val s = str(h, off, len).trim()
        if (s.isEmpty() || s.any { it !in '0'..'7' }) throw TarException("bad number")
        return s.toLong(8)
    }

    private fun checkSum(h: ByteArray) {
        var sum = 0L
        for (i in h.indices) sum += if (i in 148 until 156) ' '.code else h[i].toInt() and 0xff
        if (octal(h, 148, 8) != sum) throw TarException("bad header checksum")
    }
}

class TarException(msg: String) : IOException(msg)

