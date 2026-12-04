package com.soundhoreg.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import java.net.HttpURLConnection
import java.net.URL

data class StreamItem(
    val url: String,
    val title: String,
    val channel: String = "",
    val durationSec: Long = 0L,
    val views: Long = -1L,
    val thumb: String = "",
    val contain: Boolean = false
)

class ResolvedStream(
    val title: String,
    val videoUrl: String?,
    val audioUrl: String?,
    val hlsUrl: String?,
    val label: String,
    val error: String? = null,
    val channel: String = "",
    val views: Long = -1L,
    val dateText: String = "",
    val description: String = "",
    val related: List<StreamItem> = emptyList()
)

/** Downloader untuk NewPipeExtractor berbasis HttpURLConnection. */
class NewPipeDownloader : Downloader() {
    override fun execute(request: Request): Response {
        val conn = URL(request.url()).openConnection() as HttpURLConnection
        conn.connectTimeout = 30000
        conn.readTimeout = 30000
        conn.requestMethod = request.httpMethod()
        conn.setRequestProperty(
            "User-Agent",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
        )
        for ((name, values) in request.headers()) {
            conn.setRequestProperty(name, values.firstOrNull() ?: "")
            for (i in 1 until values.size) conn.addRequestProperty(name, values[i])
        }
        val data = request.dataToSend()
        if (data != null) {
            conn.doOutput = true
            conn.outputStream.use { it.write(data) }
        }
        val code = conn.responseCode
        if (code == 429) {
            conn.disconnect()
            throw ReCaptchaException("reCaptcha Challenge requested", request.url())
        }
        val stream = if (code >= 400) conn.errorStream else conn.inputStream
        val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
        val headers = HashMap<String, List<String>>()
        for ((k, v) in conn.headerFields) {
            if (k != null) headers[k] = v
        }
        val latest = conn.url.toString()
        val message = conn.responseMessage ?: ""
        conn.disconnect()
        return Response(code, message, headers, body, latest)
    }
}

object StreamEngine {
    private var inited = false

    @Synchronized
    private fun ensureInit() {
        if (!inited) {
            NewPipe.init(NewPipeDownloader(), Localization("id", "ID"), ContentCountry("ID"))
            inited = true
        }
    }

    fun watchUrl(id: String): String = "https://www.youtube.com/watch?v=$id"

    fun resolve(url: String, maxHeight: Int): ResolvedStream {
        return try {
            resolveInternal(url, maxHeight)
        } catch (e: Throwable) {
            ResolvedStream("", null, null, null, "", e.message ?: e.javaClass.simpleName)
        }
    }

    private fun pickAudio(list: List<AudioStream>): AudioStream? {
        if (list.isEmpty()) return null
        val originals = list.filter { it.audioTrackType?.name == "ORIGINAL" }
        val pool = if (originals.isNotEmpty()) originals
        else list.filter { it.audioTrackType == null }.ifEmpty { list }
        val m4a = pool.filter { it.format == MediaFormat.M4A }
        return (if (m4a.isNotEmpty()) m4a else pool).maxByOrNull { it.averageBitrate }
    }

    private fun resolveInternal(url: String, maxHeight: Int): ResolvedStream {
        ensureInit()
        val info = StreamInfo.getInfo(ServiceList.YouTube, url)
        val title = info.name ?: "YouTube"
        val channel = info.uploaderName ?: ""
        val views = info.viewCount
        val dateText = info.textualUploadDate ?: ""
        val desc = (info.description?.content ?: "").replace(Regex("<[^>]*>"), "")
        val related: List<StreamItem> = try {
            info.relatedItems.filterIsInstance<StreamInfoItem>().take(30).map { toItem(it) }
        } catch (e: Throwable) {
            emptyList()
        }

        fun res(v: String?, a: String?, hls: String?, label: String) = ResolvedStream(
            title = title, videoUrl = v, audioUrl = a, hlsUrl = hls, label = label,
            channel = channel, views = views, dateText = dateText, description = desc, related = related
        )

        if (info.streamType == StreamType.LIVE_STREAM || info.streamType == StreamType.AUDIO_LIVE_STREAM) {
            val hls = info.hlsUrl
            if (!hls.isNullOrEmpty()) return res(null, null, hls, "Live")
        }

        val audio = pickAudio(
            info.audioStreams.filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.isUrl }
        )
        if (maxHeight == 0) {
            if (audio == null) return ResolvedStream(title, null, null, null, "", "Tidak ada stream audio")
            return res(null, audio.content, null, "Audio")
        }

        val videoOnly: List<VideoStream> = info.videoOnlyStreams.filter {
            it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.isUrl && it.height in 1..maxHeight
        }
        // Utamakan H.264 (MPEG_4) agar aman di decoder hardware TV/HP, lalu resolusi tertinggi.
        val avc = videoOnly.filter { it.format == MediaFormat.MPEG_4 }
        val bestVideo = (if (avc.isNotEmpty()) avc else videoOnly)
            .maxWithOrNull(compareBy<VideoStream>({ it.height }, { it.bitrate }))
        if (bestVideo != null && audio != null) {
            return res(bestVideo.content, audio.content, null, "${bestVideo.height}p")
        }

        val muxedAll = info.videoStreams
            .filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.isUrl }
        val muxed = muxedAll.filter { it.height in 1..maxHeight }.maxByOrNull { it.height }
            ?: muxedAll.minByOrNull { it.height }
        if (muxed != null) {
            return res(muxed.content, null, null, "${muxed.height}p")
        }
        if (audio != null) return res(null, audio.content, null, "Audio")
        return ResolvedStream(title, null, null, null, "", "Tidak ada stream yang bisa diputar")
    }

    fun search(query: String): List<StreamItem> {
        ensureInit()
        val svc = ServiceList.YouTube
        val handler = svc.searchQHFactory.fromQuery(query, listOf("videos"), "")
        val info = SearchInfo.getInfo(svc, handler)
        return info.relatedItems
            .filterIsInstance<StreamInfoItem>()
            .take(25)
            .map { toItem(it) }
    }

    private fun toItem(i: StreamInfoItem): StreamItem {
        val id = YouTubeHelper.extractVideoId(i.url)
        return StreamItem(
            i.url,
            i.name ?: "",
            i.uploaderName ?: "",
            i.duration,
            i.viewCount,
            if (id != null) "https://i.ytimg.com/vi/$id/mqdefault.jpg" else ""
        )
    }

    fun playlist(url: String): List<StreamItem> {
        ensureInit()
        val info = PlaylistInfo.getInfo(ServiceList.YouTube, url)
        return info.relatedItems.map { toItem(it) }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    fun buildMediaSource(r: ResolvedStream): MediaSource {
        val hls = r.hlsUrl
        if (hls != null) {
            return HlsMediaSource.Factory(DefaultHttpDataSource.Factory()).createMediaSource(MediaItem.fromUri(hls))
        }
        val progressive = ProgressiveMediaSource.Factory(DataSource.Factory { YoutubeChunkDataSource() })
        val v = r.videoUrl?.let { progressive.createMediaSource(MediaItem.fromUri(it)) }
        val a = r.audioUrl?.let { progressive.createMediaSource(MediaItem.fromUri(it)) }
        return when {
            v != null && a != null -> MergingMediaSource(v, a)
            v != null -> v
            a != null -> a
            else -> throw IllegalStateException("Tidak ada stream")
        }
    }
}

/**
 * DataSource untuk googlevideo.com: mengunduh per potongan 10 MB memakai parameter "range"
 * (menghindari throttling YouTube) dan memilih User-Agent sesuai klien stream (c=IOS/ANDROID/WEB).
 * Untuk URL lain, diteruskan apa adanya.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class YoutubeChunkDataSource : DataSource {

    private companion object {
        const val CHUNK = 10L * 1024L * 1024L
    }

    private val listeners = ArrayList<TransferListener>()
    private var upstream: DefaultHttpDataSource? = null
    private var spec: DataSpec? = null
    private var chunked = false
    private var position = 0L
    private var end = 0L
    private var chunkEnd = 0L

    override fun addTransferListener(transferListener: TransferListener) {
        listeners.add(transferListener)
    }

    private fun userAgentFor(uri: Uri): String = when (uri.getQueryParameter("c")) {
        "IOS" -> "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
        "ANDROID" -> "com.google.android.youtube/20.10.38 (Linux; U; Android 11) gzip"
        else -> "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
    }

    private fun newUpstream(uri: Uri): DefaultHttpDataSource {
        val ds = DefaultHttpDataSource.Factory()
            .setUserAgent(userAgentFor(uri))
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(15000)
            .setAllowCrossProtocolRedirects(true)
            .createDataSource()
        for (l in listeners) ds.addTransferListener(l)
        return ds
    }

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        val uri = dataSpec.uri
        val clen = uri.getQueryParameter("clen")?.toLongOrNull()
        val isGoogle = uri.host?.endsWith("googlevideo.com") == true
        if (!isGoogle || clen == null || uri.getQueryParameter("range") != null) {
            chunked = false
            val u = newUpstream(uri)
            upstream = u
            return u.open(dataSpec)
        }
        chunked = true
        position = dataSpec.position
        end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) clen else minOf(clen, position + dataSpec.length)
        chunkEnd = position
        if (position < end) openChunk()
        return end - position
    }

    private fun openChunk() {
        val s = spec ?: return
        chunkEnd = minOf(end, position + CHUNK)
        val u = s.uri.buildUpon().appendQueryParameter("range", "$position-${chunkEnd - 1}").build()
        upstream?.close()
        val ds = newUpstream(u)
        upstream = ds
        ds.open(
            DataSpec.Builder()
                .setUri(u)
                .setFlags(s.flags and DataSpec.FLAG_ALLOW_GZIP.inv())
                .build()
        )
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (!chunked) {
            val up = upstream ?: return C.RESULT_END_OF_INPUT
            return up.read(buffer, offset, length)
        }
        if (position >= end) return C.RESULT_END_OF_INPUT
        if (position >= chunkEnd || upstream == null) openChunk()
        var n = upstream?.read(buffer, offset, length) ?: return C.RESULT_END_OF_INPUT
        if (n == C.RESULT_END_OF_INPUT) {
            // potongan berakhir lebih awal: buka ulang dari posisi sekarang
            if (position >= end) return C.RESULT_END_OF_INPUT
            openChunk()
            n = upstream?.read(buffer, offset, length) ?: return C.RESULT_END_OF_INPUT
            if (n == C.RESULT_END_OF_INPUT) return C.RESULT_END_OF_INPUT
        }
        position += n
        return n
    }

    override fun getUri(): Uri? = spec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream?.responseHeaders ?: emptyMap()

    override fun close() {
        try {
            upstream?.close()
        } finally {
            upstream = null
            spec = null
            chunked = false
        }
    }
}
