package org.privatenav.app

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

/** The id of the "Report hazard" launcher shortcut. */
const val REPORT_SHORTCUT_ID = "report_hazard"

/**
 * The "Report hazard" launcher shortcut. Reports are a hub feature (spec §7.8), so it is a dynamic shortcut,
 * published while a hub is saved and removed when none is. While a trip runs it reports a hazard at the current
 * spot, with the usual 5 s Undo; otherwise it just opens the app.
 */
object ReportShortcut {
    fun sync(context: Context, hub: Boolean) {
        runCatching {
            if (hub) {
                val intent = Intent(ACTION_REPORT_HAZARD).setClass(context, MainActivity::class.java)
                val info = ShortcutInfoCompat.Builder(context, REPORT_SHORTCUT_ID)
                    .setShortLabel(context.getString(R.string.shortcut_report_short))
                    .setLongLabel(context.getString(R.string.shortcut_report_long))
                    .setIcon(IconCompat.createWithResource(context, R.drawable.ic_shortcut_report))
                    .setIntent(intent)
                    .build()
                ShortcutManagerCompat.pushDynamicShortcut(context, info)
            } else {
                ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(REPORT_SHORTCUT_ID))
            }
        }
    }
}
