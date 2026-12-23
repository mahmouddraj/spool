package com.spool.app

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import okhttp3.OkHttpClient
import java.io.File
import androidx.work.Worker
import androidx.work.WorkerParameters

val httpClient: OkHttpClient by lazy { OkHttpClient() }

/**
 * Finds a song on YouTube and downloads its audio with yt-dlp
 * (bundled via youtubedl-android) into a temp file.
 */
object AudioSource {
    private var ready = false

    @Synchronized
    fun init(ctx: Context) {
        if (ready) return
        YoutubeDL.getInstance().init(ctx)
        FFmpeg.getInstance().init(ctx)
        ready = true
        // Pull the newest yt-dlp so YouTube changes don't break us
        try {
            YoutubeDL.getInstance().updateYoutubeDL(ctx, YoutubeDL.UpdateChannel.STABLE)
            noteUpdated(ctx)
        } catch (_: Exception) {
        }
    }

    private var lastUpdateMs = 0L

    private fun noteUpdated(ctx: Context) {
        lastUpdateMs = System.currentTimeMillis()
        ctx.getSharedPreferences("prefs", 0).edit()
            .putLong("ytdlp_checked", lastUpdateMs)
            .putString("ytdlp_version", runCatching { YoutubeDL.getInstance().version(ctx) }.getOrNull() ?: "unknown")
            .apply()
    }

    /** Version and time of the last downloader check, for the Settings screen and the support report. No network. */
    fun lastCheckInfo(ctx: Context): String {
        val p = ctx.getSharedPreferences("prefs", 0)
        val at = p.getLong("ytdlp_checked", 0L)
        val v = p.getString("ytdlp_version", null)
        return if (at == 0L) "not checked yet" else "${v ?: "unknown"}, checked ${java.text.SimpleDateFormat("d MMM, h:mm a", java.util.Locale.getDefault()).format(java.util.Date(at))}"
    }

    private val BROKEN = Regex("unable to extract|nsig|signature extraction|requested format is not available|http error 403|unable to download (video|webpage)", RegexOption.IGNORE_CASE)

    /** A download failed in a way that usually means YouTube changed. Update the downloader in the background, at most every 6 hours. */
    fun noteFailure(ctx: Context, e: Throwable) {
        if (!BROKEN.containsMatchIn(e.message.orEmpty())) return
        val last = ctx.getSharedPreferences("prefs", 0).getLong("ytdlp_checked", 0L)
        if (System.currentTimeMillis() - last < 6 * 3600_000L) return
        Thread { runCatching { updateNow(ctx.applicationContext) } }.start()
    }

    /** Installed yt-dlp version, for the Settings screen. */
    fun version(ctx: Context): String {
        init(ctx)
        return YoutubeDL.getInstance().version(ctx) ?: "unknown"
    }

    /** Checks for a newer yt-dlp right now. Returns a short message for the person. */
    @Synchronized
    fun updateNow(ctx: Context): String {
        init(ctx)
        val before = version(ctx)
        YoutubeDL.getInstance().updateYoutubeDL(ctx, YoutubeDL.UpdateChannel.STABLE)
        noteUpdated(ctx)
        val after = version(ctx)
        return if (after != before) "Updated to $after" else "Already up to date ($after)"
    }

    /** Chapters yt-dlp found for a downloaded video (from YouTube chapters or timestamps in the description). */
    fun readChapters(audio: File): List<EmbeddedChapter> {
        val json = audio.parentFile?.listFiles()?.firstOrNull { it.name.endsWith(".info.json") } ?: return emptyList()
        return runCatching {
            val arr = org.json.JSONObject(json.readText()).optJSONArray("chapters") ?: return emptyList()
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                EmbeddedChapter((o.optDouble("start_time", 0.0) * 1_000_000).toLong(), o.optString("title"))
            }
        }.getOrDefault(emptyList())
    }

    /** YouTube search results: id, title, channel, length. */
    fun search(ctx: Context, query: String): List<List<String>> {
        init(ctx)
        val req = YoutubeDLRequest("ytsearch10:$query")
        req.addOption("--flat-playlist")
        req.addOption("--print", "%(id)s\t%(title)s\t%(channel)s\t%(duration_string)s")
        val out = YoutubeDL.getInstance().execute(req).out
        return out.lines().map { it.split("\t") }.filter { it.size >= 2 && it[0].matches(Regex("[A-Za-z0-9_-]{6,20}")) }
    }

    /** The description text of one YouTube video, without downloading it. */
    fun describe(ctx: Context, url: String): String {
        init(ctx)
        val req = YoutubeDLRequest(url)
        req.addOption("--skip-download")
        req.addOption("--no-playlist")
        req.addOption("--print", "%(description)s")
        return YoutubeDL.getInstance().execute(req).out.trim().takeIf { it != "NA" && it != "None" }.orEmpty()
    }

    /** Video ids in a YouTube playlist or channel (newest 50), without downloading anything. */
    fun listPlaylistIds(ctx: Context, url: String): List<String> {
        init(ctx)
        val req = YoutubeDLRequest(url)
        req.addOption("--flat-playlist")
        req.addOption("--playlist-end", "50")
        req.addOption("--print", "%(id)s")
        val out = YoutubeDL.getInstance().execute(req).out
        return out.lines().map { it.trim() }.filter { Regex("[A-Za-z0-9_-]{6,20}").matches(it) }.distinct()
    }

    private val AUDIO_EXT = setOf("mp3", "m4a", "webm", "opus", "ogg")

    /** Shell-style single quoting, because yt-dlp splits --postprocessor-args like a shell. */
    private fun q(s: String) = "'" + s.replace("'", "'\"'\"'") + "'"

    /** Searches YouTube for a Spotify track. Caller deletes the file's parent folder when done. */
    fun fetch(ctx: Context, track: TrackInfo, mp3: Boolean): File =
        run(ctx, "ytsearch1:${track.artist} ${track.title}", "audio.%(ext)s", mp3, track)

    /** Downloads the audio of a YouTube link, named after the video title. */
    fun fetchUrl(ctx: Context, url: String, mp3: Boolean): File =
        run(ctx, url, "%(title).150s.%(ext)s", mp3, null)

    private fun run(ctx: Context, target: String, template: String, mp3: Boolean, meta: TrackInfo?): File {
        init(ctx)
        val dir = File(ctx.cacheDir, "dl/${System.nanoTime()}").apply { mkdirs() }
        val req = YoutubeDLRequest(target)
        req.addOption("-f", "bestaudio[ext=m4a]/bestaudio")
        req.addOption("--no-playlist")
        req.addOption("--windows-filenames")
        if (mp3) {
            req.addOption("-x")
            req.addOption("--audio-format", "mp3")
            req.addOption("--audio-quality", "0")
            req.addOption("--embed-thumbnail")
            req.addOption("--convert-thumbnails", "jpg")
            if (meta == null) {
                req.addOption("--write-info-json") // lets us read chapters from the description
                req.addOption("--embed-metadata") // YouTube title/uploader
            } else {
                // Tag with Spotify's title and artist instead of the YouTube video's
                req.addOption(
                    "--postprocessor-args",
                    "ExtractAudio:-metadata title=${q(meta.title)} -metadata artist=${q(meta.artist)}"
                )
            }
        }
        req.addOption("-o", "${dir.absolutePath}/$template")
        try {
            YoutubeDL.getInstance().execute(req)
        } catch (e: Exception) {
            // YouTube changes break old versions: update once (at most hourly) and try again
            if (System.currentTimeMillis() - lastUpdateMs < 3_600_000L) throw e
            try {
                updateNow(ctx)
            } catch (_: Exception) {
                throw e
            }
            dir.listFiles()?.forEach { it.delete() }
            YoutubeDL.getInstance().execute(req)
        }
        return dir.listFiles()?.firstOrNull { it.extension in AUDIO_EXT }
            ?: error("No audio downloaded")
    }
}


/** Once a week, in the background, so the YouTube downloader is current before it's needed. */
class DownloaderWorker(ctx: android.content.Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        runCatching { AudioSource.updateNow(applicationContext) }.onFailure { Diag.error("downloader update", it) }
        return Result.success()
    }
}
