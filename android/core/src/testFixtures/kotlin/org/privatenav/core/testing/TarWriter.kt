package org.privatenav.core.testing

import java.io.ByteArrayOutputStream

/** Writes a POSIX ustar archive in memory, for tests. [type] '0' is a regular file; any other char writes that type. */
class TarWriter {
    private val out = ByteArrayOutputStream()

    fun add(name: String, data: ByteArray, type: Char = '0', link: String = ""): TarWriter {
        val h = ByteArray(512)
        fun put(off: Int, len: Int, s: String) { s.encodeToByteArray().copyInto(h, off, 0, minOf(len, s.length)) }
        fun octal(off: Int, len: Int, v: Long) = put(off, len, v.toString(8).padStart(len - 1, '0') + "\u0000")
        put(0, 100, name)
        octal(100, 8, 420)
        octal(108, 8, 0); octal(116, 8, 0)
        octal(124, 12, if (type == '0') data.size.toLong() else 0)
        octal(136, 12, 0)
        for (i in 148 until 156) h[i] = ' '.code.toByte()
        h[156] = type.code.toByte()
        put(157, 100, link)
        put(257, 6, "ustar\u0000"); put(263, 2, "00")
        val sum = h.sumOf { it.toInt() and 0xff }
        put(148, 8, sum.toString(8).padStart(6, '0') + "\u0000 ")
        out.write(h)
        if (type == '0') {
            out.write(data)
            val pad = (512 - data.size % 512) % 512
            out.write(ByteArray(pad))
        }
        return this
    }

    fun bytes(): ByteArray = out.toByteArray() + ByteArray(1024)
}
