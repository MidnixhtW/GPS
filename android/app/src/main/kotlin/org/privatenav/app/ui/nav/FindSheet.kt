package org.privatenav.app.ui.nav

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.format.Distances
import org.privatenav.core.poi.Found
import org.privatenav.core.poi.PoiKind
import org.privatenav.core.settings.Units

/** Socket kinds as drivers know them. */
fun socketName(s: String): String = when (s) {
    "ccs" -> "CCS"
    "type2" -> "Type 2"
    "type1" -> "Type 1"
    "chademo" -> "CHAdeMO"
    "tesla_supercharger" -> "Tesla"
    "nacs" -> "NACS"
    else -> s.replace('_', ' ')
}

/** "Along the route": four tiles, then one kind's list of up to 3 rows. Replaces the bottom bar while open. */
@Composable
fun FindSheet(
    find: FindUi,
    units: Units,
    serverName: String,
    onKind: (PoiKind) -> Unit,
    onChoose: (Found) -> Unit,
    onHud: () -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPnPalette.current
    Surface(
        color = p.surface,
        contentColor = p.onSurface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        shadowElevation = 12.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (find) {
                FindUi.Menu -> Menu(onKind, onHud)
                is FindUi.Results -> Results(find, units, serverName, onChoose)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (find is FindUi.Results) {
                    TextButton(onClick = onBack, modifier = Modifier.weight(1f).heightIn(min = 64.dp)) {
                        Text(stringResource(R.string.back), style = PnType.driveM)
                    }
                }
                TextButton(onClick = onClose, modifier = Modifier.weight(1f).heightIn(min = 64.dp)) {
                    Text(stringResource(R.string.cancel), style = PnType.driveM)
                }
            }
        }
    }
}

@Composable
private fun Menu(onKind: (PoiKind) -> Unit, onHud: () -> Unit) {
    Text(stringResource(R.string.find_title), style = PnType.title, modifier = Modifier.semantics { heading() })
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Tile(R.drawable.ic_fuel, stringResource(R.string.find_fuel), stringResource(R.string.find_fuel_label), { onKind(PoiKind.FUEL) }, Modifier.weight(1f))
        Tile(R.drawable.ic_charging, stringResource(R.string.find_charging), stringResource(R.string.find_charging_label), { onKind(PoiKind.CHARGING) }, Modifier.weight(1f))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Tile(R.drawable.ic_parking, stringResource(R.string.find_parking), stringResource(R.string.find_parking_label), { onKind(PoiKind.PARKING) }, Modifier.weight(1f))
        Tile(R.drawable.ic_hud, stringResource(R.string.find_hud), stringResource(R.string.find_hud), onHud, Modifier.weight(1f))
    }
}

@Composable
private fun Tile(icon: Int, name: String, label: String, onClick: () -> Unit, modifier: Modifier) {
    val p = LocalPnPalette.current
    Surface(
        onClick = onClick,
        color = p.surface2,
        contentColor = p.onSurface,
        shape = RoundedCornerShape(20.dp),
        modifier = modifier.heightIn(min = 112.dp).clearAndSetSemantics {
            contentDescription = label
            role = Role.Button
            onClick { onClick(); true }
        },
    ) {
        Column(
            Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        ) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(40.dp))
            Text(name, style = PnType.label, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun Results(find: FindUi.Results, units: Units, serverName: String, onChoose: (Found) -> Unit) {
    val p = LocalPnPalette.current
    val title = when (find.kind) {
        PoiKind.FUEL -> R.string.find_fuel
        PoiKind.CHARGING -> R.string.find_charging
        else -> R.string.find_parking
    }
    Text(stringResource(title), style = PnType.title, modifier = Modifier.semantics { heading() })
    when {
        find.outside -> Text(stringResource(R.string.find_outside, serverName), style = PnType.body, color = p.onSurface2)
        find.items.isEmpty() -> Text(
            stringResource(
                when (find.kind) {
                    PoiKind.FUEL -> R.string.find_none_fuel
                    PoiKind.CHARGING -> R.string.find_none_charging
                    else -> R.string.find_none_parking
                },
            ),
            style = PnType.body,
            color = p.onSurface2,
        )
        else -> find.items.forEach { FoundRow(it, units, onChoose) }
    }
}

@Composable
private fun FoundRow(found: Found, units: Units, onChoose: (Found) -> Unit) {
    val p = LocalPnPalette.current
    val name = found.poi.name ?: stringResource(NavigationViewModel.defaultPlaceName(found.poi.kind))
    val parking = found.poi.kind == PoiKind.PARKING
    val meters = found.aheadM ?: found.distanceM
    val where = stringResource(if (parking) R.string.find_from_end else R.string.find_ahead, Distances.short(meters, units))
    val spokenWhere = stringResource(if (parking) R.string.find_from_end else R.string.find_ahead, Distances.long(meters, units))
    val sockets = found.poi.sockets.joinToString(", ", transform = ::socketName)
    val action = stringResource(if (parking) R.string.find_make_destination else R.string.find_add_stop)
    val label = listOf(name, spokenWhere, sockets).filter { it.isNotEmpty() }.joinToString(", ") + ". " + action
    Surface(
        onClick = { onChoose(found) },
        color = p.surface2,
        contentColor = p.onSurface,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).clearAndSetSemantics {
            contentDescription = label
            role = Role.Button
            onClick { onChoose(found); true }
        },
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.Center) {
            Text(name, style = PnType.driveM, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOf(where, sockets).filter { it.isNotEmpty() }.joinToString("  ·  "), style = PnType.label, color = p.onSurface2)
        }
    }
}
