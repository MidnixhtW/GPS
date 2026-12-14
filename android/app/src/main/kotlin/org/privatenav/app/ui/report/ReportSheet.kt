package org.privatenav.app.ui.report

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.ui.components.ReportBadge
import org.privatenav.app.ui.components.typeLabel
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.hub.ReportType
import org.privatenav.core.reports.ReportFlowState

/** Tile order on the sheet, 2 × 3. */
val REPORT_TILES = listOf(
    ReportType.CRASH, ReportType.POLICE, ReportType.HAZARD,
    ReportType.CLOSED, ReportType.CONSTRUCTION, ReportType.STALLED,
)

/** True while the sheet or a report card takes the Report button's place. */
fun ReportFlowState.hidesReportButton(): Boolean = this !is ReportFlowState.Idle

/**
 * The report sheet while choosing, or the card in the bottom prompt spot after: "Crash reported" with
 * Undo during the 5 s window, then "Report canceled" or the failure line. Nothing shows when idle.
 */
@Composable
fun ReportSheet(
    state: ReportFlowState,
    onChoose: (ReportType) -> Unit,
    onCancel: () -> Unit,
    onUndo: () -> Unit,
    driving: Boolean,
    modifier: Modifier = Modifier,
) {
    when (state) {
        ReportFlowState.Idle -> Unit
        is ReportFlowState.Choosing -> Chooser(onChoose, onCancel, driving, modifier)
        is ReportFlowState.Pending -> Card(stringResource(R.string.report_sent, stringResource(typeLabel(state.type))), onUndo, modifier)
        is ReportFlowState.Sending -> Card(stringResource(R.string.report_sent, stringResource(typeLabel(state.type))), null, modifier)
        is ReportFlowState.Sent -> Card(stringResource(R.string.report_sent, stringResource(typeLabel(state.type))), null, modifier)
        ReportFlowState.Canceled -> Card(stringResource(R.string.report_canceled), null, modifier)
        is ReportFlowState.Failed -> Card(stringResource(R.string.report_failed), null, modifier)
    }
}

@Composable
private fun Chooser(onChoose: (ReportType) -> Unit, onCancel: () -> Unit, driving: Boolean, modifier: Modifier) {
    val p = LocalPnPalette.current
    Surface(
        color = p.surface,
        contentColor = p.onSurface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        shadowElevation = 12.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.report_sheet_title), style = PnType.title, modifier = Modifier.semantics { heading() })
            Text(stringResource(R.string.report_sheet_subtitle), style = PnType.body, color = p.onSurface2)
            REPORT_TILES.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { type -> Tile(type, { onChoose(type) }, Modifier.weight(1f)) }
                }
            }
            TextButton(
                onClick = onCancel,
                modifier = Modifier.fillMaxWidth().heightIn(min = if (driving) 64.dp else 56.dp),
            ) { Text(stringResource(R.string.cancel), style = PnType.driveM) }
        }
    }
}

@Composable
private fun Tile(type: ReportType, onClick: () -> Unit, modifier: Modifier) {
    val p = LocalPnPalette.current
    val name = stringResource(typeLabel(type))
    val label = stringResource(R.string.report_tile_label, name.lowercase())
    Surface(
        onClick = onClick,
        color = p.surface2,
        contentColor = p.onSurface,
        shape = RoundedCornerShape(20.dp),
        modifier = modifier.heightIn(min = 112.dp).clearAndSetSemantics {
            contentDescription = label
            role = Role.Button
            onClick { onClick(); true }
        },
    ) {
        Column(
            Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        ) {
            ReportBadge(type, size = 48.dp)
            Text(name, style = PnType.label, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun Card(text: String, onUndo: (() -> Unit)?, modifier: Modifier) {
    val p = LocalPnPalette.current
    Surface(
        color = p.onSurface,
        contentColor = p.surface,
        shape = RoundedCornerShape(20.dp),
        shadowElevation = 8.dp,
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp).heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = PnType.driveM, modifier = Modifier.weight(1f).padding(vertical = 12.dp))
            if (onUndo != null) {
                TextButton(onClick = onUndo, modifier = Modifier.heightIn(min = 64.dp)) {
                    Text(stringResource(R.string.undo), style = PnType.driveM, color = p.surface)
                }
            }
        }
    }
}

/** Dims the map behind the sheet; tapping it cancels. Screens draw it under the turn sign. */
@Composable
fun ReportScrim(onCancel: () -> Unit, modifier: Modifier = Modifier) {
    val cancel = stringResource(R.string.cancel)
    androidx.compose.foundation.layout.Box(
        modifier
            .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.32f))
            .clickable(onClickLabel = cancel, onClick = onCancel)
            .semantics { contentDescription = cancel },
    )
}
