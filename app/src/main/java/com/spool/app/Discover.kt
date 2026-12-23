package com.spool.app

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One thing on a shelf. kind "feed" is a podcast feed, anything else is a link Spool already understands. */
class DiscoverEntry(
    val title: String, val note: String, val ref: String, val source: String,
    val kind: String = "link", val image: String? = null, val description: String = ""
)

class Shelf(val title: String, val entries: List<DiscoverEntry>)

internal fun DiscoverEntry.toJson(): org.json.JSONObject = org.json.JSONObject()
    .put("title", title).put("note", note).put("ref", ref).put("source", source)
    .put("kind", kind).put("image", image ?: "").put("description", description)

internal fun entryFrom(o: org.json.JSONObject) = DiscoverEntry(
    o.optString("title"), o.optString("note"), o.optString("ref"), o.optString("source"),
    o.optString("kind", "link"), o.optString("image").ifBlank { null }, o.optString("description")
)

/** Things the person hearted, kept on the phone. */
object Saved {
    val items = mutableStateListOf<DiscoverEntry>()
    private var loaded = false

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        runCatching {
            val arr = org.json.JSONArray(ctx.getSharedPreferences("prefs", 0).getString("saved_discover", "[]"))
            for (i in 0 until arr.length()) items.add(entryFrom(arr.getJSONObject(i)))
        }
    }

    fun has(ref: String) = items.any { it.ref == ref }

    fun toggle(ctx: Context, e: DiscoverEntry) {
        val i = items.indexOfFirst { it.ref == e.ref }
        if (i >= 0) items.removeAt(i) else items.add(0, e)
        val arr = org.json.JSONArray()
        items.forEach { arr.put(it.toJson()) }
        ctx.getSharedPreferences("prefs", 0).edit().putString("saved_discover", arr.toString()).apply()
    }
}

/**
 * Discover: shelves of whole playlists (audiobooks, old radio, podcasts) built live from free sources:
 * LibriVox, the Internet Archive and Apple's podcast directory. Each card has cover art.
 */
/** "Learn about..." topics: kids-only stories and podcasts for one subject, found on demand. */
object Learn {
    /** label, audiobook search, podcast search */
    val topics = listOf(
        Triple("🦖 Dinosaurs", "dinosaurs", "dinosaurs for kids"), Triple("🚀 Space", "space", "space for kids"),
        Triple("🐾 Animals", "animals", "animals for kids"), Triple("🌊 Ocean", "ocean", "ocean for kids"),
        Triple("🌳 Nature", "nature", "nature for kids"), Triple("🔬 Science", "science", "science for kids"),
        Triple("🏛 History", "history", "history for kids"), Triple("🔢 Maths", "math", "math for kids"),
        Triple("🌍 Countries", "geography", "geography for kids"), Triple("🗣 Languages", "languages", "learn languages for kids"),
        Triple("🫀 Body", "human body", "human body for kids"), Triple("⛅ Weather", "weather", "weather for kids"),
        Triple("🤖 Robots", "robots", "robots for kids"), Triple("🎵 Music", "music", "music for kids")
    )
    /** Moods and lengths. Feeds don't say how long an episode is, so these are searches, not exact filters. */
    val moods = listOf(
        Triple("😴 Relaxing", "lullaby", "calm bedtime stories for kids"),
        Triple("⏱ Short stories", "short stories", "short stories for kids"),
        Triple("📖 Long stories", "chapter book", "long story series for kids")
    )
    var topic by mutableStateOf<String?>(null)
    var title by mutableStateOf("")
    val shelves = mutableStateListOf<Shelf>()
    var loading by mutableStateOf(false)
    private val cache = HashMap<String, List<Shelf>>()

    fun close() { topic = null; shelves.clear(); loading = false }

    suspend fun open(term: String, label: String, podTerm: String = "$term for kids") {
        val t = term.trim()
        if (t.isEmpty()) return
        topic = t; title = label; shelves.clear()
        cache[t]?.let { shelves.addAll(it); loading = false; return }
        loading = true
        val out = withContext(Dispatchers.IO) {
            coroutineScope {
                val a = async { runCatching { Search.kidsAudio(t) }.getOrDefault(emptyList()) }
                val p = async { runCatching { Search.kidsPodcasts(podTerm) }.getOrDefault(emptyList()) }
                fun List<Search.Hit>.entries() = take(12).map { DiscoverEntry(it.title, it.subtitle, it.ref, it.source, it.kind, it.image, it.description) }
                listOf(Shelf("Stories and audiobooks", a.await().entries()), Shelf("Podcasts", p.await().entries())).filter { it.entries.isNotEmpty() }
            }
        }
        if (topic != t) return // the person picked something else meanwhile
        if (out.isNotEmpty()) cache[t] = out
        shelves.addAll(out)
        loading = false
    }
}

object Discover {
    /** title, search text, 0 free audio / 1 podcasts */
    private val BUILT_IN = listOf(
        Triple("Bedtime stories", "bedtime", 0),
        Triple("Fairy tales", "fairy tales", 0),
        Triple("Aesop's fables", "fables", 0),
        Triple("Children's classics", "wind in the willows", 0),
        Triple("Nursery rhymes and songs", "nursery rhymes", 0),
        Triple("Lullabies", "lullaby", 0),
        Triple("Story podcasts", "stories for kids", 1),
        Triple("Learning podcasts", "science for kids", 1)
    )

    val shelves = mutableStateListOf<Shelf>()
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    private var loaded = false

    /** Loads once per app run unless forced. Built-in shelves run in parallel. */
    suspend fun load(ctx: Context, force: Boolean = false) {
        if (loaded && !force) return
        loaded = true
        loading = true
        error = null
        val cache = java.io.File(ctx.filesDir, "discover-cache.json")
        if (shelves.isEmpty() && cache.isFile) runCatching {
            // Show the last shelves straight away while fresh ones load
            val arr = org.json.JSONArray(cache.readText())
            val old = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val es = o.getJSONArray("entries")
                Shelf(o.getString("title"), (0 until es.length()).map { j -> entryFrom(es.getJSONObject(j)) })
            }
            shelves.addAll(old)
        }
        withContext(Dispatchers.IO) {
            val results = coroutineScope {
                BUILT_IN.map { (title, q, mode) ->
                    async {
                        // Kids only, and whole playlists: audiobooks and shows with many parts, never a single clip
                        val hits = runCatching {
                            if (mode == 1) Search.kidsPodcasts(q) else Search.kidsAudio(q)
                        }.getOrDefault(emptyList())
                        Shelf(title, hits.take(12).map { DiscoverEntry(it.title, it.subtitle, it.ref, it.source, it.kind, it.image, it.description) })
                    }
                }.map { it.await() }
            }
            withContext(Dispatchers.Main) {
                val fresh = results.filter { it.entries.isNotEmpty() }
                if (fresh.isNotEmpty()) {
                    shelves.clear()
                    shelves.addAll(fresh)
                    runCatching {
                        val arr = org.json.JSONArray()
                        fresh.forEach { sh ->
                            arr.put(org.json.JSONObject().put("title", sh.title).put("entries", org.json.JSONArray().also { a -> sh.entries.forEach { en -> a.put(en.toJson()) } }))
                        }
                        cache.writeText(arr.toString())
                    }
                } else if (shelves.isEmpty()) error = "Couldn't load anything. Check your connection and tap Refresh."
            }
        }
        loading = false
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun DiscoverScreen(goToSpool: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var showSearch by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<DiscoverEntry?>(null) }
    LaunchedEffect(Unit) { Saved.load(ctx); Discover.load(ctx) }

    if (showSearch) SearchDialog(
        onLink = { SpoolState.link = it; SpoolState.fileUri = null; goToSpool() },
        onItem = { name, item ->
            val key = "🎙 $name"
            SpoolState.webPicks[key] = item
            SpoolState.link = key
            SpoolState.fileUri = null
            goToSpool()
        },
        onDismiss = { showSearch = false }
    )
    val twoPane = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 700
    @Composable
    fun detail(e: DiscoverEntry, embedded: Boolean) = DetailDialog(
        title = e.title, source = e.source, image = e.image, note = e.note, ref = e.ref, kind = e.kind,
        onLink = { SpoolState.link = it; SpoolState.fileUri = null; picked = null; goToSpool() },
        onItem = { name, item ->
            val key = "🎙 $name"
            SpoolState.webPicks[key] = item
            SpoolState.link = key
            SpoolState.fileUri = null
            picked = null
            goToSpool()
        },
        onDismiss = { picked = null }, description = e.description, embedded = embedded
    )
    if (!twoPane) picked?.let { e -> detail(e, false) }

    fun quick(e: DiscoverEntry) {
        SpoolState.queue.add(e.ref)
        if (e.image != null && !Regex("youtube\\.com|youtu\\.be").containsMatchIn(e.ref)) SpoolState.coverHints[e.ref] = e.image
        Snack.scope.launch {
            val r = Snack.host.showSnackbar("Added to your Spool queue", actionLabel = "Open Spool", duration = SnackbarDuration.Short)
            if (r == SnackbarResult.ActionPerformed) goToSpool()
        }
    }
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(
        isRefreshing = Discover.loading, onRefresh = { scope.launch { Discover.load(ctx, force = true) } }, modifier = Modifier.weight(1f)
    ) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        OutlinedCard(Modifier.fillMaxWidth().clickable { showSearch = true }) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Search", style = MaterialTheme.typography.titleMedium)
                    Hint("Anything: YouTube, free audio, podcasts and sound effects")
                }
            }
        }
        GettingStarted()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Learn", style = MaterialTheme.typography.titleMedium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(Learn.topics + Learn.moods) { (label, term, pod) ->
                    FilterChip(
                        selected = Learn.topic == term,
                        onClick = { if (Learn.topic == term) Learn.close() else Snack.scope.launch { Learn.open(term, label.substringAfter(' '), pod) } },
                        label = { Text(label) }
                    )
                }
            }
            var q by remember { mutableStateOf("") }
            val focus = LocalFocusManager.current
            OutlinedTextField(
                value = q, onValueChange = { q = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Learn about anything, like volcanoes") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); val t = q; Snack.scope.launch { Learn.open(t, t.trim().replaceFirstChar { it.uppercase() }) } })
            )
            if (Learn.topic != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (Learn.title in listOf("Relaxing", "Short stories", "Long stories")) Learn.title else "About ${Learn.title.lowercase()}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = { Learn.close() }) { Text("Close") }
                }
                if (Learn.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                Learn.shelves.forEach { ShelfRow(it, { e -> quick(e) }) { e -> picked = e } }
                if (!Learn.loading && Learn.shelves.isEmpty()) Hint("Nothing for children on that yet. Try a simpler word, like \"frogs\" or \"planets\".")
            } else Hint("Pick a topic, or type your own. Only children's audio shows up.")
        }
        if (Discover.loading && Discover.shelves.isNotEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (Discover.loading && Discover.shelves.isEmpty()) repeat(3) { SkeletonShelf() }
        Discover.error?.let {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(it, Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { scope.launch { Discover.load(ctx, force = true) } }) { Text("Retry") }
            }
        }

        if (Saved.items.isNotEmpty()) ShelfRow(Shelf("Saved", Saved.items.toList()), { quick(it) }) { e -> picked = e }
        else if (!Discover.loading) Hint("Tap ♡ on any card to keep it here for later.")
        Discover.shelves.forEach { ShelfRow(it, { e -> quick(e) }) { e -> picked = e } }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { scope.launch { Discover.load(ctx, force = true) } },
                enabled = !Discover.loading
            ) { Text(if (Discover.loading) "Loading…" else "Refresh") }
        }
        Hint("Shelves only list children's audio from LibriVox, the Internet Archive and Apple's Kids & Family podcasts. Each card becomes a whole playlist. Check the licence on anything you put on a card.")
        Spacer(Modifier.height(8.dp))
    }
    }
    if (twoPane) Box(Modifier.weight(1.1f).fillMaxHeight()) {
        val e = picked
        if (e == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Hint("Tap a card to see its description and tracks.")
        } else androidx.compose.runtime.key(e.ref) { detail(e, true) }
    }
    }
}

@Composable
private fun SkeletonShelf() {
    val grey = MaterialTheme.colorScheme.surfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.width(140.dp).height(18.dp).background(grey, RoundedCornerShape(6.dp)))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(3) {
                Column(Modifier.width(164.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(140.dp).background(grey, RoundedCornerShape(8.dp)))
                    Box(Modifier.fillMaxWidth(0.9f).height(12.dp).background(grey, RoundedCornerShape(4.dp)))
                    Box(Modifier.fillMaxWidth(0.6f).height(12.dp).background(grey, RoundedCornerShape(4.dp)))
                }
            }
        }
    }
}

@Composable
private fun ShelfRow(shelf: Shelf, onQuick: (DiscoverEntry) -> Unit, onPick: (DiscoverEntry) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(shelf.title, style = MaterialTheme.typography.titleMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(shelf.entries) { e ->
                OutlinedCard(Modifier.width(164.dp).clickable { onPick(e) }) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { RemoteImage(e.image, 140.dp) }
                        Text(e.source, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                        Text(e.title, style = MaterialTheme.typography.titleSmall, maxLines = 3)
                        if (e.note.isNotBlank()) Text(
                            e.note, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2
                        )
                        if (e.kind != "feed") TextButton(
                            onClick = { onQuick(e) },
                            modifier = Modifier.align(Alignment.End).semantics { contentDescription = "Add ${e.title} to the Spool queue" }
                        ) { Text("+ Queue") }
                    }
                }
            }
        }
    }
}


/** What a card is: a description, the tracks if it's a playlist, and a button to send it to Spool. */
@Composable
internal fun DetailDialog(
    title: String, source: String, image: String?, note: String, ref: String, kind: String,
    onLink: (String) -> Unit, onItem: (String, WebAudio.Item) -> Unit, onDismiss: () -> Unit,
    description: String = "", embedded: Boolean = false
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var extra by remember { mutableStateOf(description) }
    var item by remember { mutableStateOf<WebAudio.Item?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    val chosen = remember { mutableStateListOf<Int>() }
    val isFeed = kind == "feed"
    val player = remember { TrackPlayer.get(ctx) }
    Saved.load(ctx)
    LaunchedEffect(ref) {
        loading = true
        error = null
        try {
            val id = WebAudio.archiveId(ref)
            item = withContext(Dispatchers.IO) {
                when {
                    isFeed -> WebAudio.feed(ref)
                    id != null -> WebAudio.archiveItem(id)
                    else -> null
                }
            }
            // Single items (YouTube, one file): look for a description of their own
            if (id == null && !isFeed && extra.isBlank() && Regex("youtube\\.com|youtu\\.be").containsMatchIn(ref)) {
                extra = withContext(Dispatchers.IO) { runCatching { AudioSource.describe(ctx, ref) }.getOrDefault("") }
            }
            if (isFeed) item?.let { chosen.clear(); chosen.addAll(0 until minOf(5, it.files.size)) }
        } catch (e: Exception) {
            error = Friendly.of(e, "Couldn't load the details")
        }
        loading = false
    }
    fun len(s: Int) = if (s <= 0) "" else if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)

    DetailHost(embedded, onDismiss) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    RemoteImage(image, 96.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(source, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 4)
                        if (note.isNotBlank()) Hint(note)
                        TextButton(onClick = {
                            Saved.toggle(ctx, DiscoverEntry(title, note, ref, source, kind, image, item?.description?.ifBlank { null } ?: extra))
                        }) { Text(if (Saved.has(ref)) "♥ Saved" else "♡ Save for later") }
                    }
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    val cur = item
                    if (cur != null) {
                        if (cur.description.isNotBlank()) Text(cur.description.take(1200), style = MaterialTheme.typography.bodyMedium)
                        val total = cur.files.sumOf { f -> f.seconds }
                        Text(
                            (if (isFeed) "Episodes (newest first)" else "${cur.files.size} track" + (if (cur.files.size == 1) "" else "s")) +
                                (if (total > 0) " · ${len(total)}" else ""),
                            style = MaterialTheme.typography.titleSmall
                        )
                        if (isFeed) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { chosen.clear(); chosen.addAll(0 until minOf(5, cur.files.size)) }) { Text("Latest 5") }
                            OutlinedButton(onClick = { chosen.clear(); chosen.addAll(cur.files.indices) }) { Text("All ${cur.files.size}") }
                            TextButton(onClick = { chosen.clear() }) { Text("None") }
                        }
                        cur.files.forEachIndexed { i, t ->
                            Row(
                                Modifier.fillMaxWidth().then(if (isFeed) Modifier.clickable { if (i in chosen) chosen.remove(i) else chosen.add(i) } else Modifier),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (isFeed) Checkbox(checked = i in chosen, onCheckedChange = { c -> if (c) chosen.add(i) else chosen.remove(i) })
                                else Text("${i + 1}.", Modifier.width(32.dp), style = MaterialTheme.typography.bodySmall)
                                Text(t.title, Modifier.weight(1f), maxLines = 2, style = MaterialTheme.typography.bodyMedium)
                                if (!isFeed && t.seconds > 0) Text(len(t.seconds), style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { player.toggleUrl(t.url, t.url, t.title) }, modifier = Modifier.semantics { contentDescription = "Play or stop preview" }) { Text(if (player.playingKey == t.url) "■" else "▶") }
                            }
                        }
                    }
                    val directUrl = WebAudio.direct(ref)
                    if (cur == null && directUrl != null && !loading) OutlinedButton(onClick = { player.toggleUrl(directUrl, directUrl, title) }) {
                        Text(if (player.playingKey == directUrl) "■ Stop preview" else "▶ Preview")
                    }
                    if ((cur == null || cur.description.isBlank()) && !loading) {
                        val text = extra.ifBlank { "" }
                        if (text.isNotBlank()) Text(text.take(1200), style = MaterialTheme.typography.bodyMedium)
                        else Text(
                            listOf(title, note, "From $source.").filter { it.isNotBlank() }.joinToString("\n") +
                                if (cur == null) "\n\nA single item, so there is no track list. It has no description from its source." else "",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                Hint("Check the licence before putting it on a card.")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    val loaded = item
                    Button(
                        enabled = !loading && (!isFeed || chosen.isNotEmpty()),
                        onClick = {
                            if (isFeed && loaded != null) {
                                val pick = chosen.sortedDescending().map { loaded.files[it] } // oldest first
                                if (image != null) SpoolState.coverHints["🎙 ${loaded.title}"] = image
                                onItem(loaded.title, WebAudio.Item(loaded.title, pick, image ?: loaded.cover))
                            } else {
                                if (image != null && !Regex("youtube\\.com|youtu\\.be").containsMatchIn(ref)) SpoolState.coverHints[ref] = image
                                onLink(ref)
                            }
                        }
                    ) { Text(if (isFeed) "Add ${chosen.size} episode(s) to Spool" else "Add to Spool") }
                }
            }
    }
}

/** A pop-up on a phone, or a plain panel when there is room beside the shelves. */
@Composable
private fun DetailHost(embedded: Boolean, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    if (embedded) Surface(Modifier.fillMaxSize(), shape = MaterialTheme.shapes.large, tonalElevation = 2.dp) { content() }
    else androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            Modifier.widthIn(max = 640.dp).fillMaxWidth(0.95f).fillMaxHeight(0.9f),
            shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp
        ) { content() }
    }
}

/** A small checklist for new users. It disappears once everything is ticked, or when dismissed. */
@Composable
private fun GettingStarted() {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("tips", 0) }
    var hidden by remember { mutableStateOf(prefs.getBoolean("checklist_hidden", false)) }
    if (hidden) return
    val connected = Yoto.isLoggedIn(ctx)
    val spooled = History.all(ctx).any { it.ok }
    val labelled = ctx.getSharedPreferences("prefs", 0).getBoolean("label_made", false)
    if (connected && spooled && labelled) return
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Getting started", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                TextButton(onClick = { prefs.edit().putBoolean("checklist_hidden", true).apply(); hidden = true }) { Text("Hide") }
            }
            listOf(
                connected to "Connect your Yoto account (Settings)",
                spooled to "Spool your first playlist",
                labelled to "Make a label for a card (Library, open a playlist)"
            ).forEach { (done, text) ->
                Text((if (done) "✓  " else "○  ") + text, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
