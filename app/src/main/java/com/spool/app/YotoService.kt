package com.spool.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch

/** Uploads the files in [YotoState] to Yoto as one MYO playlist, in the background. */
class YotoService : Service() {
    companion object {
        private const val ACTION_UPLOAD = "upload"
        private const val ACTION_CANCEL = "cancel"
        private const val CHANNEL = "downloads"
        private const val NOTIF_ID = 5
        private const val DONE_ID = 6

        fun upload(ctx: Context) = ContextCompat.startForegroundService(
            ctx, Intent(ctx, YotoService::class.java).setAction(ACTION_UPLOAD)
        )

        fun cancel(ctx: Context) {
            ctx.startService(Intent(ctx, YotoService::class.java).setAction(ACTION_CANCEL))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotifMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> job?.cancel()
            ACTION_UPLOAD -> if (job?.isActive != true) {
                ServiceCompat.startForeground(
                    this, NOTIF_ID, notification("Starting…"),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
                job = scope.launch { run() }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun run() {
        val y = YotoState
        val self = currentCoroutineContext()[Job]!!
        y.busy = true
        y.message = null
        y.success = false
        y.progress = 0f
        SpoolState.review = false
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "spool:yoto")
            .apply { acquire(6 * 60 * 60 * 1000L) }
        var finalText: String
        var histTitle = ""
        var histCount = 0
        try {
            val target = y.target
            val title = y.title.trim().ifEmpty { "My playlist" }
            val files = y.files.toList()
            if (files.isEmpty()) error("Add some audio first")
            histTitle = target?.title ?: title
            histCount = files.size
            val report = { text: String, p: Float ->
                y.status = text
                y.progress = p
                tick(text)
            }
            if (target != null) {
                Yoto.appendTracks(applicationContext, target.cardId, files, { !self.isActive }, report)
                y.files.clear()
                Yoto.clearUploadCache(applicationContext)
                YotoLibrary.playlists = emptyList() // so the Library reloads
                y.success = true
                y.message = "Added ${files.size} tracks to \"${target.title}\". They'll appear in the " +
                    "Yoto app and on the card after it syncs."
                finalText = "Added ${files.size} tracks to \"${target.title}\""
            } else {
                Yoto.uploadPlaylist(
                    applicationContext, title, files, y.coverBytes, y.coverMime, { !self.isActive }, report
                )
                y.files.clear()
                Yoto.clearUploadCache(applicationContext)
                YotoLibrary.playlists = emptyList() // so the Library reloads
                y.clearCover()
                y.success = true
                y.message = "Created \"$title\" on Yoto. In the Yoto app, open My Library, then Playlists, " +
                    "and tap Link to a MYO card."
                finalText = "Playlist \"$title\" is on Yoto"
            }
        } catch (e: CancellationException) {
            SpoolState.queue.clear()
            y.message = "Cancelled"
            finalText = "Cancelled"
        } catch (e: Throwable) {
            Diag.error("yoto upload", e)
            val hint = if (y.files.isNotEmpty()) {
                "\n\nTap the upload button again to retry. Tracks that already uploaded are skipped."
            } else ""
            y.message = (Friendly.of(e, "Something went wrong")) + hint
            finalText = Friendly.of(e, "Something went wrong")
        } finally {
            y.busy = false
            SpoolState.startedMs = 0L
            // Queued links: carry on with the next one while we are still a foreground service
            if (SpoolState.chain && y.success && SpoolState.queue.isNotEmpty()) {
                if (!SpoolService.next(this)) {
                    y.message = (y.message ?: "") + "\n\nThe next link in your queue is ready. Open Spool and tap Spool it."
                }
            }
            SpoolState.chain = false
            wakeLock?.let { if (it.isHeld) it.release() }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        if (histCount > 0) History.add(applicationContext, histTitle, histCount, y.success, y.message ?: finalText)
        getSystemService(NotificationManager::class.java).notify(
            DONE_ID,
            NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Yoto upload")
                .setContentText(finalText)
                .setAutoCancel(true)
                .setContentIntent(openApp(if (y.success) 2 else 1))
                .build()
        )
        stopSelf()
    }

    private fun tick(text: String) {
        val now = System.currentTimeMillis()
        if (now - lastNotifMs < 1000) return
        lastNotifMs = now
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))
    }

    private fun openApp(tab: Int = -1): PendingIntent = PendingIntent.getActivity(
        this, if (tab < 0) 0 else 10 + tab,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).also { if (tab >= 0) it.putExtra("open_tab", tab) },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun notification(text: String): Notification {
        val cancel = PendingIntent.getService(
            this, 2,
            Intent(this, YotoService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Uploading to Yoto")
            .setContentText(text)
            .setProgress(100, (YotoState.progress * 100).toInt(), false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .addAction(0, "Cancel", cancel)
            .build()
    }
}
