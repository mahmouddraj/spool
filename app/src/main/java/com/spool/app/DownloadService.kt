package com.spool.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File

enum class Status { Pending, Downloading, Done, Failed }

class TrackRow(track: TrackInfo) {
    var track by mutableStateOf(track)
    var status by mutableStateOf(Status.Pending)
    var error by mutableStateOf<String?>(null)
}

/** State shared between the service (writes) and the UI (reads). */
object DownloadState {
    var playlistName by mutableStateOf("")
    var message by mutableStateOf<String?>(null)
    var running by mutableStateOf(false)
    val rows = mutableStateListOf<TrackRow>()
    val saved = mutableStateListOf<YotoFile>() // files from the latest run, for "Send to Yoto"
}

class DownloadService : Service() {
    companion object {
        const val ACTION_START = "start"
        const val ACTION_CANCEL = "cancel"
        private const val CHANNEL = "downloads"
        private const val NOTIF_ID = 1
        private const val DONE_ID = 2
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var mp3 = true
    private var wakeLock: PowerManager.WakeLock? = null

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
            ACTION_START -> if (job?.isActive != true) {
                ServiceCompat.startForeground(
                    this, NOTIF_ID, notification("Starting…", 0, 0),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
                val link = intent.getStringExtra("link").orEmpty()
                mp3 = intent.getBooleanExtra("mp3", true)
                val folder = Uri.parse(intent.getStringExtra("folder"))
                job = scope.launch { runDownload(link, folder) }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun runDownload(link: String, folder: Uri) {
        val s = DownloadState
        s.running = true
        s.message = null
        s.saved.clear()
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "spool:download")
            .apply { acquire(6 * 60 * 60 * 1000L) }
        try {
            val root = DocumentFile.fromTreeUri(this, folder) ?: error("Can't open the download folder")
            val ytUrl = youtubeUrl(link)
            if (ytUrl != null) {
                s.playlistName = "YouTube"
                s.rows.clear()
                s.rows.add(TrackRow(TrackInfo("YouTube video", "")))
            } else {
                val playlist = SpotifyScraper.fetch(httpClient, link)
                s.playlistName = playlist.name
                s.rows.clear()
                s.rows.addAll(playlist.tracks.map(::TrackRow))
            }
            val total = s.rows.size
            for (row in s.rows.toList()) {
                currentCoroutineContext().ensureActive()
                row.status = Status.Downloading
                notify(row.track.title, s.rows.count { it.status == Status.Done }, total)
                try {
                    val saved = if (ytUrl != null) downloadUrl(row, ytUrl, root) else download(row.track, root)
                    s.saved.add(YotoFile(row.track.title, saved))
                    row.status = Status.Done
                } catch (e: CancellationException) {
                    row.status = Status.Pending
                    throw e
                } catch (e: Exception) {
                    Diag.error("download ${row.track.title}", e)
                    row.status = Status.Failed
                    row.error = e.message
                }
            }
        } catch (e: CancellationException) {
            s.message = "Cancelled"
        } catch (e: Exception) {
            Diag.error("download", e)
            s.message = e.message ?: "Something went wrong"
        } finally {
            s.running = false
            wakeLock?.let { if (it.isHeld) it.release() }
            val ok = s.rows.count { it.status == Status.Done }
            val msg = s.message ?: "Finished: $ok of ${s.rows.size} downloaded"
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            getSystemService(NotificationManager::class.java).notify(
                DONE_ID,
                NotificationCompat.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle(s.playlistName.ifEmpty { "Spool" })
                    .setContentText(msg)
                    .setAutoCancel(true)
                    .setContentIntent(openApp())
                    .build()
            )
            stopSelf()
        }
    }

    // ---- downloading ----

    private fun youtubeUrl(text: String): String? =
        Regex("""https?://\S+""").find(text)?.value?.takeIf {
            Regex("""(youtube\.com|youtu\.be)""").containsMatchIn(it)
        }

    private fun safeName(s: String) = s.replace(Regex("""[\\/:*?"<>|]"""), "_")

    private fun download(track: TrackInfo, root: DocumentFile): Uri {
        val name = safeName("${track.artist} - ${track.title}")
        root.findFile("$name.${if (mp3) "mp3" else "m4a"}")?.let { return it.uri } // already downloaded
        return save(AudioSource.fetch(applicationContext, track, mp3), name, root)
    }

    private fun downloadUrl(row: TrackRow, url: String, root: DocumentFile): Uri {
        val tmp = AudioSource.fetchUrl(applicationContext, url, mp3)
        val title = tmp.nameWithoutExtension
        row.track = TrackInfo(title, "YouTube")
        return save(tmp, safeName(title), root)
    }

    private fun save(tmp: File, name: String, root: DocumentFile): Uri {
        try {
            val ext = tmp.extension
            val mime = when (ext) {
                "mp3" -> "audio/mpeg"
                "m4a" -> "audio/mp4"
                "webm" -> "audio/webm"
                "opus" -> "audio/ogg"
                else -> "application/octet-stream"
            }
            val file = root.createFile(mime, "$name.$ext") ?: error("Couldn't create file")
            try {
                contentResolver.openOutputStream(file.uri)!!.use { out ->
                    tmp.inputStream().use { it.copyTo(out) }
                }
            } catch (e: Exception) {
                file.delete() // don't leave partial files behind
                throw e
            }
            return file.uri
        } finally {
            tmp.parentFile?.deleteRecursively()
        }
    }

    // ---- notifications ----

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE
    )

    private fun notify(text: String, done: Int, total: Int) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIF_ID, notification(text, done, total))
    }

    private fun notification(text: String, done: Int, total: Int): Notification {
        val cancel = PendingIntent.getService(
            this, 0,
            Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(
                if (total > 0) "${DownloadState.playlistName} ($done/$total)" else "Spool"
            )
            .setContentText(text)
            .setProgress(total, done, total == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .addAction(0, "Cancel", cancel)
            .build()
    }
}
