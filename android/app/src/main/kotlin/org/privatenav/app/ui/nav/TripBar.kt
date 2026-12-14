package org.privatenav.app.ui.nav

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.format.Distances
import org.privatenav.core.settings.Units
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.max
import kotlin.math.roundToInt

fun timeLeftText(remainingS: Double?): String {
    val s = remainingS ?: return ""
    val min = max(1, (s / 60).roundToInt())
    return if (min < 60) "$min min" else "${min / 60} h ${min % 60} min"
}

@Composable
fun TripBar(
    remainingS: Double?,
    remainingM: Double?,
    units: Units,
    nowMs: Long,
    muted: Boolean,
    onEnd: () -> Unit,
    onOverview: () -> Unit,
    onToggleMute: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPnPalette.current
    val endLabel = stringResource(R.string.end_trip)
    Surface(color = p.surface, contentColor = p.onSurface, shadowElevation = 8.dp, modifier = modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = onEnd,
                colors = ButtonDefaults.buttonColors(containerColor = p.danger, contentColor = p.surface),
                modifier = Modifier.sizeIn(minWidth = 64.dp, minHeight = 64.dp).semantics { contentDescription = endLabel },
            ) { Text(stringResource(R.string.end), style = PnType.driveM) }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(timeLeftText(remainingS), style = PnType.driveL)
                if (remainingM != null && remainingS != null) {
                    val arrive = Instant.ofEpochMilli(nowMs + (remainingS * 1000).toLong()).atZone(ZoneId.systemDefault())
                        .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
                    Text(stringResource(R.string.trip_details, Distances.short(remainingM, units), arrive), style = PnType.driveM, color = p.onSurface2)
                }
            }
            IconButton(onClick = onToggleMute, modifier = Modifier.size(64.dp)) {
                Icon(
                    painterResource(if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume),
                    contentDescription = stringResource(if (muted) R.string.voice_off else R.string.voice_on),
                )
            }
            IconButton(onClick = onOverview, modifier = Modifier.size(64.dp)) {
                Icon(painterResource(R.drawable.ic_overview), contentDescription = stringResource(R.string.show_whole_route))
            }
        }
    }
}
