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
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

internal data class Prepared(val item: MediaItem, val factory: DataSource.Factory, val engine: TorrentEngine? = null) {
    val torrent get() = engine != null
}

internal const val DefaultPlayerUserAgent = "AndroidXMedia3/1.9.2"
internal const val InitialBufferMs = 1_000
internal const val RebufferMs = 2_000
internal const val LiveRewindMs = 30_000L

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

internal fun direct(context: Context, source: Source): Prepared {
    val url = Network.checked(checkNotNull(source.url), source.allowHttp)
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
    val item = MediaItem.Builder().setUri(playbackUrl.toString()).setMimeType(type)
        .setSubtitleConfigurations(subtitleConfigurations(source)).build()
    val okHttp = OkHttpDataSource.Factory(client)
        .setUserAgent(userAgent)
    val factory = DefaultDataSource.Factory(context, okHttp)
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

/**
 * Prefers MediaCodec PCM decoding over compressed HDMI passthrough whenever the device can decode
 * the stream locally so system volume and player attenuation remain responsive across all titles.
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
            val hasDecoder = if (!pcmSupported) false else try {
                MediaCodecUtil.getDecoderInfosSoftMatch(MediaCodecSelector.DEFAULT, format, false, false)
                    .any { info ->
                        try { info.isFormatSupported(context, format) } catch (_: Exception) { false }
                    }
            } catch (_: Exception) {
                false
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

internal fun makePlayer(context: Context, media: Prepared, position: Long, audioPassthrough: Boolean = false): ExoPlayer {
    val loadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            /* minBufferMs = */ 15_000,
            /* maxBufferMs = */ 50_000,
            /* bufferForPlaybackMs = */ InitialBufferMs,
            /* bufferForPlaybackAfterRebufferMs = */ RebufferMs
        )
        .setPrioritizeTimeOverSizeThresholds(false)
        .setBackBuffer(LiveRewindMs.toInt(), true)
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
        DefaultRenderersFactory(context).setEnableDecoderFallback(true)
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
        }.setEnableDecoderFallback(true)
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
    val factory = DefaultMediaSourceFactory(media.factory)
    player.setMediaSource(factory.createMediaSource(media.item), position)
    player.playWhenReady = true
    player.prepare()
    return player
}

internal data class TrackOption(
    val label: String, val selected: Boolean, val override: TrackSelectionOverride? = null,
    val language: String = "", val source: String = "Embedded"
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
        clean == "en" || clean == "eng" || clean.startsWith("en-") || clean == "english" -> "English"
        clean == "fr" || clean == "fre" || clean == "fra" || clean.startsWith("fr-") || clean == "french" || clean == "français" -> "Français"
        clean == "ar" || clean == "ara" || clean.startsWith("ar-") || clean == "arabic" || clean == "العربية" -> "العربية"
        clean == "es" || clean == "spa" || clean == "spanish" || clean == "español" -> "Español"
        clean == "de" || clean == "ger" || clean == "deu" || clean == "german" || clean == "deutsch" -> "Deutsch"
        clean == "it" || clean == "ita" || clean == "italian" || clean == "italiano" -> "Italiano"
        clean == "pt" || clean == "por" || clean == "portuguese" -> "Português"
        clean == "ru" || clean == "rus" || clean == "russian" -> "Русский"
        else -> try {
            val loc = Locale.forLanguageTag(clean)
            loc.displayLanguage.takeIf(String::isNotBlank)?.replaceFirstChar { it.uppercase() } ?: code
        } catch (_: Exception) {
            code.replaceFirstChar { it.uppercase() }
        }
    }
}
