package org.privatenav.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.app.packs.PackChecks
import org.privatenav.core.geo.LatLng
import org.privatenav.core.pack.CatalogSeen
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.pack.PackDb
import org.privatenav.core.pack.PackDbCheck
import org.privatenav.core.pack.PackInstaller
import org.privatenav.core.pack.PackStore
import org.privatenav.core.pack.SignatureVerifier
import org.privatenav.core.pack.TrustedKey
import org.privatenav.core.pack.importTar
import org.privatenav.core.search.LocalSearch
import java.io.File
import java.util.UUID

/**
 * On a device or emulator (spec §12 check 6, VERIFY-v2.md): the bundled SQLite's Android library loads from the APK,
 * has FTS5, passes the install check, and local search finds a row in the committed fixture pack. App unit tests use
 * the driver's JVM build under Robolectric, so only this test covers the Android library (and R8 in a release run).
 */
@RunWith(AndroidJUnit4::class)
class LocalSearchDeviceTest {
    private val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(app.cacheDir, "fixture-${UUID.randomUUID()}")

    @After fun cleanUp() {
        root.deleteRecursively()
    }

    private fun install(): InstalledPack = runBlocking {
        val k = testAssets.open("fixture-pack/test-key.json").use { Json.parseToJsonElement(it.readBytes().decodeToString()).jsonObject }
        val key = TrustedKey(k["key_id"]!!.jsonPrimitive.content, k["public_key"]!!.jsonPrimitive.content, k["label"]!!.jsonPrimitive.content)
        val seen = object : CatalogSeen {
            override fun get(url: String): String? = null
            override fun put(url: String, updated: String) {}
        }
        val installer = PackInstaller(
            PackStore(File(root, "packs")), { SignatureVerifier.withTrusted(listOf(key)) }, { error("imported, never downloaded") }, { Long.MAX_VALUE }, seen,
        )
        testAssets.open("fixture-pack/fixture.pnpack").use { installer.importTar(it) }
    }

    @Test fun fixtureDatabasesPassTheInstallCheck() {
        val pack = install()
        assertTrue(PackDbCheck.ok(pack.file("search"), "search"))
        assertTrue(PackDbCheck.ok(pack.file("data"), "data"))
        assertTrue(PackChecks.basic(pack))
    }

    @Test fun searchFindsAFixtureRow() {
        val pack = install()
        val errors = mutableListOf<Exception>()
        PackDb.open(pack.file("search")).use { db ->
            val s = LocalSearch({ listOf(db) }) { _, e -> errors += e }
            val started = System.nanoTime()
            val r = s.search("south ave", LatLng(33.75, -84.39))
            val ms = (System.nanoTime() - started) / 1_000_000
            // The pipeline's fixture pack (tools/make-fixture-pack.sh): the street and its two addresses come first.
            assertEquals(setOf("South Ave", "123 South Ave", "125 South Ave"), r.take(3).map { it.name }.toSet())
            assertEquals("Street, Fixtureville", r.first { it.name == "South Ave" }.detail)
            s.search("NEAR(\"south\" -ave*", null) // operators are plain words: results or nothing, never an error
            assertEquals(emptyList<Exception>(), errors)
            android.util.Log.i("PrivateNav", "fixture search took $ms ms")
        }
    }
}
