package com.example.playlistgrab

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Status { Pending, Downloading, Done, Failed }

class TrackRow(val track: TrackInfo) {
    var status by mutableStateOf(Status.Pending)
    var error by mutableStateOf<String?>(null)
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("prefs", 0)

    var link by mutableStateOf("")
    var folder by mutableStateOf(prefs.getString("folder", null)?.let(Uri::parse))
        private set
    var playlistName by mutableStateOf("")
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var running by mutableStateOf(false)
        private set
    val rows = mutableStateListOf<TrackRow>()

    private var job: Job? = null

    fun chooseFolder(uri: Uri) {
        folder = uri
        prefs.edit().putString("folder", uri.toString()).apply()
    }

    fun cancel() { job?.cancel() }

    fun start() {
        val root = folder?.let { DocumentFile.fromTreeUri(getApplication(), it) }
        if (root == null) { message = "Pick a download folder first"; return }
        message = null
        job = viewModelScope.launch {
            running = true
            try {
                val playlist = withContext(Dispatchers.IO) { SpotifyScraper.fetch(httpClient, link) }
                playlistName = playlist.name
                rows.clear()
                rows.addAll(playlist.tracks.map(::TrackRow))
                rows.forEach { row ->
                    ensureActive()
                    row.status = Status.Downloading
                    try {
                        withContext(Dispatchers.IO) { download(row.track, root) }
                        row.status = Status.Done
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        row.status = Status.Pending
                        throw e
                    } catch (e: Exception) {
                        row.status = Status.Failed
                        row.error = e.message
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                message = "Cancelled"
            } catch (e: Exception) {
                message = e.message ?: "Something went wrong"
            } finally {
                running = false
            }
        }
    }

    private fun download(track: TrackInfo, root: DocumentFile) {
        val name = "${track.artist} - ${track.title}".replace(Regex("""[\\/:*?"<>|]"""), "_")
        if (root.findFile("$name.m4a") != null) return // already downloaded

        val ctx = getApplication<Application>()
        val tmp = AudioSource.fetch(ctx, track)
        try {
            val ext = tmp.extension
            val mime = when (ext) {
                "m4a" -> "audio/mp4"
                "webm" -> "audio/webm"
                "opus" -> "audio/ogg"
                else -> "application/octet-stream"
            }
            val file = root.createFile(mime, "$name.$ext") ?: error("Couldn't create file")
            try {
                ctx.contentResolver.openOutputStream(file.uri)!!.use { out ->
                    tmp.inputStream().use { it.copyTo(out) }
                }
            } catch (e: Exception) {
                file.delete() // don't leave partial files behind
                throw e
            }
        } finally {
            tmp.parentFile?.deleteRecursively()
        }
    }
}
