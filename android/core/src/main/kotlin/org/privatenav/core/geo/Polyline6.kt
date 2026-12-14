package org.privatenav.core.geo

/** Decodes a Google-style encoded polyline with 6-digit precision (Valhalla, OSRM v5 with polyline6). */
fun decodePolyline6(encoded: String): List<LatLng> {
    val out = ArrayList<LatLng>()
    var index = 0
    var lat = 0L
    var lon = 0L
    fun next(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            require(index < encoded.length) { "truncated polyline" }
            val b = encoded[index++].code - 63
            result = result or ((b and 0x1f).toLong() shl shift)
            shift += 5
            if (b < 0x20) break
        }
        return if (result and 1L != 0L) (result shr 1).inv() else result shr 1
    }
    while (index < encoded.length) {
        lat += next()
        lon += next()
        out += LatLng(lat / 1e6, lon / 1e6)
    }
    return out
}
