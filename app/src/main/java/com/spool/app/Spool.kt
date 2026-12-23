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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** Settings and progress for the one-click "Spool it" pipeline. */
object SpoolState {
    var link by mutableStateOf("")
    var lastPasted = ""   // the clipboard link already offered, so its chip doesn't keep coming back
    var fileUri by mutableStateOf<Uri?>(null)
    var fileName by mutableStateOf("")
    var title by mutableStateOf("")           // blank = pick a name automatically
    var splitMode by mutableStateOf(0)        // 0 auto, 1 songs, 2 fixed length, 3 don't split
    var chunkMinutes by mutableStateOf(10f)
    var busy by mutableStateOf(false)
    var status by mutableStateOf("")
    var progress by mutableStateOf(0f)         // 0..1 within the current step, or -1 when unknown
    var stage by mutableStateOf(0)             // see STAGES
    var startedMs by mutableStateOf(0L)
    var message by mutableStateOf<String?>(null)

    // Links waiting their turn, processed one after another
    val queue = mutableStateListOf<String>()
    val failed = mutableStateListOf<String>()   // links whose last run failed, offered for retry
    val coverHints = HashMap<String, String>()      // link -> cover picture chosen in Discover
    val webPicks = HashMap<String, WebAudio.Item>() // podcast episodes or web audio chosen in search
    val picks = HashMap<String, PlaylistInfo>() // search results waiting to be spooled, keyed by their link text
    var cleanTitles by mutableStateOf(true)    // tidy "(Official Video)" and similar from titles
    var combine by mutableStateOf(false)       // true: all queued links go into one playlist
    var chain = false                          // true while a queued run is uploading

    // Pause after splitting so tracks can be checked before they go to Yoto
    var reviewFirst by mutableStateOf(true)
    var review by mutableStateOf(false)
    var reviewOffset = 0

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("spool_prefs", 0)

    fun loadPrefs(ctx: Context) {
        reviewFirst = prefs(ctx).getBoolean("review_first", true)
        cleanTitles = prefs(ctx).getBoolean("clean_titles", true)
    }

    fun saveClean(ctx: Context) {
        prefs(ctx).edit().putBoolean("clean_titles", cleanTitles).apply()
    }

    fun saveReview(ctx: Context) {
        prefs(ctx).edit().putBoolean("review_first", reviewFirst).apply()
    }

    /** Each kind of source (spotify, youtube, file) remembers its own split choice. */
    fun loadFor(ctx: Context, key: String) {
        val p = prefs(ctx)
        if (p.contains("split_$key")) {
            splitMode = p.getInt("split_$key", 0).coerceIn(0, 3)
            chunkMinutes = p.getFloat("chunk_$key", chunkMinutes)
        }
    }

    fun saveFor(ctx: Context, key: String) {
        prefs(ctx).edit().putInt("split_$key", splitMode).putFloat("chunk_$key", chunkMinutes).apply()
    }

    fun discardReview(ctx: Context) {
        YotoState.files.clear()
        review = false
        queue.clear()
        File(ctx.cacheDir, "spool").deleteRecursively()
    }

    val STAGES = listOf("Get audio", "Scan", "Split", "Icons", "Upload")
    // Rough share of the whole job that each step takes, for the overall percentage
    private val weights = floatArrayOf(0.20f, 0.25f, 0.20f, 0.05f, 0.30f)

    /** Overall progress 0..1 across all steps. */
    fun overall(stage: Int, within: Float): Float {
        val st = stage.coerceIn(0, weights.size - 1)
        val before = (0 until st).sumOf { weights[it].toDouble() }.toFloat()
        return (before + weights[st] * within.coerceIn(0f, 1f)).coerceIn(0f, 1f)
    }
}

class EmbeddedChapter(val startUs: Long, val title: String)

/** Reads chapter markers (the "chpl" atom) from an .m4b / .m4a file. Other chapter styles are not read. */
object EmbeddedChapters {
    fun read(ctx: Context, uri: Uri): List<EmbeddedChapter> = try {
        ctx.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            FileInputStream(pfd.fileDescriptor).channel.use { ch -> walk(ch, 0, ch.size(), 0) }
        } ?: emptyList()
    } catch (_: Exception) {
        emptyList()
    }

    private fun walk(ch: FileChannel, from: Long, to: Long, depth: Int): List<EmbeddedChapter> {
        var pos = from
        val head = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
        while (pos + 8 <= to) {
            head.clear()
            ch.read(head, pos)
            head.flip()
            if (head.remaining() < 8) return emptyList()
            var size = head.int.toLong() and 0xFFFFFFFFL
            val type = ByteArray(4).also { head.get(it) }.toString(Charsets.ISO_8859_1)
            var headerLen = 8L
            if (size == 1L) {
                if (head.remaining() < 8) return emptyList()
                size = head.long
                headerLen = 16
            } else if (size == 0L) {
                size = to - pos
            }
            if (size < headerLen || pos + size > to) return emptyList()
            when {
                type == "chpl" -> return parseChpl(ch, pos + headerLen, pos + size)
                depth < 3 && (type == "moov" || type == "udta") -> {
                    val inner = walk(ch, pos + headerLen, pos + size, depth + 1)
                    if (inner.isNotEmpty()) return inner
                }
            }
            pos += size
        }
        return emptyList()
    }

    private fun parseChpl(ch: FileChannel, from: Long, to: Long): List<EmbeddedChapter> {
        val len = (to - from).coerceAtMost(1L shl 20).toInt()
        val buf = ByteBuffer.allocate(len).order(ByteOrder.BIG_ENDIAN)
        ch.read(buf, from)
        buf.flip()
        if (buf.remaining() < 5) return emptyList()
        val version = buf.get().toInt()
        buf.position(buf.position() + 3) // flags
        if (version == 1) buf.position(buf.position() + 4)
        val count = buf.get().toInt() and 0xFF
        val out = ArrayList<EmbeddedChapter>()
        repeat(count) {
            if (buf.remaining() < 9) return out
            val start100ns = buf.long
            val n = buf.get().toInt() and 0xFF
            if (buf.remaining() < n) return out
            val bytes = ByteArray(n).also { buf.get(it) }
            out.add(EmbeddedChapter(start100ns / 10, String(bytes, Charsets.UTF_8).trim()))
        }
        return if (out.zipWithNext().all { it.first.startUs < it.second.startUs }) out else emptyList()
    }
}

/**
 * One tap: fetch or open the audio, split it into tracks, pick icons and a cover,
 * then hand the tracks to YotoService, which normalizes and uploads them.
 */
class SpoolService : Service() {
    companion object {
        private const val ACTION_START = "start"
        private const val ACTION_CANCEL = "cancel"
        private const val ACTION_CONFIRM = "confirm"
        private const val CHANNEL = "downloads"
        private const val NOTIF_ID = 7
        private const val DONE_ID = 8
        private const val MAX_TRACK_US = 58 * 60_000_000L // Yoto allows 60 minutes per track
        private const val PART_US = 55 * 60_000_000L

        fun start(ctx: Context) {
            if (Net.wifiOnly(ctx) && !Net.unmetered(ctx)) {
                SpoolState.message = "Wi-Fi only is on, and you're not on Wi-Fi. Connect to Wi-Fi, or turn it off in Settings."
                return
            }
            SpoolState.message = null
            ContextCompat.startForegroundService(ctx, Intent(ctx, SpoolService::class.java).setAction(ACTION_START))
        }

        fun cancel(ctx: Context) {
            ctx.startService(Intent(ctx, SpoolService::class.java).setAction(ACTION_CANCEL))
        }

        /** The person checked the tracks: pick icons and upload. */
        fun confirm(ctx: Context) = ContextCompat.startForegroundService(
            ctx, Intent(ctx, SpoolService::class.java).setAction(ACTION_CONFIRM)
        )

        /** Starts the next queued link. False if there is none, or Android won't let us start from here. */
        fun next(ctx: Context): Boolean {
            val s = SpoolState
            if (s.queue.isEmpty()) return false
            s.link = s.queue.removeAt(0)
            s.fileUri = null
            s.title = ""
            YotoState.target = null
            return try {
                start(ctx)
                true
            } catch (e: Exception) {
                false
            }
        }
    }

    private class Seg(val startUs: Long, val endUs: Long, val title: String)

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
            ACTION_CONFIRM -> if (job?.isActive != true) {
                ServiceCompat.startForeground(
                    this, NOTIF_ID, notification("Starting upload…"),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
                job = scope.launch { confirmUpload() }
            }
            ACTION_START -> if (job?.isActive != true) {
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

    private fun status(text: String, progress: Float? = null, stage: Int? = null) {
        Diag.step("spool: $text")
        SpoolState.status = text
        if (stage != null) SpoolState.stage = stage
        if (progress != null) SpoolState.progress = progress
        val now = System.currentTimeMillis()
        if (now - lastNotifMs < 1000) return
        lastNotifMs = now
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))
    }

    private fun confirmUpload() {
        val s = SpoolState
        val y = YotoState
        try {
            s.review = false
            // Apply any trims chosen in the review screen
            val trimmed = y.files.filter { it.trimStartMs > 0 || it.trimEndMs > 0 }
            if (trimmed.isNotEmpty()) {
                s.busy = true
                s.stage = 2
                s.startedMs = System.currentTimeMillis()
                try {
                    val tdir = File(cacheDir, "spool").apply { mkdirs() }
                    for ((i, f) in trimmed.withIndex()) {
                        status("Trimming ${i + 1}/${trimmed.size}: ${f.title}", i / trimmed.size.toFloat(), 2)
                        val tmp = File(tdir, "trim.tmp")
                        val end = if (f.trimEndMs > 0) f.trimEndMs * 1000 else Long.MAX_VALUE
                        val ext = ChapterEngine.cutSegment(applicationContext, f.uri, f.trimStartMs * 1000, end, tmp)
                        val dest = File(tdir, "trim_${i}_${safe(f.title)}.$ext")
                        tmp.renameTo(dest)
                        f.uri = Uri.fromFile(dest)
                        f.trimStartMs = 0
                        f.trimEndMs = -1
                    }
                } finally {
                    s.busy = false
                }
            }
            runCatching { YotoIcons.load(applicationContext) }
            YotoIcons.autoAssign(y.files, overwrite = false, numberOffset = s.reviewOffset) // fills gaps, keeps picks
            y.message = null
            y.success = false
            y.busy = true
            y.status = "Starting upload…"
            y.progress = 0f
            s.chain = true
            if (s.startedMs == 0L) s.startedMs = System.currentTimeMillis()
            YotoService.upload(applicationContext)
        } catch (e: Throwable) {
            Diag.error("spool confirm", e)
            s.message = Friendly.of(e, "Couldn't start the upload")
            s.review = true
            y.busy = false
        } finally {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun safe(s: String) = s.replace(Regex("""[\\/:*?"<>|]"""), "_")

    private fun youtubeUrl(text: String): String? =
        Regex("""https?://\S+""").find(text)?.value?.takeIf {
            Regex("""(youtube\.com|youtu\.be)""").containsMatchIn(it)
        }

    private fun durationOf(uri: Uri): Long {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(applicationContext, uri)
            return (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000L
        } catch (_: Exception) {
            return 0L
        } finally {
            runCatching { r.release() }
        }
    }

    private suspend fun run() {
        val s = SpoolState
        val y = YotoState
        val self = currentCoroutineContext()[Job]!!
        val cancelled = { !self.isActive }
        s.busy = true
        s.message = null
        s.progress = -1f
        s.stage = 0
        s.startedMs = System.currentTimeMillis()
        s.review = false
        if (s.fileUri == null && s.link.isBlank() && s.queue.isNotEmpty()) s.link = s.queue.removeAt(0)
        // If Android kills the app mid-download, this lets the next launch offer to start again
        getSharedPreferences("prefs", 0).edit().apply {
            if (s.fileUri == null && s.link.startsWith("http")) putString("interrupted_link", s.link) else remove("interrupted_link")
        }.apply()
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "spool:spool")
            .apply { acquire(6 * 60 * 60 * 1000L) }
        var handedOff = false
        var finalText = ""
        var runLinks: List<String> = emptyList()
        s.failed.clear()
        try {
            if (!Yoto.isLoggedIn(this)) error("Log in to Yoto first (Yoto tab)")
            if (y.busy) error("A Yoto upload is already running")
            // Same links as an interrupted run (within a day): keep what was already downloaded and carry on
            val work = File(cacheDir, "spool")
            val runKey = (s.fileUri?.toString() ?: (s.link.trim() + "|" + (if (s.combine) s.queue.joinToString("|") else ""))).hashCode().toString()
            val keyFile = File(work, ".key")
            val resumable = keyFile.isFile && keyFile.readText() == runKey &&
                System.currentTimeMillis() - keyFile.lastModified() < 24L * 60 * 60 * 1000
            if (!resumable) work.deleteRecursively()
            work.mkdirs()
            keyFile.writeText(runKey)

            val files = ArrayList<YotoFile>()
            var autoTitle = ""
            var artFrom: Uri? = null
            var coverUrl: String? = null
            var firstLink: String? = null

            val local = s.fileUri
            if (local != null) {
                autoTitle = s.fileName.substringBeforeLast('.').ifBlank { "My playlist" }
                artFrom = local
                files.addAll(splitOne(local, autoTitle, work, cancelled))
            } else {
                val first = s.link.trim()
                firstLink = first
                if (first.isEmpty()) error("Paste a link or choose a file first")
                // "One playlist" mode folds every queued link into this run
                val links = arrayListOf(first)
                if (s.combine) {
                    links.addAll(s.queue)
                    s.queue.clear()
                }
                runLinks = links.toList()
                var failed = 0
                for ((n, link) in links.withIndex()) {
                    if (cancelled()) throw CancellationException("cancelled")
                    val tag = if (links.size > 1) "Link ${n + 1}/${links.size}: " else ""
                    val dir = File(work, "link$n").apply { mkdirs() }
                    val pick = s.picks[link]
                    val web = s.webPicks[link]
                    val yt = if (pick != null || web != null) null else youtubeUrl(link)
                    val archive = if (pick != null || web != null || yt != null) null else WebAudio.archiveId(link)
                    val direct = if (pick != null || web != null || yt != null || archive != null) null else WebAudio.direct(link)
                    if (yt != null) {
                        val marker = File(dir, "yt.done")
                        val moved: File
                        val described: List<EmbeddedChapter>
                        if (marker.isFile && File(dir, marker.readText()).isFile) {
                            moved = File(dir, marker.readText())
                            described = AudioSource.readChapters(moved)
                        } else {
                            status("${tag}Downloading audio from YouTube…", -1f, 0)
                            val f = Net.retry(applicationContext, cancelled, { status("$tag$it") }) {
                                AudioSource.fetchUrl(applicationContext, yt, true)
                            }
                            described = AudioSource.readChapters(f)
                            moved = File(dir, f.name)
                            f.copyTo(moved, overwrite = true)
                            f.parentFile?.listFiles()?.firstOrNull { it.name.endsWith(".info.json") }
                                ?.copyTo(File(dir, "yt.info.json"), overwrite = true)
                            f.parentFile?.deleteRecursively()
                            marker.writeText(moved.name)
                        }
                        if (n == 0) {
                            autoTitle = moved.nameWithoutExtension
                            artFrom = Uri.fromFile(moved)
                        }
                        files.addAll(splitOne(Uri.fromFile(moved), moved.nameWithoutExtension, dir, cancelled, described))
                    } else if (archive != null || web != null) {
                        status("${tag}Reading the Internet Archive item…", -1f, 0)
                        val item = web ?: Net.retry(applicationContext, cancelled, { status("$tag$it") }) { WebAudio.archiveItem(archive!!) }
                        if (n == 0) {
                            autoTitle = item.title
                            coverUrl = web?.cover ?: archive?.let { "https://archive.org/services/img/$it" }
                        }
                        val before = files.size
                        if (item.files.size == 1) {
                            val t = item.files[0]
                            val dest = File(dir, "download.${t.ext}")
                            val done = File(dir, "download.done")
                            if (!(done.isFile && dest.isFile)) {
                                status("${tag}Downloading ${item.title}…", -1f, 0)
                                Net.retry(applicationContext, cancelled, { status("$tag$it") }) { WebAudio.download(t.url, dest, cancelled) }
                                done.writeText("1")
                            }
                            files.addAll(splitOne(Uri.fromFile(dest), item.title, dir, cancelled))
                        } else {
                            // up to 3 tracks at a time; the order of the playlist stays the same
                            val total = item.files.size
                            val finished = java.util.concurrent.atomic.AtomicInteger(0)
                            val got = arrayOfNulls<YotoFile>(total)
                            val pool = java.util.concurrent.Executors.newFixedThreadPool(3)
                            try {
                                val jobs = item.files.mapIndexed { i, t ->
                                    pool.submit {
                                        if (cancelled()) throw CancellationException("cancelled")
                                        val dest = File(dir, "%03d.%s".format(i + 1, t.ext))
                                        val done = File(dir, dest.name + ".done")
                                        if (!(done.isFile && dest.isFile)) {
                                            Net.retry(applicationContext, cancelled, { status("$tag$it") }) { WebAudio.download(t.url, dest, cancelled) }
                                            done.writeText("1")
                                        }
                                        got[i] = YotoFile(t.title, Uri.fromFile(dest))
                                        val n = finished.incrementAndGet()
                                        status("${tag}Downloaded $n/$total", n / total.toFloat(), 0)
                                    }
                                }
                                for (j in jobs) {
                                    try { j.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
                                }
                            } finally {
                                pool.shutdownNow()
                            }
                            got.filterNotNull().forEach { files.add(it) }
                        }
                        if (n == 0 && files.size > before) artFrom = files[before].uri
                    } else if (direct != null) {
                        val marker = File(dir, "direct.done")
                        var dest: File
                        if (marker.isFile && File(dir, marker.readText()).isFile) {
                            dest = File(dir, marker.readText())
                        } else {
                            status("${tag}Downloading the audio file…", -1f, 0)
                            val name = runCatching { java.net.URLDecoder.decode(direct.substringBefore('?').substringAfterLast('/'), "UTF-8") }
                                .getOrDefault("audio.mp3")
                            dest = File(dir, safe(name))
                            val suggested = Net.retry(applicationContext, cancelled, { status("$tag$it") }) { WebAudio.download(direct, dest, cancelled) }
                            // Share links have no file name: use the server's, or fall back to .mp3 so the type is known
                            val goodName = suggested?.takeIf { it.substringAfterLast('.', "").lowercase() in WebAudio.AUDIO_EXT }
                            val renamed = File(dir, safe(goodName ?: if (dest.extension.lowercase() in WebAudio.AUDIO_EXT) dest.name else dest.name + ".mp3"))
                            if (renamed != dest && dest.renameTo(renamed)) dest = renamed
                            marker.writeText(dest.name)
                        }
                        if (n == 0) {
                            autoTitle = dest.nameWithoutExtension
                            artFrom = Uri.fromFile(dest)
                        }
                        files.addAll(splitOne(Uri.fromFile(dest), dest.nameWithoutExtension, dir, cancelled))
                    } else {
                        status("${tag}Reading Spotify link…", -1f, 0)
                        val pl = pick ?: Net.retry(applicationContext, cancelled, { status("$tag$it") }) { SpotifyScraper.fetch(httpClient, link) }
                        if (n == 0) autoTitle = pl.name
                        val before = files.size
                        // up to 3 tracks at a time; the playlist order stays the same
                        val total = pl.tracks.size
                        val finished = java.util.concurrent.atomic.AtomicInteger(0)
                        val failedHere = java.util.concurrent.atomic.AtomicInteger(0)
                        val got = arrayOfNulls<YotoFile>(total)
                        val pool = java.util.concurrent.Executors.newFixedThreadPool(3)
                        try {
                            val jobs = pl.tracks.mapIndexed { i, t ->
                                pool.submit {
                                    if (cancelled()) throw CancellationException("cancelled")
                                    try {
                                        val prefix = "%02d - ".format(i + 1)
                                        val have = dir.listFiles()?.firstOrNull { it.name.startsWith(prefix) && !it.name.endsWith(".part") }
                                        if (have != null) {
                                            got[i] = YotoFile(t.title, Uri.fromFile(have))
                                        } else {
                                            val f = Net.retry(applicationContext, cancelled, { status("$tag$it") }, tries = 2) {
                                                AudioSource.fetch(applicationContext, t, true)
                                            }
                                            val dest = File(dir, "%02d - %s.%s".format(i + 1, safe(t.title), f.extension))
                                            val part = File(dir, dest.name + ".part")
                                            f.copyTo(part, overwrite = true)
                                            part.renameTo(dest)
                                            f.parentFile?.deleteRecursively()
                                            got[i] = YotoFile(t.title, Uri.fromFile(dest))
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        failedHere.incrementAndGet()
                                    }
                                    val done = finished.incrementAndGet()
                                    status("${tag}Downloaded $done/$total", done / total.toFloat(), 0)
                                }
                            }
                            for (j in jobs) {
                                try { j.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
                            }
                        } finally {
                            pool.shutdownNow()
                        }
                        got.filterNotNull().forEach { files.add(it) }
                        failed += failedHere.get()
                        if (n == 0 && files.size > before) artFrom = files[before].uri
                    }
                }
                if (files.isEmpty()) error("None of the tracks could be downloaded")
                if (failed > 0) s.message = "$failed track(s) couldn't be found and were skipped."
            }
            if (cancelled()) throw CancellationException("cancelled")

            status("Choosing icons and cover…", -1f, 3)
            runCatching { YotoIcons.load(applicationContext) }
            y.files.clear()
            y.files.addAll(files)
            if (s.cleanTitles) TitleClean.apply(y.files)
            y.message = null
            y.success = false
            y.clearCover()
            if (y.target == null) {
                y.title = s.title.trim().ifBlank { autoTitle.ifBlank { "My playlist" } }
                // The picture the person saw in Discover wins over art inside the file
                firstLink?.let { s.coverHints[it] }?.let { u ->
                    runCatching { WebAudio.bytes(u) }.getOrNull()?.let { runCatching { y.setCover(it, "image/jpeg") } }
                }
                if (y.coverBytes == null) artFrom?.let { u ->
                    ImageCache.embeddedArt(applicationContext, u)?.let { runCatching { y.setCover(it, "image/jpeg") } }
                }
                if (y.coverBytes == null) coverUrl?.let { u ->
                    runCatching { WebAudio.bytes(u) }.getOrNull()?.let { runCatching { y.setCover(it, "image/jpeg") } }
                }
                if (y.coverBytes == null) runCatching { y.setCover(CoverArt.generate(y.title), "image/jpeg") }
            }
            val offset = y.target?.let {
                runCatching { Yoto.playlistTracks(applicationContext, it.cardId).size }.getOrDefault(0)
            } ?: 0
            YotoIcons.autoAssign(y.files, numberOffset = offset)

            if (s.reviewFirst) {
                // Stop here so the tracks can be renamed, reordered or removed
                s.review = true
                s.reviewOffset = offset
                keyFile.delete()
                finalText = "${files.size} tracks are ready to check"
            } else {
                // Hand over to the uploader, which keeps going on its own
                y.busy = true
                y.status = "Starting upload…"
                y.progress = 0f
                s.chain = true
                keyFile.delete()
                YotoService.upload(applicationContext)
                handedOff = true
                finalText = "Uploading ${files.size} tracks to Yoto…"
            }
        } catch (e: CancellationException) {
            s.message = "Cancelled"
            s.queue.clear()
            finalText = "Cancelled"
        } catch (e: Throwable) {
            Diag.error("spool", e)
            AudioSource.noteFailure(applicationContext, e)
            runLinks.forEach { if (it !in s.failed) s.failed.add(it) }
            s.message = Friendly.of(e, "Something went wrong")
            finalText = s.message!!
        } finally {
            getSharedPreferences("prefs", 0).edit().remove("interrupted_link").apply()
            s.busy = false
            if (!handedOff) s.startedMs = 0L
            wakeLock?.let { if (it.isHeld) it.release() }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        if (!handedOff) {
            getSystemService(NotificationManager::class.java).notify(
                DONE_ID,
                NotificationCompat.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("Spool")
                    .setContentText(finalText)
                    .setAutoCancel(true)
                    .setContentIntent(openApp(1))
                    .build()
            )
        }
        stopSelf()
    }

    // ---- splitting one long file ----

    private fun splitOne(
        uri: Uri, title: String, work: File, cancelled: () -> Boolean,
        given: List<EmbeddedChapter> = emptyList()
    ): List<YotoFile> {
        val dur = durationOf(uri)
        var segs = plan(uri, title, dur, cancelled, given)

        // Yoto allows 60 minutes per track: cut anything longer into equal parts
        var capped = false
        val limited = ArrayList<Seg>()
        for (g in segs) {
            val len = g.endUs - g.startUs
            if (g.endUs != Long.MAX_VALUE && len > MAX_TRACK_US) {
                capped = true
                val k = ((len + PART_US - 1) / PART_US).toInt()
                val part = len / k
                for (j in 0 until k) {
                    val a = g.startUs + j * part
                    val b = if (j == k - 1) g.endUs else a + part
                    limited.add(Seg(a, b, "${g.title}, part ${j + 1}"))
                }
            } else {
                limited.add(g)
            }
        }
        segs = limited

        if (segs.size == 1 && !capped) return listOf(YotoFile(title, uri)) // nothing to cut

        val out = ArrayList<YotoFile>()
        for ((i, g) in segs.withIndex()) {
            if (cancelled()) throw CancellationException("cancelled")
            status("Cutting ${i + 1}/${segs.size}: ${g.title}", i / segs.size.toFloat(), 2)
            val tmp = File(work, "segment.tmp")
            val ext = ChapterEngine.cutSegment(applicationContext, uri, g.startUs, g.endUs, tmp)
            val dest = File(work, "%02d - %s.%s".format(i + 1, safe(g.title), ext))
            tmp.renameTo(dest)
            out.add(YotoFile(g.title, Uri.fromFile(dest)))
        }
        return out
    }

    private fun plan(
        uri: Uri, title: String, knownDur: Long, cancelled: () -> Boolean,
        given: List<EmbeddedChapter> = emptyList()
    ): List<Seg> {
        val s = SpoolState
        var dur = knownDur
        fun whole() = listOf(Seg(0, if (dur > 0) dur else Long.MAX_VALUE, title))
        fun fromStarts(starts: List<Long>, titles: List<String>): List<Seg> {
            val end = if (dur > 0) dur else Long.MAX_VALUE
            return starts.indices.map { i ->
                Seg(starts[i], if (i + 1 < starts.size) starts[i + 1] else end, titles[i])
            }
        }

        return when (s.splitMode) {
            3 -> whole()
            2 -> {
                if (dur <= 0) return whole()
                val chunk = s.chunkMinutes.toInt().coerceAtLeast(1) * 60_000_000L
                var n = ((dur + chunk - 1) / chunk).toInt()
                if (n > 1 && dur - (n - 1) * chunk < chunk / 4) n--
                if (n < 2) whole()
                else fromStarts((0 until n).map { it * chunk }, (0 until n).map { "Part ${it + 1}" })
            }
            1 -> {
                status("Listening for silences…", 0f, 1)
                val (d, rms) = ChapterEngine.scan(applicationContext, uri, cancelled) { status("Listening for silences…", it * 0.95f, 1) }
                if (dur <= 0) dur = d
                val cuts = ChapterEngine.songCuts(ChapterEngine.findPauses(rms, 1500, 2000), dur)
                if (cuts.size < 2) whole() else fromStarts(cuts, cuts.indices.map { "Track %02d".format(it + 1) })
            }
            else -> {
                status("Looking for chapters…", -1f, 1)
                val emb = (if (given.size >= 2) given else EmbeddedChapters.read(applicationContext, uri))
                    .filter { dur <= 0 || it.startUs < dur }
                if (emb.size >= 2) {
                    val starts = emb.map { it.startUs }.toMutableList()
                    val titles = emb.mapIndexed { i, c -> c.title.ifBlank { "Chapter ${i + 1}" } }.toMutableList()
                    if (starts[0] > 3_000_000L) {
                        starts.add(0, 0L)
                        titles.add(0, "Intro")
                    } else {
                        starts[0] = 0L
                    }
                    return fromStarts(starts, titles)
                }
                if (dur in 1 until 8 * 60_000_000L) return whole() // a single song or short clip stays one track
                status("Scanning for pauses…", 0f, 1)
                val (d, rms) = ChapterEngine.scan(applicationContext, uri, cancelled) { status("Scanning for pauses…", it * 0.4f, 1) }
                if (dur <= 0) dur = d

                // Long audio: try spoken chapter titles first ("Chapter 3")
                if (dur >= 20 * 60_000_000L) {
                    val pauses = ChapterEngine.findPauses(rms)
                    val model = ModelManager.ensure(applicationContext) { status(it) }
                    val found = try {
                        ChapterEngine.detect(
                            applicationContext, uri, model,
                            listOf(0L) + pauses.map { it.speechStartUs }, cancelled
                        ) { done, total ->
                            status("Listening for chapter titles… $done/$total", 0.4f + 0.5f * done / total.toFloat(), 1)
                        }
                    } finally {
                        model.close()
                    }
                    if (found.size >= 2) {
                        val starts = ArrayList<Long>()
                        val titles = ArrayList<String>()
                        if (found.first().startUs > 3_000_000L) {
                            starts.add(0L)
                            titles.add("Intro")
                        }
                        found.forEachIndexed { i, f ->
                            starts.add(if (i == 0 && f.startUs <= 3_000_000L) 0L else f.startUs)
                            titles.add(f.title)
                        }
                        return fromStarts(starts, titles)
                    }
                }

                // No chapters found: treat it as a mix or album and cut at the silences between songs
                status("Looking for songs…", 0.95f, 1)
                val cuts = ChapterEngine.songCuts(ChapterEngine.findPauses(rms, 1500, 2000), dur)
                if (cuts.size < 2) whole() else fromStarts(cuts, cuts.indices.map { "Track %02d".format(it + 1) })
            }
        }
    }

    private fun openApp(tab: Int = -1): PendingIntent = PendingIntent.getActivity(
        this, if (tab < 0) 0 else 10 + tab,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).also { if (tab >= 0) it.putExtra("open_tab", tab) },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun notification(text: String): Notification {
        val cancel = PendingIntent.getService(
            this, 3,
            Intent(this, SpoolService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Spooling")
            .setContentText(text)
            .setProgress(
                100,
                (SpoolState.overall(SpoolState.stage, SpoolState.progress.coerceAtLeast(0f)) * 100).toInt(),
                SpoolState.progress < 0f
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .addAction(0, "Cancel", cancel)
            .build()
    }
}
