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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleShare(intent, savedInstanceState == null)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        setContent { MaterialTheme { Screen(vm) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    private fun handleShare(intent: Intent?, fresh: Boolean = true) {
        if (intent?.action == Intent.ACTION_SEND && fresh) {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.let {
                vm.shared(it)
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

@Composable
private fun Screen(vm: MainViewModel) {
    var tab by remember { mutableIntStateOf(0) }
    val uctx = LocalContext.current
    val uscope = rememberCoroutineScope()
    var update by remember { mutableStateOf<Updater.Release?>(null) }
    var updProgress by remember { mutableStateOf<Int?>(null) }
    var updError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { try { update = Updater.check(uctx) } catch (_: Exception) { } }
    }
    update?.let { r ->
        AlertDialog(
            onDismissRequest = { if (updProgress == null) update = null },
            title = { Text("Update available") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(r.title.ifBlank { "A new version of Spool is ready." })
                    updProgress?.let { Text("Downloading… $it%") }
                    updError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(enabled = updProgress == null, onClick = {
                    updError = null
                    updProgress = 0
                    uscope.launch(Dispatchers.IO) {
                        try {
                            val f = Updater.download(uctx, r) { updProgress = it }
                            updProgress = null
                            if (Updater.install(uctx, f)) update = null
                            else updError = "Allow installs from Spool, then tap Update again."
                        } catch (e: Exception) {
                            updProgress = null
                            updError = e.message ?: "Update failed"
                        }
                    }
                }) { Text("Update") }
            },
            dismissButton = {
                TextButton(enabled = updProgress == null, onClick = { update = null }) { Text("Later") }
            }
        )
    }
    LaunchedEffect(vm.pendingSpool) {
        if (vm.pendingSpool) {
            tab = 0
            vm.pendingSpool = false
        }
    }
    var showOffer by remember { mutableStateOf(false) }
    var offerPick by remember { mutableStateOf(false) }
    LaunchedEffect(vm.running) {
        if (!vm.running && vm.offerYoto) {
            vm.offerYoto = false
            if (DownloadState.saved.isNotEmpty()) showOffer = true
        }
    }
    fun stageDownloads() =
        stageForYoto(uctx, uscope, DownloadState.saved.toList(), DownloadState.playlistName)
    if (showOffer) {
        AlertDialog(
            onDismissRequest = { showOffer = false },
            title = { Text("Send to Yoto?") },
            text = { Text("${DownloadState.saved.size} tracks downloaded.") },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = {
                        showOffer = false
                        YotoState.target = null
                        stageDownloads()
                        tab = 3
                    }) { Text("New playlist") }
                    TextButton(onClick = { showOffer = false; offerPick = true }) { Text("Add to existing playlist") }
                    TextButton(onClick = { showOffer = false }) { Text("Not now") }
                }
            }
        )
    }
    if (offerPick) {
        PickPlaylistDialog(onPick = {
            YotoState.target = it
            offerPick = false
            stageDownloads()
            tab = 3
        }) { offerPick = false }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val ctx = vm.getApplication<android.app.Application>()
            ctx.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            vm.chooseFolder(uri)
        }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.statusBarsPadding().navigationBarsPadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Spool", style = MaterialTheme.typography.headlineSmall)
            Text("Build ${Updater.installedCode(uctx)}", style = MaterialTheme.typography.bodySmall)

            ScrollableTabRow(selectedTabIndex = tab, edgePadding = 0.dp) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Spool") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Download") })
                Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("Split") })
                Tab(selected = tab == 3, onClick = { tab = 3 }, text = { Text("Yoto") })
                Tab(selected = tab == 4, onClick = { tab = 4 }, text = { Text("Library") })
            }

            when (tab) {
                0 -> SpoolTab(vm) { tab = 3 }
                1 -> DownloaderTab(vm, { picker.launch(null) }, { tab = 3 })
                2 -> ChapterTab(vm, { picker.launch(null) }, { tab = 3 })
                3 -> YotoTab(vm)
                else -> LibraryTab(vm) { tab = 3 }
            }
        }
    }
}

@Composable
private fun SpoolTab(vm: MainViewModel, goToYoto: () -> Unit) {
    val ctx = LocalContext.current
    val s = SpoolState
    val y = YotoState
    var showPick by remember { mutableStateOf(false) }
    val working = s.busy || y.busy

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
            }
            s.fileUri = uri
            s.fileName = displayName(ctx, uri)
            s.link = ""
        }
    }
    if (showPick) PickPlaylistDialog(onPick = { y.target = it; showPick = false }) { showPick = false }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!vm.yotoLoggedIn) {
                    Text("Log in to Yoto first.", color = MaterialTheme.colorScheme.error)
                    OutlinedButton(onClick = goToYoto, modifier = Modifier.fillMaxWidth()) { Text("Go to Yoto login") }
                }
                OutlinedTextField(
                    value = s.link,
                    onValueChange = { s.link = it; if (it.isNotBlank()) s.fileUri = null },
                    label = { Text("Spotify or YouTube link") },
                    singleLine = true, enabled = !working,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = { filePicker.launch(arrayOf("audio/*", "application/octet-stream")) },
                    enabled = !working, modifier = Modifier.fillMaxWidth()
                ) { Text(if (s.fileUri == null) "Or choose an MP3 / M4B / M4A file" else s.fileName, maxLines = 1) }

                Text("Playlist", style = MaterialTheme.typography.titleSmall)
                val target = y.target
                if (target == null) {
                    OutlinedTextField(
                        value = s.title, onValueChange = { s.title = it },
                        label = { Text("New playlist title (optional)") }, singleLine = true,
                        enabled = !working, modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(onClick = { showPick = true }, enabled = !working) { Text("Add to an existing playlist instead") }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Adding to: ${target.title}", Modifier.weight(1f))
                        TextButton(onClick = { y.target = null }, enabled = !working) { Text("New instead") }
                    }
                }

                Text("Split into tracks", style = MaterialTheme.typography.titleSmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Auto", "Songs", "Fixed length", "Don't split").forEachIndexed { i, label ->
                        FilterChip(
                            selected = s.splitMode == i, onClick = { s.splitMode = i },
                            enabled = !working, label = { Text(label) }
                        )
                    }
                }
                Text(
                    when (s.splitMode) {
                        0 -> "Uses chapter markers in the file if it has them, otherwise listens for \"Chapter 3\" or \"Part Two\" (English). Audio under 20 minutes stays as one track."
                        1 -> "Splits one long recording into songs at the silences between them."
                        2 -> "Cuts every ${s.chunkMinutes.toInt()} minutes."
                        else -> "Keeps it as one track. Anything over 58 minutes is still cut up, because Yoto allows 60 minutes per track."
                    } + " Spotify playlists and albums are already separate tracks, so they are never split.",
                    style = MaterialTheme.typography.bodySmall
                )
                if (s.splitMode == 2) {
                    Slider(
                        value = s.chunkMinutes, onValueChange = { s.chunkMinutes = it.toInt().toFloat() },
                        valueRange = 1f..60f, steps = 58, enabled = !working
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Even out volume", Modifier.weight(1f))
                    Switch(checked = s.normalize, onCheckedChange = { s.normalize = it }, enabled = !working)
                }
                Text(
                    "Trim and fade options on the Yoto tab apply here too. Spooling replaces any tracks waiting on the Yoto tab.",
                    style = MaterialTheme.typography.bodySmall
                )

                when {
                    s.busy -> {
                        Text(s.status)
                        LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
                        Button(onClick = { SpoolService.cancel(ctx) }, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
                    }
                    y.busy -> {
                        Text(y.status)
                        LinearProgressIndicator(progress = { y.progress }, modifier = Modifier.fillMaxWidth())
                        Button(onClick = { YotoService.cancel(ctx) }, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
                    }
                    else -> Button(
                        onClick = { SpoolService.start(ctx) },
                        enabled = vm.yotoLoggedIn && (s.link.isNotBlank() || s.fileUri != null),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Spool it") }
                }
                s.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (!working) y.message?.let {
                    Text(
                        it,
                        color = if (y.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

/** Puts files on the Yoto tab, skipping ones already there, and grabs cover art from the first. */
private fun stageForYoto(ctx: Context, scope: CoroutineScope, src: List<YotoFile>, defaultTitle: String) {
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
private fun DownloaderTab(vm: MainViewModel, pickFolder: () -> Unit, goToYoto: () -> Unit) {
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

private fun displayName(ctx: Context, uri: Uri): String =
    ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "audiobook"

private fun timeLabel(us: Long): String {
    val total = us / 1_000_000
    return "%d:%02d:%02d".format(total / 3600, (total / 60) % 60, total % 60)
}

@Composable
private fun ChapterTab(vm: MainViewModel, pickFolder: () -> Unit, goToYoto: () -> Unit) {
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

private fun readBytes(ctx: Context, uri: Uri): ByteArray =
    ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }

@Composable
private fun YotoTab(vm: MainViewModel) {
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

    // Load Yoto's icon library once logged in, and give new tracks a matching icon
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
    LaunchedEffect(Unit) { y.loadOptions(ctx) }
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

    fun autoCoverFrom(files: List<YotoFile>) {
        if (y.coverBytes == null && files.isNotEmpty()) scope.launch(Dispatchers.IO) {
            ImageCache.embeddedArt(ctx, files.first().uri)?.let { runCatching { y.setCover(it, "image/jpeg") } }
        }
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!vm.yotoLoggedIn) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = vm.yotoClientId,
                        onValueChange = { vm.yotoClientId = it },
                        label = { Text("Yoto client ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(onClick = vm::yotoLogin, modifier = Modifier.fillMaxWidth()) { Text("Log in with Yoto") }
                    Text(
                        "Get a client ID at dashboard.yoto.dev and add ${Yoto.REDIRECT} as an allowed callback URL.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    vm.yotoNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        } else {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Logged in to Yoto", Modifier.weight(1f))
                        TextButton(onClick = vm::yotoLogout) { Text("Log out") }
                    }
                    vm.yotoNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    val target = y.target
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (target == null) "Creating a new playlist" else "Adding to: ${target.title}",
                            Modifier.weight(1f)
                        )
                        if (target == null) {
                            TextButton(onClick = { showPick = true }, enabled = !y.busy) { Text("Add to existing") }
                        } else {
                            TextButton(onClick = { y.target = null }, enabled = !y.busy) { Text("New instead") }
                        }
                    }
                    if (target == null) OutlinedTextField(
                        value = y.title, onValueChange = { y.title = it },
                        label = { Text("Playlist title") }, singleLine = true,
                        enabled = !y.busy, modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = { picker.launch(arrayOf("audio/*")) },
                        enabled = !y.busy, modifier = Modifier.fillMaxWidth()
                    ) { Text("Add audio files") }
                    OutlinedButton(
                        onClick = {
                            stageForYoto(ctx, scope, DownloadState.saved.toList(), DownloadState.playlistName)
                        },
                        enabled = !y.busy && DownloadState.saved.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Add last downloads (${DownloadState.saved.size})") }
                    OutlinedButton(
                        onClick = {
                            stageForYoto(ctx, scope, SplitState.saved.toList(), SplitState.fileName.substringBeforeLast('.'))
                        },
                        enabled = !y.busy && SplitState.saved.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Add last split tracks (${SplitState.saved.size})") }
                }
            }

            // ---- cover art (new playlists only) ----
            if (y.target == null) item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Cover art", style = MaterialTheme.typography.titleSmall)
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
                            OutlinedButton(
                                onClick = { coverPicker.launch(arrayOf("image/*")) },
                                enabled = !y.busy
                            ) { Text("Choose image") }
                            OutlinedButton(
                                onClick = { showAlbums = true },
                                enabled = !y.busy
                            ) { Text("Search album art") }
                            Row {
                                TextButton(
                                    onClick = { autoCoverFrom(y.files.toList()) },
                                    enabled = !y.busy && y.files.isNotEmpty()
                                ) { Text("From track") }
                                TextButton(
                                    onClick = { y.clearCover() },
                                    enabled = !y.busy && y.coverPreview != null
                                ) { Text("Clear") }
                            }
                        }
                    }
                    coverNote?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            }

            // ---- audio options ----
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Audio options", style = MaterialTheme.typography.titleSmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Even out volume", Modifier.weight(1f))
                        Switch(
                            checked = y.evenVolume,
                            onCheckedChange = { y.evenVolume = it; y.saveOptions(ctx) },
                            enabled = !y.busy
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Trim silence at start and end", Modifier.weight(1f))
                        Switch(
                            checked = y.trimSilence,
                            onCheckedChange = { y.trimSilence = it; y.saveOptions(ctx) },
                            enabled = !y.busy
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Fade out", Modifier.weight(1f))
                        listOf(0f to "Off", 2f to "2 s", 5f to "5 s").forEach { (v, label) ->
                            FilterChip(
                                selected = y.fadeOutSec == v,
                                onClick = { y.fadeOutSec = v; y.saveOptions(ctx) },
                                enabled = !y.busy, label = { Text(label) }
                            )
                        }
                    }
                    Text("Icon when no picture fits the title", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Music note", "Number", "Letter").forEachIndexed { i, label ->
                            FilterChip(
                                selected = y.iconFallback == i,
                                onClick = { y.iconFallback = i; y.saveOptions(ctx) },
                                enabled = !y.busy, label = { Text(label) }
                            )
                        }
                    }
                    if (y.trimSilence || y.fadeOutSec > 0f) {
                        Text(
                            "Trim and fade re-encode each track before upload, so it takes longer.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            if (dupes.isNotEmpty() && tgt != null) item {
                Column {
                    Text(
                        "Already in \"${tgt.title}\": " + dupes.take(3).joinToString(", ") { "\"${it.title}\"" } +
                            if (dupes.size > 3) " and ${dupes.size - 3} more" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    TextButton(onClick = { y.files.removeAll(dupes) }, enabled = !y.busy) {
                        Text("Remove ${dupes.size} duplicate${if (dupes.size == 1) "" else "s"}")
                    }
                }
            }
            if (warnings.isNotEmpty()) item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    warnings.forEach {
                        Text("Warning: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            // ---- upload ----
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (y.busy) {
                        Text(y.status)
                        LinearProgressIndicator(progress = { y.progress }, modifier = Modifier.fillMaxWidth())
                        Button(onClick = { YotoService.cancel(ctx) }, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
                    } else {
                        Button(
                            onClick = { YotoService.upload(ctx) },
                            enabled = y.files.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(if (y.target == null) "Upload ${y.files.size} tracks to Yoto" else "Add ${y.files.size} tracks to playlist") }
                    }
                    y.message?.let {
                        Text(
                            it,
                            color = if (y.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                        )
                    }
                    if (y.files.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Tap an icon to change it", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            TextButton(
                                onClick = { YotoIcons.autoAssign(y.files, overwrite = true, numberOffset = existing.size) },
                                enabled = !y.busy && YotoIcons.icons.isNotEmpty()
                            ) { Text("Re-match icons") }
                        }
                    }
                }
            }

            items(y.files.toList()) { f ->
                Row(verticalAlignment = Alignment.CenterVertically) {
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
        }
    }
}

@Composable
private fun IconPickerDialog(initialQuery: String, onPicked: (String, String) -> Unit, onDismiss: () -> Unit) {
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
private fun AlbumDialog(initial: String, onPicked: (ByteArray) -> Unit, onDismiss: () -> Unit) {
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

@Composable
private fun LibraryTab(vm: MainViewModel, goToYoto: () -> Unit) {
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
        Text("Log in on the Yoto tab to see your playlists.")
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("My playlists (${lib.playlists.size})", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = { refresh() }, enabled = !lib.loading) {
                Text(if (lib.loading) "Loading…" else "Refresh")
            }
        }
        lib.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(lib.playlists) { p ->
                Row(
                    Modifier.fillMaxWidth().clickable { open = p }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RemoteImage(p.coverUrl, 56.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p.title, maxLines = 1)
                        Text(
                            "Updated ${p.updatedAt.take(10)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TextPromptDialog(title: String, initial: String, onDone: (String) -> Unit, onDismiss: () -> Unit) {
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
private fun PlaylistDialog(p: YotoPlaylist, onAdd: () -> Unit, onChanged: () -> Unit, onDismiss: () -> Unit) {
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
private fun PickPlaylistDialog(onPick: (YotoPlaylist) -> Unit, onDismiss: () -> Unit) {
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
