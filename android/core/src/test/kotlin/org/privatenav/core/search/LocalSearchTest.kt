package org.privatenav.core.search

import org.privatenav.core.pack.createForTest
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

    /** Every error LocalSearch reports; a test that expects none fails on any (P3 review I2). */
    private val errors = mutableListOf<Exception>()
    private var errorsExpected = false

    private fun search(vararg dbs: PackDb) = LocalSearch({ dbs.toList() }) { _, e -> errors += e }

    @After fun close() {
        opened.forEach { it.close() }
        if (!errorsExpected) assertEquals("no SQL error may be swallowed", emptyList<Exception>(), errors)
    }

    /**
     * Controller ruling (P4 fix round 2): a long street with hundreds of plain addresses, as Georgia's are. With no
     * house number typed, the addresses never outrank the street nor crowd it out of the candidates; with one, that
     * house comes first.
     */
    private fun longStreet(): PackDb {
        val street = Row("South Ave", "street", 33.7500, -84.3850, city = "Atlanta", category = "Street", street = "South Ave",
            alt = "south avenue s ave")
        // 300 houses along it, many nearer the phone than the street's middle point.
        val houses = (1..300).map { i ->
            val n = 100 + 2 * i
            Row("$n South Ave", "address", 33.7500, -84.3990 + i * 0.00005, city = "Atlanta", housenumber = "$n",
                street = "South Ave", alt = "south avenue s ave")
        }
        val house123 = Row("123 South Ave", "address", 33.7501, -84.3875, city = "Atlanta", housenumber = "123",
            street = "South Ave", alt = "south avenue s ave")
        val building = Row("South Tower", "address", 33.7502, -84.3860, city = "Atlanta", housenumber = "500",
            street = "South Ave")
        return db(houses + house123 + building + street + SearchFixtures.GEORGIA, "long.sqlite")
    }

    @Test fun streetBeatsItsAddressesWithoutANumber() {
        val near = LatLng(33.7500, -84.3990) // at the first houses, 1.3 km from the street's middle
        val r = search(longStreet()).search("south ave", near)
        val names = r.map { it.name }
        // The street comes before every plain address. The named building "South Tower" on South Ave is not plain
        // (P4 re-review 2): it ranks by score, as a POI there would, and here that puts it first.
        val firstPlain = names.indexOfFirst { Regex("""\d+ South Ave""").matches(it) }
        assertTrue(names.toString(), "South Ave" in names && names.indexOf("South Ave") < firstPlain)
        assertTrue(names.toString(), names.indexOf("South Ave") <= 1)
        // A named building with an address is still found by its name.
        assertEquals("South Tower", search(opened.last()).search("south tower", near).first().name)
    }

    /**
     * P4 re-review 2 Minor: only plain addresses (name = "{housenumber} {street}") rank after other rows. A named
     * building next to the phone ranks by score, as a POI does, so it beats a same-named street 300 km away.
     */
    @Test fun nearbyNamedBuildingBeatsAFarSameNamedStreet() {
        val near = LatLng(33.7860, -84.3830) // Midtown Atlanta
        val building = Row("Colony Square", "address", 33.7862, -84.3832, city = "Atlanta", housenumber = "1197",
            street = "Peachtree St NE")
        val farStreet = Row("Colony Square Dr", "street", 31.0800, -81.4200, city = "Brunswick", category = "Street",
            street = "Colony Square Dr", alt = "colony square drive")
        val r = search(db(listOf(farStreet, building) + SearchFixtures.GEORGIA, "colony.sqlite")).search("colony square", near)
        assertEquals(r.map { it.name }.toString(), "Colony Square", r.first().name)
    }

    @Test fun typedHouseNumberFindsThatHouse() {
        val r = search(longStreet()).search("123 south ave", LatLng(33.7500, -84.3990))
        assertEquals("123 South Ave", r.first().name)
    }

    @Test fun findsPoiByName() {
        val r = search(db()).search("piedmont hosp", ATLANTA)
        assertEquals("Piedmont Hospital", r.first().name)
        assertTrue(r.none { it.name == "Piedmont Park" })
    }

    @Test fun nearerWinsForSameName() {
        val s = search(db())
        val nearAtlanta = s.search("123 peachtree st", ATLANTA).first()
        assertEquals("123 Peachtree St NE", nearAtlanta.name)
        // An address named by its number and street doesn't repeat them under the name (P4 ruling).
        assertEquals("Atlanta", nearAtlanta.detail)
        val nearSavannah = s.search("123 peachtree st", SAVANNAH).first()
        assertEquals("123 Peachtree St", nearSavannah.name)
        assertEquals("Savannah", nearSavannah.detail)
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

    // P3 review M6: road numbers. The pipeline writes "i75", "highway78" and the like into alt (search_index.ref_forms).
    @Test fun roadNumbersFindTheRoad() {
        val rows = SearchFixtures.GEORGIA + listOf(
            Row("I-75", "street", 33.80, -84.40, city = "Atlanta", street = "I-75", alt = "i 75 i75 interstate 75 interstate75"),
            Row("I-85", "street", 33.80, -84.38, city = "Atlanta", street = "I-85", alt = "i 85 i85 interstate 85 interstate85"),
            Row(
                "Stone Mountain Fwy", "street", 33.81, -84.25, city = "Atlanta", street = "Stone Mountain Fwy",
                alt = "stone mountain freeway us78 us 78 highway 78 highway78 hwy78",
            ),
            Row(
                "Lawrenceville Hwy", "street", 33.82, -84.25, city = "Atlanta", street = "Lawrenceville Hwy",
                alt = "lawrenceville highway us29 us 29 highway 29 highway29 hwy29",
            ),
        )
        val s = search(db(rows))
        assertEquals("I-75", s.search("I-75", ATLANTA).first().name)
        assertEquals("I-85", s.search("i 85", ATLANTA).first().name)
        assertEquals("I-75", s.search("i75", ATLANTA).first().name)
        assertEquals("Stone Mountain Fwy", s.search("Highway 78", ATLANTA).first().name)
        assertEquals("Stone Mountain Fwy", s.search("hwy 78", ATLANTA).first().name)
        assertEquals("Lawrenceville Hwy", s.search("US 29", ATLANTA).first().name)
    }

    // P3 review M8: weight (place type and population) is part of the score, so a large city can outrank a nearer
    // small place of the same name; distance still wins when the small place is close.
    @Test fun weightLiftsALargeCity() {
        val rows = listOf(
            Row("Athens", "place", 33.9519, -83.3576, city = "Athens", category = "City", weight = 0.95),
            Row("Athens", "place", 33.55, -84.15, city = "Athens", category = "Hamlet", weight = 0.15),
        )
        val s = search(db(rows))
        assertEquals("City", s.search("athens", ATLANTA).first().detail) // the hamlet is ~45 km nearer, the city wins
        assertEquals("Hamlet", s.search("athens", LatLng(33.56, -84.15)).first().detail) // a kilometre away: the hamlet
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
        assertEquals("Atlanta", s.search("123 peachtree st ne", ATLANTA).first().detail)
        // A named building keeps its address beside its name.
        assertEquals("300 Mid St, Atlanta", LocalSearch.detail("Grid Tower", "address", "300", "Mid St", "Atlanta", null))
        assertEquals("Atlanta", LocalSearch.detail("300 mid st", "address", "300", "Mid St", "Atlanta", null))
        assertEquals("Hospital, Atlanta", s.search("piedmont hospital", ATLANTA).first().detail)
        assertEquals("Atlanta", s.search("buckhead", ATLANTA).first().detail)
        // A place that is its own city shows its kind, not its name again.
        assertEquals("City", s.search("atlanta", ATLANTA).first().detail)
        // A street with no category is a "Street" (the mockup's "Street, Atlanta"); a POI with no category or city.
        assertEquals("Street", s.search("savannah hwy", ATLANTA).first().detail)
        assertEquals("Street, Atlanta", s.search("ponce de leon ave", ATLANTA).first { it.name == "Ponce de Leon Ave" }.detail)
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
        for (raw in inputs) {
            s.search(raw, ATLANTA)
            assertEquals(raw, emptyList<Exception>(), errors)
        }
        // Operators are plain words: "near" is then a word no row has, so nothing, not an error.
        assertTrue(s.search("NEAR(piedmont hospital)", ATLANTA).isEmpty())
        assertEquals("Piedmont Hospital", s.search("(piedmont hospital)", ATLANTA).first().name)
        assertEquals("Piedmont Hospital", s.search("\"piedmont\" \"hospital\"", ATLANTA).first().name)
    }

    /** A query the schema can't answer is an error the caller sees, not "no results". */
    @Test fun aWrongSchemaIsReported() {
        errorsExpected = true
        val f = tmp.newFile("old.sqlite")
        PackDb.createForTest(f, "CREATE TABLE meta(k, v); CREATE TABLE abbreviations(short, long); CREATE TABLE entries(id INTEGER PRIMARY KEY, name);").close()
        val r = search(PackDb.open(f).also { opened += it }).search("piedmont", ATLANTA)
        assertTrue(r.isEmpty())
        assertEquals(1, errors.size)
    }

    @Test fun aClosedDatabaseIsSkippedQuietly() {
        val d = db()
        d.close()
        assertTrue(search(d).search("piedmont", ATLANTA).isEmpty())
    }

    @Test fun oneLetterFindsWordsNotPrefixes() {
        val s = search(db())
        assertTrue(s.search("p", ATLANTA).none { it.name.startsWith("Piedmont") })
        assertEquals("Piedmont Hospital", s.search("pi hosp", ATLANTA).first().name)
    }

    @Test fun aCancelledSearchStopsBeforeTheNextPack() {
        var asked = 0
        val a = db(name = "a.sqlite")
        val s = LocalSearch({ listOf(a, a, a) }) { _, e -> errors += e }
        assertTrue(s.search("piedmont", ATLANTA, cancelled = { asked++ > 0 }).isEmpty())
        assertTrue("checked once per pack at most", asked <= 3)
    }

    @Test fun aBrokenDatabaseIsSkipped() {
        val bad = tmp.newFile("bad.sqlite").apply { writeBytes("SQLite format 3\u0000".encodeToByteArray() + ByteArray(4096) { 7 }) }
        val broken = PackDb.open(bad).also { opened += it }
        errorsExpected = true
        val r = search(broken, db()).search("piedmont hospital", ATLANTA)
        assertEquals("Piedmont Hospital", r.first().name)
        assertEquals("the broken pack is reported, not silently empty", 1, errors.size)
    }

    @Test fun plainAddressFoldsAsciiCaseOnlyLikeSqlite() {
        // SQLite's lower() folds ASCII only; the Kotlin test must agree, or the candidate cut and the sort disagree.
        org.junit.Assert.assertTrue(LocalSearch.isPlainAddress("address", "123 MAIN st", "123", "Main St"))
        org.junit.Assert.assertFalse(LocalSearch.isPlainAddress("address", "12 ÉCOLE St", "12", "école St"))
        org.junit.Assert.assertTrue(LocalSearch.isPlainAddress("address", "12 École ST", "12", "École St"))
    }
}
