package com.spool.app

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class PublicIcon(val mediaId: String, val title: String, val tags: List<String>, val url: String)

/** Yoto's public pixel-art icon library, plus matching an icon to a track title. */
object YotoIcons {
    var icons by mutableStateOf<List<PublicIcon>>(emptyList())

    private val STOP = setOf(
        "the", "a", "an", "of", "and", "to", "in", "on", "my", "our", "your", "for", "with", "is", "it",
        "track", "chapter", "part", "song", "audio", "intro", "one", "two", "three"
    )

    private fun tokens(s: String): List<String> =
        s.lowercase().split(Regex("[^a-z]+")).filter { it.length > 1 && it !in STOP }
            .map { if (it.length > 3 && it.endsWith("s")) it.dropLast(1) else it }

    private class Indexed(val icon: PublicIcon, val title: List<String>, val tags: List<String>)

    private var index: List<Indexed> = emptyList()
    private var byId: Map<String, String> = emptyMap()

    /** Picture URL for a public icon id, if we know it. */
    fun urlFor(mediaId: String): String? = byId[mediaId]

    /** Loads the icon list, from a one-week-old cache file if there is one. Blocking. */
    fun load(ctx: Context) {
        if (icons.isNotEmpty()) return
        val cache = File(ctx.filesDir, "yoto_icons.json")
        val text = if (cache.exists() && System.currentTimeMillis() - cache.lastModified() < 7L * 24 * 3600 * 1000) {
            cache.readText()
        } else {
            Yoto.publicIcons(ctx).also { cache.writeText(it) }
        }
        val arr: JSONArray = JSONObject(text).getJSONArray("displayIcons")
        val list = (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            val tags = o.optJSONArray("publicTags")
            PublicIcon(
                mediaId = o.getString("mediaId"),
                title = o.optString("title"),
                tags = if (tags == null) emptyList() else (0 until tags.length()).map { i -> tags.getString(i) },
                url = o.optString("url")
            )
        }
        index = list.map { Indexed(it, tokens(it.title), it.tags.flatMap(::tokens)) }
        byId = list.associate { it.mediaId to it.url }
        icons = list
    }

    private fun score(words: List<String>, e: Indexed): Int {
        var s = 0
        for (w in words) {
            s += when {
                w in e.title -> 4
                w in e.tags -> 2
                w.length >= 4 && e.title.any { it.startsWith(w) || w.startsWith(it) } -> 1
                else -> 0
            }
        }
        return s
    }

    /** Best icon for a track title, or a generic music one when nothing fits. */
    fun match(title: String): PublicIcon? {
        val words = tokens(title)
        val best = if (words.isEmpty()) null else index.maxByOrNull { score(words, it) }?.takeIf { score(words, it) >= 2 }
        return best?.icon ?: fallback()
    }

    private fun fallback(): PublicIcon? =
        index.firstOrNull { "music" in it.tags || "music" in it.title }?.icon
            ?: index.firstOrNull { "note" in it.title || "song" in it.tags }?.icon

    fun search(query: String): List<PublicIcon> {
        val words = tokens(query)
        if (words.isEmpty()) return icons.take(120)
        return index.map { it to score(words, it) }.filter { it.second > 0 }
            .sortedByDescending { it.second }.take(120).map { it.first.icon }
    }

    /** Gives every track that has no icon yet the best match. */
    fun autoAssign(files: List<YotoFile>, overwrite: Boolean = false) {
        if (icons.isEmpty()) return
        for (f in files) {
            if (f.iconId != null && !overwrite) continue
            match(f.title)?.let {
                f.iconId = it.mediaId
                f.iconUrl = it.url
            }
        }
    }
}

class AlbumArt(val label: String, val thumbUrl: String, val largeUrl: String)

object ImageCache {
    private val cache = android.util.LruCache<String, ImageBitmap>(400)

    fun bytes(url: String): ByteArray =
        httpClient.newCall(Request.Builder().url(url).build()).execute().use {
            if (!it.isSuccessful) error("Couldn't load image (HTTP ${it.code})")
            it.body!!.bytes()
        }

    fun bitmap(url: String): ImageBitmap? {
        cache.get(url)?.let { return it }
        val b = bytes(url)
        val bm = BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap() ?: return null
        cache.put(url, bm)
        return bm
    }

    /** Album art search through Apple's public iTunes Search API (no key needed). */
    fun searchAlbums(query: String): List<AlbumArt> {
        val url = "https://itunes.apple.com/search?media=music&entity=album&limit=12&term=" + Uri.encode(query)
        val text = httpClient.newCall(Request.Builder().url(url).build()).execute().use {
            if (!it.isSuccessful) error("Album search failed (HTTP ${it.code})")
            it.body!!.string()
        }
        val arr = JSONObject(text).optJSONArray("results") ?: return emptyList()
        return (0 until arr.length()).mapNotNull {
            val o = arr.getJSONObject(it)
            val small = o.optString("artworkUrl100")
            if (small.isEmpty()) null
            else AlbumArt(
                "${o.optString("collectionName")} - ${o.optString("artistName")}",
                small,
                small.replace("100x100bb", "600x600bb")
            )
        }
    }

    /** Artwork embedded in an audio file, if it has any. */
    fun embeddedArt(ctx: Context, uri: Uri): ByteArray? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, uri)
            r.embeddedPicture
        } catch (_: Exception) {
            null
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }
}

/** Loads an image from a URL. [crisp] keeps 16x16 pixel art sharp when scaled up. */
@Composable
fun RemoteImage(url: String?, size: Dp, crisp: Boolean = false) {
    val bmp by produceState<ImageBitmap?>(null, url) {
        value = if (url.isNullOrEmpty()) null
        else withContext(Dispatchers.IO) { runCatching { ImageCache.bitmap(url) }.getOrNull() }
    }
    val b = bmp
    if (b != null) {
        Image(
            bitmap = b, contentDescription = null,
            modifier = Modifier.size(size),
            filterQuality = if (crisp) FilterQuality.None else FilterQuality.Medium,
            contentScale = ContentScale.Fit
        )
    } else {
        Box(Modifier.size(size))
    }
}
