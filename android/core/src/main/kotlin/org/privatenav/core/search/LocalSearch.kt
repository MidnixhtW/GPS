package org.privatenav.core.search

import org.privatenav.core.geo.Geo
import org.privatenav.core.geo.LatLng
import org.privatenav.core.pack.PackDb
import org.privatenav.core.pack.PackDbException
import java.util.Collections
import java.util.Locale
import java.util.WeakHashMap
import kotlin.math.ln

/**
 * Search in every installed pack's search.sqlite (spec §7.6). Nothing leaves the phone: [near], the phone's position,
 * is used only to rank results here. The top 200 FTS candidates of each pack are rescored as
 * `bm25 + KIND_WEIGHT + DISTANCE_WEIGHT · ln(1 + km) − WEIGHT_FACTOR · weight`, lower is better (plus
 * [HOUSE_NUMBER_WEIGHT] for an address whose typed house number matched). `weight` (0 to 1) is the pipeline's place
 * weight from type and population, so a large city can outrank a nearer hamlet of the same name (P3 review M8).
 * With no house number typed, plain address rows (named "{housenumber} {street}", or not named) rank after all other
 * rows (P4 fix round 2), so a street's houses never outrank or crowd out the street. A named building ranks by score,
 * as a POI does (P4 re-review 2).
 */
class LocalSearch(
    private val dbs: () -> List<PackDb>,
    /**
     * Told of every SQL error: a pack that can't be read, or a query the schema can't answer. That pack then gives no
     * results and the others still answer. Tests fail on any call they don't expect, so an error never hides as "no
     * results".
     */
    private val onError: (PackDb, PackDbException) -> Unit = { _, _ -> },
) {
    private val abbreviations: MutableMap<PackDb, Map<String, String>> = Collections.synchronizedMap(WeakHashMap())

    /** [tier] 1: a plain address row when no house number was typed; it sorts after everything else. */
    private class Candidate(val result: SearchResult, val score: Double, val weight: Double, val tier: Int = 0)

    /**
     * The best [limit] results for [raw]. [cancelled] is checked before each pack: a superseded search (the user typed
     * on) stops there and returns nothing, instead of querying the remaining packs.
     */
    fun search(raw: String, near: LatLng?, limit: Int = 10, cancelled: () -> Boolean = { false }): List<SearchResult> {
        val q = SearchQuery.parse(raw)
        if (q.words.isEmpty() || limit <= 0) return emptyList()
        val found = ArrayList<Candidate>()
        for (db in dbs()) {
            if (cancelled()) return emptyList()
            found += candidates(db, q, near)
        }
        if (cancelled()) return emptyList()
        val all = found
            .sortedWith(compareBy<Candidate> { it.tier }.thenBy { it.score }.thenByDescending { it.weight })
        // Packs overlap along their borders: the same place from two packs is shown once.
        val out = ArrayList<SearchResult>(limit)
        for (c in all) {
            if (out.size >= limit) break
            if (out.none { it.name == c.result.name && it.detail == c.result.detail && Geo.distanceM(it.at, c.result.at) < SAME_PLACE_M }) {
                out += c.result
            }
        }
        return out
    }

    /** One pack's candidates; a pack whose database can't be read gives none rather than failing the search. */
    private fun candidates(db: PackDb, q: ParsedQuery, near: LatLng?): List<Candidate> = try {
        val match = SearchQuery.match(q, abbreviationsOf(db)) ?: return emptyList()
        // House numbers filter address rows only, so "125 Peachtree" with no such house still offers the street.
        val numbers = q.numbers
        val numberFilter = if (numbers.isEmpty()) {
            ""
        } else {
            " AND (e.kind != 'address' OR lower(e.housenumber) IN (${numbers.joinToString(",") { "?" }}))"
        }
        // With no house number typed, plain address rows come after every other row, both in the candidate cut and in
        // the result: a long street's hundreds of houses can't outrank or crowd out the street itself (controller
        // ruling, P4 fix round 2). They still fill the list after it. A named building is not plain: it ranks by score
        // like a POI, so one next to the phone beats a same-named street far away (P4 re-review 2). [isPlainAddress]
        // is the same test in Kotlin.
        val order = if (numbers.isEmpty()) "$PLAIN_ADDRESS_SQL, rank" else "rank"
        db.query(
            "SELECT e.name, e.housenumber, e.street, e.city, e.kind, e.category, e.lat, e.lon, e.weight, " +
                "bm25(entries_fts, 10, 4, 2, 3) AS rank " +
                "FROM entries_fts JOIN entries e ON e.id = entries_fts.rowid " +
                "WHERE entries_fts MATCH ?$numberFilter AND e.lat IS NOT NULL AND e.lon IS NOT NULL " +
                "ORDER BY $order LIMIT $CANDIDATES",
            listOf<Any?>(match) + numbers,
        ) { st ->
            fun text(i: Int) = if (st.isNull(i)) null else st.getText(i).takeIf { it.isNotBlank() }
            val housenumber = text(1)
            val street = text(2)
            val city = text(3)
            val kind = text(4) ?: ""
            val at = LatLng(st.getDouble(6), st.getDouble(7))
            val name = text(0) ?: listOfNotNull(housenumber, street).joinToString(" ").ifEmpty { null }
            if (name == null) {
                null
            } else {
                val km = near?.let { Geo.distanceM(it, at) / 1000.0 } ?: 0.0
                // The filter above leaves only addresses whose number was typed: they come before the bare street.
                val house = if (kind == "address" && numbers.isNotEmpty()) HOUSE_NUMBER_WEIGHT else 0.0
                val weight = if (st.isNull(8)) 0.0 else st.getDouble(8).coerceIn(0.0, 1.0)
                val score = st.getDouble(9) + (KIND_WEIGHT[kind] ?: 0.0) + house + DISTANCE_WEIGHT * ln(1 + km) -
                    WEIGHT_FACTOR * weight
                val tier = if (numbers.isEmpty() && isPlainAddress(kind, text(0), housenumber, street)) 1 else 0
                Candidate(SearchResult(name, detail(name, kind, housenumber, street, city, text(5)), at), score, weight, tier)
            }
        }.filterNotNull()
    } catch (e: PackDbException) {
        onError(db, e)
        emptyList()
    } catch (_: IllegalStateException) {
        // Closed under us: the pack was replaced or deleted while this search ran.
        emptyList()
    }

    /** The pack's abbreviation table (short → long), read once per database. */
    private fun abbreviationsOf(db: PackDb): Map<String, String> = abbreviations.getOrPut(db) {
        db.query("SELECT short, long FROM abbreviations") { st ->
            if (st.isNull(0) || st.isNull(1)) null else st.getText(0).lowercase(Locale.ROOT) to st.getText(1).lowercase(Locale.ROOT)
        }.filterNotNull().toMap()
    }

    companion object {
        val KIND_WEIGHT: Map<String, Double> = mapOf("place" to -2.0, "poi" to -1.0, "address" to -0.5, "street" to 0.0)
        const val DISTANCE_WEIGHT = 0.8

        /** How much a row's weight (0 to 1, places only) lowers its score. */
        const val WEIGHT_FACTOR = 2.0

        /** Added for an address whose house number was typed (and matched), so "123 Peachtree St" is that house. */
        const val HOUSE_NUMBER_WEIGHT = -2.0
        private const val CANDIDATES = 200

        /** SQL for [isPlainAddress] over `entries e`: 1 for a plain address, else 0. */
        private const val PLAIN_ADDRESS_SQL = "(e.kind = 'address' AND (e.name IS NULL OR trim(e.name) = '' OR " +
            "lower(trim(e.name)) = lower(coalesce(e.housenumber, '') || ' ' || coalesce(e.street, ''))))"

        /**
         * An address row whose name is only "{housenumber} {street}" (ASCII case aside), or that has no name: the pipeline
         * names plain addresses that way. A named building ("South Tower") is not plain.
         */
        fun isPlainAddress(kind: String, name: String?, housenumber: String?, street: String?): Boolean {
            if (kind != "address") return false
            val n = name?.trim().orEmpty()
            return n.isEmpty() || asciiLower(n) == asciiLower("${housenumber.orEmpty()} ${street.orEmpty()}")
        }

        /** Lowercases A-Z only, as SQLite's lower() does, so [isPlainAddress] and [PLAIN_ADDRESS_SQL] agree. */
        private fun asciiLower(s: String): String = String(CharArray(s.length) { i -> s[i].let { if (it in 'A'..'Z') it + 32 else it } })
        private const val SAME_PLACE_M = 100.0

        /**
         * "{housenumber} {street}, {city}" for addresses (the city alone when the name already is "{housenumber}
         * {street}", as the pipeline names plain addresses), the city alone for places (their kind when the place is its
         * own city), "{category}, {city}" otherwise ("Street" when a street has no category). Missing parts are left
         * out; null when nothing is left.
         */
        fun detail(name: String, kind: String, housenumber: String?, street: String?, city: String?, category: String?): String? {
            val parts = when (kind) {
                "address" -> {
                    val line = listOfNotNull(housenumber, street).joinToString(" ").ifEmpty { null }
                    listOf(line?.takeUnless { it.equals(name.trim(), ignoreCase = true) }, city)
                }
                "place" -> listOf(if (city == null || city.equals(name, ignoreCase = true)) category else city)
                // The mockup's street rows read "Street, Atlanta"; the pipeline may leave their category empty.
                "street" -> listOf(category ?: "Street", city)
                else -> listOf(category, city)
            }
            return parts.filterNotNull().filter { it.isNotBlank() }.joinToString(", ").ifEmpty { null }
        }
    }
}
