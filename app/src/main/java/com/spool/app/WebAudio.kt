package com.spool.app

import org.json.JSONObject
import okhttp3.Request
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

/** Plain web audio: Internet Archive items (which include LibriVox books) and direct links to audio files. */
object WebAudio {
    class Track(val title: String, val url: String, val ext: String)
    class Item(val title: String, val files: List<Track>)

    private val DIRECT = Regex("""^https?://\S+?\.(mp3|m4a|m4b|aac|ogg|opus|wav|flac)(\?\S*)?$""", RegexOption.IGNORE_CASE)
    private val client get() = httpClient.newBuilder().readTimeout(60, TimeUnit.SECONDS).build()

    fun archiveId(link: String): String? =
        Regex("""archive\.org/details/([^/?#\s]+)""").find(link)?.groupValues?.get(1)

    fun direct(link: String): String? = link.trim().takeIf { DIRECT.matches(it) }

    private fun str(o: JSONObject, key: String): String {
        val a = o.optJSONArray(key)
        return if (a != null && a.length() > 0) a.optString(0) else o.optString(key)
    }

    /** Lists the audio files of an Internet Archive item, one quality only so tracks aren't doubled. */
    fun archiveItem(id: String): Item {
        val req = Request.Builder().url("https://archive.org/metadata/$id").header("User-Agent", "Spool").build()
        val o = client.newCall(req).execute().use {
            if (!it.isSuccessful) error("Internet Archive returned HTTP ${it.code}")
            JSONObject(it.body!!.string())
        }
        val title = o.optJSONObject("metadata")?.let { str(it, "title") }?.ifBlank { null } ?: id
        val arr = o.optJSONArray("files") ?: error("That item has no files")
        val all = (0 until arr.length()).map { arr.getJSONObject(it) }
        val prefer = listOf(
            "VBR MP3", "128Kbps MP3", "MP3", "192Kbps MP3", "160Kbps MP3", "256Kbps MP3", "320Kbps MP3",
            "96Kbps MP3", "64Kbps MP3", "Ogg Vorbis"
        )
        val chosen = prefer.firstNotNullOfOrNull { fmt -> all.filter { it.optString("format") == fmt }.takeIf { it.isNotEmpty() } }
            ?: error("No audio files found in that item")
        val sorted = chosen.sortedWith(
            compareBy<JSONObject>({ Regex("""^\d+""").find(it.optString("track"))?.value?.toIntOrNull() ?: Int.MAX_VALUE }, { it.optString("name") })
        ).take(100)
        val tracks = sorted.map {
            val name = it.getString("name")
            Track(
                it.optString("title").ifBlank { name.substringAfterLast('/').substringBeforeLast('.').replace('_', ' ') },
                "https://archive.org/download/$id/" + name.split("/").joinToString("/") { p -> java.net.URLEncoder.encode(p, "UTF-8").replace("+", "%20") },
                name.substringAfterLast('.', "mp3").lowercase()
            )
        }
        return Item(title, tracks)
    }

    fun download(url: String, dest: File, cancelled: () -> Boolean) {
        val req = Request.Builder().url(url).header("User-Agent", "Spool").build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) error("Download failed (HTTP ${r.code})")
            r.body!!.byteStream().use { input ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled()) throw CancellationException("cancelled")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
        }
    }

    fun bytes(url: String): ByteArray =
        client.newCall(Request.Builder().url(url).header("User-Agent", "Spool").build()).execute().use {
            if (!it.isSuccessful) error("HTTP ${it.code}")
            it.body!!.bytes()
        }
}
