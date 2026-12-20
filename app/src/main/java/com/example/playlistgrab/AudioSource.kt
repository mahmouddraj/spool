package com.example.playlistgrab

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import okhttp3.OkHttpClient
import java.io.File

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
        ready = true
        // Pull the newest yt-dlp so YouTube changes don't break us
        try {
            YoutubeDL.getInstance().updateYoutubeDL(ctx, YoutubeDL.UpdateChannel.STABLE)
        } catch (_: Exception) {
        }
    }

    /** Searches YouTube for a Spotify track. Caller deletes the file's parent folder when done. */
    fun fetch(ctx: Context, track: TrackInfo): File =
        run(ctx, "ytsearch1:${track.artist} ${track.title}", "audio.%(ext)s")

    /** Downloads the audio of a YouTube link, named after the video title. */
    fun fetchUrl(ctx: Context, url: String): File =
        run(ctx, url, "%(title).150s.%(ext)s")

    private fun run(ctx: Context, target: String, template: String): File {
        init(ctx)
        val dir = File(ctx.cacheDir, "dl/${System.nanoTime()}").apply { mkdirs() }
        val req = YoutubeDLRequest(target)
        req.addOption("-f", "bestaudio[ext=m4a]/bestaudio")
        req.addOption("--no-playlist")
        req.addOption("--windows-filenames")
        req.addOption("-o", "${dir.absolutePath}/$template")
        YoutubeDL.getInstance().execute(req)
        return dir.listFiles()?.firstOrNull { !it.name.endsWith(".part") }
            ?: error("No audio downloaded")
    }
}
