package org.privatenav.core.net

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.privatenav.core.hub.HubClient
import org.privatenav.core.hub.SpeedItem
import java.net.InetAddress

/** Privacy rule 5: speed items, votes and reports must not be linkable through a shared connection or TLS session. */
class SubmitClientTest {
    private val server = MockWebServer()
    private val allow = HostAllowlist()
    private val shared = privateNavHttpClient(allow)
    private val submit = SubmitHttp(allow)

    @Before fun start() { server.start(); allow.set(setOf(server.hostName)) }
    @After fun stop() = server.close()

    private fun ok() = MockResponse.Builder().code(204).build()

    @Test fun twoSpeedPostsNeverShareAConnection() = runTest {
        repeat(3) { server.enqueue(ok()) }
        val hub = HubClient(shared, server.url("/").toString(), submit::newClient)
        hub.submitSpeed(SpeedItem("0000000000000001", 40.0))
        hub.submitSpeed(SpeedItem("0000000000000002", 41.0))
        hub.vote("r1", true)
        val a = server.takeRequest()
        val b = server.takeRequest()
        val c = server.takeRequest()
        assertEquals(setOf(0), setOf(a.exchangeIndex, b.exchangeIndex, c.exchangeIndex))
        assertEquals(3, setOf(a.connectionIndex, b.connectionIndex, c.connectionIndex).size)
        listOf(a, b, c).forEach {
            assertEquals("close", it.headers["Connection"])
            assertTrue(it.requestLine, it.requestLine.endsWith("HTTP/1.1"))
        }
    }

    @Test fun routeRequestAndSpeedPostDoNotShareAConnection() = runTest {
        repeat(3) { server.enqueue(MockResponse.Builder().body("[]").build()) }
        // A tile/route request on the shared client keeps its connection alive…
        shared.newCall(Request.Builder().url(server.url("/route")).build()).execute().close()
        HubClient(shared, server.url("/").toString(), submit::newClient).submitSpeed(SpeedItem("0000000000000001", 40.0))
        shared.newCall(Request.Builder().url(server.url("/route")).build()).execute().close()
        val route1 = server.takeRequest()
        val speed = server.takeRequest()
        val route2 = server.takeRequest()
        assertEquals(route1.connectionIndex, route2.connectionIndex)
        assertNotEquals(route1.connectionIndex, speed.connectionIndex)
        assertEquals(0, speed.exchangeIndex)
    }

    /**
     * Each client gets its own TLS context, so no session can be resumed across submissions. The session cache
     * is not disabled (JSSE reads 0 as unlimited); it is set to the minimum, size 1. This checks the structure
     * only; it does not run a TLS handshake.
     */
    @Test fun everyClientHasItsOwnTlsContextWithMinimalSessionCache() {
        val one = submit.newClient()
        val two = submit.newClient()
        assertNotSame(one.sslSocketFactory, two.sslSocketFactory)
        assertNotSame(one.connectionPool, two.connectionPool)
        assertEquals(listOf(okhttp3.Protocol.HTTP_1_1), one.protocols)
        assertEquals(1, submit.lastSessionCacheSize)
    }

    @Test fun keepsTheHostGuard() {
        allow.set(emptySet())
        assertThrows(BlockedHostException::class.java) {
            submit.newClient().newCall(Request.Builder().url(server.url("/v1/speeds")).build()).execute()
        }
        assertEquals(0, server.requestCount)
    }
}

/** Ruling 6: the DNS guard on its own refuses unlisted hosts, before any lookup. */
class DnsGuardTest {
    @Test fun dnsRefusesUnlistedHostAndNeverLooksItUp() {
        val looked = mutableListOf<String>()
        val counting = Dns { h -> looked += h; listOf(InetAddress.getLoopbackAddress()) }
        val allow = HostAllowlist.single("nav.example.org")
        val dns = guardedDns(allow, counting)
        assertThrows(BlockedHostException::class.java) { dns.lookup("tracker.example.com") }
        assertTrue(looked.isEmpty())
        dns.lookup("nav.example.org")
        assertEquals(listOf("nav.example.org"), looked)
    }

    @Test fun clientUsesTheGuardedDns() {
        val allow = HostAllowlist.single("nav.example.org")
        val client = privateNavHttpClient(allow)
        assertThrows(BlockedHostException::class.java) { client.dns.lookup("other.example.org") }
    }
}
