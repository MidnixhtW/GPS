package org.privatenav.app.ui.search

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.places.Place
import org.privatenav.core.places.PlaceKind

@Composable
fun SearchScreen(vm: SearchViewModel, onBack: () -> Unit) {
    val p = LocalPnPalette.current
    val query by vm.query.collectAsState()
    val ui by vm.results.collectAsState()
    val saved by vm.saved.collectAsState()
    val note by vm.note.collectAsState()
    val name = vm.serverName ?: ""
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    Surface(color = p.surface, contentColor = p.onSurface, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.back))
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = vm::setQuery,
                    placeholder = { Text(stringResource(R.string.search_hint)) },
                    singleLine = true,
                    trailingIcon = if (query.isNotEmpty()) {
                        {
                            IconButton(onClick = { vm.setQuery("") }, modifier = Modifier.size(48.dp)) {
                                Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.clear_search))
                            }
                        }
                    } else {
                        null
                    },
                    modifier = Modifier.weight(1f).focusRequester(focus),
                )
            }
            when (val n = note) {
                SearchNote.OnPhone -> Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(painterResource(R.drawable.ic_phone), contentDescription = null, tint = p.onSurface2, modifier = Modifier.size(16.dp))
                    Text(stringResource(R.string.search_note_local), style = PnType.label, color = p.onSurface2, modifier = Modifier.padding(start = 8.dp))
                }
                is SearchNote.ToServer -> Text(
                    stringResource(R.string.search_note, n.name),
                    style = PnType.label,
                    color = p.onSurface2,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            when (val u = ui) {
                SearchUi.Empty -> {
                    LazyColumn {
                        items(saved, key = { it.kind.name + it.id }) { place -> SavedRow(place, { vm.pickSaved(place) }, { vm.remove(place) }) }
                        item { Message(stringResource(R.string.search_empty)) }
                    }
                }
                SearchUi.Loading -> Column {
                    // The bar is decorative; the words are the status, announced politely (WCAG 4.1.3).
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp).clearAndSetSemantics {})
                    Message(stringResource(R.string.searching))
                }
                is SearchUi.NoResults -> Message(stringResource(R.string.search_no_results, u.query))
                is SearchUi.NoLocalResults -> Column {
                    Message(stringResource(R.string.search_no_results_local, u.query))
                    // Never automatic (spec §7.3): only this tap sends what was typed, and only to that server.
                    u.server?.let { server -> ServerInsteadRow(server, onClick = vm::searchServerInstead) }
                }
                SearchUi.Offline -> Message(stringResource(R.string.search_offline, name))
                SearchUi.Unavailable -> Message(stringResource(R.string.search_unavailable))
                is SearchUi.Results -> LazyColumn {
                    items(u.items) { row ->
                        ResultRowView(row, name, onPick = { vm.pick(row) }, onSave = { kind -> vm.save(row, kind) })
                        HorizontalDivider(color = p.outline)
                    }
                }
            }
        }
    }
}

@Composable
private fun Message(text: String) {
    Text(
        text,
        style = PnType.body,
        color = LocalPnPalette.current.onSurface2,
        modifier = Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun ServerInsteadRow(server: String, onClick: () -> Unit) {
    val p = LocalPnPalette.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_search), contentDescription = null, tint = p.onSurface2)
        Column(Modifier.weight(1f).padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.search_server_instead, server), style = PnType.body.copy(fontWeight = PnType.label.fontWeight))
            Text(stringResource(R.string.search_server_instead_sub, server), style = PnType.label, color = p.onSurface2)
        }
    }
}

@DrawableRes
private fun placeIcon(kind: PlaceKind) = when (kind) {
    PlaceKind.HOME -> R.drawable.ic_home
    PlaceKind.WORK -> R.drawable.ic_work
    PlaceKind.FAVORITE -> R.drawable.ic_star
    PlaceKind.RECENT -> R.drawable.ic_history
}

@Composable
private fun SavedRow(place: Place, onPick: () -> Unit, onRemove: () -> Unit) {
    val p = LocalPnPalette.current
    val title = when (place.kind) {
        PlaceKind.HOME -> stringResource(R.string.home)
        PlaceKind.WORK -> stringResource(R.string.work)
        else -> place.name
    }
    val sub = if (place.kind == PlaceKind.HOME || place.kind == PlaceKind.WORK) place.name else place.detail
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onPick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(placeIcon(place.kind)), contentDescription = null, tint = p.guide)
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(title, style = PnType.body.copy(fontWeight = PnType.label.fontWeight))
            sub?.let { Text(it, style = PnType.label, color = p.onSurface2, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        // Every saved place can be erased from the phone, Home and Work included.
        IconButton(onClick = onRemove, modifier = Modifier.size(48.dp)) {
            Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.remove_stop, place.name))
        }
    }
}

@Composable
private fun ResultRowView(row: ResultRow, serverName: String, onPick: () -> Unit, onSave: (PlaceKind) -> Unit) {
    val p = LocalPnPalette.current
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onPick).padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_place), contentDescription = null, tint = p.onSurface2)
        Column(Modifier.weight(1f).padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(row.result.name, style = PnType.body.copy(fontWeight = PnType.label.fontWeight))
            val sub = listOfNotNull(row.result.detail, row.distanceText).joinToString(" · ")
            if (sub.isNotEmpty()) Text(sub, style = PnType.label, color = p.onSurface2)
            if (row.outside) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_shield), contentDescription = null, tint = p.onSurface2, modifier = Modifier.size(14.dp))
                    Text(stringResource(R.string.outside_area, serverName), style = PnType.label, color = p.onSurface2, modifier = Modifier.padding(start = 4.dp))
                }
            }
        }
        Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.size(48.dp)) {
                Icon(painterResource(R.drawable.ic_more), contentDescription = stringResource(R.string.more_options, row.result.name))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.save_home)) }, onClick = { menu = false; onSave(PlaceKind.HOME) })
                DropdownMenuItem(text = { Text(stringResource(R.string.save_work)) }, onClick = { menu = false; onSave(PlaceKind.WORK) })
                DropdownMenuItem(text = { Text(stringResource(R.string.save_favorite)) }, onClick = { menu = false; onSave(PlaceKind.FAVORITE) })
            }
        }
    }
}
