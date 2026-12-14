package org.privatenav.core.pack

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_CREATE
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import java.io.Closeable
import java.io.File

/**
 * An SQLite error from a pack database: bad SQL, a write to a read-only database, a missing or damaged file. (The
 * driver's own exception type differs between the JVM and Android, so it is wrapped in this one.)
 */
class PackDbException(message: String?, cause: Throwable?) : RuntimeException(message, cause)

/**
 * One pack database (search.sqlite, data.sqlite), through the SQLite bundled with androidx.sqlite: Android's own
 * build may lack FTS5 (spec §7.6). Pack files are opened read-only, so nothing on the phone can change a verified
 * pack. One connection, used by one caller at a time.
 */
class PackDb private constructor(private val conn: SQLiteConnection) : Closeable {
    private var closed = false

    /**
     * Runs [sql] with [args] bound in order (null, Long/Int, Double/Float, String, ByteArray; Boolean as 0/1) and maps
     * every row with [row]. Throws [PackDbException] on an SQL error, as SQLite reports it, and
     * [IllegalStateException] once closed.
     */
    @Synchronized
    fun <T> query(sql: String, args: List<Any?> = emptyList(), row: (SQLiteStatement) -> T): List<T> {
        check(!closed) { "PackDb is closed" }
        return wrap {
            conn.prepare(sql).use { st ->
                args.forEachIndexed { i, a -> bind(st, i + 1, a) }
                val out = ArrayList<T>()
                while (st.step()) out += row(st)
                out
            }
        }
    }

    /** Runs one statement and ignores its rows. On a database from [open] any write throws. */
    fun exec(sql: String, args: List<Any?> = emptyList()) {
        query(sql, args) { }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        conn.close()
    }

    companion object {
        private val driver by lazy { BundledSQLiteDriver() }

        /** Opens a pack database read-only. A missing file throws [PackDbException] and is never created. */
        fun open(file: File): PackDb = PackDb(wrap { driver.open(file.path, SQLITE_OPEN_READONLY) })

        private inline fun <T> wrap(block: () -> T): T = try {
            block()
        } catch (e: PackDbException) {
            throw e
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: RuntimeException) {
            throw PackDbException(e.message, e)
        }

        /**
         * Test helper: creates (or opens) [file] read-write and runs [schemaSql], several statements separated by `;`.
         * `--` comments are dropped first, so a schema's comments must not hold string literals with `--` in them.
         */
        fun createForTest(file: File, schemaSql: String): PackDb {
            val db = PackDb(wrap { driver.open(file.path, SQLITE_OPEN_READWRITE or SQLITE_OPEN_CREATE) })
            try {
                statements(schemaSql).forEach { db.exec(it) }
            } catch (e: Exception) {
                db.close()
                throw e
            }
            return db
        }

        private fun statements(sql: String): List<String> =
            sql.lineSequence().joinToString("\n") { it.substringBefore("--") }
                .split(';').map { it.trim() }.filter { it.isNotEmpty() }

        private fun bind(st: SQLiteStatement, i: Int, a: Any?) {
            when (a) {
                null -> st.bindNull(i)
                is Long -> st.bindLong(i, a)
                is Int -> st.bindLong(i, a.toLong())
                is Double -> st.bindDouble(i, a)
                is Float -> st.bindDouble(i, a.toDouble())
                is String -> st.bindText(i, a)
                is ByteArray -> st.bindBlob(i, a)
                is Boolean -> st.bindLong(i, if (a) 1 else 0)
                else -> throw IllegalArgumentException("can't bind ${a::class.java.simpleName}")
            }
        }
    }
}
