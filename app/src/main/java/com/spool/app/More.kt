package com.spool.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CancellationException

/** Connection checks and retries, so a dropped signal pauses a download instead of failing it. */
object Net {
    /** True on Wi-Fi or another connection that isn't metered. */
    fun unmetered(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return true
        return !cm.isActiveNetworkMetered
    }

    fun wifiOnly(ctx: Context) = ctx.getSharedPreferences("prefs", 0).getBoolean("wifi_only", false)

    fun online(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun <T> retry(
        ctx: Context, cancelled: () -> Boolean, say: (String) -> Unit,
        tries: Int = 4, block: () -> T
    ): T {
        var last: Exception? = null
        for (attempt in 1..tries) {
            if (cancelled()) throw CancellationException("cancelled")
            try {
                return block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e
                if (attempt == tries) break
                var waited = 0
                while (!online(ctx)) {
                    say("Waiting for a connection…")
                    Thread.sleep(3000)
                    waited += 3
                    if (cancelled()) throw CancellationException("cancelled")
                    if (waited > 600) throw e // gave up after 10 minutes
                }
                say("Trying again (${attempt + 1}/$tries)…")
                Thread.sleep(2000L * attempt)
            }
        }
        throw last ?: IllegalStateException("failed")
    }
}

/** A short log of finished uploads, kept on the phone. */
object History {
    class Entry(val time: Long, val title: String, val tracks: Int, val ok: Boolean, val note: String)

    private const val MAX = 30
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("history", 0)

    fun add(ctx: Context, title: String, tracks: Int, ok: Boolean, note: String) {
        val arr = JSONArray(prefs(ctx).getString("items", "[]"))
        val out = JSONArray()
        out.put(
            JSONObject().put("t", System.currentTimeMillis()).put("title", title)
                .put("n", tracks).put("ok", ok).put("note", note.take(300))
        )
        for (i in 0 until minOf(arr.length(), MAX - 1)) out.put(arr.get(i))
        prefs(ctx).edit().putString("items", out.toString()).apply()
    }

    fun all(ctx: Context): List<Entry> {
        val arr = JSONArray(prefs(ctx).getString("items", "[]"))
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Entry(o.optLong("t"), o.optString("title"), o.optInt("n"), o.optBoolean("ok"), o.optString("note"))
        }
    }

    fun clear(ctx: Context) = prefs(ctx).edit().clear().apply()
}

@Composable
internal fun HistoryScreen() {
    val ctx = LocalContext.current
    var items by remember { mutableStateOf(History.all(ctx)) }
    val fmt = remember { SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()) }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (items.isEmpty()) Hint("Nothing yet. Finished uploads show up here.")
        items.forEach { e ->
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            (if (e.ok) "✓ " else "✕ ") + e.title.ifBlank { "Playlist" },
                            Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.titleSmall,
                            color = if (e.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
                        )
                        Text(fmt.format(Date(e.time)), style = MaterialTheme.typography.bodySmall)
                    }
                    Hint("${e.tracks} tracks")
                    if (!e.ok && e.note.isNotBlank()) Text(
                        e.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
        if (items.any { !it.ok }) CopyReportButton()
        if (items.isNotEmpty()) TextButton(onClick = { History.clear(ctx); items = emptyList() }) { Text("Clear history") }
    }
}

/** Plays one track at a time in the review screen, optionally just the trimmed part. */
class TrackPlayer(private val ctx: Context) {
    companion object {
        private var shared: TrackPlayer? = null
        /** One player for the whole app, so playback carries on while you move between tabs. */
        fun get(ctx: Context): TrackPlayer = shared ?: TrackPlayer(ctx.applicationContext).also { shared = it }
    }
    var title by mutableStateOf("")
    var paused by mutableStateOf(false)
    var positionMs by mutableStateOf(0)
    var durationMs by mutableStateOf(0)
    var current by mutableStateOf<YotoFile?>(null)

    private val ticker = object : Runnable {
        override fun run() {
            val m = mp ?: return
            runCatching { positionMs = m.currentPosition; durationMs = m.duration.coerceAtLeast(0) }
            handler.postDelayed(this, 500)
        }
    }

    fun seekTo(ms: Int) {
        runCatching { mp?.seekTo(ms); positionMs = ms }
    }

    fun pauseResume() {
        val m = mp ?: return
        runCatching {
            if (m.isPlaying) { m.pause(); paused = true } else { m.start(); paused = false }
        }
    }
    private var mp: android.media.MediaPlayer? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    fun toggle(f: YotoFile, startMs: Int, endMs: Int?) {
        val wasThis = current === f
        stop()
        if (wasThis) return
        try {
            val m = android.media.MediaPlayer()
            m.setDataSource(ctx, f.uri)
            m.setOnPreparedListener {
                it.seekTo(startMs)
                it.start()
                handler.post(ticker)
                if (endMs != null && endMs > startMs) handler.postDelayed({ stop() }, (endMs - startMs).toLong())
            }
            m.setOnCompletionListener { stop() }
            m.setOnErrorListener { _, _, _ -> stop(); true }
            m.prepareAsync()
            mp = m
            title = f.title
            current = f
        } catch (_: Exception) {
            stop()
        }
    }

    /** Plays a streamed track (Library). Tapping the same key again stops it. */
    var playingKey by mutableStateOf<String?>(null)

    fun toggleUrl(key: String, url: String, label: String = "") {
        val wasThis = playingKey == key
        stop()
        if (wasThis) return
        try {
            val m = android.media.MediaPlayer()
            m.setDataSource(url)
            m.setOnPreparedListener { it.start(); handler.post(ticker) }
            m.setOnCompletionListener { stop() }
            m.setOnErrorListener { _, _, _ -> stop(); true }
            m.prepareAsync()
            mp = m
            title = label
            playingKey = key
        } catch (_: Exception) {
            stop()
        }
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        runCatching { mp?.release() }
        mp = null
        current = null
        playingKey = null
        title = ""
        paused = false
        positionMs = 0
        durationMs = 0
    }
}

/** Turns technical exceptions into a short message with a next step. */
object Friendly {
    fun of(e: Throwable?, fallback: String = "Something went wrong. Try again."): String {
        if (e == null) return fallback
        val raw = e.message.orEmpty()
        val m = raw.lowercase()
        return when {
            e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.SocketTimeoutException ||
                "unable to resolve host" in m || "timed out" in m || "failed to connect" in m ->
                "Can't reach the site. Check your internet connection and try again."
            "private video" in m || "video unavailable" in m || "this video is not available" in m || "has been removed" in m ->
                "That video is private or no longer available."
            "unsupported url" in m -> "Spool can't read that kind of link."
            "unable to extract" in m || "nsig" in m || "signature extraction" in m || "requested format is not available" in m ||
                ("http error 403" in m && ("youtube" in m || "googlevideo" in m)) ->
                "YouTube changed how it works, so the downloader needs an update. Spool is fetching one. Try again in a minute, or check Settings, YouTube downloader."
            "sign in to confirm" in m || "confirm you" in m && "bot" in m -> "YouTube asked for a sign-in. Try again later, or try a different link."
            "no space left" in m || "enospc" in m -> "Your phone is out of storage. Free some space and try again."
            Regex("\\b(401|403)\\b").containsMatchIn(m) && "yoto" in m || "unauthorized" in m ->
                "Yoto needs you to log in again. Open Settings and tap Log in."
            Regex("\\b404\\b").containsMatchIn(m) || "not found" in m -> "That link isn't available any more."
            Regex("\\b429\\b").containsMatchIn(m) || "too many requests" in m -> "Too many requests. Wait a minute and try again."
            Regex("\\b5\\d\\d\\b").containsMatchIn(m) -> "The site is having problems. Try again in a little while."
            raw.isBlank() -> fallback
            else -> raw.lineSequence().first().removePrefix("ERROR: ").replace(Regex("^\\[[a-z:]+\\]\\s*"), "").take(140)
        }
    }
}

/** Links already turned into playlists, so a repeat can be flagged before it starts. */
object Spooled {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("spooled", 0)
    private fun key(link: String) = link.trim().removeSuffix("/")

    fun whenAdded(ctx: Context, link: String): Long? =
        prefs(ctx).getLong(key(link), 0L).takeIf { it > 0 }

    fun record(ctx: Context, links: List<String>) {
        val e = prefs(ctx).edit()
        val now = System.currentTimeMillis()
        links.filter { it.startsWith("http") }.forEach { e.putLong(key(it), now) }
        e.apply()
    }
}

/** Whether the phone has a network connection right now. */
object LiveNet {
    var online by mutableStateOf(true)
    private var started = false

    fun start(ctx: Context) {
        if (started) return
        started = true
        val cm = ctx.applicationContext.getSystemService(android.net.ConnectivityManager::class.java) ?: return
        online = cm.getNetworkCapabilities(cm.activeNetwork)
            ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        runCatching {
            cm.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) { online = true }
                override fun onLost(network: android.net.Network) { online = false }
            })
        }
    }
}


/** Removes leftovers from downloads and conversions that are over a day old. */
object Cleanup {
    private val DIRS = listOf("dl", "follow", "spool", "processed", "updates", "labels")

    fun run(ctx: Context) {
        if (SpoolState.busy || YotoState.busy) return
        val cutoff = System.currentTimeMillis() - 24 * 3600_000L
        DIRS.forEach { name ->
            val dir = java.io.File(ctx.cacheDir, name)
            dir.listFiles()?.forEach { f -> if (f.lastModified() < cutoff) runCatching { f.deleteRecursively() } }
        }
    }
}
