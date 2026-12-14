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

/** The yellow Report button: 72 dp on the map, 88 dp while driving, with a dark ring. */
@Composable
fun ReportButton(onClick: () -> Unit, modifier: Modifier = Modifier, driving: Boolean = false) {
    val p = LocalPnPalette.current
    val label = stringResource(R.string.report_button_label)
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = p.report,
        contentColor = p.onReport,
        shadowElevation = 6.dp,
        modifier = modifier
            .size(if (driving) 88.dp else 72.dp)
            .border(2.5.dp, p.onReport, CircleShape)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                onClick { onClick(); true }
            },
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(painterResource(R.drawable.ic_report), contentDescription = null, modifier = Modifier.size(28.dp))
            Text(stringResource(R.string.report), style = PnType.label)
        }
    }
}
