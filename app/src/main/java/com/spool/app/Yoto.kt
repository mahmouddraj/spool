package com.spool.app

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CancellationException
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

class YotoFile(title: String, uri: Uri) {
    var uri by mutableStateOf(uri)
    var title by mutableStateOf(title)
    var trimStartMs by mutableStateOf(0L)   // cut applied just before upload
    var trimEndMs by mutableStateOf(-1L)    // -1 means the end of the file
    var iconId by mutableStateOf<String?>(null)  // Yoto media id of the 16x16 icon
    var iconUrl by mutableStateOf<String?>(null) // for the preview
    var iconPng by mutableStateOf<ByteArray?>(null)        // a generated icon, uploaded with the playlist
    var iconPreview by mutableStateOf<ImageBitmap?>(null)

    fun setLibraryIcon(id: String, url: String?) {
        iconId = id
        iconUrl = url
        iconPng = null
        iconPreview = null
    }

    fun setGenerated(r: IconArt.Rendered) {
        iconId = null
        iconUrl = null
        iconPng = r.png
        iconPreview = r.preview
    }
}

class YotoPlaylist(val cardId: String, val title: String, val coverUrl: String?, val updatedAt: String)
class YotoTrackRow(
    val key: String, val title: String, val iconUrl: String?, val seconds: Int, val hasIcon: Boolean = false
)

/** The user's existing MYO playlists, as listed by Yoto. */
class CardInfo(val tracks: Int, val seconds: Int, val bytes: Long)

object YotoLibrary {
    val info = androidx.compose.runtime.mutableStateMapOf<String, CardInfo>()
    var playlists by mutableStateOf<List<YotoPlaylist>>(emptyList())
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
}

/** State shared between YotoService (writes) and the UI (reads). */
object YotoState {
    var title by mutableStateOf("")
    val files = mutableStateListOf<YotoFile>()
    var busy by mutableStateOf(false)
    var status by mutableStateOf("")
    var progress by mutableStateOf(0f)
    var message by mutableStateOf<String?>(null)
    var success by mutableStateOf(false)
    var target by mutableStateOf<YotoPlaylist?>(null) // existing playlist to add to, or null for a new one

    // Audio options applied when uploading
    var evenVolume by mutableStateOf(true)
    var trimSilence by mutableStateOf(false)
    var fadeOutSec by mutableStateOf(0f)
    var iconFallback by mutableStateOf(1) // for tracks with no library icon: 0 music note, 1 number, 2 letter

    fun loadOptions(ctx: Context) {
        val p = ctx.getSharedPreferences("yoto", 0)
        evenVolume = p.getBoolean("opt_even", true)
        trimSilence = p.getBoolean("opt_trim", false)
        fadeOutSec = p.getFloat("opt_fade", 0f)
        iconFallback = p.getInt("opt_iconfb", 1)
    }

    fun saveOptions(ctx: Context) {
        ctx.getSharedPreferences("yoto", 0).edit()
            .putBoolean("opt_even", evenVolume).putBoolean("opt_trim", trimSilence)
            .putFloat("opt_fade", fadeOutSec).putInt("opt_iconfb", iconFallback).apply()
    }

    var coverBytes: ByteArray? = null
    var coverMime = "image/jpeg"
    var coverPreview by mutableStateOf<ImageBitmap?>(null)

    fun setCover(bytes: ByteArray, mime: String) {
        val opts = BitmapFactory.Options().apply { inSampleSize = if (bytes.size > 1_500_000) 4 else 1 }
        val bm = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: error("Couldn't read that image")
        coverBytes = bytes
        coverMime = mime
        coverPreview = bm.asImageBitmap()
    }

    fun clearCover() {
        coverBytes = null
        coverPreview = null
    }
}

private class UriBody(
    private val ctx: Context, private val uri: Uri, private val type: String, private val len: Long
) : RequestBody() {
    override fun contentType() = type.toMediaTypeOrNull()
    override fun contentLength() = len
    override fun writeTo(sink: BufferedSink) {
        ctx.contentResolver.openInputStream(uri)!!.source().use { sink.writeAll(it) }
    }
}

/** Yoto login (OAuth + PKCE) and MYO playlist upload. See https://yoto.dev */
object Yoto {
    /** True after Yoto turned down our saved login, so the app can ask the person to reconnect. */
    var expired by mutableStateOf(false)

    private const val AUTH = "https://login.yotoplay.com"
    private const val API = "https://api.yotoplay.com"
    const val REDIRECT = "spool://callback"
    private const val SCOPE = "user:content:manage user:content:view offline_access"

    private val longClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .writeTimeout(15, TimeUnit.MINUTES)
            .readTimeout(5, TimeUnit.MINUTES)
            .build()
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("yoto", 0)

    fun clientId(ctx: Context): String =
        (prefs(ctx).getString("client_id", "") ?: "").ifBlank { BuildConfig.YOTO_CLIENT_ID }
    val hasBuiltInId get() = BuildConfig.YOTO_CLIENT_ID.isNotBlank()
    fun setClientId(ctx: Context, id: String) = prefs(ctx).edit().putString("client_id", id).apply()
    /** Reads a stored token, decrypting it. Older plain-text tokens are encrypted the first time they are read. */
    private fun getTok(ctx: Context, k: String): String? {
        val p = prefs(ctx)
        val v = p.getString(k, null) ?: return null
        if (!Secure.isSealed(v)) {
            runCatching { p.edit().putString(k, Secure.seal(v)).apply() }
            return v
        }
        return Secure.open(v)
    }

    private fun putTok(e: android.content.SharedPreferences.Editor, k: String, v: String) {
        e.putString(k, runCatching { Secure.seal(v) }.getOrDefault(v))
    }

    fun isLoggedIn(ctx: Context) = getTok(ctx, "refresh") != null
    fun logout(ctx: Context) =
        prefs(ctx).edit().remove("refresh").remove("access").remove("exp").apply()

    // ---- login ----

    private fun b64(bytes: ByteArray) =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    private fun random(n: Int) = b64(ByteArray(n).also { SecureRandom().nextBytes(it) })

    /** Opens Yoto's login page in the browser. The result comes back to [REDIRECT]. */
    fun loginIntent(ctx: Context): Intent {
        val verifier = random(48)
        val state = random(16)
        val challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        prefs(ctx).edit().putString("verifier", verifier).putString("state", state).apply()
        val uri = Uri.parse("$AUTH/authorize").buildUpon()
            .appendQueryParameter("audience", API)
            .appendQueryParameter("scope", SCOPE)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("client_id", clientId(ctx))
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("redirect_uri", REDIRECT)
            .appendQueryParameter("state", state)
            .build()
        return Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun handleCallback(ctx: Context, uri: Uri) {
        val p = prefs(ctx)
        uri.getQueryParameter("error")?.let { error(uri.getQueryParameter("error_description") ?: it) }
        if (uri.getQueryParameter("state") != p.getString("state", null)) error("Login state mismatch, please try again")
        val code = uri.getQueryParameter("code") ?: error("No login code returned")
        val verifier = p.getString("verifier", null) ?: error("Login expired, please try again")
        tokenRequest(
            ctx, "grant_type" to "authorization_code", "client_id" to clientId(ctx),
            "code_verifier" to verifier, "code" to code, "redirect_uri" to REDIRECT
        )
        p.edit().remove("verifier").remove("state").apply()
    }

    private fun tokenRequest(ctx: Context, vararg fields: Pair<String, String>) {
        val body = FormBody.Builder().apply { fields.forEach { add(it.first, it.second) } }.build()
        val req = Request.Builder().url("$AUTH/oauth/token").post(body).build()
        httpClient.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                if (r.code in 400..403 && fields.any { it.second == "refresh_token" }) { logout(ctx); expired = true }
                error("Yoto login failed (${r.code}): ${text.take(200)}")
            }
            val j = JSONObject(text)
            val e = prefs(ctx).edit()
            putTok(e, "access", j.getString("access_token"))
            e.putLong("exp", System.currentTimeMillis() + j.optLong("expires_in", 3600) * 1000)
            // Refresh tokens are single use: always store the new one
            if (j.has("refresh_token")) putTok(e, "refresh", j.getString("refresh_token"))
            e.apply()
        }
    }

    @Synchronized
    private fun accessToken(ctx: Context): String {
        val p = prefs(ctx)
        val access = getTok(ctx, "access")
        if (access != null && System.currentTimeMillis() < p.getLong("exp", 0) - 60_000) return access
        val refresh = getTok(ctx, "refresh") ?: error("Please log in to Yoto again")
        tokenRequest(
            ctx, "grant_type" to "refresh_token", "client_id" to clientId(ctx), "refresh_token" to refresh
        )
        return getTok(ctx, "access") ?: error("Please log in to Yoto again")
    }

    // ---- API ----

    private fun send(ctx: Context, builder: Request.Builder): JSONObject {
        val req = builder
            .header("Authorization", "Bearer ${accessToken(ctx)}")
            .header("Accept", "application/json")
            .build()
        httpClient.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                Diag.log("Yoto HTTP ${r.code} on ${r.request.url.encodedPath}: ${text.take(200)}")
                error("Yoto error ${r.code}: ${text.take(300)}")
            }
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        }
    }

    private fun uploadKey(uri: Uri) =
        "$uri|${YotoState.evenVolume}|${YotoState.trimSilence}|${YotoState.fadeOutSec}"

    private fun mimeByName(name: String): String = when (name.substringAfterLast('.').lowercase()) {
        "m4a", "m4b", "mp4", "aac" -> "audio/mp4"
        "ogg", "oga", "opus" -> "audio/ogg"
        "webm" -> "audio/webm"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        else -> "audio/mpeg"
    }

    private fun uploads(ctx: Context) = ctx.getSharedPreferences("yoto_uploads", 0)

    /** Forget finished uploads (called once a playlist is saved). */
    fun clearUploadCache(ctx: Context) = uploads(ctx).edit().clear().apply()

    private fun cachedUpload(ctx: Context, key: String): Pair<String, JSONObject>? {
        val s = uploads(ctx).getString(key, null) ?: return null
        return try {
            val j = JSONObject(s)
            j.getString("sha") to j.getJSONObject("info")
        } catch (_: Exception) {
            null
        }
    }

    /** Uploads one file, retrying on network trouble, and remembers the result so a retry can skip it. */
    private fun uploadAudio(
        ctx: Context, uri: Uri, key: String, type: String?, length: Long?, cancelled: () -> Boolean
    ): Pair<String, JSONObject> {
        var last: Exception? = null
        for (attempt in 0 until 3) {
            if (cancelled()) throw CancellationException("cancelled")
            try {
                val r = uploadAudioOnce(ctx, uri, type, length, cancelled)
                uploads(ctx).edit()
                    .putString(key, JSONObject().put("sha", r.first).put("info", r.second).toString())
                    .apply()
                return r
            } catch (e: CancellationException) {
                throw e
            } catch (e: java.io.IOException) {
                last = e
            } catch (e: IllegalStateException) {
                // Only server-side (5xx) errors are worth retrying
                if (!Regex("\\b5\\d\\d\\b").containsMatchIn(e.message.orEmpty())) throw e
                last = e
            }
            Thread.sleep(2000L * (attempt + 1))
        }
        throw last ?: IllegalStateException("Upload failed")
    }

    private fun uploadAudioOnce(
        ctx: Context, uri: Uri, type: String?, length: Long?, cancelled: () -> Boolean
    ): Pair<String, JSONObject> {
        val up = send(ctx, Request.Builder().url("$API/media/transcode/audio/uploadUrl")).getJSONObject("upload")
        val url = up.getString("uploadUrl")
        val id = up.getString("uploadId")
        val isFile = uri.scheme == "file"
        val mime = type ?: (if (isFile) mimeByName(uri.path.orEmpty()) else ctx.contentResolver.getType(uri))
            ?: "audio/mpeg"
        val len = length ?: (if (isFile) java.io.File(uri.path!!).length()
        else DocumentFile.fromSingleUri(ctx, uri)?.length() ?: -1L)

        longClient.newCall(Request.Builder().url(url).put(UriBody(ctx, uri, mime, len)).build())
            .execute().use { r ->
                if (!r.isSuccessful) error("Upload to Yoto failed (HTTP ${r.code})")
            }

        repeat(300) { // up to about 5 minutes
            if (cancelled()) throw CancellationException("cancelled")
            val t = send(ctx, Request.Builder().url("$API/media/upload/$id/transcoded?loudnorm=${YotoState.evenVolume}"))
                .optJSONObject("transcode")
            if (t != null && !t.isNull("transcodedSha256")) {
                return t.getString("transcodedSha256") to t.getJSONObject("transcodedInfo")
            }
            Thread.sleep(1000)
        }
        error("Yoto took too long to process the audio")
    }

    /** The user's MYO playlists, newest first. */
    fun myPlaylists(ctx: Context): List<YotoPlaylist> {
        val cards = send(ctx, Request.Builder().url("$API/content/mine")).optJSONArray("cards")
            ?: return emptyList()
        return (0 until cards.length()).map {
            val o = cards.getJSONObject(it)
            YotoPlaylist(
                cardId = o.optString("cardId"),
                title = o.optString("title").ifBlank { "Untitled" },
                coverUrl = o.optJSONObject("metadata")?.optJSONObject("cover")?.optString("imageL")
                    ?.takeIf { u -> u.startsWith("http") },
                updatedAt = o.optString("updatedAt")
            )
        }.sortedByDescending { it.updatedAt }
    }

    /** Track count, length and size of one playlist, for the Library. */
    fun cardInfo(ctx: Context, cardId: String): CardInfo {
        val card = send(ctx, Request.Builder().url("$API/content/$cardId")).getJSONObject("card")
        val chapters = card.optJSONObject("content")?.optJSONArray("chapters") ?: JSONArray()
        var tracks = 0
        for (i in 0 until chapters.length()) tracks += chapters.getJSONObject(i).optJSONArray("tracks")?.length() ?: 1
        val media = card.optJSONObject("metadata")?.optJSONObject("media")
        return CardInfo(tracks, (media?.optDouble("duration", 0.0) ?: 0.0).toInt(), media?.optLong("fileSize", 0L) ?: 0L)
    }

    /** Copies the tracks of several playlists, in order, into a new one. The originals are left alone. */
    fun mergeCards(ctx: Context, cardIds: List<String>, title: String): String? {
        val chapters = ArrayList<JSONObject>()
        var duration = 0.0
        var size = 0L
        var cover: String? = null
        for (id in cardIds) {
            val card = send(ctx, Request.Builder().url("$API/content/$id")).getJSONObject("card")
            val list = card.optJSONObject("content")?.optJSONArray("chapters") ?: continue
            for (i in 0 until list.length()) chapters.add(JSONObject(list.getJSONObject(i).toString()))
            val media = card.optJSONObject("metadata")?.optJSONObject("media")
            duration += media?.optDouble("duration", 0.0) ?: 0.0
            size += media?.optLong("fileSize", 0L) ?: 0L
            if (cover == null) cover = card.optJSONObject("metadata")?.optJSONObject("cover")?.optString("imageL")?.takeIf { it.startsWith("http") }
        }
        if (chapters.isEmpty()) error("Those playlists have no tracks")
        chapters.forEachIndexed { i, c -> c.put("key", "%02d".format(i + 1)) }
        renumber(chapters)
        val metadata = JSONObject().put(
            "media", JSONObject().put("duration", duration).put("fileSize", size)
                .put("readableFileSize", Math.round(size / 1048576.0 * 10) / 10.0)
        )
        cover?.let { metadata.put("cover", JSONObject().put("imageL", it)) }
        val body = JSONObject().put("title", title)
            .put("content", JSONObject().put("chapters", JSONArray(chapters))).put("metadata", metadata)
        return postContent(ctx, body).optJSONObject("card")?.optString("cardId")
    }

    private fun mediaOf(chapters: List<JSONObject>): Pair<Double, Long> {
        var d = 0.0
        var sz = 0L
        for (c in chapters) {
            val tracks = c.optJSONArray("tracks") ?: continue
            for (j in 0 until tracks.length()) {
                val t = tracks.getJSONObject(j)
                d += t.optDouble("duration", 0.0)
                sz += t.optLong("fileSize", 0L)
            }
        }
        return d to sz
    }

    private fun setMedia(metadata: JSONObject, chapters: List<JSONObject>) {
        val (d, sz) = mediaOf(chapters)
        if (d <= 0.0 || sz <= 0L) return
        val m = metadata.optJSONObject("media") ?: JSONObject().also { metadata.put("media", it) }
        m.put("duration", d).put("fileSize", sz).put("readableFileSize", Math.round(sz / 1048576.0 * 10) / 10.0)
    }

    /** Moves the second half of a playlist's tracks into a new playlist. Returns the new card's id. */
    fun splitCard(ctx: Context, cardId: String, newTitle: String): String? {
        val card = send(ctx, Request.Builder().url("$API/content/$cardId")).getJSONObject("card")
        val content = card.getJSONObject("content")
        val all = chapterList(content)
        if (all.size < 2) error("A playlist needs at least two tracks to split")
        val mid = (all.size + 1) / 2
        val second = all.subList(mid, all.size).map { JSONObject(it.toString()) }.toMutableList()
        second.forEachIndexed { i, c -> c.put("key", "%02d".format(i + 1)) }
        renumber(second)
        val md = JSONObject()
        card.optJSONObject("metadata")?.optJSONObject("cover")?.let { md.put("cover", JSONObject(it.toString())) }
        setMedia(md, second)
        val created = postContent(
            ctx, JSONObject().put("title", newTitle)
                .put("content", JSONObject().put("chapters", JSONArray(second))).put("metadata", md)
        ).optJSONObject("card")?.optString("cardId")
        // only trim the original once the new playlist exists
        val first = all.subList(0, mid).toMutableList()
        renumber(first)
        content.put("chapters", JSONArray(first))
        card.optJSONObject("metadata")?.let { setMedia(it, first) }
        val body = JSONObject()
        for (k in listOf("cardId", "title", "deleted", "createdAt", "updatedAt", "content", "metadata")) {
            if (card.has(k)) body.put(k, card.get(k))
        }
        postContent(ctx, body)
        return created
    }

    fun deleteCard(ctx: Context, cardId: String) {
        send(ctx, Request.Builder().url("$API/content/$cardId").delete())
    }

    /** A short-lived streaming link for a chapter's first track, or null if Yoto gives none. */
    fun playUrl(ctx: Context, cardId: String, chapterKey: String): String? {
        val card = send(ctx, Request.Builder().url("$API/content/$cardId?playable=true&signingType=s3"))
            .optJSONObject("card") ?: return null
        val chapters = card.optJSONObject("content")?.optJSONArray("chapters") ?: return null
        for (i in 0 until chapters.length()) {
            val c = chapters.getJSONObject(i)
            if (c.optString("key") != chapterKey) continue
            val tracks = c.optJSONArray("tracks") ?: return null
            for (j in 0 until tracks.length()) {
                val u = tracks.getJSONObject(j).optString("trackUrl")
                if (u.startsWith("http")) return u
            }
        }
        return null
    }

    /** One row per chapter of a playlist. */
    fun playlistTracks(ctx: Context, cardId: String): List<YotoTrackRow> {
        val card = send(ctx, Request.Builder().url("$API/content/$cardId")).optJSONObject("card")
            ?: return emptyList()
        val chapters = card.optJSONObject("content")?.optJSONArray("chapters") ?: return emptyList()
        return (0 until chapters.length()).map { i ->
            val c = chapters.getJSONObject(i)
            val tracks = c.optJSONArray("tracks")
            var seconds = 0.0
            var trackIcon: String? = null
            if (tracks != null) for (j in 0 until tracks.length()) {
                val t = tracks.getJSONObject(j)
                seconds += t.optDouble("duration", 0.0)
                if (trackIcon == null) trackIcon = t.optJSONObject("display")?.optString("icon16x16")
            }
            val iconRef = c.optJSONObject("display")?.optString("icon16x16")?.takeIf { it.isNotBlank() }
                ?: trackIcon?.takeIf { it.isNotBlank() }
            YotoTrackRow(
                key = c.optString("key"),
                title = c.optString("title").ifBlank { "Track ${i + 1}" },
                iconUrl = when {
                    iconRef == null -> null
                    iconRef.startsWith("http") -> iconRef
                    iconRef.startsWith("yoto:#") -> YotoIcons.urlFor(iconRef.removePrefix("yoto:#"))
                    else -> null
                },
                seconds = seconds.toInt(),
                hasIcon = iconRef != null
            )
        }
    }

    fun publicIcons(ctx: Context): String {
        val req = Request.Builder().url("$API/media/displayIcons/user/yoto")
            .header("Authorization", "Bearer ${accessToken(ctx)}")
            .header("Accept", "application/json").build()
        httpClient.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) error("Couldn't load Yoto icons (${r.code}): ${text.take(200)}")
            return text
        }
    }

    /** Uploads a custom image as a track icon; Yoto resizes it to 16x16. Returns (mediaId, url). */
    fun uploadIcon(ctx: Context, bytes: ByteArray, mime: String, name: String): Pair<String, String> {
        val url = "$API/media/displayIcons/user/me/upload?autoConvert=true&filename=${Uri.encode(name)}"
        val icon = send(
            ctx, Request.Builder().url(url).post(bytes.toRequestBody(mime.toMediaTypeOrNull()))
        ).getJSONObject("displayIcon")
        return icon.getString("mediaId") to icon.optString("url")
    }

    private val generatedIcons = HashMap<String, Pair<String, String>>()

    /** Uploads a generated icon once per distinct picture. */
    @Synchronized
    fun uploadGeneratedIcon(ctx: Context, png: ByteArray, name: String): Pair<String, String> =
        generatedIcons.getOrPut(Base64.encodeToString(png, Base64.NO_WRAP)) {
            uploadIcon(ctx, png, "image/png", "spool-" + name.take(20).filter { it.isLetterOrDigit() })
        }

    /** Uploads cover art; Yoto resizes it to cover dimensions. Returns the media URL. */
    fun uploadCover(ctx: Context, bytes: ByteArray, mime: String): String {
        val url = "$API/media/coverImage/user/me/upload?autoconvert=true&coverType=default"
        return send(
            ctx, Request.Builder().url(url).post(bytes.toRequestBody(mime.toMediaTypeOrNull()))
        ).getJSONObject("coverImage").getString("mediaUrl")
    }

    private class Built(val chapters: List<JSONObject>, val duration: Double, val size: Long)

    /** Uploads each file and builds one chapter per track, numbered after [startIndex]. */
    private fun buildChapters(
        ctx: Context, files: List<YotoFile>, startIndex: Int, usedKeys: MutableSet<String>,
        cancelled: () -> Boolean, onStatus: (String, Float) -> Unit
    ): Built {
        val out = ArrayList<JSONObject>()
        var totalDuration = 0.0
        var totalSize = 0L
        for ((i, f) in files.withIndex()) {
            if (cancelled()) throw CancellationException("cancelled")
            onStatus("Uploading ${i + 1}/${files.size}: ${f.title}", i / files.size.toFloat())
            val upKey = uploadKey(f.uri)
            val (sha, info) = cachedUpload(ctx, upKey) ?: run {
                if (YotoState.trimSilence || YotoState.fadeOutSec > 0f) {
                    onStatus("Processing ${i + 1}/${files.size}: ${f.title}", i / files.size.toFloat())
                    val processed = AudioProcessor.process(
                        ctx, f.uri, YotoState.trimSilence, YotoState.fadeOutSec, cancelled
                    )
                    try {
                        onStatus("Uploading ${i + 1}/${files.size}: ${f.title}", i / files.size.toFloat())
                        uploadAudio(ctx, Uri.fromFile(processed), upKey, "audio/mp4", processed.length(), cancelled)
                    } finally {
                        processed.delete()
                    }
                } else {
                    uploadAudio(ctx, f.uri, upKey, null, null, cancelled)
                }
            }
            var n = startIndex + i + 1
            while ("%02d".format(n) in usedKeys) n++
            val key = "%02d".format(n)
            usedKeys.add(key)
            val track = JSONObject()
                .put("key", "01")
                .put("title", f.title)
                .put("trackUrl", "yoto:#$sha")
                .put("type", "audio")
                .put("overlayLabel", "$n")
            for (k in listOf("duration", "fileSize", "channels", "format")) info.opt(k)?.let { track.put(k, it) }
            val chapter = JSONObject().put("key", key).put("title", f.title).put("overlayLabel", "$n")
            f.iconPng?.let { png ->
                if (f.iconId == null) {
                    val (id, url) = uploadGeneratedIcon(ctx, png, f.title)
                    f.setLibraryIcon(id, url)
                }
            }
            f.iconId?.let {
                track.put("display", JSONObject().put("icon16x16", "yoto:#$it"))
                chapter.put("display", JSONObject().put("icon16x16", "yoto:#$it"))
            }
            out.add(chapter.put("tracks", JSONArray().put(track)))
            totalDuration += info.optDouble("duration", 0.0)
            totalSize += info.optLong("fileSize", 0)
        }
        return Built(out, totalDuration, totalSize)
    }

    private fun postContent(ctx: Context, content: JSONObject): JSONObject = send(
        ctx,
        Request.Builder().url("$API/content")
            .post(content.toString().toRequestBody("application/json".toMediaTypeOrNull()))
    )

    /** Uploads each file as its own track and creates the playlist. Returns Yoto's card id if given. */
    fun uploadPlaylist(
        ctx: Context, title: String, files: List<YotoFile>,
        cover: ByteArray?, coverMime: String,
        cancelled: () -> Boolean, onStatus: (String, Float) -> Unit
    ): String? {
        var coverUrl: String? = null
        if (cover != null) {
            onStatus("Uploading cover art…", 0f)
            coverUrl = uploadCover(ctx, cover, coverMime)
        }
        val built = buildChapters(ctx, files, 0, mutableSetOf(), cancelled, onStatus)
        onStatus("Creating playlist…", 1f)
        val metadata = JSONObject().put(
            "media", JSONObject()
                .put("duration", built.duration)
                .put("fileSize", built.size)
                .put("readableFileSize", Math.round(built.size / 1048576.0 * 10) / 10.0)
        )
        coverUrl?.let { metadata.put("cover", JSONObject().put("imageL", it)) }
        val content = JSONObject()
            .put("title", title)
            .put("content", JSONObject().put("chapters", JSONArray(built.chapters)))
            .put("metadata", metadata)
        return postContent(ctx, content).optJSONObject("card")?.optString("cardId")
    }

    /** Adds the files as new tracks at the end of an existing playlist. */
    fun appendTracks(
        ctx: Context, cardId: String, files: List<YotoFile>,
        cancelled: () -> Boolean, onStatus: (String, Float) -> Unit
    ) {
        val card = send(ctx, Request.Builder().url("$API/content/$cardId")).getJSONObject("card")
        val content = card.getJSONObject("content")
        val chapters = content.optJSONArray("chapters") ?: JSONArray().also { content.put("chapters", it) }
        val used = (0 until chapters.length()).map { chapters.getJSONObject(it).optString("key") }.toMutableSet()

        val built = buildChapters(ctx, files, chapters.length(), used, cancelled, onStatus)
        built.chapters.forEach { chapters.put(it) }

        val metadata = card.optJSONObject("metadata") ?: JSONObject().also { card.put("metadata", it) }
        val media = metadata.optJSONObject("media") ?: JSONObject().also { metadata.put("media", it) }
        val size = media.optLong("fileSize", 0) + built.size
        media.put("duration", media.optDouble("duration", 0.0) + built.duration)
        media.put("fileSize", size)
        media.put("readableFileSize", Math.round(size / 1048576.0 * 10) / 10.0)

        onStatus("Saving playlist…", 1f)
        // Send back only the fields Yoto accepts when updating
        val body = JSONObject()
        for (k in listOf("cardId", "title", "deleted", "createdAt", "updatedAt", "content", "metadata")) {
            if (card.has(k)) body.put(k, card.get(k))
        }
        postContent(ctx, body)
    }

    /** Removes one chapter (track) from a playlist, then renumbers the numeric labels. */
    fun removeChapter(ctx: Context, cardId: String, chapterKey: String) {
        // Fetch fresh so we never overwrite changes made elsewhere
        val card = send(ctx, Request.Builder().url("$API/content/$cardId")).getJSONObject("card")
        val content = card.getJSONObject("content")
        val chapters = content.getJSONArray("chapters")
        if (chapters.length() <= 1) error("A playlist needs at least one track")

        val kept = JSONArray()
        var found = false
        for (i in 0 until chapters.length()) {
            val c = chapters.getJSONObject(i)
            if (!found && c.optString("key") == chapterKey) found = true else kept.put(c)
        }
        if (!found) error("That track is no longer in the playlist. Refresh and try again.")

        var duration = 0.0
        var size = 0L
        var complete = true
        for (i in 0 until kept.length()) {
            val c = kept.getJSONObject(i)
            val numeric = Regex("\\d+")
            if (c.optString("overlayLabel").matches(numeric)) c.put("overlayLabel", "${i + 1}")
            val tracks = c.optJSONArray("tracks") ?: continue
            for (j in 0 until tracks.length()) {
                val t = tracks.getJSONObject(j)
                if (tracks.length() == 1 && t.optString("overlayLabel").matches(numeric)) {
                    t.put("overlayLabel", "${i + 1}")
                }
                if (t.has("duration") && t.has("fileSize")) {
                    duration += t.optDouble("duration", 0.0)
                    size += t.optLong("fileSize", 0)
                } else {
                    complete = false
                }
            }
        }
        content.put("chapters", kept)
        if (complete) {
            card.optJSONObject("metadata")?.optJSONObject("media")?.let {
                it.put("duration", duration)
                it.put("fileSize", size)
                it.put("readableFileSize", Math.round(size / 1048576.0 * 10) / 10.0)
            }
        }

        val body = JSONObject()
        for (k in listOf("cardId", "title", "deleted", "createdAt", "updatedAt", "content", "metadata")) {
            if (card.has(k)) body.put(k, card.get(k))
        }
        postContent(ctx, body)
    }

    // ---- editing an existing playlist ----

    /** Fetches the card fresh, lets [change] edit it, and saves it back. */
    private fun editCard(ctx: Context, cardId: String, change: (card: JSONObject, content: JSONObject) -> Unit) {
        val card = send(ctx, Request.Builder().url("$API/content/$cardId")).getJSONObject("card")
        val content = card.getJSONObject("content")
        change(card, content)
        val body = JSONObject()
        for (k in listOf("cardId", "title", "deleted", "createdAt", "updatedAt", "content", "metadata")) {
            if (card.has(k)) body.put(k, card.get(k))
        }
        postContent(ctx, body)
    }

    private fun renumber(chapters: List<JSONObject>) {
        val numeric = Regex("\\d+")
        for ((i, c) in chapters.withIndex()) {
            if (c.optString("overlayLabel").matches(numeric)) c.put("overlayLabel", "${i + 1}")
            val tracks = c.optJSONArray("tracks") ?: continue
            if (tracks.length() == 1) {
                val t = tracks.getJSONObject(0)
                if (t.optString("overlayLabel").matches(numeric)) t.put("overlayLabel", "${i + 1}")
            }
        }
    }

    private fun chapterList(content: JSONObject): MutableList<JSONObject> {
        val arr = content.optJSONArray("chapters") ?: return mutableListOf()
        return (0 until arr.length()).map { arr.getJSONObject(it) }.toMutableList()
    }

    private fun setIcon(o: JSONObject, ref: String) {
        val d = o.optJSONObject("display") ?: JSONObject().also { o.put("display", it) }
        d.put("icon16x16", ref)
    }

    fun renameCard(ctx: Context, cardId: String, title: String) =
        editCard(ctx, cardId) { card, _ -> card.put("title", title) }

    /** Moves a track up (-1) or down (+1). */
    fun moveChapter(ctx: Context, cardId: String, chapterKey: String, delta: Int) =
        editCard(ctx, cardId) { _, content ->
            val list = chapterList(content)
            val i = list.indexOfFirst { it.optString("key") == chapterKey }
            if (i < 0) error("That track is no longer in the playlist. Refresh and try again.")
            val j = i + delta
            if (j in list.indices) {
                list.add(j, list.removeAt(i))
                renumber(list)
                content.put("chapters", JSONArray(list))
            }
        }

    fun renameChapter(ctx: Context, cardId: String, chapterKey: String, title: String) =
        editCard(ctx, cardId) { _, content ->
            val c = chapterList(content).firstOrNull { it.optString("key") == chapterKey }
                ?: error("That track is no longer in the playlist. Refresh and try again.")
            c.put("title", title)
            val tracks = c.optJSONArray("tracks")
            if (tracks != null && tracks.length() == 1) tracks.getJSONObject(0).put("title", title)
        }

    /** Sets the icon of several tracks in one save. Map of chapter key to icon media id. */
    fun setChapterIcons(ctx: Context, cardId: String, iconByKey: Map<String, String>) =
        editCard(ctx, cardId) { _, content ->
            for (c in chapterList(content)) {
                val id = iconByKey[c.optString("key")] ?: continue
                val ref = "yoto:#$id"
                setIcon(c, ref)
                val tracks = c.optJSONArray("tracks")
                if (tracks != null) for (j in 0 until tracks.length()) setIcon(tracks.getJSONObject(j), ref)
            }
        }

    /** Picks icons for tracks of an existing playlist, uploading any generated ones. */
    fun autoIcons(ctx: Context, cardId: String, tracks: List<YotoTrackRow>, onlyMissing: Boolean): Int {
        YotoIcons.load(ctx)
        val used = HashMap<String, Int>()
        val chosen = HashMap<String, String>()
        for ((i, t) in tracks.withIndex()) {
            if (onlyMissing && t.hasIcon) continue
            when (val p = YotoIcons.pickOne(t.title, i, 0, YotoState.iconFallback, used)) {
                is IconPick.Library -> chosen[t.key] = p.icon.mediaId
                is IconPick.Generated -> chosen[t.key] =
                    uploadGeneratedIcon(ctx, IconArt.render(p.text, p.seed).png, t.title).first
                null -> {}
            }
        }
        if (chosen.isNotEmpty()) setChapterIcons(ctx, cardId, chosen)
        return chosen.size
    }

    fun setChapterIcon(ctx: Context, cardId: String, chapterKey: String, iconMediaId: String) =
        editCard(ctx, cardId) { _, content ->
            val c = chapterList(content).firstOrNull { it.optString("key") == chapterKey }
                ?: error("That track is no longer in the playlist. Refresh and try again.")
            val ref = "yoto:#$iconMediaId"
            setIcon(c, ref)
            val tracks = c.optJSONArray("tracks")
            if (tracks != null) for (j in 0 until tracks.length()) setIcon(tracks.getJSONObject(j), ref)
        }

    /** Replaces a playlist's cover art. Returns the new cover URL. */
    fun setPlaylistCover(ctx: Context, cardId: String, bytes: ByteArray, mime: String): String {
        val url = uploadCover(ctx, bytes, mime)
        editCard(ctx, cardId) { card, _ ->
            val md = card.optJSONObject("metadata") ?: JSONObject().also { card.put("metadata", it) }
            val cover = md.optJSONObject("cover") ?: JSONObject().also { md.put("cover", it) }
            cover.put("imageL", url)
        }
        return url
    }
}
