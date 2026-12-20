package com.example.playlistgrab

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.CancellationException
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipInputStream
import kotlin.math.sqrt

/** Decodes an audio file (any format Android supports) to 16-bit PCM. */
class AudioDecoder(ctx: Context, uri: Uri) : AutoCloseable {
    private val extractor = MediaExtractor()
    private val codec: MediaCodec
    val mime: String
    val durationUs: Long
    var sampleRate: Int
    var channels: Int

    init {
        extractor.setDataSource(ctx, uri, null)
        var fmt: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                extractor.selectTrack(i)
                fmt = f
                break
            }
        }
        if (fmt == null) {
            extractor.release()
            error("No audio track found in that file")
        }
        mime = fmt.getString(MediaFormat.KEY_MIME)!!
        durationUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
        sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        codec = MediaCodec.createDecoderByType(mime)
        codec.configure(fmt, null, null, 0)
        codec.start()
    }

    /** Decodes from [startUs]; [onPcm] gets each chunk and returns false to stop early. */
    fun decode(startUs: Long, onPcm: (pcm: ShortArray, ptsUs: Long) -> Boolean) {
        extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        codec.flush()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        while (!outputDone) {
            if (!inputDone) {
                val ii = codec.dequeueInputBuffer(10_000)
                if (ii >= 0) {
                    val buf = codec.getInputBuffer(ii)!!
                    val n = extractor.readSampleData(buf, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(ii, 0, n, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val oi = codec.dequeueOutputBuffer(info, 10_000)
            if (oi >= 0) {
                if (info.size > 0) {
                    val out = codec.getOutputBuffer(oi)!!
                    out.position(info.offset)
                    out.limit(info.offset + info.size)
                    val sb = out.order(ByteOrder.nativeOrder()).asShortBuffer()
                    val pcm = ShortArray(sb.remaining())
                    sb.get(pcm)
                    if (!onPcm(pcm, info.presentationTimeUs)) outputDone = true
                }
                codec.releaseOutputBuffer(oi, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
            } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val nf = codec.outputFormat
                sampleRate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            }
        }
    }

    override fun close() {
        try { codec.stop() } catch (_: Exception) {}
        codec.release()
        extractor.release()
    }
}

/** Downloads and unpacks the small offline English speech model on first use. */
object ModelManager {
    private const val NAME = "vosk-model-small-en-us-0.15"
    private const val URL = "https://alphacephei.com/vosk/models/$NAME.zip"

    fun ensure(ctx: Context, onStatus: (String) -> Unit): Model {
        val dir = File(ctx.filesDir, NAME)
        val ready = File(dir, ".ready")
        if (!ready.exists()) {
            dir.deleteRecursively()
            onStatus("Downloading speech model (~40 MB)…")
            val zip = File(ctx.cacheDir, "$NAME.zip")
            httpClient.newCall(Request.Builder().url(URL).build()).execute().use { r ->
                if (!r.isSuccessful) error("Model download failed (HTTP ${r.code})")
                zip.outputStream().use { r.body!!.byteStream().copyTo(it) }
            }
            onStatus("Unpacking speech model…")
            unzip(zip, ctx.filesDir)
            zip.delete()
            ready.writeText("ok")
        }
        LibVosk.setLogLevel(LogLevel.WARNINGS)
        return Model(dir.absolutePath)
    }

    private fun unzip(zip: File, dest: File) {
        val base = dest.canonicalPath + File.separator
        ZipInputStream(zip.inputStream().buffered()).use { zin ->
            var e = zin.nextEntry
            while (e != null) {
                val out = File(dest, e.name)
                if (!out.canonicalPath.startsWith(base)) error("Bad zip entry")
                if (e.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zin.copyTo(it) }
                }
                e = zin.nextEntry
            }
        }
    }
}

class Pause(val speechStartUs: Long, val lengthMs: Int)
class Found(val startUs: Long, val title: String)

object ChapterEngine {
    private const val WINDOW_MS = 50
    private const val MIN_PAUSE_MS = 1500
    private const val MAX_CANDIDATES = 500
    private const val CLIP_US = 5_000_000L

    private val KEYWORDS = listOf(
        "chapter", "part", "book", "prologue", "epilogue",
        "introduction", "preface", "foreword", "afterword"
    )
    private val NEEDS_NUMBER = setOf("chapter", "part", "book")
    private val NUMBER_WORDS = listOf(
        "zero", "oh", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen",
        "nineteen", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety",
        "hundred", "first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth",
        "ninth", "tenth", "eleventh", "twelfth", "and"
    )
    private val MATCH = Regex(
        "^(?:\\[unk]\\s*)*(${KEYWORDS.joinToString("|")})\\b\\s*(.*)$"
    )

    /** Loudness (RMS) of every 50 ms window across the whole file. */
    fun scan(
        ctx: Context, uri: Uri, cancelled: () -> Boolean,
        onProgress: (Float) -> Unit
    ): Pair<Long, FloatArray> {
        AudioDecoder(ctx, uri).use { d ->
            val rms = ArrayList<Float>()
            var sumSq = 0.0
            var count = 0
            var frames = 0
            d.decode(0) { pcm, pts ->
                if (cancelled()) throw CancellationException("cancelled")
                val ch = d.channels
                val winFrames = d.sampleRate * WINDOW_MS / 1000
                var i = 0
                while (i + ch <= pcm.size) {
                    for (c in 0 until ch) {
                        val v = pcm[i + c] / 32768.0
                        sumSq += v * v
                    }
                    count += ch
                    frames++
                    if (frames >= winFrames) {
                        rms.add(sqrt(sumSq / count).toFloat())
                        sumSq = 0.0
                        count = 0
                        frames = 0
                    }
                    i += ch
                }
                if (d.durationUs > 0) onProgress((pts.toFloat() / d.durationUs).coerceIn(0f, 1f))
                true
            }
            return d.durationUs to rms.toFloatArray()
        }
    }

    /** Long quiet gaps. Returns where speech resumes after each one. */
    fun findPauses(rms: FloatArray, minPauseMs: Int = MIN_PAUSE_MS, cap: Int = MAX_CANDIDATES): List<Pause> {
        if (rms.isEmpty()) return emptyList()
        val sorted = rms.copyOf().also { it.sort() }
        val floor = sorted[(sorted.size * 0.10).toInt()]
        val threshold = (floor * 3f).coerceIn(0.003f, 0.02f)
        val minWindows = minPauseMs / WINDOW_MS
        val found = ArrayList<Pause>()
        var run = 0
        for (i in rms.indices) {
            if (rms[i] < threshold) {
                run++
            } else {
                if (run >= minWindows) found.add(Pause(i * WINDOW_MS * 1000L, run * WINDOW_MS))
                run = 0
            }
        }
        // Chapter breaks tend to have the longest pauses; cap the work
        return found.sortedByDescending { it.lengthMs }.take(cap).sortedBy { it.speechStartUs }
    }

    /** Song mode: cut in the middle of each long silence, ignoring tracks shorter than [minTrackUs]. */
    fun songCuts(pauses: List<Pause>, durationUs: Long, minTrackUs: Long = 20_000_000L): List<Long> {
        val cuts = arrayListOf(0L)
        for (p in pauses.sortedBy { it.speechStartUs }) {
            val mid = p.speechStartUs - p.lengthMs * 500L // silence start + half its length
            if (mid - cuts.last() < minTrackUs) continue
            if (durationUs > 0 && durationUs - mid < minTrackUs) continue
            cuts.add(mid)
        }
        return cuts
    }

    /** Listens to the first few seconds after each candidate for "chapter three", "part two" etc. */
    fun detect(
        ctx: Context, uri: Uri, model: Model, candidatesUs: List<Long>,
        cancelled: () -> Boolean, onProgress: (done: Int, total: Int) -> Unit
    ): List<Found> {
        val grammar = JSONArray((KEYWORDS + NUMBER_WORDS + "[unk]")).toString()
        val rec = Recognizer(model, 16000f, grammar)
        val hits = ArrayList<Found>()
        try {
            AudioDecoder(ctx, uri).use { d ->
                for ((n, t) in candidatesUs.withIndex()) {
                    if (cancelled()) throw CancellationException("cancelled")
                    onProgress(n, candidatesUs.size)
                    val pcm = readMono16k(d, t, CLIP_US)
                    if (pcm.isEmpty()) continue
                    rec.acceptWaveForm(pcm, pcm.size)
                    val text = JSONObject(rec.finalResult).optString("text")
                    rec.reset()
                    parseTitle(text)?.let { hits.add(Found(t, it)) }
                }
            }
        } finally {
            rec.close()
        }
        // Drop repeats within 30 s of an earlier hit
        val out = ArrayList<Found>()
        for (h in hits.sortedBy { it.startUs }) {
            if (out.isEmpty() || h.startUs - out.last().startUs > 30_000_000L) out.add(h)
        }
        return out
    }

    private fun parseTitle(text: String): String? {
        val m = MATCH.find(text.trim()) ?: return null
        val kw = m.groupValues[1]
        val rest = m.groupValues[2].replace("[unk]", "").trim()
        if (kw in NEEDS_NUMBER && rest.isEmpty()) return null
        return "$kw $rest".trim().split(" ").filter { it.isNotEmpty() }
            .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
    }

    /** Decodes [lenUs] of audio from [startUs] as mono 16 kHz, which is what the recognizer wants. */
    private fun readMono16k(d: AudioDecoder, startUs: Long, lenUs: Long): ShortArray {
        var mono = ShortArray(d.sampleRate * 6)
        var n = 0
        d.decode(startUs) { pcm, pts ->
            val ch = d.channels
            val rate = d.sampleRate
            val frames = pcm.size / ch
            var keepGoing = true
            for (f in 0 until frames) {
                val tUs = pts + f * 1_000_000L / rate
                if (tUs < startUs) continue
                if (tUs >= startUs + lenUs) {
                    keepGoing = false
                    break
                }
                var sum = 0
                for (c in 0 until ch) sum += pcm[f * ch + c]
                if (n == mono.size) mono = mono.copyOf(n * 2)
                mono[n++] = (sum / ch).toShort()
            }
            keepGoing
        }
        if (n == 0) return ShortArray(0)
        val outLen = (n.toLong() * 16000 / d.sampleRate).toInt()
        val out = ShortArray(outLen)
        val ratio = d.sampleRate / 16000.0
        for (i in 0 until outLen) {
            val pos = i * ratio
            val i0 = pos.toInt().coerceAtMost(n - 1)
            val i1 = (i0 + 1).coerceAtMost(n - 1)
            val frac = pos - i0
            out[i] = (mono[i0] * (1 - frac) + mono[i1] * frac).toInt().toShort()
        }
        return out
    }

    /**
     * Copies [startUs, endUs) into [out] without re-encoding. Returns the file extension.
     * Supports AAC (.m4a/.m4b), MP3 and Opus.
     */
    fun cutSegment(ctx: Context, uri: Uri, startUs: Long, endUs: Long, out: File): String {
        val ex = MediaExtractor()
        ex.setDataSource(ctx, uri, null)
        try {
            var fmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    ex.selectTrack(i)
                    fmt = f
                    break
                }
            }
            if (fmt == null) error("No audio track found")
            val mime = fmt.getString(MediaFormat.KEY_MIME)!!
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val buf = ByteBuffer.allocate(1 shl 20)
            val info = MediaCodec.BufferInfo()

            when (mime) {
                "audio/mpeg" -> {
                    out.outputStream().buffered().use { os ->
                        while (true) {
                            val n = ex.readSampleData(buf, 0)
                            if (n < 0) break
                            val t = ex.sampleTime
                            if (t >= endUs) break
                            if (t >= startUs) os.write(buf.array(), 0, n)
                            ex.advance()
                        }
                    }
                    return "mp3"
                }
                "audio/mp4a-latm", "audio/opus" -> {
                    val isOpus = mime == "audio/opus"
                    if (isOpus && Build.VERSION.SDK_INT < 29) error("Opus splitting needs Android 10+")
                    val mux = MediaMuxer(
                        out.absolutePath,
                        if (isOpus) MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG
                        else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
                    )
                    val track = mux.addTrack(fmt)
                    mux.start()
                    try {
                        while (true) {
                            val n = ex.readSampleData(buf, 0)
                            if (n < 0) break
                            val t = ex.sampleTime
                            if (t >= endUs) break
                            if (t >= startUs) {
                                info.set(0, n, t - startUs, ex.sampleFlags)
                                mux.writeSampleData(track, buf, info)
                            }
                            ex.advance()
                        }
                    } finally {
                        try { mux.stop() } catch (_: Exception) {}
                        mux.release()
                    }
                    return if (isOpus) "ogg" else "m4a"
                }
                else -> error("Can't split $mime files yet. m4b, m4a, mp3 and opus work.")
            }
        } finally {
            ex.release()
        }
    }
}
