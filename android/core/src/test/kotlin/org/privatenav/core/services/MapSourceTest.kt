package org.privatenav.core.services

import org.junit.Assert.assertEquals
import org.junit.Test
import org.privatenav.core.geo.LatLng
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.pack.PackRegistry
import org.privatenav.core.server.Server
import org.privatenav.core.server.ServerInfo
import org.privatenav.core.server.ServerJson
import org.privatenav.core.testing.FixturePacks
import java.io.File

class MapSourceTest {
    private val fx = FixturePacks()
    private fun installed(b: FixturePacks.Built) = InstalledPack(b.manifest.id, b.manifest.version, File("/x/${b.dir}"), b.manifest)
    private val georgia = installed(fx.pack())
    private val florida = installed(fx.pack(id = "florida", name = "Florida", bbox = listOf(-87.6, 24.5, -80.0, 30.1)))
    private val atlanta = LatLng(33.75, -84.39)
    private val miami = LatLng(25.76, -80.19)
    private val nyc = LatLng(40.7, -74.0)

    private val nyServer: Server = Server.from(
        "https://ny.example",
        ServerJson.decodeFromString(
            ServerInfo.serializer(),
            """{"name":"NY","version":"1","coverage":{"type":"Polygon","coordinates":[[[-75,40],[-73,40],[-73,41.5],[-75,41.5],[-75,40]]]},
               "services":{"routing":"https://ny.example/r","tiles":"https://ny.example/style.json","search":"https://ny.example/s"},
               "privacy":{"access_logs":false,"accounts":false}}""",
        ),
    )!!

    @Test fun packUnderCenterWins() {
        val r = PackRegistry(listOf(georgia, florida))
        assertEquals(MapSource.Local(florida), chooseMap(r, miami, lastPackId = "georgia", serving = nyServer))
        assertEquals(MapSource.Local(georgia), chooseMap(r, atlanta, lastPackId = "florida", serving = null))
    }

    @Test fun lastPackWhenCenterOutside() {
        val r = PackRegistry(listOf(georgia, florida))
        assertEquals(MapSource.Local(florida), chooseMap(r, LatLng(10.0, 10.0), lastPackId = "florida", serving = null))
        assertEquals(MapSource.Local(georgia), chooseMap(r, null, lastPackId = "georgia", serving = null))
        // No last pack: the newest one.
        assertEquals(MapSource.Local(georgia), chooseMap(PackRegistry(listOf(georgia)), null, lastPackId = null, serving = null))
    }

    @Test fun serverStyleNeverWhileAPackIsInstalled() {
        // Spec §7.3: with any pack installed the map is a pack, even where a server covers the camera center.
        val r = PackRegistry(listOf(georgia, florida))
        assertEquals(MapSource.Local(georgia), chooseMap(r, nyc, lastPackId = "georgia", serving = nyServer))
        assertEquals(MapSource.Local(florida), chooseMap(r, miami, lastPackId = "georgia", serving = nyServer))
    }

    @Test fun serverStyleOnlyWithoutPacks() {
        assertEquals(MapSource.Remote("https://ny.example/style.json"), chooseMap(PackRegistry.EMPTY, atlanta, null, nyServer))
        assertEquals(MapSource.Remote("https://ny.example/style.json"), chooseMap(PackRegistry.EMPTY, null, null, nyServer))
    }

    @Test fun noneWithNothing() {
        assertEquals(MapSource.None, chooseMap(PackRegistry.EMPTY, atlanta, null, null))
        assertEquals(MapSource.None, chooseMap(PackRegistry.EMPTY, null, "georgia", null))
    }
}
