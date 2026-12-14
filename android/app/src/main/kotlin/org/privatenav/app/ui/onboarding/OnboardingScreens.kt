package org.privatenav.app.ui.onboarding

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.location.LocationPermission
import org.privatenav.app.ui.components.LinkButton
import org.privatenav.app.ui.components.PrimaryButton
import org.privatenav.app.ui.components.SecondaryButton
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.server.CheckResult
import org.privatenav.app.ui.maps.DisclosureSheet
import org.privatenav.app.ui.maps.MapsFormat
import org.privatenav.app.ui.maps.importFailedText
import org.privatenav.app.ui.settings.CommunityRow
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.selection.selectableGroup

@Composable
private fun Page(content: @Composable () -> Unit) {
    val p = LocalPnPalette.current
    Surface(color = p.surface, contentColor = p.onSurface, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) { content() }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, style = PnType.head, modifier = Modifier.semantics { heading() })
}

@Composable
fun WelcomeScreen(onStart: () -> Unit) = Page {
    val p = LocalPnPalette.current
    Heading(stringResource(R.string.welcome_title))
    Text(stringResource(R.string.welcome_tagline), style = PnType.title)
    Text(stringResource(R.string.welcome_body), style = PnType.body)
    Text(stringResource(R.string.welcome_no_account), style = PnType.body)
    Text(stringResource(R.string.welcome_no_ads), style = PnType.body)
    Spacer(Modifier.heightIn(min = 8.dp))
    PrimaryButton(stringResource(R.string.welcome_start), onStart)
    Text(stringResource(R.string.welcome_foss), style = PnType.label, color = p.onSurface2)
}

/** Explains a check result in the design's words, or null when there is nothing to say. */
@Composable
fun checkMessage(r: CheckResult?): String? = when (r) {
    null -> null
    CheckResult.Unreachable, CheckResult.InvalidAddress -> stringResource(R.string.check_unreachable)
    CheckResult.NotPrivateNav -> stringResource(R.string.check_not_private_nav)
    is CheckResult.Found -> if (r.server.logsOff) stringResource(R.string.check_logs_off) else stringResource(R.string.check_logs_on)
}

@Composable
fun ChooseServerScreen(vm: OnboardingViewModel) = Page {
    val p = LocalPnPalette.current
    val selected by vm.selected.collectAsState()
    val other by vm.other.collectAsState()
    val check by vm.check.collectAsState()
    val checking by vm.checking.collectAsState()
    var address by remember { mutableStateOf("") }

    Heading(stringResource(R.string.choose_title))
    Text(stringResource(R.string.choose_body), style = PnType.body)
    vm.community.forEach { entry ->
        val isSel = selected == entry
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = 64.dp)
                .border(if (isSel) 2.dp else 1.dp, if (isSel) p.guide else p.outline, RoundedCornerShape(12.dp))
                .selectable(selected = isSel, role = Role.RadioButton, onClick = { vm.select(entry) })
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = isSel, onClick = null)
            Column(Modifier.padding(start = 12.dp)) {
                Text(entry.name, style = PnType.body.copy(fontWeight = PnType.title.fontWeight))
                Text(entry.area, style = PnType.label, color = p.onSurface2)
            }
        }
    }
    Text(stringResource(R.string.choose_other), style = PnType.label)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            placeholder = { Text(stringResource(R.string.choose_other_hint)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.weight(1f),
        )
        Button(onClick = { vm.checkOther(address) }, enabled = address.isNotBlank() && !checking, modifier = Modifier.heightIn(min = 56.dp)) {
            Text(stringResource(R.string.check))
        }
    }
    val message = if (checking) stringResource(R.string.checking) else checkMessage(check)
    if (message != null) {
        Text(
            (other?.info?.name?.let { "$it. " } ?: "") + message,
            style = PnType.body,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    Text(stringResource(R.string.choose_footer), style = PnType.label, color = p.onSurface2)
    val name = other?.info?.name ?: selected?.name
    PrimaryButton(
        text = if (name == null) stringResource(R.string.choose_disabled) else stringResource(R.string.choose_use, name),
        onClick = { vm.confirmAsync() },
        enabled = name != null && !checking,
    )
}

@Composable
fun AllowLocationScreen(vm: OnboardingViewModel, onWhatWeSend: () -> Unit) = Page {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.afterLocation() }
    Heading(stringResource(R.string.location_title))
    Text(stringResource(R.string.location_body), style = PnType.body)
    vm.primaryName?.let { Text(stringResource(R.string.location_where, it), style = PnType.body) }
    // Speeds go to a hub: with none saved (the map-first path) the switch waits for Reports and traffic.
    if (vm.hasServer) ShareSpeedsRow(vm)
    LinkButton(stringResource(R.string.see_what_we_send), onWhatWeSend)
    PrimaryButton(stringResource(R.string.location_allow), { launcher.launch(LocationPermission.requestSet) })
    SecondaryButton(stringResource(R.string.not_now), { vm.afterLocation() })
}

@Composable
private fun ShareSpeedsRow(vm: OnboardingViewModel) {
    val p = LocalPnPalette.current
    val share by vm.shareSpeeds.collectAsState()
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 64.dp)
            .toggleable(value = share, role = Role.Switch, onValueChange = { vm.setShareSpeeds(it) })
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.share_speeds), style = PnType.body.copy(fontWeight = PnType.title.fontWeight))
            Text(stringResource(R.string.share_speeds_onboarding), style = PnType.label, color = p.onSurface2)
        }
        Switch(checked = share, onCheckedChange = null, modifier = Modifier.padding(start = 12.dp))
    }
}

/** A full-width row that acts as one button: title, and a line under it. */
@Composable
private fun ListButton(title: String, sub: String, onClick: () -> Unit) {
    val p = LocalPnPalette.current
    Column(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp),
    ) {
        Text(title, style = PnType.body.copy(fontWeight = PnType.title.fontWeight))
        Text(sub, style = PnType.label, color = p.onSurface2)
    }
}

/**
 * First run, step 2 (spec §7.8, mockup v2-get-map): the maps from the bundled catalog snapshot, so showing the list
 * contacts no one. The button opens the download sheet; "Import a map file" and "I use my own server" are the ways
 * around a download.
 */
@Composable
fun GetMapScreen(vm: OnboardingViewModel, onOtherSource: () -> Unit) {
    val p = LocalPnPalette.current
    val chosen by vm.pack.collectAsState()
    val sheet by vm.sheet.collectAsState()
    val failed by vm.importFailed.collectAsState()
    val notStarted by vm.downloadNotStarted.collectAsState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? -> uri?.let(vm::import) }
    val pick = { picker.launch(arrayOf("application/x-tar", "application/octet-stream")) }
    Box {
        Page {
            Heading(stringResource(R.string.getmap_title))
            Text(stringResource(R.string.getmap_body), style = PnType.body)
            if (vm.packs.isEmpty()) Text(stringResource(R.string.getmap_none), style = PnType.body)
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                vm.packs.forEach { entry ->
                    val isSel = chosen?.id == entry.id
                    Row(
                        Modifier.fillMaxWidth()
                            .heightIn(min = 64.dp)
                            .border(if (isSel) 2.dp else 1.dp, if (isSel) p.guide else p.outline, RoundedCornerShape(12.dp))
                            .selectable(selected = isSel, role = Role.RadioButton, onClick = { vm.choosePack(entry) })
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = isSel, onClick = null)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(entry.name, style = PnType.body.copy(fontWeight = PnType.title.fontWeight))
                            Text(stringResource(R.string.maps_about, MapsFormat.approx(entry.downloadBytes)), style = PnType.label, color = p.onSurface2)
                        }
                    }
                }
            }
            ListButton(stringResource(R.string.maps_import), stringResource(R.string.getmap_import_sub), pick)
            ListButton(stringResource(R.string.getmap_own), stringResource(R.string.getmap_own_sub), vm::useOwnServer)
            Text(stringResource(R.string.getmap_footer), style = PnType.label, color = p.onSurface2)
            failed?.let { f ->
                Text(importFailedText(f.reason), style = PnType.body, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            if (notStarted) {
                Text(stringResource(R.string.maps_download_not_started), style = PnType.body, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            val c = chosen
            PrimaryButton(
                text = if (c == null) stringResource(R.string.getmap_disabled) else stringResource(R.string.getmap_get, c.name),
                onClick = vm::openSheet,
                enabled = c != null,
            )
        }
        sheet?.let { s ->
            BackHandler { vm.dismissSheet() }
            DisclosureSheet(
                s,
                onWifi = { vm.download(overMobileData = false) },
                onMobile = { vm.download(overMobileData = true) },
                onSeeMaps = {},
                onOtherSource = onOtherSource,
                onImport = { vm.dismissSheet(); pick() },
                onDismiss = vm::dismissSheet,
            )
        }
    }
}

/**
 * First run, the optional last step (spec §7.8, mockup v2-reports-traffic). Not now is a full answer. Adding a hub
 * contacts only that hub; once one is saved, the speed-sharing switch (and its disclosure) is shown here.
 */
@Composable
fun ReportsTrafficScreen(vm: OnboardingViewModel) = Page {
    val p = LocalPnPalette.current
    val servers by vm.servers.collectAsState()
    val checkingHub by vm.checkingHub.collectAsState()
    val errors by vm.hubErrors.collectAsState()
    val other by vm.other.collectAsState()
    val check by vm.check.collectAsState()
    val checking by vm.checking.collectAsState()
    var address by remember { mutableStateOf("") }

    Column {
        Heading(stringResource(R.string.rt_title))
        Text(stringResource(R.string.rt_optional), style = PnType.label, color = p.onSurface2)
    }
    Text(stringResource(R.string.rt_body), style = PnType.body)
    Text(stringResource(R.string.rt_community), style = PnType.title, modifier = Modifier.semantics { heading() })
    vm.community.forEach { entry ->
        CommunityRow(
            entry,
            added = servers.any { it.address == entry.address },
            checking = checkingHub == entry.address,
            error = errors[entry.address],
            enabled = checkingHub == null,
            onAdd = { vm.addHub(entry) },
        )
    }
    Text(stringResource(R.string.rt_add_by_address), style = PnType.title, modifier = Modifier.semantics { heading() })
    Text(stringResource(R.string.rt_add_by_address_sub), style = PnType.label, color = p.onSurface2)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            label = { Text(stringResource(R.string.rt_address)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.weight(1f),
        )
        Button(onClick = { vm.checkOther(address) }, enabled = address.isNotBlank() && !checking, modifier = Modifier.heightIn(min = 56.dp)) {
            Text(stringResource(R.string.check))
        }
    }
    val message = if (checking) stringResource(R.string.checking) else checkMessage(check)
    if (message != null) {
        Text((other?.info?.name?.let { "$it. " } ?: "") + message, style = PnType.body, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
    other?.let { found ->
        if (servers.none { it.address == found.address }) {
            SecondaryButton(stringResource(R.string.add_this_server), vm::addOther)
        } else {
            Text(stringResource(R.string.added), style = PnType.label)
        }
    }
    Text(stringResource(R.string.rt_footer), style = PnType.label, color = p.onSurface2)
    if (servers.isNotEmpty()) {
        ShareSpeedsRow(vm)
        PrimaryButton(stringResource(R.string.rt_done), vm::finish)
    } else {
        SecondaryButton(stringResource(R.string.not_now), vm::finish)
    }
}
