package org.privatenav.core.testing

import org.privatenav.core.geo.LatLng
import kotlin.math.roundToLong

fun encodePolyline6(points: List<LatLng>): String {
    val sb = StringBuilder()
    var pLat = 0L
    var pLon = 0L
    for (p in points) {
        val lat = (p.lat * 1e6).roundToLong()
        val lon = (p.lon * 1e6).roundToLong()
        for (d in longArrayOf(lat - pLat, lon - pLon)) {
            var v = if (d < 0) (d shl 1).inv() else d shl 1
            while (v >= 0x20) { sb.append(((0x20L or (v and 0x1f)) + 63).toInt().toChar()); v = v shr 5 }
            sb.append((v + 63).toInt().toChar())
        }
        pLat = lat; pLon = lon
    }
    return sb.toString()
}
