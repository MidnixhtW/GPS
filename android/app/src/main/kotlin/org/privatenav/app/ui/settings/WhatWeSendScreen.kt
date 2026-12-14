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
    val primary = servers.firstOrNull()
    WhatWeSendContent(primary?.info?.name, primary?.address?.let(::hostOf), s.units, s.shareSpeeds, onBack)
}

@Composable
fun WhatWeSendContent(name: String?, host: String?, units: Units, shareSpeeds: Boolean, onBack: () -> Unit) =
    SubPage(stringResource(R.string.wws_title), onBack) {
        val p = LocalPnPalette.current
        val metric = units == Units.KILOMETERS
        Text(
            if (name != null && host != null) stringResource(R.string.wws_intro, name, host) else stringResource(R.string.wws_intro_none),
            style = PnType.body,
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
            stringResource(R.string.wws_drive, stringResource(if (metric) R.string.wws_edge_metric else R.string.wws_edge_imperial)),
            stringResource(if (shareSpeeds) R.string.wws_drive_on else R.string.wws_drive_off),
        )
        Item(stringResource(R.string.wws_vote_t), stringResource(R.string.wws_vote))
        Column(
            Modifier.fillMaxWidth().padding(top = 8.dp).background(p.surface2, RoundedCornerShape(12.dp)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(stringResource(R.string.wws_never_t), style = PnType.title, modifier = Modifier.semantics { heading() })
            listOf(R.string.wws_never_1, R.string.wws_never_2, R.string.wws_never_3, R.string.wws_never_4).forEach {
                Text(stringResource(it), style = PnType.body)
            }
        }
        Item(stringResource(R.string.wws_see_t), stringResource(R.string.wws_see))
    }

@Composable
private fun Item(title: String, body: String, state: String? = null) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = PnType.title, modifier = Modifier.semantics { heading() })
        Text(body, style = PnType.body)
        state?.let { Text(it, style = PnType.label, color = LocalPnPalette.current.guide) }
    }
}
