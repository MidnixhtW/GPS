package org.privatenav.core.pack

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.privatenav.core.testing.TarWriter
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

class PackStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private val styleTar = TarWriter().add("style.json", """{"version":8}""".encodeToByteArray()).add("sprites/sprite.json", "{}".encodeToByteArray()).bytes()

    /** Stages [files] (name → bytes, all compression none) plus a style.tar, and returns the manifest bytes. */
    private fun stage(store: PackStore, version: String, files: Map<String, ByteArray>, tar: ByteArray = styleTar, builtAt: String = "${version}T04:00:00Z"): ByteArray {
        val dir = store.staging("georgia", version)
        val all = files + ("style.tar" to tar)
        all.forEach { (n, b) -> File(dir, n).apply { parentFile.mkdirs() }.writeBytes(b) }
        val roles = mapOf("tiles.pmtiles" to "tiles", "search.sqlite" to "search", "style.tar" to "style", "data.sqlite" to "data")
        val entries = all.entries.joinToString(",") { (n, b) ->
            """{"role":"${roles[n] ?: "license"}","name":"$n","url":"${n.replace('/', '-')}","bytes":${b.size},"sha256":"${sha(b)}"}"""
        }
        val poly = """{"type":"Polygon","coordinates":[[[-86,30],[-80,30],[-80,35],[-86,35],[-86,30]]]}"""
        return """{"format":1,"id":"georgia","name":"Georgia","version":"$version","built_at":"$builtAt","osm_timestamp":"x",
            "pipeline_commit":"c","valhalla_version":"3.9.3","coverage":$poly,"routing_area":$poly,"attribution":"© OSM","files":[$entries]}"""
            .encodeToByteArray()
    }

    private fun store(ops: FileOps = FileOps.Real) = PackStore(File(tmp.root, "packs"), ops)

    private val sig = """{"alg":"ed25519","key_id":"k","sig":"AAAA"}""".encodeToByteArray()

    @Test fun commitThenCurrent() {
        val s = store()
        val m = stage(s, "2027-01-02", mapOf("tiles.pmtiles" to byteArrayOf(1, 2, 3)))
        val p = s.commit("georgia", "2027-01-02", m, sig)
        assertEquals("2027-01-02", s.current("georgia")!!.version)
        assertArrayEquals(byteArrayOf(1, 2, 3), p.file("tiles").readBytes())
        assertEquals("""{"version":8}""", File(p.styleDir, "style.json").readText())
        assertTrue(File(p.styleDir, "sprites/sprite.json").isFile)
        assertArrayEquals(sig, File(p.dir, "manifest.json.sig").readBytes())
        assertEquals(listOf("georgia"), s.installed().map { it.id })
        assertFalse(File(tmp.root, "packs/georgia/2027-01-02.staging").exists())
    }

    @Test fun secondCommitKeepsPreviousUntilConfirm() {
        val s = store()
        s.commit("georgia", "2027-01-02", stage(s, "2027-01-02", mapOf("tiles.pmtiles" to byteArrayOf(1))), sig)
        s.commit("georgia", "2027-02-02", stage(s, "2027-02-02", mapOf("tiles.pmtiles" to byteArrayOf(2))), sig)
        assertEquals("2027-02-02", s.current("georgia")!!.version)
        assertEquals("2027-01-02", s.previous("georgia")!!.version)
        s.confirm("georgia")
        assertNull(s.previous("georgia"))
        assertFalse(File(tmp.root, "packs/georgia/2027-01-02").exists())
    }

    @Test fun commitOverUnconfirmedKeepsTheConfirmedPrevious() {
        val s = store()
        s.commit("georgia", "2027-01-02", stage(s, "2027-01-02", mapOf("tiles.pmtiles" to byteArrayOf(1))), sig)
        s.confirm("georgia")
        s.commit("georgia", "2027-02-02", stage(s, "2027-02-02", mapOf("tiles.pmtiles" to byteArrayOf(2))), sig)
        // Killed before the check: a third install lands on top of an unconfirmed version.
        s.commit("georgia", "2027-03-02", stage(s, "2027-03-02", mapOf("tiles.pmtiles" to byteArrayOf(3))), sig)
        assertEquals("2027-03-02", s.current("georgia")!!.version)
        assertEquals("2027-01-02", s.previous("georgia")!!.version)
        assertFalse("unconfirmed version not orphaned", File(tmp.root, "packs/georgia/2027-02-02").exists())
        s.rollback("georgia")
        assertEquals("2027-01-02", s.current("georgia")!!.version)
    }

    @Test fun rollbackToAFallbackThatWasNeverCheckedKeepsItUnconfirmed() {
        val s = store()
        // A first install, never checked (the app was killed during its check).
        s.commit("georgia", "2027-01-02", stage(s, "2027-01-02", mapOf("tiles.pmtiles" to byteArrayOf(1))), sig)
        // An update lands on top of it and fails its check.
        s.commit("georgia", "2027-02-02", stage(s, "2027-02-02", mapOf("tiles.pmtiles" to byteArrayOf(2))), sig)
        assertEquals("2027-01-02", s.previous("georgia")!!.version)
        s.rollback("georgia")
        assertEquals("2027-01-02", s.current("georgia")!!.version)
        assertEquals("the restored version still needs its check", listOf("2027-01-02"), s.unconfirmed().map { it.version })
        s.confirm("georgia")
        assertTrue(s.unconfirmed().isEmpty())
    }

    @Test fun rollbackToAConfirmedFallbackLeavesNothingUnconfirmed() {
        val s = store()
        s.commit("georgia", "2027-01-02", stage(s, "2027-01-02", mapOf("tiles.pmtiles" to byteArrayOf(1))), sig)
        s.confirm("georgia")
        s.commit("georgia", "2027-02-02", stage(s, "2027-02-02", mapOf("tiles.pmtiles" to byteArrayOf(2))), sig)
        s.commit("georgia", "2027-03-02", stage(s, "2027-03-02", mapOf("tiles.pmtiles" to byteArrayOf(3))), sig)
        s.rollback("georgia")
        assertEquals("2027-01-02", s.current("georgia")!!.version)
        assertTrue(s.unconfirmed().isEmpty())
    }

    @Test fun confirmCanMarkAVersionRoutingBroken() {
        val s = store()
        s.commit("georgia", "2027-01-02", stage(s, "2027-01-02", mapOf("tiles.pmtiles" to byteArrayOf(1))), sig)
        assertFalse(s.hasPrevious("georgia"))
        s.confirm("georgia", routingBroken = true)
        assertTrue(s.current("georgia")!!.routingBroken)
        assertTrue(s.installed().single().routingBroken)
        assertTrue(s.unconfirmed().isEmpty())
        // A new version starts unmarked, and confirming it normally clears the mark.
        s.commit("georgia", "2027-02-02", stage(s, "2027-02-02", mapOf("tiles.pmtiles" to byteArrayOf(2))), sig)
        assertTrue(s.hasPrevious("georgia"))
        assertFalse(s.current("georgia")!!.routingBroken)
        s.confirm("georgia")
        assertFalse(s.current("georgia")!!.routingBroken)
        assertFalse(s.hasPrevious("georgia"))
    }

    @Test fun probeStartsCountUnfinishedProbesOfOneVersion() {
        val s = store()
        s.commit("georgia", "2027-01-02", stage(s, "2027-01-02", mapOf("tiles.pmtiles" to byteArrayOf(1))), sig)
        val p = s.current("georgia")!!
        assertEquals(0, s.probeStarts(p))
        s.beginProbe(p)
        s.beginProbe(p)
        assertEquals(2, store().probeStarts(p))
        s.endProbe("georgia")
        assertEquals(0, s.probeStarts(p))
        s.beginProbe(p)
        assertEquals(1, s.probeStarts(p))
        s.confirm("georgia")
        assertEquals(0, s.probeStarts(p))
    }

    @Test fun aProbeMarkerOutlivesTheProcessUntilConfirmOrRollback() {
        val s = store()
        s.commit("georgia", "2027-01-02", stage(s, "2027-01-02", mapOf("tiles.pmtiles" to byteArrayOf(1))), sig)
        val p = s.current("georgia")!!
        assertFalse(s.probeInterrupted(p))
        s.beginProbe(p)
        // A new process (the native probe killed the last one) sees it.
        assertTrue(store().probeInterrupted(p))
        s.confirm("georgia", routingBroken = true)
        assertFalse(s.probeInterrupted(p))
        s.commit("georgia", "2027-02-02", stage(s, "2027-02-02", mapOf("tiles.pmtiles" to byteArrayOf(2))), sig)
        val v2 = s.current("georgia")!!
        s.beginProbe(v2)
        s.rollback("georgia")
        assertFalse(s.probeInterrupted(v2))
        assertFalse(s.probeInterrupted(s.current("georgia")!!))
        s.beginProbe(s.current("georgia")!!)
        s.endProbe("georgia")
        assertFalse(s.probeInterrupted(s.current("georgia")!!))
    }

    @Test fun unconfirmedListsCommittedButUncheckedPacks() {
        val s = store()
        s.commit("georgia", "2027-01-02", stage(s, "2027-01-02", mapOf("tiles.pmtiles" to byteArrayOf(1))), sig)
        assertEquals(listOf("2027-01-02"), s.unconfirmed().map { it.version }) // a first install, not checked yet
        s.confirm("georgia")
        assertTrue(s.unconfirmed().isEmpty())
        s.commit("georgia", "2027-02-02", stage(s, "2027-02-02", mapOf("tiles.pmtiles" to byteArrayOf(2))), sig)
        assertEquals(listOf("2027-02-02"), s.unconfirmed().map { it.version })
        s.rollback("georgia")
        assertTrue(s.unconfirmed().isEmpty())
    }

    @Test fun installedSkipsStrangeDirectories() {
        val s = store()
        s.commit("georgia", "2027-01-02", stage(s, "2027-01-02", mapOf("tiles.pmtiles" to byteArrayOf(1))), sig)
        File(tmp.root, "packs/Not A Pack").mkdirs()
        assertEquals(listOf("georgia"), s.installed().map { it.id })
        s.cleanStale()
    }

    @Test fun discardStagingRemovesOnlyThatStaging() {
        val s = store()
        stage(s, "2027-01-02", mapOf("tiles.pmtiles" to byteArrayOf(1)))
        stage(s, "2027-02-02", mapOf("tiles.pmtiles" to byteArrayOf(2)))
        s.discardStaging("georgia", "2027-02-02")
        assertFalse(s.isStaged("georgia", "2027-02-02"))
        assertTrue(s.isStaged("georgia", "2027-01-02"))
    }

    @Test fun rollbackRestoresPrevious() {
        val s = store()
        s.commit("georgia", "2027-01-02", stage(s, "2027-01-02", mapOf("tiles.pmtiles" to byteArrayOf(1))), sig)
        s.commit("georgia", "2027-02-02", stage(s, "2027-02-02", mapOf("tiles.pmtiles" to byteArrayOf(2))), sig)
        s.rollback("georgia")
        assertEquals("2027-01-02", s.current("georgia")!!.version)
        assertFalse(File(tmp.root, "packs/georgia/2027-02-02").exists())
        assertNull(s.previous("georgia"))
    }

    @Test fun rollbackOfFirstInstallLeavesNothing() {
        val s = store()
        s.commit("georgia", "2027-01-02", stage(s, "2027-01-02", mapOf("tiles.pmtiles" to byteArrayOf(1))), sig)
        s.rollback("georgia")
        assertNull(s.current("georgia"))
        assertTrue(s.installed().isEmpty())
    }

    @Test fun pointerIsAtomic() {
        val s = store()
        s.commit("georgia", "2027-01-02", stage(s, "2027-01-02", mapOf("tiles.pmtiles" to byteArrayOf(1))), sig)
        val dir = File(tmp.root, "packs/georgia")
        assertFalse(File(dir, "current.tmp").exists())
        File(dir, "current.tmp").writeText("2099-01-01")
        assertEquals("2027-01-02", s.installed().single().version)
        File(dir, "current").writeText("../../etc")
        assertTrue(s.installed().isEmpty())
    }

    @Test fun diskFullDuringCommitRollsBackAndKeepsTheStaging() {
        var full = false
        val ops = object : FileOps {
            override fun write(input: InputStream, to: File) { if (full) throw IOException("ENOSPC"); FileOps.Real.write(input, to) }
            override fun copy(from: File, to: File) { if (full) throw IOException("ENOSPC"); FileOps.Real.copy(from, to) }
        }
        val s = store(ops)
        s.commit("georgia", "2027-01-02", stage(s, "2027-01-02", mapOf("tiles.pmtiles" to byteArrayOf(1))), sig)
        val m2 = stage(s, "2027-02-02", mapOf("tiles.pmtiles" to byteArrayOf(2)))
        full = true
        assertThrows(IOException::class.java) { s.commit("georgia", "2027-02-02", m2, sig) }
        assertEquals("2027-01-02", s.current("georgia")!!.version)
        assertArrayEquals(byteArrayOf(1), s.current("georgia")!!.file("tiles").readBytes())
        // The staged download is kept for Try again (final review, P1 M5); nothing is half in place.
        assertArrayEquals(byteArrayOf(2), File(tmp.root, "packs/georgia/2027-02-02.staging/tiles.pmtiles").readBytes())
        assertFalse(File(tmp.root, "packs/georgia/2027-02-02").exists())
        full = false
        assertEquals("2027-02-02", s.commit("georgia", "2027-02-02", m2, sig).version)
    }

    @Test fun reusableMatchesByHash() {
        val s = store()
        s.commit("georgia", "2027-01-02", stage(s, "2027-01-02", mapOf("tiles.pmtiles" to byteArrayOf(9, 9), "search.sqlite" to byteArrayOf(5))), sig)
        val same = PackFile("tiles", "tiles.pmtiles", "t", 2, sha(byteArrayOf(9, 9)))
        assertNotNull(s.reusable("georgia", same))
        assertNull(s.reusable("georgia", same.copy(sha256 = sha(byteArrayOf(1)))))
        assertNull(s.reusable("georgia", same.copy(bytes = 3)))
        val to = File(tmp.root, "x/tiles.pmtiles")
        s.linkOrCopy(s.reusable("georgia", same)!!, to)
        assertArrayEquals(byteArrayOf(9, 9), to.readBytes())
    }

    @Test fun styleTarUnpackedSafely() {
        val s = store()
        for (bad in listOf(
            TarWriter().add("../x", byteArrayOf(1)).bytes(),
            TarWriter().add("/etc/x", byteArrayOf(1)).bytes(),
            TarWriter().add("link", ByteArray(0), type = '2', link = "/etc/passwd").bytes(),
        )) {
            val m = stage(s, "2027-01-02", mapOf("tiles.pmtiles" to byteArrayOf(1)), tar = bad)
            assertThrows(IOException::class.java) { s.commit("georgia", "2027-01-02", m, sig) }
            assertNull(s.current("georgia"))
            assertFalse(File(tmp.root, "packs/x").exists())
            assertFalse(File(tmp.root, "x").exists())
        }
    }

    @Test fun requiredBytesMath() {
        val m = PackFormat.parseManifest(PackStoreTest::class.java.getResourceAsStream("/pack/manifest.json")!!.readBytes())
        val phone = m.phoneFiles
        val all = phone.sumOf { it.bytes + it.installedBytes }
        assertEquals(all + all / 10, PackStore.requiredBytes(m, emptySet()))
        val tiles = m.file("tiles")!!
        val rest = all - (tiles.bytes + tiles.installedBytes)
        assertEquals(rest + rest / 10, PackStore.requiredBytes(m, setOf(tiles.name)))
        // The hub-only file is never counted.
        assertTrue(PackStore.requiredBytes(m, emptySet()) < (m.files.sumOf { it.bytes + it.installedBytes }) * 11 / 10)
    }

    @Test fun cleanStaleRemovesStaging() {
        val s = store()
        s.commit("georgia", "2027-01-02", stage(s, "2027-01-02", mapOf("tiles.pmtiles" to byteArrayOf(1))), sig)
        stage(s, "2027-02-02", mapOf("tiles.pmtiles" to byteArrayOf(2)))
        File(tmp.root, "packs/georgia/2026-01-01").mkdirs()
        s.partialDir.mkdirs()
        val old = File(s.partialDir, "a.part").apply { writeBytes(byteArrayOf(1)); setLastModified(System.currentTimeMillis() - 8L * 24 * 3600 * 1000) }
        val fresh = File(s.partialDir, "b.part").apply { writeBytes(byteArrayOf(1)) }
        s.cleanStale()
        assertFalse(File(tmp.root, "packs/georgia/2027-02-02.staging").exists())
        assertFalse(File(tmp.root, "packs/georgia/2026-01-01").exists())
        assertFalse(old.exists())
        assertTrue(fresh.exists())
        assertEquals("2027-01-02", s.current("georgia")!!.version)
    }
}
