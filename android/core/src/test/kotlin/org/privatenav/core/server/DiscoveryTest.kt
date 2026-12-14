package org.privatenav.core.server

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.privatenav.core.testing.ok
import org.privatenav.core.testing.res

class DiscoveryTest {
    private val server = MockWebServer()
    private val d = Discovery(OkHttpClient(), allowCleartextLocal = true)
    private lateinit var url: String

    @Before fun start() { server.start(); url = server.url("/").toString() }
    @After fun stop() = server.close()

    /** The fixture with its services on the test server's own host. */
    private fun info() = res("info.json").replace("https://nav.example.org", url.trimEnd('/'))

    @Test fun normalizesAddress() {
        val strict = Discovery(OkHttpClient())
        assertEquals("https://nav.example.org", strict.normalize("nav.example.org/"))
        assertEquals("https://nav.example.org:8443", strict.normalize(" https://nav.example.org:8443 "))
        assertNull(strict.normalize("http://nav.example.org"))
        assertNull(strict.normalize("not a host"))
        assertNull(strict.normalize("nav.example.org/some/path"))
        assertNull(strict.normalize("ftp://nav.example.org"))
    }

    @Test fun foundServer() = runTest {
        server.enqueue(ok(info()))
        val r = d.check(url) as CheckResult.Found
        assertEquals(setOf(server.hostName), r.server.hosts)
        assertEquals("/.well-known/private-nav", server.takeRequest().url.encodedPath)
    }

    @Test fun unreachable() = runTest {
        server.close()
        assertEquals(CheckResult.Unreachable, d.check(url))
    }

    @Test fun htmlIsNotPrivateNav() = runTest {
        server.enqueue(ok("<html>"))
        assertEquals(CheckResult.NotPrivateNav, d.check(url))
    }

    @Test fun rejectsInfoWithoutServices() = runTest {
        server.enqueue(ok("""{"name":"x","version":"1","coverage":{"type":"Polygon","coordinates":[]},"privacy":{"access_logs":false,"accounts":false}}"""))
        assertEquals(CheckResult.NotPrivateNav, d.check(url))
    }

    @Test fun rejectsBadCoverage() = runTest {
        server.enqueue(ok(info().replace("\"Polygon\"", "\"Point\"")))
        assertEquals(CheckResult.NotPrivateNav, d.check(url))
    }

    @Test fun rejectsCleartextServiceUrl() = runTest {
        server.enqueue(ok(res("info.json").replace("https://nav.example.org/routing", "http://evil.example")))
        assertEquals(CheckResult.NotPrivateNav, d.check(url))
    }

    @Test fun rejectsServiceOnAnotherHost() = runTest {
        // A server may not send the phone to a CDN or a public geocoder: only its own host is contacted.
        listOf("tiles/style.json" to "https://cdn.example.net/style.json", "search" to "https://photon.example.com/api").forEach { (path, other) ->
            server.enqueue(ok(info().replace(url.trimEnd('/') + "/" + path, other)))
            assertEquals(other, CheckResult.NotPrivateNav, d.check(url))
        }
    }

    @Test fun rejectsServiceOnASubdomain() = runTest {
        server.enqueue(ok(info().replace(url.trimEnd('/') + "/segments", "https://segments.localhost/segments")))
        assertEquals(CheckResult.NotPrivateNav, d.check(url))
    }

    @Test fun rejectsPlacesOnAnotherHost() = runTest {
        server.enqueue(ok(info().replace(url.trimEnd('/') + "/places", "https://pois.example.net/places")))
        assertEquals(CheckResult.NotPrivateNav, d.check(url))
    }

    private fun hubOnly(packs: String) = """{"name":"Tiny hub","version":"0.5.0",
        "coverage":{"type":"Polygon","coordinates":[[[-74.02,40.70],[-73.97,40.70],[-73.97,40.74],[-74.02,40.74],[-74.02,40.70]]]},
        "services":{"packs":"$packs"},"privacy":{"access_logs":false,"accounts":false},"features":{"speeds":true,"reports":true}}"""

    @Test fun hubOnlyIsFound() = runTest {
        server.enqueue(ok(hubOnly(url.trimEnd('/') + "/packs/catalog.json")))
        val r = d.check(url) as CheckResult.Found
        assertFalse(r.server.isFull)
    }

    @Test fun packsOnOtherHostRefused() = runTest {
        server.enqueue(ok(hubOnly("https://github.com/o/r/releases/download/packs/catalog.json")))
        assertEquals(CheckResult.NotPrivateNav, d.check(url))
        server.enqueue(ok(info().replace("\"places\":", "\"packs\": \"https://packs.example.net/catalog.json\", \"places\":")))
        assertEquals(CheckResult.NotPrivateNav, d.check(url))
    }

    @Test fun logsOnIsStillFound() = runTest {
        server.enqueue(ok(info().replace("\"access_logs\": false", "\"access_logs\": true")))
        val r = d.check(url) as CheckResult.Found
        assertFalse(r.server.logsOff)
    }

    @Test fun invalidAddress() = runTest { assertEquals(CheckResult.InvalidAddress, d.check("not a host")) }

    @Test fun oversizedBodyRejected() = runTest {
        server.enqueue(ok(" ".repeat(1_100_000) + info()))
        assertEquals(CheckResult.NotPrivateNav, d.check(url))
    }
}
