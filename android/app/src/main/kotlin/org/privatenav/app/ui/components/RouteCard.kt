package org.privatenav.app.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.ui.preview.RouteCardUi
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType

@Composable
fun RouteCard(card: RouteCardUi, selected: Boolean, onSelect: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPnPalette.current
    Column(
        modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .border(if (selected) 2.dp else 1.dp, if (selected) p.guide else p.outline, RoundedCornerShape(12.dp))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.route_minutes, card.minutes), style = PnType.driveL)
            Text(card.tag, style = PnType.label, color = if (card.tag == "Fastest") p.guide else p.onSurface2, modifier = Modifier.padding(bottom = 4.dp))
        }
        Text(
            card.via?.let { stringResource(R.string.route_via, card.distanceText, it) } ?: card.distanceText,
            style = PnType.body,
        )
        Text(card.chips.joinToString(" · "), style = PnType.label, color = p.onSurface2)
    }
}
