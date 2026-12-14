package org.privatenav.app.map

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.compose.style.BaseStyle

class MapStyleLoaderTest {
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
}
