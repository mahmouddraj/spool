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

    class Release(val code: Long, val title: String, val apkUrl: String, val notes: List<String> = emptyList())

    fun installedCode(ctx: Context): Long =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode

    /** Returns the newest release if it is newer than this install, else null. Blocking. */
    fun check(ctx: Context): Release? {
        val req = Request.Builder()
            .url("https://api.github.com/repos/$REPO/releases?per_page=20")
            .header("Accept", "application/vnd.github+json")
            .build()
        val arr = httpClient.newCall(req).execute().use {
            if (!it.isSuccessful) return null
            org.json.JSONArray(it.body!!.string())
        }
        val installed = installedCode(ctx)
        // Tags look like "build-42"; the number is the app's versionCode
        val newer = (0 until arr.length()).map { arr.getJSONObject(it) }
            .mapNotNull { o -> o.optString("tag_name").removePrefix("build-").toLongOrNull()?.let { it to o } }
            .filter { it.first > installed && !it.second.optBoolean("draft") }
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
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name").endsWith(".apk")) {
                return Release(code, latest.optString("name"), a.getString("browser_download_url"), notes.take(10))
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
        return out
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
