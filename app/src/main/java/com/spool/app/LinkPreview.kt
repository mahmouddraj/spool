package com.spool.app

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Title and picture for a pasted YouTube or Spotify link, from their public oEmbed pages. */
object LinkPreview {
    class Preview(val title: String, val thumb: String?)

    fun fetch(link: String): Preview? {
        val enc = URLEncoder.encode(link, "UTF-8")
        val api = when {
            Regex("youtube\\.com|youtu\\.be").containsMatchIn(link) -> "https://www.youtube.com/oembed?format=json&url=$enc"
            link.contains("open.spotify.com") -> "https://open.spotify.com/oembed?url=$enc"
            else -> return null
        }
        val c = URL(api).openConnection() as HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 6000
        return try {
            if (c.responseCode !in 200..299) null
            else {
                val j = JSONObject(c.inputStream.bufferedReader().readText())
                val t = j.optString("title").ifBlank { return null }
                Preview(t, j.optString("thumbnail_url").ifBlank { null })
            }
        } finally {
            c.disconnect()
        }
    }
}
