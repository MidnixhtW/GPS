package org.privatenav.core.settings

import kotlinx.serialization.Serializable
import org.privatenav.core.hub.ReportType
import org.privatenav.core.nav.OverspeedMode
import org.privatenav.core.pack.TrustedKey
import org.privatenav.core.routing.RouteOptions
import org.privatenav.core.voice.VoiceMode

enum class Units { MILES, KILOMETERS }

enum class ThemeMode { AUTO, DAY, NIGHT }

/** Everything the user can set. Stored on the phone only; app data is never backed up. */
@Serializable
data class Settings(
    val onboarded: Boolean = false,
    /** First = primary. */
    val serverAddresses: List<String> = emptyList(),
    val voiceMode: VoiceMode = VoiceMode.ALL,
    val units: Units,
    val theme: ThemeMode = ThemeMode.AUTO,
    val shareSpeeds: Boolean = true,
    val rememberRecents: Boolean = false,
    val overspeed: OverspeedMode = OverspeedMode.VISUAL_AND_TONE,
    val routeOptions: RouteOptions = RouteOptions(),
    /** Speed and red-light camera alerts; offered only where the server allows them. Off by default. */
    val cameraAlerts: Boolean = false,
    /** Volume-down double press or headset button reports [handsFreeType] while driving. Off by default. */
    val handsFreeReport: Boolean = false,
    val handsFreeType: ReportType = ReportType.HAZARD,
    /** Simplified junction view before maneuvers with lane data. */
    val junctionView: Boolean = true,
    // v2 offline-first (spec §7.7, §7.8). Every field has a default so v1/v1.1 settings decode.
    /** The pack catalog URL the user chose; null means GitHub. */
    val packSourceUrl: String? = null,
    val wifiOnly: Boolean = true,
    val autoUpdateChecks: Boolean = false,
    val trustedKeys: List<TrustedKey> = emptyList(),
    /** Catalog URLs whose download disclosure sheet the user accepted. */
    val disclosedSources: List<String> = emptyList(),
    /** Newest catalog `updated` seen per catalog URL (anti-rollback). */
    val catalogSeen: Map<String, String> = emptyMap(),
    val lastPackId: String? = null,
    /** Key "<id>@<version>"; values live, reopen or off. */
    val trafficModes: Map<String, String> = emptyMap(),
    val migrationCardShown: Boolean = false,
    /** "<id>@<version>" the 60-day stale notice was last shown for. */
    val staleNoticeShownFor: String? = null,
    /** When the pack catalog was last read ("Check for updates: Last checked {date}"), epoch ms. */
    val packsCheckedAt: Long? = null,
)

/** Countries that sign roads in miles. */
fun defaultUnits(country: String): Units =
    if (country.uppercase() in setOf("US", "LR", "MM", "GB")) Units.MILES else Units.KILOMETERS
