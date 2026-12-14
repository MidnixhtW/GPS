package org.privatenav.app.ui.maps

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.Button
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.packs.PackJob
import org.privatenav.app.ui.components.LinkButton
import org.privatenav.app.ui.preview.SwitchRow
import org.privatenav.app.ui.settings.NavRow
import org.privatenav.app.ui.settings.Section
import org.privatenav.app.ui.settings.SubPage
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.pack.CatalogEntry
import org.privatenav.core.pack.InstallProgress
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.pack.PackFormat
import org.privatenav.core.pack.PackInstallException

/** Everything the Maps screen can ask for. */
sealed interface MapsEvent {
    data object Back : MapsEvent
    data object GetMaps : MapsEvent
    data object SeeMaps : MapsEvent
    data class Choose(val entry: CatalogEntry) : MapsEvent
    data class Download(val entry: CatalogEntry, val overMobileData: Boolean) : MapsEvent
    data object DismissSheet : MapsEvent
    data class Pause(val id: String) : MapsEvent
    data class Resume(val id: String) : MapsEvent
    data class Cancel(val id: String) : MapsEvent
    data class Retry(val entry: CatalogEntry) : MapsEvent
    data class Details(val id: String) : MapsEvent
    data class Delete(val pack: InstalledPack) : MapsEvent
    data class WifiOnly(val on: Boolean) : MapsEvent
    data class AutoUpdate(val on: Boolean) : MapsEvent
    data object Source : MapsEvent
    data object Import : MapsEvent
    data object TrustedKeys : MapsEvent
}

@Composable
fun MapsScreen(
    vm: MapsViewModel,
    onBack: () -> Unit,
    onDetails: (String) -> Unit,
    onSource: () -> Unit,
    onTrustedKeys: () -> Unit,
    /** Opened from a map notice's "Get the map" or "Check for updates": start that at once (sheet first if needed). */
    checkOnOpen: () -> Boolean = { false },
) {
    val ui by vm.state.collectAsState()
    LaunchedEffect(Unit) { if (checkOnOpen()) vm.getMaps() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? -> uri?.let(vm::import) }
    MapsContent(ui) { e ->
        when (e) {
            MapsEvent.Back -> onBack()
            MapsEvent.GetMaps -> vm.getMaps()
            MapsEvent.SeeMaps -> vm.acceptAndList()
            is MapsEvent.Choose -> vm.choose(e.entry)
            is MapsEvent.Download -> vm.download(e.entry, e.overMobileData)
            MapsEvent.DismissSheet -> vm.dismissSheet()
            is MapsEvent.Pause -> vm.pause(e.id)
            is MapsEvent.Resume -> vm.resume(e.id)
            is MapsEvent.Cancel -> vm.cancel(e.id)
            is MapsEvent.Retry -> vm.retry(e.entry)
            is MapsEvent.Details -> onDetails(e.id)
            is MapsEvent.Delete -> vm.delete(e.pack)
            is MapsEvent.WifiOnly -> vm.set { it.copy(wifiOnly = e.on) }
            is MapsEvent.AutoUpdate -> vm.setAutoUpdate(e.on)
            MapsEvent.Source -> { vm.dismissSheet(); onSource() }
            MapsEvent.Import -> { vm.dismissSheet(); picker.launch(arrayOf("application/x-tar", "application/octet-stream")) }
            MapsEvent.TrustedKeys -> onTrustedKeys()
        }
    }
}

@Composable
fun MapsContent(ui: MapsUi, on: (MapsEvent) -> Unit) {
    val p = LocalPnPalette.current
    Box {
        SubPage(stringResource(R.string.maps_title), { on(MapsEvent.Back) }) {
            ui.message?.let { m ->
                Text(
                    when (m) {
                        is MapsMessage.Deleted -> stringResource(R.string.maps_deleted, m.name)
                        is MapsMessage.Installed -> stringResource(R.string.maps_installed, m.name)
                        is MapsMessage.ImportFailed -> importFailedText(m.reason)
                        MapsMessage.DownloadNotStarted -> stringResource(R.string.maps_download_not_started)
                    },
                    style = PnType.body,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            JobCard(ui, on)

            Section(stringResource(R.string.maps_on_phone))
            if (ui.installed.isEmpty()) Text(stringResource(R.string.maps_none), style = PnType.body, color = p.onSurface2)
            if (ui.installed.isNotEmpty() && !ui.engineAvailable) Text(stringResource(R.string.route_error_engine), style = PnType.body)
            ui.installed.forEach { pack ->
                val update = ui.available?.firstOrNull { it.id == pack.id && PackFormat.compareVersions(it.version, pack.version) > 0 }
                PackCard(pack, update, busy = MapsViewModel.jobId(ui.job) == pack.id && ui.job is PackJob.Running, on)
            }

            if (ui.installed.isNotEmpty()) {
                // Reads the catalog like "Get maps" (spec §7.8): the sheet first when this source wasn't disclosed.
                val upToDate = ui.available != null && ui.installed.none { p -> ui.available.any { it.id == p.id && PackFormat.compareVersions(it.version, p.version) > 0 } }
                val sub = when {
                    ui.loading -> stringResource(R.string.maps_checking)
                    ui.checkedAt != null && upToDate -> stringResource(R.string.maps_checked_up_to_date, MapsFormat.day(ui.checkedAt))
                    ui.checkedAt != null -> stringResource(R.string.maps_checked, MapsFormat.day(ui.checkedAt))
                    else -> null
                }
                NavRow(stringResource(R.string.maps_check_updates), sub) { on(MapsEvent.GetMaps) }
            }
            NavRow(stringResource(R.string.maps_get), stringResource(R.string.maps_get_sub)) { on(MapsEvent.GetMaps) }
            if (ui.loading) Text(stringResource(R.string.maps_loading), style = PnType.body, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (ui.listFailed) Text(stringResource(R.string.maps_list_failed), style = PnType.body, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            ui.available?.let { list ->
                Text(stringResource(R.string.maps_available), style = PnType.label, modifier = Modifier.padding(top = 8.dp))
                list.forEach { e -> AvailableRow(e, ui.installed.firstOrNull { it.id == e.id }, on) }
            }

            Section(stringResource(R.string.maps_title))
            SwitchRow(stringResource(R.string.maps_wifi_only), ui.wifiOnly, { on(MapsEvent.WifiOnly(it)) }, sub = stringResource(R.string.maps_wifi_only_sub))
            SwitchRow(stringResource(R.string.maps_auto), ui.autoUpdate, { on(MapsEvent.AutoUpdate(it)) }, sub = stringResource(R.string.maps_auto_sub, ui.sourceLabel))
            NavRow(stringResource(R.string.maps_source), ui.sourceLabel) { on(MapsEvent.Source) }
            NavRow(stringResource(R.string.maps_import), stringResource(R.string.maps_import_sub)) { on(MapsEvent.Import) }

            Section(stringResource(R.string.maps_advanced))
            NavRow(
                stringResource(R.string.maps_trusted_keys),
                if (ui.trustedKeys.isEmpty()) stringResource(R.string.maps_trusted_keys_sub_pinned) else stringResource(R.string.maps_trusted_keys_sub_more, ui.trustedKeys.size),
            ) { on(MapsEvent.TrustedKeys) }
        }
        ui.sheet?.let { sheet ->
            BackHandler { on(MapsEvent.DismissSheet) }
            DisclosureSheet(
                sheet,
                onWifi = { sheet.entry?.let { on(MapsEvent.Download(it, overMobileData = false)) } },
                onMobile = { sheet.entry?.let { on(MapsEvent.Download(it, overMobileData = true)) } },
                onSeeMaps = { on(MapsEvent.SeeMaps) },
                onOtherSource = { on(MapsEvent.Source) },
                onImport = { on(MapsEvent.Import) },
                onDismiss = { on(MapsEvent.DismissSheet) },
            )
        }
    }
}

@Composable
private fun PackCard(pack: InstalledPack, update: CatalogEntry?, busy: Boolean, on: (MapsEvent) -> Unit) {
    val p = LocalPnPalette.current
    val name = pack.manifest.name
    val size = pack.manifest.phoneFiles.sumOf { it.installedBytes }
    Column(Modifier.fillMaxWidth().background(p.surface2, RoundedCornerShape(12.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val detailsCd = stringResource(R.string.maps_details_cd, name)
        Column(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .semantics(mergeDescendants = true) { contentDescription = detailsCd; role = Role.Button }
                .clickable { on(MapsEvent.Details(pack.id)) },
        ) {
            Text(name, style = PnType.title)
            Text(stringResource(R.string.maps_card_line, MapsFormat.date(pack.manifest.builtAt), MapsFormat.exact(size)), style = PnType.label, color = p.onSurface2)
            update?.let { Text(stringResource(R.string.maps_update_available, MapsFormat.date(it.version)), style = PnType.label, color = p.guide) }
            if (pack.routingBroken) Text(stringResource(R.string.maps_routing_broken), style = PnType.label)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (update != null) {
                Button(onClick = { on(MapsEvent.Choose(update)) }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.maps_update)) }
            }
            OutlinedButton(onClick = { on(MapsEvent.Delete(pack)) }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.maps_delete)) }
        }
    }
}

@Composable
private fun AvailableRow(e: CatalogEntry, installed: InstalledPack?, on: (MapsEvent) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(e.name, style = PnType.body)
            Text(stringResource(R.string.maps_about, MapsFormat.approx(e.downloadBytes)), style = PnType.label, color = LocalPnPalette.current.onSurface2)
        }
        when {
            installed == null -> OutlinedButton(onClick = { on(MapsEvent.Choose(e)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.maps_download)) }
            PackFormat.compareVersions(e.version, installed.version) > 0 -> OutlinedButton(onClick = { on(MapsEvent.Choose(e)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.maps_update)) }
            else -> Text(stringResource(R.string.maps_installed_tag), style = PnType.label, modifier = Modifier.width(96.dp))
        }
    }
}

/** Progress, pause, failures and rollback for the current download (design section 13 state machine). */
@Composable
private fun JobCard(ui: MapsUi, on: (MapsEvent) -> Unit) {
    val p = LocalPnPalette.current
    val job = ui.job
    if (job == PackJob.Idle) return
    val entry = ui.jobEntry
    val id = MapsViewModel.jobId(job)
    val name = entry?.name ?: ui.installed.firstOrNull { it.id == id }?.manifest?.name ?: id?.replaceFirstChar { it.uppercase() } ?: ""
    Column(Modifier.fillMaxWidth().background(p.surface2, RoundedCornerShape(12.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when (job) {
            is PackJob.Running -> {
                val prog = job.progress
                val (done, total) = if (prog is InstallProgress.Downloading) prog.done to (if (prog.total > 0) prog.total else entry?.downloadBytes ?: 0L) else 0L to 0L
                Text(stringResource(R.string.disclosure_title, name), style = PnType.title)
                val cd = stringResource(R.string.pack_progress_cd, name)
                if (prog is InstallProgress.Downloading && total > 0) {
                    LinearProgressIndicator(progress = { done.toFloat() / total }, modifier = Modifier.fillMaxWidth().semantics { contentDescription = cd })
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().semantics { contentDescription = cd })
                }
                Text(
                    if (prog is InstallProgress.Verifying) stringResource(R.string.pack_verifying)
                    else stringResource(R.string.pack_downloading, MapsFormat.exact(done), MapsFormat.exact(total)),
                    style = PnType.body, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (id != null && prog is InstallProgress.Downloading) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { on(MapsEvent.Pause(id)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.pack_pause)) }
                        LinkButton(stringResource(R.string.cancel), { on(MapsEvent.Cancel(id)) })
                    }
                }
                Text(stringResource(R.string.pack_leave), style = PnType.label, color = p.onSurface2)
            }
            is PackJob.Paused -> {
                Text(stringResource(R.string.disclosure_title, name), style = PnType.title)
                Text(stringResource(R.string.pack_paused), style = PnType.body, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { on(MapsEvent.Resume(job.id)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.pack_resume)) }
                    LinkButton(stringResource(R.string.cancel), { on(MapsEvent.Cancel(job.id)) })
                }
            }
            is PackJob.Failed -> {
                val update = ui.installed.any { it.id == job.id }
                Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive }) {
                    Text(stringResource(if (update) R.string.pack_update_failed_title else R.string.pack_failed_title), style = PnType.title)
                    Text(
                        when (job.reason) {
                            PackInstallException.Reason.NOT_ENOUGH_SPACE -> stringResource(R.string.pack_no_space, name, MapsFormat.approx(entry?.diskBytes ?: 0))
                            PackInstallException.Reason.BAD_SIGNATURE -> stringResource(R.string.pack_bad_signature)
                            PackInstallException.Reason.OLDER_CATALOG, PackInstallException.Reason.OLDER_PACK -> stringResource(R.string.pack_older)
                            PackInstallException.Reason.INCOMPATIBLE -> stringResource(R.string.pack_incompatible)
                            PackInstallException.Reason.ID_MISMATCH, PackInstallException.Reason.BAD_FORMAT -> stringResource(R.string.pack_damaged)
                            PackInstallException.Reason.DOWNLOAD, null -> stringResource(R.string.pack_stopped)
                        },
                        style = PnType.body,
                    )
                }
                if (entry != null && (job.reason == PackInstallException.Reason.DOWNLOAD || job.reason == null)) {
                    Button(onClick = { on(MapsEvent.Retry(entry)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.pack_try_again)) }
                }
            }
            is PackJob.RolledBack -> {
                Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive }) {
                    Text(stringResource(R.string.pack_update_failed_title), style = PnType.title)
                    Text(stringResource(R.string.pack_rolled_back, name, MapsFormat.date(job.keptVersion)), style = PnType.body)
                }
            }
            PackJob.Idle -> Unit
        }
    }
}

/** Why an imported map file wasn't installed, in the design's words. */
@Composable
fun importFailedText(reason: PackInstallException.Reason?): String = when (reason) {
    PackInstallException.Reason.BAD_SIGNATURE -> stringResource(R.string.pack_bad_signature)
    PackInstallException.Reason.OLDER_PACK, PackInstallException.Reason.OLDER_CATALOG -> stringResource(R.string.pack_older)
    PackInstallException.Reason.INCOMPATIBLE -> stringResource(R.string.pack_incompatible)
    PackInstallException.Reason.NOT_ENOUGH_SPACE -> stringResource(R.string.pack_no_space_import)
    else -> stringResource(R.string.pack_damaged)
}
