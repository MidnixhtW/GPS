package org.privatenav.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.settings.Units

/** The host part of a server address, for "<name> (<host>)". */
fun hostOf(address: String): String =
    runCatching { java.net.URI(address).host }.getOrNull() ?: address.substringAfter("://").substringBefore('/')

@Composable
fun WhatWeSendScreen(vm: SettingsViewModel, onBack: () -> Unit) {
    val s by vm.settings.collectAsState()
    val servers by vm.servers.collectAsState()
    val packs by vm.packs.collectAsState()
    val list = servers.map { WwsServer(it.info.name, hostOf(it.address), it.logsOff) }
    val pack = packs.packs.firstOrNull { it.id == s.lastPackId } ?: packs.packs.firstOrNull()
    WhatWeSendContent(list, s.units, s.shareSpeeds, onBack, downloadHost = vm.packSourceLabel(), packName = pack?.manifest?.name)
}

/** One chosen server as What We Send names it; [logsOff] is what its info says about access logs. */
data class WwsServer(val name: String, val host: String, val logsOff: Boolean)

@Composable
fun WhatWeSendContent(
    servers: List<WwsServer>,
    units: Units,
    shareSpeeds: Boolean,
    onBack: () -> Unit,
    /** Who serves map downloads ("GitHub" or a host), and the installed map's name if any (spec §8.2). */
    downloadHost: String = "GitHub",
    packName: String? = null,
) =
    SubPage(stringResource(R.string.wws_title), onBack) {
        val p = LocalPnPalette.current
        val metric = units == Units.KILOMETERS
        Text(
            when (servers.size) {
                0 -> stringResource(R.string.wws_intro_none)
                1 -> stringResource(R.string.wws_intro, servers[0].name, servers[0].host)
                else -> stringResource(R.string.wws_intro_many, servers.joinToString(", ") { "${it.name} (${it.host})" })
            },
            style = PnType.body,
        )
        // Always shown: the one contact v2 adds (spec §8.2).
        Item(
            stringResource(R.string.wws_download_t),
            if (packName != null) stringResource(R.string.wws_download, downloadHost, packName) else stringResource(R.string.wws_download_any, downloadHost),
        )
        Item(stringResource(R.string.wws_search_t), stringResource(R.string.wws_search))
        Item(stringResource(R.string.wws_route_t), stringResource(R.string.wws_route))
        Item(stringResource(R.string.wws_map_t), stringResource(R.string.wws_map))
        Item(stringResource(R.string.wws_reports_t), stringResource(R.string.wws_reports))
        Item(
            stringResource(R.string.wws_report_t),
            stringResource(R.string.wws_report, stringResource(if (metric) R.string.wws_round_metric else R.string.wws_round_imperial)),
        )
        Item(
            stringResource(R.string.wws_drive_t),
            stringResource(R.string.wws_drive, stringResource(if (metric) R.string.wws_edge_metric else R.string.wws_edge_imperial)) +
                (if (shareSpeeds) " " + stringResource(R.string.wws_segments) else ""),
            stringResource(if (shareSpeeds) R.string.wws_drive_on else R.string.wws_drive_off),
        )
        Item(stringResource(R.string.wws_vote_t), stringResource(R.string.wws_vote))
        Column(
            Modifier.fillMaxWidth().padding(top = 8.dp).background(p.surface2, RoundedCornerShape(12.dp)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(stringResource(R.string.wws_never_t), style = PnType.title, modifier = Modifier.semantics { heading() })
            listOf(R.string.wws_never_1, R.string.wws_never_2, R.string.wws_never_3, R.string.wws_never_4, R.string.wws_never_5).forEach {
                Text(stringResource(it), style = PnType.body)
            }
        }
        Item(stringResource(R.string.wws_see_t), stringResource(R.string.wws_see))
        // Each server's own word on logs: the ones that say they're off, then any that don't.
        servers.filter { it.logsOff }.forEach { Text(stringResource(R.string.wws_logs_off, it.name), style = PnType.body) }
        servers.filterNot { it.logsOff }.forEach { Text(stringResource(R.string.wws_logs_on, it.name), style = PnType.body) }
    }

@Composable
private fun Item(title: String, body: String, state: String? = null) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = PnType.title, modifier = Modifier.semantics { heading() })
        Text(body, style = PnType.body)
        state?.let { Text(it, style = PnType.label, color = LocalPnPalette.current.guide) }
    }
}
