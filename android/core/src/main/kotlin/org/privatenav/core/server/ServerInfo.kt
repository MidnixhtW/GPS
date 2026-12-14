package org.privatenav.core.server

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.privatenav.core.geo.Coverage

/** Response of `GET /.well-known/private-nav`. Unknown keys are ignored. */
@Serializable
data class ServerInfo(
    val name: String,
    val version: String,
    val coverage: JsonObject,
    val services: Services,
    val privacy: Privacy,
    val source: String? = null,
    @SerialName("map_data") val mapData: MapData? = null,
    /** Absent on servers from before v1.1: then nothing optional is offered. */
    val features: Features = Features(),
)

/** What the server allows the app to offer in its area. */
@Serializable
data class Features(
    @SerialName("camera_alerts") val cameraAlerts: Boolean = false,
    /** v2 hubs say they take speed items and reports (spec §7.1). Informational: v1 servers omit both yet take them. */
    val speeds: Boolean = false,
    val reports: Boolean = false,
)

@Serializable
data class Services(
    /** Null on a hub-only server (spec §7.1): it never routes. */
    val routing: String? = null,
    /** Map style and search; null on a hub-only server too. */
    val tiles: String? = null,
    val search: String? = null,
    val segments: String? = null,
    /** Place tiles (fuel, charging, parking, cameras) for the running map data; ends in the map version. */
    val places: String? = null,
    /** A pack mirror's signed catalog on the server's own host (v2 hubs, spec §7.1); null when it offers none. */
    val packs: String? = null,
)

@Serializable
data class Privacy(@SerialName("access_logs") val accessLogs: Boolean, val accounts: Boolean)

@Serializable
data class MapData(val version: String, val state: String? = null)

/** Shared JSON settings for everything the server sends. */
val ServerJson: Json = Json { ignoreUnknownKeys = true; explicitNulls = false }

/** A checked server: its normalized address ("https://host[:port]"), info and parsed coverage. */
data class Server(val address: String, val info: ServerInfo, val coverage: Coverage) {
    /**
     * The only host the app may contact for this server: its own. Service URLs on any other host are refused
     * when the server is checked, and are never allowlisted even if saved info names one.
     */
    val hosts: Set<String> = setOfNotNull(address.toHttpUrlOrNull()?.host)

    val logsOff: Boolean get() = !info.privacy.accessLogs

    val host: String get() = address.toHttpUrlOrNull()?.host ?: address

    /** A full server routes (and serves tiles and search); a hub-only one only takes reports and speeds (spec §7.3). */
    val isFull: Boolean get() = info.services.routing != null

    /** Every Private Nav server runs a hub (reports, speeds), full or hub-only. */
    val isHub: Boolean get() = true

    /** True when the server publishes segment tiles for its running map data (traffic + speed sharing). */
    val hasSegments: Boolean get() = info.services.segments != null && info.mapData != null

    companion object {
        /** Builds a [Server] from info, or null when its coverage does not parse. */
        fun from(address: String, info: ServerInfo): Server? =
            Coverage.parse(info.coverage)?.let { Server(address, info, it) }
    }
}
