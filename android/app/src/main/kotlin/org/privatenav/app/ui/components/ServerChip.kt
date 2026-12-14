package org.privatenav.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType

/** Shield + server name. Tapping opens What We Send. */
@Composable
fun ServerChip(name: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPnPalette.current
    val label = stringResource(R.string.server_chip_label, name)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = p.surface,
        contentColor = p.onSurface,
        shadowElevation = 4.dp,
        modifier = modifier.heightIn(min = 48.dp).clearAndSetSemantics {
            contentDescription = label
            role = Role.Button
            onClick { onClick(); true }
        },
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(painterResource(R.drawable.ic_shield), contentDescription = null, tint = p.guide, modifier = Modifier.size(18.dp))
            Text(name, style = PnType.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
