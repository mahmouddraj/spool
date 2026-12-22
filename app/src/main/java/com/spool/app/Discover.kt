package com.spool.app

import android.content.Context
import android.content.Intent
import android.net.Uri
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
import okhttp3.Request
import org.json.JSONObject
import java.io.File

/** One thing on a shelf. kind "feed" is a podcast feed, anything else is a link Spool already understands. */
class DiscoverEntry(val title: String, val note: String, val ref: String, val source: String, val kind: String = "link")

class Shelf(val title: String, val entries: List<DiscoverEntry>)

/**
 * Discover: shelves built live from free, legal sources (LibriVox, Internet Archive, Wikimedia Commons,
 * Openverse, Apple's podcast directory), plus a community list kept in the Spool repo.
 */
object Discover {
    const val COMMUNITY_URL = "https://raw.githubusercontent.com/mahmouddraj/spool/main/discover.json"
    const val CONTRIBUTE_URL = "https://github.com/mahmouddraj/spool/blob/main/COMMUNITY.md"

    /** title, search text, 0 free audio / 1 podcasts */
    private val BUILT_IN = listOf(
        Triple("Bedtime stories", "bedtime stories children", 0),
        Triple("Fairy tales", "fairy tales", 0),
        Triple("Aesop's fables", "aesop's fables", 0),
        Triple("Classics for kids", "wind in the willows", 0),
        Triple("Nature and calm sounds", "rain nature ambience", 0),
        Triple("Story podcasts for kids", "stories for kids", 1)
    )

    val shelves = mutableStateListOf<Shelf>()
    var community by mutableStateOf<Shelf?>(null)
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
            community = runCatching { fetchCommunity(ctx) }.getOrNull()
            val results = coroutineScope {
                BUILT_IN.map { (title, q, mode) ->
                    async {
                        val hits = runCatching {
                            if (mode == 1) Search.podcasts(q) else Search.freeAudio(q)
                        }.getOrDefault(emptyList())
                        Shelf(title, hits.take(12).map { DiscoverEntry(it.title, it.subtitle, it.ref, it.source, it.kind) })
                    }
                }.map { it.await() }
            }
            withContext(Dispatchers.Main) {
                shelves.clear()
                shelves.addAll(results.filter { it.entries.isNotEmpty() })
                if (shelves.isEmpty() && community == null) error = "Couldn't load anything. Check your connection and pull Refresh."
            }
        }
        loading = false
    }

    /** The community list. Falls back to the last copy saved on the phone when offline. */
    private fun fetchCommunity(ctx: Context): Shelf? {
        val cache = File(ctx.filesDir, "discover-community.json")
        val text = runCatching {
            httpClient.newCall(Request.Builder().url(COMMUNITY_URL).header("User-Agent", "Spool").build()).execute().use {
                if (!it.isSuccessful) error("HTTP ${it.code}")
                it.body!!.string().also { body -> cache.writeText(body) }
            }
        }.getOrElse { if (cache.exists()) cache.readText() else return null }
        return parseCommunity(text)
    }

    /**
     * Entries need a title, an https link and a licence line. Anything else is ignored, since the list is
     * written by other people. Links only ever fill the link box, so nothing runs until the person taps Spool it.
     */
    internal fun parseCommunity(text: String): Shelf? {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val shelves = root.optJSONArray("shelves") ?: return null
        val out = ArrayList<DiscoverEntry>()
        for (i in 0 until shelves.length()) {
            val shelf = shelves.optJSONObject(i) ?: continue
            val entries = shelf.optJSONArray("entries") ?: continue
            for (j in 0 until entries.length()) {
                val e = entries.optJSONObject(j) ?: continue
                val title = e.optString("title").trim()
                val link = e.optString("link").trim()
                val license = e.optString("license").trim()
                if (title.isEmpty() || license.isEmpty() || !link.startsWith("https://")) continue
                val kind = if (e.optString("kind") == "feed") "feed" else "link"
                val note = listOf(e.optString("note").trim(), license).filter { it.isNotEmpty() }.joinToString(" · ")
                out.add(DiscoverEntry(title.take(120), note.take(200), link, shelf.optString("title").ifBlank { "Community" }, kind))
            }
        }
        return if (out.isEmpty()) null else Shelf("Community picks", out)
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
                }) { Text(if (e.kind == "feed") "Pick episodes" else "Use in Spool") }
            },
            dismissButton = { TextButton(onClick = { picked = null }) { Text("Cancel") } }
        )
    }

    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        OutlinedCard(Modifier.fillMaxWidth().clickable { showSearch = true }) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Search", style = MaterialTheme.typography.titleMedium)
                    Hint("YouTube, free audio, podcasts and sound effects")
                }
            }
        }
        if (Discover.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        Discover.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

        Discover.community?.let { ShelfRow(it) { e -> picked = e } }
        Discover.shelves.forEach { ShelfRow(it) { e -> picked = e } }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { scope.launch { Discover.load(ctx, force = true) } },
                enabled = !Discover.loading
            ) { Text(if (Discover.loading) "Loading…" else "Refresh") }
            OutlinedButton(onClick = {
                ctx.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(Discover.CONTRIBUTE_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }) { Text("Suggest an item") }
        }
        Hint("Shelves come from LibriVox, the Internet Archive, Wikimedia Commons, Openverse and Apple's podcast directory, plus a list kept by the Spool community. Please only add audio you're allowed to use.")
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ShelfRow(shelf: Shelf, onPick: (DiscoverEntry) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(shelf.title, style = MaterialTheme.typography.titleMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(shelf.entries) { e ->
                OutlinedCard(Modifier.width(170.dp).clickable { onPick(e) }) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
