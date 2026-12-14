package org.privatenav.app.map

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.maplibre.compose.style.BaseStyle
import org.privatenav.core.pack.PackStore
import org.privatenav.core.services.MapSource
import org.privatenav.core.testing.FixturePacks
import org.privatenav.core.testing.TarWriter
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class MapStyleLoaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val server = MockWebServer().also { it.start() }

    @After fun stop() = server.close()

    @Test fun fetchesOnceAndRecolorsAtNight() = runTest {
        server.enqueue(
            MockResponse.Builder().body(
                """{"version":8,"sources":{},"layers":[{"id":"water","type":"fill","source-layer":"water","paint":{"fill-color":"#AFD0E6"}}]}""",
            ).build(),
        )
        val loader = MapStyleLoader(OkHttpClient())
        val url = server.url("/style.json").toString()
        val day = loader.load(url, dark = false) as BaseStyle.Json
        val night = loader.load(url, dark = true) as BaseStyle.Json
        assertTrue(day.json.contains("#AFD0E6"))
        assertTrue(night.json.contains("#10263A"))
        assertEquals(1, server.requestCount)
    }

    /** A committed fixture pack in a temp store (files written straight into staging). */
    private fun installed(fx: FixturePacks, b: FixturePacks.Built = fx.pack()): org.privatenav.core.pack.InstalledPack {
        val store = PackStore(File(tmp.root, "packs"))
        val staging = store.staging(b.manifest.id, b.manifest.version)
        for (f in b.manifest.phoneFiles) {
            val raw = b.assets[f.url]!!
            File(staging, f.name).apply { parentFile.mkdirs() }.writeBytes(if (f.gzip) java.util.zip.GZIPInputStream(raw.inputStream()).readBytes() else raw)
        }
        return store.commit(b.manifest.id, b.manifest.version, b.manifestBytes, b.sigBytes)
    }

    @Test fun loadsLocalStyleWithFilePathsAndNightColors() = runTest {
        val fx = FixturePacks()
        val pack = installed(fx)
        val loader = MapStyleLoader(OkHttpClient())
        val day = loader.loadLocal(pack, dark = false) as BaseStyle.Json
        val night = loader.loadLocal(pack, dark = true) as BaseStyle.Json
        assertTrue(day.json.contains("pmtiles://file://${pack.dir.absolutePath}/tiles.pmtiles"))
        assertTrue(day.json.contains("#E7ECE5"))
        assertTrue(night.json.contains(org.privatenav.core.theme.NightStyle.LAND))
        assertEquals(0, server.requestCount)
    }

    @Test fun localStyleWithWebUrlIsRefused() = runTest {
        val fx = FixturePacks()
        val bad = fx.styleTar(fx.styleJson.replace("pmtiles://{tiles}", "https://tiles.example/t.json"))
        val pack = installed(fx, fx.pack(style = bad))
        try {
            MapStyleLoader(OkHttpClient()).loadLocal(pack, dark = false)
            org.junit.Assert.fail()
        } catch (_: java.io.IOException) {
        }
    }

    @Test fun outsideLabelNamesPack() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val pack = installed(FixturePacks())
        assertEquals("Outside your Georgia map", MapStyleLoader.outsideLabel(context, MapSource.Local(pack), "Atlanta Nav"))
        assertEquals("Outside Atlanta Nav's area", MapStyleLoader.outsideLabel(context, MapSource.Remote("https://x"), "Atlanta Nav"))
        assertEquals(null, MapStyleLoader.outsideLabel(context, MapSource.None, null))
    }
}
