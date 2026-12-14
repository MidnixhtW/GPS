package org.privatenav.core.search

import org.privatenav.core.pack.createForTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.privatenav.core.pack.PackDb

class SearchQueryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val abbr = mapOf("st" to "street", "ne" to "northeast")

    @Test fun lowercasesAndStripsDiacritics() {
        assertEquals(listOf("cafe", "senor"), SearchQuery.parse("Café Señor").words)
        assertEquals(listOf("muller", "strasse"), SearchQuery.parse("MÜLLER-Strasse").words)
    }

    @Test fun numbersSeparated() {
        val q = SearchQuery.parse("123 Peachtree St")
        assertEquals(listOf("123"), q.numbers)
        assertEquals(listOf("peachtree", "st"), q.words)
        assertEquals(listOf("12b"), SearchQuery.parse("12B Oak").numbers)
        assertEquals(listOf("i75"), SearchQuery.parse("I75").words)
    }

    @Test fun abbreviationExpands() {
        assertEquals("(\"st\"* OR \"street\"*)", SearchQuery.match(ParsedQuery(listOf("st"), emptyList()), abbr))
        assertEquals("\"peachtree\"* AND (\"st\"* OR \"street\"*)", SearchQuery.match(SearchQuery.parse("123 Peachtree St"), abbr))
    }

    // P3 review I3: the schema's prefix index is '2 3 4', so a one-letter prefix would scan every term with that letter.
    @Test fun oneLetterWordsAreExactTerms() {
        assertEquals("\"a\"", SearchQuery.match(SearchQuery.parse("a"), abbr))
        assertEquals("\"i\" AND \"peachtree\"*", SearchQuery.match(SearchQuery.parse("I Peachtree"), abbr))
        // A one-letter abbreviation stays exact; its long form keeps its prefix.
        assertEquals("(\"n\" OR \"north\"*) AND \"main\"*", SearchQuery.match(SearchQuery.parse("N Main"), mapOf("n" to "north")))
        assertEquals("\"ab\"*", SearchQuery.match(SearchQuery.parse("ab"), abbr))
        // One letter outside the Basic Multilingual Plane is still one letter.
        assertEquals("\"\uD840\uDC00\"", SearchQuery.match(ParsedQuery(listOf("\uD840\uDC00"), emptyList()), emptyMap()))
    }

    // P3 review M6: a word followed by a number also matches them written together ("highway78", "i75"), which the
    // pipeline writes into alt; the number still filters house numbers.
    @Test fun roadNumbersJoinTheWordBefore() {
        val q = SearchQuery.parse("Highway 78")
        assertEquals(listOf("78"), q.numbers)
        assertEquals("(\"highway\"* OR \"highway78\"*)", SearchQuery.match(q, abbr))
        assertEquals("(\"i\" OR \"interstate\"* OR \"i75\"*)", SearchQuery.match(SearchQuery.parse("I-75"), mapOf("i" to "interstate")))
        assertEquals("(\"hwy\"* OR \"highway\"* OR \"hwy78\"*) AND \"decatur\"*", SearchQuery.match(SearchQuery.parse("hwy 78 decatur"), mapOf("hwy" to "highway")))
        // A house number before the street joins nothing.
        assertEquals("\"peachtree\"* AND (\"st\"* OR \"street\"*)", SearchQuery.match(SearchQuery.parse("123 Peachtree St"), abbr))
        assertEquals(listOf("i75"), SearchQuery.parse("I 75").joined.values.toList())
    }

    @Test fun ftsOperatorsAreEscaped() {
        val db = PackDb.createForTest(tmp.newFile("s.sqlite"), schema())
        db.exec("INSERT INTO entries(id, name, street, city, alt, kind) VALUES (1, 'near a b', 'and', 'quoted', 'x', 'poi')")
        db.exec("INSERT INTO entries_fts(entries_fts) VALUES ('rebuild')")
        val inputs = listOf(
            "NEAR(a b)", "a AND -b", "\"quoted\"", "*", "(", "a:b", "^x", "a OR b", "NOT a", "a\"b", "\"", "-", "))((",
            "name:near", "{name street}: a", "a + b", "'", "a''b", "NEAR", "AND", "OR", "NOT", "near/3", "a* b*", "\u0000",
        )
        for (raw in inputs) {
            val m = SearchQuery.match(SearchQuery.parse(raw), abbr) ?: continue
            // Throws on a syntax error: FTS5 must take every built string as plain terms.
            db.query("SELECT rowid FROM entries_fts WHERE entries_fts MATCH ?", listOf(m)) { it.getLong(0) }
        }
        assertEquals(listOf(1L), db.query("SELECT rowid FROM entries_fts WHERE entries_fts MATCH ?", listOf(SearchQuery.match(SearchQuery.parse("NEAR(a b)"), abbr)!!)) { it.getLong(0) })
        assertNull(SearchQuery.match(SearchQuery.parse("*"), abbr))
        assertNull(SearchQuery.match(SearchQuery.parse("("), abbr))
        // A quote inside a term (not possible from parse, but match is public) is doubled.
        assertEquals("\"a\"\"b\"*", SearchQuery.match(ParsedQuery(listOf("a\"b"), emptyList()), emptyMap()))
        db.query("SELECT rowid FROM entries_fts WHERE entries_fts MATCH ?", listOf("\"a\"\"b\"*")) { it.getLong(0) }
        db.close()
    }

    @Test fun emptyGivesNull() {
        assertNull(SearchQuery.match(SearchQuery.parse(""), abbr))
        assertNull(SearchQuery.match(SearchQuery.parse("   ,;  "), abbr))
        // Numbers alone filter house numbers; they are never FTS terms.
        assertNull(SearchQuery.match(SearchQuery.parse("123"), abbr))
    }

    @Test fun longInputIsCapped() {
        val q = SearchQuery.parse((1..50).joinToString(" ") { "w$it" })
        assertEquals(SearchQuery.MAX_TERMS, q.words.size)
    }

    private fun schema() = SearchQueryTest::class.java.getResourceAsStream("/pack/search.sql")!!.use { it.readBytes().decodeToString() }
}
