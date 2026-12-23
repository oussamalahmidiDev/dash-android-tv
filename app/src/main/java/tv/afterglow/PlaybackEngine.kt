@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.afterglow

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.Util
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import okhttp3.Request
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

internal data class Prepared(val item: MediaItem, val factory: DataSource.Factory, val engine: TorrentEngine? = null) {
    val torrent get() = engine != null
}

internal const val DefaultPlayerUserAgent = "AndroidXMedia3/1.9.2"
internal const val InitialBufferMs = 1_000
internal const val RebufferMs = 2_000
internal const val LiveRewindMs = 30_000L
internal const val ForwardBufferMinMs = 30_000
internal const val ForwardBufferMaxMs = 60_000
internal const val BackBufferMs = 30_000
internal const val DirectMediaCacheMaxBytes = 256L * 1024 * 1024

private object MediaDiskCache {
    @Volatile private var instance: SimpleCache? = null

    fun get(context: Context): SimpleCache? = instance ?: synchronized(this) {
        instance ?: attempt {
            val dir = File(context.applicationContext.cacheDir, "media-cache")
            dir.mkdirs()
            SimpleCache(
                dir,
                LeastRecentlyUsedCacheEvictor(DirectMediaCacheMaxBytes),
                StandaloneDatabaseProvider(context.applicationContext)
            )
        }?.also { instance = it }
    }
}

internal fun effectiveStreamUserAgent(headers: Map<String, String>): String =
    headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
        ?.takeIf { it.isNotBlank() }
        ?: DefaultPlayerUserAgent

private val directFileExtensions = setOf(
    "m3u8", "mpd", "ism", "isml", "mp4", "m4v", "mkv", "webm", "mov", "ts", "m2ts", "avi"
)

internal fun sniffStreamMimeType(finalUrlPath: String, contentType: String?, bodyPrefix: String?): String? {
    val ext = finalUrlPath.substringAfterLast('.', "").lowercase(Locale.ROOT)
    when (ext) {
        "m3u8" -> return MimeTypes.APPLICATION_M3U8
        "mpd" -> return MimeTypes.APPLICATION_MPD
    }
    val cleanType = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
    when (cleanType) {
        "application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl" ->
            return MimeTypes.APPLICATION_M3U8
        MimeTypes.APPLICATION_MPD -> return MimeTypes.APPLICATION_MPD
    }
    val prefix = bodyPrefix?.trimStart()?.lowercase(Locale.ROOT).orEmpty()
    return when {
        prefix.startsWith("#extm3u") -> MimeTypes.APPLICATION_M3U8
        prefix.startsWith("<mpd") || (prefix.startsWith("<?xml") && prefix.contains("<mpd")) -> MimeTypes.APPLICATION_MPD
        else -> null
    }
}

internal fun direct(context: Context, source: Source, useCache: Boolean = true): Prepared {
    val rawUrl = checkNotNull(source.url)
    if (rawUrl.startsWith("file://", ignoreCase = true) || rawUrl.startsWith("/")) {
        val uri = if (rawUrl.startsWith("/")) Uri.fromFile(File(rawUrl)) else Uri.parse(rawUrl)
        val path = uri.path
        if (path.isNullOrBlank() || !File(path).isFile) {
            throw FeedError("This downloaded file is no longer available on this device.")
        }
        val item = MediaItem.Builder()
            .setUri(uri)
            .setMimeType(source.mime)
            .setSubtitleConfigurations(subtitleConfigurations(source))
            .build()
        return Prepared(item, DefaultDataSource.Factory(context))
    }
    val url = Network.checked(rawUrl, source.allowHttp)
    val userAgent = effectiveStreamUserAgent(source.headers)
    val client = Network.client(source.allowHttp).newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .addInterceptor { chain ->
            val builder = chain.request().newBuilder()
            source.headers.forEach { (name, value) ->
                builder.header(name, value)
            }
            chain.proceed(builder.build())
        }.build()
    val extension = url.encodedPath.substringAfterLast('.').lowercase(Locale.ROOT)
    val rawUrlLower = url.toString().lowercase(Locale.ROOT)
    var playbackUrl = url
    var type = source.mime ?: when {
        rawUrlLower.contains(".m3u8") -> MimeTypes.APPLICATION_M3U8
        rawUrlLower.contains(".mpd") -> MimeTypes.APPLICATION_MPD
        else -> null
    }
    if (type == null && extension !in directFileExtensions) {
        var returnedHtml = false
        type = attempt {
            // Skip HEAD (addon proxies often hang on HEAD) and use one Range GET to detect HLS/MPD and resolve redirects.
            val call = client.newCall(
                Request.Builder().get().url(url)
                    .header("User-Agent", userAgent)
                    .header("Range", "bytes=0-1023")
                    .build()
            )
            call.timeout().timeout(15_000L, TimeUnit.MILLISECONDS)
            call.execute().use { response ->
                if (!response.isSuccessful && response.code != 206) return@use null
                val finalUrl = response.request.url
                if (finalUrl != url && (finalUrl.isHttps || source.allowHttp)) {
                    playbackUrl = finalUrl
                }
                val contentType = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
                val prefix = response.body?.source()?.let { bodySource ->
                    bodySource.request(1024)
                    val count = minOf(1024L, bodySource.buffer.size)
                    bodySource.buffer.clone().readString(count, Charsets.UTF_8)
                }
                val detected = sniffStreamMimeType(finalUrl.encodedPath, contentType, prefix)
                if (detected == null && contentType == "text/html") {
                    val trimmed = prefix?.trimStart()?.lowercase(Locale.ROOT).orEmpty()
                    if (trimmed.startsWith("<!doctype") || trimmed.startsWith("<html")) {
                        returnedHtml = true
                    }
                }
                detected
            }
        }
        if (returnedHtml) {
            throw FeedError("This web source returned a webpage instead of a playable stream.")
        }
    }
    val isAdaptiveManifest = type == MimeTypes.APPLICATION_M3U8 || type == MimeTypes.APPLICATION_MPD
    val itemBuilder = MediaItem.Builder()
        .setUri(playbackUrl.toString())
        .setMimeType(type)
        .setSubtitleConfigurations(subtitleConfigurations(source))
    if (useCache && !isAdaptiveManifest) {
        // Stable cache key based on original stream URL so rotated redirect tokens still hit disk cache.
        itemBuilder.setCustomCacheKey("vod:${digest(url.toString())}")
    }
    val item = itemBuilder.build()
    val okHttp = OkHttpDataSource.Factory(client)
        .setUserAgent(userAgent)
    val upstream: DataSource.Factory = if (useCache) {
        MediaDiskCache.get(context)?.let { diskCache ->
            CacheDataSource.Factory()
                .setCache(diskCache)
                .setUpstreamDataSourceFactory(okHttp)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        } ?: okHttp
    } else okHttp
    val factory = DefaultDataSource.Factory(context, upstream)
    return Prepared(item, factory)
}

private fun subtitleConfigurations(source: Source) = source.subtitles.mapNotNull { subtitle ->
    val uri = subtitle.url.httpUrl()?.takeIf { it.isHttps || source.allowHttp } ?: return@mapNotNull null
    val mime = when (uri.encodedPath.substringAfterLast('.').lowercase(Locale.ROOT)) {
        "vtt" -> MimeTypes.TEXT_VTT
        "ttml", "dfxp", "xml" -> MimeTypes.APPLICATION_TTML
        "ssa", "ass" -> MimeTypes.TEXT_SSA
        else -> MimeTypes.APPLICATION_SUBRIP
    }
    MediaItem.SubtitleConfiguration.Builder(Uri.parse(uri.toString())).setMimeType(mime)
        .setLanguage(subtitle.language).build()
}

internal fun torrentMedia(engine: TorrentEngine, video: TorrentVideo, source: Source): Prepared {
    val uri = Uri.Builder().scheme("torrent").authority("video").appendPath(video.name).build()
    val item = MediaItem.Builder().setUri(uri).setSubtitleConfigurations(subtitleConfigurations(source)).build()
    val videoFactory = engine.select(video)
    val subtitleFactory = OkHttpDataSource.Factory(Network.client(source.allowHttp))
    return Prepared(item, DataSource.Factory { TorrentMediaDataSource(videoFactory, subtitleFactory) }, engine)
}

private class TorrentMediaDataSource(
    private val video: DataSource.Factory, private val network: DataSource.Factory
) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var active: DataSource? = null

    override fun addTransferListener(listener: TransferListener) {
        if (listener !in listeners) {
            listeners += listener
            active?.addTransferListener(listener)
        }
    }

    override fun open(dataSpec: DataSpec): Long {
        val source = (if (dataSpec.uri.scheme == "torrent") video else network).createDataSource()
        listeners.forEach(source::addTransferListener)
        active = source
        return source.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int) = checkNotNull(active).read(buffer, offset, length)
    override fun getUri() = active?.uri
    override fun getResponseHeaders() = active?.responseHeaders.orEmpty()
    override fun close() {
        try { active?.close() } finally { active = null }
    }
}

internal fun liveRewindTarget(currentPosition: Long, rewindAmountMs: Long = LiveRewindMs): Long =
    (currentPosition - rewindAmountMs).coerceAtLeast(0L)

internal fun liveAdvanceTarget(currentPosition: Long, liveEdgePosition: Long, advanceAmountMs: Long = 10_000L): Long =
    (currentPosition + advanceAmountMs).coerceAtMost(liveEdgePosition)

internal fun shouldKeepPendingSeek(
    pendingTargetMs: Long,
    playerPositionMs: Long,
    elapsedSinceSeekMs: Long,
    isReady: Boolean
): Boolean {
    if (elapsedSinceSeekMs >= 3_000L) return false
    if (kotlin.math.abs(playerPositionMs - pendingTargetMs) <= 1_500L) return false
    if (isReady && elapsedSinceSeekMs >= 450L) return false
    return true
}

internal fun formatSeekDelta(deltaMs: Long): String {
    val sign = if (deltaMs >= 0L) "+" else "-"
    val totalSec = kotlin.math.abs(deltaMs) / 1000L
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return when {
        mins > 0 && secs > 0 -> "$sign${mins}m ${secs}s"
        mins > 0 -> "$sign${mins}m"
        else -> "$sign${secs}s"
    }
}

internal fun findMatchingAudioTrack(options: List<TrackOption>, preferredLanguage: String): TrackOption? {
    if (preferredLanguage.isBlank() || preferredLanguage.equals("Auto", ignoreCase = true)) return null
    return options.firstOrNull { track ->
        track.language.isNotBlank() && languagesMatch(track.language, preferredLanguage)
    } ?: options.firstOrNull { track ->
        languagesMatch(track.label, preferredLanguage)
    }
}

internal fun pickBestSource(sources: List<Source>, preferredQuality: String, p2p: Boolean): Source? {
    val playable = sources.filter { it.url != null || p2p }
    if (playable.isEmpty()) return null
    val target = preferredQuality.lowercase(Locale.ROOT)
    val targetScore = qualityScore(target)

    return playable.minWithOrNull(
        compareBy<Source> {
            val score = qualityScore(sourceQuality(it))
            kotlin.math.abs(score - targetScore)
        }
            .thenByDescending { it.url != null }
            .thenByDescending { it.seedCount() ?: 0 }
    )
}

private fun qualityScore(qualityStr: String?): Int {
    val q = qualityStr?.lowercase(Locale.ROOT) ?: return 1080
    return when {
        q.contains("4k") || q.contains("2160") -> 2160
        q.contains("1440") -> 1440
        q.contains("1080") || q.contains("fhd") -> 1080
        q.contains("720") || q.contains("hd") -> 720
        q.contains("480") || q.contains("sd") -> 480
        else -> 1080
    }
}

internal fun shouldAllowAudioPassthrough(
    isRawOrUnknown: Boolean,
    delegateSupportsCompressed: Boolean,
    delegateSupportsPcm: Boolean,
    hasMediaCodecDecoder: Boolean
): Boolean {
    if (isRawOrUnknown) return delegateSupportsCompressed
    if (!delegateSupportsCompressed) return false
    return !(delegateSupportsPcm && hasMediaCodecDecoder)
}

internal fun hasFfmpegAudioDecoder(mimeType: String?): Boolean {
    if (mimeType.isNullOrBlank()) return false
    return try {
        FfmpegLibrary.isAvailable() && FfmpegLibrary.supportsFormat(mimeType)
    } catch (_: Throwable) {
        false
    }
}

internal fun isRecoverableLiveError(errorCode: Int, httpStatusCode: Int? = null): Boolean = when (errorCode) {
    PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW,
    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED -> true
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
        httpStatusCode == null || httpStatusCode == 404 || httpStatusCode == 408 || httpStatusCode == 429 || httpStatusCode >= 500
    else -> false
}

internal fun playbackHttpStatusCode(error: PlaybackException): Int? =
    generateSequence<Throwable>(error) { it.cause }
        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
        .firstOrNull()
        ?.responseCode

internal class LiveRecoveryBudget(
    private val maxAttemptsInWindow: Int = 5,
    private val windowMs: Long = 60_000L
) {
    private val attemptTimestamps = ArrayDeque<Long>()

    fun nextDelayMs(nowMs: Long): Long? {
        while (attemptTimestamps.isNotEmpty() && nowMs - attemptTimestamps.first() > windowMs) {
            attemptTimestamps.removeFirst()
        }
        if (attemptTimestamps.size >= maxAttemptsInWindow) return null
        attemptTimestamps.addLast(nowMs)
        return when (attemptTimestamps.size) {
            1 -> 250L
            2 -> 750L
            3 -> 1_500L
            else -> 2_500L
        }
    }

    fun reset() {
        attemptTimestamps.clear()
    }
}

private class LiveLoadErrorHandlingPolicy : DefaultLoadErrorHandlingPolicy(6) {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val baseDelay = super.getRetryDelayMsFor(loadErrorInfo)
        if (baseDelay == C.TIME_UNSET) return C.TIME_UNSET
        return minOf(loadErrorInfo.errorCount * 500L, 3_000L)
    }
}

/**
 * Prefers MediaCodec or bundled FFmpeg PCM decoding over compressed HDMI passthrough whenever the
 * device can decode the stream locally so system volume and player attenuation remain responsive.
 */
private class PcmPreferredAudioSink(
    private val context: Context,
    private val delegate: AudioSink
) : AudioSink by delegate {
    private val formatSupportCache = HashMap<String, Boolean>()

    private fun allowCompressedSink(format: Format): Boolean {
        val mime = format.sampleMimeType
        val isRawOrUnknown = mime == null || mime == MimeTypes.AUDIO_RAW
        val delegateSupports = delegate.supportsFormat(format)
        if (isRawOrUnknown || !delegateSupports) return delegateSupports

        val channels = if (format.channelCount != Format.NO_VALUE) format.channelCount else 2
        val sampleRate = if (format.sampleRate != Format.NO_VALUE) format.sampleRate else 48_000
        val key = "$mime:$channels:$sampleRate"
        return formatSupportCache.getOrPut(key) {
            val pcmSupported = delegate.supportsFormat(Util.getPcmFormat(C.ENCODING_PCM_16BIT, channels, sampleRate))
            val hasDecoder = if (!pcmSupported) false else {
                val hasMediaCodec = try {
                    MediaCodecUtil.getDecoderInfosSoftMatch(MediaCodecSelector.DEFAULT, format, false, false)
                        .any { info ->
                            try { info.isFormatSupported(context, format) } catch (_: Exception) { false }
                        }
                } catch (_: Exception) {
                    false
                }
                hasMediaCodec || hasFfmpegAudioDecoder(mime)
            }
            shouldAllowAudioPassthrough(
                isRawOrUnknown = false,
                delegateSupportsCompressed = true,
                delegateSupportsPcm = pcmSupported,
                hasMediaCodecDecoder = hasDecoder
            )
        }
    }

    override fun supportsFormat(format: Format): Boolean =
        getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getFormatSupport(format: Format): Int {
        if (!allowCompressedSink(format)) return AudioSink.SINK_FORMAT_UNSUPPORTED
        return delegate.getFormatSupport(format)
    }

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport {
        if (!allowCompressedSink(format)) return AudioOffloadSupport.DEFAULT_UNSUPPORTED
        return delegate.getFormatOffloadSupport(format)
    }
}

internal fun makePlayer(
    context: Context,
    media: Prepared,
    position: Long,
    audioPassthrough: Boolean = false,
    live: Boolean = false
): ExoPlayer {
    val loadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            /* minBufferMs = */ ForwardBufferMinMs,
            /* maxBufferMs = */ ForwardBufferMaxMs,
            /* bufferForPlaybackMs = */ InitialBufferMs,
            /* bufferForPlaybackAfterRebufferMs = */ RebufferMs
        )
        .setPrioritizeTimeOverSizeThresholds(true)
        .setBackBuffer(BackBufferMs, true)
        .build()

    val trackSelector = DefaultTrackSelector(context).apply {
        parameters = buildUponParameters()
            .setAudioOffloadPreferences(
                TrackSelectionParameters.AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED)
                    .build()
            )
            .build()
    }

    val renderersFactory = if (audioPassthrough) {
        DefaultRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
    } else {
        object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink? {
                val delegate = super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)
                    ?: return null
                return PcmPreferredAudioSink(context, delegate)
            }
        }
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
    }

    val player = ExoPlayer.Builder(context, renderersFactory)
        .setTrackSelector(trackSelector)
        .setLoadControl(loadControl)
        .setSeekBackIncrementMs(10_000)
        .setSeekForwardIncrementMs(30_000)
        .build()

    val audioAttributes = AudioAttributes.Builder()
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .setUsage(C.USAGE_MEDIA)
        .build()
    player.setAudioAttributes(audioAttributes, true)
    val factory = DefaultMediaSourceFactory(media.factory).apply {
        if (live) setLoadErrorHandlingPolicy(LiveLoadErrorHandlingPolicy())
    }
    player.setMediaSource(factory.createMediaSource(media.item), position)
    player.playWhenReady = true
    player.prepare()
    return player
}

internal data class TrackOption(
    val label: String, val selected: Boolean, val override: TrackSelectionOverride? = null,
    val language: String = "", val source: String = "Embedded", val trackIndex: Int = -1
)

internal fun formatAudioTrackLabel(format: Format, index: Int): String {
    val base = format.label?.takeIf(String::isNotBlank)
        ?: format.language?.takeUnless { it.isBlank() || it == "und" }?.let(::normalizeLanguage)
        ?: "Track ${index + 1}"
    val channels = when (format.channelCount) {
        1 -> "Mono"
        2 -> "Stereo"
        6 -> "5.1"
        8 -> "7.1"
        in 3..16 -> "${format.channelCount}ch"
        else -> null
    }
    val codec = when (format.sampleMimeType) {
        MimeTypes.AUDIO_AAC -> "AAC"
        MimeTypes.AUDIO_AC3 -> "AC3"
        MimeTypes.AUDIO_E_AC3 -> "E-AC3"
        MimeTypes.AUDIO_E_AC3_JOC -> "Atmos"
        MimeTypes.AUDIO_DTS -> "DTS"
        MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS -> "DTS-HD"
        MimeTypes.AUDIO_TRUEHD -> "TrueHD"
        MimeTypes.AUDIO_OPUS -> "Opus"
        MimeTypes.AUDIO_FLAC -> "FLAC"
        MimeTypes.AUDIO_MPEG -> "MP3"
        MimeTypes.AUDIO_MPEG_L1 -> "MP1"
        MimeTypes.AUDIO_MPEG_L2 -> "MP2"
        MimeTypes.AUDIO_VORBIS -> "Vorbis"
        MimeTypes.AUDIO_RAW -> "PCM"
        else -> null
    }
    val details = listOfNotNull(channels, codec).joinToString(" ")
    return if (details.isBlank() || base.contains(details, ignoreCase = true)) base else "$base · $details"
}

internal fun playbackTitle(request: PlayRequest): String {
    val episode = request.episode ?: return request.title.name
    val number = listOfNotNull(episode.season?.let { "S$it" }, episode.number?.let { "E$it" }).joinToString(", ")
    return listOf(number, episode.name).filter(String::isNotBlank).joinToString("  ·  ")
}

/** Returns the movie year or the active season's release year without a multi-year series range. */
internal fun playbackYear(request: PlayRequest): String? {
    val episode = request.episode ?: return request.title.year.trim().takeIf(String::isNotEmpty)
    val seasonYear = episode.season?.takeIf { it > 0 }?.let { seasonNumber ->
        request.title.episodes
            .asSequence()
            .filter { it.season == seasonNumber && it.year.isNotBlank() }
            .sortedBy { it.number ?: Int.MAX_VALUE }
            .firstOrNull()?.year
    }
    val episodeYear = episode.year.takeIf(String::isNotBlank)
        ?: request.title.episodes.firstOrNull { it.id == episode.id && it.year.isNotBlank() }?.year
    val resolved = if (episode.season == null || episode.season == 0) {
        episodeYear ?: seasonYear
    } else {
        seasonYear ?: episodeYear
    }
    if (!resolved.isNullOrBlank()) return resolved
    val titleYear = request.title.year.trim()
    if (titleYear.isEmpty()) return null
    return titleYear.takeUnless { '-' in it || '–' in it || '—' in it }
}

internal fun playerError(error: PlaybackException, torrent: Boolean, deviceName: String = "device"): String {
    val cause = generateSequence<Throwable>(error) { it.cause }.firstOrNull {
        it is HttpDataSource.InvalidResponseCodeException
    } as? HttpDataSource.InvalidResponseCodeException
    return when (error.errorCode) {
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
            "This $deviceName doesn’t support the stream’s video or audio format."
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ->
            "This stream format couldn’t be read. Try another source."
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> {
            val code = cause?.responseCode
            if (code != null) "The server refused this stream (HTTP $code). Try another source."
            else "The server refused this stream. Try again or choose another source."
        }
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
            "The stream couldn’t connect. Check the network and try again."
        else -> if (torrent) "This source stopped sending video. Try again or choose another source."
            else "The stream stopped (${error.errorCodeName}). Retry or choose another source."
    }
}

internal fun formatPlaybackTime(millis: Long): String {
    val total = (millis.coerceAtLeast(0) / 1000)
    val hours = total / 3600
    val minutes = total / 60 % 60
    val seconds = total % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%d:%02d".format(minutes, seconds)
}

internal fun formatSubtitleDelay(subtitleDelayMs: Long): String = when {
    subtitleDelayMs > 0 -> "+%.1fs".format(subtitleDelayMs / 1000f)
    subtitleDelayMs < 0 -> "-%.1fs".format(-subtitleDelayMs / 1000f)
    else -> "0.0s"
}

data class SubtitleCue(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

private val timestampRegex = Regex("""(?:(\d{1,3}):)?(\d{2}):(\d{2})[,.](\d{2,3})\s*-->\s*(?:(\d{1,3}):)?(\d{2}):(\d{2})[,.](\d{2,3})""")
private val htmlTagRegex = Regex("""<[^>]*>""")

private fun parseTimestamp(hours: String?, minutes: String, seconds: String, millis: String): Long {
    val h = hours?.toLongOrNull() ?: 0L
    val m = minutes.toLongOrNull() ?: 0L
    val s = seconds.toLongOrNull() ?: 0L
    val rawMs = millis.toLongOrNull() ?: 0L
    val ms = if (millis.length == 2) rawMs * 10L else rawMs
    return h * 3600000L + m * 60000L + s * 1000L + ms
}

internal fun activeSubtitleText(cues: List<SubtitleCue>, targetMs: Long): String? {
    if (cues.isEmpty()) return null
    val active = mutableListOf<String>()
    for (cue in cues) {
        if (cue.startMs > targetMs) break
        if (targetMs <= cue.endMs && cue.text !in active) {
            active.add(cue.text)
        }
    }
    return if (active.isEmpty()) null else active.joinToString("\n")
}

internal fun parseSubtitles(content: String): List<SubtitleCue> {
    val cleanContent = content.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
    val lines = cleanContent.split('\n')
    val cues = mutableListOf<SubtitleCue>()
    var i = 0
    while (i < lines.size) {
        val line = lines[i].trim()
        val match = timestampRegex.find(line)
        if (match != null) {
            val startMs = parseTimestamp(match.groupValues[1].takeIf(String::isNotBlank), match.groupValues[2], match.groupValues[3], match.groupValues[4])
            val endMs = parseTimestamp(match.groupValues[5].takeIf(String::isNotBlank), match.groupValues[6], match.groupValues[7], match.groupValues[8])
            i++
            val textLines = mutableListOf<String>()
            while (i < lines.size && lines[i].isNotBlank() && !timestampRegex.containsMatchIn(lines[i])) {
                val cleanLine = htmlTagRegex.replace(lines[i], "")
                    .replace("&nbsp;", " ")
                    .replace("&quot;", "\"")
                    .replace("&apos;", "'")
                    .replace("&lt;", "<")
                    .replace("&gt;", ">")
                    .replace("&amp;", "&")
                    .trim()
                if (cleanLine.isNotBlank()) {
                    textLines.add(cleanLine)
                }
                i++
            }
            if (textLines.isNotEmpty() && endMs > startMs) {
                cues.add(SubtitleCue(startMs, endMs, textLines.joinToString("\n")))
            }
        } else {
            i++
        }
    }
    return cues.sortedBy(SubtitleCue::startMs)
}

internal fun normalizeLanguage(code: String): String {
    val clean = code.trim().lowercase(Locale.ROOT)
    return when {
        clean == "en" || clean == "eng" || clean.startsWith("en-") || clean.startsWith("en_") || clean == "english" -> "English"
        clean == "fr" || clean == "fre" || clean == "fra" || clean.startsWith("fr-") || clean.startsWith("fr_") || clean == "french" || clean == "français" || clean == "francais" -> "Français"
        clean == "ar" || clean == "ara" || clean.startsWith("ar-") || clean.startsWith("ar_") || clean == "arabic" || clean == "العربية" -> "العربية"
        clean == "es" || clean == "spa" || clean.startsWith("es-") || clean.startsWith("es_") || clean == "spanish" || clean == "español" || clean == "espanol" -> "Español"
        clean == "de" || clean == "ger" || clean == "deu" || clean.startsWith("de-") || clean.startsWith("de_") || clean == "german" || clean == "deutsch" -> "Deutsch"
        clean == "it" || clean == "ita" || clean.startsWith("it-") || clean.startsWith("it_") || clean == "italian" || clean == "italiano" -> "Italiano"
        clean == "pt" || clean == "por" || clean.startsWith("pt-") || clean.startsWith("pt_") || clean == "portuguese" || clean == "português" || clean == "portugues" -> "Português"
        clean == "ru" || clean == "rus" || clean.startsWith("ru-") || clean.startsWith("ru_") || clean == "russian" || clean == "русский" -> "Русский"
        else -> try {
            val loc = Locale.forLanguageTag(clean)
            loc.displayLanguage.takeIf(String::isNotBlank)?.replaceFirstChar { it.uppercase() } ?: code
        } catch (_: Exception) {
            code.replaceFirstChar { it.uppercase() }
        }
    }
}

internal fun languagesMatch(candidate: String, preferred: String): Boolean {
    val cand = candidate.trim()
    val pref = preferred.trim()
    if (cand.isEmpty() || pref.isEmpty() || pref.equals("Off", ignoreCase = true)) return false
    val normCand = normalizeLanguage(cand)
    val normPref = normalizeLanguage(pref)
    if (normCand.equals(normPref, ignoreCase = true)) return true
    if (cand.equals(pref, ignoreCase = true)) return true
    val token = cand.substringBefore(' ').substringBefore('(').substringBefore('[').substringBefore('-').trim()
    if (token.isNotEmpty() && normalizeLanguage(token).equals(normPref, ignoreCase = true)) return true
    return cand.contains(pref, ignoreCase = true) || cand.contains(normPref, ignoreCase = true)
}

internal fun findMatchingEmbeddedTrack(options: List<TrackOption>, preferredLanguage: String): TrackOption? {
    if (preferredLanguage.isBlank() || preferredLanguage.equals("Off", ignoreCase = true)) return null
    val matches = options.filter {
        languagesMatch(it.language, preferredLanguage) || languagesMatch(it.label, preferredLanguage)
    }
    if (matches.isEmpty()) return null
    return matches.firstOrNull { !it.label.contains("forced", ignoreCase = true) } ?: matches.first()
}

internal fun findRememberedEmbeddedTrack(
    options: List<TrackOption>,
    label: String?,
    language: String?,
    trackIndex: Int?
): TrackOption? {
    if (options.isEmpty()) return null
    if (!label.isNullOrBlank() && !language.isNullOrBlank()) {
        options.firstOrNull {
            it.label.equals(label, ignoreCase = true) && languagesMatch(it.language, language)
        }?.let { return it }
    }
    if (!label.isNullOrBlank()) {
        options.firstOrNull { it.label.equals(label, ignoreCase = true) }?.let { return it }
    }
    if (trackIndex != null && trackIndex >= 0) {
        options.firstOrNull { it.trackIndex == trackIndex }?.let { return it }
    }
    if (!language.isNullOrBlank()) {
        findMatchingEmbeddedTrack(options, language)?.let { return it }
    }
    return null
}

internal fun findMatchingExternalSubtitle(subtitles: List<Subtitle>, preferredLanguage: String): Subtitle? {
    if (preferredLanguage.isBlank() || preferredLanguage.equals("Off", ignoreCase = true)) return null
    return subtitles.firstOrNull { languagesMatch(it.language, preferredLanguage) }
}

private val iptvPrefixRegex = Regex("""^(?:\|[A-Za-z0-9]{2,5}\|\s*|\[[A-Za-z0-9]{2,5}\]\s*|(?:[A-Z]{2,4}|VOD|MULTI|FR|EN|AR|ES|DE|US|UK)\s*[-:|/]\s*)+""")
private val bracketedMetaRegex = Regex("""[\[(][^\]()]*[\])]""")
private val releaseTagRegex = Regex(
    """\b(?:2160p|1080p|720p|480p|4k|uhd|fhd|hd|sd|hdr10?\+?|dolby\s*vision|dv|web[-.\s]?dl|webrip|bluray|blu[-.\s]?ray|bdrip|dvdrip|hdtv|remux|x264|x265|h\.?264|h\.?265|hevc|av1|aac|ac3|eac3|dts|atmos|multi|truefrench|vostfr|french|vf|vff|vfq|vo|subfrench|dubbed|subbed|extended|unrated|directors?\.?\s*cut|proper|repack)\b.*$""",
    RegexOption.IGNORE_CASE
)
private val trailingYearRegex = Regex("""(?<=.{2})\s+(?:19|20)\d{2}\s*$""")
private val diacriticsRegex = Regex("""\p{InCombiningDiacriticalMarks}+""")
private val nonAlnumRegex = Regex("""[^a-z0-9]+""")

internal fun cleanTitleForSubtitleLookup(rawName: String): String {
    var cleaned = rawName.trim()
    cleaned = cleaned.replace(iptvPrefixRegex, "")
    cleaned = cleaned.replace(bracketedMetaRegex, " ")
    cleaned = cleaned.replace('.', ' ').replace('_', ' ')
    cleaned = cleaned.replace(releaseTagRegex, " ")
    cleaned = cleaned.replace(trailingYearRegex, "")
    cleaned = cleaned.replace(Regex("""\s+[-:|/]\s*$"""), "")
    return cleaned.replace(Regex("""\s+"""), " ").trim()
}

internal fun normalizeTitleForLooseMatch(name: String): String {
    val cleaned = cleanTitleForSubtitleLookup(name)
    val decomposed = java.text.Normalizer.normalize(cleaned, java.text.Normalizer.Form.NFD)
    val ascii = diacriticsRegex.replace(decomposed, "")
        .lowercase(Locale.ROOT)
        .replace("&", " and ")
    return nonAlnumRegex.replace(ascii, " ").trim()
}

internal fun scoreTitleLooseMatch(queryName: String, candidateName: String): Int {
    val q = normalizeTitleForLooseMatch(queryName)
    val c = normalizeTitleForLooseMatch(candidateName)
    if (q.isEmpty() || c.isEmpty()) return 0
    if (q == c) return 100
    if (c.startsWith("$q ") || q.startsWith("$c ")) return 85
    if ((q.length >= 3 && c.contains(q)) || (c.length >= 3 && q.contains(c))) return 75
    val qTokens = q.split(' ').filter { it.isNotEmpty() }.toSet()
    val cTokens = c.split(' ').filter { it.isNotEmpty() }.toSet()
    if (qTokens.isEmpty() || cTokens.isEmpty()) return 0
    val overlap = qTokens.intersect(cTokens).size
    val minSize = minOf(qTokens.size, cTokens.size)
    val maxSize = maxOf(qTokens.size, cTokens.size)
    if (overlap == minSize && minSize >= 2) return 70
    val ratio = overlap.toDouble() / maxSize
    return if (ratio >= 0.60) (50 + (ratio * 20).toInt()) else 0
}

internal fun matchesTitleNameLoosely(queryName: String, candidateName: String): Boolean =
    scoreTitleLooseMatch(queryName, candidateName) > 0

internal fun buildSubtitleCandidateIds(title: Title, episode: Episode?, resolvedImdbId: String? = null): List<String> {
    val ids = linkedSetOf<String>()
    val primary = episode?.id ?: title.id
    if (primary.isNotBlank()) ids += primary
    if (episode != null && title.id.startsWith("tt") && episode.season != null && episode.number != null) {
        ids += "${title.id}:${episode.season}:${episode.number}"
    }
    if (!resolvedImdbId.isNullOrBlank()) {
        if (title.kind == Kind.SERIES && episode?.season != null && episode.number != null) {
            ids += "$resolvedImdbId:${episode.season}:${episode.number}"
        } else if (title.kind == Kind.MOVIE) {
            ids += resolvedImdbId
        }
    }
    return ids.toList()
}
