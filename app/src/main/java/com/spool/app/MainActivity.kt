package com.spool.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.zIndex
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.animateContentSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private var wantClipboard = false

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Android only lets an app read the clipboard while it is in front
        if (hasFocus && wantClipboard) {
            wantClipboard = false
            spoolFromClipboard()
        }
    }

    private fun spoolFromClipboard() {
        val clip = getSystemService(android.content.ClipboardManager::class.java).primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        val url = Regex("""https?://\S+""").find(text)?.value
        val ok = url != null && (Regex("youtube\\.com|youtu\\.be").containsMatchIn(url) || SpotifyScraper.parseLink(url) != null ||
            WebAudio.archiveId(url) != null || WebAudio.direct(url) != null)
        fun say(m: String) = android.widget.Toast.makeText(this, m, android.widget.Toast.LENGTH_LONG).show()
        when {
            !ok -> say("Copy a Spotify or YouTube link first")
            !vm.yotoLoggedIn -> { vm.shared(url!!); say("Log in to Yoto in Settings first") }
            SpoolState.review -> say("Finish checking your tracks first")
            SpoolState.busy || YotoState.busy -> { SpoolState.queue.add(url!!); say("Added to the queue") }
            else -> { vm.shared(url!!); SpoolService.start(this); say("Spooling…") }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleShare(intent, savedInstanceState == null)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        Diag.installCrashHandler(this)
        ThemePrefs.load(this)
        SpoolState.loadPrefs(this)
        Follows.load(this)
        Follows.schedule(this)
        androidx.work.WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "downloader-update", androidx.work.ExistingPeriodicWorkPolicy.KEEP,
            androidx.work.PeriodicWorkRequestBuilder<DownloaderWorker>(7, java.util.concurrent.TimeUnit.DAYS)
                .setConstraints(androidx.work.Constraints.Builder().setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build()).build()
        )
        Thread { Cleanup.run(applicationContext) }.start()
        setContent { AppTheme { Screen(vm) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    private fun handleShare(intent: Intent?, fresh: Boolean = true) {
        if (intent?.action == SpoolWidget.ACTION_CLIPBOARD && fresh) {
            wantClipboard = true
            intent.action = null
        }
        if (intent?.action == Intent.ACTION_SEND && fresh) {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.let {
                vm.shared(Regex("""https?://\S+""").find(it)?.value ?: it)
                intent.removeExtra(Intent.EXTRA_TEXT) // don't start again after a rotation
            }
        }
        if (fresh) intent?.getIntExtra("open_tab", -1)?.takeIf { it >= 0 }?.let {
            vm.pendingTab = it
            intent.removeExtra("open_tab")
        }
        intent?.data?.let {
            if (it.scheme == "spool") {
                vm.yotoCallback(it)
                intent.data = null // login codes are single use
            }
        }
    }
}


internal fun displayName(ctx: Context, uri: Uri): String =
    ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "audiobook"

internal fun timeLabel(us: Long): String {
    val total = us / 1_000_000
    return "%d:%02d:%02d".format(total / 3600, (total / 60) % 60, total % 60)
}


internal fun readBytes(ctx: Context, uri: Uri): ByteArray =
    ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }

@Composable
internal fun IconPickerDialog(initialQuery: String, onPicked: (String, String) -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf(initialQuery) }
    LaunchedEffect(Unit) {
        if (YotoIcons.icons.isEmpty()) withContext(Dispatchers.IO) { runCatching { YotoIcons.load(ctx) } }
    }
    var note by remember { mutableStateOf<String?>(null) }
    val upload = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch(Dispatchers.IO) {
            try {
                val (id, url) = Yoto.uploadIcon(
                    ctx, readBytes(ctx, uri), ctx.contentResolver.getType(uri) ?: "image/png",
                    displayName(ctx, uri).substringBeforeLast('.')
                )
                onPicked(id, url)
                withContext(Dispatchers.Main) { onDismiss() }
            } catch (e: Exception) {
                note = Friendly.of(e)
            }
        }
    }
    val results = remember(query, YotoIcons.icons) { YotoIcons.search(query) }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("Pick an icon") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    label = { Text("Search icons") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = { upload.launch(arrayOf("image/*")) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Use my own image") }
                var glyph by remember {
                    mutableStateOf(initialQuery.dropWhile { !it.isLetterOrDigit() }.take(1).uppercase())
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = glyph, onValueChange = { glyph = it.take(3) },
                        label = { Text("Letter or number") }, singleLine = true, modifier = Modifier.weight(1f)
                    )
                    Button(onClick = {
                        scope.launch(Dispatchers.IO) {
                            try {
                                val r = IconArt.render(glyph, glyph.firstOrNull()?.code ?: 0)
                                val (id, url) = Yoto.uploadGeneratedIcon(ctx, r.png, glyph)
                                onPicked(id, url)
                                withContext(Dispatchers.Main) { onDismiss() }
                            } catch (e: Exception) {
                                note = Friendly.of(e)
                            }
                        }
                    }, enabled = glyph.isNotBlank()) { Text("Make") }
                }
                note?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (results.isNotEmpty() && query == initialQuery && initialQuery.isNotBlank()) Hint("Best matches for \"${initialQuery.take(40)}\" first")
                LazyVerticalGrid(GridCells.Fixed(4), Modifier.height(320.dp)) {
                    gridItems(results) { ic ->
                        Column(
                            Modifier.clickable {
                                onPicked(ic.mediaId, ic.url)
                                onDismiss()
                            }.padding(4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            RemoteImage(ic.url, 48.dp, crisp = true)
                            Text(ic.title, style = MaterialTheme.typography.labelSmall, maxLines = 1, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
    )
}

@Composable
internal fun AlbumDialog(initial: String, onPicked: (ByteArray) -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf(initial) }
    var results by remember { mutableStateOf<List<AlbumArt>>(emptyList()) }
    var note by remember { mutableStateOf<String?>(null) }

    fun search() {
        scope.launch(Dispatchers.IO) {
            try {
                results = ImageCache.searchAlbums(query)
                note = if (results.isEmpty()) "No albums found" else null
            } catch (e: Exception) {
                note = Friendly.of(e)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("Search album art") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    label = { Text("Album or artist") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(onClick = { search() }, enabled = query.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                    Text("Search")
                }
                note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                LazyVerticalGrid(GridCells.Fixed(3), Modifier.height(320.dp)) {
                    gridItems(results) { a ->
                        Column(
                            Modifier.clickable {
                                scope.launch(Dispatchers.IO) {
                                    try {
                                        onPicked(ImageCache.bytes(a.largeUrl))
                                        withContext(Dispatchers.Main) { onDismiss() }
                                    } catch (e: Exception) {
                                        note = Friendly.of(e)
                                    }
                                }
                            }.padding(4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            RemoteImage(a.thumbUrl, 80.dp)
                            Text(a.label, style = MaterialTheme.typography.labelSmall, maxLines = 2, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
    )
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryTab(vm: MainViewModel, goToYoto: () -> Unit, goToSettings: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val lib = YotoLibrary
    var open by remember { mutableStateOf<YotoPlaylist?>(null) }

    fun refresh() {
        scope.launch(Dispatchers.IO) {
            lib.loading = true
            lib.error = null
            try {
                lib.playlists = Yoto.myPlaylists(ctx)
                // Fill in track counts and lengths in the background
                scope.launch(Dispatchers.IO) {
                    lib.playlists.take(100).forEach { p ->
                        if (p.cardId !in lib.info) {
                            runCatching { Yoto.cardInfo(ctx, p.cardId) }.getOrNull()?.let { lib.info[p.cardId] = it }
                            kotlinx.coroutines.delay(100)
                        }
                    }
                }
            } catch (e: Exception) {
                lib.error = Friendly.of(e)
            } finally {
                lib.loading = false
            }
        }
    }
    LaunchedEffect(vm.yotoLoggedIn) {
        if (vm.yotoLoggedIn && lib.playlists.isEmpty()) refresh()
    }

    val twoPane = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 700
    if (!twoPane) open?.let { p ->
        PlaylistDialog(p, onAdd = {
            YotoState.target = p
            open = null
            goToYoto()
        }, onChanged = { refresh() }) { open = null }
    }

    if (!vm.yotoLoggedIn) {
        NeedYoto(goToSettings)
        return
    }
    val selected = LibSel.ids
    var showRename by remember { mutableStateOf(false) }
    var showMerge by remember { mutableStateOf(false) }
    var showLabels by remember { mutableStateOf(false) }
    var sort by remember { mutableStateOf(0) }  // 0 newest, 1 largest, 2 longest, 3 A to Z
    var query by remember { mutableStateOf("") }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    if (showLabels) {
        val src = lib.playlists.filter { it.cardId in selected }.map { LabelSource(it.title, it.coverUrl) }
        LabelDialog(src) { showLabels = false }
    }
    fun deleteWithUndo() {
        val ids = selected.toList()
        if (ids.isEmpty()) return
        selected.clear()
        Snack.hidden.addAll(ids)
        val app = ctx.applicationContext
        Snack.scope.launch {
            val res = Snack.host.showSnackbar(
                if (ids.size == 1) "Playlist deleted" else "${ids.size} playlists deleted",
                actionLabel = "Undo", duration = SnackbarDuration.Long
            )
            if (res == SnackbarResult.ActionPerformed) {
                Snack.hidden.removeAll(ids)
            } else {
                var failed = 0
                withContext(Dispatchers.IO) {
                    ids.forEach { id -> runCatching { Yoto.deleteCard(app, id) }.onFailure { failed++ } }
                    runCatching { Yoto.myPlaylists(app) }.getOrNull()?.let { lib.playlists = it }
                }
                Snack.hidden.removeAll(ids)
                if (failed > 0) lib.error = "$failed couldn't be deleted"
            }
        }
    }
    var findText by remember { mutableStateOf("") }
    var replaceText by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf(false) }
    LaunchedEffect(deleting) { LibSel.busy = deleting }
    LaunchedEffect(LibSel.action) {
        when (LibSel.action) {
            1 -> showRename = true
            2 -> showMerge = true
            3 -> deleteWithUndo()
            4 -> showLabels = true
            5 -> { val all = lib.playlists.filter { it.cardId !in Snack.hidden }.map { it.cardId }; selected.clear(); selected.addAll(all) }
            6 -> { val rest = lib.playlists.filter { it.cardId !in Snack.hidden && it.cardId !in selected }.map { it.cardId }; selected.clear(); selected.addAll(rest) }
        }
        LibSel.action = 0
    }
    fun norm(t: String) = t.trim().lowercase()
    val dupes = lib.playlists.groupBy { norm(it.title) }.filterValues { it.size > 1 }
    val dupeIds = dupes.values.flatten().map { it.cardId }.toSet()

    if (showRename) androidx.compose.material3.AlertDialog(
        onDismissRequest = { showRename = false },
        title = { Text("Rename ${selected.size} playlist(s)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(findText, { findText = it }, label = { Text("Find (blank adds to the start)") }, singleLine = true)
                OutlinedTextField(replaceText, { replaceText = it }, label = { Text("Replace with") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                showRename = false
                val ids = selected.toList()
                val f = findText
                val r = replaceText
                val app = ctx.applicationContext
                scope.launch(Dispatchers.IO) {
                    var failed = 0
                    val renamed = mutableListOf<Pair<String, String>>()
                    ids.forEach { id ->
                        val p = lib.playlists.firstOrNull { it.cardId == id } ?: return@forEach
                        val t = if (f.isBlank()) r + p.title else p.title.replace(f, r, ignoreCase = true)
                        if (t != p.title && t.isNotBlank()) {
                            runCatching { Yoto.renameCard(ctx, id, t) }.onSuccess { renamed.add(id to p.title) }.onFailure { failed++ }
                        }
                    }
                    selected.clear()
                    if (failed > 0) lib.error = "$failed couldn't be renamed"
                    refresh()
                    if (renamed.isNotEmpty()) Snack.scope.launch {
                        val res = Snack.host.showSnackbar(
                            if (renamed.size == 1) "Playlist renamed" else "${renamed.size} playlists renamed",
                            actionLabel = "Undo", duration = SnackbarDuration.Long
                        )
                        if (res == SnackbarResult.ActionPerformed) withContext(Dispatchers.IO) {
                            renamed.forEach { (id, old) -> runCatching { Yoto.renameCard(app, id, old) } }
                            runCatching { Yoto.myPlaylists(app) }.getOrNull()?.let { lib.playlists = it }
                        }
                    }
                }
            }) { Text("Rename") }
        },
        dismissButton = { TextButton(onClick = { showRename = false }) { Text("Cancel") } }
    )
    if (showMerge) TextPromptDialog(
        "Name for the merged playlist",
        lib.playlists.firstOrNull { it.cardId == selected.firstOrNull() }?.title.orEmpty() + " (merged)",
        onDone = { name ->
            showMerge = false
            val ids = selected.toList()
            val infos = ids.mapNotNull { lib.info[it] }
            val tracks = infos.sumOf { it.tracks }
            val secs = infos.sumOf { it.seconds }
            val bytes = infos.sumOf { it.bytes }
            if (tracks > 100 || secs > 5 * 3600 || bytes > 500L * 1024 * 1024) {
                lib.error = "Merged, that would be over Yoto's limits (100 tracks, 5 hours, 500 MB)."
            } else {
                deleting = true
                val app = ctx.applicationContext
                scope.launch(Dispatchers.IO) {
                    val newId = runCatching { Yoto.mergeCards(ctx, ids, name) }
                        .onFailure { lib.error = "Couldn't merge: ${Friendly.of(it)}" }.getOrNull()
                    selected.clear()
                    deleting = false
                    refresh()
                    if (newId != null) Snack.scope.launch {
                        val res = Snack.host.showSnackbar("Merged into \"$name\"", actionLabel = "Undo", duration = SnackbarDuration.Long)
                        if (res == SnackbarResult.ActionPerformed) withContext(Dispatchers.IO) {
                            runCatching { Yoto.deleteCard(app, newId) }
                            runCatching { Yoto.myPlaylists(app) }.getOrNull()?.let { lib.playlists = it }
                        }
                    }
                }
            }
        },
        onDismiss = { showMerge = false }
    )

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("My playlists (${lib.playlists.size})", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = { refresh() }, enabled = !lib.loading) {
                Text(if (lib.loading) "Loading…" else "Refresh")
            }
        }
        if (selected.isEmpty()) {
            if (dupes.isNotEmpty()) OutlinedButton(
                onClick = {
                    // keep the newest of each group, select the older copies
                    dupes.values.forEach { g -> g.drop(1).forEach { selected.add(it.cardId) } }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Select ${dupes.values.sumOf { it.size - 1 }} duplicate(s)") }
            else if (lib.playlists.isNotEmpty()) Tip("library_select", "Press and hold a playlist to select several. You can then rename, merge, delete or make labels.")
        }
        if (selected.isNotEmpty()) {
            val mb = selected.sumOf { lib.info[it]?.bytes ?: 0L } / 1_000_000.0
            Hint("${selected.size} selected" + if (mb > 0) " · %s".format(if (mb >= 1000) "%.2f GB".format(mb / 1000) else "%.0f MB".format(mb)) else "")
        }
        lib.error?.let {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(it, Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { lib.error = null; refresh() }) { Text("Retry") }
            }
        }
        val visible = lib.playlists.filter { it.cardId !in Snack.hidden && (query.isBlank() || it.title.contains(query.trim(), ignoreCase = true)) }
        if (lib.loading && lib.playlists.isEmpty()) repeat(4) {
            Box(Modifier.fillMaxWidth().height(88.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp)))
        }
        if (!lib.loading && lib.error == null && lib.playlists.isEmpty()) {
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(Modifier.padding(20.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(72.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape), contentAlignment = Alignment.Center) { Text("🎧", style = MaterialTheme.typography.headlineMedium) }
                    Text("No playlists yet", style = MaterialTheme.typography.titleMedium)
                    Hint("Playlists you make with Spool, or already have on Yoto, will show up here.")
                    Button(onClick = goToYoto) { Text("Make your first playlist") }
                }
            }
        }
        if (lib.playlists.size > 5) OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true, label = { Text("Search playlists") },
            shape = RoundedCornerShape(28.dp),
            trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, contentDescription = "Clear search") } },
            modifier = Modifier.fillMaxWidth()
        )
        if (query.isNotBlank() && visible.isEmpty() && lib.playlists.isNotEmpty()) Hint("No playlist matches \"${query.trim()}\".")
        val loadedInfo = visible.mapNotNull { lib.info[it.cardId] }
        if (loadedInfo.isNotEmpty()) {
            val mb = loadedInfo.sumOf { it.bytes } / 1_000_000.0
            val hrs = loadedInfo.sumOf { it.seconds } / 3600.0
            Text(
                "%d playlists · %s · %.1f hours".format(
                    visible.size, if (mb >= 1000) "%.2f GB".format(mb / 1000) else "%.0f MB".format(mb), hrs
                ) + if (loadedInfo.size < visible.size) " (of ${loadedInfo.size} checked so far)" else "",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        var grid by remember { mutableStateOf(ctx.getSharedPreferences("prefs", 0).getBoolean("library_grid", false)) }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Newest", "Largest", "Longest", "A–Z").forEachIndexed { i, label ->
                FilterChip(selected = sort == i, onClick = { sort = i }, label = { Text(label) })
            }
            FilterChip(
                selected = grid,
                onClick = { grid = !grid; ctx.getSharedPreferences("prefs", 0).edit().putBoolean("library_grid", grid).apply() },
                label = { Text(if (grid) "Covers ✓" else "Covers") }
            )
        }
        val ordered = when (sort) {
            1 -> visible.sortedByDescending { lib.info[it.cardId]?.bytes ?: -1L }
            2 -> visible.sortedByDescending { lib.info[it.cardId]?.seconds ?: -1 }
            3 -> visible.sortedBy { it.title.lowercase() }
            else -> visible
        }
        androidx.compose.material3.pulltorefresh.PullToRefreshBox(
            isRefreshing = lib.loading, onRefresh = { refresh() }, modifier = Modifier.weight(1f)
        ) {
        if (grid) androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
            androidx.compose.foundation.lazy.grid.GridCells.Adaptive(150.dp), Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            gridItems(ordered, key = { it.cardId }) { p ->
                val isSel = p.cardId in selected
                fun toggle() { if (isSel) selected.remove(p.cardId) else selected.add(p.cardId) }
                Card(
                    Modifier.fillMaxWidth().combinedClickable(
                        onClick = { if (selected.isNotEmpty()) toggle() else open = p },
                        onLongClick = { if (!ThemePrefs.reduceMotion) haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); toggle() }
                    ),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isSel) MaterialTheme.colorScheme.primaryContainer
                        else if (twoPane && open?.cardId == p.cardId) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Box(Modifier.size(128.dp).clip(RoundedCornerShape(14.dp))) { RemoteImage(p.coverUrl, 128.dp) }
                            if (isSel) Box(
                                Modifier.align(Alignment.TopEnd).size(28.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
                                contentAlignment = Alignment.Center
                            ) { Text("✓", color = MaterialTheme.colorScheme.onPrimary) }
                        }
                        Text(p.title, maxLines = 2, style = MaterialTheme.typography.titleSmall)
                        lib.info[p.cardId]?.let { inf ->
                            val len = if (inf.seconds >= 3600) "%dh %dm".format(inf.seconds / 3600, inf.seconds % 3600 / 60) else "%d min".format(inf.seconds / 60)
                            Text("${inf.tracks} tracks · $len", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        } else LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(ordered, key = { it.cardId }) { p ->
                val isSel = p.cardId in selected
                fun toggle() { if (isSel) selected.remove(p.cardId) else selected.add(p.cardId) }
                Card(
                    Modifier.fillMaxWidth().then(if (ThemePrefs.reduceMotion) Modifier else Modifier.animateItem()).animateContentSize().combinedClickable(
                        onClick = { if (selected.isNotEmpty()) toggle() else open = p },
                        onLongClick = { if (!ThemePrefs.reduceMotion) haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); toggle() }
                    ),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isSel) MaterialTheme.colorScheme.primaryContainer
                        else if (twoPane && open?.cardId == p.cardId) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(72.dp).clip(RoundedCornerShape(14.dp))) { RemoteImage(p.coverUrl, 72.dp) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.title, maxLines = 2, style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Updated ${p.updatedAt.take(10)}" + if (p.cardId in dupeIds) " · duplicate title" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (p.cardId in dupeIds) MaterialTheme.colorScheme.tertiary
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            lib.info[p.cardId]?.let { inf ->
                                val warn = when {
                                    inf.tracks > 100 -> "over 100 tracks"
                                    inf.seconds > 5 * 3600 -> "over 5 hours"
                                    inf.bytes > 500L * 1024 * 1024 -> "over 500 MB"
                                    inf.tracks >= 90 || inf.seconds > 4.5 * 3600 -> "nearly full"
                                    else -> null
                                }
                                val len = inf.seconds.let { sec ->
                                    if (sec >= 3600) "%d:%02d:%02d".format(sec / 3600, sec % 3600 / 60, sec % 60)
                                    else "%d:%02d".format(sec / 60, sec % 60)
                                }
                                val size = if (inf.bytes >= 1_000_000) "%.0f MB".format(inf.bytes / 1_000_000.0) else ""
                                Text(
                                    "${inf.tracks} tracks · $len" + (if (size.isNotEmpty()) " · $size" else "") + (warn?.let { " · $it" } ?: ""),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (warn != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (sort == 1 && inf.bytes > 0) LinearProgressIndicator(
                                    progress = { (inf.bytes / (500L * 1024 * 1024).toFloat()).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                                )
                            }
                        }
                        Text(if (isSel) "✓" else "›", style = MaterialTheme.typography.titleLarge)
                    }
                }
            }
        }
        }
    }
    if (twoPane) Box(Modifier.weight(1.3f).fillMaxHeight()) {
        val cur = open
        if (cur == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Hint("Select a playlist to see and edit its tracks.")
        } else androidx.compose.runtime.key(cur.cardId) {
            PlaylistDialog(cur, onAdd = {
                YotoState.target = cur
                open = null
                goToYoto()
            }, onChanged = { refresh() }, embedded = true) { open = null }
        }
    }
    }
}

@Composable
internal fun TextPromptDialog(title: String, initial: String, onDone: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text, onValueChange = { text = it }, singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = { TextButton(onClick = { onDone(text.trim()) }, enabled = text.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistDialog(p: YotoPlaylist, onAdd: () -> Unit, onChanged: () -> Unit, embedded: Boolean = false, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tracks by remember { mutableStateOf<List<YotoTrackRow>?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var version by remember { mutableStateOf(0) }
    var working by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf(p.title) }
    var coverUrl by remember { mutableStateOf(p.coverUrl) }
    val snack = remember { SnackbarHostState() }
    val pending = remember { mutableStateListOf<String>() }      // removals waiting out the Undo time
    val hiddenKeys = remember { mutableStateListOf<String>() }   // removed tracks not shown any more
    val appCtx = ctx.applicationContext
    fun commitRemove(key: String) {
        if (!pending.remove(key)) return
        Snack.scope.launch(Dispatchers.IO) {
            runCatching { Yoto.removeChapter(appCtx, p.cardId, key) }.onFailure { err = Friendly.of(it) }
            withContext(Dispatchers.Main) { version++; onChanged() }
        }
    }
    DisposableEffect(Unit) { onDispose { pending.toList().forEach { commitRemove(it) } } }
    fun removeTrack(t: YotoTrackRow) {
        pending.add(t.key)
        hiddenKeys.add(t.key)
        scope.launch {
            val res = snack.showSnackbar("Removed \"${t.title}\"", actionLabel = "Undo", duration = SnackbarDuration.Long)
            if (res == SnackbarResult.ActionPerformed) {
                pending.remove(t.key)
                hiddenKeys.remove(t.key)
            } else commitRemove(t.key)
        }
    }
    var renameTrack by remember { mutableStateOf<YotoTrackRow?>(null) }
    var renamePlaylist by remember { mutableStateOf(false) }
    var iconTrack by remember { mutableStateOf<YotoTrackRow?>(null) }
    var showAlbums by remember { mutableStateOf(false) }
    var coverMenu by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var askAutoIcons by remember { mutableStateOf(false) }
    var showLabel by remember { mutableStateOf(false) }
    var askSplit by remember { mutableStateOf(false) }
    var showCoverStyles by remember { mutableStateOf(false) }
    val player = remember { TrackPlayer.get(ctx) }
    fun play(t: YotoTrackRow) {
        if (player.playingKey == t.key) { player.stop(); return }
        scope.launch(Dispatchers.IO) {
            try {
                val url = Yoto.playUrl(ctx, p.cardId, t.key)
                withContext(Dispatchers.Main) {
                    if (url != null) player.toggleUrl(t.key, url, t.title) else err = "Yoto didn't give a link to play this track."
                }
            } catch (e: Exception) {
                err = Friendly.of(e)
            }
        }
    }

    /** Runs a change on Yoto in the background, then reloads the track list. */
    fun edit(listChanged: Boolean = false, block: () -> Unit) {
        working = true
        err = null
        scope.launch(Dispatchers.IO) {
            try {
                block()
                version++
                if (listChanged) onChanged()
            } catch (e: Exception) {
                err = Friendly.of(e)
            } finally {
                working = false
            }
        }
    }

    LaunchedEffect(p.cardId, version) {
        withContext(Dispatchers.IO) {
            try {
                runCatching { YotoIcons.load(ctx) }
                tracks = Yoto.playlistTracks(ctx, p.cardId)
                withContext(Dispatchers.Main) { hiddenKeys.retainAll(pending) }
            } catch (e: Exception) {
                err = Friendly.of(e)
            }
        }
    }

    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) edit(true) {
            coverUrl = Yoto.setPlaylistCover(
                ctx, p.cardId, readBytes(ctx, uri), ctx.contentResolver.getType(uri) ?: "image/jpeg"
            )
        }
    }

    if (showLabel) LabelDialog(listOf(LabelSource(title, coverUrl))) { showLabel = false }
    if (showCoverStyles) AlertDialog(
        onDismissRequest = { showCoverStyles = false },
        title = { Text("Pick a cover style") },
        confirmButton = { TextButton(onClick = { showCoverStyles = false }) { Text("Cancel") } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                (0..3).chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { st ->
                            val bytes: ByteArray = remember(title, st) { CoverArt.generate(title, st) }
                            val bmp = remember(bytes) { android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size).asImageBitmap() }
                            androidx.compose.foundation.Image(
                                bmp, contentDescription = "Cover style ${st + 1}",
                                modifier = Modifier.weight(1f).aspectRatio(1f).clickable {
                                    showCoverStyles = false
                                    edit(true) { coverUrl = Yoto.setPlaylistCover(ctx, p.cardId, bytes, "image/jpeg") }
                                }
                            )
                        }
                    }
                }
            }
        }
    )
    if (askSplit) AlertDialog(
        onDismissRequest = { askSplit = false },
        title = { Text("Split this playlist?") },
        text = { Text("The second half of the tracks moves into a new playlist called \"$title (part 2)\". Nothing is deleted from Yoto's side other than moving those tracks.") },
        confirmButton = {
            TextButton(onClick = {
                askSplit = false
                edit(true) { Yoto.splitCard(ctx, p.cardId, "$title (part 2)") }
            }) { Text("Split") }
        },
        dismissButton = { TextButton(onClick = { askSplit = false }) { Text("Cancel") } }
    )
    if (askAutoIcons) {
        AlertDialog(
            onDismissRequest = { askAutoIcons = false },
            title = { Text("Pick icons automatically?") },
            text = {
                Text(
                    "Spool matches each track's title to a Yoto icon, and draws a number or letter icon " +
                        "when nothing fits. \"Replace all\" overwrites icons you chose yourself."
                )
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = {
                        askAutoIcons = false
                        val list = tracks.orEmpty()
                        edit { Yoto.autoIcons(ctx, p.cardId, list, onlyMissing = true) }
                    }) { Text("Only tracks without an icon") }
                    TextButton(onClick = {
                        askAutoIcons = false
                        val list = tracks.orEmpty()
                        edit { Yoto.autoIcons(ctx, p.cardId, list, onlyMissing = false) }
                    }) { Text("Replace all") }
                    TextButton(onClick = { askAutoIcons = false }) { Text("Cancel") }
                }
            }
        )
    }
    renameTrack?.let { t ->
        TextPromptDialog("Rename track", t.title, { v ->
            renameTrack = null
            edit { Yoto.renameChapter(ctx, p.cardId, t.key, v) }
        }) { renameTrack = null }
    }
    if (renamePlaylist) {
        TextPromptDialog("Rename playlist", title, { v ->
            renamePlaylist = false
            edit(true) {
                Yoto.renameCard(ctx, p.cardId, v)
                title = v
            }
        }) { renamePlaylist = false }
    }
    iconTrack?.let { t ->
        IconPickerDialog(t.title, { id, _ ->
            edit { Yoto.setChapterIcon(ctx, p.cardId, t.key, id) }
        }) { iconTrack = null }
    }
    if (showAlbums) {
        AlbumDialog(title, { bytes ->
            edit(true) { coverUrl = Yoto.setPlaylistCover(ctx, p.cardId, bytes, "image/jpeg") }
        }) { showAlbums = false }
    }

    DialogOrPane(embedded, onDismiss) {
            Box {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box {
                        Box(Modifier.clickable(enabled = !working) { coverMenu = true }) { RemoteImage(coverUrl, 80.dp) }
                        DropdownMenu(expanded = coverMenu, onDismissRequest = { coverMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Choose image") },
                                onClick = { coverMenu = false; coverPicker.launch(arrayOf("image/*")) }
                            )
                            DropdownMenuItem(
                                text = { Text("Search album art") },
                                onClick = { coverMenu = false; showAlbums = true }
                            )
                            DropdownMenuItem(
                                text = { Text("Make one from the title") },
                                onClick = { coverMenu = false; showCoverStyles = true }
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2)
                        Text("Tap the cover to change it. Press and hold a track to move it.", style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { renamePlaylist = true }, enabled = !working) { Text("Rename") }
                }
                if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
                YotoLibrary.info[p.cardId]?.let { inf ->
                    val frac = maxOf(inf.tracks / 100f, inf.seconds / (5 * 3600f), inf.bytes / (500f * 1024 * 1024)).coerceIn(0f, 1f)
                    val len = if (inf.seconds >= 3600) "%d:%02d:%02d".format(inf.seconds / 3600, inf.seconds % 3600 / 60, inf.seconds % 60)
                    else "%d:%02d".format(inf.seconds / 60, inf.seconds % 60)
                    Text(
                        "${inf.tracks} tracks · $len · %.0f MB".format(inf.bytes / 1_000_000.0) + if (frac >= 0.9f) " · nearly full" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (frac >= 0.9f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                    if (frac >= 0.75f && inf.tracks >= 2) TextButton(onClick = { askSplit = true }, enabled = !working) { Text("Split into two playlists") }
                }
                err?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

                val list = tracks
                // Local copy that follows the finger while a track is being dragged
                val shown = remember { mutableStateListOf<YotoTrackRow>() }
                LaunchedEffect(tracks, hiddenKeys.size) { shown.clear(); shown.addAll(tracks.orEmpty().filter { it.key !in hiddenKeys }) }
                val lstate = rememberLazyListState()
                menuFor?.let { k ->
                    val t = shown.firstOrNull { it.key == k }
                    val i = shown.indexOfFirst { it.key == k }
                    if (t != null) ModalBottomSheet(onDismissRequest = { menuFor = null }) {
                        Column(Modifier.padding(bottom = 24.dp)) {
                            Text(t.title, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                            SheetItem("Rename") { menuFor = null; renameTrack = t }
                            SheetItem("Change icon") { menuFor = null; iconTrack = t }
                            if (i > 0) SheetItem("Move up") { menuFor = null; edit { Yoto.moveChapter(ctx, p.cardId, t.key, -1) } }
                            if (i < shown.size - 1) SheetItem("Move down") { menuFor = null; edit { Yoto.moveChapter(ctx, p.cardId, t.key, 1) } }
                            SheetItem("Remove", MaterialTheme.colorScheme.error) { menuFor = null; removeTrack(t) }
                        }
                    }
                }
                var dragKey by remember { mutableStateOf<String?>(null) }
                var dragStart by remember { mutableStateOf(0) }
                var dragY by remember { mutableStateOf(0f) }
                fun checkSwap(key: String) {
                    val info = lstate.layoutInfo.visibleItemsInfo
                    val cur = info.firstOrNull { it.key == key } ?: return
                    val center = cur.offset + cur.size / 2f + dragY
                    val target = info.firstOrNull { it.key != key && center >= it.offset && center <= it.offset + it.size } ?: return
                    val from = shown.indexOfFirst { it.key == key }
                    val to = shown.indexOfFirst { it.key == target.key }
                    if (from >= 0 && to >= 0) {
                        shown.add(to, shown.removeAt(from))
                        dragY -= (target.offset - cur.offset)
                    }
                }
                // Scroll the list while a track is held near the top or bottom edge
                LaunchedEffect(dragKey) {
                    val key = dragKey ?: return@LaunchedEffect
                    while (true) {
                        val li = lstate.layoutInfo
                        val cur = li.visibleItemsInfo.firstOrNull { it.key == key }
                        if (cur != null) {
                            val top = cur.offset + dragY
                            val bottom = top + cur.size
                            val zone = cur.size * 0.6f
                            val dy = when {
                                top < li.viewportStartOffset + zone -> -20f
                                bottom > li.viewportEndOffset - zone -> 20f
                                else -> 0f
                            }
                            if (dy != 0f) {
                                dragY += lstate.scrollBy(dy)
                                checkSwap(key)
                            }
                        }
                        kotlinx.coroutines.delay(16)
                    }
                }
                when {
                    list == null && err == null -> Text("Loading…")
                    list != null && list.isEmpty() -> Text("No tracks in this playlist")
                    list != null -> LazyColumn(Modifier.weight(1f), state = lstate, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        itemsIndexed(shown, key = { _, t -> t.key }) { i, t ->
                            val dragging = dragKey == t.key
                            Row(
                                Modifier.fillMaxWidth()
                                    .zIndex(if (dragging) 1f else 0f)
                                    .graphicsLayer { translationY = if (dragging) dragY else 0f }
                                    .background(if (dragging) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
                                    .pointerInput(t.key, working) {
                                        if (!working) detectDragGesturesAfterLongPress(
                                            onDragStart = {
                                                dragKey = t.key
                                                dragStart = shown.indexOfFirst { it.key == t.key }
                                                dragY = 0f
                                            },
                                            onDrag = { change, d ->
                                                change.consume()
                                                dragY += d.y
                                                checkSwap(t.key)
                                            },
                                            onDragEnd = {
                                                val delta = shown.indexOfFirst { it.key == t.key } - dragStart
                                                dragKey = null
                                                dragY = 0f
                                                if (delta != 0) edit { Yoto.moveChapter(ctx, p.cardId, t.key, delta) }
                                            },
                                            onDragCancel = {
                                                dragKey = null
                                                dragY = 0f
                                                shown.clear(); shown.addAll(tracks.orEmpty())
                                            }
                                        )
                                    },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(Modifier.size(40.dp).clickable(enabled = !working) { iconTrack = t }) {
                                    RemoteImage(t.iconUrl, 40.dp, crisp = true)
                                }
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(t.title, maxLines = 1)
                                    Text(
                                        "%d:%02d".format(t.seconds / 60, t.seconds % 60),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                TextButton(onClick = { play(t) }, modifier = Modifier.semantics { contentDescription = "Play or stop track preview" }) { Text(if (player.playingKey == t.key) "■" else "▶") }
                                TextButton(
                                    onClick = { menuFor = t.key }, enabled = !working,
                                    modifier = Modifier.semantics { contentDescription = "Track options" }
                                ) { Text("⋮") }
                            }
                        }
                    }
                }

                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onAdd, enabled = !working) { Text("Add tracks") }
                    TextButton(
                        onClick = { askAutoIcons = true },
                        enabled = !working && !tracks.isNullOrEmpty()
                    ) { Text("Auto icons") }
                    TextButton(onClick = { showLabel = true }) { Text("Make label") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
            }
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter))
            }
    }
}

/** A pop-up on a phone, or a plain panel when there is room to show it beside the list. */
@Composable
private fun DialogOrPane(embedded: Boolean, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    if (embedded) Surface(Modifier.fillMaxSize(), shape = MaterialTheme.shapes.large, tonalElevation = 2.dp) { content() }
    else Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.widthIn(max = 640.dp).fillMaxWidth(0.96f).fillMaxHeight(0.88f),
            shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp
        ) { content() }
    }
}

@Composable
internal fun PickPlaylistDialog(onPick: (YotoPlaylist) -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val lib = YotoLibrary
    LaunchedEffect(Unit) {
        if (lib.playlists.isEmpty()) withContext(Dispatchers.IO) {
            try { lib.playlists = Yoto.myPlaylists(ctx) } catch (e: Exception) { lib.error = Friendly.of(e) }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("Add to which playlist?") },
        text = {
            Column {
                lib.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (lib.playlists.isEmpty() && lib.error == null) Text("Loading…")
                LazyColumn(Modifier.height(320.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(lib.playlists) { p ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onPick(p) }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RemoteImage(p.coverUrl, 48.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(p.title, maxLines = 2)
                        }
                    }
                }
            }
        }
    )
}
