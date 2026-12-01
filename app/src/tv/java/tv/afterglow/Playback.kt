@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.afterglow

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.util.Log
import android.view.LayoutInflater
import android.view.WindowManager
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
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
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

@Composable
internal fun PlaybackScreen(
    request: PlayRequest, modifier: Modifier, minimized: Boolean, minimize: () -> Unit, expand: () -> Unit,
    model: AfterglowViewModel, onExit: () -> Unit, onStarted: () -> Unit, record: (Long, Long, Boolean) -> Unit
) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val preparation = remember { java.util.concurrent.atomic.AtomicReference<Job?>() }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) preparation.get()?.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var prepared by remember { mutableStateOf<Prepared?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var files by remember { mutableStateOf(emptyList<TorrentVideo>()) }
    var retry by remember { mutableIntStateOf(0) }
    val activeSource = request.source
    val selection = remember(activeSource, retry) { Channel<TorrentVideo>(capacity = 1) }
    var engine by remember { mutableStateOf<TorrentEngine?>(null) }
    var resumePosition by remember(request.token) { mutableLongStateOf(request.resume) }
    val stop = { engine?.cancel(); onExit() }
    BackHandler(enabled = prepared == null && !minimized) {
        if (problem == null) minimize() else stop()
    }

    LaunchedEffect(activeSource, retry) {
        val job = currentCoroutineContext().job
        preparation.set(job)
        files = emptyList()
        prepared = null
        problem = null
        try {
            if (activeSource.url != null) {
                prepared = withContext(Dispatchers.IO) { direct(context, activeSource) }
            } else {
                TorrentEngine.exclusive.withLock {
                    // Assignment inside the IO block keeps a reference available for cancellation.
                    var active: TorrentEngine? = null
                    try {
                        val metadata = withContext(Dispatchers.IO) {
                            TorrentEngine(context, checkNotNull(activeSource.magnet)).also { active = it }.metadata()
                        }
                        val torrent = checkNotNull(active)
                        engine = torrent
                        val video = metadata.firstOrNull { it.index == activeSource.fileIndex }
                            ?: metadata.singleOrNull() ?: run {
                                files = metadata
                                selection.receive().also { files = emptyList() }
                            }
                        prepared = withContext(Dispatchers.IO) { torrentMedia(torrent, video, activeSource) }
                        awaitCancellation()
                    } finally {
                        active?.cancel()
                        engine = null
                        withContext(NonCancellable + Dispatchers.IO) { active?.close() }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.e("AfterglowTorrent", "[PREPARATION_ERROR] ${failure.javaClass.simpleName}")
            problem = (failure as? FeedError)?.message ?: "This stream couldn’t be prepared."
        } catch (linkage: LinkageError) {
            Log.e("AfterglowTorrent", "[LINKAGE_ERROR] ${linkage.javaClass.simpleName}")
            problem = "Torrent playback is unavailable on this device."
        } finally {
            preparation.compareAndSet(job, null)
        }
    }

    val shape = RoundedCornerShape(14.dp)
    val appearance = if (minimized) Modifier.clip(shape).border(1.dp, Fog.copy(alpha = .42f), shape) else Modifier
    Box(modifier.then(appearance).background(Color.Black)) {
        val media = prepared
        if (media != null) {
            key(media) {
                Video(
                    media, request, activeSource, resumePosition, minimized, minimize, expand,
                    sources = model.playerSources,
                    loadingSources = model.loadingPlayerSources,
                    p2p = model.p2p,
                    loadSources = { model.loadSourcesForPlayer(request.title, request.episode) },
                    onSwitchSource = { selected -> model.switchPlayerSource(selected, null) },
                    onSwitchSourceAt = model::switchPlayerSource,
                    model = model,
                    exit = stop, onStarted = onStarted, record = { position, duration, ended ->
                        if (request.title.kind != Kind.LIVE) {
                            resumePosition = if (ended) 0 else position
                            record(position, duration, ended)
                        }
                    }
                ) { retry++ }
            }
        } else if (minimized) {
            MiniPlayerControls(playbackTitle(request), problem != null, expand, stop)
            if (problem == null && files.isEmpty()) Loading(Modifier.align(Alignment.Center))
        } else {
            val error = problem
            val poster = request.title.backdrop.ifBlank { request.title.poster }
            Box(Modifier.fillMaxSize().background(Ink)) {
                if (poster.isNotBlank()) {
                    Artwork(poster, request.title.allowHttp, Modifier.fillMaxSize(), ContentScale.Crop)
                    Box(Modifier.fillMaxSize().background(
                        Brush.radialGradient(listOf(Ink.copy(alpha = 0.55f), Ink.copy(alpha = 0.94f)), radius = 1400f)
                    ))
                    Box(Modifier.fillMaxSize().background(
                        Brush.verticalGradient(listOf(Ink.copy(alpha = 0.65f), Color.Transparent, Ink.copy(alpha = 0.85f), Ink))
                    ))
                }
                Box(Modifier.align(Alignment.TopStart).padding(start = BrowseRail, top = 27.dp)) {
                    IconAction(TvGlyph.CLOSE, "Close player", "player/prepare/close", preferred = files.isEmpty() && error == null, onClick = stop)
                }
                if (files.isNotEmpty()) {
                    Column(
                        Modifier.align(Alignment.Center).widthIn(max = 640.dp).padding(horizontal = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Heading("Choose a video file", size = 26)
                        LazyColumn(
                            Modifier.fillMaxWidth().heightIn(max = 340.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(files, key = TorrentVideo::index) { file ->
                                val megabytes = file.bytes / (1024 * 1024)
                                ListItem("player/file/${file.index}", file.name, "$megabytes MB", preferred = file.index == files.first().index) {
                                    selection.trySend(file)
                                }
                            }
                        }
                    }
                } else {
                    Column(
                        Modifier.align(Alignment.Center).padding(horizontal = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        if (error != null) {
                            Heading(request.episode?.name ?: request.title.name, size = 30)
                            Muted(error, size = 15)
                            Spacer(Modifier.height(4.dp))
                            Action("Try again", TvGlyph.RETRY, "player/prepare/retry", preferred = true, primary = true) { retry++ }
                        } else {
                            Loading(showSpinner = true)
                        }
                    }
                }
            }
        }
    }
}

@SuppressLint("InflateParams")
@Composable
private fun Video(
    prepared: Prepared, request: PlayRequest, activeSource: Source, initialPosition: Long, minimized: Boolean,
    minimize: () -> Unit, expand: () -> Unit,
    sources: List<Source>, loadingSources: Boolean, p2p: Boolean,
    loadSources: () -> Unit, onSwitchSource: (Source) -> Unit,
    onSwitchSourceAt: (Source, Long) -> Unit = { s, _ -> onSwitchSource(s) },
    model: AfterglowViewModel,
    exit: () -> Unit, onStarted: () -> Unit,
    record: (Long, Long, Boolean) -> Unit, retry: () -> Unit
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestRecord by rememberUpdatedState(record)
    val latestStarted by rememberUpdatedState(onStarted)
    val live = request.title.kind == Kind.LIVE
    val nextEpisode = remember(request.title, request.episode) {
        val current = request.episode ?: return@remember null
        val episodes = request.title.episodes
        val idx = episodes.indexOfFirst { it.id == current.id }
        if (idx >= 0) episodes.getOrNull(idx + 1) else null
    }
    val hasMultipleLiveChannels = remember(live, model.local) {
        live && model.local.liveTitles.size > 1
    }
    val player = remember(prepared) {
        makePlayer(context, prepared, initialPosition.takeUnless { live } ?: C.TIME_UNSET, model.audioPassthrough)
    }
    var videoSize by remember(player) { mutableStateOf(VideoSize.UNKNOWN) }
    val quality = remember(videoSize, activeSource) {
        when {
            videoSize.width >= 3700 || videoSize.height >= 2100 -> "4K"
            videoSize.width >= 2500 || videoSize.height >= 1400 -> "1440p"
            videoSize.width >= 1850 || videoSize.height >= 1000 -> "1080p"
            videoSize.width >= 1200 || videoSize.height >= 680 -> "720p"
            videoSize.height > 0 -> "${videoSize.height}p"
            else -> sourceQuality(activeSource)
        }
    }
    val playbackYear = remember(request.title, request.episode) { playbackYear(request) }
    val subtitleParts = remember(playbackYear, quality) {
        listOfNotNull(playbackYear, quality?.takeIf(String::isNotBlank))
    }
    var playing by remember { mutableStateOf(false) }
    var playRequested by remember(player) { mutableStateOf(player.playWhenReady) }
    var stage by remember(player) { mutableIntStateOf(player.playbackState) }
    var error by remember { mutableStateOf<PlaybackException?>(null) }
    var tracks by remember { mutableStateOf(Tracks.EMPTY) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(C.TIME_UNSET) }
    var bufferedPosition by remember { mutableLongStateOf(0L) }
    var bufferedDuration by remember { mutableLongStateOf(0L) }
    var seekable by remember { mutableStateOf(false) }
    var rebuffering by remember { mutableStateOf(false) }
    var visible by remember { mutableStateOf(true) }
    var activity by remember { mutableIntStateOf(0) }
    var trackType by remember { mutableStateOf<Int?>(null) }
    var showSourcePicker by remember { mutableStateOf(false) }
    var showSubtitlePicker by remember { mutableStateOf(false) }
    var wasExpanded by remember(player) { mutableStateOf(!minimized) }
    var ended by remember { mutableStateOf(false) }
    var hasPlayed by remember { mutableStateOf(false) }
    val hiddenFocus = remember { FocusRequester() }
    val closeFocus = remember { FocusRequester() }
    val timelineFocus = remember { FocusRequester() }
    val playButtonFocus = remember { FocusRequester() }
    var timelineFocused by remember { mutableStateOf(false) }
    var focusTimeline by remember { mutableStateOf(false) }
    var focusPlayButton by remember(player) { mutableStateOf(false) }
    var seekPreview by remember(player) { mutableStateOf<Long?>(null) }
    var liveEdgePosition by remember(player) { mutableLongStateOf(0L) }
    val maxSeekTarget = if (live) liveEdgePosition.coerceAtLeast(position) else duration
    val canRewindLive = live && (seekable || player.isCurrentMediaItemSeekable)
    val canSeek = (!live && duration > 0 && seekable) || (live && canRewindLive && maxSeekTarget > 0)
    val isBehindLive = live && (maxSeekTarget - position > 3_000L)
    val bufferingProgress = if (live || duration <= 0) null else {
        val remaining = (duration - position).coerceAtLeast(1L)
        val target = minOf(remaining, if (rebuffering) RebufferMs.toLong() else InitialBufferMs.toLong())
        (bufferedDuration.toFloat() / target).coerceIn(0f, 1f)
    }
    val overlayMemory = remember { FocusMemory() }
    val sourceFocus = remember { FocusRequester() }
    val audioFocus = remember { FocusRequester() }
    val subtitleFocus = remember { FocusRequester() }
    var returningToControl by remember { mutableStateOf<FocusRequester?>(null) }

    // Screen-saver suppression while playing video
    val activityContext = context as? Activity ?: (context as? ContextWrapper)?.baseContext as? Activity
    DisposableEffect(playing) {
        if (playing) {
            activityContext?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activityContext?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Subtitle management
    var availableSubtitles by remember { mutableStateOf<List<Subtitle>>(emptyList()) }
    var loadingSubtitles by remember { mutableStateOf(false) }
    var selectedSubtitleUrl by remember { mutableStateOf<String?>(null) }
    var activeCues by remember { mutableStateOf<List<SubtitleCue>>(emptyList()) }
    var subtitleDelayMs by remember { mutableLongStateOf(0L) }

    val embeddedSubtitleOptions = remember(tracks, player.trackSelectionParameters) {
        val type = C.TRACK_TYPE_TEXT
        tracks.groups.filter { it.type == type }.flatMap { group ->
            (0 until group.length).filter { group.isTrackSupported(it) }.map { group to it }
        }.mapIndexed { index, (group, track) ->
            val format = group.getTrackFormat(track)
            val lang = format.language?.takeUnless { it.isBlank() || it == "und" }?.let { normalizeLanguage(it) } ?: ""
            val label = format.label?.takeIf(String::isNotBlank)
                ?: lang.takeIf(String::isNotBlank)
                ?: "Track ${index + 1}"
            val override = TrackSelectionOverride(group.mediaTrackGroup, listOf(track))
            val selected = group.isTrackSelected(track)
            TrackOption(label, selected, override, language = lang, source = "Embedded")
        }
    }
    val selectedEmbeddedTrack = embeddedSubtitleOptions.firstOrNull { it.selected }

    val coroutineScope = rememberCoroutineScope()
    var subtitleDownloadJob by remember { mutableStateOf<Job?>(null) }

    fun selectExternalSubtitle(sub: Subtitle) {
        selectedSubtitleUrl = sub.url
        subtitleDownloadJob?.cancel()
        val selection = player.trackSelectionParameters.buildUpon()
        selection.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        player.trackSelectionParameters = selection.build()

        subtitleDownloadJob = coroutineScope.launch(Dispatchers.IO) {
            try {
                val req = Request.Builder().url(sub.url).header("User-Agent", "Mozilla/5.0").build()
                val allowHttp = activeSource.allowHttp || sub.url.startsWith("https://", ignoreCase = true)
                Network.client(allowHttp).newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val text = resp.body?.string().orEmpty()
                        if (text.isNotBlank()) {
                            val parsed = parseSubtitles(text)
                            withContext(Dispatchers.Main) {
                                if (selectedSubtitleUrl == sub.url) {
                                    activeCues = parsed
                                }
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e("AfterglowSubtitles", "Failed to download subtitle: ${e.message}")
            }
        }
        model.record(request, position, duration, false, subtitleUrl = sub.url, subtitleLanguage = sub.language, subtitleDelayMs = subtitleDelayMs)
    }

    fun selectEmbeddedSubtitle(option: TrackOption) {
        subtitleDownloadJob?.cancel()
        selectedSubtitleUrl = null
        activeCues = emptyList()
        val selection = player.trackSelectionParameters.buildUpon()
        selection.clearOverridesOfType(C.TRACK_TYPE_TEXT)
        selection.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, option.override == null)
        option.override?.let(selection::setOverrideForType)
        player.trackSelectionParameters = selection.build()
        model.record(request, position, duration, false, clearSubtitle = true, subtitleDelayMs = subtitleDelayMs)
    }

    fun disableSubtitles() {
        subtitleDownloadJob?.cancel()
        selectedSubtitleUrl = null
        activeCues = emptyList()
        val selection = player.trackSelectionParameters.buildUpon()
        selection.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        player.trackSelectionParameters = selection.build()
        model.record(request, position, duration, false, clearSubtitle = true, subtitleDelayMs = subtitleDelayMs)
    }

    fun adjustSubtitleDelay(delta: Long) {
        subtitleDelayMs = if (delta == 0L) 0L else (subtitleDelayMs + delta).coerceIn(-30_000L, 30_000L)
        model.record(request, position, duration, false, subtitleDelayMs = subtitleDelayMs)
    }

    LaunchedEffect(request.token) {
        val resume = model.getResume(request.title, request.episode)
        if (resume != null) {
            subtitleDelayMs = resume.subtitleDelayMs
            selectedSubtitleUrl = resume.subtitleUrl
        }
        loadingSubtitles = true
        val fetched = withContext(Dispatchers.IO) {
            model.getSubtitles(request.title, request.episode)
        }
        availableSubtitles = fetched
        loadingSubtitles = false

        val allAvailable = (activeSource.subtitles + fetched).distinctBy { it.url }
        val rememberedUrl = resume?.subtitleUrl
        if (!rememberedUrl.isNullOrBlank()) {
            val matching = allAvailable.firstOrNull { it.url == rememberedUrl }
            if (matching != null) {
                selectExternalSubtitle(matching)
            }
        } else if (model.defaultSubtitleLanguage != "Off") {
            val preferredLang = model.defaultSubtitleLanguage
            val matching = allAvailable.firstOrNull {
                normalizeLanguage(it.language).equals(preferredLang, ignoreCase = true)
            }
            if (matching != null) {
                selectExternalSubtitle(matching)
            }
        }
    }

    LaunchedEffect(tracks, selectedSubtitleUrl) {
        if (selectedSubtitleUrl == null && model.defaultSubtitleLanguage != "Off") {
            val preferredLang = model.defaultSubtitleLanguage
            val hasSelected = embeddedSubtitleOptions.any { it.selected }
            if (!hasSelected) {
                val matching = embeddedSubtitleOptions.firstOrNull {
                    it.language.equals(preferredLang, ignoreCase = true) ||
                        it.label.contains(preferredLang, ignoreCase = true)
                }
                if (matching != null) {
                    selectEmbeddedSubtitle(matching)
                }
            }
        }
    }

    fun showControls() {
        if (!player.playWhenReady) {
            overlayMemory.set("video-controls", "video/play")
        }
        visible = true
        activity++
    }
    fun rewind() {
        if (live) {
            if (player.isCurrentMediaItemSeekable) {
                val target = liveRewindTarget(player.currentPosition)
                player.seekTo(target)
                position = target
                seekPreview = null
            }
        } else player.seekBack()
        showControls()
    }
    fun previewSeek(delta: Long) {
        val base = seekPreview ?: player.currentPosition
        val maxLimit = if (live) maxSeekTarget.coerceAtLeast(base) else duration
        seekPreview = if (maxLimit > 0) (base + delta).coerceIn(0L, maxLimit) else null
        showControls()
    }
    fun seekToLive() {
        val target = maxSeekTarget.coerceAtLeast(player.currentPosition)
        player.seekTo(target)
        position = target
        seekPreview = null
        showControls()
    }
    LaunchedEffect(seekPreview) {
        val target = seekPreview ?: return@LaunchedEffect
        delay(230)
        player.seekTo(target)
        position = target
        seekPreview = null
    }
    LaunchedEffect(focusTimeline) {
        if (focusTimeline) {
            // Let the reopened overlay restore its button focus before moving to the timeline.
            withFrameNanos { }
            withFrameNanos { }
            timelineFocus.tryFocus()
            focusTimeline = false
        }
    }
    fun toggle() {
        if (player.playWhenReady && !ended) player.pause()
        else {
            if (ended) {
                ended = false
                player.seekTo(0)
            }
            player.play()
        }
        showControls()
    }

    fun closeTrackPicker() {
        val type = trackType ?: return
        returningToControl = if (type == C.TRACK_TYPE_AUDIO) audioFocus else subtitleFocus
        trackType = null
        showControls()
    }

    fun closeSubtitlePicker() {
        if (!showSubtitlePicker) return
        returningToControl = subtitleFocus
        showSubtitlePicker = false
        showControls()
    }

    fun closeSourcePicker() {
        if (!showSourcePicker) return
        returningToControl = sourceFocus
        showSourcePicker = false
        showControls()
    }

    DisposableEffect(player, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                player.pause()
                if (hasPlayed) latestRecord(player.currentPosition, player.duration, ended)
            }
        }
        lifecycle.addObserver(observer)
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                if (isPlaying && !hasPlayed) {
                    hasPlayed = true
                    latestStarted()
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                val wasPlayRequested = playRequested
                playRequested = playWhenReady
                if (wasPlayRequested && !playWhenReady) {
                    overlayMemory.set("video-controls", "video/play")
                    focusPlayButton = true
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_BUFFERING) {
                    rebuffering = stage == Player.STATE_READY && player.playWhenReady
                }
                stage = playbackState
                val stateName = when (playbackState) {
                    Player.STATE_IDLE -> "IDLE"
                    Player.STATE_BUFFERING -> "BUFFERING"
                    Player.STATE_READY -> "READY"
                    Player.STATE_ENDED -> "ENDED"
                    else -> "UNKNOWN($playbackState)"
                }
                Log.i("AfterglowTorrent", "[PLAYER_STATE] state=$stateName, isTorrent=${prepared.torrent}, playWhenReady=${player.playWhenReady}, pos=${player.currentPosition}ms")
                if (playbackState == Player.STATE_ENDED) {
                    ended = true
                    latestRecord(0, player.duration, true)
                    showControls()
                }
            }

            override fun onPlayerError(problem: PlaybackException) {
                Log.e("AfterglowTorrent", "[PLAYER_ERROR] code=${problem.errorCode}, isTorrent=${prepared.torrent}, msg=${problem.message}", problem)
                error = problem
                trackType = null
                showSourcePicker = false
                showSubtitlePicker = false
                showControls()
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                seekable = player.isCurrentMediaItemSeekable
                duration = player.duration
                position = player.currentPosition
                if (live) {
                    val cur = player.currentPosition
                    if (cur > liveEdgePosition) liveEdgePosition = cur
                    if (!timeline.isEmpty) {
                        val win = Timeline.Window()
                        timeline.getWindow(player.currentMediaItemIndex, win)
                        if (win.isLive()) {
                            if (win.defaultPositionMs > 0 && win.defaultPositionMs != C.TIME_UNSET) {
                                liveEdgePosition = maxOf(liveEdgePosition, win.defaultPositionMs)
                            }
                            if (win.durationMs > 0 && win.durationMs != C.TIME_UNSET) {
                                liveEdgePosition = maxOf(liveEdgePosition, win.durationMs)
                            }
                        }
                    }
                }
            }

            override fun onTracksChanged(updated: Tracks) { tracks = updated }
            override fun onVideoSizeChanged(size: VideoSize) { videoSize = size }
        }
        player.addListener(listener)
        onDispose {
            lifecycle.removeObserver(observer)
            if (hasPlayed || player.currentPosition > 0) latestRecord(player.currentPosition, player.duration, ended)
            player.removeListener(listener)
            prepared.engine?.cancel()
            player.release()
        }
    }

    LaunchedEffect(player, minimized) {
        var lastSaved: Long? = null
        while (true) {
            position = player.currentPosition
            duration = player.duration
            bufferedPosition = player.bufferedPosition
            bufferedDuration = player.totalBufferedDuration
            seekable = player.isCurrentMediaItemSeekable
            if (live) {
                val cur = player.currentPosition
                if (cur > liveEdgePosition) liveEdgePosition = cur
                if (!player.currentTimeline.isEmpty) {
                    val win = Timeline.Window()
                    player.currentTimeline.getWindow(player.currentMediaItemIndex, win)
                    if (win.isLive()) {
                        if (win.defaultPositionMs > 0 && win.defaultPositionMs != C.TIME_UNSET) {
                            liveEdgePosition = maxOf(liveEdgePosition, win.defaultPositionMs)
                        }
                        if (win.durationMs > 0 && win.durationMs != C.TIME_UNSET) {
                            liveEdgePosition = maxOf(liveEdgePosition, win.durationMs)
                        }
                    }
                }
            }
            val saved = lastSaved
            if (!live && playing && position >= 1_000L &&
                (saved == null || kotlin.math.abs(position - saved) >= 15_000L ||
                    duration > 0 && duration - position < 60_000L && duration - saved >= 60_000L)) {
                latestRecord(position, duration, false)
                lastSaved = position
            }
            delay(if (minimized) 1_000L else 400L)
        }
    }
    LaunchedEffect(minimized) {
        trackType = null
        showSourcePicker = false
        showSubtitlePicker = false
        if (!minimized) {
            wasExpanded = true
            showControls()
            if (!player.playWhenReady) {
                focusPlayButton = true
            }
        }
    }
    LaunchedEffect(focusPlayButton) {
        if (focusPlayButton) {
            if (!minimized && visible && error == null && trackType == null &&
                !showSourcePicker && !showSubtitlePicker && !focusTimeline) {
                withFrameNanos { }
                playButtonFocus.tryFocus()
            }
            focusPlayButton = false
        }
    }
    LaunchedEffect(minimized, visible, playing, activity, trackType, showSourcePicker, showSubtitlePicker, error) {
        if (!minimized && visible && playing && trackType == null && !showSourcePicker && !showSubtitlePicker && error == null) {
            delay(6_500)
            visible = false
        }
    }
    LaunchedEffect(minimized, visible) {
        if (!minimized && !visible) {
            withFrameNanos { }
            hiddenFocus.tryFocus()
        }
    }
    LaunchedEffect(returningToControl) {
        val requester = returningToControl ?: return@LaunchedEffect
        withFrameNanos { }
        if (error == null && visible) requester.tryFocus()
        returningToControl = null
    }
    BackHandler(!minimized) {
        when {
            showSubtitlePicker -> closeSubtitlePicker()
            showSourcePicker -> closeSourcePicker()
            trackType != null -> closeTrackPicker()
            error == null -> minimize()
            else -> exit()
        }
    }

    Box(Modifier.fillMaxSize().onPreviewKeyEvent { key ->
        val code = key.nativeKeyEvent.keyCode
        if (minimized || key.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val noPickerOpen = trackType == null && !showSourcePicker && !showSubtitlePicker
        when (code) {
            AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, AndroidKeyEvent.KEYCODE_HEADSETHOOK -> { toggle(); true }
            AndroidKeyEvent.KEYCODE_MEDIA_PLAY -> { player.play(); showControls(); true }
            AndroidKeyEvent.KEYCODE_MEDIA_PAUSE -> { player.pause(); showControls(); true }
            AndroidKeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { if (!live) player.seekForward(); showControls(); true }
            AndroidKeyEvent.KEYCODE_MEDIA_REWIND -> { rewind(); true }
            AndroidKeyEvent.KEYCODE_CHANNEL_UP, AndroidKeyEvent.KEYCODE_PAGE_UP -> {
                if (live && noPickerOpen) model.switchLiveChannel(1) else false
            }
            AndroidKeyEvent.KEYCODE_CHANNEL_DOWN, AndroidKeyEvent.KEYCODE_PAGE_DOWN -> {
                if (live && noPickerOpen) model.switchLiveChannel(-1) else false
            }
            AndroidKeyEvent.KEYCODE_DPAD_CENTER,
            AndroidKeyEvent.KEYCODE_ENTER,
            AndroidKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (!visible) { toggle(); true } else { activity++; false }
            }
            AndroidKeyEvent.KEYCODE_DPAD_LEFT, AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> {
                val wasHidden = !visible
                if (wasHidden && canRewindLive && error == null && code == AndroidKeyEvent.KEYCODE_DPAD_LEFT) {
                    rewind()
                    true
                } else if (canSeek && error == null && noPickerOpen && (wasHidden || timelineFocused || focusTimeline)) {
                    val step = if (key.nativeKeyEvent.repeatCount >= 4) 30_000L else 10_000L
                    if (wasHidden) focusTimeline = true
                    previewSeek(if (code == AndroidKeyEvent.KEYCODE_DPAD_LEFT) -step else step)
                    true
                } else {
                    showControls()
                    wasHidden
                }
            }
            AndroidKeyEvent.KEYCODE_DPAD_UP, AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                val wasHidden = !visible
                showControls()
                wasHidden
            }
            else -> false
        }
    }) {
        AndroidView(factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                isFocusable = false
                keepScreenOn = true
            }
        }, modifier = Modifier.fillMaxSize(), update = {
            it.player = player
            it.keepScreenOn = playing
        }, onRelease = { it.player = null })

        val currentMs = position
        val activeSubtitleText = remember(currentMs, subtitleDelayMs, activeCues, minimized) {
            if (activeCues.isEmpty() || minimized) null
            else activeSubtitleText(activeCues, currentMs - subtitleDelayMs)
        }

        if (activeSubtitleText != null && !minimized) {
            Box(
                Modifier.fillMaxSize().padding(horizontal = 48.dp)
                    .padding(bottom = if (visible) 116.dp else 44.dp),
                contentAlignment = Alignment.BottomCenter
            ) {
                Text(
                    text = activeSubtitleText,
                    color = Color.White,
                    fontSize = model.subtitleFontSize.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = (model.subtitleFontSize + 6).sp,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        shadow = androidx.compose.ui.graphics.Shadow(
                            color = Color.Black,
                            offset = androidx.compose.ui.geometry.Offset(2f, 2f),
                            blurRadius = 4f
                        )
                    ),
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = model.subtitleBgAlpha), RoundedCornerShape(8.dp))
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
        }

        if (minimized) {
            MiniPlayerControls(playbackTitle(request), error != null, expand, exit)
            if (stage == Player.STATE_BUFFERING && error == null) Loading(Modifier.align(Alignment.Center))
            return@Box
        }
        if (!visible) Box(Modifier.size(1.dp).focusRequester(hiddenFocus).focusable())
        val activeError = error
        if (visible || activeError != null) {
            FocusScope(overlayMemory, if (activeError == null) "video-controls" else "video-error") {
                Box(
                    Modifier.align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .fillMaxHeight(0.46f)
                        .background(VideoOverlayGradient)
                )
                Box(Modifier.align(Alignment.TopStart).padding(start = Rail, top = 27.dp)) {
                    IconAction(TvGlyph.CLOSE,
                        if (live) "Stop channel" else "Close player", "video/close",
                        modifier = Modifier
                            .focusRequester(closeFocus)
                            .focusProperties {
                                if (activeError == null) {
                                    down = if (canSeek) timelineFocus else playButtonFocus
                                }
                            }
                            .onPreviewKeyEvent { key ->
                                if (key.type == KeyEventType.KeyDown &&
                                    key.nativeKeyEvent.keyCode == AndroidKeyEvent.KEYCODE_DPAD_UP &&
                                    activeError == null
                                ) {
                                    visible = false
                                    timelineFocused = false
                                    focusTimeline = false
                                    true
                                } else false
                            },
                        onClick = exit)
                }
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .padding(start = Rail, end = Rail, top = 24.dp, bottom = 27.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (live) {
                            val onNow = remember(request.title, position / 30_000L) { model.currentLiveProgram(request.title) }
                            if (onNow != null) {
                                Muted("On now · ${onNow.title}", size = 13, maxLines = 1)
                            }
                        } else if (subtitleParts.isNotEmpty()) {
                            Text(
                                subtitleParts.joinToString(" · "),
                                color = Porcelain.copy(alpha = 0.72f),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Heading(playbackTitle(request), size = 28)
                    }
                    if (activeError != null) {
                        Muted(playerError(activeError, prepared.torrent, "TV"))
                        IconAction(TvGlyph.RETRY, "Retry", "video/retry", preferred = true, primary = true, onClick = retry)
                    } else {
                        if ((!live && duration > 0) || (live && canRewindLive && maxSeekTarget > 0)) {
                            val displayedPosition = seekPreview ?: position
                            val maxLimit = if (live) maxSeekTarget else duration
                            val progressFraction = (displayedPosition.toDouble() / maxLimit).coerceIn(0.0, 1.0).toFloat()
                            val bufferFraction = if (live) 1f else (bufferedPosition.toDouble() / duration).coerceIn(0.0, 1.0).toFloat()
                            val leftLabel = if (live) {
                                val delayFromLive = (maxLimit - displayedPosition).coerceAtLeast(0L)
                                if (delayFromLive > 3_000L) "-${formatPlaybackTime(delayFromLive)}" else formatPlaybackTime(displayedPosition)
                            } else formatPlaybackTime(displayedPosition)
                            val rightLabel = if (live) {
                                val delayFromLive = (maxLimit - displayedPosition).coerceAtLeast(0L)
                                if (delayFromLive <= 3_000L) "● LIVE" else "LIVE"
                            } else formatPlaybackTime(duration)

                            val timeline = if (canSeek) Modifier
                                .focusRequester(timelineFocus)
                                .onFocusChanged { timelineFocused = it.isFocused }
                                .focusProperties {
                                    up = closeFocus
                                    down = playButtonFocus
                                }
                                .onPreviewKeyEvent { key ->
                                    if (key.type == KeyEventType.KeyDown) {
                                        when (key.nativeKeyEvent.keyCode) {
                                            AndroidKeyEvent.KEYCODE_DPAD_LEFT -> {
                                                val step = if (key.nativeKeyEvent.repeatCount >= 4) 30_000L else 10_000L
                                                previewSeek(-step)
                                                true
                                            }
                                            AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> {
                                                val step = if (key.nativeKeyEvent.repeatCount >= 4) 30_000L else 10_000L
                                                previewSeek(step)
                                                true
                                            }
                                            AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                                            AndroidKeyEvent.KEYCODE_ENTER,
                                            AndroidKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                                                val target = seekPreview
                                                if (target != null) {
                                                    player.seekTo(target)
                                                    position = target
                                                    seekPreview = null
                                                    showControls()
                                                } else {
                                                    toggle()
                                                }
                                                true
                                            }
                                            else -> false
                                        }
                                    } else false
                                }
                                .semantics { contentDescription = if (live) "Live TV timeline. Press left to rewind, right to advance to live." else "Timeline. Press left or right to seek." }
                                .focusable() else Modifier
                            Row(timeline.heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Muted(leftLabel, size = 12)
                                Box(Modifier.weight(1f).height(if (timelineFocused) 7.dp else 4.dp)
                                    .background(Fog.copy(alpha = .36f), RoundedCornerShape(2.dp))) {
                                    Box(Modifier.fillMaxWidth(bufferFraction)
                                        .fillMaxHeight().background(Porcelain.copy(alpha = .43f), RoundedCornerShape(2.dp)))
                                    Box(Modifier.fillMaxWidth(progressFraction)
                                        .fillMaxHeight().background(if (timelineFocused) Porcelain else Fog, RoundedCornerShape(2.dp)))
                                }
                                Text(rightLabel, color = if (live && rightLabel.startsWith("●")) Glacier else Fog,
                                    fontSize = 12.sp, fontWeight = if (live && rightLabel.startsWith("●")) FontWeight.Bold else FontWeight.Normal)
                            }
                        } else if (live) {
                            Muted("Live TV", size = 12)
                        }
                        val shouldPause = playRequested && !ended
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val stacked = maxWidth < 450.dp
                            Spacer(Modifier.height(if (stacked) 104.dp else 54.dp))
                            Row(
                                Modifier.align(if (stacked) Alignment.TopStart else Alignment.CenterStart),
                                horizontalArrangement = Arrangement.spacedBy(13.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconAction(if (shouldPause) TvGlyph.PAUSE else TvGlyph.PLAY,
                                    if (shouldPause) "Pause" else "Play", "video/play",
                                    Modifier
                                        .focusRequester(playButtonFocus)
                                        .focusProperties { up = if (canSeek) timelineFocus else closeFocus },
                                    preferred = true,
                                    primary = true, onClick = ::toggle)
                                if (ended && !live && nextEpisode != null) {
                                    Action("Next episode", TvGlyph.SKIP_NEXT, "video/next-episode-ended", primary = true) {
                                        model.openEpisodeSources(request.title, nextEpisode)
                                    }
                                }
                            }
                            Row(Modifier.align(if (stacked) Alignment.BottomEnd else Alignment.CenterEnd),
                                horizontalArrangement = Arrangement.spacedBy(if (maxWidth < 275.dp) 4.dp else 10.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                if (hasMultipleLiveChannels) {
                                    IconAction(TvGlyph.CHEVRON_LEFT, "Previous channel", "video/channel-prev") {
                                        model.switchLiveChannel(-1)
                                    }
                                    IconAction(TvGlyph.NEXT, "Next channel", "video/channel-next") {
                                        model.switchLiveChannel(1)
                                    }
                                }
                                if (!live && nextEpisode != null) {
                                    ExpandingIconAction(
                                        icon = TvGlyph.SKIP_NEXT,
                                        label = "Next episode",
                                        id = "video/next-episode",
                                        description = "Next episode: ${nextEpisode.name}"
                                    ) {
                                        model.openEpisodeSources(request.title, nextEpisode)
                                    }
                                }
                                if (!live) {
                                    IconAction(TvGlyph.GRID, "Change source", "video/change-source", Modifier.focusRequester(sourceFocus), onClick = {
                                        trackType = null
                                        showSubtitlePicker = false
                                        showSourcePicker = true
                                        loadSources()
                                    })
                                }
                                IconAction(TvGlyph.MINIMIZE, "Minimize player", "video/minimize", onClick = minimize)
                                if (tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO }) {
                                    IconAction(TvGlyph.AUDIO_TRACKS, "Audio tracks", "video/audio", Modifier.focusRequester(audioFocus)) {
                                        showSourcePicker = false
                                        showSubtitlePicker = false
                                        trackType = C.TRACK_TYPE_AUDIO
                                    }
                                }
                                if (!live || tracks.groups.any { it.type == C.TRACK_TYPE_TEXT }) {
                                    IconAction(TvGlyph.SUBTITLES, "Subtitles", "video/subtitles", Modifier.focusRequester(subtitleFocus)) {
                                        showSourcePicker = false
                                        trackType = null
                                        showSubtitlePicker = true
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (stage == Player.STATE_BUFFERING && activeError == null && trackType == null && !showSourcePicker && !showSubtitlePicker) {
            Loading(Modifier.align(Alignment.Center), showSpinner = true)
        }
        if (showSubtitlePicker) {
            Box(Modifier.align(Alignment.BottomEnd).padding(end = Rail, bottom = 111.dp)) {
                Popup(alignment = Alignment.BottomEnd, onDismissRequest = ::closeSubtitlePicker,
                    properties = PopupProperties(focusable = true)) {
                    FocusScope(overlayMemory, "subtitles") {
                        SubtitleFloatingPicker(
                            availableSubtitles = (activeSource.subtitles + availableSubtitles).distinctBy { it.url },
                            loading = loadingSubtitles,
                            embeddedOptions = embeddedSubtitleOptions,
                            selectedUrl = selectedSubtitleUrl,
                            subtitleDelayMs = subtitleDelayMs,
                            onSelectExternal = { sub ->
                                selectExternalSubtitle(sub)
                            },
                            onSelectEmbedded = { track ->
                                selectEmbeddedSubtitle(track)
                            },
                            onDisable = {
                                disableSubtitles()
                            },
                            onAdjustDelay = { delta ->
                                adjustSubtitleDelay(delta)
                            },
                            close = ::closeSubtitlePicker
                        )
                    }
                }
            }
        }
        trackType?.let { type ->
            Box(Modifier.align(Alignment.BottomEnd).padding(end = Rail, bottom = 111.dp)) {
                Popup(alignment = Alignment.BottomEnd, onDismissRequest = ::closeTrackPicker,
                    properties = PopupProperties(focusable = true)) {
                    FocusScope(overlayMemory, "tracks/$type") {
                        TrackPicker(player, tracks, type, ::closeTrackPicker)
                    }
                }
            }
        }
        if (showSourcePicker) {
            Box(Modifier.align(Alignment.BottomEnd).padding(end = Rail, bottom = 111.dp)) {
                Popup(alignment = Alignment.BottomEnd, onDismissRequest = ::closeSourcePicker,
                    properties = PopupProperties(focusable = true)) {
                    FocusScope(overlayMemory, "source-picker") {
                        SourceFloatingPicker(
                            sources = sources,
                            currentSource = activeSource,
                            preferredQuality = model.defaultQuality,
                            loading = loadingSources,
                            p2p = p2p,
                            onSelect = { selectedSource ->
                                closeSourcePicker()
                                if (selectedSource != activeSource) {
                                    onSwitchSourceAt(selectedSource, position)
                                }
                            },
                            close = ::closeSourcePicker
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Loading(
    modifier: Modifier = Modifier,
    progress: Float? = null,
    showSpinner: Boolean = false
) {
    if (progress != null || showSpinner) {
        LoadingIndicator(null, modifier.size(34.dp))
    }
}

@Composable
private fun SubtitleFloatingPicker(
    availableSubtitles: List<Subtitle>,
    loading: Boolean,
    embeddedOptions: List<TrackOption>,
    selectedUrl: String?,
    subtitleDelayMs: Long,
    onSelectExternal: (Subtitle) -> Unit,
    onSelectEmbedded: (TrackOption) -> Unit,
    onDisable: () -> Unit,
    onAdjustDelay: (Long) -> Unit,
    close: () -> Unit
) {
    val shape = RoundedCornerShape(16.dp)
    var selectedLanguage by remember { mutableStateOf("All") }
    var selectedSource by remember { mutableStateOf("All") }

    val closeRequester = remember { FocusRequester() }
    val delayRequester = remember { FocusRequester() }
    val langRequester = remember { FocusRequester() }
    val srcRequester = remember { FocusRequester() }
    val listRequester = remember { FocusRequester() }

    val allLanguages = remember(availableSubtitles, embeddedOptions) {
        val set = linkedSetOf("All", "English", "Français", "العربية")
        availableSubtitles.forEach { set.add(normalizeLanguage(it.language)) }
        embeddedOptions.forEach { if (it.language.isNotBlank()) set.add(it.language) }
        set.take(5)
    }

    val allSources = remember(availableSubtitles, embeddedOptions) {
        val set = linkedSetOf("All", "OpenSubtitles")
        if (embeddedOptions.isNotEmpty()) set.add("Embedded")
        availableSubtitles.forEach { sub ->
            if (sub.source.isNotBlank()) set.add(sub.source)
        }
        set.take(4)
    }

    val selectedEmbedded = embeddedOptions.firstOrNull { it.selected }
    val isOffSelected = selectedUrl == null && (selectedEmbedded == null || !selectedEmbedded.selected)

    val filteredEmbedded = remember(embeddedOptions, selectedLanguage, selectedSource) {
        if (selectedSource != "All" && selectedSource != "Embedded") emptyList()
        else {
            embeddedOptions.filter { track ->
                selectedLanguage == "All" || track.language.equals(selectedLanguage, ignoreCase = true)
            }
        }
    }

    val filteredExternal = remember(availableSubtitles, selectedLanguage, selectedSource) {
        availableSubtitles.filter { sub ->
            val srcMatch = when (selectedSource) {
                "All" -> true
                "OpenSubtitles" -> sub.source.isBlank() || sub.source.equals("OpenSubtitles", ignoreCase = true)
                else -> sub.source.equals(selectedSource, ignoreCase = true)
            }
            val langMatch = selectedLanguage == "All" || normalizeLanguage(sub.language).equals(selectedLanguage, ignoreCase = true)
            srcMatch && langMatch
        }
    }

    val formattedDelay = formatSubtitleDelay(subtitleDelayMs)

    Column(
        Modifier.width(340.dp).background(Color(0xF2101114), shape)
            .border(1.dp, Color.White.copy(alpha = 0.16f), shape).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Heading("Subtitles", size = 16)
            IconAction(
                TvGlyph.CLOSE, "Close", "subtitles/close",
                modifier = Modifier.focusRequester(closeRequester).focusProperties { down = delayRequester },
                onClick = close
            )
        }

        Column(
            Modifier.fillMaxWidth().background(Color.White.copy(alpha = 0.05f), RoundedCornerShape(12.dp)).padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Timing Delay", color = Fog, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                Text(formattedDelay, color = Porcelain, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            Row(
                Modifier.fillMaxWidth().focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val delayActions = listOf(
                    Triple("sub-delay-m500", "-0.5s", -500L),
                    Triple("sub-delay-m100", "-0.1s", -100L),
                    Triple("sub-delay-rst", "Reset", 0L),
                    Triple("sub-delay-p100", "+0.1s", 100L),
                    Triple("sub-delay-p500", "+0.5s", 500L)
                )
                delayActions.forEachIndexed { index, (id, label, delta) ->
                    val mod = if (index == 0) {
                        Modifier.focusRequester(delayRequester).focusProperties {
                            up = closeRequester
                            down = langRequester
                        }
                    } else {
                        Modifier.focusProperties {
                            up = closeRequester
                            down = langRequester
                        }
                    }
                    RemoteButton(
                        id = id,
                        modifier = mod,
                        radius = 16,
                        onClick = { onAdjustDelay(delta) }
                    ) { focused ->
                        Text(
                            label,
                            modifier = Modifier
                                .background(if (focused) Porcelain else Slate, RoundedCornerShape(16.dp))
                                .padding(horizontal = 7.dp, vertical = 5.dp),
                            color = if (focused) Ink else Porcelain,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().focusGroup(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Language: ", color = Fog, fontSize = 11.sp, modifier = Modifier.padding(end = 4.dp))
            LazyRow(
                Modifier.fillMaxWidth().focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                itemsIndexed(allLanguages, key = { _, lang -> lang }) { index, lang ->
                    val isSelected = selectedLanguage == lang
                    val mod = if (index == 0) {
                        Modifier.focusRequester(langRequester).focusProperties {
                            up = delayRequester
                            down = srcRequester
                        }
                    } else {
                        Modifier.focusProperties {
                            up = delayRequester
                            down = srcRequester
                        }
                    }
                    RemoteButton(
                        id = "sub-filter-lang-$lang",
                        modifier = mod,
                        radius = 20,
                        onClick = { selectedLanguage = lang }
                    ) { focused ->
                        val bg = when {
                            focused -> Porcelain
                            isSelected -> Slate
                            else -> Color.Transparent
                        }
                        val fg = if (focused) Ink else if (isSelected) Porcelain else Fog
                        Text(
                            lang,
                            modifier = Modifier
                                .background(bg, RoundedCornerShape(20.dp))
                                .border(
                                    width = 1.dp,
                                    color = if (isSelected && !focused) Color.White.copy(alpha = 0.25f) else Color.Transparent,
                                    shape = RoundedCornerShape(20.dp)
                                )
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            color = fg,
                            fontSize = 11.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().focusGroup(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Source: ", color = Fog, fontSize = 11.sp, modifier = Modifier.padding(end = 4.dp))
            LazyRow(
                Modifier.fillMaxWidth().focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                itemsIndexed(allSources, key = { _, src -> src }) { index, src ->
                    val isSelected = selectedSource == src
                    val mod = if (index == 0) {
                        Modifier.focusRequester(srcRequester).focusProperties {
                            up = langRequester
                            down = listRequester
                        }
                    } else {
                        Modifier.focusProperties {
                            up = langRequester
                            down = listRequester
                        }
                    }
                    RemoteButton(
                        id = "sub-filter-src-$src",
                        modifier = mod,
                        radius = 20,
                        onClick = { selectedSource = src }
                    ) { focused ->
                        val bg = when {
                            focused -> Porcelain
                            isSelected -> Slate
                            else -> Color.Transparent
                        }
                        val fg = if (focused) Ink else if (isSelected) Porcelain else Fog
                        Text(
                            src,
                            modifier = Modifier
                                .background(bg, RoundedCornerShape(20.dp))
                                .border(
                                    width = 1.dp,
                                    color = if (isSelected && !focused) Color.White.copy(alpha = 0.25f) else Color.Transparent,
                                    shape = RoundedCornerShape(20.dp)
                                )
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            color = fg,
                            fontSize = 11.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
        }

        if (loading && availableSubtitles.isEmpty()) {
            Row(
                Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(Modifier.size(14.dp), color = Porcelain, strokeWidth = 2.dp)
                Muted("Searching subtitles…", size = 12)
            }
        }

        val initialSelectedIndex = when {
            isOffSelected -> 0
            selectedUrl == null -> {
                val embeddedIdx = filteredEmbedded.indexOfFirst { it.selected }
                if (embeddedIdx >= 0) 1 + embeddedIdx else 0
            }
            else -> {
                val externalIdx = filteredExternal.indexOfFirst { it.url == selectedUrl }
                if (externalIdx >= 0) 1 + filteredEmbedded.size + externalIdx else 0
            }
        }

        LazyColumn(
            Modifier.heightIn(max = 220.dp).focusRequester(listRequester).focusGroup(),
            state = rememberLazyListState(initialSelectedIndex),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item(key = "sub-item-off") {
                RemoteButton(
                    id = "sub-option-off",
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusProperties { up = srcRequester }
                        .semantics {
                            role = Role.RadioButton
                            selected = isOffSelected
                        },
                    preferred = isOffSelected,
                    radius = 8,
                    onClick = {
                        onDisable()
                        close()
                    }
                ) { focused ->
                    val tint = if (focused) Ink else Porcelain
                    Row(
                        Modifier.fillMaxWidth().background(if (focused) Porcelain else Color.Transparent)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Glyph(
                            if (isOffSelected) TvGlyph.CHECK else TvGlyph.RADIO,
                            if (isOffSelected && !focused) Porcelain else tint,
                            Modifier.size(16.dp)
                        )
                        Text("Off", color = tint, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }

            itemsIndexed(filteredEmbedded, key = { index, opt -> "embedded-$index-${opt.label}" }) { _, opt ->
                val isSelected = selectedUrl == null && opt.selected
                RemoteButton(
                    id = "sub-embedded-${opt.label}",
                    modifier = Modifier.fillMaxWidth().semantics {
                        role = Role.RadioButton
                        selected = isSelected
                    },
                    preferred = isSelected,
                    radius = 8,
                    onClick = {
                        onSelectEmbedded(opt)
                        close()
                    }
                ) { focused ->
                    val tint = if (focused) Ink else Porcelain
                    val mutedTint = if (focused) Ink.copy(alpha = 0.70f) else Fog
                    Row(
                        Modifier.fillMaxWidth().background(if (focused) Porcelain else Color.Transparent)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Glyph(
                            if (isSelected) TvGlyph.CHECK else TvGlyph.RADIO,
                            if (isSelected && !focused) Porcelain else tint,
                            Modifier.size(16.dp)
                        )
                        Column(Modifier.weight(1f)) {
                            Text(opt.label, color = tint, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Embedded", color = mutedTint, fontSize = 11.sp)
                        }
                    }
                }
            }

            itemsIndexed(filteredExternal, key = { index, sub -> "external-$index-${sub.url}" }) { _, sub ->
                val isSelected = selectedUrl == sub.url
                val srcLabel = sub.source.ifBlank { "OpenSubtitles" }
                val langLabel = normalizeLanguage(sub.language)
                RemoteButton(
                    id = "sub-ext-${sub.url}",
                    modifier = Modifier.fillMaxWidth().semantics {
                        role = Role.RadioButton
                        selected = isSelected
                    },
                    preferred = isSelected,
                    radius = 8,
                    onClick = {
                        onSelectExternal(sub)
                        close()
                    }
                ) { focused ->
                    val tint = if (focused) Ink else Porcelain
                    val mutedTint = if (focused) Ink.copy(alpha = 0.70f) else Fog
                    Row(
                        Modifier.fillMaxWidth().background(if (focused) Porcelain else Color.Transparent)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Glyph(
                            if (isSelected) TvGlyph.CHECK else TvGlyph.RADIO,
                            if (isSelected && !focused) Porcelain else tint,
                            Modifier.size(16.dp)
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                sub.label.ifBlank { "$langLabel subtitle" },
                                color = tint, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "$langLabel · $srcLabel",
                                color = mutedTint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            if (filteredEmbedded.isEmpty() && filteredExternal.isEmpty()) {
                item(key = "sub-empty") {
                    Muted("No subtitles found for this filter.", Modifier.padding(horizontal = 8.dp, vertical = 6.dp), size = 12)
                }
            }
        }
    }
}

@Composable
private fun BoxScope.MiniPlayerControls(title: String, failed: Boolean, expand: () -> Unit, close: () -> Unit) {
    Row(Modifier.align(Alignment.TopEnd).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        IconAction(TvGlyph.EXPAND, "Full screen", "mini/expand", onClick = expand)
        IconAction(TvGlyph.CLOSE, "Close mini-player", "mini/close", onClick = close)
    }
    Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
        .background(MiniPlayerGradient)
        .padding(start = 12.dp, end = 12.dp, top = 17.dp, bottom = 10.dp)) {
        Text(title, color = Porcelain, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (failed) Muted("Playback stopped. Open full screen to retry.", size = 11)
    }
}

@Composable
private fun TrackPicker(player: Player, tracks: Tracks, type: Int, close: () -> Unit) {
    val subtitle = type == C.TRACK_TYPE_TEXT
    val parameters = player.trackSelectionParameters
    val choices = tracks.groups.filter { it.type == type }.flatMap { group ->
        (0 until group.length).filter { group.isTrackSupported(it) }.map { group to it }
    }.mapIndexed { index, (group, track) ->
        val format = group.getTrackFormat(track)
        val label = if (subtitle) {
            format.label?.takeIf(String::isNotBlank)
                ?: format.language?.takeUnless { it.isBlank() || it == "und" }?.let { Locale.forLanguageTag(it).displayLanguage }
                ?: "Track ${index + 1}"
        } else {
            formatAudioTrackLabel(format, index)
        }
        val override = TrackSelectionOverride(group.mediaTrackGroup, listOf(track))
        val selected = if (subtitle) group.isTrackSelected(track)
            else parameters.overrides[group.mediaTrackGroup]?.trackIndices?.contains(track) == true
        TrackOption(label, selected, override)
    }
    val options = listOf(TrackOption(if (subtitle) "Off" else "Automatic", choices.none(TrackOption::selected))) + choices
    val selectedIndex = options.indexOfFirst(TrackOption::selected).coerceAtLeast(0)
    val shape = RoundedCornerShape(15.dp)
    Column(Modifier.width(244.dp).background(Color(0xF2101114), shape)
        .border(1.dp, Color.White.copy(alpha = .16f), shape).padding(11.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 7.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Heading(if (subtitle) "Subtitles" else "Audio", size = 16)
            IconAction(TvGlyph.CLOSE, "Close", "tracks/close", onClick = close)
        }
        LazyColumn(Modifier.heightIn(max = 198.dp), state = rememberLazyListState(selectedIndex)) {
            itemsIndexed(options, key = { index, _ -> index }) { index, option ->
                RemoteButton(
                    id = "tracks/$index",
                    modifier = Modifier.fillMaxWidth().semantics {
                        role = Role.RadioButton
                        selected = option.selected
                    },
                    preferred = index == selectedIndex,
                    radius = 7,
                    onClick = {
                        val selection = parameters.buildUpon()
                        selection.clearOverridesOfType(type)
                        selection.setTrackTypeDisabled(type, subtitle && option.override == null)
                        option.override?.let(selection::setOverrideForType)
                        player.trackSelectionParameters = selection.build()
                        close()
                    }
                ) { focused ->
                    Row(
                        Modifier.fillMaxWidth().background(if (focused) Porcelain else Color.Transparent)
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val tint = if (focused) Ink else Porcelain
                        Glyph(if (option.selected) TvGlyph.CHECK else TvGlyph.RADIO,
                            if (option.selected && !focused) Porcelain else tint, Modifier.size(17.dp))
                        Text(option.label, color = tint, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceFloatingPicker(
    sources: List<Source>, currentSource: Source, preferredQuality: String, loading: Boolean, p2p: Boolean,
    onSelect: (Source) -> Unit, close: () -> Unit
) {
    var inspectedSource by remember { mutableStateOf<Source?>(null) }
    val shape = RoundedCornerShape(15.dp)
    val selectedIndex = sources.indexOfFirst { it == currentSource }
        .takeIf { it >= 0 }
        ?: sources.indexOfFirst { it.provider == currentSource.provider && it.label == currentSource.label }
            .coerceAtLeast(0)
    Column(
        Modifier.width(280.dp).background(Color(0xF2101114), shape)
            .border(1.dp, Color.White.copy(alpha = .16f), shape).padding(11.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 7.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Heading("Sources", size = 16)
            IconAction(TvGlyph.CLOSE, "Close", "sources/close", onClick = close)
        }
        if (loading) {
            Row(
                Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CircularProgressIndicator(Modifier.size(16.dp), color = Porcelain, strokeWidth = 2.dp)
                Muted("Finding sources…", size = 13)
            }
        } else if (sources.isEmpty()) {
            Muted("No other streams available.", Modifier.padding(horizontal = 8.dp, vertical = 10.dp), size = 13)
        } else {
            LazyColumn(
                Modifier.heightIn(max = 240.dp),
                state = rememberLazyListState(selectedIndex),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                itemsIndexed(sources, key = { index, s -> s.provider + s.label + index }) { index, s ->
                    val isSelected = s == currentSource
                    val transport = if (s.url != null) "Direct" else if (p2p) "Torrent" else "Torrent off"
                    RemoteButton(
                        id = "floating-sources/$index",
                        modifier = Modifier.fillMaxWidth().semantics {
                            role = Role.RadioButton
                            selected = isSelected
                        },
                        preferred = index == selectedIndex,
                        radius = 8,
                        onLongClick = { inspectedSource = s },
                        onLongClickLabel = "Source details",
                        onClick = { if (s.url != null || p2p) onSelect(s) else inspectedSource = s }
                    ) { focused ->
                        val tint = if (focused) Ink else Porcelain
                        val mutedTint = if (focused) Ink.copy(alpha = 0.70f) else Fog
                        Row(
                            Modifier.fillMaxWidth().background(if (focused) Porcelain else Color.Transparent)
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Glyph(
                                if (isSelected) TvGlyph.CHECK else TvGlyph.RADIO,
                                if (isSelected && !focused) Porcelain else tint,
                                Modifier.size(16.dp)
                            )
                            SourceHealthDot(s, focused)
                            Column(Modifier.weight(1f)) {
                                Text(
                                    s.label, color = tint, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                                val preferredTag = "Preferred".takeIf {
                                    sourceQuality(s)?.equals(preferredQuality, ignoreCase = true) == true
                                }
                                val desc = listOfNotNull(s.provider, transport, preferredTag, s.description.trim().takeIf(String::isNotBlank))
                                    .joinToString(" · ")
                                Text(desc, color = mutedTint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
    inspectedSource?.let { SourceDetails(it) { inspectedSource = null } }
}
