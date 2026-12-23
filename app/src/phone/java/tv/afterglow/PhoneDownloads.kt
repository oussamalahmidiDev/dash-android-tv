package tv.afterglow

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val DownloadGreen = Color(0xFF4CD964)
internal val DownloadAmber = Color(0xFFFFB266)

@Composable
internal fun CircularDownloadControl(
    state: ActiveDownloadState,
    modifier: Modifier = Modifier,
    diameter: Dp = 32.dp,
    tint: Color = Glacier,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    onPlayDownloaded: () -> Unit,
    onDelete: (() -> Unit)? = null
) {
    val phase = state.phase
    val spinTransition = rememberInfiniteTransition(label = "download-preparing-spin")
    val spinAngle by spinTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "spin-angle"
    )

    val accessibilityLabel = when (phase) {
        is DownloadPhase.Idle -> "Download"
        is DownloadPhase.Preparing -> "Preparing download, tap to cancel"
        is DownloadPhase.Downloading -> "Downloading ${(phase.progress * 100).toInt()}%, tap to cancel"
        is DownloadPhase.Completed -> "Downloaded, tap to play offline"
        is DownloadPhase.Failed -> "Download failed, tap to retry"
    }

    Box(
        modifier
            .size(diameter)
            .clip(CircleShape)
            .semantics { contentDescription = accessibilityLabel }
            .combinedClickable(
                role = Role.Button,
                onLongClick = if (phase is DownloadPhase.Completed) onDelete else null,
                onLongClickLabel = if (phase is DownloadPhase.Completed && onDelete != null) "Delete download" else null,
                onClick = {
                    when (phase) {
                        is DownloadPhase.Idle, is DownloadPhase.Failed -> onStart()
                        is DownloadPhase.Preparing, is DownloadPhase.Downloading -> onCancel()
                        is DownloadPhase.Completed -> onPlayDownloaded()
                    }
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        when (phase) {
            is DownloadPhase.Idle -> {
                Box(
                    Modifier
                        .fillMaxSize()
                        .border(1.5.dp, Color.White.copy(alpha = 0.28f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Glyph(TvGlyph.DOWNLOAD, Porcelain, Modifier.size(diameter * 0.48f))
                }
            }
            is DownloadPhase.Preparing -> {
                Canvas(Modifier.fillMaxSize().padding(1.5.dp)) {
                    val strokePx = 2.2.dp.toPx()
                    drawCircle(
                        color = Color.White.copy(alpha = 0.20f),
                        style = Stroke(width = strokePx)
                    )
                    drawArc(
                        color = tint,
                        startAngle = spinAngle,
                        sweepAngle = 100f,
                        useCenter = false,
                        style = Stroke(width = strokePx, cap = StrokeCap.Round)
                    )
                    val boxSize = size.minDimension * 0.28f
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset((size.width - boxSize) / 2f, (size.height - boxSize) / 2f),
                        size = Size(boxSize, boxSize),
                        cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                    )
                }
            }
            is DownloadPhase.Downloading -> {
                val sweep = (phase.progress.coerceIn(0.03f, 1f)) * 360f
                Canvas(Modifier.fillMaxSize().padding(1.5.dp)) {
                    val strokePx = 2.4.dp.toPx()
                    drawCircle(
                        color = Color.White.copy(alpha = 0.20f),
                        style = Stroke(width = strokePx)
                    )
                    drawArc(
                        color = tint,
                        startAngle = -90f,
                        sweepAngle = sweep,
                        useCenter = false,
                        style = Stroke(width = strokePx, cap = StrokeCap.Round)
                    )
                    val boxSize = size.minDimension * 0.28f
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset((size.width - boxSize) / 2f, (size.height - boxSize) / 2f),
                        size = Size(boxSize, boxSize),
                        cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                    )
                }
            }
            is DownloadPhase.Completed -> {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(DownloadGreen.copy(alpha = 0.18f), CircleShape)
                        .border(1.6.dp, DownloadGreen, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Glyph(TvGlyph.CHECK, DownloadGreen, Modifier.size(diameter * 0.48f))
                }
            }
            is DownloadPhase.Failed -> {
                Box(
                    Modifier
                        .fillMaxSize()
                        .border(1.6.dp, DownloadAmber, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text("!", color = DownloadAmber, fontSize = (diameter.value * 0.48f).sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
internal fun DownloadsScreen(model: AfterglowViewModel) {
    val activeDownloads = model.downloads.activeList
    val completedDownloads = model.downloads.completedList
    var pendingDelete by remember { mutableStateOf<DownloadRecord?>(null) }
    val bottomPadding = LocalBottomChromePadding.current

    Box(Modifier.fillMaxSize().background(BrowseBackground)) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = PhoneMargin, end = PhoneMargin, top = 16.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item("downloads/header") {
                Row(
                    Modifier.statusBarsPadding().padding(bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    PhoneIconAction(TvGlyph.BACK, "Back") { model.openDownloads(false) }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Heading("Downloads", size = 26)
                        val subtitle = when {
                            activeDownloads.isEmpty() && completedDownloads.isEmpty() -> "Save movies and episodes for offline viewing"
                            activeDownloads.isNotEmpty() -> "${activeDownloads.size} active · ${completedDownloads.size} available offline"
                            else -> "${completedDownloads.size} ${if (completedDownloads.size == 1) "title" else "titles"} available offline"
                        }
                        Muted(subtitle, size = 12)
                    }
                }
            }

            if (activeDownloads.isEmpty() && completedDownloads.isEmpty()) {
                item("downloads/empty") {
                    Surface(
                        Modifier.fillMaxWidth().padding(top = 12.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = Slate,
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
                    ) {
                        Column(
                            Modifier.padding(22.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Glyph(TvGlyph.DOWNLOAD, Fog, Modifier.size(28.dp))
                            Heading("No downloads yet", size = 19)
                            Muted(
                                "Tap the download button on any movie, episode, or source to save it locally and watch offline.",
                                size = 13
                            )
                        }
                    }
                }
            }

            if (activeDownloads.isNotEmpty()) {
                item("downloads/active-header") {
                    Heading("Downloading", size = 19, modifier = Modifier.padding(top = 6.dp))
                }
                items(activeDownloads, key = { "active/${it.key}" }) { item ->
                    DownloadRowCard(
                        title = item.title,
                        episode = item.episode,
                        state = item,
                        onOpenTitle = { model.open(item.title) },
                        onPlay = { model.playOrPickSources(item.title, item.episode) },
                        onRetry = { model.downloadOrPickSource(item.title, item.episode) },
                        onCancel = { model.downloads.cancelDownload(item.key, removeFiles = true) },
                        onDelete = { model.downloads.deleteCompleted(item.key) }
                    )
                }
            }

            if (completedDownloads.isNotEmpty()) {
                item("downloads/completed-header") {
                    Heading("Available Offline", size = 19, modifier = Modifier.padding(top = 6.dp))
                }
                items(completedDownloads, key = { "done/${it.key}" }) { record ->
                    val state = model.downloads.state(record.title, record.episode)
                    DownloadRowCard(
                        title = record.title,
                        episode = record.episode,
                        state = state,
                        onOpenTitle = { model.open(record.title) },
                        onPlay = { model.playOrPickSources(record.title, record.episode) },
                        onRetry = { model.downloadOrPickSource(record.title, record.episode) },
                        onCancel = { model.downloads.cancelDownload(record.key, removeFiles = true) },
                        onDelete = { pendingDelete = record }
                    )
                }
            }
        }

        pendingDelete?.let { record ->
            ConfirmDashAction(
                title = "Delete download?",
                explanation = "Remove “${record.title.name}${record.episode?.let { " · ${episodeShortLabel(it)}" }.orEmpty()}” (${formatDownloadBytes(record.fileSize)}) from this device?",
                keepLabel = "Keep",
                confirmLabel = "Delete",
                onDismiss = { pendingDelete = null },
                onConfirm = {
                    model.downloads.deleteCompleted(record.key)
                    pendingDelete = null
                }
            )
        }
    }
}

@Composable
private fun DownloadRowCard(
    title: Title,
    episode: Episode?,
    state: ActiveDownloadState,
    onOpenTitle: () -> Unit,
    onPlay: () -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit
) {
    val thumb = episode?.thumbnail?.takeIf(String::isNotBlank)
        ?: title.backdrop.ifBlank { title.poster }
    Surface(
        onClick = if (state.phase is DownloadPhase.Completed) onPlay else onOpenTitle,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = Slate,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
    ) {
        Row(
            Modifier.fillMaxWidth().padding(11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                Modifier
                    .width(96.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(Ink)
            ) {
                if (thumb.isBlank()) Prism(Modifier.matchParentSize())
                else Artwork(thumb, title.allowHttp, Modifier.matchParentSize(), ContentScale.Crop)
            }

            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    title.name,
                    color = Porcelain,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val line = if (episode != null) {
                    "${episodeShortLabel(episode)} · ${episode.name}"
                } else {
                    listOf(
                        if (title.kind == Kind.SERIES) "TV Show" else "Movie",
                        title.year
                    ).filter(String::isNotBlank).joinToString(" · ")
                }
                if (line.isNotBlank()) {
                    Muted(line, size = 12, maxLines = 1)
                }
                val statusColor = when (state.phase) {
                    is DownloadPhase.Completed -> DownloadGreen
                    is DownloadPhase.Failed -> DownloadAmber
                    else -> Glacier
                }
                Text(
                    state.statusText,
                    color = statusColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                when (state.phase) {
                    is DownloadPhase.Preparing, is DownloadPhase.Downloading -> {
                        CircularDownloadControl(
                            state = state,
                            diameter = 34.dp,
                            tint = Glacier,
                            onStart = onRetry,
                            onCancel = onCancel,
                            onPlayDownloaded = onPlay
                        )
                    }
                    is DownloadPhase.Completed -> {
                        PhoneIconAction(TvGlyph.PLAY, "Play offline", primary = true, size = 34.dp, onClick = onPlay)
                        PhoneIconAction(TvGlyph.TRASH, "Delete download", size = 34.dp, onClick = onDelete)
                    }
                    is DownloadPhase.Failed -> {
                        PhoneIconAction(TvGlyph.RETRY, "Retry download", primary = true, size = 34.dp, onClick = onRetry)
                        PhoneIconAction(TvGlyph.CLOSE, "Remove failed download", size = 34.dp, onClick = onCancel)
                    }
                    is DownloadPhase.Idle -> Unit
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhoneCardActionSheet(
    title: Title,
    episode: Episode?,
    resume: Resume?,
    downloadState: ActiveDownloadState?,
    isFavorite: Boolean,
    inContinueWatching: Boolean,
    onPlay: () -> Unit,
    onPlayFromBeginning: (() -> Unit)?,
    onChooseSource: (() -> Unit)?,
    onStartDownload: (() -> Unit)?,
    onCancelDownload: (() -> Unit)?,
    onDeleteDownload: (() -> Unit)?,
    onToggleFavorite: (() -> Unit)?,
    onToggleWatched: (() -> Unit)?,
    onRemoveContinue: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val subtitle = episode?.let { "${episodeShortLabel(it)} · ${it.name}" }
        ?: listOf(title.year, title.genre).filter(String::isNotBlank).joinToString(" · ")
    val isDownloaded = downloadState?.phase is DownloadPhase.Completed

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF14161B),
        contentColor = Porcelain
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.padding(bottom = 4.dp)) {
                Heading(title.name, size = 20)
                if (subtitle.isNotBlank()) Muted(subtitle, size = 13, maxLines = 1)
                if (downloadState != null && downloadState.phase !is DownloadPhase.Idle) {
                    Text(
                        downloadState.statusText,
                        color = if (isDownloaded) DownloadGreen else Glacier,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            val primaryLabel = when {
                isDownloaded && resume?.canResume == true -> "Resume offline"
                isDownloaded -> "Play offline"
                resume?.canResume == true -> "Resume"
                episode != null || title.kind == Kind.MOVIE -> "Play"
                else -> "View details"
            }
            SheetActionRow(primaryLabel, TvGlyph.PLAY, primary = true, onClick = onPlay)

            onPlayFromBeginning?.let {
                SheetActionRow("Play from beginning", TvGlyph.RETRY, onClick = it)
            }
            if (!isDownloaded) {
                onChooseSource?.let {
                    SheetActionRow("Choose source", TvGlyph.GRID, onClick = it)
                }
            }

            if (downloadState != null) {
                when (downloadState.phase) {
                    is DownloadPhase.Idle, is DownloadPhase.Failed -> {
                        onStartDownload?.let {
                            SheetActionRow(
                                if (downloadState.phase is DownloadPhase.Failed) "Retry download" else "Download for offline",
                                TvGlyph.DOWNLOAD,
                                onClick = it
                            )
                        }
                    }
                    is DownloadPhase.Preparing, is DownloadPhase.Downloading -> {
                        onCancelDownload?.let {
                            SheetActionRow("Cancel download", TvGlyph.CLOSE, onClick = it)
                        }
                    }
                    is DownloadPhase.Completed -> {
                        onDeleteDownload?.let {
                            SheetActionRow("Delete download", TvGlyph.TRASH, destructive = true, onClick = it)
                        }
                    }
                }
            }

            if (onToggleFavorite != null || onToggleWatched != null || (inContinueWatching && onRemoveContinue != null)) {
                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 2.dp))
            }

            onToggleFavorite?.let {
                SheetActionRow(
                    if (isFavorite) "Remove from favorites" else "Add to favorites",
                    if (isFavorite) TvGlyph.STAR_FILLED else TvGlyph.STAR,
                    onClick = it
                )
            }
            onToggleWatched?.let {
                val watched = resume?.isWatched == true
                SheetActionRow(
                    if (watched) "Mark as unwatched" else "Mark as watched",
                    if (watched) TvGlyph.EYE_OFF else TvGlyph.CHECK,
                    onClick = it
                )
            }
            if (inContinueWatching && onRemoveContinue != null) {
                SheetActionRow("Remove from Continue Watching", TvGlyph.TRASH, destructive = true, onClick = onRemoveContinue)
            }
        }
    }
}

@Composable
private fun SheetActionRow(
    label: String,
    icon: TvGlyph,
    primary: Boolean = false,
    destructive: Boolean = false,
    onClick: () -> Unit
) {
    val bg = if (primary) Porcelain else Slate
    val tint = when {
        primary -> Ink
        destructive -> Color(0xFFFF7888)
        else -> Porcelain
    }
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = bg,
        border = if (primary) null else BorderStroke(1.dp, Color.White.copy(alpha = 0.07f))
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Glyph(icon, tint, Modifier.size(18.dp))
            Text(label, color = tint, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
