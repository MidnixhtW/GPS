package org.privatenav.app.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType

/** The driving screen's 64 dp tonal "Find" button, left of Report. Quieter than Report: it is the second action. */
@Composable
fun FindButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPnPalette.current
    val label = stringResource(R.string.find_label)
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = p.surface,
        contentColor = p.onSurface,
        shadowElevation = 6.dp,
        modifier = modifier
            .size(64.dp)
            .border(1.5.dp, p.outline, CircleShape)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                onClick { onClick(); true }
            },
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(painterResource(R.drawable.ic_fuel), contentDescription = null, modifier = Modifier.size(24.dp))
            Text(stringResource(R.string.find), style = PnType.label)
        }
    }
}
