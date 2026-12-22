package com.spool.app

import org.json.JSONObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

/** Plain web audio: Internet Archive items (which include LibriVox books) and direct links to audio files. */
object WebAudio {
    class Track(val title: String, val url: String, val ext: String, val seconds: Int = 0)
    class Item(val title: String, val files: List<Track>, val cover: String? = null, val description: String = "")

    private fun plain(html: String): String =
        if (html.isBlank()) "" else android.text.Html.fromHtml(html, android.text.Html.FROM_HTML_MODE_COMPACT).toString().trim()

    private fun secondsOf(v: String): Int {
        if (v.isBlank()) return 0
        if (':' in v) return v.split(':').fold(0) { acc, p -> acc * 60 + (p.toDoubleOrNull()?.toInt() ?: 0) }
        return v.toDoubleOrNull()?.toInt() ?: 0
    }

    private val DIRECT = Regex("""^https?://\S+?\.(mp3|m4a|m4b|aac|ogg|oga|opus|wav|flac)(\?\S*)?$""", RegexOption.IGNORE_CASE)
    private val client get() = httpClient.newBuilder().readTimeout(60, TimeUnit.SECONDS).build()

    fun archiveId(link: String): String? =
        Regex("""archive\.org/details/([^/?#\s]+)""").find(link)?.groupValues?.get(1)

    val AUDIO_EXT = setOf("mp3", "m4a", "m4b", "aac", "ogg", "oga", "opus", "wav", "flac")

    /** A link Spool can download directly: an audio file URL, or a Dropbox or Google Drive share link to one. */
    fun direct(link: String): String? {
        val u = link.trim()
        if (!u.startsWith("http", ignoreCase = true) || u.contains(' ')) return null
        val l = u.lowercase()
        if ("dropbox.com" in l && ("/s/" in l || "/scl/" in l || DIRECT.matches(u))) {
            return when {
                Regex("""[?&]dl=0""").containsMatchIn(u) -> u.replace(Regex("""([?&])dl=0"""), "$1dl=1")
                Regex("""[?&]dl=1""").containsMatchIn(u) -> u
                else -> u + (if ('?' in u) "&dl=1" else "?dl=1")
            }
        }
        Regex("""drive\.google\.com/file/d/([\w-]+)""").find(u)?.let {
            return "https://drive.usercontent.google.com/download?id=${it.groupValues[1]}&export=download&confirm=t"
        }
        Regex("""drive\.google\.com/open\?id=([\w-]+)""").find(u)?.let {
            return "https://drive.usercontent.google.com/download?id=${it.groupValues[1]}&export=download&confirm=t"
        }
        return u.takeIf { DIRECT.matches(it) }
    }

    /** Episodes of a podcast feed, newest first. */
    fun feed(feedUrl: String, max: Int = 40): Item {
        val req = Request.Builder().url(feedUrl).header("User-Agent", "Spool").build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) error("The feed returned HTTP ${r.code}")
            val parser = android.util.Xml.newPullParser()
            parser.setInput(r.body!!.byteStream(), null)
            var title = ""
            var cover: String? = null
            var desc = ""
            val tracks = ArrayList<Track>()
            var inItem = false
            var itemTitle = ""
            var enc: String? = null
            var encType = ""
            var ev = parser.eventType
            while (ev != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (ev == org.xmlpull.v1.XmlPullParser.START_TAG) {
                    when (parser.name) {
                        "item" -> { inItem = true; itemTitle = ""; enc = null; encType = "" }
                        "title" -> { val t = parser.nextText(); if (inItem) itemTitle = t else if (title.isBlank()) title = t }
                        "enclosure" -> if (inItem) { enc = parser.getAttributeValue(null, "url"); encType = parser.getAttributeValue(null, "type").orEmpty() }
                        "description", "itunes:summary" -> { val d = parser.nextText(); if (!inItem && desc.isBlank()) desc = d }
                        "itunes:image", "image" -> if (!inItem && cover == null) cover = parser.getAttributeValue(null, "href")
                    }
                } else if (ev == org.xmlpull.v1.XmlPullParser.END_TAG && parser.name == "item") {
                    val u = enc
                    if (u != null && tracks.size < max) {
                        val fromUrl = u.substringBefore('?').substringAfterLast('.', "").lowercase()
                        val ext = if (fromUrl in AUDIO_EXT) fromUrl else when {
                            "mp4" in encType || "m4a" in encType -> "m4a"
                            "ogg" in encType -> "ogg"
                            else -> "mp3"
                        }
                        tracks.add(Track(itemTitle.trim().ifBlank { "Episode ${tracks.size + 1}" }, u, ext))
                    }
                    inItem = false
                }
                ev = parser.next()
            }
            if (tracks.isEmpty()) error("No episodes found in that feed")
            return Item(title.trim().ifBlank { "Podcast" }, tracks, cover, plain(desc))
        }
    }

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
        val description = plain(o.optJSONObject("metadata")?.let { m -> m.optJSONArray("description")?.let { a -> (0 until a.length()).joinToString("\n") { a.optString(it) } } ?: m.optString("description") }.orEmpty())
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
                name.substringAfterLast('.', "mp3").lowercase(),
                secondsOf(it.optString("length"))
            )
        }
        return Item(title, tracks, null, description)
    }

    /** Downloads a file. Returns the file name the server suggested, if any. */
    fun download(url: String, dest: File, cancelled: () -> Boolean): String? {
        val parsed = url.toHttpUrlOrNull() ?: error("That isn't a valid link")
        val b = Request.Builder()
            .url(parsed.newBuilder().username("").password("").build())
            .header("User-Agent", "Spool")
        if (parsed.username.isNotEmpty()) b.header("Authorization", okhttp3.Credentials.basic(parsed.username, parsed.password))
        client.newCall(b.build()).execute().use { r ->
            if (!r.isSuccessful) error("Download failed (HTTP ${r.code})")
            val name = r.header("Content-Disposition")
                ?.let { Regex("""filename\*?=(?:UTF-8'')?"?([^";]+)""", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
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
            return name
        }
    }

    fun bytes(url: String): ByteArray =
        client.newCall(Request.Builder().url(url).header("User-Agent", "Spool").build()).execute().use {
            if (!it.isSuccessful) error("HTTP ${it.code}")
            it.body!!.bytes()
        }
}
