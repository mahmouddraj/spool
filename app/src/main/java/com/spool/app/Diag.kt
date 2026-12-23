package com.spool.app

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A small in-memory log plus crash capture, so problems can be sent as one text report. No tokens are logged. */
object Diag {
    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private var lastPrefix = ""

    @Synchronized
    fun log(msg: String) {
        lines.addLast("${fmt.format(Date())} $msg")
        while (lines.size > 300) lines.removeFirst()
    }

    /** Logs progress text, skipping repeats that only differ by a counter ("Downloading 3/9"). */
    fun step(msg: String) {
        val prefix = msg.takeWhile { !it.isDigit() }
        if (prefix == lastPrefix) return
        lastPrefix = prefix
        log(msg)
    }

    fun error(where: String, e: Throwable) {
        log("ERROR $where: ${e::class.java.simpleName}: ${e.message}")
        e.stackTrace.take(6).forEach { log("    at $it") }
    }

    fun installCrashHandler(ctx: Context) {
        val app = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                error("CRASH in ${t.name}", e)
                File(app.filesDir, "last_crash.txt").writeText(
                    "Crash at ${Date()}\n${e.stackTraceToString().take(4000)}\n\nLog before the crash:\n" + snapshot()
                )
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(t, e)
        }
    }

    @Synchronized
    private fun snapshot() = lines.joinToString("\n")

    fun clear(ctx: Context) {
        synchronized(this) { lines.clear() }
        File(ctx.filesDir, "last_crash.txt").delete()
    }

    fun report(ctx: Context): String = buildString {
        appendLine("Spool report")
        appendLine("Build ${Updater.installedCode(ctx)} · Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Yoto: ${if (Yoto.isLoggedIn(ctx)) "logged in" else "not logged in"} · staged tracks: ${YotoState.files.size}")
        appendLine("YouTube downloader: ${AudioSource.lastCheckInfo(ctx)}${if (Yoto.expired) " · Yoto login expired" else ""}")
        appendLine("Busy: spool=${SpoolState.busy} upload=${YotoState.busy}")
        listOfNotNull(SpoolState.message, YotoState.message?.takeIf { !YotoState.success })
            .forEach { appendLine("Message: $it") }
        val crash = File(ctx.filesDir, "last_crash.txt")
        if (crash.exists()) {
            appendLine()
            appendLine("--- last crash ---")
            appendLine(crash.readText())
        }
        appendLine()
        appendLine("--- recent log ---")
        appendLine(snapshot().ifBlank { "(empty)" })
    }
}
