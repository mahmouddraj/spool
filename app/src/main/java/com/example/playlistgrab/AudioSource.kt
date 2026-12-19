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

    /** Returns the downloaded temp file; caller deletes its parent folder when done. */
    fun fetch(ctx: Context, track: TrackInfo): File {
        init(ctx)
        val dir = File(ctx.cacheDir, "dl/${System.nanoTime()}").apply { mkdirs() }
        val req = YoutubeDLRequest("ytsearch1:${track.artist} ${track.title}")
        req.addOption("-f", "bestaudio[ext=m4a]/bestaudio")
        req.addOption("--no-playlist")
        req.addOption("-o", "${dir.absolutePath}/audio.%(ext)s")
        YoutubeDL.getInstance().execute(req)
        return dir.listFiles()?.firstOrNull { !it.name.endsWith(".part") }
            ?: error("No audio downloaded")
    }
}
