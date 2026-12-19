package com.example.playlistgrab

import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.MediaFormat

val httpClient: OkHttpClient by lazy { OkHttpClient() }

/** NewPipe Extractor needs an HTTP backend; this one uses OkHttp. */
private class NpDownloader(private val client: OkHttpClient) : Downloader() {
    override fun execute(request: Request): Response {
        val method = request.httpMethod()
        val data = request.dataToSend()
        val body = when {
            data != null -> data.toRequestBody(null)
            method == "POST" || method == "PUT" -> ByteArray(0).toRequestBody("text/plain".toMediaTypeOrNull())
            else -> null
        }
        val b = okhttp3.Request.Builder().url(request.url()).method(method, body)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; rv:128.0) Gecko/20100101 Firefox/128.0")
        request.headers().forEach { (k, values) ->
            b.removeHeader(k)
            values.forEach { b.addHeader(k, it) }
        }
        client.newCall(b.build()).execute().use { r ->
            if (r.code == 429) throw ReCaptchaException("Rate limited", request.url())
            return Response(
                r.code, r.message, r.headers.toMultimap(),
                r.body?.string(), r.request.url.toString()
            )
        }
    }
}

object AudioSource {
    private val init by lazy { NewPipe.init(NpDownloader(httpClient)) }

    /** Finds the best-matching song on YouTube Music and returns its best M4A audio stream. */
    fun find(track: TrackInfo): AudioStream {
        init
        val yt = ServiceList.YouTube
        val query = yt.searchQHFactory.fromQuery(
            "${track.title} ${track.artist}",
            listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS),
            ""
        )
        val hit = SearchInfo.getInfo(yt, query).relatedItems
            .filterIsInstance<StreamInfoItem>().firstOrNull()
            ?: error("No match found")
        return StreamInfo.getInfo(hit.url).audioStreams
            .filter { it.format == MediaFormat.M4A && it.isUrl }
            .maxByOrNull { it.averageBitrate }
            ?: error("No audio stream available")
    }
}
