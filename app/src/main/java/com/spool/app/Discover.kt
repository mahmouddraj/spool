package com.spool.app

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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

class Shelf(val title: String, val entries: List<DiscoverEntry>, val tag: String = "")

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
    /** title, search text, 0 free audio / 1 podcasts, filter tag */
    private class Spec(val title: String, val q: String, val mode: Int, val tag: String)
    private val BUILT_IN = listOf(
        Spec("Bedtime stories", "bedtime", 0, "Calm"),
        Spec("Fairy tales", "fairy tales", 0, "Stories"),
        Spec("Aesop's fables", "fables", 0, "Stories"),
        Spec("Children's classics", "wind in the willows", 0, "Stories"),
        Spec("Nursery rhymes and songs", "nursery rhymes", 0, "Music"),
        Spec("Lullabies", "lullaby", 0, "Calm"),
        Spec("Story podcasts", "stories for kids", 1, "Stories"),
        Spec("Calm podcasts", "calm bedtime stories for kids", 1, "Calm"),
        Spec("Music podcasts", "kids music songs", 1, "Music"),
        Spec("Learning podcasts", "science for kids", 1, "Learn")
    )

    /** Well-known kids' shows, looked up by name each time so their links stay current. A show that can't be found is skipped. */
    private class Pick(val title: String, val tag: String, val names: List<String>)
    private val PICKS = listOf(
        Pick("Top picks: science and curiosity", "Learn", listOf("Wow in the World", "Brains On", "But Why", "Tumble Science Podcast", "Smash Boom Best", "Greeking Out", "Fun Kids Science Weekly")),
        Pick("Top picks: stories", "Stories", listOf("Circle Round", "Story Pirates", "Stories Podcast", "Storynory", "Little Stories for Tiny People", "Six Minutes")),
        Pick("Top picks: history and big questions", "Learn", listOf("The Past and the Curious", "Forever Ago", "Short and Curly", "Who Was"))
    )

    /** Shelves for the time of year. */
    private fun seasonal(): List<Spec> = when (java.util.Calendar.getInstance().get(java.util.Calendar.MONTH)) {
        11 -> listOf(
            Spec("Christmas stories", "christmas", 0, "Stories"),
            Spec("Christmas podcasts", "christmas stories for kids", 1, "Stories"),
            Spec("Road trip listening", "road trip stories for kids", 1, "Stories")
        )
        0 -> listOf(Spec("Road trip listening", "road trip stories for kids", 1, "Stories"))
        else -> emptyList()
    }

    val FILTERS = listOf("All", "Stories", "Learn", "Calm", "Music")
    var filter by mutableStateOf("All")

    val shelves = mutableStateListOf<Shelf>()
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    private var loaded = false

    private fun Search.Hit.toEntry() = DiscoverEntry(title, subtitle, ref, source, kind, image, description)

    private fun saveCache(cache: java.io.File) = runCatching {
        val arr = org.json.JSONArray()
        shelves.toList().forEach { sh ->
            arr.put(org.json.JSONObject().put("title", sh.title).put("tag", sh.tag).put("entries", org.json.JSONArray().also { a -> sh.entries.forEach { en -> a.put(en.toJson()) } }))
        }
        cache.writeText(arr.toString())
    }

    /** Loads once per app run unless forced. Shelves from the last six hours are reused without asking the internet again. */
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
                Shelf(o.getString("title"), (0 until es.length()).map { j -> entryFrom(es.getJSONObject(j)) }, o.optString("tag"))
            }
            shelves.addAll(old)
        }
        if (!force && shelves.isNotEmpty() && cache.isFile && System.currentTimeMillis() - cache.lastModified() < 6 * 3600_000L) {
            loading = false
            return
        }
        val specs = seasonal() + BUILT_IN
        val fresh = withContext(Dispatchers.IO) {
            coroutineScope {
                specs.map { sp ->
                    async {
                        // Kids only, and whole playlists: audiobooks and shows with many parts, never a single clip
                        val hits = runCatching { if (sp.mode == 1) Search.kidsPodcasts(sp.q) else Search.kidsAudio(sp.q) }.getOrDefault(emptyList())
                        Shelf(sp.title, hits.take(12).map { it.toEntry() }, sp.tag)
                    }
                }.map { it.await() }
            }.filter { it.entries.isNotEmpty() }
        }
        if (fresh.isNotEmpty()) {
            shelves.clear()
            shelves.addAll(fresh)
            saveCache(cache)
        } else if (shelves.isEmpty()) error = "Couldn't load anything. Check your connection and tap Refresh."
        loading = false

        // Top picks arrive a little later, one show at a time, so Apple's search limit isn't hit
        val seasonCount = shelves.count { sh -> seasonal().any { it.title == sh.title } }
        var at = seasonCount
        for (pick in PICKS) {
            val entries = ArrayList<DiscoverEntry>()
            for (name in pick.names) {
                val hit = withContext(Dispatchers.IO) { runCatching { Search.kidsPodcastNamed(name) }.getOrNull() }
                if (hit != null) entries.add(hit.toEntry())
                kotlinx.coroutines.delay(1200)
            }
            if (entries.isNotEmpty()) {
                shelves.removeAll { it.title == pick.title }
                shelves.add(minOf(at, shelves.size), Shelf(pick.title, entries, pick.tag))
                at++
            }
        }
        // A show should only appear once
        val seen = HashSet<String>()
        val deduped = shelves.toList().map { sh -> Shelf(sh.title, sh.entries.filter { seen.add(it.ref) }, sh.tag) }.filter { it.entries.isNotEmpty() }
        shelves.clear()
        shelves.addAll(deduped)
        saveCache(cache)
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun DiscoverScreen(goToSpool: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var showSearch by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<DiscoverEntry?>(null) }
    LaunchedEffect(Unit) { Saved.load(ctx); Snack.scope.launch { Discover.load(ctx) } }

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
    var sources by remember { mutableStateOf(false) }
    var seeAll by remember { mutableStateOf<Shelf?>(null) }
    var customTopic by remember { mutableStateOf(false) }
    seeAll?.let { sh -> SeeAll(sh, onBack = { seeAll = null }, onQuick = { quick(it) }, onPick = { e -> seeAll = null; picked = e }) }
    if (sources) SourcesDialog { sources = false }
    if (customTopic) TopicDialog(
        onGo = { t -> customTopic = false; Snack.scope.launch { Learn.open(t, t.replaceFirstChar { it.uppercase() }) } },
        onDismiss = { customTopic = false }
    )

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
    Column(Modifier.weight(1f).fillMaxHeight()) {
        // Pinned header: search and filters stay put while the shelves scroll
        Surface(
            shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(28.dp)).clickable { showSearch = true }
        ) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Default.Search, contentDescription = "Search")
                Text("Search stories, podcasts and sounds", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(onClick = { sources = true }) { Icon(Icons.Default.Info, contentDescription = "Where does this come from?") }
            }
        }
        LazyRow(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(Discover.FILTERS) { f ->
                FilterChip(selected = Discover.filter == f, onClick = { Discover.filter = f }, label = { Text(f) })
            }
        }
        androidx.compose.material3.pulltorefresh.PullToRefreshBox(
            isRefreshing = Discover.loading, onRefresh = { Snack.scope.launch { Discover.load(ctx, force = true) } }, modifier = Modifier.weight(1f)
        ) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(22.dp)) {
            GettingStarted()
            if (Discover.loading && Discover.shelves.isEmpty()) repeat(3) { SkeletonShelf() }
            Discover.error?.let {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(it, Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { Snack.scope.launch { Discover.load(ctx, force = true) } }) { Text("Retry") }
                }
            }

            if (Discover.filter == "All" || Discover.filter == "Learn") Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Learn something new", style = MaterialTheme.typography.titleMedium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(Learn.topics + Learn.moods) { (label, term, pod) ->
                        val on = Learn.topic == term
                        TopicTile(label.substringBefore(' '), label.substringAfter(' '), on) {
                            if (on) Learn.close() else Snack.scope.launch { Learn.open(term, label.substringAfter(' '), pod) }
                        }
                    }
                    item { TopicTile("✏️", "Your topic", false) { customTopic = true } }
                }
                if (Learn.topic != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (Learn.title in listOf("Relaxing", "Short stories", "Long stories")) Learn.title else "About ${Learn.title.lowercase()}",
                            Modifier.weight(1f), style = MaterialTheme.typography.titleSmall
                        )
                        TextButton(onClick = { Learn.close() }) { Text("Close") }
                    }
                    if (Learn.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    Learn.shelves.forEach { ShelfRow(it, { e -> quick(e) }, { e -> picked = e }) { sh -> seeAll = sh } }
                    if (!Learn.loading && Learn.shelves.isEmpty()) Hint("Nothing for children on that yet. Try a simpler word, like \"frogs\" or \"planets\".")
                }
            }

            if (Saved.items.isNotEmpty()) ShelfRow(Shelf("Saved", Saved.items.toList()), { quick(it) }, { e -> picked = e }) { sh -> seeAll = sh }
            else if (!Discover.loading && Discover.filter == "All") Hint("Tap ♡ on any card to keep it here for later.")
            Discover.shelves.filter { Discover.filter == "All" || it.tag == Discover.filter }.forEach { ShelfRow(it, { e -> quick(e) }, { e -> picked = e }) { sh -> seeAll = sh } }
            if (!Discover.loading && Discover.shelves.none { Discover.filter == "All" || it.tag == Discover.filter }) Hint("Nothing here yet. Pull down to refresh.")
            Spacer(Modifier.height(8.dp))
        }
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
private fun TopicTile(emoji: String, name: String, on: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.width(96.dp).height(84.dp).clip(RoundedCornerShape(18.dp)).clickable(onClick = onClick)
    ) {
        Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(emoji, fontSize = 28.sp)
            Text(name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun TopicDialog(onGo: (String) -> Unit, onDismiss: () -> Unit) {
    var t by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Learn about…") },
        text = {
            OutlinedTextField(
                value = t, onValueChange = { t = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("volcanoes, trains, bees…") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { if (t.isNotBlank()) onGo(t.trim()) })
            )
        },
        confirmButton = { TextButton(enabled = t.isNotBlank(), onClick = { onGo(t.trim()) }) { Text("Search") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun SourcesDialog(onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
        title = { Text("Sources") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("LibriVox, through the Internet Archive: free audiobooks read by volunteers. Mostly public domain, so the safest choice for cards.", style = MaterialTheme.typography.bodyMedium)
                Text("Internet Archive: old-time radio and recordings. Licences vary, so check each one.", style = MaterialTheme.typography.bodyMedium)
                Text("Apple Podcasts directory: only the Kids & Family category, clean shows that have published in the last two years. Episodes come from each show's own feed.", style = MaterialTheme.typography.bodyMedium)
                Text("Top picks: well-known kids' shows, looked up by name each time so the links stay current.", style = MaterialTheme.typography.bodyMedium)
                Text("Anything you put on a card should be free to copy, or yours. Yoto asks people not to put material they don't have the right to use on cards.", style = MaterialTheme.typography.bodyMedium)
            }
        }
    )
}

@Composable
private fun SkeletonShelf() {
    val grey = MaterialTheme.colorScheme.surfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.width(140.dp).height(18.dp).background(grey, RoundedCornerShape(6.dp)))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            repeat(3) {
                Column(Modifier.width(150.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(150.dp).background(grey, RoundedCornerShape(16.dp)))
                    Box(Modifier.fillMaxWidth(0.9f).height(12.dp).background(grey, RoundedCornerShape(4.dp)))
                    Box(Modifier.fillMaxWidth(0.6f).height(12.dp).background(grey, RoundedCornerShape(4.dp)))
                }
            }
        }
    }
}

@Composable
private fun ShelfRow(shelf: Shelf, onQuick: (DiscoverEntry) -> Unit, onPick: (DiscoverEntry) -> Unit, onSeeAll: (Shelf) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(shelf.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (shelf.entries.size > 3) TextButton(onClick = { onSeeAll(shelf) }) { Text("See all") }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(shelf.entries) { e -> EntryCard(e, 150.dp, onQuick, onPick) }
        }
    }
}

/** A cover with a heart (keep for later) and, for playlists, a + (add to the queue). */
@Composable
private fun EntryCard(e: DiscoverEntry, size: Dp, onQuick: (DiscoverEntry) -> Unit, onPick: (DiscoverEntry) -> Unit) {
    val ctx = LocalContext.current
    val saved = Saved.has(e.ref)
    Column(Modifier.width(size).clickable { onPick(e) }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(size).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
            RemoteImage(e.image, size)
            Box(
                Modifier.align(Alignment.TopEnd).padding(6.dp).size(34.dp).clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.4f)).clickable { Saved.toggle(ctx, e) },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (saved) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    contentDescription = if (saved) "Remove ${e.title} from Saved" else "Save ${e.title}",
                    tint = if (saved) Color(0xFFFF7A90) else Color.White, modifier = Modifier.size(20.dp)
                )
            }
            if (e.kind != "feed") FilledTonalIconButton(
                onClick = { onQuick(e) },
                modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).size(36.dp)
            ) { Icon(Icons.Default.Add, contentDescription = "Add ${e.title} to the Spool queue") }
        }
        Text(e.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(
            listOf(e.source, e.note).filter { it.isNotBlank() }.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
    }
}

/** Every card on a shelf, as a grid. */
@Composable
private fun SeeAll(shelf: Shelf, onBack: () -> Unit, onQuick: (DiscoverEntry) -> Unit, onPick: (DiscoverEntry) -> Unit) {
    Dialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, contentDescription = "Back") }
                    Text(shelf.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                }
                LazyVerticalGrid(
                    GridCells.Adaptive(150.dp), contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    gridItems(shelf.entries) { e -> EntryCard(e, 150.dp, onQuick, onPick) }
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
