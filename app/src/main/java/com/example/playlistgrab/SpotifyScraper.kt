package com.example.playlistgrab

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

data class TrackInfo(val title: String, val artist: String)
data class PlaylistInfo(val name: String, val tracks: List<TrackInfo>)

/**
 * Reads a public playlist from Spotify's embed page. No API key or login.
 * The embed page ships its data as JSON in a __NEXT_DATA__ script tag.
 * This is undocumented and can change; it is also capped (~100 tracks).
 */
object SpotifyScraper {
    private const val UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36"

    /** Returns (type, id) for a playlist, album or track link, or null. */
    fun parseLink(text: String): Pair<String, String>? =
        Regex("(playlist|album|track)/([A-Za-z0-9]+)").find(text)
            ?.let { it.groupValues[1] to it.groupValues[2] }

    fun fetch(client: OkHttpClient, linkOrText: String): PlaylistInfo {
        val (type, id) = parseLink(linkOrText)
            ?: error("That doesn't look like a Spotify playlist, album or track link")
        val req = Request.Builder()
            .url("https://open.spotify.com/embed/$type/$id")
            .header("User-Agent", UA)
            .build()
        val html = client.newCall(req).execute().use {
            if (!it.isSuccessful) error("Spotify returned HTTP ${it.code}")
            it.body!!.string()
        }
        val json = Regex(
            """<script id="__NEXT_DATA__" type="application/json">(.*?)</script>""",
            RegexOption.DOT_MATCHES_ALL
        ).find(html)?.groupValues?.get(1) ?: error("Couldn't read playlist data (is it public?)")

        val entity = JSONObject(json)
            .getJSONObject("props").getJSONObject("pageProps")
            .getJSONObject("state").getJSONObject("data")
            .getJSONObject("entity")

        val name = entity.optString("name", entity.optString("title", "Download"))
        val list = entity.optJSONArray("trackList")
        val tracks = if (list != null) {
            (0 until list.length()).map {
                val t = list.getJSONObject(it)
                TrackInfo(title = t.getString("title"), artist = t.optString("subtitle"))
            }
        } else {
            // Single track: artist may be in "artists" or "subtitle"
            val artist = entity.optJSONArray("artists")?.optJSONObject(0)?.optString("name")
                ?: entity.optString("subtitle")
            listOf(TrackInfo(title = name, artist = artist))
        }
        return PlaylistInfo(name, tracks)
    }
}
