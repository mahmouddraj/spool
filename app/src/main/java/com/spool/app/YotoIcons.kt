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

sealed class IconPick {
    class Library(val icon: PublicIcon) : IconPick()
    class Generated(val text: String, val seed: Int) : IconPick()
}

/** Yoto's public pixel-art icon library, plus matching an icon to a track title. */
object YotoIcons {
    var icons by mutableStateOf<List<PublicIcon>>(emptyList())

    private val STOP = setOf(
        "the", "a", "an", "of", "and", "to", "in", "on", "my", "our", "your", "for", "with", "is", "it",
        "track", "chapter", "part", "song", "audio", "intro", "one", "two", "three", "four", "five",
        "six", "seven", "eight", "nine", "ten", "remaster", "remastered", "remix", "version", "live",
        "feat", "featuring", "ft", "official", "video", "lyric", "lyrics", "hd", "theme", "soundtrack",
        "edit", "mono", "stereo", "instrumental", "acoustic", "radio", "single", "album", "deluxe",
        "bonus", "original", "cover", "full", "episode", "story", "lesson", "day", "page", "from", "at", "by"
    )

    /** Related words, so "lullaby" can find a moon and "puppy" a dog. */
    private val SYNONYMS_RAW = mapOf(
        "lullaby" to listOf("moon", "sleep", "star"), "bedtime" to listOf("moon", "sleep", "bed"),
        "goodnight" to listOf("moon", "sleep", "star"), "night" to listOf("moon", "star"),
        "sleep" to listOf("moon", "bed"), "dream" to listOf("moon", "cloud", "star"),
        "twinkle" to listOf("star"), "sparkle" to listOf("star"),
        "dino" to listOf("dinosaur"), "rex" to listOf("dinosaur"), "jurassic" to listOf("dinosaur"),
        "puppy" to listOf("dog"), "doggy" to listOf("dog"), "woof" to listOf("dog"),
        "kitty" to listOf("cat"), "kitten" to listOf("cat"), "meow" to listOf("cat"),
        "bunny" to listOf("rabbit"), "moo" to listOf("cow"), "oink" to listOf("pig"),
        "quack" to listOf("duck"), "ducky" to listOf("duck"), "froggy" to listOf("frog"),
        "farm" to listOf("cow", "barn", "tractor"), "macdonald" to listOf("farm", "cow"),
        "baa" to listOf("sheep"), "lamb" to listOf("sheep"), "neigh" to listOf("horse"),
        "ocean" to listOf("wave", "fish", "sea"), "sea" to listOf("wave", "fish"),
        "beach" to listOf("sun", "wave"), "mermaid" to listOf("fish", "wave"),
        "train" to listOf("train"), "choo" to listOf("train"), "bus" to listOf("bus"),
        "wheel" to listOf("bus", "car"), "truck" to listOf("truck"), "car" to listOf("car"),
        "plane" to listOf("airplane"), "fly" to listOf("airplane", "bird"),
        "birthday" to listOf("cake", "party", "balloon"), "party" to listOf("balloon", "party"),
        "christmas" to listOf("tree", "santa", "snow"), "xmas" to listOf("tree", "santa"),
        "jingle" to listOf("bell", "santa"), "santa" to listOf("santa"), "snowman" to listOf("snow"),
        "winter" to listOf("snow"), "halloween" to listOf("pumpkin", "ghost"),
        "spooky" to listOf("ghost", "pumpkin"), "witch" to listOf("witch", "hat"),
        "alphabet" to listOf("letter", "book"), "abc" to listOf("letter", "book"),
        "counting" to listOf("number"), "number" to listOf("number"),
        "space" to listOf("rocket", "planet", "star"), "rocket" to listOf("rocket"),
        "astronaut" to listOf("rocket", "planet"), "galaxy" to listOf("star", "planet"),
        "pirate" to listOf("pirate", "ship"), "ship" to listOf("ship", "boat"), "boat" to listOf("boat", "ship"),
        "princess" to listOf("crown", "castle"), "queen" to listOf("crown"), "king" to listOf("crown"),
        "castle" to listOf("castle"), "knight" to listOf("sword", "castle"),
        "dragon" to listOf("dragon"), "fairy" to listOf("wand", "star"), "magic" to listOf("wand", "star"),
        "wizard" to listOf("wand", "hat"), "spell" to listOf("wand"), "potter" to listOf("wand"),
        "sunshine" to listOf("sun"), "morning" to listOf("sun"), "sunny" to listOf("sun"),
        "rain" to listOf("rain", "cloud"), "storm" to listOf("cloud", "rain"), "rainbow" to listOf("rainbow"),
        "dance" to listOf("dance", "music"), "disco" to listOf("dance", "music"),
        "guitar" to listOf("guitar"), "piano" to listOf("piano"), "drum" to listOf("drum"),
        "sing" to listOf("music", "microphone"), "karaoke" to listOf("microphone"),
        "robot" to listOf("robot"), "monster" to listOf("monster"), "bear" to listOf("bear"),
        "teddy" to listOf("bear"), "baby" to listOf("baby"), "shark" to listOf("shark", "fish"),
        "apple" to listOf("apple"), "banana" to listOf("banana"), "pizza" to listOf("pizza"),
        "dinner" to listOf("food"), "breakfast" to listOf("food"), "cook" to listOf("food"),
        "school" to listOf("school", "book"), "read" to listOf("book"), "story" to listOf("book"),
        "heart" to listOf("heart"), "love" to listOf("heart"), "friend" to listOf("heart"),
        "football" to listOf("ball"), "soccer" to listOf("ball"), "play" to listOf("ball")
    )

    private fun stem(w: String): String = when {
        w.length > 5 && w.endsWith("ing") -> w.dropLast(3)
        w.length > 4 && w.endsWith("ed") -> w.dropLast(2)
        w.length > 3 && w.endsWith("s") && !w.endsWith("ss") -> w.dropLast(1)
        else -> w
    }

    private val SYNONYMS: Map<String, List<String>> = SYNONYMS_RAW.mapKeys { stem(it.key) }

    private fun tokens(s: String): List<String> =
        s.lowercase().replace(Regex("[(\\[].*?[)\\]]"), " ").split(Regex("[^a-z]+"))
            .filter { it.length > 1 && it !in STOP }.map(::stem)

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

    /** Search words with weights: what was typed counts fully, related words count less. */
    private fun expand(words: List<String>): List<Pair<String, Float>> {
        val out = ArrayList<Pair<String, Float>>()
        for (w in words) {
            out.add(w to 1f)
            if (w.endsWith("e").not()) out.add((w + "e") to 0.9f) // "danc" also finds "dance"
            SYNONYMS[w]?.forEach { syn -> tokens(syn).forEach { out.add(it to 0.6f) } }
        }
        return out
    }

    private fun score(q: List<Pair<String, Float>>, e: Indexed): Float {
        var s = 0f
        for ((w, wt) in q) {
            s += wt * when {
                w in e.title -> 4f
                w in e.tags -> 2f
                w.length >= 4 && e.title.any { it.startsWith(w) || w.startsWith(it) } -> 1f
                else -> 0f
            }
        }
        return s
    }

    /** The best few icons for a track title, strongest first. Empty when nothing really fits. */
    private fun candidates(title: String): List<Pair<PublicIcon, Float>> {
        val words = tokens(title)
        if (words.isEmpty()) return emptyList()
        val q = expand(words)
        return index.map { it.icon to score(q, it) }.filter { it.second >= 2f }
            .sortedByDescending { it.second }.take(6)
    }

    private fun fallback(): PublicIcon? =
        index.firstOrNull { "music" in it.tags || "music" in it.title }?.icon
            ?: index.firstOrNull { "note" in it.title || "song" in it.tags }?.icon

    /**
     * Chooses an icon for one track: a library match if there is one (spreading repeats around),
     * otherwise a number, a letter, or a music note depending on [fallbackMode] (0 note, 1 number, 2 letter).
     */
    fun pickOne(title: String, index: Int, numberOffset: Int, fallbackMode: Int, used: MutableMap<String, Int>): IconPick? {
        val cands = candidates(title)
        if (cands.isNotEmpty()) {
            val best = cands.first().second
            val c = cands.firstOrNull { it.second >= best * 0.6f && (used[it.first.mediaId] ?: 0) < 2 } ?: cands.first()
            used.merge(c.first.mediaId, 1, Int::plus)
            return IconPick.Library(c.first)
        }
        val number = IconArt.numberIn(title) ?: (numberOffset + index + 1)
        return when (fallbackMode) {
            1 -> IconPick.Generated(number.coerceAtMost(100).toString(), number)
            2 -> {
                val ch = title.dropWhile { !it.isLetter() }.firstOrNull()
                if (ch != null && IconArt.supports(ch)) IconPick.Generated(ch.uppercaseChar().toString(), ch.code)
                else IconPick.Generated(number.coerceAtMost(100).toString(), number)
            }
            else -> fallback()?.let { IconPick.Library(it) }
        }
    }

    fun search(query: String): List<PublicIcon> {
        val words = tokens(query)
        if (words.isEmpty()) return icons.take(120)
        val q = expand(words)
        return index.map { it to score(q, it) }.filter { it.second > 0f }
            .sortedByDescending { it.second }.take(120).map { it.first.icon }
    }

    /** Gives every track that has no icon yet the best choice. */
    fun autoAssign(files: List<YotoFile>, overwrite: Boolean = false, numberOffset: Int = 0) {
        if (icons.isEmpty()) return
        val used = HashMap<String, Int>()
        if (!overwrite) files.forEach { f -> f.iconId?.let { used.merge(it, 1, Int::plus) } }
        for ((i, f) in files.withIndex()) {
            if (!overwrite && (f.iconId != null || f.iconPng != null)) continue
            when (val pick = pickOne(f.title, i, numberOffset, YotoState.iconFallback, used)) {
                is IconPick.Library -> f.setLibraryIcon(pick.icon.mediaId, pick.icon.url)
                is IconPick.Generated -> f.setGenerated(IconArt.render(pick.text, pick.seed))
                null -> {}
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
