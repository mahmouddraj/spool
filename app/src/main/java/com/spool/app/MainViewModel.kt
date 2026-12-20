package com.spool.app

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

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

    /** True when a shared link started this download, so we should offer to send it to Yoto afterwards. */
    var offerYoto by mutableStateOf(false)

    /** A link shared into Spool from another app: start downloading straight away. */
    fun shared(text: String) {
        link = text
        if (folder != null && !DownloadState.running) {
            start()
            offerYoto = true
        } else if (folder == null) {
            DownloadState.message = "Pick a download folder, then tap Download"
        }
    }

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
        offerYoto = false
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

    // ---- Yoto login ----

    var yotoClientId by mutableStateOf(Yoto.clientId(app))
    var yotoLoggedIn by mutableStateOf(Yoto.isLoggedIn(app))
        private set
    var yotoNote by mutableStateOf<String?>(null)
        private set

    fun yotoLogin() {
        if (yotoClientId.isBlank()) {
            yotoNote = "Enter your Yoto client ID first"
            return
        }
        Yoto.setClientId(getApplication(), yotoClientId.trim())
        yotoNote = null
        getApplication<Application>().startActivity(Yoto.loginIntent(getApplication()))
    }

    fun yotoCallback(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                Yoto.handleCallback(getApplication(), uri)
                yotoLoggedIn = true
                yotoNote = "Logged in to Yoto"
            } catch (e: Exception) {
                yotoNote = e.message ?: "Yoto login failed"
            }
        }
    }

    fun yotoLogout() {
        Yoto.logout(getApplication())
        yotoLoggedIn = false
    }
}
