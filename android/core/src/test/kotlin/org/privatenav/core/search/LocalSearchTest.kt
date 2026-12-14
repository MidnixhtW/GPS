package org.privatenav.core.search

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.privatenav.core.geo.LatLng
import org.privatenav.core.pack.PackDb
import org.privatenav.core.testing.SearchFixtures
import org.privatenav.core.testing.SearchFixtures.ATLANTA
import org.privatenav.core.testing.SearchFixtures.Row
import org.privatenav.core.testing.SearchFixtures.SAVANNAH

class LocalSearchTest {
    @get:Rule val tmp = TemporaryFolder()
    private val opened = mutableListOf<PackDb>()

    private fun db(rows: List<Row> = SearchFixtures.GEORGIA, name: String = "search.sqlite"): PackDb {
        val f = tmp.newFile(name)
        SearchFixtures.write(f, rows)
        return PackDb.open(f).also { opened += it }
    }

    private fun search(vararg dbs: PackDb) = LocalSearch({ dbs.toList() })

    @After fun close() = opened.forEach { it.close() }

    @Test fun findsPoiByName() {
        val r = search(db()).search("piedmont hosp", ATLANTA)
        assertEquals("Piedmont Hospital", r.first().name)
        assertTrue(r.none { it.name == "Piedmont Park" })
    }

    @Test fun nearerWinsForSameName() {
        val s = search(db())
        val nearAtlanta = s.search("123 peachtree st", ATLANTA).first()
        assertEquals("123 Peachtree St NE", nearAtlanta.name)
        assertEquals("123 Peachtree St NE, Atlanta", nearAtlanta.detail)
        val nearSavannah = s.search("123 peachtree st", SAVANNAH).first()
        assertEquals("123 Peachtree St, Savannah", nearSavannah.detail)
    }

    @Test fun houseNumberFilters() {
        val r = search(db()).search("125 peachtree", ATLANTA)
        assertTrue(r.none { it.name.startsWith("123") })
        assertTrue(r.none { it.name.startsWith("200") })
        // A number never hides a street, place or POI: "125 Peachtree" with no such house still offers the street.
        assertEquals("Peachtree St NE", r.first().name)
        // A house number with a letter matches only that house.
        assertEquals("12B Oak Rd", search(opened.first()).search("12b oak", ATLANTA).first().name)
    }

    @Test fun abbreviationMatchesLongForm() {
        val r = search(db()).search("peachtree street", ATLANTA).map { it.name }
        assertTrue(r.toString(), "Peachtree St NE" in r)
        assertTrue(r.toString(), "123 Peachtree St NE" in r)
        // And the short form finds the long one ("st" expands to street).
        assertTrue("Peachtree Street" in search(opened.first()).search("peachtree st", SAVANNAH).map { it.name })
    }

    @Test fun placeOutranksStreetForCityName() {
        val s = search(db())
        assertEquals("Atlanta", s.search("atlanta", ATLANTA).first().name)
        assertEquals("Savannah", s.search("savannah", ATLANTA).first().name)
        assertEquals("Decatur", s.search("decatur", ATLANTA).first().name)
    }

    @Test fun searchesAllPacks() {
        val a = db(SearchFixtures.GEORGIA.filter { it.lat > 33.0 }, "a.sqlite")
        val b = db(SearchFixtures.GEORGIA.filter { it.lat < 33.0 }, "b.sqlite")
        val r = search(a, b).search("peachtree", ATLANTA)
        assertTrue(r.any { it.detail?.endsWith("Savannah") == true })
        assertTrue(r.any { it.detail?.endsWith("Atlanta") == true })
        // Packs overlap at their borders: the same place from two packs shows once.
        val both = search(a, db(SearchFixtures.GEORGIA.filter { it.lat > 33.0 }, "a2.sqlite")).search("piedmont hospital", ATLANTA)
        assertEquals(1, both.count { it.name == "Piedmont Hospital" })
    }

    @Test fun noResultsIsEmpty() {
        val s = search(db())
        assertTrue(s.search("zzzzqx", ATLANTA).isEmpty())
        assertTrue(s.search("", ATLANTA).isEmpty())
        assertTrue(s.search("   ", null).isEmpty())
        assertTrue(s.search("123", ATLANTA).isEmpty())
        assertTrue(LocalSearch({ emptyList() }).search("atlanta", ATLANTA).isEmpty())
    }

    @Test fun detailFormats() {
        val s = search(db())
        assertEquals("123 Peachtree St NE, Atlanta", s.search("123 peachtree st ne", ATLANTA).first().detail)
        assertEquals("Hospital, Atlanta", s.search("piedmont hospital", ATLANTA).first().detail)
        assertEquals("Atlanta", s.search("buckhead", ATLANTA).first().detail)
        // A place that is its own city shows its kind, not its name again.
        assertEquals("City", s.search("atlanta", ATLANTA).first().detail)
        // A street with no city, a POI with no category or city.
        assertEquals(null, s.search("savannah hwy", ATLANTA).first().detail)
        assertEquals(null, s.search("unnamed kiosk", ATLANTA).first().detail)
        assertEquals(LatLng(33.8094, -84.3940), s.search("piedmont hospital", ATLANTA).first().at)
    }

    @Test fun diacriticsMatchEitherWay() {
        val s = search(db())
        assertEquals("Café Señor", s.search("cafe senor", ATLANTA).first().name)
        assertEquals("Café Señor", s.search("Café", ATLANTA).first().name)
    }

    @Test fun limitAndNoPosition() {
        val s = search(db())
        assertEquals(3, s.search("peachtree", null, limit = 3).size)
        assertTrue(s.search("peachtree", null).size <= 10)
    }

    // Review Focus 5: operators, quotes and punctuation give results or nothing, never an SQLite error.
    @Test fun ftsOperatorsNeverThrow() {
        val s = search(db())
        val inputs = listOf(
            "\"", "*", "-", "NEAR", "AND", "(", ")", "NEAR(piedmont hospital)", "piedmont AND -park", "\"piedmont\"",
            "piedmont*", "name:piedmont", "^piedmont", "piedmont OR park", "NOT park", "{name}: x", "'; DROP TABLE entries; --",
            "a\"b", "%", "_", "\\", "\u0000", "🙂", "東京", "a+b", "123 ((", "NEAR/2",
        )
        for (raw in inputs) s.search(raw, ATLANTA)
        // Operators are plain words: "near" is then a word no row has, so nothing, not an error.
        assertTrue(s.search("NEAR(piedmont hospital)", ATLANTA).isEmpty())
        assertEquals("Piedmont Hospital", s.search("(piedmont hospital)", ATLANTA).first().name)
        assertEquals("Piedmont Hospital", s.search("\"piedmont\" \"hospital\"", ATLANTA).first().name)
    }

    @Test fun aBrokenDatabaseIsSkipped() {
        val bad = tmp.newFile("bad.sqlite").apply { writeBytes("SQLite format 3\u0000".encodeToByteArray() + ByteArray(4096) { 7 }) }
        val broken = PackDb.open(bad).also { opened += it }
        val r = search(broken, db()).search("piedmont hospital", ATLANTA)
        assertEquals("Piedmont Hospital", r.first().name)
    }
}
