package org.privatenav.core.net

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Request
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class HttpClientsTest {
    private val server = MockWebServer()
    private val allow = HostAllowlist()
    private val client = privateNavHttpClient(allow)

    @Before fun start() = server.start()
    @After fun stop() = server.close()

    private fun call(path: String): Response = client.newCall(Request.Builder().url(server.url(path)).build()).execute().also { it.close() }
    private fun ok(body: String) = MockResponse.Builder().body(body).build()

    @Test fun allowsListedHost() {
        allow.set(setOf(server.hostName)); server.enqueue(ok("")); assertEquals(200, call("/").code)
    }

    @Test fun blocksUnlistedHost() {
        allow.set(emptySet())
        assertThrows(BlockedHostException::class.java) { call("/") }
        assertEquals(0, server.requestCount)
    }

    @Test fun blocksRedirectToOtherHost() {
        allow.set(setOf(server.hostName))
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://other.invalid/x").build())
        assertThrows(BlockedHostException::class.java) { call("/") }
    }

    @Test fun sendsFixedUserAgentAndNoCookies() {
        allow.set(setOf(server.hostName))
        server.enqueue(MockResponse.Builder().addHeader("Set-Cookie", "a=b").build()); call("/")
        server.enqueue(ok("")); call("/")
        server.takeRequest()
        val second = server.takeRequest()
        assertEquals("PrivateNav", second.headers["User-Agent"])
        assertNull(second.headers["Cookie"])
    }

    @Test fun allowlistUpdatesTakeEffect() {
        allow.set(emptySet())
        assertThrows(BlockedHostException::class.java) { call("/") }
        allow.set(setOf(server.hostName)); server.enqueue(ok(""))
        assertEquals(200, call("/").code)
    }

    @Test fun caseInsensitive() {
        allow.set(setOf("NAV.Example.org"))
        assertEquals(true, allow.allows("nav.example.ORG"))
        assertEquals(false, allow.allows("example.org"))
    }
}
