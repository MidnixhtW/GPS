package org.privatenav.core.testing

import org.privatenav.core.pack.createForTest
import org.privatenav.core.pack.PackDb
import java.io.File

/** Hand-written search.sqlite files for tests, built from the shared `packs/schema/search.sql`. */
object SearchFixtures {
    data class Row(
        val name: String,
        val kind: String,
        val lat: Double,
        val lon: Double,
        val city: String? = null,
        val category: String? = null,
        val housenumber: String? = null,
        val street: String? = null,
        val alt: String? = null,
        val weight: Double = 0.0,
    )

    val schema: String by lazy {
        SearchFixtures::class.java.getResourceAsStream("/pack-fixtures/search.sql")!!.use { it.readBytes().decodeToString() }
    }

    val ABBREVIATIONS = mapOf(
        "st" to "street", "rd" to "road", "ave" to "avenue", "blvd" to "boulevard", "dr" to "drive", "hwy" to "highway",
        "ne" to "northeast", "nw" to "northwest", "se" to "southeast", "sw" to "southwest", "n" to "north", "s" to "south",
    )

    /** Writes [rows] (ids in order from 1) and the abbreviations to a new database at [file], then closes it. */
    fun write(file: File, rows: List<Row>, abbreviations: Map<String, String> = ABBREVIATIONS) {
        PackDb.createForTest(file, schema).use { db ->
            db.exec("INSERT INTO meta(k, v) VALUES ('format', '1')")
            abbreviations.forEach { (s, l) -> db.exec("INSERT INTO abbreviations(short, long) VALUES (?, ?)", listOf(s, l)) }
            rows.forEachIndexed { i, r ->
                db.exec(
                    "INSERT INTO entries(id, name, housenumber, street, city, kind, category, lat, lon, weight, alt) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    listOf(i + 1L, r.name, r.housenumber, r.street, r.city, r.kind, r.category, r.lat, r.lon, r.weight, r.alt),
                )
            }
            db.exec("INSERT INTO entries_fts(entries_fts) VALUES ('rebuild')")
        }
    }

    val ATLANTA = org.privatenav.core.geo.LatLng(33.749, -84.388)
    val SAVANNAH = org.privatenav.core.geo.LatLng(32.0809, -81.0912)

    /** About 40 Georgia rows: places, POIs, addresses and streets around Atlanta, Decatur and Savannah. */
    val GEORGIA: List<Row> = listOf(
        Row("Atlanta", "place", 33.749, -84.388, city = "Atlanta", category = "City", weight = 1.0),
        Row("Decatur", "place", 33.7748, -84.2963, city = "Decatur", category = "City", weight = 0.6),
        Row("Savannah", "place", 32.0809, -81.0912, city = "Savannah", category = "City", weight = 0.9),
        Row("Buckhead", "place", 33.8384, -84.3797, city = "Atlanta", category = "Neighborhood", weight = 0.3),
        Row("Marietta", "place", 33.9526, -84.5499, city = "Marietta", category = "City", weight = 0.5),
        Row("Athens", "place", 33.9519, -83.3576, city = "Athens", category = "City", weight = 0.6),
        Row("Macon", "place", 32.8407, -83.6324, city = "Macon", category = "City", weight = 0.6),
        Row("Piedmont Hospital", "poi", 33.8094, -84.3940, city = "Atlanta", category = "Hospital"),
        Row("Piedmont Park", "poi", 33.7851, -84.3733, city = "Atlanta", category = "Park"),
        Row("Piedmont Avenue Pharmacy", "poi", 33.7800, -84.3800, city = "Atlanta", category = "Pharmacy"),
        Row("Hartsfield-Jackson Atlanta International Airport", "poi", 33.6407, -84.4277, city = "Atlanta", category = "Airport"),
        Row("Atlanta Botanical Garden", "poi", 33.7900, -84.3730, city = "Atlanta", category = "Garden"),
        Row("Georgia Aquarium", "poi", 33.7634, -84.3951, city = "Atlanta", category = "Aquarium"),
        Row("Fox Theatre", "poi", 33.7725, -84.3857, city = "Atlanta", category = "Theatre"),
        Row("Atlanta Bread", "poi", 32.0200, -81.1100, city = "Savannah", category = "Restaurant"),
        Row("Café Señor", "poi", 33.7700, -84.2950, city = "Decatur", category = "Cafe"),
        Row("Decatur Square", "poi", 33.7745, -84.2963, city = "Decatur", category = "Square"),
        Row("Forsyth Park", "poi", 32.0674, -81.0958, city = "Savannah", category = "Park"),
        Row("Savannah Station", "poi", 32.0846, -81.1360, city = "Savannah", category = "Station"),
        Row("Emory University Hospital", "poi", 33.7930, -84.3200, city = "Atlanta", category = "Hospital"),
        Row(
            "123 Peachtree St NE", "address", 33.7590, -84.3870, city = "Atlanta", housenumber = "123",
            street = "Peachtree St NE", alt = "peachtree street northeast",
        ),
        Row(
            "123 Peachtree St", "address", 32.0700, -81.1000, city = "Savannah", housenumber = "123",
            street = "Peachtree St", alt = "peachtree street",
        ),
        Row(
            "200 Peachtree St NE", "address", 33.7600, -84.3865, city = "Atlanta", housenumber = "200",
            street = "Peachtree St NE", alt = "peachtree street northeast",
        ),
        Row(
            "12B Oak Rd", "address", 33.7700, -84.3000, city = "Decatur", housenumber = "12B",
            street = "Oak Rd", alt = "oak road",
        ),
        Row(
            "450 Atlanta Ave SE", "address", 33.7350, -84.3700, city = "Atlanta", housenumber = "450",
            street = "Atlanta Ave SE", alt = "atlanta avenue southeast",
        ),
        Row(
            "10 Ponce de Leon Ave", "address", 33.7726, -84.3650, city = "Atlanta", housenumber = "10",
            street = "Ponce de Leon Ave", alt = "ponce de leon avenue",
        ),
        Row("Peachtree St NE", "street", 33.7700, -84.3850, city = "Atlanta", street = "Peachtree St NE", alt = "peachtree street northeast"),
        Row("Peachtree Street", "street", 32.0700, -81.1000, city = "Savannah", street = "Peachtree Street", alt = "peachtree st"),
        Row("Peachtree Rd NE", "street", 33.8300, -84.3800, city = "Atlanta", street = "Peachtree Rd NE", alt = "peachtree road northeast"),
        Row("Atlanta Ave SE", "street", 33.7350, -84.3700, city = "Atlanta", street = "Atlanta Ave SE", alt = "atlanta avenue southeast"),
        Row("Atlanta Hwy", "street", 33.9400, -83.4300, city = "Athens", street = "Atlanta Hwy", alt = "atlanta highway"),
        Row("Ponce de Leon Ave", "street", 33.7726, -84.3600, city = "Atlanta", street = "Ponce de Leon Ave", alt = "ponce de leon avenue"),
        Row("Oak Rd", "street", 33.7700, -84.3000, city = "Decatur", street = "Oak Rd", alt = "oak road"),
        Row("Decatur St SE", "street", 33.7530, -84.3800, city = "Atlanta", street = "Decatur St SE", alt = "decatur street southeast"),
        Row("Savannah Hwy", "street", 32.5000, -81.5000, city = null, street = "Savannah Hwy", alt = "savannah highway"),
        Row("Bull St", "street", 32.0750, -81.0950, city = "Savannah", street = "Bull St", alt = "bull street"),
        Row("Broughton St", "street", 32.0790, -81.0910, city = "Savannah", street = "Broughton St", alt = "broughton street"),
        Row("Marietta St NW", "street", 33.7600, -84.3950, city = "Atlanta", street = "Marietta St NW", alt = "marietta street northwest"),
        Row("Piedmont Ave NE", "street", 33.7800, -84.3800, city = "Atlanta", street = "Piedmont Ave NE", alt = "piedmont avenue northeast"),
        Row("Unnamed Kiosk", "poi", 33.7500, -84.3900, city = null, category = null),
    )
}
