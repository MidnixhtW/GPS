package org.privatenav.app

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

/**
 * The id of the "Report hazard" launcher shortcut. Not v1.1's "report_hazard": a copy of that manifest shortcut pinned
 * to the home screen stays as an immutable shortcut with that id, so a dynamic one under it could be refused.
 */
const val REPORT_SHORTCUT_ID = "report_hazard_v2"

/**
 * The "Report hazard" launcher shortcut. Reports are a hub feature (spec §7.8), so it is a dynamic shortcut,
 * published while a hub is saved and removed when none is; a copy pinned to the home screen is disabled meanwhile
 * (it would open the app and do nothing). While a trip runs it reports a hazard at the current spot, with the usual
 * 5 s Undo; otherwise it just opens the app.
 */
object ReportShortcut {
    /** The launcher calls this uses (ShortcutManagerCompat; a fake in tests). */
    interface Launcher {
        fun publish(context: Context, info: ShortcutInfoCompat)
        fun withdraw(context: Context, id: String, disabledMessage: String)
    }

    object Compat : Launcher {
        override fun publish(context: Context, info: ShortcutInfoCompat) {
            // A pinned copy was disabled when the last hub went: enable it again, then update it.
            runCatching { ShortcutManagerCompat.enableShortcuts(context, listOf(info)) }
            ShortcutManagerCompat.pushDynamicShortcut(context, info)
        }

        override fun withdraw(context: Context, id: String, disabledMessage: String) {
            ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(id))
            ShortcutManagerCompat.disableShortcuts(context, listOf(id), disabledMessage)
        }
    }

    /**
     * Syncs the launcher refused in this process (a rate limit, an immutable pinned copy, a launcher bug): counted,
     * never thrown or logged, so a device check can read it (VERIFY-v2 §9).
     */
    val failures = java.util.concurrent.atomic.AtomicInteger()

    fun sync(context: Context, hub: Boolean, launcher: Launcher = Compat) {
        runCatching {
            if (hub) {
                val intent = Intent(ACTION_REPORT_HAZARD).setClass(context, MainActivity::class.java)
                val info = ShortcutInfoCompat.Builder(context, REPORT_SHORTCUT_ID)
                    .setShortLabel(context.getString(R.string.shortcut_report_short))
                    .setLongLabel(context.getString(R.string.shortcut_report_long))
                    .setIcon(IconCompat.createWithResource(context, R.drawable.ic_shortcut_report))
                    .setIntent(intent)
                    .build()
                launcher.publish(context, info)
            } else {
                launcher.withdraw(context, REPORT_SHORTCUT_ID, context.getString(R.string.shortcut_report_disabled))
            }
        }.onFailure { failures.incrementAndGet() }
    }
}
