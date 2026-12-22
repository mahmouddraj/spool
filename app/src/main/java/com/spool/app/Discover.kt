package com.spool.app

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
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

/**
 * Discover: shelves of whole playlists (audiobooks, old radio, podcasts) built live from free sources:
 * LibriVox, the Internet Archive and Apple's podcast directory. Each card has cover art.
 */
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
                shelves.clear()
                shelves.addAll(results.filter { it.entries.isNotEmpty() })
                if (shelves.isEmpty()) error = "Couldn't load anything. Check your connection and pull Refresh."
            }
        }
        loading = false
    }
}

@Composable
internal fun DiscoverScreen(goToSpool: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var showSearch by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<DiscoverEntry?>(null) }
    LaunchedEffect(Unit) { Discover.load(ctx) }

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
    picked?.let { e ->
        DetailDialog(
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
            onDismiss = { picked = null }, description = e.description
        )
    }

    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        OutlinedCard(Modifier.fillMaxWidth().clickable { showSearch = true }) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Search", style = MaterialTheme.typography.titleMedium)
                    Hint("Anything: YouTube, free audio, podcasts and sound effects")
                }
            }
        }
        if (Discover.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        Discover.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

        Discover.shelves.forEach { ShelfRow(it) { e -> picked = e } }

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

@Composable
private fun ShelfRow(shelf: Shelf, onPick: (DiscoverEntry) -> Unit) {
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
    description: String = ""
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var extra by remember { mutableStateOf(description) }
    var item by remember { mutableStateOf<WebAudio.Item?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    val chosen = remember { mutableStateListOf<Int>() }
    val isFeed = kind == "feed"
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
            error = e.message ?: "Couldn't load the details"
        }
        loading = false
    }
    fun len(s: Int) = if (s <= 0) "" else if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)

    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            Modifier.widthIn(max = 640.dp).fillMaxWidth(0.95f).fillMaxHeight(0.9f),
            shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    RemoteImage(image, 96.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(source, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 4)
                        if (note.isNotBlank()) Hint(note)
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
                            }
                        }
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
                                onItem(loaded.title, WebAudio.Item(loaded.title, pick, loaded.cover))
                            } else onLink(ref)
                        }
                    ) { Text(if (isFeed) "Add ${chosen.size} episode(s) to Spool" else "Add to Spool") }
                }
            }
        }
    }
}
