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
/** Minutes after which a preview stops by itself. 0 means never. Set in Settings. */
object PreviewTimer {
    var minutes by mutableStateOf(15)

    fun load(ctx: Context) { minutes = ctx.getSharedPreferences("prefs", 0).getInt("preview_timer", 15) }

    fun set(ctx: Context, m: Int) {
        minutes = m
        ctx.getSharedPreferences("prefs", 0).edit().putInt("preview_timer", m).apply()
    }
}

class TrackPlayer(private val ctx: Context) {
    var current by mutableStateOf<YotoFile?>(null)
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
                startTimer()
                if (endMs != null && endMs > startMs) handler.postDelayed({ stop() }, (endMs - startMs).toLong())
            }
            m.setOnCompletionListener { stop() }
            m.setOnErrorListener { _, _, _ -> stop(); true }
            m.prepareAsync()
            mp = m
            current = f
        } catch (_: Exception) {
            stop()
        }
    }

    /** Plays a streamed track (Library). Tapping the same key again stops it. */
    var playingKey by mutableStateOf<String?>(null)

    fun toggleUrl(key: String, url: String) {
        val wasThis = playingKey == key
        stop()
        if (wasThis) return
        try {
            val m = android.media.MediaPlayer()
            m.setDataSource(url)
            m.setOnPreparedListener { it.start(); startTimer() }
            m.setOnCompletionListener { stop() }
            m.setOnErrorListener { _, _, _ -> stop(); true }
            m.prepareAsync()
            mp = m
            playingKey = key
        } catch (_: Exception) {
            stop()
        }
    }

    private fun startTimer() {
        PreviewTimer.load(ctx)
        val min = PreviewTimer.minutes
        if (min > 0) handler.postDelayed({ stop() }, min * 60_000L)
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        runCatching { mp?.release() }
        mp = null
        current = null
        playingKey = null
    }
}
