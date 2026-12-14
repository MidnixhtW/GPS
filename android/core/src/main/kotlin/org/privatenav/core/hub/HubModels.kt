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

/**
 * One speed report (privacy rule 5): the stable segment key ([org.privatenav.core.speeds.SegmentKey]) and the speed,
 * nothing else. v2 replaced v1's `way_id`/`index`, which mean nothing across map builds (spec §6.4).
 */
@Serializable
data class SpeedItem(
    val segment: String,
    @SerialName("speed_kmh") val speedKmh: Double,
)

/**
 * A published speed in one tile. A v2 hub sends [segment] (and [wayId]/[index] too when the entry came from its own
 * bundle's build, for old apps); a v1 hub sends only [wayId]/[index].
 */
@Serializable
data class TileSpeed(
    val segment: String? = null,
    @SerialName("way_id") val wayId: Long? = null,
    val index: Int? = null,
    @SerialName("speed_kmh") val speedKmh: Int,
)

class HubException(val kind: Kind) : IOException("hub: $kind") {
    enum class Kind { UNREACHABLE, RATE_LIMITED, REJECTED, NOT_FOUND, BAD_RESPONSE }
}
