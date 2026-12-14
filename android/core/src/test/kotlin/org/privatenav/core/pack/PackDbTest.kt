package org.privatenav.core.pack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PackDbTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun schema(name: String) = PackDbTest::class.java.getResourceAsStream("/pack/$name")!!.use { it.readBytes().decodeToString() }

    /** Android's own SQLite may be built without FTS5; the bundled driver always has it. */
    @Test fun fts5Available() {
        PackDb.createForTest(tmp.newFile("fts.sqlite"), "CREATE VIRTUAL TABLE t USING fts5(a);").use { db ->
            db.exec("INSERT INTO t(a) VALUES ('peachtree street')")
            assertEquals(listOf("peachtree street"), db.query("SELECT a FROM t WHERE t MATCH ?", listOf("\"peach\"*")) { it.getText(0) })
        }
    }

    @Test fun schemaFilesLoad() {
        PackDb.createForTest(tmp.newFile("search.sqlite"), schema("search.sql")).use { db ->
            val tables = db.query("SELECT name FROM sqlite_master WHERE type = 'table'") { it.getText(0) }.toSet()
            assertTrue(tables.containsAll(setOf("meta", "entries", "entries_fts", "abbreviations")))
        }
        PackDb.createForTest(tmp.newFile("data.sqlite"), schema("data.sql")).use { db ->
            val tables = db.query("SELECT name FROM sqlite_master WHERE type = 'table'") { it.getText(0) }.toSet()
            assertTrue(tables.containsAll(setOf("meta", "segments", "segment_tiles", "places")))
        }
    }

    @Test fun openIsReadOnly() {
        val f = tmp.newFile("ro.sqlite")
        PackDb.createForTest(f, schema("search.sql")).use { it.exec("INSERT INTO meta(k, v) VALUES ('version', '1')") }
        PackDb.open(f).use { db ->
            assertEquals(listOf("1"), db.query("SELECT v FROM meta WHERE k = ?", listOf("version")) { it.getText(0) })
            try {
                db.query("INSERT INTO meta(k, v) VALUES ('format', '1')") { }
                fail("a pack database is opened read-only")
            } catch (_: PackDbException) {
            }
        }
    }

    @Test fun argsBindByType() {
        PackDb.createForTest(tmp.newFile("args.sqlite"), "CREATE TABLE t(a, b, c, d);").use { db ->
            db.exec("INSERT INTO t VALUES (1, 2.5, 'x', NULL)")
            val row = db.query("SELECT count(*) FROM t WHERE a = ? AND b = ? AND c = ? AND d IS ?", listOf(1L, 2.5, "x", null)) { it.getLong(0) }
            assertEquals(listOf(1L), row)
        }
    }

    // P3 review I3: a slow query (a superseded keystroke) never makes the next one wait.
    @Test fun aRunningQueryDoesNotBlockTheNext() {
        val f = tmp.newFile("pool.sqlite")
        PackDb.createForTest(f, schema("search.sql")).use { it.exec("INSERT INTO meta(k, v) VALUES ('version', '1')") }
        PackDb.open(f).use { db ->
            val inside = java.util.concurrent.CountDownLatch(1)
            val release = java.util.concurrent.CountDownLatch(1)
            val slow = Thread {
                db.query("SELECT v FROM meta") { inside.countDown(); release.await() }
            }.apply { start() }
            assertTrue(inside.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val next = java.util.concurrent.Executors.newSingleThreadExecutor()
            try {
                val r = next.submit<List<String>> { db.query("SELECT v FROM meta") { it.getText(0) } }
                assertEquals(listOf("1"), r.get(2, java.util.concurrent.TimeUnit.SECONDS))
            } finally {
                release.countDown()
                slow.join(5_000)
                next.shutdownNow()
            }
        }
    }

    @Test fun closeWhileAQueryRunsLetsItFinish() {
        val f = tmp.newFile("close.sqlite")
        PackDb.createForTest(f, schema("search.sql")).use { it.exec("INSERT INTO meta(k, v) VALUES ('version', '1')") }
        val db = PackDb.open(f)
        val inside = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        var got: List<String>? = null
        val t = Thread { got = db.query("SELECT v FROM meta") { inside.countDown(); release.await(); it.getText(0) } }.apply { start() }
        assertTrue(inside.await(5, java.util.concurrent.TimeUnit.SECONDS))
        db.close()
        release.countDown()
        t.join(5_000)
        assertEquals(listOf("1"), got)
        try {
            db.query("SELECT 1") { }
            fail("closed")
        } catch (_: IllegalStateException) {
        }
    }

    @Test fun openMissingFileThrows() {
        try {
            PackDb.open(java.io.File(tmp.root, "missing.sqlite")).close()
            fail("a missing pack database never gets created")
        } catch (_: PackDbException) {
        }
        assertTrue(!java.io.File(tmp.root, "missing.sqlite").exists())
    }
}
