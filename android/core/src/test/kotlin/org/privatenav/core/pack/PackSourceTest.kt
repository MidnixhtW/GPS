package org.privatenav.core.pack

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.privatenav.core.server.Privacy
import org.privatenav.core.server.Server
import org.privatenav.core.server.ServerInfo
import org.privatenav.core.server.Services

class PackSourceTest {
    private val gh = PackSource.GITHUB

    @Test fun githubDefaults() {
        assertEquals("https://github.com/MidnixhtW/GPS/releases/download/packs/catalog.json", gh.catalogUrl.toString())
        assertEquals(setOf("github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com"), gh.hosts)
        assertEquals("GitHub", gh.label)
        assertEquals(PackSource.Kind.GITHUB, gh.kind)
    }

    @Test fun githubResolvesManifestRelativeToCatalog() {
        assertEquals(
            "https://github.com/MidnixhtW/GPS/releases/download/pack-georgia-2027-01-02/manifest.json",
            gh.resolve(gh.catalogUrl, "../pack-georgia-2027-01-02/manifest.json").toString(),
        )
        val manifest = "https://github.com/MidnixhtW/GPS/releases/download/pack-georgia-2027-01-02/manifest.json".toHttpUrl()
        assertEquals(
            "https://github.com/MidnixhtW/GPS/releases/download/pack-georgia-2027-01-02/georgia-tiles.pmtiles",
            gh.resolve(manifest, "georgia-tiles.pmtiles").toString(),
        )
    }

    @Test fun resolveRefusesOtherHost() {
        assertNull(gh.resolve(gh.catalogUrl, "https://evil.example/manifest.json"))
        assertNull(gh.resolve(gh.catalogUrl, "//evil.example/manifest.json"))
    }

    @Test fun resolveRefusesHttp() {
        assertNull(gh.resolve(gh.catalogUrl, "http://github.com/x/manifest.json"))
    }

    @Test fun resolveRefusesQueryAndFragment() {
        assertNull(gh.resolve(gh.catalogUrl, "../p/manifest.json?id=123"))
        assertNull(gh.resolve(gh.catalogUrl, "../p/manifest.json#x"))
    }

    @Test fun customAllowsOnlyItsHost() {
        val c = PackSource.custom("https://maps.example.org/packs/catalog.json")!!
        assertEquals(setOf("maps.example.org"), c.hosts)
        assertEquals(PackSource.Kind.CUSTOM, c.kind)
        assertEquals("maps.example.org", c.label)
        assertNotNull(c.resolve(c.catalogUrl, "georgia/manifest.json"))
        assertNull(c.resolve(c.catalogUrl, "https://github.com/x"))
        assertNull(PackSource.custom("http://maps.example.org/catalog.json"))
        assertNull(PackSource.custom("not a url"))
        assertNull(PackSource.custom("https://user:pw@maps.example.org/catalog.json"))
        assertNotNull(PackSource.custom("http://127.0.0.1:8080/catalog.json", allowCleartextLocal = true))
        assertNull(PackSource.custom("http://maps.example.org/catalog.json", allowCleartextLocal = true))
    }

    private fun hub(packs: String?): Server {
        val cov = Json.parseToJsonElement("""{"type":"Polygon","coordinates":[[[0,0],[1,0],[1,1],[0,1],[0,0]]]}""").jsonObject
        val info = ServerInfo("Hub", "2", cov, Services("https://hub.example/r", "https://hub.example/t", "https://hub.example/s", packs = packs), Privacy(false, false))
        return Server.from("https://hub.example", info)!!
    }

    @Test fun hubMirrorMustBeOnHubHost() {
        val ok = PackSource.hubMirror(hub("https://hub.example/packs/catalog.json"))!!
        assertEquals(setOf("hub.example"), ok.hosts)
        assertEquals(PackSource.Kind.HUB, ok.kind)
        assertEquals("Hub", ok.label)
        assertNull(PackSource.hubMirror(hub("https://cdn.example/packs/catalog.json")))
        assertNull(PackSource.hubMirror(hub("http://hub.example/packs/catalog.json")))
        assertNull(PackSource.hubMirror(hub(null)))
    }
}
