package org.privatenav.app.routing

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.testing.awaitTrue
import org.privatenav.app.testing.testGraph
import org.privatenav.core.pack.PackInstallException
import org.privatenav.core.pack.importTar
import org.privatenav.core.testing.FixturePacks
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * The Valhalla inside valhalla-mobile must read the tiles the pipeline builds (same major.minor). If either pin moves,
 * this fails until [EngineVersions] is checked again (see docs/decisions/owner-proxy-log.md for how it was found).
 */
@RunWith(RobolectricTestRunner::class)
class EngineVersionTest {
    private fun majorMinor(v: String) = v.split('.').take(2).joinToString(".")

    @Test fun theRecordedEngineVersionIsTheOneTheAppBundles() {
        val catalog = File("../gradle/libs.versions.toml").readText()
        val mobile = Regex("""(?m)^valhallaMobile\s*=\s*"([^"]+)"""").find(catalog)!!.groupValues[1]
        assertEquals("bump EngineVersions after checking the new valhalla-mobile's Valhalla", EngineVersions.VALHALLA_MOBILE, mobile)
    }

    @Test fun thePipelineBuildsTilesForThisEngine() {
        val pyproject = File("../../bundle/builder/pyproject.toml").readText()
        val pinned = Regex("""pyvalhalla==([0-9.]+)""").find(pyproject)!!.groupValues[1]
        assertEquals(majorMinor(EngineVersions.VALHALLA), majorMinor(pinned))
    }

    @Test fun theInstallerRefusesTilesFromAnotherValhalla() = runBlocking {
        val graph = testGraph()
        val fx = FixturePacks()
        graph.settingsStore.update { it.copy(trustedKeys = listOf(fx.trustedKey)) }
        awaitTrue { graph.settings.value.trustedKeys.isNotEmpty() }
        try {
            graph.packManager.installer.importTar(fx.pnpack(fx.pack(valhallaVersion = "3.8.1")).inputStream()) {}
            fail()
        } catch (e: PackInstallException) {
            assertEquals(PackInstallException.Reason.INCOMPATIBLE, e.reason)
        }
        assertEquals("georgia", graph.packManager.installer.importTar(fx.pnpack(fx.pack(valhallaVersion = "3.9.3")).inputStream()) {}.id)
    }
}
