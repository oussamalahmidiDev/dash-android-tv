@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.afterglow

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.concurrent.atomic.AtomicReference

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
internal fun PlaybackScreen(
    request: PlayRequest,
    modifier: Modifier,
    minimized: Boolean,
    minimize: () -> Unit,
    expand: () -> Unit,
    model: AfterglowViewModel,
    onExit: () -> Unit,
    onStarted: () -> Unit,
    record: (Long, Long, Boolean) -> Unit
) {
    val context = LocalContext.current.applicationContext
    val uiContext = LocalContext.current
    val activityContext = remember(uiContext) { uiContext.findActivity() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val preparation = remember { AtomicReference<Job?>() }
    var portraitMode by remember(request.token) { mutableStateOf(false) }

    DisposableEffect(activityContext, minimized, portraitMode) {
        val act = activityContext
        if (act != null) {
            val insets = WindowCompat.getInsetsController(act.window, act.window.decorView)
            if (!minimized) {
                insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                insets.hide(WindowInsetsCompat.Type.systemBars())
                act.requestedOrientation = if (portraitMode) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                }
            } else {
                insets.show(WindowInsetsCompat.Type.systemBars())
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
        onDispose {
            if (act != null) {
                val insets = WindowCompat.getInsetsController(act.window, act.window.decorView)
                insets.show(WindowInsetsCompat.Type.systemBars())
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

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
    val triedSources = remember(request.title.key, request.episode?.id) { mutableStateListOf<Source>() }
    var autoFallbacksUsed by remember(request.title.key, request.episode?.id) { mutableIntStateOf(0) }
    val stop = { engine?.cancel(); onExit() }
    val nextFallback = if (request.title.kind != Kind.LIVE) {
        model.nextFallbackSource(activeSource, triedSources.toList())
    } else null

    LaunchedEffect(problem, model.playerSources, model.loadingPlayerSources, model.autoFallbackSource) {
        if (problem != null && request.title.kind != Kind.LIVE) {
            if (triedSources.none { it.matchesSavedSource(activeSource) }) {
                triedSources.add(activeSource)
            }
            if (model.playerSources.isEmpty() && !model.loadingPlayerSources) {
                model.loadSourcesForPlayer(request.title, request.episode)
            } else if (model.autoFallbackSource && autoFallbacksUsed < 4) {
                val candidate = model.nextFallbackSource(activeSource, triedSources.toList())
                if (candidate != null) {
                    autoFallbacksUsed++
                    triedSources.add(candidate)
                    model.switchPlayerSource(candidate, resumePosition)
                }
            }
        }
    }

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
                prepared = withContext(Dispatchers.IO) {
                    direct(context, activeSource, useCache = request.title.kind != Kind.LIVE)
                }
            } else {
                TorrentEngine.exclusive.withLock {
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
                                selection.receive().also { chosen ->
                                    files = emptyList()
                                    if (activeSource.fileIndex != chosen.index) {
                                        model.rememberSource(request.title, request.episode, activeSource.copy(fileIndex = chosen.index))
                                    }
                                }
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

    val media = prepared
    if (media != null) {
        Box(modifier) {
            key(media) {
                PhoneVideo(
                    prepared = media,
                    request = request,
                    activeSource = activeSource,
                    initialPosition = resumePosition,
                    minimized = minimized,
                    portraitMode = portraitMode,
                    onToggleOrientation = { portraitMode = !portraitMode },
                    minimize = minimize,
                    expand = expand,
                    sources = model.playerSources,
                    loadingSources = model.loadingPlayerSources,
                    p2p = model.p2p,
                    triedSources = triedSources,
                    autoFallbacksUsed = autoFallbacksUsed,
                    onConsumeAutoFallback = { autoFallbacksUsed++ },
                    loadSources = { model.loadSourcesForPlayer(request.title, request.episode) },
                    onSwitchSourceAt = model::switchPlayerSource,
                    model = model,
                    exit = stop,
                    onStarted = onStarted,
                    record = { position, duration, ended ->
                        if (request.title.kind != Kind.LIVE) {
                            resumePosition = if (ended) 0 else position
                            record(position, duration, ended)
                        }
                    },
                    retry = { retry++ }
                )
            }
        }
    } else if (minimized) {
        Box(modifier) {
            PhoneMiniPlayerBar(
                title = playbackTitle(request),
                subtitle = if (problem != null) "Tap to retry" else "Loading stream…",
                playing = false,
                buffering = problem == null && files.isEmpty(),
                failed = problem != null,
                player = null,
                onTogglePlay = null,
                onExpand = expand,
                onClose = stop
            )
        }
    } else {
        val error = problem
        val poster = request.title.backdrop.ifBlank { request.title.poster }
        Box(modifier.fillMaxSize().background(Ink)) {
            if (poster.isNotBlank()) {
                Artwork(poster, request.title.allowHttp, Modifier.fillMaxSize(), ContentScale.Crop)
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.radialGradient(listOf(Ink.copy(alpha = 0.55f), Ink.copy(alpha = 0.94f)), radius = 1400f)
                    )
                )
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(listOf(Ink.copy(alpha = 0.65f), Color.Transparent, Ink.copy(alpha = 0.85f), Ink))
                    )
                )
            }
            Row(
                Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                PhoneIconAction(TvGlyph.CLOSE, "Close player", containerColor = Ink.copy(alpha = 0.62f), onClick = stop)
                PhoneIconAction(TvGlyph.MINIMIZE, "Minimize player", containerColor = Ink.copy(alpha = 0.62f), onClick = minimize)
            }
            if (files.isNotEmpty()) {
                Column(
                    Modifier.align(Alignment.Center).widthIn(max = 560.dp).padding(horizontal = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Heading("Choose a video file", size = 22)
                    LazyColumn(
                        Modifier.fillMaxWidth().heightIn(max = 300.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(files, key = TorrentVideo::index) { file ->
                            val megabytes = file.bytes / (1024 * 1024)
                            PhoneListItem(file.name, "$megabytes MB") {
                                selection.trySend(file)
                            }
                        }
                    }
                }
            } else {
                val torrentStats = engine?.stats?.collectAsState()?.value
                Column(
                    Modifier.align(Alignment.Center).padding(horizontal = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    if (error != null) {
                        Heading(request.episode?.name ?: request.title.name, size = 24)
                        Muted(error, size = 14)
                        Spacer(Modifier.height(4.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            PhoneAction("Try again", TvGlyph.RETRY, primary = nextFallback == null) { retry++ }
                            if (nextFallback != null) {
                                PhoneAction("Try next source", TvGlyph.SKIP_NEXT, primary = true) {
                                    if (triedSources.none { it.matchesSavedSource(activeSource) }) triedSources.add(activeSource)
                                    triedSources.add(nextFallback)
                                    model.switchPlayerSource(nextFallback, resumePosition)
                                }
                            } else if (request.title.kind != Kind.LIVE) {
                                PhoneAction("Choose source", TvGlyph.GRID) { model.changeSource() }
                            }
                        }
                    } else {
                        LoadingIndicator(null, Modifier.size(34.dp))
                        if (torrentStats != null) {
                            val parts = buildList {
                                if (torrentStats.seeds > 0) add("${torrentStats.seeds} seeds")
                                if (torrentStats.peers > 0) add("${torrentStats.peers} peers")
                                if (torrentStats.downloadBytesPerSec > 0L) add(formatDownloadSpeed(torrentStats.downloadBytesPerSec))
                            }
                            if (parts.isNotEmpty()) {
                                Muted(parts.joinToString(" · "), size = 12)
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class SeekTapFeedback(val forward: Boolean, val label: String, val token: Int)

@SuppressLint("InflateParams")
@Composable
private fun PhoneVideo(
    prepared: Prepared,
    request: PlayRequest,
    activeSource: Source,
    initialPosition: Long,
    minimized: Boolean,
    portraitMode: Boolean,
    onToggleOrientation: () -> Unit,
    minimize: () -> Unit,
    expand: () -> Unit,
    sources: List<Source>,
    loadingSources: Boolean,
    p2p: Boolean,
    triedSources: MutableList<Source>,
    autoFallbacksUsed: Int,
    onConsumeAutoFallback: () -> Unit,
    loadSources: () -> Unit,
    onSwitchSourceAt: (Source, Long) -> Unit,
    model: AfterglowViewModel,
    exit: () -> Unit,
    onStarted: () -> Unit,
    record: (Long, Long, Boolean) -> Unit,
    retry: () -> Unit
) {
    val context = LocalContext.current
    val activityContext = remember(context) { context.findActivity() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestRecord by rememberUpdatedState(record)
    val latestStarted by rememberUpdatedState(onStarted)
    val live = request.title.kind == Kind.LIVE
    val episodesList = model.details?.title?.takeIf { it.key == request.title.key }?.episodes
        ?.ifEmpty { request.title.episodes } ?: request.title.episodes
    val nextEpisode = remember(episodesList, request.episode) {
        nextEpisodeAfter(episodesList, request.episode)
    }
    val hasMultipleLiveChannels = remember(live, model.local) {
        live && model.local.liveTitles.size > 1
    }
    val player = remember(prepared) {
        makePlayer(context, prepared, initialPosition.takeUnless { live } ?: C.TIME_UNSET, model.audioPassthrough, live = live)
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
    val isOfflineFile = activeSource.url?.startsWith("file://", ignoreCase = true) == true
    val playbackYear = remember(request.title, request.episode) { playbackYear(request) }
    val subtitleParts = remember(playbackYear, quality, isOfflineFile) {
        listOfNotNull(
            if (isOfflineFile) "Offline" else null,
            playbackYear,
            quality?.takeIf(String::isNotBlank)
        )
    }

    var playing by remember { mutableStateOf(false) }
    var playRequested by remember(player) { mutableStateOf(player.playWhenReady) }
    var stage by remember(player) { mutableIntStateOf(player.playbackState) }
    var error by remember { mutableStateOf<PlaybackException?>(null) }
    var tracks by remember { mutableStateOf(Tracks.EMPTY) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(C.TIME_UNSET) }
    var bufferedPosition by remember { mutableLongStateOf(0L) }
    var seekable by remember { mutableStateOf(false) }
    var visible by remember { mutableStateOf(true) }
    var activity by remember { mutableIntStateOf(0) }
    var trackType by remember { mutableStateOf<Int?>(null) }
    var showSourcePicker by remember { mutableStateOf(false) }
    var showSubtitlePicker by remember { mutableStateOf(false) }
    var showSubtitleSyncBar by remember { mutableStateOf(false) }
    var audioDecisionApplied by remember(request.token) { mutableStateOf(false) }
    var upNextDismissed by remember(request.token) { mutableStateOf(false) }
    var upNextCountdown by remember(request.token) { mutableIntStateOf(10) }
    var ended by remember { mutableStateOf(false) }
    var hasPlayed by remember { mutableStateOf(false) }
    var scrubbingPosition by remember(player) { mutableStateOf<Float?>(null) }
    var seekFeedback by remember { mutableStateOf<SeekTapFeedback?>(null) }
    var liveEdgePosition by remember(player) { mutableLongStateOf(0L) }
    val maxSeekTarget = if (live) liveEdgePosition.coerceAtLeast(position) else duration
    val canRewindLive = live && (seekable || player.isCurrentMediaItemSeekable)
    val canSeek = (!live && duration > 0 && seekable) || (live && canRewindLive && maxSeekTarget > 0)
    val isBehindLive = live && (maxSeekTarget - position > 3_000L)

    DisposableEffect(playing) {
        if (playing) {
            activityContext?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activityContext?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    val savedResume = remember(request.token) { model.getResume(request.title, request.episode) }
    var availableSubtitles by remember(request.token) { mutableStateOf<List<Subtitle>>(emptyList()) }
    var loadingSubtitles by remember(request.token) { mutableStateOf(false) }
    var externalSubtitlesLoaded by remember(request.token) { mutableStateOf(false) }
    var selectedSubtitleUrl by remember(request.token) { mutableStateOf<String?>(null) }
    var selectedRememberedSubtitle by remember(request.token) { mutableStateOf<Subtitle?>(null) }
    var activeCues by remember(request.token) { mutableStateOf<List<SubtitleCue>>(emptyList()) }
    var subtitleDelayMs by remember(request.token) { mutableLongStateOf(savedResume?.subtitleDelayMs ?: 0L) }
    var subtitleDecisionApplied by remember(request.token) { mutableStateOf(false) }
    var externalRestoreFailed by remember(request.token) { mutableStateOf(false) }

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
            val override = androidx.media3.common.TrackSelectionOverride(group.mediaTrackGroup, listOf(track))
            val selected = group.isTrackSelected(track)
            TrackOption(label, selected, override, language = lang, source = "Embedded", trackIndex = index)
        }
    }
    val coroutineScope = rememberCoroutineScope()
    var subtitleDownloadJob by remember { mutableStateOf<Job?>(null) }

    fun selectExternalSubtitle(sub: Subtitle, persist: Boolean = true, isRememberedRestore: Boolean = false) {
        selectedSubtitleUrl = sub.url
        selectedRememberedSubtitle = sub
        subtitleDecisionApplied = true
        subtitleDownloadJob?.cancel()
        val selection = player.trackSelectionParameters.buildUpon()
        selection.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        player.trackSelectionParameters = selection.build()

        subtitleDownloadJob = coroutineScope.launch(Dispatchers.IO) {
            var loaded = false
            try {
                val req = Request.Builder().url(sub.url).header("User-Agent", "Mozilla/5.0").build()
                val allowHttp = activeSource.allowHttp || sub.url.startsWith("https://", ignoreCase = true)
                Network.client(allowHttp).newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val text = resp.body?.string().orEmpty()
                        if (text.isNotBlank()) {
                            val parsed = parseSubtitles(text)
                            if (parsed.isNotEmpty()) {
                                loaded = true
                                withContext(Dispatchers.Main) {
                                    if (selectedSubtitleUrl == sub.url) activeCues = parsed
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
            if (!loaded && isRememberedRestore) {
                withContext(Dispatchers.Main) {
                    if (selectedSubtitleUrl == sub.url) {
                        externalRestoreFailed = true
                    }
                }
            }
        }
        if (persist) {
            model.saveSubtitlePreference(
                request,
                subtitleMode = "external",
                subtitleUrl = sub.url,
                subtitleLanguage = sub.language,
                subtitleLabel = sub.label,
                subtitleDelayMs = subtitleDelayMs,
                updateSubtitleSelection = true
            )
        }
    }

    fun selectEmbeddedSubtitle(option: TrackOption, persist: Boolean = true) {
        subtitleDownloadJob?.cancel()
        selectedSubtitleUrl = null
        selectedRememberedSubtitle = null
        activeCues = emptyList()
        subtitleDecisionApplied = true
        val selection = player.trackSelectionParameters.buildUpon()
        selection.clearOverridesOfType(C.TRACK_TYPE_TEXT)
        selection.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, option.override == null)
        option.override?.let(selection::setOverrideForType)
        player.trackSelectionParameters = selection.build()
        if (persist) {
            model.saveSubtitlePreference(
                request,
                subtitleMode = "embedded",
                subtitleUrl = null,
                subtitleLanguage = option.language,
                subtitleLabel = option.label,
                subtitleTrackIndex = option.trackIndex,
                subtitleDelayMs = subtitleDelayMs,
                updateSubtitleSelection = true
            )
        }
    }

    fun disableSubtitles(persist: Boolean = true) {
        subtitleDownloadJob?.cancel()
        selectedSubtitleUrl = null
        selectedRememberedSubtitle = null
        activeCues = emptyList()
        subtitleDecisionApplied = true
        val selection = player.trackSelectionParameters.buildUpon()
        selection.clearOverridesOfType(C.TRACK_TYPE_TEXT)
        selection.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        player.trackSelectionParameters = selection.build()
        if (persist) {
            model.saveSubtitlePreference(
                request,
                subtitleMode = "off",
                subtitleUrl = null,
                subtitleLanguage = null,
                subtitleLabel = null,
                subtitleTrackIndex = null,
                subtitleDelayMs = subtitleDelayMs,
                updateSubtitleSelection = true
            )
        }
    }

    fun adjustSubtitleDelay(delta: Long) {
        subtitleDelayMs = if (delta == 0L) 0L else (subtitleDelayMs + delta).coerceIn(-30_000L, 30_000L)
        model.saveSubtitlePreference(request, subtitleDelayMs = subtitleDelayMs)
    }

    LaunchedEffect(request.token) {
        val savedMode = savedResume?.effectiveSubtitleMode
        when (savedMode) {
            "off" -> disableSubtitles(persist = false)
            "external" -> {
                val rememberedUrl = savedResume.subtitleUrl
                if (!rememberedUrl.isNullOrBlank()) {
                    val directSub = Subtitle(
                        url = rememberedUrl,
                        language = savedResume.subtitleLanguage ?: "und",
                        label = savedResume.subtitleLabel.orEmpty()
                    )
                    selectExternalSubtitle(directSub, persist = false, isRememberedRestore = true)
                }
            }
        }
        loadingSubtitles = true
        val fetched = withContext(Dispatchers.IO) {
            model.getSubtitles(request.title, request.episode)
        }
        availableSubtitles = fetched
        loadingSubtitles = false
        externalSubtitlesLoaded = true
    }

    LaunchedEffect(tracks, stage, externalSubtitlesLoaded, externalRestoreFailed, subtitleDecisionApplied) {
        val tracksReady = stage == Player.STATE_READY || tracks.groups.isNotEmpty()
        if (!tracksReady) return@LaunchedEffect
        val savedMode = savedResume?.effectiveSubtitleMode
        if (savedMode == "off") {
            if (!player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) {
                disableSubtitles(persist = false)
            }
            return@LaunchedEffect
        }
        if (savedMode == "external") {
            if (!externalRestoreFailed) return@LaunchedEffect
            if (!externalSubtitlesLoaded) return@LaunchedEffect
            val allExternal = (activeSource.subtitles + availableSubtitles).distinctBy { it.url }
            val fallback = savedResume.subtitleLabel?.takeIf(String::isNotBlank)?.let { label ->
                allExternal.firstOrNull { it.label.equals(label, ignoreCase = true) }
            } ?: savedResume.subtitleLanguage?.let { lang ->
                findMatchingExternalSubtitle(allExternal, lang)
            }
            externalRestoreFailed = false
            if (fallback != null && fallback.url != selectedSubtitleUrl) {
                selectExternalSubtitle(fallback, persist = false)
            }
            return@LaunchedEffect
        }
        if (subtitleDecisionApplied) return@LaunchedEffect
        if (savedMode == "embedded") {
            val matched = findRememberedEmbeddedTrack(
                embeddedSubtitleOptions,
                savedResume.subtitleLabel,
                savedResume.subtitleLanguage,
                savedResume.subtitleTrackIndex
            )
            if (matched != null) {
                selectEmbeddedSubtitle(matched, persist = false)
                return@LaunchedEffect
            }
        }
        val preferredLang = model.defaultSubtitleLanguage
        if (preferredLang.equals("Off", ignoreCase = true)) {
            disableSubtitles(persist = false)
            return@LaunchedEffect
        }
        val matchingEmbedded = findMatchingEmbeddedTrack(embeddedSubtitleOptions, preferredLang)
        if (matchingEmbedded != null) {
            selectEmbeddedSubtitle(matchingEmbedded, persist = false)
            return@LaunchedEffect
        }
        if (!externalSubtitlesLoaded) return@LaunchedEffect
        val allExternal = (activeSource.subtitles + availableSubtitles).distinctBy { it.url }
        val matchingExternal = findMatchingExternalSubtitle(allExternal, preferredLang)
        if (matchingExternal != null) {
            selectExternalSubtitle(matchingExternal, persist = false)
        } else {
            disableSubtitles(persist = false)
        }
    }

    LaunchedEffect(tracks, stage, audioDecisionApplied, model.defaultAudioLanguage) {
        if (audioDecisionApplied) return@LaunchedEffect
        val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        if (audioGroups.isEmpty()) return@LaunchedEffect
        audioDecisionApplied = true
        val preferredAudio = model.defaultAudioLanguage
        if (preferredAudio.isBlank() || preferredAudio.equals("Auto", ignoreCase = true)) return@LaunchedEffect
        val options = buildList {
            audioGroups.forEach { group ->
                for (index in 0 until group.length) {
                    if (group.isTrackSupported(index)) {
                        val format = group.getTrackFormat(index)
                        val lang = format.language?.takeUnless { it.isBlank() || it == "und" }?.let(::normalizeLanguage).orEmpty()
                        add(
                            TrackOption(
                                label = formatAudioTrackLabel(format, index),
                                selected = group.isTrackSelected(index),
                                override = androidx.media3.common.TrackSelectionOverride(group.mediaTrackGroup, listOf(index)),
                                language = lang,
                                trackIndex = index
                            )
                        )
                    }
                }
            }
        }
        val matched = findMatchingAudioTrack(options, preferredAudio)
        if (matched != null && !matched.selected && matched.override != null) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .addOverride(matched.override)
                .build()
        }
    }

    val nextFallback = remember(error, sources, activeSource, triedSources.size, live) {
        if (error != null && !live) model.nextFallbackSource(activeSource, triedSources.toList()) else null
    }
    LaunchedEffect(error, sources, loadingSources, model.autoFallbackSource) {
        if (error != null && !live) {
            if (triedSources.none { it.matchesSavedSource(activeSource) }) {
                triedSources.add(activeSource)
            }
            if (sources.isEmpty() && !loadingSources) {
                loadSources()
            } else if (model.autoFallbackSource && !hasPlayed && autoFallbacksUsed < 4) {
                val candidate = model.nextFallbackSource(activeSource, triedSources.toList())
                if (candidate != null) {
                    onConsumeAutoFallback()
                    triedSources.add(candidate)
                    onSwitchSourceAt(candidate, position.takeIf { it > 0L } ?: initialPosition)
                }
            }
        }
    }

    val showUpNext = !live && !minimized && nextEpisode != null && duration >= 90_000L &&
        position > 0L && (duration - position) in 1L..35_000L && !upNextDismissed && !ended &&
        error == null && trackType == null && !showSourcePicker && !showSubtitlePicker && !showSubtitleSyncBar

    LaunchedEffect(showUpNext, playing, nextEpisode) {
        val targetEpisode = nextEpisode
        if (!showUpNext || targetEpisode == null) {
            upNextCountdown = 10
            return@LaunchedEffect
        }
        while (upNextCountdown > 0) {
            delay(1_000L)
            if (playing) upNextCountdown--
        }
        if (!upNextDismissed) {
            model.autoPlayNextEpisode(request.title, targetEpisode)
        }
    }

    fun showControls() {
        visible = true
        activity++
    }

    fun rewind() {
        if (live) {
            if (player.isCurrentMediaItemSeekable) {
                val target = liveRewindTarget(player.currentPosition)
                player.seekTo(target)
                position = target
            }
        } else {
            player.seekBack()
            position = player.currentPosition
        }
        activity++
    }

    fun forward() {
        if (live) {
            if (canRewindLive) {
                val target = liveAdvanceTarget(player.currentPosition, maxSeekTarget)
                player.seekTo(target)
                position = target
            }
        } else {
            player.seekForward()
            position = player.currentPosition
        }
        activity++
    }

    fun seekToLive() {
        val target = maxSeekTarget.coerceAtLeast(player.currentPosition)
        player.seekTo(target)
        position = target
        showControls()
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

    LaunchedEffect(seekFeedback?.token) {
        if (seekFeedback != null) {
            delay(850)
            seekFeedback = null
        }
    }

    DisposableEffect(player, lifecycle) {
        val liveRecovery = LiveRecoveryBudget()
        var liveRecoveryJob: Job? = null
        var liveHealthyJob: Job? = null
        fun scheduleLiveRecovery(reason: String): Boolean {
            if (!live) return false
            val delayMs = liveRecovery.nextDelayMs(SystemClock.elapsedRealtime()) ?: return false
            Log.w("AfterglowTorrent", "[LIVE_RECOVER] reason=$reason, delay=${delayMs}ms")
            error = null
            liveHealthyJob?.cancel()
            liveRecoveryJob?.cancel()
            liveRecoveryJob = coroutineScope.launch {
                delay(delayMs)
                player.seekToDefaultPosition()
                player.prepare()
                player.playWhenReady = true
            }
            return true
        }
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
                if (live) {
                    liveHealthyJob?.cancel()
                    if (isPlaying) {
                        liveHealthyJob = coroutineScope.launch {
                            delay(5_000L)
                            liveRecovery.reset()
                        }
                    }
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                playRequested = playWhenReady
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                stage = playbackState
                if (playbackState == Player.STATE_ENDED) {
                    if (scheduleLiveRecovery("STATE_ENDED")) return
                    ended = true
                    latestRecord(0, player.duration, true)
                    showControls()
                }
            }

            override fun onPlayerError(problem: PlaybackException) {
                if (live && isRecoverableLiveError(problem.errorCode, playbackHttpStatusCode(problem))) {
                    if (scheduleLiveRecovery("ERROR_${problem.errorCode}")) return
                }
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
            liveRecoveryJob?.cancel()
            liveHealthyJob?.cancel()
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
                    duration > 0 && duration - position < 60_000L && duration - saved >= 60_000L)
            ) {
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
        showSubtitleSyncBar = false
        if (!minimized) showControls()
    }

    LaunchedEffect(minimized, visible, playing, activity, trackType, showSourcePicker, showSubtitlePicker, showSubtitleSyncBar, error, scrubbingPosition) {
        if (!minimized && visible && playing && trackType == null && !showSourcePicker &&
            !showSubtitlePicker && !showSubtitleSyncBar && error == null && scrubbingPosition == null
        ) {
            delay(5_000)
            visible = false
        }
    }

    BackHandler(!minimized) {
        when {
            showSubtitleSyncBar -> showSubtitleSyncBar = false
            showSubtitlePicker -> showSubtitlePicker = false
            showSourcePicker -> showSourcePicker = false
            trackType != null -> trackType = null
            error == null -> minimize()
            else -> exit()
        }
    }

    if (minimized) {
        val program = remember(live, request.title, position / 30_000L) {
            if (live) model.currentLiveProgram(request.title) else null
        }
        val sub = when {
            error != null -> "Playback failed · Tap to retry"
            program != null -> "On now · ${program.title}"
            request.episode != null -> request.title.name
            else -> if (playRequested) "Playing" else "Paused"
        }
        PhoneMiniPlayerBar(
            title = playbackTitle(request),
            subtitle = sub,
            playing = playRequested && !ended,
            buffering = stage == Player.STATE_BUFFERING && error == null,
            failed = error != null,
            player = player,
            onTogglePlay = { toggle() },
            onExpand = expand,
            onClose = exit
        )
        return
    }

    val activeError = error
    val currentMs = position
    val activeSubtitleText = remember(currentMs, subtitleDelayMs, activeCues) {
        if (activeCues.isEmpty()) null else activeSubtitleText(activeCues, currentMs - subtitleDelayMs)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(canSeek, live, activeError) {
                detectTapGestures(
                    onTap = {
                        visible = !visible
                        if (visible) activity++
                    },
                    onDoubleTap = { offset ->
                        if (activeError != null) return@detectTapGestures
                        val width = size.width.toFloat()
                        when {
                            canSeek && offset.x < width * 0.38f -> {
                                rewind()
                                seekFeedback = SeekTapFeedback(
                                    forward = false,
                                    label = if (live) "-30s" else "-10s",
                                    token = (seekFeedback?.token ?: 0) + 1
                                )
                            }
                            canSeek && offset.x > width * 0.62f -> {
                                forward()
                                seekFeedback = SeekTapFeedback(
                                    forward = true,
                                    label = if (live) "+10s" else "+30s",
                                    token = (seekFeedback?.token ?: 0) + 1
                                )
                            }
                            else -> toggle()
                        }
                    }
                )
            }
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    isFocusable = false
                    keepScreenOn = true
                }
            },
            modifier = Modifier.fillMaxSize(),
            update = {
                it.player = player
                it.keepScreenOn = playing
            },
            onRelease = { it.player = null }
        )

        if (activeSubtitleText != null) {
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = if (visible) 128.dp else 28.dp),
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
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                )
            }
        }

        AnimatedVisibility(
            visible = seekFeedback != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(if (seekFeedback?.forward == true) Alignment.CenterEnd else Alignment.CenterStart)
                .padding(horizontal = 42.dp)
        ) {
            seekFeedback?.let { fb ->
                Surface(
                    shape = CircleShape,
                    color = Ink.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f))
                ) {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Glyph(
                            if (fb.forward) TvGlyph.FORWARD else TvGlyph.REWIND,
                            Porcelain,
                            Modifier.size(24.dp)
                        )
                        Text(fb.label, color = Porcelain, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = visible || activeError != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(110.dp)
                        .background(
                            Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.78f), Color.Transparent))
                        )
                )
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .fillMaxHeight(0.55f)
                        .background(VideoOverlayGradient)
                )

                // Top bar
                Row(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .safeDrawingPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    PhoneIconAction(
                        TvGlyph.CLOSE,
                        if (live) "Stop channel" else "Close player",
                        containerColor = Ink.copy(alpha = 0.62f),
                        onClick = exit
                    )
                    PhoneIconAction(
                        TvGlyph.MINIMIZE,
                        "Minimize player",
                        containerColor = Ink.copy(alpha = 0.62f),
                        onClick = minimize
                    )
                    Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                        Text(
                            playbackTitle(request),
                            color = Porcelain,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (live) {
                            val onNow = remember(request.title, position / 30_000L) {
                                model.currentLiveProgram(request.title)
                            }
                            if (onNow != null) {
                                Muted("On now · ${onNow.title}", size = 12, maxLines = 1)
                            }
                        } else if (subtitleParts.isNotEmpty()) {
                            Muted(subtitleParts.joinToString(" · "), size = 12, maxLines = 1)
                        }
                    }
                    Surface(
                        onClick = onToggleOrientation,
                        shape = CircleShape,
                        color = Ink.copy(alpha = 0.62f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f))
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Glyph(TvGlyph.EXPAND, Porcelain, Modifier.size(16.dp))
                            Text(
                                if (portraitMode) "Landscape" else "Portrait",
                                color = Porcelain,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                // Center playback controls
                if (activeError == null) {
                    val shouldPause = playRequested && !ended
                    Row(
                        Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (hasMultipleLiveChannels) {
                            PhoneIconAction(
                                TvGlyph.CHEVRON_LEFT,
                                "Previous channel",
                                size = 48.dp,
                                containerColor = Ink.copy(alpha = 0.56f)
                            ) { model.switchLiveChannel(-1) }
                        }
                        if (canSeek && (!live || canRewindLive)) {
                            PhoneIconAction(
                                TvGlyph.REWIND,
                                if (live) "Rewind 30s" else "Rewind 10s",
                                size = 50.dp,
                                containerColor = Ink.copy(alpha = 0.56f)
                            ) { rewind() }
                        }
                        PhoneIconAction(
                            if (shouldPause) TvGlyph.PAUSE else TvGlyph.PLAY,
                            if (shouldPause) "Pause" else "Play",
                            primary = true,
                            size = 64.dp
                        ) { toggle() }
                        if (canSeek && !live) {
                            PhoneIconAction(
                                TvGlyph.FORWARD,
                                "Forward 30s",
                                size = 50.dp,
                                containerColor = Ink.copy(alpha = 0.56f)
                            ) { forward() }
                        }
                        if (hasMultipleLiveChannels) {
                            PhoneIconAction(
                                TvGlyph.NEXT,
                                "Next channel",
                                size = 48.dp,
                                containerColor = Ink.copy(alpha = 0.56f)
                            ) { model.switchLiveChannel(1) }
                        }
                    }
                } else {
                    Column(
                        Modifier.align(Alignment.Center).padding(horizontal = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            playerError(activeError, prepared.torrent, "device"),
                            color = Porcelain,
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            PhoneAction("Retry", TvGlyph.RETRY, primary = nextFallback == null, onClick = retry)
                            if (nextFallback != null) {
                                PhoneAction("Try next source", TvGlyph.SKIP_NEXT, primary = true) {
                                    if (triedSources.none { it.matchesSavedSource(activeSource) }) triedSources.add(activeSource)
                                    triedSources.add(nextFallback)
                                    onSwitchSourceAt(nextFallback, position.takeIf { it > 0L } ?: initialPosition)
                                }
                            } else if (!live) {
                                PhoneAction("Choose source", TvGlyph.GRID) {
                                    showSourcePicker = true
                                    loadSources()
                                }
                            }
                        }
                    }
                }

                // Bottom scrub bar & quick pickers
                if (activeError == null) {
                    Column(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .safeDrawingPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if ((!live && duration > 0) || (live && canRewindLive && maxSeekTarget > 0)) {
                            val maxLimit = if (live) maxSeekTarget else duration
                            val displayedPosition = scrubbingPosition?.toLong() ?: position
                            val leftLabel = if (live) {
                                val delayFromLive = (maxLimit - displayedPosition).coerceAtLeast(0L)
                                if (delayFromLive > 3_000L) "-${formatPlaybackTime(delayFromLive)}" else formatPlaybackTime(displayedPosition)
                            } else formatPlaybackTime(displayedPosition)
                            val rightLabel = if (live) {
                                val delayFromLive = (maxLimit - displayedPosition).coerceAtLeast(0L)
                                if (delayFromLive <= 3_000L) "● LIVE" else "LIVE"
                            } else formatPlaybackTime(duration)

                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Muted(leftLabel, size = 12)
                                Slider(
                                    value = (scrubbingPosition ?: position.toFloat()).coerceIn(0f, maxLimit.toFloat().coerceAtLeast(1f)),
                                    onValueChange = { value ->
                                        scrubbingPosition = value
                                        activity++
                                    },
                                    onValueChangeFinished = {
                                        scrubbingPosition?.let { target ->
                                            val ms = target.toLong().coerceIn(0L, maxLimit)
                                            player.seekTo(ms)
                                            position = ms
                                        }
                                        scrubbingPosition = null
                                        activity++
                                    },
                                    valueRange = 0f..maxLimit.toFloat().coerceAtLeast(1f),
                                    enabled = canSeek,
                                    modifier = Modifier.weight(1f).height(28.dp),
                                    colors = SliderDefaults.colors(
                                        thumbColor = Porcelain,
                                        activeTrackColor = Porcelain,
                                        inactiveTrackColor = Fog.copy(alpha = 0.36f)
                                    )
                                )
                                Text(
                                    rightLabel,
                                    color = if (live && rightLabel.startsWith("●")) Glacier else Fog,
                                    fontSize = 12.sp,
                                    fontWeight = if (live && rightLabel.startsWith("●")) FontWeight.Bold else FontWeight.Normal,
                                    modifier = if (live && isBehindLive) {
                                        Modifier.clip(RoundedCornerShape(8.dp)).clickable { seekToLive() }.padding(horizontal = 4.dp)
                                    } else Modifier
                                )
                            }
                        } else if (live) {
                            Muted("Live TV", size = 12)
                        }

                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (live && isBehindLive) {
                                item("go-live") {
                                    PhoneAction("Go to live", TvGlyph.RADIO, primary = true) { seekToLive() }
                                }
                            }
                            if (!live && nextEpisode != null) {
                                item("next-ep") {
                                    PhoneAction(
                                        "Next episode",
                                        TvGlyph.SKIP_NEXT,
                                        primary = ended
                                    ) { model.openEpisodeSources(request.title, nextEpisode) }
                                }
                            }
                            if (!live) {
                                item("sources") {
                                    PhoneAction("Sources", TvGlyph.GRID) {
                                        trackType = null
                                        showSubtitlePicker = false
                                        showSourcePicker = true
                                        loadSources()
                                    }
                                }
                            }
                            if (tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO }) {
                                item("audio") {
                                    PhoneAction("Audio", TvGlyph.AUDIO_TRACKS) {
                                        showSourcePicker = false
                                        showSubtitlePicker = false
                                        trackType = C.TRACK_TYPE_AUDIO
                                    }
                                }
                            }
                            if (!live || tracks.groups.any { it.type == C.TRACK_TYPE_TEXT }) {
                                item("subtitles") {
                                    PhoneAction("Subtitles", TvGlyph.SUBTITLES) {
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

        val upNextEpisode = nextEpisode
        if (showUpNext && upNextEpisode != null) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .safeDrawingPadding()
                    .padding(horizontal = 16.dp, vertical = if (visible) 120.dp else 18.dp)
                    .widthIn(max = 320.dp),
                shape = RoundedCornerShape(16.dp),
                color = Color(0xEB14161B),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                shadowElevation = 12.dp
            ) {
                Column(
                    Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Up Next in ${upNextCountdown}s",
                            color = Glacier,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        PhoneIconAction(TvGlyph.CLOSE, "Dismiss up next", size = 26.dp) {
                            upNextDismissed = true
                        }
                    }
                    Text(
                        "${episodeShortLabel(upNextEpisode)} · ${upNextEpisode.name}",
                        color = Porcelain,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    PhoneAction("Play next episode", TvGlyph.SKIP_NEXT, Modifier.fillMaxWidth(), primary = true) {
                        upNextDismissed = true
                        model.autoPlayNextEpisode(request.title, upNextEpisode)
                    }
                }
            }
        }

        if (showSubtitleSyncBar) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .safeDrawingPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                shape = RoundedCornerShape(16.dp),
                color = Color(0xEC14161B),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                shadowElevation = 10.dp
            ) {
                Column(
                    Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("Subtitle Sync", color = Fog, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Text(formatSubtitleDelay(subtitleDelayMs), color = Porcelain, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        listOf("-0.5s" to -500L, "-0.1s" to -100L, "0s" to 0L, "+0.1s" to 100L, "+0.5s" to 500L).forEach { (label, delta) ->
                            Surface(
                                onClick = { adjustSubtitleDelay(delta) },
                                shape = RoundedCornerShape(14.dp),
                                color = Slate
                            ) {
                                Text(
                                    label,
                                    color = Porcelain,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                        Surface(
                            onClick = { showSubtitleSyncBar = false },
                            shape = RoundedCornerShape(14.dp),
                            color = Porcelain
                        ) {
                            Text(
                                "Done",
                                color = Ink,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }
        }

        if (stage == Player.STATE_BUFFERING && activeError == null && trackType == null && !showSourcePicker && !showSubtitlePicker) {
            val torrentStats = prepared.engine?.stats?.collectAsState()?.value
            Column(
                Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LoadingIndicator(null, Modifier.size(36.dp))
                if (torrentStats != null) {
                    val parts = buildList {
                        if (torrentStats.seeds > 0) add("${torrentStats.seeds} seeds")
                        if (torrentStats.peers > 0) add("${torrentStats.peers} peers")
                        if (torrentStats.downloadBytesPerSec > 0L) add(formatDownloadSpeed(torrentStats.downloadBytesPerSec))
                    }
                    if (parts.isNotEmpty()) {
                        Surface(shape = CircleShape, color = Ink.copy(alpha = 0.72f)) {
                            Text(
                                parts.joinToString(" · "),
                                color = Porcelain,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        }

        if (showSubtitlePicker) {
            SubtitleBottomSheet(
                availableSubtitles = (listOfNotNull(selectedRememberedSubtitle) + activeSource.subtitles + availableSubtitles).distinctBy { it.url },
                loading = loadingSubtitles,
                embeddedOptions = embeddedSubtitleOptions,
                selectedUrl = selectedSubtitleUrl,
                subtitleDelayMs = subtitleDelayMs,
                onSelectExternal = { selectExternalSubtitle(it) },
                onSelectEmbedded = { selectEmbeddedSubtitle(it) },
                onDisable = { disableSubtitles() },
                onAdjustDelay = ::adjustSubtitleDelay,
                onOpenLiveSync = {
                    showSubtitlePicker = false
                    visible = false
                    showSubtitleSyncBar = true
                },
                close = { showSubtitlePicker = false; showControls() }
            )
        }

        trackType?.let { type ->
            AudioTrackBottomSheet(
                player = player,
                tracks = tracks,
                type = type,
                close = { trackType = null; showControls() }
            )
        }

        if (showSourcePicker) {
            SourceBottomSheet(
                sources = sources,
                currentSource = activeSource,
                preferredQuality = model.defaultQuality,
                loading = loadingSources,
                p2p = p2p,
                onSelect = { selectedSource ->
                    showSourcePicker = false
                    if (selectedSource != activeSource) {
                        onSwitchSourceAt(selectedSource, position)
                    }
                },
                close = { showSourcePicker = false; showControls() }
            )
        }
    }
}

@Composable
private fun PhoneMiniPlayerBar(
    title: String,
    subtitle: String,
    playing: Boolean,
    buffering: Boolean,
    failed: Boolean,
    player: Player?,
    onTogglePlay: (() -> Unit)?,
    onExpand: () -> Unit,
    onClose: () -> Unit
) {
    Surface(
        onClick = onExpand,
        modifier = Modifier.fillMaxSize(),
        shape = RoundedCornerShape(14.dp),
        color = Slate,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
        shadowElevation = 10.dp
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                Modifier
                    .width(82.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Ink)
            ) {
                if (player != null) {
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                useController = false
                                isFocusable = false
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                        update = { it.player = player },
                        onRelease = { it.player = null }
                    )
                }
                if (buffering) {
                    LoadingIndicator(null, Modifier.align(Alignment.Center).size(18.dp))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    title,
                    color = Porcelain,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    subtitle,
                    color = if (failed) Color(0xFFFF7888) else Fog,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (onTogglePlay != null && !failed) {
                PhoneIconAction(
                    if (playing) TvGlyph.PAUSE else TvGlyph.PLAY,
                    if (playing) "Pause" else "Play",
                    size = 36.dp,
                    containerColor = Color.White.copy(alpha = 0.10f),
                    onClick = onTogglePlay
                )
            }
            PhoneIconAction(
                TvGlyph.CLOSE,
                "Close mini-player",
                size = 36.dp,
                containerColor = Color.White.copy(alpha = 0.10f),
                onClick = onClose
            )
        }
    }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SubtitleBottomSheet(
    availableSubtitles: List<Subtitle>,
    loading: Boolean,
    embeddedOptions: List<TrackOption>,
    selectedUrl: String?,
    subtitleDelayMs: Long,
    onSelectExternal: (Subtitle) -> Unit,
    onSelectEmbedded: (TrackOption) -> Unit,
    onDisable: () -> Unit,
    onAdjustDelay: (Long) -> Unit,
    onOpenLiveSync: () -> Unit,
    close: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedLanguage by remember { mutableStateOf("All") }
    var selectedSource by remember { mutableStateOf("All") }

    val allLanguages = remember(availableSubtitles, embeddedOptions) {
        val set = linkedSetOf("All", "English", "Français", "العربية")
        availableSubtitles.forEach { set.add(normalizeLanguage(it.language)) }
        embeddedOptions.forEach { if (it.language.isNotBlank()) set.add(it.language) }
        set.take(6)
    }
    val allSources = remember(availableSubtitles, embeddedOptions) {
        val set = linkedSetOf("All", "OpenSubtitles")
        if (embeddedOptions.isNotEmpty()) set.add("Embedded")
        availableSubtitles.forEach { sub ->
            if (sub.source.isNotBlank()) set.add(sub.source)
        }
        set.take(5)
    }

    val selectedEmbedded = embeddedOptions.firstOrNull { it.selected }
    val isOffSelected = selectedUrl == null && (selectedEmbedded == null || !selectedEmbedded.selected)
    val filteredEmbedded = remember(embeddedOptions, selectedLanguage, selectedSource) {
        if (selectedSource != "All" && selectedSource != "Embedded") emptyList()
        else embeddedOptions.filter { track ->
            selectedLanguage == "All" ||
                languagesMatch(track.language, selectedLanguage) ||
                languagesMatch(track.label, selectedLanguage)
        }
    }
    val filteredExternal = remember(availableSubtitles, selectedLanguage, selectedSource) {
        availableSubtitles.filter { sub ->
            val srcMatch = when (selectedSource) {
                "All" -> true
                "OpenSubtitles" -> sub.source.isBlank() || sub.source.equals("OpenSubtitles", ignoreCase = true)
                else -> sub.source.equals(selectedSource, ignoreCase = true)
            }
            val langMatch = selectedLanguage == "All" || languagesMatch(sub.language, selectedLanguage)
            srcMatch && langMatch
        }
    }

    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = sheetState,
        sheetMaxWidth = 540.dp,
        dragHandle = null,
        containerColor = Color(0xFF101114),
        contentColor = Porcelain
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(top = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Heading("Subtitles", size = 19)
                PhoneIconAction(TvGlyph.CLOSE, "Close", size = 34.dp, onClick = close)
            }

            LazyColumn(
                Modifier.fillMaxWidth().weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "sub-delay") {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(Color.White.copy(alpha = 0.05f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Timing Delay", color = Fog, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(formatSubtitleDelay(subtitleDelayMs), color = Porcelain, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                Surface(
                                    onClick = onOpenLiveSync,
                                    shape = RoundedCornerShape(12.dp),
                                    color = Porcelain.copy(alpha = 0.14f)
                                ) {
                                    Text(
                                        "Live sync",
                                        color = Porcelain,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf("-0.5s" to -500L, "-0.1s" to -100L, "Reset" to 0L, "+0.1s" to 100L, "+0.5s" to 500L).forEach { (label, delta) ->
                                Surface(
                                    onClick = { onAdjustDelay(delta) },
                                    shape = RoundedCornerShape(16.dp),
                                    color = Slate
                                ) {
                                    Text(
                                        label,
                                        color = Porcelain,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "sub-lang-filters") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(allLanguages, key = { it }) { lang ->
                            val isSelected = selectedLanguage == lang
                            Surface(
                                onClick = { selectedLanguage = lang },
                                shape = CircleShape,
                                color = if (isSelected) Porcelain else Slate
                            ) {
                                Text(
                                    lang,
                                    color = if (isSelected) Ink else Porcelain,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }

                item(key = "sub-src-filters") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(allSources, key = { it }) { src ->
                            val isSelected = selectedSource == src
                            Surface(
                                onClick = { selectedSource = src },
                                shape = CircleShape,
                                color = if (isSelected) Porcelain else Slate
                            ) {
                                Text(
                                    src,
                                    color = if (isSelected) Ink else Porcelain,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }

                if (loading && availableSubtitles.isEmpty()) {
                    item(key = "sub-loading") {
                        Row(
                            Modifier.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(Modifier.size(16.dp), color = Porcelain, strokeWidth = 2.dp)
                            Muted("Searching subtitles…", size = 13)
                        }
                    }
                }

                item(key = "sub-item-off") {
                    PickerRadioRow("Off", null, isOffSelected) {
                        onDisable()
                        close()
                    }
                }
                itemsIndexed(filteredEmbedded, key = { index, opt -> "embedded-$index-${opt.label}" }) { _, opt ->
                    val isSelected = selectedUrl == null && opt.selected
                    PickerRadioRow(opt.label, "Embedded", isSelected) {
                        onSelectEmbedded(opt)
                        close()
                    }
                }
                itemsIndexed(filteredExternal, key = { index, sub -> "external-$index-${sub.url}" }) { _, sub ->
                    val isSelected = selectedUrl == sub.url
                    val srcLabel = sub.source.ifBlank { "OpenSubtitles" }
                    val langLabel = normalizeLanguage(sub.language)
                    PickerRadioRow(sub.label.ifBlank { "$langLabel subtitle" }, "$langLabel · $srcLabel", isSelected) {
                        onSelectExternal(sub)
                        close()
                    }
                }
                if (filteredEmbedded.isEmpty() && filteredExternal.isEmpty()) {
                    item(key = "sub-empty") {
                        Muted("No subtitles found for this filter.", Modifier.padding(vertical = 8.dp), size = 12)
                    }
                }
            }
        }
    }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AudioTrackBottomSheet(player: Player, tracks: Tracks, type: Int, close: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val subtitle = type == C.TRACK_TYPE_TEXT
    val parameters = player.trackSelectionParameters
    val choices = tracks.groups.filter { it.type == type }.flatMap { group ->
        (0 until group.length).filter { group.isTrackSupported(it) }.map { group to it }
    }.mapIndexed { index, (group, track) ->
        val format = group.getTrackFormat(track)
        val label = formatAudioTrackLabel(format, index)
        val override = androidx.media3.common.TrackSelectionOverride(group.mediaTrackGroup, listOf(track))
        val selected = parameters.overrides[group.mediaTrackGroup]?.trackIndices?.contains(track) == true
        TrackOption(label, selected, override)
    }
    val options = listOf(TrackOption("Automatic", choices.none(TrackOption::selected))) + choices
    val selectedIndex = options.indexOfFirst(TrackOption::selected).coerceAtLeast(0)

    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = sheetState,
        sheetMaxWidth = 500.dp,
        dragHandle = null,
        containerColor = Color(0xFF101114),
        contentColor = Porcelain
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(top = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Heading(if (subtitle) "Subtitles" else "Audio", size = 19)
                PhoneIconAction(TvGlyph.CLOSE, "Close", size = 34.dp, onClick = close)
            }
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f, fill = false),
                state = rememberLazyListState(selectedIndex),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                itemsIndexed(options, key = { index, _ -> index }) { _, option ->
                    PickerRadioRow(option.label, null, option.selected) {
                        val selection = parameters.buildUpon()
                        selection.clearOverridesOfType(type)
                        selection.setTrackTypeDisabled(type, subtitle && option.override == null)
                        option.override?.let(selection::setOverrideForType)
                        player.trackSelectionParameters = selection.build()
                        close()
                    }
                }
            }
        }
    }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SourceBottomSheet(
    sources: List<Source>,
    currentSource: Source,
    preferredQuality: String,
    loading: Boolean,
    p2p: Boolean,
    onSelect: (Source) -> Unit,
    close: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var inspectedSource by remember { mutableStateOf<Source?>(null) }
    val selectedIndex = sources.indexOfFirst { it == currentSource }
        .takeIf { it >= 0 }
        ?: sources.indexOfFirst { it.provider == currentSource.provider && it.label == currentSource.label }
            .coerceAtLeast(0)

    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = sheetState,
        sheetMaxWidth = 540.dp,
        dragHandle = null,
        containerColor = Color(0xFF101114),
        contentColor = Porcelain
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(top = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Heading("Sources", size = 19)
                PhoneIconAction(TvGlyph.CLOSE, "Close", size = 34.dp, onClick = close)
            }
            if (loading) {
                Row(
                    Modifier.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = Porcelain, strokeWidth = 2.dp)
                    Muted("Finding sources…", size = 13)
                }
            } else if (sources.isEmpty()) {
                Muted("No other streams available.", Modifier.padding(vertical = 10.dp), size = 13)
            } else {
                LazyColumn(
                    Modifier.fillMaxWidth().weight(1f, fill = false),
                    state = rememberLazyListState(selectedIndex),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(sources, key = { index, s -> s.provider + s.label + index }) { _, s ->
                        val isSelected = s.matchesSavedSource(currentSource)
                        val transport = if (s.url != null) "Direct" else if (p2p) "Torrent" else "Torrent off"
                        val matchesQuality = sourceQuality(s)?.equals(preferredQuality, ignoreCase = true) == true
                        val seeds = remember(s) { s.seedCount() }
                        val size = remember(s) { s.fileSize() }
                        val origin = remember(s) { s.originName() }
                        val headline = remember(s) { s.cleanedReleaseTitle().ifBlank { s.label } }
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isSelected) Porcelain.copy(alpha = 0.14f) else Slate)
                                .combinedClickable(
                                    role = Role.RadioButton,
                                    onLongClick = { inspectedSource = s },
                                    onLongClickLabel = "Source details",
                                    onClick = { if (s.url != null || p2p) onSelect(s) else inspectedSource = s }
                                )
                                .semantics { selected = isSelected }
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Glyph(if (isSelected) TvGlyph.CHECK else TvGlyph.RADIO, Porcelain, Modifier.size(17.dp))
                                SourceHealthDot(s, inverted = false)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Text(
                                            headline, color = Porcelain, fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (matchesQuality) {
                                            Glyph(TvGlyph.STAR_FILLED, Porcelain, Modifier.size(11.dp))
                                        }
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                                    ) {
                                        if (seeds != null) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                                Glyph(TvGlyph.PEERS, Fog, Modifier.size(11.dp))
                                                Text("$seeds", color = Fog, fontSize = 11.sp, maxLines = 1)
                                            }
                                        }
                                        if (size != null) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                                Glyph(TvGlyph.STORAGE, Fog, Modifier.size(11.dp))
                                                Text(size, color = Fog, fontSize = 11.sp, maxLines = 1)
                                            }
                                        }
                                        val sourceText = origin ?: transport
                                        Row(
                                            Modifier.weight(1f, fill = false),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            Glyph(TvGlyph.SERVER, Fog, Modifier.size(11.dp))
                                            Text(sourceText, color = Fog, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    inspectedSource?.let { src ->
        SourceDetails(src, onPlay = if (src.url != null || p2p) ({ onSelect(src) }) else null) {
            inspectedSource = null
        }
    }
}

@Composable
private fun PickerRadioRow(title: String, subtitle: String?, isSelected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().semantics {
            role = Role.RadioButton
            selected = isSelected
        },
        shape = RoundedCornerShape(10.dp),
        color = if (isSelected) Porcelain.copy(alpha = 0.14f) else Slate
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Glyph(if (isSelected) TvGlyph.CHECK else TvGlyph.RADIO, Porcelain, Modifier.size(17.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = Porcelain, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!subtitle.isNullOrBlank()) {
                    Text(subtitle, color = Fog, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
