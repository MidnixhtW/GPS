package org.privatenav.core.pack

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.privatenav.core.net.packHttpClient
import org.privatenav.core.testing.FixturePacks
import java.io.File

class PackInstallerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val web = MockWebServer().also { it.start() }
    private val server = FixturePacks.Server(web)
    private val fx = FixturePacks()

    @After fun stop() = web.close()

    private val source by lazy { PackSource.custom(server.catalogUrl, allowCleartextLocal = true)!! }
    private val store by lazy { PackStore(File(tmp.root, "packs")) }

    private class MemSeen : CatalogSeen {
        val map = HashMap<String, String>()
        override fun get(url: String) = map[url]
        override fun put(url: String, updated: String) { map[url] = updated }
    }

    private val seen = MemSeen()
    private var free = Long.MAX_VALUE

    private fun installer(verifier: SignatureVerifier = fx.verifier(), engine: String? = null) =
        PackInstaller(store, { verifier }, { s -> PackDownloader(packHttpClient(s), store.partialDir) }, { free }, seen, engine)

    private fun reason(expected: PackInstallException.Reason, block: suspend () -> Unit) = runBlocking {
        try {
            block(); fail("expected $expected")
        } catch (e: PackInstallException) {
            assertEquals(expected, e.reason)
        }
    }

    @Test fun installsSignedPack() = runBlocking {
        val v1 = fx.pack()
        server.publish(fx, listOf(v1))
        val inst = installer()
        val cat = inst.catalog(source)
        val p = inst.install(source, cat.packs.single())
        assertEquals("2027-01-02", p.version)
        assertEquals(p, store.current("georgia"))
        val routing = v1.manifest.file("routing")!!
        assertEquals(routing.installedBytes, p.file("routing").length())
        assertTrue(File(p.styleDir, "style.json").isFile)
        assertTrue("hub file skipped", server.requests.none { it.first.endsWith("segments.csv.gz") })
        assertEquals(store.previous("georgia"), null)
    }

    @Test fun refusesUnsignedCatalog() {
        server.publish(fx, listOf(fx.pack()), catalogSig = "{}".encodeToByteArray())
        reason(PackInstallException.Reason.BAD_SIGNATURE) { installer().catalog(source) }
        server.publish(fx, listOf(fx.pack()), catalogSig = fx.sign("other".encodeToByteArray()))
        reason(PackInstallException.Reason.BAD_SIGNATURE) { installer().catalog(source) }
    }

    @Test fun refusesManifestSignedByUnknownKey() {
        val v1 = fx.pack()
        server.publish(fx, listOf(v1))
        server.files["/${v1.dir}/manifest.json.sig"] = fx.sign(v1.manifestBytes, asKeyId = "stranger")
        reason(PackInstallException.Reason.BAD_SIGNATURE) {
            val inst = installer()
            inst.install(source, inst.catalog(source).packs.single())
        }
        assertEquals(0, server.fileRequests().size)
    }

    @Test fun refusesOlderCatalogThanSeen() = runBlocking {
        server.publish(fx, listOf(fx.pack()), updated = "2027-02-01T00:00:00Z")
        installer().catalog(source)
        server.publish(fx, listOf(fx.pack()), updated = "2027-01-01T00:00:00Z")
        reason(PackInstallException.Reason.OLDER_CATALOG) { installer().catalog(source) }
    }

    @Test fun refusesOlderPackUnlessAllowed() = runBlocking {
        val new = fx.pack(version = "2027-02-02")
        server.publish(fx, listOf(new))
        val inst = installer()
        inst.install(source, inst.catalog(source).packs.single())
        val old = fx.pack(version = "2027-01-02")
        server.publish(fx, listOf(old), updated = "2027-03-01T00:00:00Z")
        reason(PackInstallException.Reason.OLDER_PACK) { inst.install(source, inst.catalog(source).packs.single()) }
        val p = inst.install(source, inst.catalog(source).packs.single(), allowOlder = true)
        assertEquals("2027-01-02", p.version)
    }

    @Test fun refusesWhenNotEnoughSpace() {
        server.publish(fx, listOf(fx.pack()))
        free = 1000
        reason(PackInstallException.Reason.NOT_ENOUGH_SPACE) {
            val inst = installer()
            inst.install(source, inst.catalog(source).packs.single())
        }
        assertEquals(0, server.fileRequests().size)
    }

    @Test fun diskFullDuringDownloadFreesPartialsAndStaging() {
        val b = fx.pack()
        server.publish(fx, listOf(b))
        var written = 0L
        val full = PackInstaller(store, { fx.verifier() }, { s ->
            PackDownloader(packHttpClient(s), store.partialDir) { f, append ->
                object : java.io.FileOutputStream(f, append) {
                    override fun write(buf: ByteArray, off: Int, len: Int) {
                        written += len
                        if (written > 2_000) throw java.io.IOException("No space left on device")
                        super.write(buf, off, len)
                    }
                }
            }
        }, { free }, seen)
        reason(PackInstallException.Reason.NOT_ENOUGH_SPACE) { full.install(source, full.catalog(source).packs.single()) }
        assertEquals(0, store.partialDir.listFiles().orEmpty().size)
        assertTrue(File(tmp.root, "packs/georgia").listFiles().orEmpty().none { it.name.endsWith(".staging") })
    }

    /**
     * Final review, P1 M5: the disk filling up during commit (writing the manifest, unpacking the style, moving into
     * place) is "not enough space", not "connection dropped", and what was downloaded stays staged, so Try again after
     * freeing space downloads nothing again.
     */
    @Test fun diskFullDuringCommitSaysSoAndKeepsTheDownload() {
        server.publish(fx, listOf(fx.pack()))
        var full = true
        val ops = object : FileOps {
            override fun write(input: java.io.InputStream, to: File) {
                if (full && to.name == PackStore.MANIFEST) {
                    free = 1000
                    throw java.io.IOException("No space left on device")
                }
                FileOps.Real.write(input, to)
            }
            override fun copy(from: File, to: File) = from.inputStream().use { write(it, to) }
        }
        val st = PackStore(File(tmp.root, "packs"), ops)
        val inst = PackInstaller(st, { fx.verifier() }, { s -> PackDownloader(packHttpClient(s), st.partialDir) }, { free }, seen)
        reason(PackInstallException.Reason.NOT_ENOUGH_SPACE) { inst.install(source, inst.catalog(source).packs.single()) }
        assertTrue("the download stays staged", File(tmp.root, "packs/georgia/2027-01-02.staging").listFiles().orEmpty().isNotEmpty())
        assertEquals(null, st.current("georgia"))
        full = false
        free = Long.MAX_VALUE
        server.requests.clear()
        val p = runBlocking { inst.install(source, inst.catalog(source).packs.single()) }
        assertEquals("nothing downloaded again", emptyList<Pair<String, String?>>(), server.fileRequests())
        assertEquals("2027-01-02", p.version)
        assertTrue(File(p.styleDir, "style.json").isFile)
    }

    @Test fun spaceIsCheckedBeforeAnythingIsStaged() = runBlocking {
        val v1 = fx.pack(version = "2027-01-02")
        server.publish(fx, listOf(v1))
        val inst = installer()
        inst.install(source, inst.catalog(source).packs.single())
        store.confirm("georgia")
        server.publish(fx, listOf(fx.pack(version = "2027-02-02", seeds = mapOf("search" to 1))), updated = "2027-02-02T05:00:00Z")
        free = 10
        reason(PackInstallException.Reason.NOT_ENOUGH_SPACE) { inst.install(source, inst.catalog(source).packs.single()) }
        assertTrue(File(tmp.root, "packs/georgia").listFiles().orEmpty().none { it.name.endsWith(".staging") })
    }

    @Test fun updateReusesUnchangedFiles() = runBlocking {
        val v1 = fx.pack(version = "2027-01-02")
        server.publish(fx, listOf(v1))
        val inst = installer()
        inst.install(source, inst.catalog(source).packs.single())
        store.confirm("georgia")
        val v2 = fx.pack(version = "2027-02-02", seeds = mapOf("search" to 1))
        server.publish(fx, listOf(v2), updated = "2027-02-02T05:00:00Z")
        server.requests.clear()
        val p = inst.install(source, inst.catalog(source).packs.single())
        assertEquals(listOf("/${v2.dir}/georgia-search.sqlite.gz"), server.fileRequests().map { it.first })
        assertEquals(v2.manifest.file("tiles")!!.installedBytes, p.file("tiles").length())
        assertEquals("2027-01-02", store.previous("georgia")!!.version)
    }

    @Test fun twoNewFilesWithTheSameContentAreBothReused() = runBlocking {
        val v1 = fx.pack(version = "2027-01-02")
        server.publish(fx, listOf(v1))
        val inst = installer()
        inst.install(source, inst.catalog(source).packs.single())
        store.confirm("georgia")
        val searchBytes = store.current("georgia")!!.file("search").readBytes()
        // In the new version the data file has exactly the bytes of the old search file (and search is unchanged).
        val v2 = fx.pack(version = "2027-02-02", raw = mapOf("data" to searchBytes))
        server.publish(fx, listOf(v2), updated = "2027-02-02T05:00:00Z")
        server.requests.clear()
        val p = inst.install(source, inst.catalog(source).packs.single())
        assertTrue("nothing downloaded for search or data: ${server.fileRequests()}", server.fileRequests().none { it.first.contains("sqlite") })
        assertArrayEquals(searchBytes, p.file("search").readBytes())
        assertArrayEquals(searchBytes, p.file("data").readBytes())
    }

    @Test fun manifestIdMustMatchEntry() {
        val v1 = fx.pack()
        val other = fx.pack(id = "florida", name = "Florida")
        server.publish(fx, listOf(v1))
        server.files["/${v1.dir}/manifest.json"] = other.manifestBytes
        server.files["/${v1.dir}/manifest.json.sig"] = other.sigBytes
        reason(PackInstallException.Reason.ID_MISMATCH) {
            val inst = installer()
            inst.install(source, inst.catalog(source).packs.single())
        }
    }

    @Test fun killedMidInstallKeepsOldPack() = runBlocking {
        val v1 = fx.pack(version = "2027-01-02", size = 40_000)
        server.publish(fx, listOf(v1))
        val inst = installer()
        inst.install(source, inst.catalog(source).packs.single())
        store.confirm("georgia")
        val v2 = fx.pack(version = "2027-02-02", seeds = mapOf("tiles" to 1, "routing" to 1), size = 40_000)
        server.publish(fx, listOf(v2), updated = "2027-02-02T05:00:00Z")
        val second = "/${v2.dir}/georgia-valhalla-tiles.tar.gz"
        server.throttled += second
        server.requests.clear()
        val entry = inst.catalog(source).packs.single()
        val job = async(Dispatchers.Default) { inst.install(source, entry) }
        withTimeout(20_000) { while (server.requests.none { it.first == second }) delay(10) }
        delay(300)
        job.cancelAndJoin()
        assertEquals("2027-01-02", store.current("georgia")!!.version)
        assertArrayEquals(v1.assets["georgia-tiles.pmtiles"], store.current("georgia")!!.file("tiles").readBytes())
        // Restart: install again resumes the cut file with a Range request.
        server.throttled.clear()
        server.requests.clear()
        val p = installer().install(source, entry)
        assertEquals("2027-02-02", p.version)
        val again = server.requests.filter { it.first == second }
        assertTrue("resumed with Range: $again", again.single().second != null)
        assertTrue(server.requests.none { it.first.endsWith("tiles.pmtiles") })
    }

    @Test fun refusesIncompatibleValhalla() {
        server.publish(fx, listOf(fx.pack(valhallaVersion = "3.9.3")))
        reason(PackInstallException.Reason.INCOMPATIBLE) {
            val inst = installer(engine = "3.5.1")
            inst.install(source, inst.catalog(source).packs.single())
        }
        assertEquals(0, server.fileRequests().size)
        runBlocking {
            val inst = installer(engine = "3.9.0")
            inst.install(source, inst.catalog(source).packs.single())
        }
    }

    @Test fun trustedUserKeyWorksThroughWithTrusted() = runBlocking {
        server.publish(fx, listOf(fx.pack()))
        val inst = installer(SignatureVerifier.withTrusted(listOf(fx.trustedKey)))
        assertEquals("georgia", inst.install(source, inst.catalog(source).packs.single()).id)
    }
}
