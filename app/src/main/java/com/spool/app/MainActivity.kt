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
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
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
        handleShare(intent)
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

    private fun handleShare(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND) {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.let { vm.link = it }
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

            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Download") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Split") })
                Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("Yoto") })
                Tab(selected = tab == 3, onClick = { tab = 3 }, text = { Text("Library") })
            }

            when (tab) {
                0 -> DownloaderTab(vm) { picker.launch(null) }
                1 -> ChapterTab(vm) { picker.launch(null) }
                2 -> YotoTab(vm)
                else -> LibraryTab(vm) { tab = 2 }
            }
        }
    }
}

@Composable
private fun DownloaderTab(vm: MainViewModel, pickFolder: () -> Unit) {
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
private fun ChapterTab(vm: MainViewModel, pickFolder: () -> Unit) {
    val ctx = LocalContext.current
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

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !s.songMode, onClick = { s.songMode = false },
                enabled = !s.busy, label = { Text("Audiobook") }
            )
            FilterChip(
                selected = s.songMode, onClick = { s.songMode = true },
                enabled = !s.busy, label = { Text("Songs / mix") }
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
            ) { Text(if (s.songMode) "Find tracks" else "Find chapters") }
        }

        s.message?.let {
            Text(
                it,
                color = if (s.splitDone) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            )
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
            y.files.add(YotoFile(displayName(ctx, u).substringBeforeLast('.'), u))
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
    LaunchedEffect(YotoIcons.icons.size, y.files.size) { YotoIcons.autoAssign(y.files) }

    iconTarget?.let { IconPickerDialog(it) { iconTarget = null } }
    if (showAlbums) AlbumDialog(y.title) { showAlbums = false }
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
                            if (y.title.isBlank()) y.title = DownloadState.playlistName
                            val add = DownloadState.saved.map { YotoFile(it.title, it.uri) }
                            y.files.addAll(add)
                            autoCoverFrom(add)
                        },
                        enabled = !y.busy && DownloadState.saved.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Add last downloads (${DownloadState.saved.size})") }
                    OutlinedButton(
                        onClick = {
                            if (y.title.isBlank()) y.title = SplitState.fileName.substringBeforeLast('.')
                            val add = SplitState.saved.map { YotoFile(it.title, it.uri) }
                            y.files.addAll(add)
                            autoCoverFrom(add)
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
                                onClick = { YotoIcons.autoAssign(y.files, overwrite = true) },
                                enabled = !y.busy && YotoIcons.icons.isNotEmpty()
                            ) { Text("Re-match icons") }
                        }
                    }
                }
            }

            items(y.files.toList()) { f ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(40.dp).clickable(enabled = !y.busy) { iconTarget = f }) {
                        RemoteImage(f.iconUrl, 40.dp, crisp = true)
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
private fun IconPickerDialog(file: YotoFile, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf(file.title) }
    var note by remember { mutableStateOf<String?>(null) }
    val upload = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch(Dispatchers.IO) {
            try {
                val (id, url) = Yoto.uploadIcon(
                    ctx, readBytes(ctx, uri), ctx.contentResolver.getType(uri) ?: "image/png",
                    displayName(ctx, uri).substringBeforeLast('.')
                )
                file.iconId = id
                file.iconUrl = url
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
                note?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                LazyVerticalGrid(GridCells.Fixed(4), Modifier.height(320.dp)) {
                    gridItems(results) { ic ->
                        Column(
                            Modifier.clickable {
                                file.iconId = ic.mediaId
                                file.iconUrl = ic.url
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
private fun AlbumDialog(initial: String, onDismiss: () -> Unit) {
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
                                        YotoState.setCover(ImageCache.bytes(a.largeUrl), "image/jpeg")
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
        }) { open = null }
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
private fun PlaylistDialog(p: YotoPlaylist, onAdd: () -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var tracks by remember { mutableStateOf<List<YotoTrackRow>?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var version by remember { mutableStateOf(0) }
    var confirm by remember { mutableStateOf<YotoTrackRow?>(null) }
    var working by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(p.cardId, version) {
        withContext(Dispatchers.IO) {
            try {
                tracks = Yoto.playlistTracks(ctx, p.cardId)
            } catch (e: Exception) {
                err = e.message
            }
        }
    }
    confirm?.let { t ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Remove this track?") },
            text = {
                Text(
                    "\"${t.title}\" will be removed from \"${p.title}\". " +
                        "Spool can't undo this, but you can add the audio again later."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    working = true
                    err = null
                    scope.launch(Dispatchers.IO) {
                        try {
                            Yoto.removeChapter(ctx, p.cardId, t.key)
                            tracks = null
                            version++
                        } catch (e: Exception) {
                            err = e.message
                        } finally {
                            working = false
                        }
                    }
                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } }
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = { TextButton(onClick = onAdd) { Text("Add tracks") } },
        title = { Text(p.title, maxLines = 2) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RemoteImage(p.coverUrl, 96.dp)
                val list = tracks
                when {
                    err != null -> Text(err!!, color = MaterialTheme.colorScheme.error)
                    list == null -> Text("Loading…")
                    list.isEmpty() -> Text("No tracks in this playlist")
                    else -> LazyColumn(Modifier.height(280.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(list) { t ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RemoteImage(t.iconUrl, 32.dp, crisp = true)
                                Spacer(Modifier.width(8.dp))
                                Text(t.title, Modifier.weight(1f), maxLines = 1)
                                Text(
                                    "%d:%02d".format(t.seconds / 60, t.seconds % 60),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                TextButton(onClick = { confirm = t }, enabled = !working) { Text("✕") }
                            }
                        }
                    }
                }
            }
        }
    )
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
