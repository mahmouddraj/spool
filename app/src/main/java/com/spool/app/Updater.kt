package com.spool.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import okhttp3.Request
import org.json.JSONObject
import java.io.File

/** Checks GitHub Releases for a newer build and installs it. */
object Updater {
    private const val REPO = "mahmouddraj/spool"

    class Release(val code: Long, val title: String, val apkUrl: String, val notes: List<String> = emptyList(), val shaUrl: String? = null)

    fun installedCode(ctx: Context): Long =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode

    /** Returns the newest release if it is newer than this install, else null. Blocking. */
    fun check(ctx: Context): Release? {
        // The release list can lag behind a new release by several minutes, so also ask for "latest", which is fresh
        fun get(url: String) = httpClient.newCall(
            Request.Builder().url(url).header("Accept", "application/vnd.github+json").header("Cache-Control", "no-cache").build()
        ).execute().use { if (it.isSuccessful) it.body!!.string() else null }
        val bust = System.currentTimeMillis()
        val arr = org.json.JSONArray()
        runCatching { get("https://api.github.com/repos/$REPO/releases?per_page=20&t=$bust")?.let { b -> org.json.JSONArray(b) } }
            .getOrNull()?.let { a -> for (i in 0 until a.length()) arr.put(a.getJSONObject(i)) }
        runCatching { get("https://api.github.com/repos/$REPO/releases/latest?t=$bust")?.let { b -> org.json.JSONObject(b) } }
            .getOrNull()?.let { arr.put(it) }
        if (arr.length() == 0) return null
        val installed = installedCode(ctx)
        // Tags look like "build-42"; the number is the app's versionCode
        val newer = (0 until arr.length()).map { arr.getJSONObject(it) }
            .mapNotNull { o -> o.optString("tag_name").removePrefix("build-").toLongOrNull()?.let { it to o } }
            .filter { it.first > installed && !it.second.optBoolean("draft") }
            .distinctBy { it.first }
            .sortedByDescending { it.first }
        val (code, latest) = newer.firstOrNull() ?: return null

        // What changed since this install: every newer release's notes, newest first
        val notes = LinkedHashSet<String>()
        for ((_, o) in newer) {
            val body = o.optString("body")
            val lines = body.lines().map { it.trim() }.filter { it.startsWith("- ") }.map { it.removePrefix("- ").trim() }
            if (lines.isNotEmpty()) notes.addAll(lines) else o.optString("name").takeIf { it.isNotBlank() }?.let { notes.add(it) }
        }

        val assets = latest.optJSONArray("assets") ?: return null
        var sha: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name").endsWith(".sha256")) sha = a.getString("browser_download_url")
        }
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name").endsWith(".apk")) {
                return Release(code, latest.optString("name"), a.getString("browser_download_url"), notes.take(10), sha)
            }
        }
        return null
    }

    /** Downloads the APK into the cache folder. Blocking. */
    fun download(ctx: Context, r: Release, onProgress: (Int) -> Unit): File {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val out = File(dir, "Spool-${r.code}.apk")
        val req = Request.Builder().url(r.apkUrl).build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Download failed (${resp.code})")
            val body = resp.body!!
            val total = body.contentLength()
            var done = 0L
            body.byteStream().use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        if (total > 0) onProgress((done * 100 / total).toInt())
                    }
                }
            }
        }
        verify(ctx, out, r)
        return out
    }

    /** Refuses a download that doesn't match its published checksum or isn't signed by the same key as this app. */
    private fun verify(ctx: Context, apk: File, r: Release) {
        r.shaUrl?.let { url ->
            val expected = runCatching {
                httpClient.newCall(Request.Builder().url(url).build()).execute().use { it.body?.string().orEmpty().trim().substringBefore(' ').lowercase() }
            }.getOrDefault("")
            if (expected.length == 64) {
                val md = java.security.MessageDigest.getInstance("SHA-256")
                apk.inputStream().use { i -> val b = ByteArray(64 * 1024); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
                val actual = md.digest().joinToString("") { "%02x".format(it) }
                if (actual != expected) { apk.delete(); error("The download is damaged (checksum doesn't match). Try again.") }
            }
        }
        val pm = ctx.packageManager
        val flag = android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
        val mine = pm.getPackageInfo(ctx.packageName, flag).signingInfo?.apkContentsSigners?.toSet()
        val theirs = pm.getPackageArchiveInfo(apk.path, flag)?.signingInfo?.apkContentsSigners?.toSet()
        if (mine != null && theirs != null && mine != theirs) {
            apk.delete()
            error("This update isn't signed with the same key as your Spool, so it won't be installed.")
        }
    }

    /** Opens the system installer. Returns false if the user must first allow installs from Spool. */
    fun install(ctx: Context, apk: File): Boolean {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return false
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return true
    }
}
