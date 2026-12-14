package org.privatenav.app.ui.nav

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.format.Distances
import org.privatenav.core.nav.CameraAlert
import org.privatenav.core.nav.displaySpeed
import org.privatenav.core.poi.PoiKind
import org.privatenav.core.settings.Units

/** Warning-sign colors, the same by day and night so the sign reads like a road sign (white, black, red border). */
private val SignWhite = Color(0xFFFFFFFF)
private val SignBlack = Color(0xFF16201C)
private val SignRed = Color(0xFFB3261E)

/**
 * The camera alert under the turn sign: "Speed camera", the distance and the tagged limit. TalkBack reads it once
 * as a polite live region ("Speed camera in 400 feet"), so it never interrupts a turn instruction.
 */
@Composable
fun CameraSign(alert: CameraAlert, units: Units, modifier: Modifier = Modifier) {
    val kind = stringResource(if (alert.poi.kind == PoiKind.RED_LIGHT_CAMERA) R.string.camera_red_light else R.string.camera_speed)
    val label = stringResource(R.string.camera_in, kind, Distances.long(alert.aheadM, units))
    Surface(
        color = SignWhite,
        contentColor = SignBlack,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(4.dp, SignRed),
        shadowElevation = 6.dp,
        modifier = modifier.clearAndSetSemantics {
            contentDescription = label
            liveRegion = LiveRegionMode.Polite
        },
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_camera), contentDescription = null, modifier = Modifier.size(40.dp))
            Column(Modifier.padding(start = 12.dp)) {
                Text(kind, style = PnType.driveM)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(Distances.short(alert.aheadM, units), style = PnType.driveM)
                    alert.poi.maxKmh?.let { kmh ->
                        Text(
                            "  ·  " + stringResource(R.string.camera_limit, displaySpeed(kmh.toDouble(), units), if (units == Units.MILES) "mph" else "km/h"),
                            style = PnType.driveM,
                        )
                    }
                }
            }
        }
    }
}
