package tv.afterglow

import android.media.AudioManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal val PhoneMargin = 16.dp
internal val LocalBottomChromePadding = compositionLocalOf { 96.dp }

class MainActivity : ComponentActivity() {
    private val model: AfterglowViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && model.playback?.source?.url == null) {
                model.exitPlayback()
            }
        })
        setContent {
            DashTheme { PhoneApp(model) }
        }
    }
}

@Composable
private fun PhoneApp(model: AfterglowViewModel) {
    val saved = rememberSaveableStateHolder()
    val playback = model.playback
    val detail = model.details
    val sourceSetup = model.sourceSetup
    val minimized = playback != null && model.playerMinimized
    val disabledAddonKeys = remember(model.addons) {
        model.addons.filterNot(Addon::enabled).mapTo(hashSetOf(), Addon::key)
    }
    val browseShelves = remember(model.shelves, model.local, disabledAddonKeys) {
        browseShelves(model.shelves, model.local.titles, disabledAddonKeys)
    }
    val catalog = browseShelves.firstOrNull { it.id == model.catalog }
    val resumeCatalog = Kind.entries.firstOrNull { continueCatalog(it) == model.catalog }
    val showAllResumes = model.catalog == continueCatalog(null)
    val onMainTabScreen = model.ready && !model.needsSetup && sourceSetup == null &&
        detail == null && !model.classify && !model.showDownloads && catalog == null && resumeCatalog == null && !showAllResumes

    val bottomClearance = when {
        onMainTabScreen && minimized -> 164.dp
        onMainTabScreen -> 92.dp
        minimized -> 92.dp
        else -> 28.dp
    }

    Box(Modifier.fillMaxSize().background(BrowseBackground)) {
        if (playback == null || minimized) {
            CompositionLocalProvider(LocalBottomChromePadding provides bottomClearance) {
                when {
                    !model.ready -> DashSplash()
                    model.needsSetup -> WelcomeSetup(model)
                    sourceSetup != null -> {
                        BackHandler(onBack = model::closeSourceSetup)
                        SettingsScreen(model, sourceSetup, model::closeSourceSetup)
                    }
                    detail != null -> {
                        BackHandler(onBack = model::backFromDetails)
                        saved.SaveableStateProvider("detail/${detail.title.key}/${detail.episode?.id.orEmpty()}/${detail.showSources}") {
                            DetailScreen(detail, model)
                        }
                    }
                    model.classify -> {
                        BackHandler { model.showGroups(false) }
                        GroupsScreen(model)
                    }
                    model.showDownloads -> {
                        BackHandler { model.openDownloads(false) }
                        DownloadsScreen(model)
                    }
                    catalog != null || resumeCatalog != null || showAllResumes -> {
                        BackHandler { model.openCatalog(null) }
                        saved.SaveableStateProvider("catalog/${model.catalog}") {
                            if (catalog != null) CatalogScreen(catalog, model)
                            else ContinueScreen(
                                model.continueWatching.filter { resumeCatalog == null || it.title.kind == resumeCatalog },
                                model
                            )
                        }
                    }
                    else -> {
                        BackHandler(model.tab != Tab.HOME || minimized) {
                            if (model.tab != Tab.HOME) model.go(Tab.HOME) else model.exitPlayback()
                        }
                        val scope = "tab/${model.tab.name}"
                        Box(Modifier.fillMaxSize()) {
                            saved.SaveableStateProvider(scope) {
                                when (model.tab) {
                                    Tab.HOME -> BrowseScreen(model, browseShelves, null)
                                    Tab.MOVIES -> BrowseScreen(model, browseShelves, Kind.MOVIE)
                                    Tab.SERIES -> BrowseScreen(model, browseShelves, Kind.SERIES)
                                    Tab.LIVE -> LiveScreen(model)
                                    Tab.SEARCH -> SearchScreen(model)
                                    Tab.SETTINGS -> SettingsScreen(model)
                                }
                            }
                            PhoneTopBar(
                                model = model,
                                modifier = Modifier.align(Alignment.TopCenter)
                            )
                        }
                    }
                }
            }
        }

        val completedOfflineCount = model.downloads.completedList.size
        AnimatedVisibility(
            visible = model.isOffline && model.ready && (playback == null || minimized),
            enter = fadeIn(tween(180)) + slideInVertically(tween(180)) { -it / 2 },
            exit = fadeOut(tween(150)) + slideOutVertically(tween(150)) { -it / 2 },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = if (onMainTabScreen) 64.dp else 12.dp, start = PhoneMargin, end = PhoneMargin)
        ) {
            PhoneOfflineBanner(
                offlineCount = completedOfflineCount,
                showDownloadsAction = completedOfflineCount > 0 && !model.showDownloads,
                onOpenDownloads = { model.openDownloads(true) }
            )
        }

        if (playback != null) {
            val frameModifier = if (minimized) {
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = PhoneMargin)
                    .padding(bottom = if (onMainTabScreen) 80.dp else 12.dp)
                    .fillMaxWidth()
                    .height(68.dp)
            } else {
                Modifier.fillMaxSize()
            }
            PlaybackScreen(
                request = playback,
                modifier = frameModifier,
                minimized = minimized,
                minimize = model::minimize,
                expand = model::expandPlayer,
                model = model,
                onExit = model::exitPlayback,
                onStarted = { model.markChannelWatched(playback) }
            ) { position, duration, ended ->
                model.record(playback, position, duration, ended)
            }
        }

        if (onMainTabScreen && (playback == null || minimized)) {
            PhoneBottomPillNav(
                activeTab = model.tab,
                onSelect = { tab ->
                    if (model.tab != tab) model.go(tab)
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = PhoneMargin, vertical = 12.dp)
            )
        }
    }
}

private val TopBarGradient = Brush.verticalGradient(
    listOf(
        BrowseBackground.copy(alpha = 0.92f),
        BrowseBackground.copy(alpha = 0.56f),
        Color.Transparent
    )
)

@Composable
private fun PhoneTopBar(model: AfterglowViewModel, modifier: Modifier = Modifier) {
    val activeDownloads = model.downloads.activeCount
    val totalDownloads = model.downloads.completedList.size + activeDownloads
    Row(
        modifier
            .fillMaxWidth()
            .background(TopBarGradient)
            .statusBarsPadding()
            .padding(horizontal = PhoneMargin, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Brand()
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                PhoneIconAction(
                    icon = TvGlyph.DOWNLOAD,
                    label = if (totalDownloads > 0) "Downloads ($totalDownloads)" else "Downloads",
                    primary = model.showDownloads,
                    onClick = { model.openDownloads(true) }
                )
                if (totalDownloads > 0) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 2.dp, y = (-2).dp)
                            .background(if (activeDownloads > 0) Glacier else Porcelain, CircleShape)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            if (totalDownloads > 99) "99+" else "$totalDownloads",
                            color = Ink,
                            fontSize = 9.sp,
                            lineHeight = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            PhoneIconAction(
                icon = TvGlyph.SEARCH,
                label = "Search",
                primary = model.tab == Tab.SEARCH,
                onClick = { model.go(Tab.SEARCH) }
            )
            PhoneIconAction(
                icon = TvGlyph.SETTINGS,
                label = "Settings",
                primary = model.tab == Tab.SETTINGS,
                onClick = { model.go(Tab.SETTINGS) }
            )
        }
    }
}

@Composable
private fun PhoneOfflineBanner(
    offlineCount: Int,
    showDownloadsAction: Boolean,
    onOpenDownloads: () -> Unit
) {
    val amber = DownloadAmber
    Surface(
        shape = CircleShape,
        color = Color(0xEC16181D),
        border = BorderStroke(1.dp, amber.copy(alpha = 0.55f)),
        shadowElevation = 8.dp
    ) {
        Row(
            Modifier.padding(start = 13.dp, end = if (showDownloadsAction) 6.dp else 13.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Glyph(TvGlyph.OFFLINE, amber, Modifier.size(15.dp))
            Text(
                "You’re offline",
                color = Porcelain,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
            if (showDownloadsAction) {
                Surface(
                    onClick = onOpenDownloads,
                    shape = CircleShape,
                    color = Porcelain.copy(alpha = 0.14f)
                ) {
                    Text(
                        "Downloads ($offlineCount)",
                        color = Porcelain,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                    )
                }
            }
        }
    }
}

private val PrimaryPhoneTabs = listOf(
    Tab.HOME to ("Home" to TvGlyph.HOME),
    Tab.MOVIES to ("Movies" to TvGlyph.MOVIES),
    Tab.SERIES to ("Series" to TvGlyph.SERIES),
    Tab.LIVE to ("Live" to TvGlyph.LIVE)
)

@Composable
private fun PhoneBottomPillNav(
    activeTab: Tab,
    onSelect: (Tab) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val tabBounds = remember { mutableStateMapOf<Tab, Pair<Float, Float>>() }
    val activePrimary = activeTab.takeIf { tab -> PrimaryPhoneTabs.any { it.first == tab } }
    val targetBounds = activePrimary?.let { tabBounds[it] }
    val indicatorX = remember { Animatable(0f) }
    val indicatorWidth = remember { Animatable(0f) }
    var indicatorReady by remember { mutableStateOf(false) }

    LaunchedEffect(targetBounds) {
        if (targetBounds == null) {
            indicatorReady = false
            return@LaunchedEffect
        }
        val (targetX, targetW) = targetBounds
        if (!indicatorReady) {
            indicatorX.snapTo(targetX)
            indicatorWidth.snapTo(targetW)
            indicatorReady = true
        } else {
            coroutineScope {
                launch { indicatorX.animateTo(targetX, tween(220, easing = FastOutSlowInEasing)) }
                launch { indicatorWidth.animateTo(targetW, tween(220, easing = FastOutSlowInEasing)) }
            }
        }
    }

    Box(
        modifier
            .graphicsLayer {
                shadowElevation = 18.dp.toPx()
                shape = CircleShape
                ambientShadowColor = Ink
                spotShadowColor = Ink
            }
            .clip(CircleShape)
            .background(Color(0xFF14161B).copy(alpha = 0.94f))
            .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
            .padding(horizontal = 6.dp, vertical = 5.dp)
    ) {
        Box(Modifier.fillMaxWidth(0.96f)) {
            if (activePrimary != null && indicatorReady && indicatorWidth.value > 0f) {
                val wDp = with(density) { indicatorWidth.value.toDp() }
                Box(
                    Modifier
                        .matchParentSize()
                ) {
                    Box(
                        Modifier
                            .offset { IntOffset(indicatorX.value.roundToInt(), 0) }
                            .width(wDp)
                            .fillMaxHeight()
                            .background(Porcelain, CircleShape)
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                PrimaryPhoneTabs.forEach { (tab, labelIcon) ->
                    val (label, glyph) = labelIcon
                    val isSelected = activeTab == tab
                    val contentColor by animateColorAsState(
                        if (isSelected) Ink else Color(0xFFC6CCD6),
                        tween(180),
                        label = "phone nav tint"
                    )
                    Row(
                        Modifier
                            .weight(1f)
                            .onGloballyPositioned { coords ->
                                tabBounds[tab] = coords.positionInParent().x to coords.size.width.toFloat()
                            }
                            .clip(CircleShape)
                            .semantics {
                                selected = isSelected
                                contentDescription = tab.title
                            }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Tab,
                                onClick = { onSelect(tab) }
                            )
                            .padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Glyph(glyph, contentColor, Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            label,
                            color = contentColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun PhoneAction(
    text: String,
    icon: TvGlyph,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    onClick: () -> Unit
) {
    val bg = if (primary) Porcelain else Slate
    val tint = if (primary) Ink else Porcelain
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(42.dp).graphicsLayer { alpha = if (enabled) 1f else 0.48f },
        shape = CircleShape,
        color = bg,
        border = if (primary) null else BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
    ) {
        Row(
            Modifier.padding(horizontal = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Glyph(icon, tint, Modifier.size(17.dp))
            Text(text, color = tint, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1)
        }
    }
}

@Composable
internal fun PhoneIconAction(
    icon: TvGlyph,
    label: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    size: Dp = 42.dp,
    containerColor: Color? = null,
    onClick: () -> Unit
) {
    val bg = containerColor ?: if (primary) Porcelain else Slate
    val tint = if (primary) Ink else Porcelain
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .size(size)
            .semantics { contentDescription = label }
            .graphicsLayer { alpha = if (enabled) 1f else 0.48f },
        shape = CircleShape,
        color = bg,
        border = if (primary) null else BorderStroke(1.dp, Color.White.copy(alpha = 0.12f))
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Glyph(icon, tint, Modifier.size(if (size >= 48.dp) 24.dp else 20.dp))
        }
    }
}

@Composable
internal fun EmptyPanel(title: String, note: String, action: String, click: () -> Unit) {
    Column(
        Modifier.padding(horizontal = PhoneMargin, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Heading(title, size = 22)
        Muted(note)
        Spacer(Modifier.height(2.dp))
        PhoneAction(action, TvGlyph.SETTINGS, primary = true, onClick = click)
    }
}

@Composable
internal fun CatalogScreen(shelf: Shelf, model: AfterglowViewModel) {
    val favorites = remember(model.favorites) { model.favorites.mapTo(hashSetOf(), Title::key) }
    val ranked = shelf.id.startsWith("ranked/")
    val bottomPadding = LocalBottomChromePadding.current
    var menuTarget by remember { mutableStateOf<Title?>(null) }
    BoxWithConstraints(Modifier.fillMaxSize().background(BrowseBackground)) {
        val gap = 12.dp
        val gridWidth = (maxWidth - PhoneMargin * 2).coerceAtLeast(1.dp)
        val columns = ((gridWidth + gap) / (104.dp + gap)).toInt().coerceAtLeast(3)
        val cardWidth = (gridWidth - gap * (columns - 1)) / columns
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = PhoneMargin, end = PhoneMargin, top = 16.dp, bottom = bottomPadding),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item(span = { GridItemSpan(columns) }, key = "catalog/header") {
                Row(
                    Modifier.statusBarsPadding().padding(bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    PhoneIconAction(TvGlyph.BACK, "Back") { model.openCatalog(null) }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Heading(shelf.name, size = 24)
                        Muted("${shelf.titles.size} titles · Long-press for options", size = 12)
                    }
                }
            }
            itemsIndexed(shelf.titles, key = { _, title -> title.key }) { index, title ->
                val favorite = FavoriteAction(title.key in favorites) { model.toggleFavorite(title) }
                val latest = model.latestTitleProgress(title)
                val dlState = if (title.kind == Kind.MOVIE) model.downloads.state(title, null) else null
                PortraitCard(
                    title = title,
                    width = cardWidth,
                    rank = if (ranked) index + 1 else null,
                    favorite = favorite,
                    watched = latest?.isWatched == true,
                    downloadState = dlState,
                    onLongClick = { menuTarget = title },
                    onLongClickLabel = "Options"
                ) { model.open(title) }
            }
            if (shelf.nextOffset != null) {
                item(span = { GridItemSpan(columns) }, key = "catalog/load-more") {
                    Box(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                        PhoneAction(
                            if (model.busy) "Loading…" else "Load more",
                            TvGlyph.ADD,
                            enabled = !model.busy
                        ) { model.nextPage(shelf) }
                    }
                }
            }
            model.notice?.let { notice ->
                item(span = { GridItemSpan(columns) }, key = "catalog/notice") {
                    Muted(notice)
                }
            }
        }
        menuTarget?.let { target ->
            val resolvedResume = model.latestTitleProgress(target)
            val isFav = target.key in favorites
            val dlState = if (target.kind == Kind.MOVIE) model.downloads.state(target, null) else null
            PhoneCardActionSheet(
                title = target,
                episode = resolvedResume?.episode,
                resume = resolvedResume,
                downloadState = dlState,
                isFavorite = isFav,
                inContinueWatching = model.continueWatching.any { it.title.key == target.key },
                onPlay = {
                    menuTarget = null
                    if (resolvedResume != null && resolvedResume.canResume) {
                        model.openContinueWatching(resolvedResume)
                    } else if (target.kind == Kind.MOVIE) {
                        model.playOrPickSources(target, null)
                    } else {
                        model.open(target)
                    }
                },
                onPlayFromBeginning = if (resolvedResume != null && resolvedResume.canResume && target.kind != Kind.LIVE) ({
                    menuTarget = null
                    model.resumePlayback(target, resolvedResume, fromBeginning = true)
                }) else null,
                onChooseSource = if (target.kind == Kind.MOVIE) ({
                    menuTarget = null
                    model.openSourcePickerFor(target, null)
                }) else null,
                onStartDownload = if (target.kind == Kind.MOVIE) ({
                    menuTarget = null
                    model.downloadOrPickSource(target, null)
                }) else null,
                onCancelDownload = if (target.kind == Kind.MOVIE) ({
                    menuTarget = null
                    model.downloads.cancelDownload(target, null)
                }) else null,
                onDeleteDownload = if (target.kind == Kind.MOVIE) ({
                    menuTarget = null
                    model.downloads.deleteCompleted(target, null)
                }) else null,
                onToggleFavorite = {
                    menuTarget = null
                    model.toggleFavorite(target)
                },
                onToggleWatched = if (target.kind == Kind.MOVIE) ({
                    menuTarget = null
                    if (resolvedResume?.isWatched == true) model.markUnwatched(target, null)
                    else model.markWatched(target, null)
                }) else null,
                onRemoveContinue = {
                    menuTarget = null
                    model.removeFromContinueWatching(target)
                },
                onDismiss = { menuTarget = null }
            )
        }
    }
}

@Composable
internal fun PhoneListItem(
    title: String,
    subtitle: String = "",
    image: String = "",
    allowHttp: Boolean = false,
    icon: TvGlyph = TvGlyph.NEXT,
    subtitleLines: Int = 1,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = Slate,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
    ) {
        Row(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (image.isNotBlank()) Artwork(image, allowHttp, Modifier.size(48.dp, 30.dp), ContentScale.Fit)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, color = Porcelain, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotBlank()) {
                    Text(
                        subtitle, color = Fog, fontSize = 12.sp, lineHeight = 16.sp,
                        maxLines = subtitleLines, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Glyph(icon, Porcelain, Modifier.size(19.dp))
        }
    }
}
