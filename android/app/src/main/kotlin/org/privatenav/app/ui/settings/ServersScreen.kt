package org.privatenav.app.ui.settings

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.ui.onboarding.checkMessage
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.server.CheckResult
import org.privatenav.core.server.CommunityEntry
import org.privatenav.core.server.Server

@Composable
fun areaText(server: Server): String =
    server.info.mapData?.state?.let { stringResource(R.string.covers, it) } ?: stringResource(R.string.covers_map)

@Composable
fun ServersScreen(vm: SettingsViewModel, onBack: () -> Unit) = SubPage(stringResource(R.string.servers_title), onBack) {
    val p = LocalPnPalette.current
    val servers by vm.servers.collectAsState()
    val check by vm.check.collectAsState()
    val checking by vm.checking.collectAsState()
    val errors by vm.communityErrors.collectAsState()
    var address by rememberSaveable { mutableStateOf("") }

    Text(stringResource(R.string.servers_body), style = PnType.body)
    servers.forEachIndexed { i, server ->
        Column(
            Modifier.fillMaxWidth().border(1.dp, p.outline, RoundedCornerShape(12.dp)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(server.info.name, style = PnType.body.copy(fontWeight = PnType.title.fontWeight))
            Text(areaText(server), style = PnType.label, color = p.onSurface2)
            if (i == 0) {
                Text(stringResource(R.string.primary), style = PnType.label, color = p.guide)
            }
            if (servers.size > 1) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (i != 0) {
                        TextButton({ vm.makePrimary(server.address) }, Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.make_primary, server.info.name))
                        }
                    }
                    TextButton({ vm.remove(server.address) }, Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.remove_server, server.info.name))
                    }
                }
            }
        }
    }

    Section(stringResource(R.string.add_by_address))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            label = { Text(stringResource(R.string.server_address)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.weight(1f),
        )
        Button({ vm.check(address) }, enabled = address.isNotBlank() && checking == null, modifier = Modifier.heightIn(min = 56.dp)) {
            Text(stringResource(R.string.check))
        }
    }
    val found = (check as? CheckResult.Found)?.server
    when {
        checking != null && checking == address.trim() ->
            Text(stringResource(R.string.checking), style = PnType.body, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        found != null -> Column(
            Modifier.fillMaxWidth().border(2.dp, p.guide, RoundedCornerShape(12.dp)).padding(12.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(found.info.name, style = PnType.body.copy(fontWeight = PnType.title.fontWeight))
            Text(areaText(found), style = PnType.label, color = p.onSurface2)
            Text(checkMessage(check) ?: "", style = PnType.label)
            if (servers.none { it.address == found.address }) {
                Button({ vm.add(found) }, Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(stringResource(R.string.add_this_server)) }
            } else {
                Text(stringResource(R.string.added), style = PnType.label)
            }
        }
        check != null -> Text(checkMessage(check) ?: "", style = PnType.body, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }

    Section(stringResource(R.string.community_list))
    vm.community.forEach { entry ->
        CommunityRow(
            entry,
            added = servers.any { it.address == entry.address },
            checking = checking == entry.address,
            error = errors[entry.address],
            enabled = checking == null,
            onAdd = { vm.addCommunity(entry) },
        )
    }
    Text(stringResource(R.string.servers_footer), style = PnType.label, color = p.onSurface2)
}

/** One entry of the bundled community list: its name, area, whether it is a full server or a hub only, and Add. */
@Composable
fun CommunityRow(entry: CommunityEntry, added: Boolean, checking: Boolean, error: CheckResult?, enabled: Boolean = true, onAdd: () -> Unit) {
    val p = LocalPnPalette.current
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(entry.name, style = PnType.body.copy(fontWeight = PnType.title.fontWeight))
            Text(entry.area, style = PnType.label, color = p.onSurface2)
            Text(stringResource(if (entry.isHubOnly) R.string.community_kind_hub else R.string.community_kind_full), style = PnType.label, color = p.onSurface2)
            error?.let { Text(checkMessage(it) ?: "", style = PnType.label) }
            if (checking) Text(stringResource(R.string.checking), style = PnType.label)
        }
        if (added) {
            Text(stringResource(R.string.added), style = PnType.label, modifier = Modifier.padding(horizontal = 12.dp))
        } else {
            OutlinedButton(onAdd, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.add))
            }
        }
    }
}
