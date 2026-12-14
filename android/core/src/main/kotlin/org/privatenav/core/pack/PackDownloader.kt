package org.privatenav.core.pack

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.privatenav.core.net.BlockedHostException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.ZipException

class PackDownloadException(val kind: Kind, msg: String) : IOException(msg) {
    enum class Kind { NETWORK, HTTP, HASH_MISMATCH, TOO_LARGE, BLOCKED_HOST, CANCELLED, STORAGE }
}

/**
 * Downloads pack files with the scoped pack client (spec §7.1, §7.7):
 * - into `partialDir/<sha256>.part`, resuming with `Range` from what is already there (whose bytes are re-hashed
 *   first), restarting from zero when a server ignores the Range or answers with a different Content-Range;
 * - never reading more than the manifest's size (+ one buffer), never unpacking more than `unpacked_bytes`;
 * - verifying the SHA-256 of what was downloaded and, for gzip, of what was unpacked, before the file reaches
 *   [download]'s `dest` by an atomic rename. A file whose hash wasn't checked is never at `dest`.
 * Cancelling the coroutine keeps the partial file for the next attempt.
 */
class PackDownloader(
    private val client: OkHttpClient,
    private val partialDir: File,
    private val open: (File, Boolean) -> java.io.OutputStream = { f, append -> FileOutputStream(f, append) },
) {

    suspend fun fetchSmall(url: HttpUrl, maxBytes: Long = 1_048_576): ByteArray = withContext(Dispatchers.IO) {
        call(Request.Builder().url(url).build()) { resp ->
            if (resp.code != 200) throw PackDownloadException(PackDownloadException.Kind.HTTP, "HTTP ${resp.code}")
            val out = java.io.ByteArrayOutputStream()
            resp.body.byteStream().use { input ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > maxBytes) throw PackDownloadException(PackDownloadException.Kind.TOO_LARGE, "over $maxBytes bytes")
                }
            }
            out.toByteArray()
        }
    }

    /** Downloads [file] from [url] into [dest] (unpacked when gzip); verifies sha256 and size; resumes from partialDir/<sha256>.part. */
    suspend fun download(url: HttpUrl, file: PackFile, dest: File, onProgress: (done: Long, total: Long) -> Unit = { _, _ -> }) =
        withContext(Dispatchers.IO) {
            partialDir.mkdirs()
            val part = File(partialDir, "${file.sha256}.part")
            var attempt = 0
            // A .part left by an earlier run may hold a torn write; if the resumed file fails its hash, start over once.
            var mayRestart = part.length() > 0
            try {
                while (true) {
                    try {
                        fetchInto(url, file, part, onProgress)
                        break
                    } catch (e: PackDownloadException) {
                        if (e.kind == PackDownloadException.Kind.HASH_MISMATCH && mayRestart) {
                            mayRestart = false
                            part.delete()
                            continue
                        }
                        // A dropped connection or a short body: try again from what we have, a few times.
                        if (e.kind != PackDownloadException.Kind.NETWORK || ++attempt >= RETRIES) throw e
                    }
                }
                currentCoroutineContext().ensureActive()
                dest.parentFile?.mkdirs()
                if (file.gzip) {
                    part.inputStream().use { verifyAndUnpack(it, file, dest, open) }
                    part.delete()
                } else {
                    try { moveAtomic(part, dest) } catch (e: IOException) { throw storage(e) }
                }
            } catch (e: PackDownloadException) {
                // The phone is out of space (or can't write): don't keep a partial file that only takes more of it.
                if (e.kind == PackDownloadException.Kind.STORAGE) part.delete()
                throw e
            }
        }

    /** Fills [part] with exactly file.bytes bytes whose SHA-256 is file.sha256, or throws (deleting it when it's bad). */
    private suspend fun fetchInto(url: HttpUrl, file: PackFile, part: File, onProgress: (Long, Long) -> Unit) {
        if (part.length() > file.bytes) part.delete()
        val digest = MessageDigest.getInstance("SHA-256")
        var have = if (part.exists()) hashPrefix(part, digest) else 0L
        var restarted = false
        while (have < file.bytes) {
            val req = Request.Builder().url(url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
            val restart = call(req) { resp ->
                when {
                    resp.code == 206 && have > 0 && contentRangeOk(resp, have, file.bytes) -> {
                        have = stream(resp.body.byteStream(), part, true, have, file.bytes, digest, onProgress)
                        false
                    }
                    resp.code == 206 -> true // a range we didn't ask for: start over without Range
                    resp.code == 200 -> {     // the whole file (a server that ignores Range): from zero, not appended
                        digest.reset()
                        have = stream(resp.body.byteStream(), part, false, 0, file.bytes, digest, onProgress)
                        false
                    }
                    else -> throw PackDownloadException(PackDownloadException.Kind.HTTP, "HTTP ${resp.code}")
                }
            }
            if (restart) {
                if (restarted) throw PackDownloadException(PackDownloadException.Kind.HTTP, "bad Content-Range")
                restarted = true
                part.delete(); digest.reset(); have = 0
                continue
            }
            break // a short body is a NETWORK failure below; download() resumes it
        }
        if (have < file.bytes) throw PackDownloadException(PackDownloadException.Kind.NETWORK, "short body: $have of ${file.bytes}")
        if (hex(digest.digest()) != file.sha256) {
            part.delete()
            throw PackDownloadException(PackDownloadException.Kind.HASH_MISMATCH, "sha256 of ${file.url}")
        }
        onProgress(file.bytes, file.bytes)
    }

    private suspend fun stream(
        input: InputStream, part: File, append: Boolean, start: Long, limit: Long, digest: MessageDigest, onProgress: (Long, Long) -> Unit,
    ): Long {
        var have = start
        val ctx = currentCoroutineContext()
        input.use { inp ->
            val sink = try { open(part, append) } catch (e: IOException) { throw storage(e) }
            sink.use { out ->
                val buf = ByteArray(BUFFER)
                while (true) {
                    ctx.ensureActive()
                    val n = try { inp.read(buf) } catch (e: IOException) {
                        if (e is BlockedHostException) throw PackDownloadException(PackDownloadException.Kind.BLOCKED_HOST, e.message ?: "blocked")
                        throw PackDownloadException(PackDownloadException.Kind.NETWORK, e.message ?: "read")
                    }
                    if (n < 0) break
                    if (have + n > limit) {
                        out.close(); part.delete()
                        onProgress(have + n, limit)
                        throw PackDownloadException(PackDownloadException.Kind.TOO_LARGE, "body larger than $limit bytes")
                    }
                    try { out.write(buf, 0, n) } catch (e: IOException) { throw storage(e) }
                    digest.update(buf, 0, n)
                    have += n
                    onProgress(have, limit)
                }
            }
        }
        return have
    }

    private fun contentRangeOk(resp: Response, start: Long, total: Long): Boolean {
        val m = CONTENT_RANGE.matchEntire(resp.header("Content-Range")?.trim() ?: return false) ?: return false
        val (s, e, t) = m.destructured
        return s.toLong() == start && e.toLong() == total - 1 && (t == "*" || t.toLong() == total)
    }

    private fun hashPrefix(part: File, digest: MessageDigest): Long {
        var n = 0L
        part.inputStream().use { inp ->
            val buf = ByteArray(BUFFER)
            while (true) {
                val r = inp.read(buf)
                if (r < 0) break
                digest.update(buf, 0, r); n += r
            }
        }
        return n
    }

    private suspend fun <T> call(req: Request, block: suspend (Response) -> T): T {
        val c: Call = client.newCall(req)
        val ctx = currentCoroutineContext()
        val handle = ctx[kotlinx.coroutines.Job]?.invokeOnCompletion { c.cancel() }
        try {
            val resp = try {
                c.execute()
            } catch (e: BlockedHostException) {
                throw PackDownloadException(PackDownloadException.Kind.BLOCKED_HOST, e.message ?: "blocked")
            } catch (e: IOException) {
                ctx.ensureActive()
                throw PackDownloadException(PackDownloadException.Kind.NETWORK, e.message ?: "network")
            }
            return resp.use { block(it) }
        } finally {
            handle?.dispose()
        }
    }

    companion object {
        private const val BUFFER = 64 * 1024
        private const val RETRIES = 3
        private val CONTENT_RANGE = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""")

        internal fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

        /**
         * Copies [input] (the file as published: compressed when gzip) to [dest] through `dest.tmp`, checking the
         * published size and hash and, for gzip, the unpacked size and hash, then renames atomically. Nothing is
         * left at `dest` or `dest.tmp` when a check fails. Shared by the downloader and `.pnpack` import.
         */
        fun verifyAndUnpack(
            input: InputStream,
            file: PackFile,
            dest: File,
            open: (File, Boolean) -> java.io.OutputStream = { f, append -> FileOutputStream(f, append) },
        ) {
            dest.parentFile?.mkdirs()
            val tmp = File(dest.path + ".tmp")
            try {
                val outer = MessageDigest.getInstance("SHA-256")
                val counted = LimitedDigestInput(input, file.bytes, outer)
                val inner = MessageDigest.getInstance("SHA-256")
                var written = 0L
                val limit = file.installedBytes
                val src: InputStream = if (file.gzip) gunzip(counted) else counted
                val sink = try { open(tmp, false) } catch (e: IOException) { throw storage(e) }
                sink.use { out ->
                    val buf = ByteArray(BUFFER)
                    while (true) {
                        val n = try { src.read(buf) } catch (e: ZipException) {
                            throw PackDownloadException(PackDownloadException.Kind.HASH_MISMATCH, "bad gzip: ${e.message}")
                        }
                        if (n < 0) break
                        if (written + n > limit) throw PackDownloadException(PackDownloadException.Kind.TOO_LARGE, "unpacks to more than $limit bytes")
                        try { out.write(buf, 0, n) } catch (e: IOException) { throw storage(e) }
                        inner.update(buf, 0, n); written += n
                    }
                    try { (out as? FileOutputStream)?.fd?.sync() } catch (e: IOException) { throw storage(e) }
                }
                counted.drain()
                if (counted.count != file.bytes || hex(outer.digest()) != file.sha256) {
                    throw PackDownloadException(PackDownloadException.Kind.HASH_MISMATCH, "sha256 of ${file.url}")
                }
                if (written != limit || hex(inner.digest()) != file.installedSha256) {
                    throw PackDownloadException(PackDownloadException.Kind.HASH_MISMATCH, "unpacked sha256 of ${file.name}")
                }
                try { moveAtomic(tmp, dest) } catch (e: IOException) { throw storage(e) }
            } catch (e: Throwable) {
                tmp.delete()
                throw e
            }
        }

        private fun gunzip(input: InputStream): InputStream = try {
            GZIPInputStream(input, BUFFER)
        } catch (e: ZipException) {
            throw PackDownloadException(PackDownloadException.Kind.HASH_MISMATCH, "bad gzip: ${e.message}")
        }

        /** A failure to write on the phone (usually a full disk), not a download problem. */
        internal fun storage(e: IOException) = PackDownloadException(PackDownloadException.Kind.STORAGE, e.message ?: "write failed")

        internal fun moveAtomic(from: File, to: File) {
            to.parentFile?.mkdirs()
            try {
                Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }
}

/** Hashes and counts what is read, and refuses to read past [limit] bytes. */
private class LimitedDigestInput(private val inner: InputStream, private val limit: Long, private val digest: MessageDigest) : InputStream() {
    var count = 0L
        private set

    override fun read(): Int {
        val b = ByteArray(1)
        return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = inner.read(b, off, len)
        if (n < 0) return -1
        count += n
        if (count > limit) throw PackDownloadException(PackDownloadException.Kind.TOO_LARGE, "more than $limit bytes")
        digest.update(b, off, n)
        return n
    }

    /** Reads what is left after the gzip trailer, so the whole published file is hashed. */
    fun drain() {
        val buf = ByteArray(8192)
        while (read(buf, 0, buf.size) >= 0) Unit
    }
}
