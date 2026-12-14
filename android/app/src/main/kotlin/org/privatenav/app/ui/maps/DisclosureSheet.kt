package org.privatenav.app.ui.maps

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.ui.components.LinkButton
import org.privatenav.app.ui.components.PrimaryButton
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType

/**
 * Shown before the first contact with a pack source (spec §7.7), and before each download with its sizes. Back or
 * the scrim closes it and contacts no one.
 */
@Composable
fun DisclosureSheet(
    sheet: DisclosureUi,
    onWifi: () -> Unit,
    onMobile: () -> Unit,
    onSeeMaps: () -> Unit,
    onOtherSource: () -> Unit,
    onImport: () -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalPnPalette.current
    val entry = sheet.entry
    val title = if (entry != null) stringResource(R.string.disclosure_title, entry.name) else stringResource(R.string.disclosure_title_list, sheet.host)
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f))
                // A tap outside closes it; screen readers use Back, so the scrim has no node of its own.
                .pointerInput(onDismiss) { detectTapGestures { onDismiss() } }
                .clearAndSetSemantics {},
        )
        Surface(
            color = p.surface, contentColor = p.onSurface, shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp), shadowElevation = 8.dp,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().semantics { paneTitle = title },
        ) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(title, style = PnType.title, modifier = Modifier.semantics { heading() })
                if (entry != null) {
                    Text(stringResource(R.string.disclosure_size, MapsFormat.approx(entry.downloadBytes), MapsFormat.approx(entry.diskBytes)), style = PnType.body)
                }
                val sees = stringResource(R.string.disclosure_sees_title, sheet.host)
                val body = when {
                    entry != null && sheet.github -> stringResource(R.string.disclosure_github, entry.name)
                    entry != null -> stringResource(R.string.disclosure_host, entry.name)
                    sheet.github -> stringResource(R.string.disclosure_github_list)
                    else -> stringResource(R.string.disclosure_host_list)
                }
                Text(buildAnnotatedString { withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(sees) }; append(" "); append(body) }, style = PnType.body)
                Text(stringResource(R.string.disclosure_way_out), style = PnType.body, color = p.onSurface2)
                if (entry != null) {
                    PrimaryButton(stringResource(R.string.disclosure_wifi), onWifi)
                    FilledTonalButton(onClick = onMobile, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                        Text(stringResource(R.string.disclosure_mobile), style = PnType.body)
                    }
                } else {
                    PrimaryButton(stringResource(R.string.disclosure_see_maps), onSeeMaps)
                }
                LinkButton(stringResource(R.string.disclosure_other_source), onOtherSource)
                LinkButton(stringResource(R.string.disclosure_import), onImport)
            }
        }
    }
}
