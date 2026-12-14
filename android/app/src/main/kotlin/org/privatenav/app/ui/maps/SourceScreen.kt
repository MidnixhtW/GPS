package org.privatenav.app.ui.maps

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.ui.components.PrimaryButton
import org.privatenav.app.ui.settings.SubPage
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType

/** Download source: GitHub or a custom map list address. Changing it shows the disclosure again before any contact. */
@Composable
fun SourceScreen(vm: MapsViewModel, onBack: () -> Unit) {
    val ui by vm.state.collectAsState()
    // The page closes once the new source is saved, so nothing reads the old one after it closes (final review, P1 M4).
    SourceContent(ui.sourceUrl, onBack, onSave = { url -> vm.setSource(url, onSaved = onBack) })
}

@Composable
fun SourceContent(current: String?, onBack: () -> Unit, onSave: (String?) -> Boolean) = SubPage(stringResource(R.string.maps_source), onBack) {
    val p = LocalPnPalette.current
    var custom by remember { mutableStateOf(current != null) }
    var url by remember { mutableStateOf(current ?: "") }
    var bad by remember { mutableStateOf(false) }
    Text(stringResource(R.string.source_body), style = PnType.body)
    Column(Modifier.selectableGroup()) {
        Option(stringResource(R.string.source_github), stringResource(R.string.source_github_sub), !custom) { custom = false; if (current != null) onSave(null) }
        Option(stringResource(R.string.source_custom), stringResource(R.string.source_custom_sub), custom) { custom = true }
    }
    if (custom) {
        OutlinedTextField(
            value = url, onValueChange = { url = it; bad = false },
            label = { Text(stringResource(R.string.source_url)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        if (bad) Text(stringResource(R.string.source_bad_url), style = PnType.body, color = p.danger, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive })
        PrimaryButton(stringResource(R.string.source_save), { bad = !onSave(url) }, enabled = url.isNotBlank())
    }
    Text(stringResource(R.string.source_checked), style = PnType.label, color = p.onSurface2)
    Text(stringResource(R.string.source_after), style = PnType.label, color = p.onSurface2)
}

@Composable
private fun Option(title: String, sub: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.padding(start = 12.dp)) {
            Text(title, style = PnType.body)
            Text(sub, style = PnType.label, color = LocalPnPalette.current.onSurface2)
        }
    }
}
