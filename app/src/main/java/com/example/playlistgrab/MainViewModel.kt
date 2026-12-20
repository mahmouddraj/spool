package com.example.playlistgrab

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel

/** UI state only. The actual downloading happens in DownloadService so it survives leaving the app. */
class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("prefs", 0)

    var link by mutableStateOf("")
    var folder by mutableStateOf(prefs.getString("folder", null)?.let(Uri::parse))
        private set

    var mp3 by mutableStateOf(prefs.getBoolean("mp3", true))
        private set

    fun toggleMp3(on: Boolean) {
        mp3 = on
        prefs.edit().putBoolean("mp3", on).apply()
    }

    val playlistName get() = DownloadState.playlistName
    val message get() = DownloadState.message
    val running get() = DownloadState.running
    val rows get() = DownloadState.rows

    fun chooseFolder(uri: Uri) {
        folder = uri
        prefs.edit().putString("folder", uri.toString()).apply()
    }

    fun start() {
        val f = folder
        if (f == null) {
            DownloadState.message = "Pick a download folder first"
            return
        }
        if (DownloadState.running) return
        DownloadState.message = null
        DownloadState.running = true
        val intent = Intent(getApplication(), DownloadService::class.java)
            .setAction(DownloadService.ACTION_START)
            .putExtra("link", link)
            .putExtra("folder", f.toString())
            .putExtra("mp3", mp3)
        ContextCompat.startForegroundService(getApplication(), intent)
    }

    fun cancel() {
        getApplication<Application>().startService(
            Intent(getApplication(), DownloadService::class.java).setAction(DownloadService.ACTION_CANCEL)
        )
    }
}
