package org.privatenav.app.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.privatenav.app.R
import org.privatenav.app.ui.components.PrimaryButton
import org.privatenav.app.ui.components.SecondaryButton
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.places.ParkingSpot

/** Parking-sign blue with a white "P", like the road sign; the same by day and night. */
private val ParkingBlue = Color(0xFF1F4FC4)

/** The saved spot's badge: a 56 dp blue "P" sign. Tapping it opens the spot's sheet. */
@Composable
fun ParkingBadge(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.parking_title)
    Surface(
        onClick = onClick,
        color = ParkingBlue,
        contentColor = Color.White,
        shape = RoundedCornerShape(12.dp),
        shadowElevation = 4.dp,
        modifier = modifier.size(56.dp).clearAndSetSemantics {
            contentDescription = label
            role = Role.Button
            onClick { onClick(); true }
        },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text("P", style = PnType.head.copy(fontSize = 30.sp, fontWeight = FontWeight.ExtraBold))
        }
    }
}

/**
 * "Your parking spot / Saved at 9:55. Stored only on this phone. / {note} [Forget] [Directions]". The note says where
 * Directions goes: "stay on this phone" inside a map, "sends it to your server" otherwise, none with no full server.
 */
@Composable
fun ParkingSheet(spot: ParkingSpot, note: ParkingNote?, onForget: () -> Unit, onDirections: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPnPalette.current
    val time = android.text.format.DateFormat.getTimeFormat(LocalContext.current).format(java.util.Date(spot.savedMs))
    Surface(
        color = p.surface,
        contentColor = p.onSurface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        shadowElevation = 12.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.parking_title), style = PnType.title, modifier = Modifier.semantics { heading() })
            Text(stringResource(R.string.parking_saved_at, time), style = PnType.body, color = p.onSurface2)
            when (note) {
                ParkingNote.ON_PHONE -> R.string.parking_route_note_local
                ParkingNote.SERVER -> R.string.parking_route_note
                null -> null
            }?.let { Text(stringResource(it), style = PnType.body, color = p.onSurface2) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SecondaryButton(stringResource(R.string.parking_forget), onForget, Modifier.weight(1f).heightIn(min = 56.dp))
                PrimaryButton(stringResource(R.string.parking_directions), onDirections, Modifier.weight(1f).heightIn(min = 56.dp))
            }
        }
    }
}
