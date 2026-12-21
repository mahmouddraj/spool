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
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.*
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
        intent?.data?.let {
            if (it.scheme == "spool") {
                vm.yotoCallback(it)
                intent.data = null // login codes are single use
            }
        }
    }
}

/** Puts files on the Yoto tab, skipping ones already there, and grabs cover art from the first. */
internal fun stageForYoto(ctx: Context, scope: CoroutineScope, src: List<YotoFile>, defaultTitle: String) {
    val y = YotoState
    if (y.target == null && y.title.isBlank()) y.title = defaultTitle
    val have = y.files.map { it.uri }.toSet()
    val add = src.filter { it.uri !in have }.map { YotoFile(it.title, it.uri) }
    y.files.addAll(add)
    if (y.target == null && y.coverBytes == null && add.isNotEmpty()) scope.launch(Dispatchers.IO) {
        ImageCache.embeddedArt(ctx, add.first().uri)?.let { runCatching { y.setCover(it, "image/jpeg") } }
    }
}

@Composable
internal fun DownloaderTab(vm: MainViewModel, pickFolder: () -> Unit, goToYoto: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            value = vm.link,
            onValueChange = { vm.link = it },
            label = { Text("Spotify or YouTube link") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedButton(onClick = pickFolder, modifier = Modifier.fillMaxWidth()) {
            Text(if (vm.folder == null) "Choose download folder" else "Folder set (tap to change)")
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Convert to MP3 with cover art", Modifier.weight(1f))
            Switch(checked = vm.mp3, onCheckedChange = vm::toggleMp3, enabled = !vm.running)
        }

        if (vm.running) {
            Button(onClick = vm::cancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
        } else {
            Button(
                onClick = vm::start,
                enabled = vm.link.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Download") }
        }

        if (!vm.running && DownloadState.saved.isNotEmpty()) {
            Button(
                onClick = {
                    stageForYoto(ctx, scope, DownloadState.saved.toList(), DownloadState.playlistName)
                    goToYoto()
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Send ${DownloadState.saved.size} tracks to Yoto") }
        }

        vm.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (vm.playlistName.isNotEmpty()) Text(vm.playlistName, style = MaterialTheme.typography.titleMedium)

        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(vm.rows) { row ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(row.track.title, maxLines = 1)
                        Text(
                            row.error ?: row.track.artist,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            color = if (row.error != null) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    when (row.status) {
                        Status.Pending -> Text("…")
                        Status.Downloading -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Status.Done -> Text("✓")
                        Status.Failed -> Text("✗", color = MaterialTheme.colorScheme.error)
                    }
                }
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

@Composable
internal fun ChapterTab(vm: MainViewModel, pickFolder: () -> Unit, goToYoto: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s = SplitState
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
            }
            s.fileUri = uri
            s.fileName = displayName(ctx, uri)
            s.chapters.clear()
            s.message = null
            s.splitDone = false
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(
            onClick = { filePicker.launch(arrayOf("audio/*", "application/octet-stream")) },
            enabled = !s.busy,
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (s.fileUri == null) "Choose audiobook file" else s.fileName, maxLines = 1) }

        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !s.songMode && !s.chunkMode, onClick = { s.songMode = false; s.chunkMode = false },
                enabled = !s.busy, label = { Text("Audiobook") }
            )
            FilterChip(
                selected = s.songMode, onClick = { s.songMode = true; s.chunkMode = false },
                enabled = !s.busy, label = { Text("Songs / mix") }
            )
            FilterChip(
                selected = s.chunkMode, onClick = { s.songMode = false; s.chunkMode = true },
                enabled = !s.busy, label = { Text("Fixed length") }
            )
        }
        if (s.chunkMode) {
            Text(
                "Cut every ${s.chunkMinutes.toInt()} minutes. No silences needed. Yoto allows 60 minutes per track.",
                style = MaterialTheme.typography.bodySmall
            )
            Slider(
                value = s.chunkMinutes, onValueChange = { s.chunkMinutes = it.toInt().toFloat() },
                valueRange = 1f..60f, steps = 58, enabled = !s.busy
            )
        }
        if (s.songMode) {
            Text(
                "Split at silences of ${"%.1f".format(s.minSilenceSec)} s or longer",
                style = MaterialTheme.typography.bodySmall
            )
            Slider(
                value = s.minSilenceSec, onValueChange = { s.minSilenceSec = it },
                valueRange = 0.5f..5f, enabled = !s.busy
            )
        }

        if (s.busy) {
            Text(s.status)
            LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
            Button(onClick = { SplitService.cancel(ctx) }, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
        } else {
            Button(
                onClick = { s.fileUri?.let { SplitService.analyze(ctx, it) } },
                enabled = s.fileUri != null,
                modifier = Modifier.fillMaxWidth()
            ) { Text(when { s.chunkMode -> "Make parts"; s.songMode -> "Find tracks"; else -> "Find chapters" }) }
        }

        s.message?.let {
            Text(
                it,
                color = if (s.splitDone) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            )
        }

        if (s.splitDone && s.saved.isNotEmpty() && !s.busy) {
            Button(
                onClick = {
                    stageForYoto(ctx, scope, s.saved.toList(), s.fileName.substringBeforeLast('.'))
                    goToYoto()
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Send ${s.saved.size} tracks to Yoto") }
        }

        if (s.chapters.isNotEmpty() && !s.busy) {
            Text(
                "${s.chapters.count { it.include }} tracks. Untick a row to merge it into the one before.",
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedButton(onClick = pickFolder, modifier = Modifier.fillMaxWidth()) {
                Text(if (vm.folder == null) "Choose output folder" else "Output folder set (tap to change)")
            }
            Button(
                onClick = { vm.folder?.let { SplitService.split(ctx, it) } },
                enabled = vm.folder != null && s.chapters.any { it.include },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Split into tracks") }
        }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(s.chapters) { row ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = row.include, onCheckedChange = { row.include = it }, enabled = !s.busy)
                    OutlinedTextField(
                        value = row.title, onValueChange = { row.title = it },
                        singleLine = true, enabled = !s.busy, modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(timeLabel(row.startUs), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

internal fun readBytes(ctx: Context, uri: Uri): ByteArray =
    ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }

@Composable
internal fun UploadTab(vm: MainViewModel, goToSettings: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val y = YotoState
    var iconTarget by remember { mutableStateOf<YotoFile?>(null) }
    var showAlbums by remember { mutableStateOf(false) }
    var showPick by remember { mutableStateOf(false) }
    var coverNote by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { u ->
            try {
                ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
            }
            if (y.files.none { it.uri == u }) y.files.add(YotoFile(displayName(ctx, u).substringBeforeLast('.'), u))
        }
    }
    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch(Dispatchers.IO) {
            try {
                y.setCover(readBytes(ctx, uri), ctx.contentResolver.getType(uri) ?: "image/jpeg")
                coverNote = null
            } catch (e: Exception) {
                coverNote = e.message
            }
        }
    }

    LaunchedEffect(vm.yotoLoggedIn) {
        if (vm.yotoLoggedIn && YotoIcons.icons.isEmpty()) {
            withContext(Dispatchers.IO) {
                try { YotoIcons.load(ctx) } catch (e: Exception) { coverNote = e.message }
            }
        }
    }

    val tgt = y.target
    var existing by remember { mutableStateOf<List<YotoTrackRow>>(emptyList()) }
    var warnings by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(tgt?.cardId, y.success, vm.yotoLoggedIn) {
        existing = if (tgt == null || !vm.yotoLoggedIn) emptyList() else withContext(Dispatchers.IO) {
            runCatching { Yoto.playlistTracks(ctx, tgt.cardId) }.getOrDefault(emptyList())
        }
    }
    LaunchedEffect(y.files.size, existing) {
        warnings = withContext(Dispatchers.IO) {
            runCatching { YotoChecks.warnings(ctx, y.files.toList(), existing) }.getOrDefault(emptyList())
        }
    }
    LaunchedEffect(YotoIcons.icons.size, y.files.size, existing.size) {
        YotoIcons.autoAssign(y.files, numberOffset = existing.size)
    }
    fun norm(t: String) = t.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
    val existingNames = existing.map { norm(it.title) }.toSet()
    val dupes = y.files.filter { norm(it.title) in existingNames }

    iconTarget?.let { f ->
        IconPickerDialog(f.title, { id, url -> f.setLibraryIcon(id, url) }) { iconTarget = null }
    }
    if (showAlbums) AlbumDialog(y.title, { b -> y.setCover(b, "image/jpeg") }) { showAlbums = false }
    if (showPick) PickPlaylistDialog(onPick = { y.target = it; showPick = false }) { showPick = false }

    if (!vm.yotoLoggedIn) {
        NeedYoto(goToSettings)
        return
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Section("Playlist") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = tgt == null, onClick = { y.target = null },
                        enabled = !y.busy, label = { Text("New playlist") }
                    )
                    FilterChip(
                        selected = tgt != null, onClick = { showPick = true },
                        enabled = !y.busy,
                        label = { Text(if (tgt == null) "Existing playlist" else "Existing: ${tgt.title}", maxLines = 1) }
                    )
                }
                if (tgt == null) OutlinedTextField(
                    value = y.title, onValueChange = { y.title = it },
                    label = { Text("Playlist title") }, singleLine = true,
                    enabled = !y.busy, modifier = Modifier.fillMaxWidth()
                )
            }
        }

        item {
            Section("Tracks") {
                OutlinedButton(
                    onClick = { picker.launch(arrayOf("audio/*")) },
                    enabled = !y.busy, modifier = Modifier.fillMaxWidth()
                ) { Text("Add audio files") }
                if (y.files.isEmpty()) {
                    Text(
                        "Nothing here yet. You can also send tracks here from Download music or Split audio.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${y.files.size} tracks", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                        TextButton(
                            onClick = { YotoIcons.autoAssign(y.files, overwrite = true, numberOffset = existing.size) },
                            enabled = !y.busy && YotoIcons.icons.isNotEmpty()
                        ) { Text("Re-match icons") }
                        TextButton(onClick = { y.files.clear() }, enabled = !y.busy) { Text("Clear") }
                    }
                    Text(
                        "Tap an icon to change it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        items(y.files.toList()) { f ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).clickable(enabled = !y.busy) { iconTarget = f }) {
                    val pv = f.iconPreview
                    if (pv != null) Image(
                        bitmap = pv, contentDescription = null,
                        modifier = Modifier.fillMaxSize(), filterQuality = FilterQuality.None
                    ) else RemoteImage(f.iconUrl, 40.dp, crisp = true)
                }
                Spacer(Modifier.width(8.dp))
                OutlinedTextField(
                    value = f.title, onValueChange = { f.title = it },
                    singleLine = true, enabled = !y.busy, modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { y.files.remove(f) }, enabled = !y.busy) { Text("✕") }
            }
        }

        if (tgt == null) item {
            Section("Cover art") {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val preview = y.coverPreview
                    if (preview != null) {
                        Image(
                            bitmap = preview, contentDescription = "Cover",
                            modifier = Modifier.size(96.dp), contentScale = ContentScale.Crop
                        )
                    } else {
                        Box(Modifier.size(96.dp)) { Text("No cover", Modifier.align(Alignment.Center)) }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedButton(onClick = { coverPicker.launch(arrayOf("image/*")) }, enabled = !y.busy) {
                            Text("Choose image")
                        }
                        OutlinedButton(onClick = { showAlbums = true }, enabled = !y.busy) { Text("Search album art") }
                        Row {
                            TextButton(
                                onClick = {
                                    val first = y.files.firstOrNull()
                                    if (first != null) scope.launch(Dispatchers.IO) {
                                        ImageCache.embeddedArt(ctx, first.uri)?.let { runCatching { y.setCover(it, "image/jpeg") } }
                                    }
                                },
                                enabled = !y.busy && y.files.isNotEmpty()
                            ) { Text("From track") }
                            TextButton(onClick = { y.clearCover() }, enabled = !y.busy && y.coverPreview != null) { Text("Clear") }
                        }
                    }
                }
                coverNote?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        }

        if (dupes.isNotEmpty() && tgt != null) item {
            Section {
                Text(
                    "Already in \"${tgt.title}\": " + dupes.take(3).joinToString(", ") { "\"${it.title}\"" } +
                        if (dupes.size > 3) " and ${dupes.size - 3} more" else "",
                    color = MaterialTheme.colorScheme.error
                )
                OutlinedButton(onClick = { y.files.removeAll(dupes) }, enabled = !y.busy) {
                    Text("Remove ${dupes.size} duplicate${if (dupes.size == 1) "" else "s"}")
                }
            }
        }
        if (warnings.isNotEmpty()) item {
            Section("Heads up") {
                warnings.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (y.busy) {
                    Section {
                        Text(y.status)
                        LinearProgressIndicator(progress = { y.progress }, modifier = Modifier.fillMaxWidth())
                        OutlinedButton(onClick = { YotoService.cancel(ctx) }, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
                    }
                } else {
                    Button(
                        onClick = { YotoService.upload(ctx) },
                        enabled = y.files.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth().height(52.dp)
                    ) {
                        Text(
                            if (tgt == null) "Upload ${y.files.size} tracks to Yoto" else "Add ${y.files.size} tracks to playlist",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                }
                y.message?.let {
                    Text(
                        it,
                        color = if (y.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                    if (!y.success) CopyReportButton()
                }
            }
        }
    }
}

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
                note = e.message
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
                                note = e.message
                            }
                        }
                    }, enabled = glyph.isNotBlank()) { Text("Make") }
                }
                note?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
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
                note = e.message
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
                                        note = e.message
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

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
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
                    lib.playlists.take(40).forEach { p ->
                        if (p.cardId !in lib.info) {
                            runCatching { Yoto.cardInfo(ctx, p.cardId) }.getOrNull()?.let { lib.info[p.cardId] = it }
                            kotlinx.coroutines.delay(100)
                        }
                    }
                }
            } catch (e: Exception) {
                lib.error = e.message
            } finally {
                lib.loading = false
            }
        }
    }
    LaunchedEffect(vm.yotoLoggedIn) {
        if (vm.yotoLoggedIn && lib.playlists.isEmpty()) refresh()
    }

    open?.let { p ->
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
    val selected = remember { mutableStateListOf<String>() }
    var confirmDelete by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var showMerge by remember { mutableStateOf(false) }
    var findText by remember { mutableStateOf("") }
    var replaceText by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf(false) }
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
                scope.launch(Dispatchers.IO) {
                    var failed = 0
                    ids.forEach { id ->
                        val p = lib.playlists.firstOrNull { it.cardId == id } ?: return@forEach
                        val t = if (f.isBlank()) r + p.title else p.title.replace(f, r, ignoreCase = true)
                        if (t != p.title && t.isNotBlank()) runCatching { Yoto.renameCard(ctx, id, t) }.onFailure { failed++ }
                    }
                    selected.clear()
                    if (failed > 0) lib.error = "$failed couldn't be renamed"
                    refresh()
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
                scope.launch(Dispatchers.IO) {
                    runCatching { Yoto.mergeCards(ctx, ids, name) }.onFailure { lib.error = "Couldn't merge: ${it.message}" }
                    selected.clear()
                    deleting = false
                    refresh()
                }
            }
        },
        onDismiss = { showMerge = false }
    )
    if (confirmDelete) androidx.compose.material3.AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete ${selected.size} playlist(s)?") },
        text = { Text("They are removed from your Yoto account. This can't be undone.") },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                deleting = true
                val ids = selected.toList()
                scope.launch(Dispatchers.IO) {
                    var failed = 0
                    ids.forEach { id -> runCatching { Yoto.deleteCard(ctx, id) }.onFailure { failed++ } }
                    selected.clear()
                    deleting = false
                    if (failed > 0) lib.error = "$failed couldn't be deleted"
                    refresh()
                }
            }) { Text("Delete") }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } }
    )

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("My playlists (${lib.playlists.size})", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = { refresh() }, enabled = !lib.loading) {
                Text(if (lib.loading) "Loading…" else "Refresh")
            }
        }
        if (selected.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${selected.size} selected", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                TextButton(onClick = { selected.clear() }) { Text("Clear") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { showRename = true }, enabled = !deleting) { Text("Rename") }
                OutlinedButton(onClick = { showMerge = true }, enabled = !deleting && selected.size >= 2) { Text("Merge") }
                Button(onClick = { confirmDelete = true }, enabled = !deleting) { Text(if (deleting) "Working…" else "Delete") }
            }
        } else {
            if (dupes.isNotEmpty()) OutlinedButton(
                onClick = {
                    // keep the newest of each group, select the older copies
                    dupes.values.forEach { g -> g.drop(1).forEach { selected.add(it.cardId) } }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Select ${dupes.values.sumOf { it.size - 1 }} duplicate(s)") }
            else if (lib.playlists.isNotEmpty()) Text(
                "Press and hold a playlist to select several.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        lib.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(lib.playlists) { p ->
                val isSel = p.cardId in selected
                fun toggle() { if (isSel) selected.remove(p.cardId) else selected.add(p.cardId) }
                Card(
                    Modifier.fillMaxWidth().combinedClickable(
                        onClick = { if (selected.isNotEmpty()) toggle() else open = p },
                        onLongClick = { toggle() }
                    ),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isSel) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        RemoteImage(p.coverUrl, 56.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.title, maxLines = 1, style = MaterialTheme.typography.titleSmall)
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
                                Text(
                                    "${inf.tracks} tracks · $len" + (warn?.let { " · $it" } ?: ""),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (warn != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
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

@Composable
internal fun PlaylistDialog(p: YotoPlaylist, onAdd: () -> Unit, onChanged: () -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tracks by remember { mutableStateOf<List<YotoTrackRow>?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var version by remember { mutableStateOf(0) }
    var working by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf(p.title) }
    var coverUrl by remember { mutableStateOf(p.coverUrl) }
    var confirm by remember { mutableStateOf<YotoTrackRow?>(null) }
    var renameTrack by remember { mutableStateOf<YotoTrackRow?>(null) }
    var renamePlaylist by remember { mutableStateOf(false) }
    var iconTrack by remember { mutableStateOf<YotoTrackRow?>(null) }
    var showAlbums by remember { mutableStateOf(false) }
    var coverMenu by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var askAutoIcons by remember { mutableStateOf(false) }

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
                err = e.message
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
            } catch (e: Exception) {
                err = e.message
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

    confirm?.let { t ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Remove this track?") },
            text = {
                Text(
                    "\"${t.title}\" will be removed from \"$title\". " +
                        "Spool can't undo this, but you can add the audio again later."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    edit { Yoto.removeChapter(ctx, p.cardId, t.key) }
                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } }
        )
    }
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

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.fillMaxWidth(0.96f).fillMaxHeight(0.88f),
            shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp
        ) {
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
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2)
                        Text("Tap the cover to change it", style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { renamePlaylist = true }, enabled = !working) { Text("Rename") }
                }
                if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
                err?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

                val list = tracks
                when {
                    list == null && err == null -> Text("Loading…")
                    list != null && list.isEmpty() -> Text("No tracks in this playlist")
                    list != null -> LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        itemsIndexed(list) { i, t ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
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
                                Box {
                                    TextButton(onClick = { menuFor = t.key }, enabled = !working) { Text("⋮") }
                                    DropdownMenu(expanded = menuFor == t.key, onDismissRequest = { menuFor = null }) {
                                        DropdownMenuItem(
                                            text = { Text("Rename") },
                                            onClick = { menuFor = null; renameTrack = t }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Change icon") },
                                            onClick = { menuFor = null; iconTrack = t }
                                        )
                                        if (i > 0) DropdownMenuItem(
                                            text = { Text("Move up") },
                                            onClick = { menuFor = null; edit { Yoto.moveChapter(ctx, p.cardId, t.key, -1) } }
                                        )
                                        if (i < list.size - 1) DropdownMenuItem(
                                            text = { Text("Move down") },
                                            onClick = { menuFor = null; edit { Yoto.moveChapter(ctx, p.cardId, t.key, 1) } }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Remove", color = MaterialTheme.colorScheme.error) },
                                            onClick = { menuFor = null; confirm = t }
                                        )
                                    }
                                }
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
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
            }
        }
    }
}

@Composable
internal fun PickPlaylistDialog(onPick: (YotoPlaylist) -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val lib = YotoLibrary
    LaunchedEffect(Unit) {
        if (lib.playlists.isEmpty()) withContext(Dispatchers.IO) {
            try { lib.playlists = Yoto.myPlaylists(ctx) } catch (e: Exception) { lib.error = e.message }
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
