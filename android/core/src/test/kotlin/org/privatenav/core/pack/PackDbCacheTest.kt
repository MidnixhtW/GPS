package org.privatenav.core.pack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.privatenav.core.testing.FixturePacks
import org.privatenav.core.testing.SearchFixtures

class PackDbCacheTest {
    @get:Rule val tmp = TemporaryFolder()
    private val fx = FixturePacks()
    private val manifest = fx.pack().manifest

    private fun pack(version: String, withDb: Boolean = true): InstalledPack {
        val dir = tmp.newFolder(version)
        val p = InstalledPack(manifest.id, version, dir, manifest)
        if (withDb) SearchFixtures.write(p.file("search"), SearchFixtures.GEORGIA.take(3))
        return p
    }

    @Test fun opensOncePerVersionAndClosesRemovedOnes() {
        val opened = mutableListOf<PackDb>()
        val cache = PackDbCache("search") { f -> PackDb.open(f).also { opened += it } }
        val v1 = pack("2027-01-02")
        val first = cache.current(listOf(v1)).single()
        assertSame(first, cache.current(listOf(v1)).single())
        assertEquals(1, opened.size)
        val v2 = pack("2027-02-02")
        val second = cache.current(listOf(v2)).single()
        assertEquals(2, opened.size)
        try {
            first.query("SELECT 1") { it.getLong(0) }
            fail("the replaced version's database is closed")
        } catch (_: IllegalStateException) {
        }
        assertEquals(listOf(1L), second.query("SELECT 1") { it.getLong(0) })
        cache.close()
    }

    // P3 review: a failed open is tried again (a re-import of the same version fixes it without a restart).
    @Test fun aFailedOpenIsTriedAgain() {
        val cache = PackDbCache("search")
        val p = pack("2027-04-04", withDb = false)
        assertTrue(cache.current(listOf(p)).isEmpty())
        SearchFixtures.write(p.file("search"), SearchFixtures.GEORGIA.take(3))
        assertEquals(1, cache.current(listOf(p)).size)
        cache.close()
    }

    @Test fun retainClosesWhatIsGoneWithoutOpening() {
        var opens = 0
        val cache = PackDbCache("search") { f -> opens++; PackDb.open(f) }
        val v1 = pack("2027-01-02")
        val db = cache.current(listOf(v1)).single()
        cache.retain(emptyList())
        try {
            db.query("SELECT 1") { it.getLong(0) }
            fail("deleting the last pack closes its database")
        } catch (_: IllegalStateException) {
        }
        cache.retain(listOf(pack("2027-02-02")))
        assertEquals(1, opens)
        cache.close()
    }

    @Test fun ofOpensOnePackAndClosesNoOther() {
        var opens = 0
        val cache = PackDbCache("search") { f -> opens++; PackDb.open(f) }
        val v1 = pack("2027-01-02")
        val v2 = pack("2027-02-02")
        val a = cache.of(v1)!!
        assertSame(a, cache.of(v1))
        cache.of(v2)!!
        assertEquals(listOf(1L), a.query("SELECT 1") { it.getLong(0) })
        assertEquals(2, opens)
        assertEquals(null, cache.of(pack("2027-03-03", withDb = false)))
        cache.close()
    }

    @Test fun aMissingFileIsLeftOut() {
        val cache = PackDbCache("search")
        assertTrue(cache.current(listOf(pack("2027-01-02", withDb = false))).isEmpty())
        assertEquals(1, cache.current(listOf(pack("2027-03-03"))).size)
        cache.close()
    }
}
