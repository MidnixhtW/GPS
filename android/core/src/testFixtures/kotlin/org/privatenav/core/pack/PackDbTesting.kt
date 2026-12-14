package org.privatenav.core.pack

import java.io.File

/**
 * Test helper (kept out of the APK): creates (or opens) [file] read-write and runs [schemaSql], several statements
 * separated by `;`. `--` comments are dropped first, so a schema's comments must not hold string literals with `--`.
 */
fun PackDb.Companion.createForTest(file: File, schemaSql: String): PackDb {
    val db = openWritable(file)
    try {
        schemaSql.lineSequence().joinToString("\n") { it.substringBefore("--") }
            .split(';').map { it.trim() }.filter { it.isNotEmpty() }
            .forEach { db.exec(it) }
    } catch (e: Exception) {
        db.close()
        throw e
    }
    return db
}
