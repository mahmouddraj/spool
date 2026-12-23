package com.spool.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.work.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** A YouTube or Spotify playlist that Spool watches, adding anything new to one Yoto playlist. */
class Follow(
    val id: String, val link: String, val cardId: String, val cardTitle: String,
    val seen: MutableSet<String>, lastRun: Long = 0L, note: String = ""
) {
    var lastRun by mutableStateOf(lastRun)
    var note by mutableStateOf(note)
}

object Follows {
    val list = mutableStateListOf<Follow>()
    private val http = OkHttpClient()
    private const val MAX_PER_RUN = 5

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("follows", 0)
    private val YT = Regex("youtube\\.com|youtu\\.be")

    fun isYoutube(link: String) = YT.containsMatchIn(link)
    private fun isSpotify(link: String) = SpotifyScraper.parseLink(link) != null && link.contains("spotify")
    fun isFeed(link: String) = !isYoutube(link) && !isSpotify(link)
    fun valid(link: String) = link.startsWith("http") &&
        (isYoutube(link) || isFeed(link) || SpotifyScraper.parseLink(link)?.first.let { it == "playlist" || it == "album" })

    fun load(ctx: Context) {
        val arr = JSONArray(prefs(ctx).getString("items", "[]"))
        val items = (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            val seen = o.optJSONArray("seen")?.let { a -> (0 until a.length()).map { i -> a.getString(i) }.toMutableSet() } ?: mutableSetOf()
            Follow(o.getString("id"), o.getString("link"), o.getString("cardId"), o.optString("cardTitle"), seen, o.optLong("last"), o.optString("note"))
        }
        list.clear()
        list.addAll(items)
    }

    fun save(ctx: Context) {
        val arr = JSONArray()
        list.forEach { f ->
            arr.put(
                JSONObject().put("id", f.id).put("link", f.link).put("cardId", f.cardId).put("cardTitle", f.cardTitle)
                    .put("seen", JSONArray(f.seen.toList())).put("last", f.lastRun).put("note", f.note)
            )
        }
        prefs(ctx).edit().putString("items", arr.toString()).apply()
    }

    /** Every item in the source right now, as stable keys. */
    private fun keysNow(ctx: Context, link: String): List<String> =
        if (isYoutube(link)) AudioSource.listPlaylistIds(ctx, link)
        else if (isFeed(link)) WebAudio.feed(link, 300).files.map { it.url }
        else SpotifyScraper.fetch(http, link).tracks.map { "${it.artist}|${it.title}" }

    /** Starts following. Everything already in the source counts as seen, so only new items are added. */
    fun add(ctx: Context, link: String, card: YotoPlaylist) {
        val seen = keysNow(ctx, link).toMutableSet()
        list.add(Follow(System.nanoTime().toString(), link.trim(), card.cardId, card.title, seen))
        save(ctx)
        schedule(ctx)
    }

    fun remove(ctx: Context, f: Follow) {
        list.remove(f)
        save(ctx)
        schedule(ctx)
    }

    /** How often Auto-add checks, in hours. */
    fun hours(ctx: Context): Int = prefs(ctx).getInt("hours", 6)

    fun setHours(ctx: Context, h: Int) {
        prefs(ctx).edit().putInt("hours", h).apply()
        schedule(ctx)
    }

    fun schedule(ctx: Context) {
        val wm = WorkManager.getInstance(ctx)
        if (list.isEmpty()) {
            wm.cancelUniqueWork("follows")
            return
        }
        val req = PeriodicWorkRequestBuilder<FollowWorker>(hours(ctx).toLong(), TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(if (Net.wifiOnly(ctx)) NetworkType.UNMETERED else NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build())
            .build()
        wm.enqueueUniquePeriodicWork("follows", ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    fun checkNow(ctx: Context) {
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            "follows-now", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<FollowWorker>().setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            ).build()
        )
    }

    private const val MAX_US = 58 * 60_000_000L // Yoto allows 60 minutes per track
    private const val PART_US = 55 * 60_000_000L

    /** A long video is cut at its chapters, or into equal parts, so every track fits Yoto's limit. */
    private fun splitLong(ctx: Context, audio: File, title: String = audio.nameWithoutExtension): List<YotoFile> {
        val uri = Uri.fromFile(audio)
        val r = android.media.MediaMetadataRetriever()
        val dur = try {
            r.setDataSource(ctx, uri)
            (r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000L
        } catch (_: Exception) {
            0L
        } finally {
            runCatching { r.release() }
        }
        if (dur <= MAX_US) return listOf(YotoFile(title, uri))

        val starts = ArrayList<Long>()
        val names = ArrayList<String>()
        val chapters = AudioSource.readChapters(audio).filter { it.startUs < dur }
        if (chapters.size >= 2) {
            if (chapters[0].startUs > 3_000_000L) { starts.add(0L); names.add("Intro") }
            chapters.forEachIndexed { i, c ->
                starts.add(if (i == 0 && c.startUs <= 3_000_000L) 0L else c.startUs)
                names.add(c.title.ifBlank { "Chapter ${i + 1}" })
            }
        } else {
            val n = ((dur + PART_US - 1) / PART_US).toInt()
            val len = dur / n
            for (i in 0 until n) { starts.add(i * len); names.add("$title, part ${i + 1}") }
        }

        class Seg(val a: Long, val b: Long, val name: String)
        val segs = ArrayList<Seg>()
        for (i in starts.indices) {
            val a = starts[i]
            val b = if (i + 1 < starts.size) starts[i + 1] else dur
            if (b - a > MAX_US) {
                val k = ((b - a + PART_US - 1) / PART_US).toInt()
                val part = (b - a) / k
                for (j in 0 until k) segs.add(Seg(a + j * part, if (j == k - 1) b else a + (j + 1) * part, "${names[i]}, part ${j + 1}"))
            } else segs.add(Seg(a, b, names[i]))
        }

        val dir = audio.parentFile ?: return listOf(YotoFile(title, uri))
        val out = ArrayList<YotoFile>()
        for ((i, g) in segs.withIndex()) {
            val tmp = File(dir, "segment.tmp")
            val ext = ChapterEngine.cutSegment(ctx, uri, g.a, g.b, tmp)
            val dest = File(dir, "%02d - %s.%s".format(i + 1, g.name.replace(Regex("""[\\/:*?"<>|]"""), "_"), ext))
            tmp.renameTo(dest)
            out.add(YotoFile(g.name, Uri.fromFile(dest)))
        }
        return out
    }

    /** Downloads and uploads anything new for one follow. Returns how many tracks were added. */
    private fun runFeed(ctx: Context, f: Follow, cancelled: () -> Boolean): Int {
        val item = WebAudio.feed(f.link, 300)
        val fresh = item.files.filter { it.url !in f.seen }.take(MAX_PER_RUN).reversed() // oldest first
        if (fresh.isEmpty()) return 0
        val dir = File(ctx.cacheDir, "follow/${System.nanoTime()}").apply { mkdirs() }
        val files = ArrayList<YotoFile>()
        val done = ArrayList<String>()
        try {
            for ((i, t) in fresh.withIndex()) {
                if (cancelled()) break
                try {
                    val dest = File(dir, "%02d.%s".format(i + 1, t.ext))
                    WebAudio.download(t.url, dest, cancelled)
                    files.addAll(splitLong(ctx, dest, t.title))
                    done.add(t.url)
                } catch (e: java.util.concurrent.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Diag.error("follow episode", e)
                }
            }
            if (files.isEmpty()) return 0
            if (ctx.getSharedPreferences("spool_prefs", 0).getBoolean("clean_titles", true)) TitleClean.apply(files)
            runCatching { YotoIcons.load(ctx) }
            val offset = runCatching { Yoto.playlistTracks(ctx, f.cardId).size }.getOrDefault(0)
            YotoIcons.autoAssign(files, numberOffset = offset)
            Yoto.appendTracks(ctx, f.cardId, files, cancelled) { _, _ -> }
            f.seen.addAll(done)
            YotoLibrary.playlists = emptyList()
        } finally {
            dir.deleteRecursively()
        }
        return files.size
    }

    fun run(ctx: Context, f: Follow, cancelled: () -> Boolean): Int {
        if (isFeed(f.link)) return runFeed(ctx, f, cancelled)
        val now = keysNow(ctx, f.link)
        val fresh = now.filter { it !in f.seen }.take(MAX_PER_RUN)
        if (fresh.isEmpty()) return 0

        val files = ArrayList<YotoFile>()
        val done = ArrayList<String>()
        val temp = ArrayList<File>()
        for (key in fresh) {
            if (cancelled()) break
            try {
                val audio = if (isYoutube(f.link)) {
                    AudioSource.fetchUrl(ctx, "https://www.youtube.com/watch?v=$key", true)
                } else {
                    val (artist, title) = key.split("|", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                    AudioSource.fetch(ctx, TrackInfo(title, artist), true)
                }
                temp.add(audio)
                if (isYoutube(f.link)) files.addAll(splitLong(ctx, audio))
                else files.add(YotoFile(key.substringAfter("|"), Uri.fromFile(audio)))
                done.add(key)
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.error("follow download", e)
            }
        }
        if (files.isEmpty()) return 0
        if (ctx.getSharedPreferences("spool_prefs", 0).getBoolean("clean_titles", true)) TitleClean.apply(files)
        try {
            runCatching { YotoIcons.load(ctx) }
            val offset = runCatching { Yoto.playlistTracks(ctx, f.cardId).size }.getOrDefault(0)
            YotoIcons.autoAssign(files, numberOffset = offset)
            Yoto.appendTracks(ctx, f.cardId, files, cancelled) { _, _ -> }
            f.seen.addAll(done)
            YotoLibrary.playlists = emptyList()
        } finally {
            temp.forEach { it.parentFile?.deleteRecursively() }
        }
        return files.size
    }
}

class FollowWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val ctx = applicationContext
        if (!Yoto.isLoggedIn(ctx)) {
            if (Yoto.expired) notify(ctx, "Your Yoto login expired. Open Spool and tap Reconnect so Auto-add can carry on.")
            return Result.success()
        }
        // Don't compete with something the person is doing right now
        if (YotoState.busy || SpoolState.busy) return Result.retry()
        Follows.load(ctx)
        YotoState.loadOptions(ctx)
        for (f in Follows.list.toList()) {
            if (isStopped) break
            try {
                val n = Follows.run(ctx, f) { isStopped }
                f.note = if (n > 0) "Added $n new track(s)" else "Nothing new"
                if (n > 0) {
                    notify(ctx, "Added $n new track(s) to \"${f.cardTitle}\"")
                    History.add(ctx, f.cardTitle, n, true, "Auto-added from a followed playlist")
                }
            } catch (e: Exception) {
                Diag.error("follow", e)
                f.note = "Couldn't check: ${e.message?.take(120)}"
            }
            f.lastRun = System.currentTimeMillis()
        }
        Follows.save(ctx)
        if (Yoto.expired) notify(ctx, "Your Yoto login expired. Open Spool and tap Reconnect so Auto-add can carry on.")
        return Result.success()
    }

    private fun notify(ctx: Context, text: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("follow", "New episodes", NotificationManager.IMPORTANCE_DEFAULT))
        nm.notify(
            (System.currentTimeMillis() % 100000).toInt() + 100,
            NotificationCompat.Builder(ctx, "follow")
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Spool").setContentText(text).setAutoCancel(true).build()
        )
    }
}

@Composable
internal fun FollowScreen(vm: MainViewModel, goToSpool: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var link by remember { mutableStateOf("") }
    var card by remember { mutableStateOf<YotoPlaylist?>(null) }
    var pick by remember { mutableStateOf(false) }
    var findPodcast by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val fmt = remember { SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()) }

    var eq by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Triple<String, WebAudio.Item, WebAudio.Track>>?>(null) }
    var searching by remember { mutableStateOf(false) }
    val feeds = remember { java.util.concurrent.ConcurrentHashMap<String, WebAudio.Item>() }
    fun searchShows() {
        val words = eq.lowercase().split(' ').filter { it.isNotBlank() }
        if (words.isEmpty() || searching) return
        searching = true
        scope.launch {
            found = withContext(Dispatchers.IO) {
                coroutineScope {
                    Follows.list.filter { Follows.isFeed(it.link) }.map { f ->
                        async { runCatching { feeds[f.link] ?: WebAudio.feed(f.link, 200).also { feeds[f.link] = it } }.getOrNull() }
                    }.awaitAll().filterNotNull().flatMap { show ->
                        show.files.filter { t -> val hay = (show.title + " " + t.title).lowercase(); words.all { it in hay } }.map { Triple(show.title, show, it) }
                    }
                }.take(40)
            }
            searching = false
        }
    }

    LaunchedEffect(Unit) { Follows.load(ctx) }
    if (findPodcast) SearchDialog(onLink = {}, onItem = { _, _ -> }, onDismiss = { findPodcast = false }, onFeed = { link = it })
    if (pick) PickPlaylistDialog(onPick = { card = it; pick = false }) { pick = false }

    if (!vm.yotoLoggedIn) {
        NeedYoto {}
        return
    }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Hint(
            "Follow a YouTube playlist, Spotify playlist or podcast and Spool adds new items to a Yoto playlist for you, " +
                "checking on a schedule you choose below. It needs your phone on, with battery saving not blocking Spool."
        )
        Section("Follow a playlist") {
            OutlinedTextField(
                value = link, onValueChange = { link = it }, singleLine = true,
                label = { Text("YouTube, Spotify or podcast feed link") },
                trailingIcon = { TextButton(onClick = { clipboard.getText()?.text?.let { link = it } }) { Text("Paste") } },
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedButton(onClick = { findPodcast = true }, modifier = Modifier.fillMaxWidth()) { Text("Find a podcast") }
            OutlinedButton(onClick = { pick = true }, modifier = Modifier.fillMaxWidth()) {
                Text(card?.let { "Adds to: ${it.title}" } ?: "Choose the Yoto playlist", maxLines = 1)
            }
            Button(
                onClick = {
                    val c = card ?: return@Button
                    busy = true
                    note = null
                    scope.launch {
                        note = withContext(Dispatchers.IO) {
                            runCatching { Follows.add(ctx, link.trim(), c); null }
                                .getOrElse { "Couldn't read that link: ${it.message}" }
                        }
                        if (note == null) { link = ""; card = null }
                        busy = false
                    }
                },
                enabled = !busy && card != null && Follows.valid(link.trim()),
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (busy) "Reading the playlist…" else "Follow") }
            note?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Hint("Items already in it now are ignored. Only new ones are added.")
        }

        if (Follows.list.isNotEmpty()) Section("How often to check") {
            var h by remember { mutableStateOf(Follows.hours(ctx)) }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1 to "Every hour", 6 to "Every 6 hours", 12 to "Twice a day", 24 to "Daily").forEach { (v, label) ->
                    FilterChip(selected = h == v, onClick = { h = v; Follows.setHours(ctx, v) }, label = { Text(label) })
                }
            }
            Hint("Android may check a little later than this to save battery. It keeps working after a restart.")
        }

        if (Follows.list.any { Follows.isFeed(it.link) }) Section("Search my shows") {
            OutlinedTextField(
                value = eq, onValueChange = { eq = it; found = null }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                label = { Text("Find an episode in the podcasts you follow") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { searchShows() })
            )
            OutlinedButton(onClick = { searchShows() }, enabled = !searching && eq.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                Text(if (searching) "Searching…" else "Search")
            }
            found?.let { list ->
                if (list.isEmpty()) Hint("No episodes match that.")
                list.forEach { (showTitle, show, t) ->
                    Card(Modifier.fillMaxWidth().clickable {
                        val key = "🎙 ${t.title}"
                        SpoolState.webPicks[key] = WebAudio.Item(t.title, listOf(t), show.cover, "")
                        SpoolState.link = key
                        SpoolState.fileUri = null
                        goToSpool()
                    }) {
                        Column(Modifier.padding(12.dp)) {
                            Text(t.title, maxLines = 2, style = MaterialTheme.typography.bodyMedium)
                            Hint(showTitle)
                        }
                    }
                }
                if (list.isNotEmpty()) Hint("Tap an episode to send it to the Spool tab.")
            }
        }

        if (Follows.list.isNotEmpty()) {
            Section("Following (${Follows.list.size})") {
                Follows.list.toList().forEach { f ->
                    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(f.link.removePrefix("https://").removePrefix("www."), maxLines = 1, style = MaterialTheme.typography.bodyMedium)
                            Hint("→ ${f.cardTitle}")
                            Hint(
                                if (f.lastRun == 0L) "Not checked yet"
                                else "Checked ${SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()).format(Date(f.lastRun))}: ${f.note}"
                            )
                            TextButton(onClick = { Follows.remove(ctx, f) }) { Text("Stop following") }
                        }
                    }
                }
                OutlinedButton(onClick = { Follows.checkNow(ctx) }, modifier = Modifier.fillMaxWidth()) { Text("Check now") }
                Hint("Results appear here and in History when the check finishes.")
            }
        } else Hint("You're not following anything yet. Paste a YouTube playlist, Spotify playlist or podcast link above, choose a Yoto playlist, and new items will be added for you.")
    }
}
