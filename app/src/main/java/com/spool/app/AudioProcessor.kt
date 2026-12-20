package com.spool.app

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import kotlinx.coroutines.CancellationException
import java.io.File
import java.nio.ByteOrder

/** Writes 16-bit PCM to an AAC .m4a file. */
private class AacWriter(file: File, private val sampleRate: Int, private val channels: Int) : AutoCloseable {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var muxStarted = false
    private var eos = false
    private var framesFed = 0L

    init {
        val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels)
        f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        f.setInteger(MediaFormat.KEY_BIT_RATE, 64_000 * channels)
        f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1 shl 16)
        codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    fun write(pcm: ShortArray, count: Int) {
        var off = 0
        while (off < count) {
            val ii = codec.dequeueInputBuffer(10_000)
            if (ii < 0) {
                drain(0)
                continue
            }
            val buf = codec.getInputBuffer(ii)!!
            buf.clear()
            var n = minOf(count - off, buf.capacity() / 2)
            n -= n % channels
            if (n <= 0) error("Audio encoder buffer too small")
            buf.order(ByteOrder.nativeOrder()).asShortBuffer().put(pcm, off, n)
            codec.queueInputBuffer(ii, 0, n * 2, framesFed * 1_000_000L / sampleRate, 0)
            framesFed += n / channels
            off += n
            drain(0)
        }
    }

    private fun drain(timeoutUs: Long) {
        while (true) {
            val oi = codec.dequeueOutputBuffer(info, timeoutUs)
            when {
                oi == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                    muxStarted = true
                }
                oi >= 0 -> {
                    val out = codec.getOutputBuffer(oi)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && muxStarted) {
                        out.position(info.offset)
                        out.limit(info.offset + info.size)
                        muxer.writeSampleData(track, out, info)
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        eos = true
                        return
                    }
                }
            }
        }
    }

    fun finish() {
        val endPts = framesFed * 1_000_000L / sampleRate
        while (true) {
            val ii = codec.dequeueInputBuffer(10_000)
            if (ii >= 0) {
                codec.queueInputBuffer(ii, 0, 0, endPts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                break
            }
            drain(0)
        }
        var guard = 0
        while (!eos && guard++ < 2000) drain(10_000)
    }

    override fun close() {
        try { codec.stop() } catch (_: Exception) {}
        codec.release()
        try { if (muxStarted) muxer.stop() } catch (_: Exception) {}
        muxer.release()
    }
}

/** Trims silence from the ends of a track and/or fades it out, writing a new .m4a file. */
object AudioProcessor {
    private const val WINDOW_US = 50_000L

    private fun threshold(rms: FloatArray): Float {
        val sorted = rms.copyOf().also { it.sort() }
        val p10 = sorted[(sorted.size * 0.10).toInt().coerceAtMost(sorted.size - 1)]
        return (p10 * 3f).coerceIn(0.003f, 0.02f)
    }

    fun process(ctx: Context, uri: Uri, trim: Boolean, fadeOutSec: Float, cancelled: () -> Boolean): File {
        var start = 0L
        var end = Long.MAX_VALUE
        if (trim) {
            val (dur, rms) = ChapterEngine.scan(ctx, uri, cancelled) { }
            val total = if (dur > 0) dur else rms.size * WINDOW_US
            end = total
            if (rms.isNotEmpty()) {
                val thr = threshold(rms)
                val first = rms.indexOfFirst { it > thr }
                val last = rms.indexOfLast { it > thr }
                if (first >= 0) {
                    // keep a little breathing room around the sound
                    start = maxOf(0, first - 3) * WINDOW_US
                    end = minOf(total, (last + 7) * WINDOW_US)
                }
            }
        }

        val dir = File(ctx.cacheDir, "processed").apply { mkdirs() }
        val out = File(dir, "p_${System.nanoTime()}.m4a")
        var writer: AacWriter? = null
        try {
            AudioDecoder(ctx, uri).use { d ->
                if (end == Long.MAX_VALUE && d.durationUs > 0) end = d.durationUs
                val fadeUs = (fadeOutSec * 1_000_000L).toLong()
                d.decode(start) { pcm, pts ->
                    if (cancelled()) throw CancellationException("cancelled")
                    val ch = d.channels
                    val sr = d.sampleRate
                    if (ch > 2) error("Trim and fade only work on mono or stereo audio")
                    val w = writer ?: AacWriter(out, sr, ch).also { writer = it }
                    val frames = pcm.size / ch
                    var firstF = 0
                    if (pts < start) firstF = minOf(frames.toLong(), (start - pts) * sr / 1_000_000L).toInt()
                    var lastF = frames
                    var keepGoing = true
                    if (end != Long.MAX_VALUE) {
                        val endF = (end - pts) * sr / 1_000_000L
                        if (endF <= 0) return@decode false
                        if (endF < frames) {
                            lastF = endF.toInt()
                            keepGoing = false
                        }
                    }
                    val n = lastF - firstF
                    if (n > 0) {
                        val buf = ShortArray(n * ch)
                        for (f in 0 until n) {
                            val t = pts + (firstF + f) * 1_000_000L / sr
                            var g = 1.0
                            val since = t - start
                            if (since < 10_000) g = maxOf(0.0, since / 10_000.0) // tiny fade-in avoids a click
                            if (fadeUs > 0 && end != Long.MAX_VALUE) {
                                val rem = end - t
                                if (rem < fadeUs) g *= maxOf(0.0, rem.toDouble() / fadeUs)
                            }
                            for (c in 0 until ch) {
                                val v = pcm[(firstF + f) * ch + c]
                                buf[f * ch + c] = if (g >= 0.999) v else (v * g).toInt().toShort()
                            }
                        }
                        w.write(buf, buf.size)
                    }
                    keepGoing
                }
            }
            val w = writer ?: error("Couldn't read any audio from that file")
            w.finish()
        } catch (e: Throwable) {
            out.delete()
            throw e
        } finally {
            writer?.close()
        }
        return out
    }
}
