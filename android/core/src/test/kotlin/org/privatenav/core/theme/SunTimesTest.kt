package org.privatenav.core.theme

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.privatenav.core.geo.LatLng
import org.privatenav.core.settings.ThemeMode
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs

class SunTimesTest {
    private val atl = LatLng(33.749, -84.388)
    private val ny = ZoneId.of("America/New_York")
    private val noon = ZonedDateTime.of(2026, 6, 21, 12, 0, 0, 0, ny)
    private val midnight = ZonedDateTime.of(2026, 6, 21, 0, 0, 0, 0, ny)
    private val tromso = LatLng(69.65, 18.96)
    private val oslo = ZoneId.of("Europe/Oslo")

    private fun assertClose(expected: LocalTime, actual: LocalTime, minutes: Long) {
        val d = abs(Duration.between(expected, actual).toMinutes())
        assertTrue("expected $expected got $actual", d <= minutes)
    }

    @Test fun atlantaSummer() {
        val (r, s) = SunTimes.sunriseSunset(LocalDate.of(2026, 6, 21), atl, ny)
        assertClose(LocalTime.of(6, 27), r!!.toLocalTime(), 5)
        assertClose(LocalTime.of(20, 51), s!!.toLocalTime(), 5)
    }

    @Test fun atlantaWinter() {
        val (r, s) = SunTimes.sunriseSunset(LocalDate.of(2026, 12, 21), atl, ny)
        assertClose(LocalTime.of(7, 39), r!!.toLocalTime(), 5)
        assertClose(LocalTime.of(17, 33), s!!.toLocalTime(), 5)
    }

    @Test fun tokyoEastOfUtc() {
        val (r, s) = SunTimes.sunriseSunset(LocalDate.of(2026, 6, 21), LatLng(35.68, 139.69), ZoneId.of("Asia/Tokyo"))
        assertClose(LocalTime.of(4, 25), r!!.toLocalTime(), 5)
        assertClose(LocalTime.of(19, 0), s!!.toLocalTime(), 5)
        assertTrue(r.toLocalDate() == LocalDate.of(2026, 6, 21))
    }

    @Test fun polarNight() {
        val t = ZonedDateTime.of(2026, 12, 21, 12, 0, 0, 0, oslo)
        assertTrue(SunTimes.isNight(t, tromso))
        val (r, s) = SunTimes.sunriseSunset(t.toLocalDate(), tromso, oslo)
        assertNull(r); assertNull(s)
    }

    @Test fun polarDay() {
        val t = ZonedDateTime.of(2026, 6, 21, 0, 30, 0, 0, oslo)
        assertFalse(SunTimes.isNight(t, tromso))
    }

    @Test fun nightAndDayInAtlanta() {
        assertFalse(SunTimes.isNight(noon, atl))
        assertTrue(SunTimes.isNight(midnight, atl))
        assertTrue(SunTimes.isNight(ZonedDateTime.of(2026, 6, 21, 21, 30, 0, 0, ny), atl))
    }

    @Test fun noPositionUsesClock() {
        assertTrue(SunTimes.isNight(ZonedDateTime.of(2026, 6, 21, 19, 0, 0, 0, ny), null))
        assertTrue(SunTimes.isNight(ZonedDateTime.of(2026, 6, 21, 6, 59, 0, 0, ny), null))
        assertFalse(SunTimes.isNight(ZonedDateTime.of(2026, 6, 21, 7, 0, 0, 0, ny), null))
    }

    @Test fun forcedModes() {
        assertTrue(resolveDark(ThemeMode.NIGHT, noon, atl))
        assertFalse(resolveDark(ThemeMode.DAY, midnight, atl))
        assertTrue(resolveDark(ThemeMode.AUTO, midnight, atl))
    }
}
