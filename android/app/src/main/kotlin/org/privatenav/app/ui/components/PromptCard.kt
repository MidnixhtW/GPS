package org.privatenav.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.nav.FasterReason
import org.privatenav.core.nav.Prompt

/**
 * The one driving prompt: badge, subject, question and two equal half-width × 72 dp answers. A thin bar
 * drains over 10 s (hidden with reduced motion; the timer still runs). Announced as an assertive alert.
 */
@Composable
fun PromptCard(
    prompt: Prompt,
    secondsLeft: Int?,
    reducedMotion: Boolean,
    serverName: String,
    onLeft: () -> Unit,
    onRight: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPnPalette.current
    val title: String
    val body: String?
    val left: String?
    val right: String
    when (prompt) {
        is Prompt.StillThere -> {
            title = stringResource(R.string.reported_ahead, stringResource(typeLabel(prompt.report.type)))
            body = stringResource(R.string.still_there)
            left = stringResource(R.string.gone)
            right = stringResource(R.string.yes)
        }
        is Prompt.FasterRoute -> {
            title = stringResource(R.string.faster_route)
            val reason = stringResource(
                when (prompt.reason) {
                    FasterReason.CLOSURE -> R.string.reason_closure
                    FasterReason.CRASH -> R.string.reason_crash
                    FasterReason.TRAFFIC -> R.string.reason_traffic
                },
            )
            body = stringResource(R.string.saves_min, prompt.savesMin, reason)
            left = stringResource(R.string.keep)
            right = stringResource(R.string.switch_route)
        }
        is Prompt.LeftArea -> {
            title = stringResource(R.string.left_area_title, serverName)
            body = stringResource(R.string.left_area_body)
            left = null
            right = stringResource(R.string.ok)
        }
    }
    val pane = listOfNotNull(title, body).joinToString(" ")
    Surface(
        color = p.surface,
        contentColor = p.onSurface,
        shape = RoundedCornerShape(20.dp),
        shadowElevation = 10.dp,
        modifier = modifier.fillMaxWidth().semantics {
            liveRegion = LiveRegionMode.Assertive
            paneTitle = pane
        },
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (prompt is Prompt.StillThere) ReportBadge(prompt.report.type, Modifier.padding(end = 12.dp))
                Text(title, style = PnType.driveM)
            }
            body?.let { Text(it, style = if (prompt is Prompt.StillThere) PnType.driveL else PnType.body) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (left != null) {
                    Button(
                        onClick = onLeft,
                        colors = ButtonDefaults.buttonColors(containerColor = p.surface2, contentColor = p.onSurface),
                        modifier = Modifier.weight(1f).heightIn(min = 72.dp).testTag("prompt-left"),
                    ) { Text(left, style = PnType.driveM) }
                }
                Button(onClick = onRight, modifier = Modifier.weight(1f).heightIn(min = 72.dp).testTag("prompt-right")) {
                    Text(right, style = PnType.driveM)
                }
            }
            if (!reducedMotion && secondsLeft != null && prompt !is Prompt.LeftArea) {
                LinearProgressIndicator(
                    progress = { (secondsLeft / 10f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().testTag("prompt-timer"),
                    color = p.guide,
                    trackColor = p.surface3,
                )
            }
        }
    }
}
