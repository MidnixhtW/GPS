package org.privatenav.app.ui.preview

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.ui.components.PrimaryButton
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.routing.RouteOptions

@Composable
fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit, sub: String? = null, enabled: Boolean = true) {
    val p = LocalPnPalette.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = PnType.body)
            sub?.let { Text(it, style = PnType.label, color = p.onSurface2) }
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.padding(start = 12.dp))
    }
}

/** Three avoid switches, saved to settings. */
@Composable
fun RouteOptionsSheet(options: RouteOptions, onChange: (RouteOptions) -> Unit, onDone: () -> Unit) {
    val p = LocalPnPalette.current
    Surface(color = p.surface, contentColor = p.onSurface, shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp), shadowElevation = 8.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(stringResource(R.string.route_options), style = PnType.title, modifier = Modifier.semantics { heading() })
            SwitchRow(stringResource(R.string.avoid_tolls), options.avoidTolls, { onChange(options.copy(avoidTolls = it)) })
            SwitchRow(stringResource(R.string.avoid_highways), options.avoidHighways, { onChange(options.copy(avoidHighways = it)) })
            SwitchRow(stringResource(R.string.avoid_ferries), options.avoidFerries, { onChange(options.copy(avoidFerries = it)) })
            PrimaryButton(stringResource(R.string.done), onDone)
        }
    }
}
