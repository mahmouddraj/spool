package com.spool.app

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.documentfile.provider.DocumentFile

/** Warns before an upload that is likely to hit Yoto's Make Your Own limits. */
object YotoChecks {
    private class Stat(val bytes: Long, val seconds: Int)

    private val cache = HashMap<String, Stat>()

    private fun stat(ctx: Context, uri: Uri): Stat = synchronized(cache) {
        cache.getOrPut(uri.toString()) {
            val bytes = if (uri.scheme == "file") java.io.File(uri.path!!).length()
            else DocumentFile.fromSingleUri(ctx, uri)?.length() ?: 0L
            var secs = 0
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(ctx, uri)
                val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                secs = (ms / 1000).toInt()
            } catch (_: Exception) {
            } finally {
                runCatching { r.release() }
            }
            Stat(bytes, secs)
        }
    }

    /** Total size in bytes and length in seconds. Blocking. */
    fun summary(ctx: Context, files: List<YotoFile>): Pair<Long, Int> {
        val s = files.map { stat(ctx, it.uri) }
        return s.sumOf { it.bytes } to s.sumOf { it.seconds }
    }

    private fun names(list: List<String>): String =
        list.take(3).joinToString(", ") { "\"$it\"" } + if (list.size > 3) " and ${list.size - 3} more" else ""

    /** Blocking. Limits: 100 tracks, 60 min and 100 MB per track, 500 MB and 5 hours per card. */
    fun warnings(ctx: Context, files: List<YotoFile>, existing: List<YotoTrackRow>): List<String> {
        if (files.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        val stats = files.map { it to stat(ctx, it.uri) }

        val count = existing.size + files.size
        if (count > 100) out.add("That would make $count tracks. A Yoto card holds up to 100.")

        val long = stats.filter { it.second.seconds > 3600 }.map { it.first.title }
        if (long.isNotEmpty()) {
            out.add("Longer than 60 minutes, Yoto's limit per track: ${names(long)}. Cut it up first in the Split tab with Fixed length.")
        }
        val big = stats.filter { it.second.bytes > 100L * 1024 * 1024 }.map { it.first.title }
        if (big.isNotEmpty()) out.add("Larger than 100 MB, Yoto's limit per track: ${names(big)}.")

        val totalMb = stats.sumOf { it.second.bytes } / 1048576
        if (totalMb > 500) out.add("These files total about $totalMb MB. A card holds 500 MB.")

        val totalSecs = existing.sumOf { it.seconds } + stats.sumOf { it.second.seconds }
        if (totalSecs > 5 * 3600) {
            out.add("The playlist would run ${"%.1f".format(totalSecs / 3600.0)} hours. A card holds 5 hours.")
        }
        return out
    }
}
