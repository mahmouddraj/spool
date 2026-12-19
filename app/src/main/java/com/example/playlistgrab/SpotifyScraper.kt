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

    fun extractPlaylistId(text: String): String? =
        Regex("playlist/([A-Za-z0-9]+)").find(text)?.groupValues?.get(1)

    fun fetch(client: OkHttpClient, linkOrText: String): PlaylistInfo {
        val id = extractPlaylistId(linkOrText) ?: error("That doesn't look like a Spotify playlist link")
        val req = Request.Builder()
            .url("https://open.spotify.com/embed/playlist/$id")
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

        val list = entity.getJSONArray("trackList")
        val tracks = (0 until list.length()).map {
            val t = list.getJSONObject(it)
            TrackInfo(title = t.getString("title"), artist = t.optString("subtitle"))
        }
        return PlaylistInfo(entity.optString("name", "Playlist"), tracks)
    }
}
