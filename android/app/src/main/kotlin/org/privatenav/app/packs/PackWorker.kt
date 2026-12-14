package org.privatenav.app.packs

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.privatenav.app.PrivateNavApp
import org.privatenav.app.R
import org.privatenav.core.pack.CatalogEntry
import org.privatenav.core.pack.InstallProgress
import org.privatenav.core.server.ServerJson

/**
 * One pack download as a foreground `dataSync` job: notification "Downloading the Georgia map" with a progress bar,
 * Pause and Cancel. Stopping the work (Pause, a lost Wi-Fi constraint, the app killed) keeps the parts already
 * fetched; the next run resumes them.
 */
class PackWorker(context: Context, params: WorkerParameters, private val manager: PackManager) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val entry = inputData.getString(KEY_ENTRY)?.let {
            runCatching { ServerJson.decodeFromString(CatalogEntry.serializer(), it) }.getOrNull()
        } ?: return Result.failure()
        foreground(entry, 0, entry.downloadBytes)
        var lastPct = -1
        val ok = manager.runInstall(
            entry, inputData.getString(KEY_SOURCE), inputData.getBoolean(KEY_OLDER, false), inputData.getBoolean(KEY_SNAPSHOT, false),
        ) { p ->
            if (p is InstallProgress.Downloading) {
                val pct = if (p.total > 0) (p.done * 100 / p.total).toInt() else 0
                if (pct != lastPct) {
                    lastPct = pct
                    setProgressAsync(workDataOf(KEY_DONE to p.done, KEY_TOTAL to p.total))
                    notify(entry, p.done, p.total)
                }
            }
        }
        return if (ok) Result.success() else Result.failure()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = info(
        ServerJson.decodeFromString(CatalogEntry.serializer(), inputData.getString(KEY_ENTRY)!!), 0, 0,
    )

    private suspend fun foreground(entry: CatalogEntry, done: Long, total: Long) {
        try {
            setForeground(info(entry, done, total))
        } catch (_: IllegalStateException) {
            // Started from the background on Android 12+: it runs as plain work, without the notification.
        }
    }

    private fun notify(entry: CatalogEntry, done: Long, total: Long) {
        val nm = applicationContext.getSystemService(NotificationManager::class.java) ?: return
        try {
            nm.notify(NOTIFICATION_ID, notification(entry, done, total))
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS not granted: the Maps screen still shows progress.
        }
    }

    private fun info(entry: CatalogEntry, done: Long, total: Long): ForegroundInfo {
        val n = notification(entry, done, total)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, n)
        }
    }

    private fun notification(entry: CatalogEntry, done: Long, total: Long): android.app.Notification {
        val ctx = applicationContext
        channel(ctx)
        val max = 1000
        val value = if (total > 0) (done * max / total).toInt() else 0
        return NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(ctx.getString(R.string.pack_notification_title, entry.name))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .setProgress(max, value, total <= 0)
            .addAction(0, ctx.getString(R.string.pack_pause), action(ctx, PackActionReceiver.PAUSE, entry.id))
            .addAction(0, ctx.getString(R.string.cancel), action(ctx, PackActionReceiver.CANCEL, entry.id))
            .build()
    }

    private fun action(ctx: Context, what: String, id: String): PendingIntent {
        val i = Intent(ctx, PackActionReceiver::class.java).setAction(what).putExtra(PackActionReceiver.EXTRA_ID, id)
        return PendingIntent.getBroadcast(ctx, what.hashCode(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    companion object {
        const val KEY_ENTRY = "entry"
        const val KEY_OLDER = "allow_older"
        /** The catalog URL of the source whose sheet the user accepted; the worker contacts no other. */
        const val KEY_SOURCE = "source"
        /** The entry is from the app's bundled snapshot: the live catalog is read first (spec §15.1). */
        const val KEY_SNAPSHOT = "snapshot"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val CHANNEL = "packs"
        const val NOTIFICATION_ID = 4107

        fun channel(ctx: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL) != null) return
            nm.createNotificationChannel(NotificationChannel(CHANNEL, ctx.getString(R.string.pack_channel), NotificationManager.IMPORTANCE_LOW))
        }
    }

    /** Builds [PackWorker]s and [UpdateCheckWorker]s with the app's [PackManager]; others fall back to the default. */
    class Factory(private val manager: () -> PackManager) : WorkerFactory() {
        override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? =
            when (workerClassName) {
                PackWorker::class.java.name -> PackWorker(appContext, workerParameters, manager())
                UpdateCheckWorker::class.java.name -> UpdateCheckWorker(appContext, workerParameters, manager())
                else -> null
            }
    }
}

/** The notification's Pause and Cancel. Not exported: only this app's own PendingIntents reach it. */
class PackActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val manager = (context.applicationContext as? PrivateNavApp)?.graph?.packManager ?: return
        when (intent.action) {
            PAUSE -> manager.pause(id)
            CANCEL -> manager.cancel(id)
        }
    }

    companion object {
        const val PAUSE = "org.privatenav.app.action.PACK_PAUSE"
        const val CANCEL = "org.privatenav.app.action.PACK_CANCEL"
        const val EXTRA_ID = "id"
    }
}
