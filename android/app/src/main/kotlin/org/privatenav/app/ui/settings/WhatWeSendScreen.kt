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
    val list = servers.map { WwsServer(it.info.name, hostOf(it.address), it.logsOff, full = it.info.services.routing != null) }
    val pack = packs.packs.firstOrNull { it.id == s.lastPackId } ?: packs.packs.firstOrNull()
    WhatWeSendContent(list, s.units, s.shareSpeeds, onBack, downloadHost = vm.packSourceLabel(), packName = pack?.manifest?.name)
}

/**
 * One saved server as What We Send names it; [logsOff] is what its info says about access logs. [full] means it
 * also routes, searches and serves map tiles; otherwise it is a hub (reports and traffic only, spec §7.3).
 */
data class WwsServer(val name: String, val host: String, val logsOff: Boolean, val full: Boolean = true)

/**
 * Spec §8.2. With no map installed this is the v1.1 screen (plus the download row, always shown). With a map, each
 * row appears only when its condition holds: hub rows only with a hub, the speed row only with sharing on, and the
 * "outside your maps" sentences only with a full server.
 */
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
        val metric = units == Units.KILOMETERS
        fun named(list: List<WwsServer>) = list.joinToString(", ") { "${it.name} (${it.host})" }
        val fulls = servers.filter { it.full }
        val fullNames = fulls.joinToString(", ") { it.name }
        val local = packName != null
        // No map but a full server: the v1.1 screen. Every other state uses the v2 rows (review I1: a hub alone is
        // never searched, routed or asked for map tiles).
        val v1 = !local && fulls.isNotEmpty()
        val hubs = servers.isNotEmpty()
        val intro = when {
            v1 -> if (servers.size == 1) stringResource(R.string.wws_intro, servers[0].name, servers[0].host)
            else stringResource(R.string.wws_intro_many, named(servers))
            !local -> if (hubs) stringResource(R.string.wws_intro_hub_nomap, named(servers)) else stringResource(R.string.wws_intro_none)
            !hubs -> stringResource(R.string.wws_intro_pack)
            fulls.isEmpty() -> stringResource(R.string.wws_intro_pack_hub, named(servers))
            fulls.size == servers.size -> stringResource(R.string.wws_intro_pack_full, named(servers))
            else -> stringResource(R.string.wws_intro_pack_split, named(servers), named(fulls))
        }
        Text(intro, style = PnType.body)
        // Always shown: the one contact v2 adds (spec §8.2).
        Item(
            stringResource(R.string.wws_download_t),
            if (packName != null) stringResource(R.string.wws_download, downloadHost, packName) else stringResource(R.string.wws_download_any, downloadHost),
        )
        val nothing = stringResource(R.string.wws_local)
        val nothingSent = stringResource(R.string.wws_nothing_sent)
        if (v1) {
            Item(stringResource(R.string.wws_search_t), stringResource(R.string.wws_search))
            Item(stringResource(R.string.wws_route_t), stringResource(R.string.wws_route))
            Item(stringResource(R.string.wws_map_t), stringResource(R.string.wws_map))
            Item(stringResource(R.string.wws_reports_t), stringResource(R.string.wws_reports))
        } else if (!local) {
            Item(stringResource(R.string.wws_search_t), nothingSent)
            Item(stringResource(R.string.wws_route_t), nothingSent)
            Item(stringResource(R.string.wws_map_t), nothingSent)
            // Map browsing still asks the hub for the reports in the squares on screen (no decoys), as v1.1 said.
            if (hubs) Item(stringResource(R.string.wws_reports_t), stringResource(R.string.wws_reports_pack) + " " + stringResource(R.string.wws_viewport_reports))
        } else {
            // A full server is only ever asked by a tap (search) or for a trip outside the maps (route), spec §7.3.
            Item(
                stringResource(R.string.wws_search_t),
                if (fulls.isEmpty()) nothing else nothing + " " + stringResource(R.string.wws_search_tap, fullNames),
            )
            Item(
                stringResource(R.string.wws_route_t),
                stringResource(R.string.wws_route_local) +
                    if (fulls.isEmpty()) "" else " " + stringResource(R.string.wws_route_outside, fullNames) + " " +
                        stringResource(R.string.wws_route_reroute) + " " + stringResource(R.string.wws_route_tap, fullNames),
            )
            Item(stringResource(R.string.wws_map_t), nothing)
            if (hubs) {
                Item(
                    stringResource(R.string.wws_reports_traffic_t),
                    stringResource(R.string.wws_reports_pack) + " " + stringResource(R.string.wws_viewport_traffic),
                )
            }
        }
        if (v1 || hubs) {
            Item(
                stringResource(R.string.wws_report_t),
                stringResource(R.string.wws_report, stringResource(if (metric) R.string.wws_round_metric else R.string.wws_round_imperial)),
            )
        }
        // Speeds are sampled only on roads from a map on the phone or a full server's segment tiles; the tiles are
        // fetched only from a full server (inside a map the road pieces are on the phone).
        val segments = shareSpeeds && fulls.isNotEmpty()
        if (v1 || (local && hubs && shareSpeeds)) {
            Item(
                stringResource(R.string.wws_drive_t),
                stringResource(R.string.wws_drive, stringResource(if (metric) R.string.wws_edge_metric else R.string.wws_edge_imperial)) +
                    (if (segments) " " + stringResource(R.string.wws_segments) else ""),
                stringResource(if (shareSpeeds) R.string.wws_drive_on else R.string.wws_drive_off),
            )
        }
        if (v1 || hubs) Item(stringResource(R.string.wws_vote_t), stringResource(R.string.wws_vote))
        NeverSent(
            when {
                v1 -> listOf(R.string.wws_never_1, R.string.wws_never_2, R.string.wws_never_3, R.string.wws_never_4, R.string.wws_never_5)
                local -> listOf(R.string.wws_never_1, R.string.wws_never_2, R.string.wws_never_3, R.string.wws_never_local, R.string.wws_never_4, R.string.wws_never_5_local)
                else -> listOf(R.string.wws_never_1, R.string.wws_never_2, R.string.wws_never_3, R.string.wws_never_4, R.string.wws_never_5_local)
            },
        )
        if (v1) {
            Item(stringResource(R.string.wws_see_t), stringResource(R.string.wws_see))
            // Each server's own word on logs: the ones that say they're off, then any that don't.
            servers.filter { it.logsOff }.forEach { Text(stringResource(R.string.wws_logs_off, it.name), style = PnType.body) }
            servers.filterNot { it.logsOff }.forEach { Text(stringResource(R.string.wws_logs_on, it.name), style = PnType.body) }
        } else if (hubs) {
            Item(
                stringResource(if (fulls.isEmpty()) R.string.wws_see_hub_t else R.string.wws_see_t),
                servers.map { stringResource(if (it.full) R.string.wws_see_full else R.string.wws_see_hub, it.name) }.joinToString(" "),
            )
            servers.filter { it.logsOff }.forEach { Text(stringResource(R.string.wws_logs_off_pack, it.name), style = PnType.body) }
            servers.filterNot { it.logsOff }.forEach { Text(stringResource(R.string.wws_logs_on_pack, it.name), style = PnType.body) }
        }
    }

@Composable
private fun NeverSent(lines: List<Int>) {
    val p = LocalPnPalette.current
    Column(
        Modifier.fillMaxWidth().padding(top = 8.dp).background(p.surface2, RoundedCornerShape(12.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(stringResource(R.string.wws_never_t), style = PnType.title, modifier = Modifier.semantics { heading() })
        lines.forEach { Text(stringResource(it), style = PnType.body) }
    }
}

@Composable
private fun Item(title: String, body: String, state: String? = null) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = PnType.title, modifier = Modifier.semantics { heading() })
        Text(body, style = PnType.body)
        state?.let { Text(it, style = PnType.label, color = LocalPnPalette.current.guide) }
    }
}
