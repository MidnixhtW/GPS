package org.privatenav.core.search

import java.text.Normalizer
import java.util.Locale

/** A search box input split into words (matched in FTS) and house numbers (filtered, never matched). */
data class ParsedQuery(val words: List<String>, val numbers: List<String>)

/**
 * Turns what was typed into a safe FTS5 MATCH string (spec §7.6). Every term is quoted, so FTS5 operators and syntax
 * (`NEAR`, `AND`, `-`, `*`, `"`, `(`, `:`, `^`) typed by the user are plain text and never an SQLite error.
 */
object SearchQuery {
    /** More terms than this are dropped: no real place needs them, and each one costs an FTS lookup. */
    const val MAX_TERMS = 10

    /** Longer tokens are cut; FTS5 prefix lookups on huge tokens find nothing anyway. */
    private const val MAX_TOKEN = 64

    private val MARKS = Regex("\\p{M}+")
    private val SEPARATORS = Regex("[^\\p{L}\\p{N}]+")
    private val NUMBER = Regex("\\d+\\p{L}?")

    /** Lowercase, NFKD with diacritics removed, split on anything not a letter or digit. "12b" counts as a number. */
    fun parse(raw: String): ParsedQuery {
        val plain = MARKS.replace(Normalizer.normalize(raw, Normalizer.Form.NFKD), "").lowercase(Locale.ROOT)
        val tokens = plain.split(SEPARATORS).filter { it.isNotEmpty() }.map(::cut)
        val (numbers, words) = tokens.partition { NUMBER.matches(it) }
        return ParsedQuery(words.take(MAX_TERMS), numbers.take(MAX_TERMS))
    }

    /** The first [MAX_TOKEN] code points, never splitting a surrogate pair. */
    private fun cut(t: String): String =
        if (t.codePointCount(0, t.length) <= MAX_TOKEN) t else t.substring(0, t.offsetByCodePoints(0, MAX_TOKEN))

    /**
     * FTS5 MATCH string: each word → `"word"*`; a word with an abbreviation entry → `("st"* OR "street"*)`; all joined
     * by AND. A one-letter word is an exact term (`"a"`): the schema's prefix index starts at two letters, so a
     * one-letter prefix would scan every term with that letter. Null when there are no words.
     */
    fun match(q: ParsedQuery, abbreviations: Map<String, String>): String? {
        if (q.words.isEmpty()) return null
        return q.words.joinToString(" AND ") { w ->
            val long = abbreviations[w]?.takeIf { it.isNotBlank() && it != w }
            if (long == null) term(w) else "(${term(w)} OR ${term(long)})"
        }
    }

    /** A quoted FTS5 string, with a prefix star unless it is one letter; a `"` inside is doubled, as FTS5 requires. */
    private fun term(t: String): String {
        val quoted = "\"" + t.replace("\"", "\"\"") + "\""
        return if (t.codePointCount(0, t.length) <= 1) quoted else "$quoted*"
    }
}
