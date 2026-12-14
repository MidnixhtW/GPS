package org.privatenav.app.ui.maps

import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.ui.settings.InfoRow
import org.privatenav.app.ui.settings.NavRow
import org.privatenav.app.ui.settings.SubPage
import org.privatenav.core.pack.CatalogEntry
import org.privatenav.core.pack.InstalledPack

@Composable
fun PackDetailsScreen(vm: MapsViewModel, id: String, onBack: () -> Unit) {
    val ui by vm.state.collectAsState()
    val pack = ui.installed.firstOrNull { it.id == id }
    LaunchedEffect(pack == null) { if (pack == null && ui.installed.isNotEmpty()) onBack() }
    if (pack == null) {
        SubPage(stringResource(R.string.maps_title), onBack) {}
        return
    }
    val older = ui.available?.firstOrNull { it.id == id && org.privatenav.core.pack.PackFormat.compareVersions(it.version, pack.version) < 0 }
    PackDetailsContent(
        pack, vm.signer(pack), older, onBack,
        onOlder = { e -> vm.download(e, overMobileData = !ui.wifiOnly, allowOlder = true); onBack() },
        onDelete = { vm.delete(pack); onBack() },
        traffic = vm.trafficMode(pack),
    )
}

@Composable
fun PackDetailsContent(
    pack: InstalledPack,
    signer: String?,
    older: CatalogEntry?,
    onBack: () -> Unit,
    onOlder: (CatalogEntry) -> Unit,
    onDelete: () -> Unit,
    traffic: org.privatenav.app.traffic.TrafficMode? = null,
) = SubPage(pack.manifest.name, onBack) {
    val m = pack.manifest
    InfoRow(stringResource(R.string.details_map_from), stringResource(R.string.details_map_from_value, MapsFormat.date(m.builtAt), MapsFormat.monthDay(m.osmTimestamp)))
    InfoRow(stringResource(R.string.details_size), MapsFormat.exact(m.phoneFiles.sumOf { it.installedBytes }))
    // This phone's traffic probe result for this version (spec §7.4): only its three answers, so no row until the
    // probe has run (on the first on-device route with a hub saved).
    val trafficText = when (traffic) {
        org.privatenav.app.traffic.TrafficMode.LIVE -> R.string.details_traffic_live
        org.privatenav.app.traffic.TrafficMode.REOPEN -> R.string.details_traffic_reopen
        org.privatenav.app.traffic.TrafficMode.OFF -> R.string.details_traffic_none
        null -> null
    }
    if (trafficText != null) InfoRow(stringResource(R.string.details_traffic), stringResource(trafficText))
    InfoRow(
        stringResource(R.string.details_signed),
        when (signer) {
            MapsViewModel.PINNED -> stringResource(R.string.details_signed_pinned)
            null -> stringResource(R.string.details_signed_unknown)
            else -> signer
        },
    )
    if (older != null) NavRow(stringResource(R.string.details_older), stringResource(R.string.details_older_sub)) { onOlder(older) }
    OutlinedButton(onClick = onDelete, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
        Text(stringResource(R.string.details_delete, m.name))
    }
}
