package org.privatenav.app.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.ui.components.ReportBadge
import org.privatenav.app.ui.components.typeLabel
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.hub.Report
import org.privatenav.core.hub.ReportSource
import org.privatenav.core.reports.reportAgeText

/** Details for a tapped report. "Still there?" only for drivers' reports that aren't your own. */
@Composable
fun ReportDetailsSheet(
    report: Report,
    nowMinute: Long,
    own: Boolean,
    onVote: (Boolean) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPnPalette.current
    Surface(
        color = p.surface,
        contentColor = p.onSurface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        shadowElevation = 8.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ReportBadge(report.type, size = 36.dp)
                Text(
                    stringResource(typeLabel(report.type)),
                    style = PnType.title,
                    modifier = Modifier.weight(1f).padding(start = 12.dp).semantics { heading() },
                )
                IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.cancel))
                }
            }
            Text(reportAgeText(report.createdMinute, report.lastConfirmedMinute, nowMinute), style = PnType.body)
            Text(
                stringResource(if (report.source == ReportSource.USER) R.string.from_drivers else R.string.from_official),
                style = PnType.label,
                color = p.onSurface2,
            )
            if (report.source == ReportSource.USER && !own) {
                Text(stringResource(R.string.still_there), style = PnType.driveM)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = { onVote(false) },
                        colors = ButtonDefaults.buttonColors(containerColor = p.surface2, contentColor = p.onSurface),
                        modifier = Modifier.weight(1f).heightIn(min = 72.dp),
                    ) { Text(stringResource(R.string.gone), style = PnType.driveM) }
                    Button(onClick = { onVote(true) }, modifier = Modifier.weight(1f).heightIn(min = 72.dp)) {
                        Text(stringResource(R.string.yes), style = PnType.driveM)
                    }
                }
            }
        }
    }
}
