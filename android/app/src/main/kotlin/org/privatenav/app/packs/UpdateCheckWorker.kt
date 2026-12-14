package org.privatenav.app.packs

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import org.privatenav.app.ACTION_OPEN_MAPS
import org.privatenav.app.MainActivity
import org.privatenav.app.R

/**
 * "Check automatically" (spec §6.6): every 30 days on unmetered Wi-Fi, reads the download source's signed map list
 * and, when an installed map has a newer version, offers it in a notification. It never downloads on its own; the
 * user updates from Settings › Maps. Scheduled by [PackManager.syncUpdateChecks] only while the setting is on.
 */
class UpdateCheckWorker(context: Context, params: WorkerParameters, private val manager: PackManager) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        // Turned off (or its source changed) while the app wasn't running to cancel it: stop for good, contact no one.
        val s = manager.currentSettings()
        if (!s.autoUpdateChecks || manager.source(s).catalogUrl.toString() !in s.disclosedSources) {
            manager.syncUpdateChecks(s)
            return Result.success()
        }
        val updates = manager.backgroundUpdateCheck()
        if (updates.isNotEmpty()) notify(updates.map { it.name })
        return Result.success()
    }

    private fun notify(names: List<String>) {
        val ctx = applicationContext
        channel(ctx)
        val open = PendingIntent.getActivity(
            ctx, NOTIFICATION_ID,
            Intent(ACTION_OPEN_MAPS).setClass(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val title = if (names.size == 1) ctx.getString(R.string.update_notification_title, names.single())
        else ctx.getString(R.string.update_notification_title_many)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(ctx.getString(R.string.update_notification_text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setSilent(true)
            .build()
        try {
            ctx.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, n)
        } catch (_: SecurityException) {
            // Notifications not allowed: Settings › Maps shows the update the next time it is opened.
        }
    }

    companion object {
        const val WORK = "pack-update-check"
        const val NOTIFICATION_ID = 4108

        /** "Map updates": quiet, and apart from download progress so either can be turned off alone. */
        const val CHANNEL = "map-updates"

        fun channel(ctx: Context) {
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL) != null) return
            nm.createNotificationChannel(
                android.app.NotificationChannel(CHANNEL, ctx.getString(R.string.update_channel), NotificationManager.IMPORTANCE_LOW),
            )
        }
    }
}
