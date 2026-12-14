package org.privatenav.core.search

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.privatenav.core.geo.LatLng
import org.privatenav.core.testing.code
import org.privatenav.core.testing.ok
import org.privatenav.core.testing.res
import java.io.IOException

class PhotonClientTest {
    private val server = MockWebServer().also { it.start() }
    private val client = PhotonClient(OkHttpClient(), server.url("/search").toString())

    @After fun stop() = server.close()

    @Test fun sendsOnlyTheWords() = runTest {
        server.enqueue(ok(res("photon.json")))
        client.search("piedmont park")
        val u = server.takeRequest().url
        assertEquals("/search/api", u.encodedPath)
        assertEquals(setOf("q", "limit", "lang"), u.queryParameterNames)
        assertEquals("piedmont park", u.queryParameter("q"))
        assertEquals("10", u.queryParameter("limit"))
        assertEquals("en", u.queryParameter("lang"))
    }

    @Test fun parsesFeatures() = runTest {
        server.enqueue(ok(res("photon.json")))
        val r = client.search("x")
        assertEquals("Piedmont Park", r[0].name)
        assertEquals("Atlanta, Georgia", r[0].detail)
        assertEquals(LatLng(33.7851, -84.3733), r[0].at)
        assertEquals("100 Peachtree Street NE", r[1].name)
        assertEquals("Alabama", r[2].detail)
        assertEquals(3, r.size)
    }

    @Test fun blankQueryNoRequest() = runTest {
        assertTrue(client.search("  ").isEmpty())
        assertEquals(0, server.requestCount)
    }

    @Test(expected = IOException::class) fun serverErrorThrows() = runTest {
        server.enqueue(code(502))
        client.search("x")
    }

    @Test(expected = IOException::class) fun badBodyThrows() = runTest {
        server.enqueue(ok("[1,2]"))
        client.search("x")
    }
}
