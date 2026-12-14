package org.privatenav.core.pack

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.privatenav.core.net.packHttpClient
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import kotlin.random.Random

class PackDownloaderTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer().also { it.start() }

    @After fun stop() = server.close()

    private val source by lazy { PackSource.custom(url("/catalog.json").toString(), allowCleartextLocal = true)!! }
    private val partial by lazy { tmp.newFolder("partial") }
    private val downloader by lazy { PackDownloader(packHttpClient(source), partial) }
    private val dest by lazy { File(tmp.newFolder("out"), "valhalla/tiles.tar") }

    private fun url(path: String): HttpUrl = server.url(path).newBuilder().host("127.0.0.1").build()

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun gzip(b: ByteArray): ByteArray = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray()

    private fun plainFile(data: ByteArray, bytes: Long = data.size.toLong(), hash: String = sha(data)) =
        PackFile("tiles", "valhalla/tiles.tar", "t.pmtiles", bytes, hash)

    private fun gzFile(raw: ByteArray, gz: ByteArray, unpacked: Long = raw.size.toLong(), unpackedSha: String = sha(raw)) =
        PackFile("routing", "valhalla/tiles.tar", "t.tar.gz", gz.size.toLong(), sha(gz), "gzip", unpacked, unpackedSha)

    private fun body(b: ByteArray) = MockResponse.Builder().body(Buffer().write(b)).build()

    private fun expect(kind: PackDownloadException.Kind, block: suspend () -> Unit) = runBlocking {
        try {
            block(); fail("expected $kind")
        } catch (e: PackDownloadException) {
            assertEquals(kind, e.kind)
        }
    }

    private val data = Random(7).nextBytes(200_000)

    @Test fun downloadsAndVerifiesPlain() = runBlocking {
        server.enqueue(body(data))
        var last = 0L
        downloader.download(url("/t.pmtiles"), plainFile(data), dest) { done, total -> last = done; assertEquals(data.size.toLong(), total) }
        assertArrayEquals(data, dest.readBytes())
        assertEquals(data.size.toLong(), last)
        assertEquals(0, partial.listFiles()!!.size)
    }

    @Test fun downloadsGzipAndVerifiesUnpacked() = runBlocking {
        val gz = gzip(data)
        server.enqueue(body(gz))
        downloader.download(url("/t.tar.gz"), gzFile(data, gz), dest)
        assertArrayEquals(data, dest.readBytes())
        assertEquals(0, partial.listFiles()!!.size)
        assertFalse(File(dest.path + ".tmp").exists())
    }

    @Test fun resumesAfterTruncation() = runBlocking {
        val cut = data.size * 40 / 100
        server.enqueue(body(data.copyOfRange(0, cut)))
        server.enqueue(MockResponse.Builder().code(206).addHeader("Content-Range", "bytes $cut-${data.size - 1}/${data.size}")
            .body(Buffer().write(data.copyOfRange(cut, data.size))).build())
        downloader.download(url("/t.pmtiles"), plainFile(data), dest)
        assertArrayEquals(data, dest.readBytes())
        server.takeRequest()
        assertEquals("bytes=$cut-", server.takeRequest().headers["Range"])
    }

    @Test fun rangeIgnoredRestartsFromZero() = runBlocking {
        val cut = 50_000
        server.enqueue(body(data.copyOfRange(0, cut)))
        server.enqueue(body(data)) // 200 to a Range request: the whole file again
        downloader.download(url("/t.pmtiles"), plainFile(data), dest)
        assertArrayEquals(data, dest.readBytes())
        assertEquals(data.size.toLong(), dest.length())
    }

    @Test fun contentRangeMismatchRestarts() = runBlocking {
        val cut = 50_000
        server.enqueue(body(data.copyOfRange(0, cut)))
        server.enqueue(MockResponse.Builder().code(206).addHeader("Content-Range", "bytes 10-${data.size - 1}/${data.size}")
            .body(Buffer().write(data.copyOfRange(10, data.size))).build())
        server.enqueue(body(data))
        downloader.download(url("/t.pmtiles"), plainFile(data), dest)
        assertArrayEquals(data, dest.readBytes())
        assertEquals(3, server.requestCount)
        server.takeRequest(); server.takeRequest()
        assertNull(server.takeRequest().headers["Range"])
    }

    @Test fun corruptPartialPrefixRestartsFromZeroOnce() = runBlocking {
        val cut = 50_000
        // A torn write left garbage in the .part: the resumed file fails its hash, so it is fetched again from zero.
        File(partial, "${sha(data)}.part").writeBytes(Random(99).nextBytes(cut))
        server.enqueue(MockResponse.Builder().code(206).addHeader("Content-Range", "bytes $cut-${data.size - 1}/${data.size}")
            .body(Buffer().write(data.copyOfRange(cut, data.size))).build())
        server.enqueue(body(data))
        downloader.download(url("/t.pmtiles"), plainFile(data), dest)
        assertArrayEquals(data, dest.readBytes())
        server.takeRequest()
        assertNull(server.takeRequest().headers["Range"])
    }

    @Test fun droppedMidBodyResumes() = runBlocking {
        // The connection dies in the middle of the body (airplane mode): the read fails, and the next request resumes.
        val ranges = mutableListOf<String?>()
        server.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse {
                val range = request.headers["Range"]
                ranges += range
                if (range == null) {
                    return MockResponse.Builder().body(Buffer().write(data)).throttleBody(16 * 1024, 5, TimeUnit.MILLISECONDS)
                        .onResponseBody(mockwebserver3.SocketEffect.ShutdownConnection).build()
                }
                val from = range.removePrefix("bytes=").removeSuffix("-").toInt()
                return MockResponse.Builder().code(206).addHeader("Content-Range", "bytes $from-${data.size - 1}/${data.size}")
                    .body(Buffer().write(data.copyOfRange(from, data.size))).build()
            }
        }
        downloader.download(url("/t.pmtiles"), plainFile(data), dest)
        assertArrayEquals(data, dest.readBytes())
        assertNull(ranges.first())
        assertTrue("resumed with a Range: $ranges", ranges.drop(1).any { it != null && it != "bytes=0-" })
    }

    @Test fun diskFullWhileWritingIsStorageAndFreesThePart() {
        var written = 0L
        val full = PackDownloader(packHttpClient(source), partial) { f, append ->
            object : java.io.FileOutputStream(f, append) {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    written += len
                    if (written > 100_000) throw java.io.IOException("No space left on device")
                    super.write(b, off, len)
                }
            }
        }
        server.enqueue(body(data))
        expect(PackDownloadException.Kind.STORAGE) { full.download(url("/t.pmtiles"), plainFile(data), dest) }
        assertEquals(0, partial.listFiles()!!.size)
        assertFalse(dest.exists())
        // The same during gunzip: the .part (complete) and dest.tmp are gone too.
        written = Long.MIN_VALUE / 2
        val gz = gzip(data)
        server.enqueue(body(gz))
        val unpack = PackDownloader(packHttpClient(source), partial) { f, append ->
            if (f.name.endsWith(".tmp")) object : java.io.FileOutputStream(f, append) {
                override fun write(b: ByteArray, off: Int, len: Int) = throw java.io.IOException("No space left on device")
            } else java.io.FileOutputStream(f, append)
        }
        expect(PackDownloadException.Kind.STORAGE) { unpack.download(url("/t.tar.gz"), gzFile(data, gz), dest) }
        assertEquals(0, partial.listFiles()!!.size)
        assertFalse(File(dest.path + ".tmp").exists())
    }

    @Test fun compressedHashMismatchDeletesPartial() {
        val gz = gzip(data)
        server.enqueue(body(gz))
        val bad = gzFile(data, gz).copy(sha256 = "0".repeat(64))
        expect(PackDownloadException.Kind.HASH_MISMATCH) { downloader.download(url("/t.tar.gz"), bad, dest) }
        assertEquals(0, partial.listFiles()!!.size)
        assertFalse(dest.exists())
    }

    @Test fun unpackedHashMismatchLeavesNoDest() {
        val gz = gzip(data)
        server.enqueue(body(gz))
        expect(PackDownloadException.Kind.HASH_MISMATCH) { downloader.download(url("/t.tar.gz"), gzFile(data, gz, unpackedSha = "1".repeat(64)), dest) }
        assertFalse(dest.exists())
        assertFalse(File(dest.path + ".tmp").exists())
    }

    @Test fun bodyLargerThanManifestStopsEarly() {
        val big = Random(1).nextBytes(1_000_000)
        server.enqueue(body(big))
        var maxDone = 0L
        expect(PackDownloadException.Kind.TOO_LARGE) {
            downloader.download(url("/t.pmtiles"), plainFile(big, bytes = 1000), dest) { d, _ -> maxDone = maxOf(maxDone, d) }
        }
        assertTrue("read $maxDone", maxDone <= 1000 + 64 * 1024)
        assertEquals(0, partial.listFiles()!!.size)
        assertFalse(dest.exists())
    }

    @Test fun gzipBombStopsAtUnpackedBytes() {
        val raw = ByteArray(5_000_000)
        val gz = gzip(raw)
        server.enqueue(body(gz))
        expect(PackDownloadException.Kind.TOO_LARGE) { downloader.download(url("/t.tar.gz"), gzFile(raw, gz, unpacked = 1000), dest) }
        assertFalse(dest.exists())
        assertFalse(File(dest.path + ".tmp").exists())
    }

    @Test fun fetchSmallRefusesOverLimit() {
        server.enqueue(body(ByteArray(2000)))
        expect(PackDownloadException.Kind.TOO_LARGE) { downloader.fetchSmall(url("/catalog.json"), maxBytes = 1000) }
        server.enqueue(body("ok".encodeToByteArray()))
        runBlocking { assertEquals("ok", downloader.fetchSmall(url("/catalog.json")).decodeToString()) }
        server.enqueue(MockResponse.Builder().code(404).build())
        expect(PackDownloadException.Kind.HTTP) { downloader.fetchSmall(url("/catalog.json")) }
    }

    @Test fun blockedHostIsReported() {
        val other = PackDownloader(packHttpClient(PackSource.GITHUB), partial)
        expect(PackDownloadException.Kind.BLOCKED_HOST) { other.fetchSmall(url("/catalog.json")) }
    }

    @Test fun cancellationKeepsPartialForResume() = runBlocking {
        server.enqueue(MockResponse.Builder().body(Buffer().write(data)).throttleBody(8_192, 50, TimeUnit.MILLISECONDS).build())
        var seen = 0L
        val job = async(Dispatchers.Default) { downloader.download(url("/t.pmtiles"), plainFile(data), dest) { d, _ -> seen = d } }
        withTimeout(10_000) { while (seen < 16_000) delay(10) }
        job.cancelAndJoin()
        val part = partial.listFiles()!!.single()
        assertTrue(part.length() in 1 until data.size)
        assertFalse(dest.exists())
        // And the next call resumes from it.
        val have = part.length()
        server.enqueue(MockResponse.Builder().code(206).addHeader("Content-Range", "bytes $have-${data.size - 1}/${data.size}")
            .body(Buffer().write(data.copyOfRange(have.toInt(), data.size))).build())
        downloader.download(url("/t.pmtiles"), plainFile(data), dest)
        assertArrayEquals(data, dest.readBytes())
    }
}
