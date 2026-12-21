package com.spool.app

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder

/** Finds things to spool without leaving the app. */
object Search {
    class Hit(val title: String, val subtitle: String, val kind: String, val ref: String, val track: TrackInfo? = null)

    private val http = OkHttpClient()
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun youtube(ctx: Context, q: String): List<Hit> =
        AudioSource.search(ctx, q).map { p ->
            val clean = { i: Int -> p.getOrElse(i) { "" }.takeIf { it != "NA" && it != "None" }.orEmpty() }
            Hit(p[1], listOf(clean(2), clean(3)).filter { it.isNotBlank() }.joinToString(" · "), "yt", "https://www.youtube.com/watch?v=${p[0]}")
        }

    private fun getJson(url: String): JSONObject = http.newCall(Request.Builder().url(url).build()).execute().use {
        if (!it.isSuccessful) error("Search failed (HTTP ${it.code})")
        JSONObject(it.body!!.string())
    }

    /** Albums and songs from Apple's open catalog. The audio is then found on YouTube, like a Spotify link. */
    fun catalog(q: String): List<Hit> {
        val out = ArrayList<Hit>()
        val albums = getJson("https://itunes.apple.com/search?media=music&entity=album&limit=8&term=${enc(q)}").optJSONArray("results")
        for (i in 0 until (albums?.length() ?: 0)) {
            val o = albums!!.getJSONObject(i)
            out.add(
                Hit(
                    o.optString("collectionName"),
                    "Album · ${o.optString("artistName")} · ${o.optInt("trackCount")} tracks", "album",
                    o.optLong("collectionId").toString()
                )
            )
        }
        val songs = getJson("https://itunes.apple.com/search?media=music&entity=song&limit=8&term=${enc(q)}").optJSONArray("results")
        for (i in 0 until (songs?.length() ?: 0)) {
            val o = songs!!.getJSONObject(i)
            out.add(
                Hit(
                    o.optString("trackName"), "Song · ${o.optString("artistName")}", "song", "",
                    TrackInfo(o.optString("trackName"), o.optString("artistName"))
                )
            )
        }
        return out
    }

    fun albumTracks(id: String, name: String): PlaylistInfo {
        val arr = getJson("https://itunes.apple.com/lookup?id=$id&entity=song").optJSONArray("results")
        val tracks = (0 until (arr?.length() ?: 0)).map { arr!!.getJSONObject(it) }
            .filter { it.optString("wrapperType") == "track" }
            .sortedBy { it.optInt("discNumber", 1) * 1000 + it.optInt("trackNumber") }
            .map { TrackInfo(it.optString("trackName"), it.optString("artistName")) }
        if (tracks.isEmpty()) error("No tracks found for that album")
        return PlaylistInfo(name, tracks)
    }
}

@Composable
internal fun SearchDialog(onLink: (String) -> Unit, onPlaylist: (PlaylistInfo) -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var music by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var hits by remember { mutableStateOf<List<Search.Hit>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var searched by remember { mutableStateOf(false) }

    fun go() {
        if (query.isBlank() || busy) return
        busy = true
        error = null
        scope.launch {
            try {
                hits = withContext(Dispatchers.IO) { if (music) Search.catalog(query.trim()) else Search.youtube(ctx, query.trim()) }
                searched = true
            } catch (e: Exception) {
                error = e.message ?: "Search failed"
            }
            busy = false
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(0.95f).heightIn(max = 620.dp), shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Search", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !music, onClick = { music = false; hits = emptyList(); searched = false }, label = { Text("YouTube") })
                    FilterChip(selected = music, onClick = { music = true; hits = emptyList(); searched = false }, label = { Text("Songs & albums") })
                }
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    label = { Text(if (music) "Song, album or artist" else "What to look for") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { go() }),
                    trailingIcon = { TextButton(onClick = { go() }, enabled = !busy) { Text(if (busy) "…" else "Go") } },
                    modifier = Modifier.fillMaxWidth()
                )
                if (music) Hint(
                    "Spotify's own search needs a developer login, so this uses Apple's open music catalog. " +
                        "The audio is found on YouTube, the same way as a Spotify link."
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (searched && hits.isEmpty() && error == null) Hint("Nothing found.")
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    hits.forEach { h ->
                        OutlinedCard(
                            Modifier.fillMaxWidth().clickable(enabled = !busy) {
                                when (h.kind) {
                                    "yt" -> { onLink(h.ref); onDismiss() }
                                    "song" -> { onPlaylist(PlaylistInfo(h.title, listOf(h.track!!))); onDismiss() }
                                    else -> {
                                        busy = true
                                        scope.launch {
                                            try {
                                                val pl = withContext(Dispatchers.IO) { Search.albumTracks(h.ref, h.title) }
                                                onPlaylist(pl)
                                                onDismiss()
                                            } catch (e: Exception) {
                                                error = e.message ?: "Couldn't open that album"
                                                busy = false
                                            }
                                        }
                                    }
                                }
                            }
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text(h.title, maxLines = 2, style = MaterialTheme.typography.titleSmall)
                                if (h.subtitle.isNotBlank()) Hint(h.subtitle)
                            }
                        }
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Close") }
            }
        }
    }
}
