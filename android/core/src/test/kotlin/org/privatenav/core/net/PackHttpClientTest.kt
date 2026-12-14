package org.privatenav.core.net

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.privatenav.core.pack.PackSource

class PackHttpClientTest {
    private val server = MockWebServer().also { it.start() }
    private val other = MockWebServer().also { it.start() }

    @After fun stop() { server.close(); other.close() }

    private fun source() = PackSource.custom(server.url("/catalog.json").toString().replace("localhost", "127.0.0.1"), allowCleartextLocal = true)!!

    private fun url(path: String) = server.url(path).newBuilder().host("127.0.0.1").build()

    @Test fun redirectToOtherHostIsBlocked() {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://localhost:${other.port}/x").build())
        val client = packHttpClient(source())
        assertThrows(BlockedHostException::class.java) { client.newCall(Request.Builder().url(url("/a")).build()).execute().close() }
        assertEquals(0, other.requestCount)
    }

    @Test fun sendsNoCookiesNoConditionalHeadersFixedUserAgent() {
        server.enqueue(MockResponse.Builder().body("x").build())
        packHttpClient(source()).newCall(
            Request.Builder().url(url("/f")).header("Cookie", "a=b").header("If-None-Match", "\"e\"")
                .header("If-Modified-Since", "Mon, 01 Jan 2024 00:00:00 GMT").header("If-Range", "\"e\"")
                .header("User-Agent", "Other/1 install-42").build(),
        ).execute().close()
        val r = server.takeRequest()
        assertEquals("PrivateNav", r.headers["User-Agent"])
        assertNull(r.headers["Cookie"])
        assertNull(r.headers["If-None-Match"])
        assertNull(r.headers["If-Modified-Since"])
        assertNull(r.headers["If-Range"])
        assertEquals("/f", r.url.encodedPath)
    }

    @Test fun rangeHeaderIsKept() {
        server.enqueue(MockResponse.Builder().code(206).body("x").build())
        packHttpClient(source()).newCall(Request.Builder().url(url("/f")).header("Range", "bytes=10-").build()).execute().close()
        assertEquals("bytes=10-", server.takeRequest().headers["Range"])
    }

    @Test fun plainHttpRefusedForHttpsSource() {
        val gh = packHttpClient(PackSource.GITHUB)
        assertThrows(BlockedHostException::class.java) { gh.newCall(Request.Builder().url(url("/f")).build()).execute().close() }
        assertEquals(0, server.requestCount)
    }
}
