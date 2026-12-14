package org.privatenav.app.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.privatenav.app.BuildConfig
import org.privatenav.app.R
import org.privatenav.app.ui.preview.SwitchRow
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.nav.OverspeedMode
import org.privatenav.core.settings.Settings
import org.privatenav.core.settings.ThemeMode
import org.privatenav.core.settings.Units
import org.privatenav.core.voice.VoiceMode

@Composable
fun SettingsScreen(vm: SettingsViewModel, onBack: () -> Unit, onServers: () -> Unit, onWhatWeSend: () -> Unit, onMaps: () -> Unit = {}) {
    val s by vm.settings.collectAsState()
    val servers by vm.servers.collectAsState()
    val packs by vm.packs.collectAsState()
    val primary = servers.firstOrNull()
    // Inside a pack its features decide (spec §7.3); the offer is read again when servers, packs or settings change.
    val cameras = remember(servers, packs, s.lastPackId) { vm.cameraOffer() }
    SettingsContent(
        s, primary?.info?.name, vm::set, onBack, onServers, onWhatWeSend, camerasOffered = cameras.offered,
        camerasBy = cameras.by,
        packName = packs.packs.firstOrNull { it.id == s.lastPackId }?.manifest?.name ?: packs.packs.firstOrNull()?.manifest?.name,
        onMaps = onMaps,
        hubConfigured = servers.isNotEmpty(),
    )
}

@Composable
fun SettingsContent(
    s: Settings,
    primaryName: String?,
    set: (transform: (Settings) -> Settings) -> Any,
    onBack: () -> Unit,
    onServers: () -> Unit,
    onWhatWeSend: () -> Unit,
    /** The server says camera alerts are allowed in its area; otherwise the switch is off and disabled. */
    camerasOffered: Boolean = false,
    /** The installed map shown on the Maps row; null when there is none. */
    packName: String? = null,
    /** Who decides on camera alerts here (a pack or a server), for "{name} doesn't offer camera alerts…". */
    camerasBy: String? = primaryName,
    onMaps: () -> Unit = {},
    /** A server is saved (any saved server is a hub). Without one the speed and hands-free rows are hidden (§7.8). */
    hubConfigured: Boolean = true,
) = SubPage(stringResource(R.string.settings_title), onBack) {
    NavRow(
        stringResource(R.string.maps_title),
        if (packName != null) stringResource(R.string.maps_row_sub, packName) else stringResource(R.string.maps_row_sub_none),
        onMaps,
    )
    Section(stringResource(R.string.section_server))
    if (hubConfigured) {
        NavRow(primaryName ?: stringResource(R.string.servers_title), stringResource(R.string.servers_title).takeIf { primaryName != null }, onServers)
    } else {
        NavRow(stringResource(R.string.reports_traffic_row), stringResource(R.string.add_a_hub), onServers)
    }
    NavRow(stringResource(R.string.what_we_send), stringResource(R.string.what_we_send_sub), onWhatWeSend)

    Section(stringResource(R.string.section_driving))
    Choice(
        stringResource(R.string.voice_guidance),
        listOf(VoiceMode.ALL to R.string.voice_all, VoiceMode.ALERTS_ONLY to R.string.voice_alerts, VoiceMode.OFF to R.string.voice_off_option),
        s.voiceMode,
    ) { v -> set { it.copy(voiceMode = v) } }
    InfoRow(stringResource(R.string.voice), stringResource(R.string.voice_name))
    Choice(
        stringResource(R.string.speed_alert),
        listOf(
            OverspeedMode.OFF to R.string.speed_alert_off,
            OverspeedMode.VISUAL to R.string.speed_alert_visual,
            OverspeedMode.VISUAL_AND_TONE to R.string.speed_alert_tone,
        ),
        s.overspeed,
    ) { v -> set { it.copy(overspeed = v) } }
    Choice(
        stringResource(R.string.units),
        listOf(Units.MILES to R.string.units_miles, Units.KILOMETERS to R.string.units_km),
        s.units,
    ) { v -> set { it.copy(units = v) } }
    Choice(
        stringResource(R.string.map_colors),
        listOf(ThemeMode.AUTO to R.string.theme_auto, ThemeMode.DAY to R.string.theme_day, ThemeMode.NIGHT to R.string.theme_night),
        s.theme,
    ) { v -> set { it.copy(theme = v) } }
    SwitchRow(
        stringResource(R.string.camera_alerts),
        s.cameraAlerts && camerasOffered,
        { v -> set { it.copy(cameraAlerts = v) } },
        if (camerasOffered) stringResource(R.string.camera_alerts_sub)
        else stringResource(R.string.camera_alerts_unavailable, camerasBy ?: stringResource(R.string.your_server)),
        enabled = camerasOffered,
    )
    SwitchRow(stringResource(R.string.junction_view), s.junctionView, { v -> set { it.copy(junctionView = v) } }, stringResource(R.string.junction_view_sub))
    if (hubConfigured) SwitchRow(stringResource(R.string.hands_free), s.handsFreeReport, { v -> set { it.copy(handsFreeReport = v) } }, stringResource(R.string.hands_free_sub))
    if (hubConfigured && s.handsFreeReport) {
        Choice(
            stringResource(R.string.hands_free_type),
            org.privatenav.app.ui.report.REPORT_TILES.map { it to org.privatenav.app.ui.components.typeLabel(it) },
            s.handsFreeType,
        ) { v -> set { it.copy(handsFreeType = v) } }
    }
    Text(stringResource(R.string.route_options), style = PnType.label, modifier = Modifier.padding(top = 8.dp))
    val o = s.routeOptions
    SwitchRow(stringResource(R.string.avoid_tolls), o.avoidTolls, { v -> set { it.copy(routeOptions = it.routeOptions.copy(avoidTolls = v)) } })
    SwitchRow(stringResource(R.string.avoid_highways), o.avoidHighways, { v -> set { it.copy(routeOptions = it.routeOptions.copy(avoidHighways = v)) } })
    SwitchRow(stringResource(R.string.avoid_ferries), o.avoidFerries, { v -> set { it.copy(routeOptions = it.routeOptions.copy(avoidFerries = v)) } })

    Section(stringResource(R.string.section_privacy))
    if (hubConfigured) SwitchRow(stringResource(R.string.share_speeds), s.shareSpeeds, { v -> set { it.copy(shareSpeeds = v) } }, stringResource(R.string.share_speeds_settings))
    SwitchRow(stringResource(R.string.remember_recents), s.rememberRecents, { v -> set { it.copy(rememberRecents = v) } }, stringResource(R.string.remember_recents_sub))

    Section(stringResource(R.string.section_about))
    Text(stringResource(R.string.map_data), style = PnType.body)
    SourceRow()
    Text(stringResource(R.string.font_license), style = PnType.body)
}

/** "Source code: GPL-3.0" and the repository address; a long press copies the address. Nothing opens a browser. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SourceRow() {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    val copiedText = stringResource(R.string.copied)
    Column(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).combinedClickable(
            onClickLabel = null,
            onLongClickLabel = copiedText,
            onClick = {},
            onLongClick = {
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Private Nav source", BuildConfig.SOURCE_URL))
                copied = true
            },
        ),
    ) {
        Text(stringResource(R.string.source_code), style = PnType.body)
        Text(BuildConfig.SOURCE_URL, style = PnType.label, color = LocalPnPalette.current.onSurface2)
        if (copied) Text(copiedText, style = PnType.label, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

@Composable
internal fun SubPage(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPnPalette.current
    Surface(color = p.surface, contentColor = p.onSurface, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.back))
                }
                Text(title, style = PnType.head, modifier = Modifier.padding(start = 8.dp).semantics { heading() })
            }
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )
        }
    }
}

@Composable
internal fun Section(title: String) {
    HorizontalDivider(Modifier.padding(top = 8.dp), color = LocalPnPalette.current.outline)
    Text(title, style = PnType.title, modifier = Modifier.padding(top = 8.dp).semantics { heading() })
}

@Composable
internal fun NavRow(title: String, sub: String?, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onClick).padding(vertical = 8.dp)) {
        Text(title, style = PnType.body.copy(fontWeight = PnType.title.fontWeight))
        sub?.let { Text(it, style = PnType.label, color = LocalPnPalette.current.onSurface2) }
    }
}

@Composable
internal fun InfoRow(title: String, value: String) {
    Column(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 8.dp).semantics(mergeDescendants = true) {}) {
        Text(title, style = PnType.body)
        Text(value, style = PnType.label, color = LocalPnPalette.current.onSurface2)
    }
}

@Composable
private fun <T> Choice(title: String, options: List<Pair<T, Int>>, selected: T, onSelect: (T) -> Unit) {
    Text(title, style = PnType.label, modifier = Modifier.padding(top = 8.dp))
    Column(Modifier.selectableGroup()) {
        options.forEach { (value, label) ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(selected = value == selected, role = Role.RadioButton, onClick = { onSelect(value) }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = value == selected, onClick = null)
                Text(stringResource(label), style = PnType.body, modifier = Modifier.padding(start = 12.dp))
            }
        }
    }
}
