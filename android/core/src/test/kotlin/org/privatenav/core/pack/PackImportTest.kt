package org.privatenav.core.pack

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.privatenav.core.testing.FixturePacks
import org.privatenav.core.testing.TarWriter
import java.io.File

class PackImportTest {
    @get:Rule val tmp = TemporaryFolder()
    private val fx = FixturePacks()
    private val root by lazy { File(tmp.root, "packs") }
    private val store by lazy { PackStore(root) }

    private val seen = object : CatalogSeen {
        override fun get(url: String): String? = null
        override fun put(url: String, updated: String) = Unit
    }

    private fun installer(free: Long = Long.MAX_VALUE) =
        PackInstaller(store, { fx.verifier() }, { error("import must not download") }, { free }, seen)

    private fun refused(expected: PackInstallException.Reason, tar: ByteArray) = runBlocking {
        try {
            installer().importTar(tar.inputStream()); fail("expected $expected")
        } catch (e: PackInstallException) {
            assertEquals(expected, e.reason)
        }
        assertNull(store.current("georgia"))
    }

    /** No file of the pack was written anywhere under the store (staging included). */
    private fun nothingStaged() {
        val written = root.walkTopDown().filter { it.isFile && !it.path.contains("${File.separator}.partial") }.toList()
        assertEquals(emptyList<File>(), written)
    }

    private fun tarOf(b: FixturePacks.Built, edit: (MutableList<Pair<String, ByteArray>>) -> Unit): ByteArray {
        val entries = mutableListOf("manifest.json" to b.manifestBytes, "manifest.json.sig" to b.sigBytes)
        b.manifest.phoneFiles.forEach { entries += it.url to b.assets[it.url]!! }
        edit(entries)
        val t = TarWriter()
        entries.forEach { (n, bytes) -> t.add(n, bytes) }
        return t.bytes()
    }

    @Test fun importsFixtureTar() = runBlocking {
        val b = fx.pack()
        val seenProgress = mutableListOf<InstallProgress>()
        val p = installer().importTar(fx.pnpack(b).inputStream()) { seenProgress += it }
        assertEquals("2027-01-02", p.version)
        assertEquals(p, store.current("georgia"))
        assertEquals(b.manifest.file("routing")!!.installedBytes, p.file("routing").length())
        assertArrayEquals(b.assets["georgia-tiles.pmtiles"], p.file("tiles").readBytes())
        assertTrue(File(p.styleDir, "style.json").isFile)
        assertTrue(seenProgress.last() == InstallProgress.Verifying)
    }

    @Test fun refusesTarWhoseFirstEntryIsNotManifest() {
        val b = fx.pack()
        refused(PackInstallException.Reason.BAD_FORMAT, tarOf(b) { it.add(0, it.removeAt(2)) })
        refused(PackInstallException.Reason.BAD_FORMAT, tarOf(b) { it.add(0, it.removeAt(1)) })
        nothingStaged()
    }

    @Test fun refusesBadSignatureBeforeWritingFiles() {
        val b = fx.pack()
        refused(PackInstallException.Reason.BAD_SIGNATURE, tarOf(b) { it[1] = "manifest.json.sig" to fx.sign("x".encodeToByteArray()) })
        refused(PackInstallException.Reason.BAD_SIGNATURE, tarOf(b) { it[1] = "manifest.json.sig" to FixturePacks().sign(b.manifestBytes) })
        nothingStaged()
    }

    @Test fun refusesUnknownEntry() {
        refused(PackInstallException.Reason.BAD_FORMAT, tarOf(fx.pack()) { it += "extra.bin" to ByteArray(10) })
    }

    @Test fun refusesDuplicateEntry() {
        refused(PackInstallException.Reason.BAD_FORMAT, tarOf(fx.pack()) { it += it[2] })
    }

    @Test fun refusesMissingFile() {
        refused(PackInstallException.Reason.BAD_FORMAT, tarOf(fx.pack()) { l -> l.removeAll { it.first == "georgia-search.sqlite.gz" } })
        nothingStaged()
    }

    @Test fun refusesHashMismatch() {
        refused(PackInstallException.Reason.BAD_FORMAT, tarOf(fx.pack()) { l ->
            val i = l.indexOfFirst { it.first == "georgia-tiles.pmtiles" }
            l[i] = l[i].first to l[i].second.copyOf().also { it[7] = (it[7] + 1).toByte() }
        })
        nothingStaged()
    }

    @Test fun refusesWhenNotEnoughSpace() = runBlocking {
        try {
            installer(free = 1000).importTar(fx.pnpack(fx.pack()).inputStream()); fail()
        } catch (e: PackInstallException) {
            assertEquals(PackInstallException.Reason.NOT_ENOUGH_SPACE, e.reason)
        }
        nothingStaged()
    }

    @Test fun refusesOlderPackUnlessAllowed() = runBlocking {
        installer().importTar(fx.pnpack(fx.pack(version = "2027-02-02")).inputStream())
        val old = fx.pnpack(fx.pack(version = "2027-01-02"))
        try {
            installer().importTar(old.inputStream()); fail()
        } catch (e: PackInstallException) {
            assertEquals(PackInstallException.Reason.OLDER_PACK, e.reason)
        }
        assertEquals("2027-01-02", installer().importTar(old.inputStream(), allowOlder = true).version)
    }
}
