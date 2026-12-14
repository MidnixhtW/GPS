package org.privatenav.core.pack

import java.io.File

/**
 * The install-time check of a pack database (spec §7.2: the previous version is kept until the new one "has opened
 * every database"). It opens the file read-only, runs SQLite's `quick_check` over every page, reads every column the
 * app uses from each table of `packs/schema/<role>.sql`, and for search runs one MATCH, which reads the FTS index.
 */
object PackDbCheck {
    val ROLES: Set<String> = setOf("search", "data")

    private val QUERIES = mapOf(
        "search" to listOf(
            "SELECT k, v FROM meta LIMIT 1",
            "SELECT id, name, housenumber, street, city, kind, category, lat, lon, weight, alt FROM entries LIMIT 1",
            "SELECT short, long FROM abbreviations LIMIT 1",
            // Two letters: read through the 2-letter prefix index (a one-letter prefix scans every term; P3 R2).
            "SELECT rowid, bm25(entries_fts, 10, 4, 2, 3) FROM entries_fts WHERE entries_fts MATCH '\"aa\"*' LIMIT 1",
        ),
        "data" to listOf(
            "SELECT k, v FROM meta LIMIT 1",
            "SELECT key, way_id, idx, edge_id, road_class, tile_x, tile_y, shape FROM segments LIMIT 1",
            "SELECT tile_x, tile_y, key FROM segment_tiles LIMIT 1",
            "SELECT id, k, lat, lon, n, m, s, d, tile_x, tile_y FROM places LIMIT 1",
        ),
    )

    /** True when [file] opens as a sound database of [role]; false for a missing, damaged or wrongly built file. */
    fun ok(file: File, role: String): Boolean {
        val queries = QUERIES[role] ?: throw IllegalArgumentException("not a pack database role: $role")
        if (!file.isFile) return false
        return try {
            PackDb.open(file).use { db ->
                val check = db.query("PRAGMA quick_check(1)") { it.getText(0) }
                check == listOf("ok") && queries.all { q -> db.query(q) { }.let { true } }
            }
        } catch (_: PackDbException) {
            false
        }
    }
}
