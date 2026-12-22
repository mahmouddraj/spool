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
    val kind: String = "link", val image: String? = null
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
                        Shelf(title, hits.take(12).map { DiscoverEntry(it.title, it.subtitle, it.ref, it.source, it.kind, it.image) })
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
    var feedStart by remember { mutableStateOf<String?>(null) }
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
    feedStart?.let { feed ->
        SearchDialog(
            onLink = { SpoolState.link = it; SpoolState.fileUri = null; goToSpool() },
            onItem = { name, item ->
                val key = "🎙 $name"
                SpoolState.webPicks[key] = item
                SpoolState.link = key
                SpoolState.fileUri = null
                goToSpool()
            },
            onDismiss = { feedStart = null },
            startMode = 2, startQuery = feed
        )
    }
    picked?.let { e ->
        AlertDialog(
            onDismissRequest = { picked = null },
            title = { Text(e.title, maxLines = 3) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(e.source, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    if (e.note.isNotBlank()) Text(e.note)
                    Hint("Check the licence before putting it on a card. Spool only lists free sources, but it can't check each item.")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    picked = null
                    if (e.kind == "feed") feedStart = e.ref
                    else {
                        SpoolState.link = e.ref
                        SpoolState.fileUri = null
                        goToSpool()
                    }
                }) { Text(if (e.kind == "feed") "Pick episodes" else "Make a playlist") }
            },
            dismissButton = { TextButton(onClick = { picked = null }) { Text("Cancel") } }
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
