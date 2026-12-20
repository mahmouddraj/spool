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

class YotoFile(title: String, val uri: Uri) {
    var title by mutableStateOf(title)
    var iconId by mutableStateOf<String?>(null)  // Yoto media id of the 16x16 icon
    var iconUrl by mutableStateOf<String?>(null) // for the preview
}

class YotoPlaylist(val cardId: String, val title: String, val coverUrl: String?, val updatedAt: String)
class YotoTrackRow(val key: String, val title: String, val iconUrl: String?, val seconds: Int)

/** The user's existing MYO playlists, as listed by Yoto. */
object YotoLibrary {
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

    fun clientId(ctx: Context) = prefs(ctx).getString("client_id", "") ?: ""
    fun setClientId(ctx: Context, id: String) = prefs(ctx).edit().putString("client_id", id).apply()
    fun isLoggedIn(ctx: Context) = prefs(ctx).getString("refresh", null) != null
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
                if (r.code in 400..403 && fields.any { it.second == "refresh_token" }) logout(ctx)
                error("Yoto login failed (${r.code}): ${text.take(200)}")
            }
            val j = JSONObject(text)
            val e = prefs(ctx).edit()
                .putString("access", j.getString("access_token"))
                .putLong("exp", System.currentTimeMillis() + j.optLong("expires_in", 3600) * 1000)
            // Refresh tokens are single use: always store the new one
            if (j.has("refresh_token")) e.putString("refresh", j.getString("refresh_token"))
            e.apply()
        }
    }

    @Synchronized
    private fun accessToken(ctx: Context): String {
        val p = prefs(ctx)
        val access = p.getString("access", null)
        if (access != null && System.currentTimeMillis() < p.getLong("exp", 0) - 60_000) return access
        val refresh = p.getString("refresh", null) ?: error("Please log in to Yoto again")
        tokenRequest(
            ctx, "grant_type" to "refresh_token", "client_id" to clientId(ctx), "refresh_token" to refresh
        )
        return p.getString("access", null) ?: error("Please log in to Yoto again")
    }

    // ---- API ----

    private fun send(ctx: Context, builder: Request.Builder): JSONObject {
        val req = builder
            .header("Authorization", "Bearer ${accessToken(ctx)}")
            .header("Accept", "application/json")
            .build()
        httpClient.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) error("Yoto error ${r.code}: ${text.take(300)}")
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        }
    }

    private fun uploadAudio(ctx: Context, uri: Uri, cancelled: () -> Boolean): Pair<String, JSONObject> {
        val up = send(ctx, Request.Builder().url("$API/media/transcode/audio/uploadUrl")).getJSONObject("upload")
        val url = up.getString("uploadUrl")
        val id = up.getString("uploadId")
        val type = ctx.contentResolver.getType(uri) ?: "audio/mpeg"
        val len = DocumentFile.fromSingleUri(ctx, uri)?.length() ?: -1L

        longClient.newCall(Request.Builder().url(url).put(UriBody(ctx, uri, type, len)).build())
            .execute().use { r ->
                if (!r.isSuccessful) error("Upload to Yoto failed (HTTP ${r.code})")
            }

        repeat(300) { // up to about 5 minutes
            if (cancelled()) throw CancellationException("cancelled")
            val t = send(ctx, Request.Builder().url("$API/media/upload/$id/transcoded?loudnorm=false"))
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
            val icon = c.optJSONObject("display")?.optString("icon16x16") ?: trackIcon
            YotoTrackRow(
                key = c.optString("key"),
                title = c.optString("title").ifBlank { "Track ${i + 1}" },
                iconUrl = icon?.takeIf { it.startsWith("http") },
                seconds = seconds.toInt()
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
            val (sha, info) = uploadAudio(ctx, f.uri, cancelled)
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
}
