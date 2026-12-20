package com.example.playlistgrab

import android.content.Intent
import android.os.Bundle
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    }
}

@Composable
private fun Screen(vm: MainViewModel) {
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

            OutlinedTextField(
                value = vm.link,
                onValueChange = { vm.link = it },
                label = { Text("Spotify or YouTube link") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedButton(onClick = { picker.launch(null) }, modifier = Modifier.fillMaxWidth()) {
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
}
