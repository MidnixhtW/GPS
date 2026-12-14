package org.privatenav.core.pack

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.privatenav.core.testing.SearchFixtures
import java.io.File

/** Spec §7.2: a new pack version is confirmed only once it has opened every database. */
class PackDbCheckTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun schema(name: String) = PackDbCheckTest::class.java.getResourceAsStream("/pack/$name")!!.use { it.readBytes().decodeToString() }

    private fun db(name: String, sql: String): File = tmp.newFile(name).also { f -> PackDb.createForTest(f, sql).close() }

    @Test fun schemaDatabasesPass() {
        assertTrue(PackDbCheck.ok(db("search.sqlite", schema("search.sql")), "search"))
        assertTrue(PackDbCheck.ok(db("data.sqlite", schema("data.sql")), "data"))
        val rows = tmp.newFile("rows.sqlite").apply { delete() }
        SearchFixtures.write(rows, SearchFixtures.GEORGIA)
        assertTrue(PackDbCheck.ok(rows, "search"))
    }

    @Test fun headerOnlyFails() {
        val f = tmp.newFile("bad.sqlite").apply { writeBytes("SQLite format 3\u0000".encodeToByteArray() + ByteArray(4096) { 7 }) }
        assertFalse(PackDbCheck.ok(f, "search"))
        assertFalse(PackDbCheck.ok(f, "data"))
    }

    @Test fun aDamagedBodyFails() {
        val f = tmp.newFile("search.sqlite").apply { delete() }
        SearchFixtures.write(f, SearchFixtures.GEORGIA)
        val bytes = f.readBytes()
        // Keep the header page, wreck the rest (b-tree pages of entries and the FTS index).
        for (i in 4096 until bytes.size) bytes[i] = 0x5A
        f.writeBytes(bytes)
        assertFalse(PackDbCheck.ok(f, "search"))
    }

    @Test fun theWrongSchemaFails() {
        assertFalse(PackDbCheck.ok(db("data-as-search.sqlite", schema("data.sql")), "search"))
        assertFalse(PackDbCheck.ok(db("search-as-data.sqlite", schema("search.sql")), "data"))
        // The §7.2 DDL as first written lacked entries.alt.
        assertFalse(
            PackDbCheck.ok(
                db(
                    "no-alt.sqlite",
                    "CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT) WITHOUT ROWID; CREATE TABLE entries(id INTEGER PRIMARY KEY, name TEXT, " +
                        "housenumber TEXT, street TEXT, city TEXT, kind TEXT, category TEXT, lat REAL, lon REAL, weight REAL); " +
                        "CREATE VIRTUAL TABLE entries_fts USING fts5(name, street, city, content='entries', content_rowid='id'); " +
                        "CREATE TABLE abbreviations(short TEXT PRIMARY KEY, long TEXT) WITHOUT ROWID;",
                ),
                "search",
            ),
        )
    }

    @Test fun aMissingFileFails() {
        assertFalse(PackDbCheck.ok(File(tmp.root, "missing.sqlite"), "search"))
        assertFalse(File(tmp.root, "missing.sqlite").exists())
    }

    @Test fun otherRolesAreNotDatabasesWeKnow() {
        assertTrue(PackDbCheck.ROLES == setOf("search", "data"))
    }
}
