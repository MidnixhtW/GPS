package org.privatenav.core.hub

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.privatenav.core.geo.LatLng
import java.io.IOException

@Serializable
enum class ReportType {
    @SerialName("crash") CRASH,
    @SerialName("police") POLICE,
    @SerialName("hazard") HAZARD,
    @SerialName("closed") CLOSED,
    @SerialName("construction") CONSTRUCTION,
    @SerialName("stalled") STALLED,
}

@Serializable
enum class ReportSource {
    @SerialName("user") USER,
    @SerialName("official") OFFICIAL,
}

@Serializable
data class Report(
    val id: String,
    val type: ReportType,
    val lat: Double,
    val lon: Double,
    val source: ReportSource,
    @SerialName("created_minute") val createdMinute: Long,
    @SerialName("last_confirmed_minute") val lastConfirmedMinute: Long,
) {
    val at: LatLng get() = LatLng(lat, lon)
}

@Serializable
data class SpeedItem(
    @SerialName("way_id") val wayId: Long,
    val index: Int,
    @SerialName("speed_kmh") val speedKmh: Double,
)

@Serializable
data class TileSpeed(
    @SerialName("way_id") val wayId: Long,
    val index: Int,
    @SerialName("speed_kmh") val speedKmh: Int,
)

class HubException(val kind: Kind) : IOException("hub: $kind") {
    enum class Kind { UNREACHABLE, RATE_LIMITED, REJECTED, NOT_FOUND, BAD_RESPONSE }
}
