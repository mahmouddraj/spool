package com.example.playlistgrab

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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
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
            if (it.scheme == "playlistgrab") {
                vm.yotoCallback(it)
                intent.data = null // login codes are single use
            }
        }
    }
}

@Composable
private fun Screen(vm: MainViewModel) {
    var tab by remember { mutableIntStateOf(0) }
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
            Text("PlaylistGrab", style = MaterialTheme.typography.headlineSmall)

            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Downloader") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Splitter") })
                Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("Yoto") })
            }

            when (tab) {
                0 -> DownloaderTab(vm) { picker.launch(null) }
                1 -> ChapterTab(vm) { picker.launch(null) }
                else -> YotoTab(vm)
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

@Composable
private fun YotoTab(vm: MainViewModel) {
    val ctx = LocalContext.current
    val y = YotoState
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { u ->
            try {
                ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
            }
            y.files.add(YotoFile(displayName(ctx, u).substringBeforeLast('.'), u))
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!vm.yotoLoggedIn) {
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
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Logged in to Yoto", Modifier.weight(1f))
                TextButton(onClick = vm::yotoLogout) { Text("Log out") }
            }
        }
        vm.yotoNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

        if (vm.yotoLoggedIn) {
            OutlinedTextField(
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
                    y.files.addAll(DownloadState.saved.map { YotoFile(it.title, it.uri) })
                },
                enabled = !y.busy && DownloadState.saved.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Add last downloads (${DownloadState.saved.size})") }
            OutlinedButton(
                onClick = {
                    if (y.title.isBlank()) y.title = SplitState.fileName.substringBeforeLast('.')
                    y.files.addAll(SplitState.saved.map { YotoFile(it.title, it.uri) })
                },
                enabled = !y.busy && SplitState.saved.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Add last split tracks (${SplitState.saved.size})") }

            if (y.busy) {
                Text(y.status)
                LinearProgressIndicator(progress = { y.progress }, modifier = Modifier.fillMaxWidth())
                Button(onClick = { YotoService.cancel(ctx) }, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
            } else {
                Button(
                    onClick = { YotoService.upload(ctx) },
                    enabled = y.files.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Upload ${y.files.size} tracks to Yoto") }
            }

            y.message?.let {
                Text(
                    it,
                    color = if (y.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
            }

            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(y.files.toList()) { f ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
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
}
