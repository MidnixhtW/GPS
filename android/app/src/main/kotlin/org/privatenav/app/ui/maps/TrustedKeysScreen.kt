package org.privatenav.app.ui.maps

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.ui.components.PrimaryButton
import org.privatenav.app.ui.settings.SubPage
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.pack.TrustedKey

@Composable
fun TrustedKeysScreen(vm: MapsViewModel, onBack: () -> Unit) {
    val ui by vm.state.collectAsState()
    TrustedKeysContent(ui.trustedKeys, onBack, onAdd = vm::addKey, onRemove = vm::removeKey)
}

@Composable
fun TrustedKeysContent(
    keys: List<TrustedKey>,
    onBack: () -> Unit,
    onAdd: (name: String, keyId: String, publicKey: String) -> Boolean,
    onRemove: (String) -> Unit,
) = SubPage(stringResource(R.string.maps_trusted_keys), onBack) {
    val p = LocalPnPalette.current
    var adding by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().heightIn(min = 56.dp).semantics(mergeDescendants = true) {}) {
        Text(stringResource(R.string.keys_pinned), style = PnType.body)
        Text(stringResource(R.string.keys_pinned_sub), style = PnType.label, color = p.onSurface2)
    }
    keys.forEach { k ->
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(k.label, style = PnType.body)
                Text(k.keyId, style = PnType.label, color = p.onSurface2)
            }
            val cd = stringResource(R.string.keys_remove_cd, k.label)
            OutlinedButton(onClick = { onRemove(k.keyId) }, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = cd }) {
                Text(stringResource(R.string.keys_remove))
            }
        }
    }
    if (!adding) {
        OutlinedButton(onClick = { adding = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(stringResource(R.string.keys_add)) }
        return@SubPage
    }
    // The warning sits above the fields, always (design section 13 warning box).
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).background(p.surface2, RoundedCornerShape(12.dp))) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(p.danger))
        Text(stringResource(R.string.keys_warning), style = PnType.body, modifier = Modifier.padding(12.dp))
    }
    var name by remember { mutableStateOf("") }
    var id by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var bad by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.keys_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(id, { id = it }, label = { Text(stringResource(R.string.keys_id)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            key, { key = it; bad = false }, label = { Text(stringResource(R.string.keys_public)) },
            supportingText = { Text(stringResource(R.string.keys_public_hint)) }, modifier = Modifier.fillMaxWidth(),
        )
        if (bad) Text(stringResource(R.string.keys_bad), style = PnType.body, color = p.danger, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive })
        PrimaryButton(stringResource(R.string.keys_trust), {
            if (onAdd(name, id, key)) { adding = false; name = ""; id = ""; key = "" } else bad = true
        }, enabled = name.isNotBlank() && id.isNotBlank() && key.isNotBlank())
    }
}
