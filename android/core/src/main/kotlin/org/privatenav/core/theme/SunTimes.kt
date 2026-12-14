package org.privatenav.core.theme

import org.privatenav.core.geo.LatLng
import org.privatenav.core.settings.ThemeMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** Sunrise and sunset computed on the phone (NOAA solar position algorithm). No network. */
object SunTimes {
    private const val ZENITH = 90.833

    private sealed interface Day {
        data class Normal(val riseUtcMin: Double, val setUtcMin: Double) : Day
        data object PolarDay : Day
        data object PolarNight : Day
    }

    /** Local sunrise and sunset for [date]; both null when the sun doesn't rise or doesn't set that day. */
    fun sunriseSunset(date: LocalDate, at: LatLng, zone: ZoneId): Pair<ZonedDateTime?, ZonedDateTime?> =
        when (val d = day(date, at)) {
            is Day.Normal -> Pair(local(date, d.riseUtcMin, zone, at, rise = true), local(date, d.setUtcMin, zone, at, rise = false))
            else -> Pair(null, null)
        }

    /** True at night. Without a position: night between 19:00 and 07:00 local. */
    fun isNight(now: ZonedDateTime, at: LatLng?): Boolean {
        if (at == null) return now.hour >= 19 || now.hour < 7
        return when (day(now.toLocalDate(), at)) {
            Day.PolarDay -> false
            Day.PolarNight -> true
            is Day.Normal -> {
                val (rise, set) = sunriseSunset(now.toLocalDate(), at, now.zone)
                rise == null || set == null || now.isBefore(rise) || !now.isBefore(set)
            }
        }
    }

    /** Converts minutes after 0h UTC of [date] to local time, shifting a day when the result lands on another local date. */
    private fun local(date: LocalDate, utcMin: Double, zone: ZoneId, at: LatLng, rise: Boolean): ZonedDateTime? {
        var t = toZoned(date, utcMin, zone)
        val shift = date.toEpochDay() - t.toLocalDate().toEpochDay()
        if (shift != 0L) {
            val other = date.plusDays(shift)
            val d = day(other, at) as? Day.Normal ?: return null
            t = toZoned(other, if (rise) d.riseUtcMin else d.setUtcMin, zone)
        }
        return t
    }

    private fun toZoned(date: LocalDate, utcMin: Double, zone: ZoneId): ZonedDateTime {
        val start = date.atStartOfDay(ZoneOffset.UTC).toInstant()
        return Instant.ofEpochMilli(start.toEpochMilli() + (utcMin * 60_000).toLong()).atZone(zone)
    }

    private fun day(date: LocalDate, at: LatLng): Day {
        val jd0 = date.toEpochDay() + 2440587.5
        var rise = 720.0 - 4 * at.lon
        var set = rise
        repeat(3) {
            val r = event(jd0, rise, at, +1) ?: return polar(jd0, at)
            val s = event(jd0, set, at, -1) ?: return polar(jd0, at)
            rise = r
            set = s
        }
        return Day.Normal(rise, set)
    }

    private fun polar(jd0: Double, at: LatLng): Day {
        val (decl, _) = sun(jd0 + 0.5 - at.lon / 360)
        val arg = haArg(at.lat, decl)
        return if (arg > 1) Day.PolarNight else Day.PolarDay
    }

    /** Sunrise (sign +1) or sunset (-1) in minutes after 0h UTC, evaluated near [guessMin]; null in polar day/night. */
    private fun event(jd0: Double, guessMin: Double, at: LatLng, sign: Int): Double? {
        val (decl, eot) = sun(jd0 + guessMin / 1440.0)
        val arg = haArg(at.lat, decl)
        if (arg > 1 || arg < -1) return null
        val ha = Math.toDegrees(acos(arg))
        return 720.0 - 4 * (at.lon + sign * ha) - eot
    }

    private fun haArg(lat: Double, decl: Double): Double {
        val la = Math.toRadians(lat)
        return cos(Math.toRadians(ZENITH)) / (cos(la) * cos(decl)) - tan(la) * tan(decl)
    }

    /** Solar declination (radians) and equation of time (minutes) at Julian day [jd]. */
    private fun sun(jd: Double): Pair<Double, Double> {
        val t = (jd - 2451545.0) / 36525.0
        val l0 = Math.toRadians(((280.46646 + t * (36000.76983 + t * 0.0003032)) % 360 + 360) % 360)
        val mDeg = 357.52911 + t * (35999.05029 - 0.0001537 * t)
        val m = Math.toRadians(mDeg)
        val e = 0.016708634 - t * (0.000042037 + 0.0000001267 * t)
        val c = sin(m) * (1.914602 - t * (0.004817 + 0.000014 * t)) + sin(2 * m) * (0.019993 - 0.000101 * t) + sin(3 * m) * 0.000289
        val trueLong = Math.toDegrees(l0) + c
        val omega = Math.toRadians(125.04 - 1934.136 * t)
        val lambda = Math.toRadians(trueLong - 0.00569 - 0.00478 * sin(omega))
        val eps0 = 23 + (26 + (21.448 - t * (46.815 + t * (0.00059 - t * 0.001813))) / 60) / 60
        val eps = Math.toRadians(eps0 + 0.00256 * cos(omega))
        val decl = asin(sin(eps) * sin(lambda))
        val y = tan(eps / 2).let { it * it }
        val eot = 4 * Math.toDegrees(
            y * sin(2 * l0) - 2 * e * sin(m) + 4 * e * y * sin(m) * cos(2 * l0) -
                0.5 * y * y * sin(4 * l0) - 1.25 * e * e * sin(2 * m),
        )
        return Pair(decl, eot)
    }
}

/** Whether the app should be dark now. */
fun resolveDark(mode: ThemeMode, now: ZonedDateTime, at: LatLng?): Boolean = when (mode) {
    ThemeMode.DAY -> false
    ThemeMode.NIGHT -> true
    ThemeMode.AUTO -> SunTimes.isNight(now, at)
}
