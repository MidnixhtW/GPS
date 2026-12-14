package org.privatenav.app.ui.maps

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Sizes and dates as the Maps screens write them (design section 13). Sizes are SI: 1 GB = 1,000,000,000 bytes. */
object MapsFormat {
    private val DATE = DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.US)
    private val MONTH_DAY = DateTimeFormatter.ofPattern("MMMM d", Locale.US)

    /** A rounded size for "About …": 905 MB → "900 MB", 1.35 GB → "1.4 GB", 42.4 MB → "42 MB". */
    fun approx(bytes: Long): String = when {
        bytes >= 1_000_000_000 -> gb(bytes)
        bytes >= 100_000_000 -> "${((bytes + 25_000_000) / 50_000_000) * 50} MB"
        else -> "${maxOf(1, (bytes + 500_000) / 1_000_000)} MB"
    }

    /** A size as it is: "340 MB", "1.3 GB". */
    fun exact(bytes: Long): String = if (bytes >= 1_000_000_000) gb(bytes) else "${(bytes + 500_000) / 1_000_000} MB"

    private fun gb(bytes: Long): String =
        BigDecimal(bytes).divide(BigDecimal(1_000_000_000)).setScale(1, RoundingMode.HALF_UP).toPlainString() + " GB"

    /** "January" for a time in [nowMs]'s year, else "January 2026" (the 60-day notice, spec §6.6). */
    fun month(time: String, nowMs: Long): String? {
        val d = parseDate(time) ?: return null
        val year = Instant.ofEpochMilli(nowMs).atOffset(ZoneOffset.UTC).year
        return d.format(DateTimeFormatter.ofPattern(if (d.year == year) "MMMM" else "MMMM yyyy", Locale.US))
    }

    /** "January 2, 2027" from a pack version ("2027-01-02" or "2027-01-02-2") or an ISO time. */
    fun date(versionOrTime: String): String = parseDate(versionOrTime)?.format(DATE) ?: versionOrTime

    /** "January 1" from an ISO time. */
    /** A day on this phone's clock, "January 2, 2027". */
    fun day(epochMs: Long): String = Instant.ofEpochMilli(epochMs).atZone(java.time.ZoneId.systemDefault()).toLocalDate().format(DATE)

    fun monthDay(time: String): String = parseDate(time)?.format(MONTH_DAY) ?: time

    private fun parseDate(s: String): LocalDate? =
        runCatching { Instant.parse(s).atOffset(ZoneOffset.UTC).toLocalDate() }.getOrNull()
            ?: runCatching { LocalDate.parse(s.take(10)) }.getOrNull()
}
