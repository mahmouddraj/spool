package com.spool.app

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** UI state: Yoto login and links shared into the app. */
class MainViewModel(app: Application) : AndroidViewModel(app) {
    /** A link shared into Spool from another app: open the Spool tab with it filled in. */
    var pendingSpool by mutableStateOf(false)
    var pendingTab by mutableStateOf(-1)

    fun shared(text: String) {
        SpoolState.link = text
        SpoolState.fileUri = null
        pendingSpool = true
    }

    // ---- Yoto login ----

    var yotoClientId by mutableStateOf(Yoto.clientId(app))
    var yotoLoggedIn by mutableStateOf(Yoto.isLoggedIn(app))
        private set
    var yotoNote by mutableStateOf<String?>(null)
        private set

    fun yotoLogin() {
        if (yotoClientId.isBlank()) {
            yotoNote = "Add your Yoto client ID under Advanced first"
            return
        }
        if (yotoClientId.trim() != BuildConfig.YOTO_CLIENT_ID) Yoto.setClientId(getApplication(), yotoClientId.trim())
        yotoNote = null
        getApplication<Application>().startActivity(Yoto.loginIntent(getApplication()))
    }

    fun yotoCallback(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                Yoto.handleCallback(getApplication(), uri)
                yotoLoggedIn = true
                Yoto.expired = false
                yotoNote = "Logged in to Yoto"
            } catch (e: Exception) {
                yotoNote = Friendly.of(e, "Yoto login failed")
            }
        }
    }

    fun yotoLogout() {
        Yoto.logout(getApplication())
        yotoLoggedIn = false
    }
}
