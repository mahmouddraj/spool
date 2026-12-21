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
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder

/** Finds things to spool without leaving the app. */
object Search {
    class Hit(val title: String, val subtitle: String, val ref: String, val source: String)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun youtube(ctx: Context, q: String): List<Hit> =
        AudioSource.search(ctx, q).map { p ->
            val clean = { i: Int -> p.getOrElse(i) { "" }.takeIf { it != "NA" && it != "None" }.orEmpty() }
            Hit(p[1], listOf(clean(2), clean(3)).filter { it.isNotBlank() }.joinToString(" · "), "https://www.youtube.com/watch?v=${p[0]}", "YouTube")
        }

    private fun getJson(url: String): JSONObject =
        httpClient.newCall(Request.Builder().url(url).header("User-Agent", "Spool").build()).execute().use {
            if (!it.isSuccessful) error("HTTP ${it.code}")
            JSONObject(it.body!!.string())
        }

    /** Free, legal audio: LibriVox audiobooks, plus the Internet Archive's audiobook, radio and open audio collections. */
    fun freeAudio(q: String): List<Hit> {
        val out = ArrayList<Hit>()
        val seen = HashSet<String>()
        runCatching {
            val books = getJson("https://librivox.org/api/feed/audiobooks/?title=${enc(q)}&format=json&limit=8").optJSONArray("books")
            for (i in 0 until (books?.length() ?: 0)) {
                val b = books!!.getJSONObject(i)
                val link = b.optString("url_iarchive").takeIf { it.isNotBlank() } ?: continue
                val author = b.optJSONArray("authors")?.optJSONObject(0)
                    ?.let { listOf(it.optString("first_name"), it.optString("last_name")).filter { s -> s.isNotBlank() }.joinToString(" ") }.orEmpty()
                if (seen.add(link)) out.add(Hit(b.optString("title"), listOf("Audiobook", author, b.optString("totaltime")).filter { it.isNotBlank() }.joinToString(" · "), link, "LibriVox"))
            }
        }
        runCatching {
            val clean = q.replace(Regex("""[\"():\[\]{}^~*?\\/]"""), " ").trim()
            val collections = "collection:librivoxaudio OR collection:audio_bookspoetry OR collection:oldtimeradio OR collection:opensource_audio OR collection:audio_podcast"
            val query = "($clean) AND ($collections) AND mediatype:audio"
            val docs = getJson(
                "https://archive.org/advancedsearch.php?q=${enc(query)}&fl%5B%5D=identifier&fl%5B%5D=title&fl%5B%5D=creator" +
                    "&rows=10&page=1&output=json&sort%5B%5D=downloads+desc"
            ).optJSONObject("response")?.optJSONArray("docs")
            for (i in 0 until (docs?.length() ?: 0)) {
                val d = docs!!.getJSONObject(i)
                val link = "https://archive.org/details/${d.optString("identifier")}"
                val creator = d.optJSONArray("creator")?.optString(0) ?: d.optString("creator")
                if (seen.add(link)) out.add(Hit(d.optString("title").ifBlank { d.optString("identifier") }, creator, link, "Internet Archive"))
            }
        }
        runCatching {
            val res = getJson("https://api.openverse.org/v1/audio/?q=${enc(q)}&page_size=10").optJSONArray("results")
            for (i in 0 until (res?.length() ?: 0)) {
                val o = res!!.getJSONObject(i)
                val url = o.optString("url")
                if (WebAudio.direct(url) == null || !seen.add(url)) continue
                val license = "CC " + o.optString("license").uppercase() + o.optString("license_version").let { if (it.isBlank()) "" else " $it" }
                val from = o.optString("source").replace('_', ' ').replaceFirstChar { it.uppercase() }
                out.add(Hit(o.optString("title"), listOf(o.optString("creator"), license, from).filter { it.isNotBlank() }.joinToString(" · "), url, "Openverse"))
            }
        }
        return out
    }
}

@Composable
internal fun SearchDialog(onLink: (String) -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var free by remember { mutableStateOf(false) }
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
                hits = withContext(Dispatchers.IO) { if (free) Search.freeAudio(query.trim()) else Search.youtube(ctx, query.trim()) }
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
                    FilterChip(selected = !free, onClick = { free = false; hits = emptyList(); searched = false }, label = { Text("YouTube") })
                    FilterChip(selected = free, onClick = { free = true; hits = emptyList(); searched = false }, label = { Text("Free audio") })
                }
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    label = { Text(if (free) "Book, story or show" else "What to look for") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { go() }),
                    trailingIcon = { TextButton(onClick = { go() }, enabled = !busy) { Text(if (busy) "…" else "Go") } },
                    modifier = Modifier.fillMaxWidth()
                )
                if (free) Hint("LibriVox audiobooks, Internet Archive audio, and Creative Commons music and sounds from Openverse. Each result shows where it came from.")
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (searched && hits.isEmpty() && error == null) Hint("Nothing found.")
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    hits.forEach { h ->
                        OutlinedCard(Modifier.fillMaxWidth().clickable { onLink(h.ref); onDismiss() }) {
                            Column(Modifier.padding(12.dp)) {
                                Text(h.source, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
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
