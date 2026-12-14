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
 * pack.
 *
 * Each query runs on a connection of its own from a small pool, so a slow query (a keystroke the user has typed past)
 * never makes the next one wait. Closing lets running queries finish, then closes their connections.
 */
class PackDb private constructor(
    first: SQLiteConnection,
    private val opener: () -> SQLiteConnection,
    private val maxConnections: Int,
) : Closeable {
    private val lock = Object()
    private val idle = ArrayDeque<SQLiteConnection>().apply { add(first) }
    private var total = 1
    private var closed = false

    /**
     * Runs [sql] with [args] bound in order (null, Long/Int, Double/Float, String, ByteArray; Boolean as 0/1) and maps
     * every row with [row]. Throws [PackDbException] on an SQL error, as SQLite reports it, and
     * [IllegalStateException] once closed.
     */
    fun <T> query(sql: String, args: List<Any?> = emptyList(), row: (SQLiteStatement) -> T): List<T> {
        val conn = borrow()
        try {
            return wrap {
                conn.prepare(sql).use { st ->
                    args.forEachIndexed { i, a -> bind(st, i + 1, a) }
                    val out = ArrayList<T>()
                    while (st.step()) out += row(st)
                    out
                }
            }
        } finally {
            giveBack(conn)
        }
    }

    /** Runs one statement and ignores its rows. On a database from [open] any write throws. */
    fun exec(sql: String, args: List<Any?> = emptyList()) {
        query(sql, args) { }
    }

    private fun borrow(): SQLiteConnection {
        synchronized(lock) {
            while (true) {
                check(!closed) { "PackDb is closed" }
                idle.removeFirstOrNull()?.let { return it }
                if (total < maxConnections) {
                    total++
                    break
                }
                lock.wait()
            }
        }
        // A new connection, opened outside the lock (it reads the file's header and schema).
        return try {
            wrap(opener)
        } catch (e: Exception) {
            synchronized(lock) {
                total--
                lock.notifyAll()
            }
            throw e
        }
    }

    private fun giveBack(conn: SQLiteConnection) {
        synchronized(lock) {
            if (closed) {
                total--
                conn.close()
            } else {
                idle.addLast(conn)
            }
            lock.notifyAll()
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            idle.forEach { it.close() }
            total -= idle.size
            idle.clear()
            lock.notifyAll()
        }
    }

    companion object {
        /** Connections per database: the query running now and up to two the user has typed past. */
        private const val MAX_CONNECTIONS = 3

        private val driver by lazy { BundledSQLiteDriver() }

        /** Opens a pack database read-only. A missing file throws [PackDbException] and is never created. */
        fun open(file: File): PackDb {
            val connect = { driver.open(file.path, SQLITE_OPEN_READONLY) }
            return PackDb(wrap(connect), connect, MAX_CONNECTIONS)
        }

        /** Read-write, one connection: for building test databases only (testFixtures' `createForTest`). */
        internal fun openWritable(file: File): PackDb {
            val connect = { driver.open(file.path, SQLITE_OPEN_READWRITE or SQLITE_OPEN_CREATE) }
            return PackDb(wrap(connect), connect, 1)
        }

        private inline fun <T> wrap(block: () -> T): T = try {
            block()
        } catch (e: PackDbException) {
            throw e
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: RuntimeException) {
            throw PackDbException(e.message, e)
        }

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
