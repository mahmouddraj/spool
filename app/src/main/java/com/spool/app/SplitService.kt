package com.spool.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import java.io.File

class ChapterRow(val startUs: Long, title: String) {
    var title by mutableStateOf(title)
    var include by mutableStateOf(true)
}

/** State shared between SplitService (writes) and the UI (reads). */
object SplitState {
    var fileUri by mutableStateOf<Uri?>(null)
    var fileName by mutableStateOf("")
    var busy by mutableStateOf(false)
    var status by mutableStateOf("")
    var progress by mutableStateOf(0f)
    var message by mutableStateOf<String?>(null)
    var splitDone by mutableStateOf(false)
    var songMode by mutableStateOf(false)
    var chunkMode by mutableStateOf(false)
    var chunkMinutes by mutableStateOf(10f)
    var minSilenceSec by mutableStateOf(1.5f)
    var durationUs = 0L
    var cachedRms: FloatArray? = null // so re-searching with other settings skips the slow scan
    var cachedUri: Uri? = null
    val chapters = mutableStateListOf<ChapterRow>()
    val saved = mutableStateListOf<YotoFile>() // tracks from the latest split, for "Send to Yoto"
}

class SplitService : Service() {
    companion object {
        private const val ACTION_ANALYZE = "analyze"
        private const val ACTION_SPLIT = "split"
        private const val ACTION_CANCEL = "cancel"
        private const val CHANNEL = "downloads"
        private const val NOTIF_ID = 3
        private const val DONE_ID = 4

        fun analyze(ctx: Context, uri: Uri) = ContextCompat.startForegroundService(
            ctx, Intent(ctx, SplitService::class.java).setAction(ACTION_ANALYZE).putExtra("uri", uri.toString())
        )

        fun split(ctx: Context, folder: Uri) = ContextCompat.startForegroundService(
            ctx, Intent(ctx, SplitService::class.java).setAction(ACTION_SPLIT).putExtra("folder", folder.toString())
        )

        fun cancel(ctx: Context) {
            ctx.startService(Intent(ctx, SplitService::class.java).setAction(ACTION_CANCEL))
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
            ACTION_ANALYZE, ACTION_SPLIT -> if (job?.isActive != true) {
                ServiceCompat.startForeground(
                    this, NOTIF_ID, notification("Starting…"),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
                val action = intent.action
                job = scope.launch {
                    if (action == ACTION_ANALYZE && SplitState.chunkMode) analyzeChunks(Uri.parse(intent.getStringExtra("uri")))
                    else if (action == ACTION_ANALYZE) analyze(Uri.parse(intent.getStringExtra("uri")))
                    else split(Uri.parse(intent.getStringExtra("folder")))
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // ---- fixed-length parts ----

    private fun durationOf(uri: Uri): Long {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(applicationContext, uri)
            return (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000L
        } finally {
            runCatching { r.release() }
        }
    }

    private fun analyzeChunks(uri: Uri) {
        val s = SplitState
        begin()
        s.chapters.clear()
        s.splitDone = false
        var finalText = "Done"
        try {
            val dur = durationOf(uri)
            if (dur <= 0) error("Couldn't read the length of that file")
            s.durationUs = dur
            val minutes = s.chunkMinutes.toInt().coerceAtLeast(1)
            val chunk = minutes * 60_000_000L
            var n = ((dur + chunk - 1) / chunk).toInt()
            // A tiny leftover piece joins the previous part instead of becoming its own track
            if (n > 1 && dur - (n - 1) * chunk < chunk / 4) n--
            if (n < 2) {
                s.message = "That file is shorter than $minutes minutes, so there is nothing to cut. Choose a shorter length."
                finalText = "Nothing to split"
            } else {
                for (i in 0 until n) s.chapters.add(ChapterRow(i * chunk, "Part ${i + 1}"))
                finalText = "Ready: $n parts of about $minutes minutes"
            }
        } catch (e: Throwable) {
            Diag.error("split", e)
            s.message = e.message ?: "Something went wrong"
            finalText = s.message!!
        } finally {
            end(finalText)
        }
    }

    // ---- step 1: find chapters ----

    private suspend fun analyze(uri: Uri) {
        val s = SplitState
        val self = currentCoroutineContext()[Job]!!
        val cancelled = { !self.isActive }
        val songs = s.songMode
        val minMs = (s.minSilenceSec * 1000).toInt()
        begin()
        s.chapters.clear()
        s.splitDone = false
        var finalText = "Search finished"
        try {
            var rms = s.cachedRms
            if (rms == null || s.cachedUri != uri) {
                s.status = "Scanning for pauses…"
                val (duration, scanned) = ChapterEngine.scan(applicationContext, uri, cancelled) {
                    s.progress = it
                    tick("Scanning for pauses… ${(it * 100).toInt()}%")
                }
                s.durationUs = duration
                s.cachedRms = scanned
                s.cachedUri = uri
                rms = scanned
            }

            val rows = ArrayList<ChapterRow>()
            if (songs) {
                val cuts = ChapterEngine.songCuts(ChapterEngine.findPauses(rms, minMs, 2000), s.durationUs)
                cuts.forEachIndexed { i, t -> rows.add(ChapterRow(t, "Track %02d".format(i + 1))) }
                if (rows.size < 2) {
                    rows.clear()
                    s.message = "No silences of ${"%.1f".format(s.minSilenceSec)} s or longer found. " +
                        "Try a shorter minimum silence."
                }
            } else {
                val pauses = ChapterEngine.findPauses(rms)
                val model = ModelManager.ensure(applicationContext) {
                    s.status = it
                    tick(it, force = true)
                }
                val found = try {
                    s.progress = 0f
                    ChapterEngine.detect(
                        applicationContext, uri, model,
                        listOf(0L) + pauses.map { it.speechStartUs }, cancelled
                    ) { done, total ->
                        s.progress = done / total.toFloat()
                        s.status = "Listening for chapter titles… $done/$total"
                        tick(s.status)
                    }
                } finally {
                    model.close()
                }
                if (found.isNotEmpty() && found.first().startUs > 3_000_000L) rows.add(ChapterRow(0, "Intro"))
                found.forEachIndexed { i, f ->
                    rows.add(ChapterRow(if (i == 0 && f.startUs <= 3_000_000L) 0 else f.startUs, f.title))
                }
                if (rows.isEmpty()) {
                    s.message = "No chapter announcements found. The book may not read them aloud, " +
                        "or it isn't in English. Try Songs / mix mode to split at silences instead."
                }
            }
            s.chapters.addAll(rows)
            finalText = if (rows.isEmpty()) "Nothing found" else "Found ${rows.size} tracks. Open the app to review."
        } catch (e: CancellationException) {
            s.message = "Cancelled"
            finalText = "Cancelled"
        } catch (e: Throwable) {
            Diag.error("split", e)
            s.message = e.message ?: "Something went wrong"
            finalText = s.message!!
        } finally {
            end(finalText)
        }
    }

    // ---- step 2: split ----

    private suspend fun split(folder: Uri) {
        val s = SplitState
        val src = s.fileUri ?: return
        val self = currentCoroutineContext()[Job]!!
        begin()
        s.saved.clear()
        var finalText = "Split finished"
        try {
            val chosen = s.chapters.filter { it.include }
            if (chosen.isEmpty()) error("No chapters selected")
            // Unticked chapters merge into the one before; the first track always starts at 0
            val starts = chosen.map { it.startUs }.toMutableList().also { it[0] = 0L }
            val ends = starts.drop(1) + (if (s.durationUs > 0) s.durationUs else Long.MAX_VALUE)

            val root = DocumentFile.fromTreeUri(this, folder) ?: error("Can't open the output folder")
            val bookName = safe(s.fileName.substringBeforeLast('.').ifBlank { "Audiobook" })
            val dir = root.findFile(bookName)?.takeIf { it.isDirectory }
                ?: root.createDirectory(bookName) ?: error("Couldn't create output folder")

            for ((i, row) in chosen.withIndex()) {
                if (!self.isActive) throw CancellationException("cancelled")
                s.status = "Writing ${i + 1}/${chosen.size}: ${row.title}"
                s.progress = i / chosen.size.toFloat()
                tick(s.status)
                val tmp = File(cacheDir, "segment.tmp")
                try {
                    val ext = ChapterEngine.cutSegment(applicationContext, src, starts[i], ends[i], tmp)
                    val mime = when (ext) {
                        "mp3" -> "audio/mpeg"
                        "ogg" -> "audio/ogg"
                        else -> "audio/mp4"
                    }
                    val name = if (row.title.matches(Regex("Track \\d+"))) "${row.title}.$ext"
                    else "%02d - %s.%s".format(i + 1, safe(row.title), ext)
                    val file = dir.createFile(mime, name) ?: error("Couldn't create $name")
                    contentResolver.openOutputStream(file.uri)!!.use { out ->
                        tmp.inputStream().use { it.copyTo(out) }
                    }
                    s.saved.add(YotoFile(row.title, file.uri))
                } finally {
                    tmp.delete()
                }
            }
            s.progress = 1f
            s.splitDone = true
            s.message = "Done: ${chosen.size} tracks saved in \"$bookName\""
            finalText = s.message!!
        } catch (e: CancellationException) {
            s.message = "Cancelled"
            finalText = "Cancelled"
        } catch (e: Throwable) {
            Diag.error("split", e)
            s.message = e.message ?: "Something went wrong"
            finalText = s.message!!
        } finally {
            end(finalText)
        }
    }

    // ---- helpers ----

    private fun safe(s: String) = s.replace(Regex("""[\\/:*?"<>|]"""), "_")

    private fun begin() {
        SplitState.busy = true
        SplitState.message = null
        SplitState.progress = 0f
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "spool:split")
            .apply { acquire(6 * 60 * 60 * 1000L) }
    }

    private fun end(text: String) {
        SplitState.busy = false
        wakeLock?.let { if (it.isHeld) it.release() }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).notify(
            DONE_ID,
            NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Chapter Splitter")
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(openApp())
                .build()
        )
        stopSelf()
    }

    /** Updates the ongoing notification at most once a second. */
    private fun tick(text: String, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotifMs < 1000) return
        lastNotifMs = now
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE
    )

    private fun notification(text: String): Notification {
        val cancel = PendingIntent.getService(
            this, 1,
            Intent(this, SplitService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Chapter Splitter")
            .setContentText(text)
            .setProgress(100, (SplitState.progress * 100).toInt(), false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .addAction(0, "Cancel", cancel)
            .build()
    }
}
