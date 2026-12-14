package org.privatenav.app.ui.nav

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.stadiamaps.ferrostar.composeui.views.components.speedlimit.USStyleSpeedLimitView
import com.stadiamaps.ferrostar.composeui.views.components.speedlimit.ViennaConventionStyleSpeedLimitView
import com.stadiamaps.ferrostar.core.measurement.MeasurementSpeed
import com.stadiamaps.ferrostar.core.measurement.MeasurementSpeedUnit
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.nav.displaySpeed
import org.privatenav.core.settings.Units

fun speedLabel(speedKmh: Double?, limitKmh: Double?, units: Units, over: Boolean = false): String {
    val unitLong = if (units == Units.MILES) "miles per hour" else "kilometers per hour"
    val speed = "Your speed ${displaySpeed(speedKmh ?: 0.0, units)} $unitLong."
    val withLimit = if (limitKmh == null) speed else "$speed Speed limit ${displaySpeed(limitKmh, units)}."
    return if (over) "$withLimit Over the speed limit." else withLimit
}

@Composable
fun SpeedCluster(speedKmh: Double?, limitKmh: Double?, units: Units, over: Boolean, modifier: Modifier = Modifier) {
    val p = LocalPnPalette.current
    val label = speedLabel(speedKmh, limitKmh, units, over)
    Row(
        modifier.clearAndSetSemantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            shape = CircleShape,
            color = if (over) p.danger else p.surface,
            contentColor = if (over) p.surface else p.onSurface,
            shadowElevation = 4.dp,
            border = if (over) androidx.compose.foundation.BorderStroke(4.dp, p.surface) else null,
            modifier = Modifier.size(80.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(displaySpeed(speedKmh ?: 0.0, units).toString(), style = PnType.driveL)
                    Text(if (units == Units.MILES) "mph" else "km/h", style = PnType.label)
                }
            }
        }
        if (limitKmh != null) {
            val limit = MeasurementSpeed(limitKmh, MeasurementSpeedUnit.KilometersPerHour)
            if (units == Units.MILES) {
                USStyleSpeedLimitView(speedLimit = limit, units = MeasurementSpeedUnit.MilesPerHour)
            } else {
                ViennaConventionStyleSpeedLimitView(speedLimit = limit, units = MeasurementSpeedUnit.KilometersPerHour)
            }
        }
    }
}
