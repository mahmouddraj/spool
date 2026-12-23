package com.spool.app

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder

/** Finds things to spool without leaving the app. Every hit says which service it came from. */
object Search {
    class Hit(val title: String, val subtitle: String, val ref: String, val source: String, val kind: String = "link", val image: String? = null, val description: String = "")

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun youtube(ctx: Context, q: String): List<Hit> =
        AudioSource.search(ctx, q).map { p ->
            val clean = { i: Int -> p.getOrElse(i) { "" }.takeIf { it != "NA" && it != "None" }.orEmpty() }
            Hit(p[1], listOf(clean(2), clean(3)).filter { it.isNotBlank() }.joinToString(" · "), "https://www.youtube.com/watch?v=${p[0]}", "YouTube", "link", "https://i.ytimg.com/vi/${p[0]}/mqdefault.jpg")
        }

    private fun getJson(url: String): JSONObject =
        httpClient.newCall(Request.Builder().url(url).header("User-Agent", "Spool").build()).execute().use {
            if (!it.isSuccessful) error("HTTP ${it.code}")
            JSONObject(it.body!!.string())
        }

    /** Free, legal audio: LibriVox and other Internet Archive audio, Wikimedia Commons and Openverse (Creative Commons). */
    fun freeAudio(q: String): List<Hit> {
        val out = ArrayList<Hit>()
        val seen = HashSet<String>()

        runCatching {
            val clean = q.replace(Regex("""[\"():\[\]{}^~*?\\/]"""), " ").trim()
            val collections = "collection:librivoxaudio OR collection:audio_bookspoetry OR collection:oldtimeradio OR collection:opensource_audio OR collection:audio_podcast"
            val query = "(title:($clean) OR creator:($clean)) AND ($collections) AND mediatype:audio"
            val docs = getJson(
                "https://archive.org/advancedsearch.php?q=${enc(query)}&fl%5B%5D=identifier&fl%5B%5D=title&fl%5B%5D=creator&fl%5B%5D=collection" +
                    "&rows=12&page=1&output=json&sort%5B%5D=downloads+desc"
            ).optJSONObject("response")?.optJSONArray("docs")
            for (i in 0 until (docs?.length() ?: 0)) {
                val d = docs!!.getJSONObject(i)
                val link = "https://archive.org/details/${d.optString("identifier")}"
                val creator = d.optJSONArray("creator")?.optString(0) ?: d.optString("creator")
                val cols = d.optJSONArray("collection")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: listOf(d.optString("collection"))
                val source = when {
                    "librivoxaudio" in cols -> "LibriVox"
                    "oldtimeradio" in cols -> "Old-time radio (Internet Archive)"
                    else -> "Internet Archive"
                }
                if (seen.add(link)) out.add(Hit(d.optString("title").ifBlank { d.optString("identifier") }, creator, link, source, "link", "https://archive.org/services/img/${d.optString("identifier")}"))
            }
        }

        runCatching {
            val pages = getJson(
                "https://commons.wikimedia.org/w/api.php?action=query&format=json&generator=search&gsrnamespace=6&gsrlimit=8" +
                    "&gsrsearch=${enc("$q filetype:audio")}&prop=imageinfo&iiprop=url%7Cextmetadata"
            ).optJSONObject("query")?.optJSONObject("pages")
            val list = pages?.keys()?.asSequence()?.map { pages.getJSONObject(it) }?.sortedBy { it.optInt("index") }?.toList().orEmpty()
            for (pg in list) {
                val info = pg.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
                val url = info.optString("url")
                if (WebAudio.direct(url) == null || !seen.add(url)) continue
                val meta = info.optJSONObject("extmetadata")
                val license = meta?.optJSONObject("LicenseShortName")?.optString("value").orEmpty()
                val artist = meta?.optJSONObject("Artist")?.optString("value").orEmpty().replace(Regex("<[^>]*>"), "").trim()
                val name = pg.optString("title").removePrefix("File:").substringBeforeLast('.').replace('_', ' ')
                val about = meta?.optJSONObject("ImageDescription")?.optString("value").orEmpty().replace(Regex("<[^>]*>"), "").trim()
                out.add(Hit(name, listOf(artist, license).filter { it.isNotBlank() }.joinToString(" · "), url, "Wikimedia Commons", "link", null, about))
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
                out.add(Hit(o.optString("title"), listOf(o.optString("creator"), license, from).filter { it.isNotBlank() }.joinToString(" · "), url, "Openverse", "link", o.optString("thumbnail").ifBlank { null }, openverseAbout(o)))
            }
        }
        return out
    }

    /** Children's audio only: Internet Archive items (mostly LibriVox) whose subject says children, fairy tales, fables and so on. */
    fun kidsAudio(q: String): List<Hit> {
        val clean = q.replace(Regex("""[\"():\[\]{}^~*?\\/]"""), " ").trim()
        val collections = "collection:librivoxaudio OR collection:audio_bookspoetry OR collection:oldtimeradio OR collection:audio_podcast"
        val kids = "subject:(children OR child OR juvenile OR kids OR \"fairy tales\" OR fables OR nursery OR lullaby OR lullabies OR bedtime)"
        val english = if (java.util.Locale.getDefault().language == "en") " AND language:(English OR eng)" else ""
        val query = "(title:($clean) OR subject:($clean)) AND $kids AND ($collections) AND mediatype:audio AND -subject:(erotica OR adult OR horror)$english"
        val docs = getJson(
            "https://archive.org/advancedsearch.php?q=${enc(query)}&fl%5B%5D=identifier&fl%5B%5D=title&fl%5B%5D=creator&fl%5B%5D=collection" +
                "&rows=14&page=1&output=json&sort%5B%5D=downloads+desc"
        ).optJSONObject("response")?.optJSONArray("docs")
        val out = ArrayList<Hit>()
        for (i in 0 until (docs?.length() ?: 0)) {
            val d = docs!!.getJSONObject(i)
            val id = d.optString("identifier")
            val creator = d.optJSONArray("creator")?.optString(0) ?: d.optString("creator")
            val cols = d.optJSONArray("collection")?.let { arr -> (0 until arr.length()).map { arr.optString(it) } } ?: listOf(d.optString("collection"))
            val source = when {
                "librivoxaudio" in cols -> "LibriVox"
                "oldtimeradio" in cols -> "Old-time radio (Internet Archive)"
                else -> "Internet Archive"
            }
            out.add(Hit(d.optString("title").ifBlank { id }, creator, "https://archive.org/details/$id", source, "link", "https://archive.org/services/img/$id"))
        }
        return out
    }

    /** Podcasts in Apple's Kids & Family category, clean only. */
    fun kidsPodcasts(q: String): List<Hit> {
        val country = java.util.Locale.getDefault().country.ifBlank { "US" }
        val res = getJson("https://itunes.apple.com/search?media=podcast&entity=podcast&limit=50&explicit=No&country=$country&term=${enc(q)}").optJSONArray("results")
        val oldest = System.currentTimeMillis() - 2 * 365L * 24 * 3600 * 1000
        return (0 until (res?.length() ?: 0)).mapNotNull {
            val o = res!!.getJSONObject(it)
            val feed = o.optString("feedUrl")
            val genres = o.optJSONArray("genres")?.let { g -> (0 until g.length()).map { i -> g.optString(i) } }.orEmpty()
            val kids = "Kids & Family" in genres || o.optString("primaryGenreName") == "Kids & Family"
            // Shows that stopped publishing over two years ago, or have almost nothing in them, aren't worth a card
            val last = runCatching { java.time.Instant.parse(o.optString("releaseDate")).toEpochMilli() }.getOrNull()
            val stale = (last != null && last < oldest) || (o.has("trackCount") && o.optInt("trackCount") in 1..2)
            if (feed.isBlank() || !kids || stale || o.optString("contentAdvisoryRating").equals("Explicit", true)) null
            else Hit(
                o.optString("collectionName"),
                listOf(o.optString("artistName"), "${o.optInt("trackCount")} episodes").filter { x -> x.isNotBlank() }.joinToString(" · "),
                feed, "Podcast", "feed", o.optString("artworkUrl600").ifBlank { o.optString("artworkUrl100") }.ifBlank { null }
            )
        }
    }

    /** One well-known kids' podcast by name, or null if it isn't there as a kids' show. */
    fun kidsPodcastNamed(name: String): Hit? {
        val want = name.lowercase().filter { it.isLetterOrDigit() }
        return kidsPodcasts(name).firstOrNull { it.title.lowercase().filter { c -> c.isLetterOrDigit() }.contains(want) }
    }

    private fun openverseAbout(o: JSONObject): String {
        val tags = o.optJSONArray("tags")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("name") } }.orEmpty()
        val genres = o.optJSONArray("genres")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        val secs = o.optInt("duration") / 1000
        return listOfNotNull(
            if (secs > 0) "Length ${secs / 60}:${"%02d".format(secs % 60)}." else null,
            genres.takeIf { it.isNotEmpty() }?.let { "Genre: ${it.joinToString(", ")}." },
            tags.takeIf { it.isNotEmpty() }?.let { "Tags: ${it.take(10).joinToString(", ")}." }
        ).joinToString(" ")
    }

    /** Podcast shows from Apple's open directory. Picking one lists its episodes. */
    fun podcasts(q: String): List<Hit> {
        val res = getJson("https://itunes.apple.com/search?media=podcast&entity=podcast&limit=12&term=${enc(q)}").optJSONArray("results")
        return (0 until (res?.length() ?: 0)).mapNotNull {
            val o = res!!.getJSONObject(it)
            val feed = o.optString("feedUrl")
            if (feed.isBlank()) null
            else Hit(
                o.optString("collectionName"),
                listOf(o.optString("artistName"), "${o.optInt("trackCount")} episodes").filter { s -> s.isNotBlank() }.joinToString(" · "),
                feed, "Podcast", "feed", o.optString("artworkUrl600").ifBlank { o.optString("artworkUrl100") }.ifBlank { null }
            )
        }
    }

    /** BBC Sound Effects archive. Free for personal, educational and research use (RemArc licence). */
    fun bbcEffects(q: String): List<Hit> {
        val body = JSONObject()
            .put("query", q)
            .put(
                "criteria",
                JSONObject().put("query", q).put("from", 0).put("size", 15)
                    .put("tags", JSONObject.NULL).put("categories", JSONObject.NULL).put("durations", JSONObject.NULL)
                    .put("continents", JSONObject.NULL).put("sortBy", JSONObject.NULL).put("source", JSONObject.NULL)
                    .put("recordist", JSONObject.NULL).put("habitat", JSONObject.NULL)
            )
        val req = Request.Builder().url("https://sound-effects-api.bbcrewind.co.uk/api/sfx/search")
            .header("User-Agent", "Spool")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        val json = httpClient.newCall(req).execute().use {
            if (!it.isSuccessful) error("BBC search returned HTTP ${it.code}")
            JSONObject(it.body!!.string())
        }
        val arr = json.optJSONArray("results") ?: json.optJSONArray("hits") ?: return emptyList()
        return (0 until arr.length()).mapNotNull {
            val o = arr.getJSONObject(it)
            val id = o.optString("id").ifBlank { o.optString("_id") }
            if (id.isBlank()) null
            else Hit(
                o.optString("description").ifBlank { id }.take(120),
                "BBC archive · ${o.optInt("duration")} s · personal and educational use only",
                "https://sound-effects-media.bbcrewind.co.uk/mp3/$id.mp3", "BBC Sound Effects"
            )
        }
    }
}

@Composable
internal fun SearchDialog(
    onLink: (String) -> Unit, onItem: (String, WebAudio.Item) -> Unit, onDismiss: () -> Unit,
    onFeed: ((String) -> Unit)? = null, startMode: Int? = null, startQuery: String = ""
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf(startQuery) }
    var mode by remember { mutableStateOf(startMode ?: if (onFeed != null) 2 else 0) } // 0 YouTube, 1 free audio, 2 podcasts, 3 sound effects
    var busy by remember { mutableStateOf(false) }
    var hits by remember { mutableStateOf<List<Search.Hit>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var searched by remember { mutableStateOf(false) }
    var show by remember { mutableStateOf<WebAudio.Item?>(null) } // a podcast's episodes
    val chosen = remember { mutableStateListOf<Int>() }
    var detail by remember { mutableStateOf<Search.Hit?>(null) }
    var kidsOnly by remember { mutableStateOf(ctx.getSharedPreferences("prefs", 0).getBoolean("search_kids", false)) }
    val recents = remember { mutableStateListOf<String>().also { l ->
        ctx.getSharedPreferences("prefs", 0).getString("recent_searches", "")?.split("\n")?.filter { it.isNotBlank() }?.let { l.addAll(it) }
    } }

    detail?.let { h ->
        DetailDialog(
            title = h.title, source = h.source, image = h.image, note = h.subtitle, ref = h.ref, kind = h.kind,
            onLink = { onLink(it); onDismiss() },
            onItem = { name, item -> onItem(name, item); onDismiss() },
            onDismiss = { detail = null }, description = h.description
        )
    }

    fun openFeed(url: String) {
        busy = true
        error = null
        scope.launch {
            try {
                show = withContext(Dispatchers.IO) { WebAudio.feed(url) }
                chosen.clear()
            } catch (e: Exception) {
                error = Friendly.of(e, "Couldn't read that feed")
            }
            busy = false
        }
    }

    fun go() {
        val q = query.trim()
        if (q.isBlank() || busy) return
        if (mode == 2 && q.startsWith("http")) {
            if (onFeed != null) { onFeed(q); onDismiss() } else openFeed(q)
            return
        }
        recents.remove(q)
        recents.add(0, q)
        while (recents.size > 8) recents.removeAt(recents.size - 1)
        ctx.getSharedPreferences("prefs", 0).edit().putString("recent_searches", recents.joinToString("\n")).apply()
        busy = true
        error = null
        scope.launch {
            try {
                hits = withContext(Dispatchers.IO) {
                    when (mode) {
                        0 -> Search.youtube(ctx, q)
                        1 -> if (kidsOnly) Search.kidsAudio(q) else Search.freeAudio(q)
                        2 -> if (kidsOnly) Search.kidsPodcasts(q) else Search.podcasts(q)
                        else -> Search.bbcEffects(q)
                    }
                }
                searched = true
            } catch (e: Exception) {
                error = Friendly.of(e, "Search failed")
            }
            busy = false
        }
    }

    LaunchedEffect(Unit) { if (startQuery.isNotBlank()) go() }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 720.dp).fillMaxWidth(0.95f).fillMaxHeight(0.92f), shape = RoundedCornerShape(16.dp)) {
            val item = show
            if (item != null) {
                // Step 2 for podcasts: choose episodes
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 2)
                    Hint("Podcast · newest first. They're added oldest first, so a series plays in order.")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { chosen.clear(); chosen.addAll(0 until minOf(5, item.files.size)) }) { Text("Latest 5") }
                        OutlinedButton(onClick = { chosen.clear(); chosen.addAll(item.files.indices) }) { Text("All ${item.files.size}") }
                        TextButton(onClick = { chosen.clear() }) { Text("None") }
                    }
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        item.files.forEachIndexed { i, t ->
                            Row(
                                Modifier.fillMaxWidth().clickable { if (i in chosen) chosen.remove(i) else chosen.add(i) },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(checked = i in chosen, onCheckedChange = { if (it) chosen.add(i) else chosen.remove(i) })
                                Text(t.title, maxLines = 2, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                    Button(
                        onClick = {
                            val pick = chosen.sortedDescending().map { item.files[it] } // oldest first
                            onItem(item.title, WebAudio.Item(item.title, pick, item.cover))
                            onDismiss()
                        },
                        enabled = chosen.isNotEmpty(), modifier = Modifier.fillMaxWidth()
                    ) { Text("Add ${chosen.size} episode(s)") }
                    TextButton(onClick = { show = null }, modifier = Modifier.align(Alignment.End)) { Text("Back") }
                }
            } else {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Search", style = MaterialTheme.typography.titleMedium)
                    if (onFeed == null) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("YouTube", "Free audio", "Podcasts", "Sound effects").forEachIndexed { i, label ->
                            FilterChip(
                                selected = mode == i,
                                onClick = { mode = i; hits = emptyList(); searched = false; error = null },
                                label = { Text(label) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = query, onValueChange = { query = it }, singleLine = true,
                        label = {
                            Text(
                                when (mode) {
                                    1 -> "Book, story or show"
                                    2 -> "Podcast name, or paste a feed link"
                                    3 -> "Sound, like rain or a door"
                                    else -> "What to look for"
                                }
                            )
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { go() }),
                        trailingIcon = { TextButton(onClick = { go() }, enabled = !busy) { Text(if (busy) "…" else "Go") } },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (mode == 1 || mode == 2) Row(verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(
                            selected = kidsOnly,
                            onClick = {
                                kidsOnly = !kidsOnly
                                ctx.getSharedPreferences("prefs", 0).edit().putBoolean("search_kids", kidsOnly).apply()
                                hits = emptyList(); searched = false
                            },
                            label = { Text("Kids only") }
                        )
                    }
                    if (!searched && query.isBlank() && recents.isNotEmpty()) {
                        Text("Recent", style = MaterialTheme.typography.labelLarge)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            recents.toList().forEach { r -> AssistChip(onClick = { query = r; go() }, label = { Text(r, maxLines = 1) }) }
                        }
                    }
                    when (mode) {
                        1 -> Hint("LibriVox audiobooks, Internet Archive audio, Wikimedia Commons and Creative Commons music from Openverse.")
                        2 -> Hint("Apple's open podcast directory. Pick a show, then choose its episodes.")
                        3 -> Hint("The BBC archive allows personal, educational and research use only. This search is experimental.")
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    if (searched && hits.isEmpty() && error == null) Hint("Nothing found.")
                    LazyVerticalGrid(
                        GridCells.Adaptive(150.dp), Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        gridItems(hits) { h ->
                            OutlinedCard(
                                Modifier.fillMaxWidth().clickable(enabled = !busy) {
                                    if (onFeed != null && h.kind == "feed") { onFeed(h.ref); onDismiss() } else detail = h
                                }
                            ) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { RemoteImage(h.image, 120.dp) }
                                    Text(h.source, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                                    Text(h.title, maxLines = 3, style = MaterialTheme.typography.titleSmall)
                                    if (h.subtitle.isNotBlank()) Text(
                                        h.subtitle, maxLines = 2, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                    TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Close") }
                }
            }
        }
    }
}
