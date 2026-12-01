package tv.afterglow

import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.CachePolicy
import coil.request.ImageRequest
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal val Ink = Color(0xFF000000)
internal val Slate = Color(0xFF1A1C20)
internal val Fog = Color(0xFFA8B0BC)
internal val Porcelain = Color(0xFFF6F7FA)
internal val Glacier = Color(0xFFB9EBFF)
internal val Rail = 44.dp

private val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold)
)

private val InterTypography = Typography().run {
    copy(
        displayLarge = displayLarge.copy(fontFamily = Inter),
        displayMedium = displayMedium.copy(fontFamily = Inter),
        displaySmall = displaySmall.copy(fontFamily = Inter),
        headlineLarge = headlineLarge.copy(fontFamily = Inter),
        headlineMedium = headlineMedium.copy(fontFamily = Inter),
        headlineSmall = headlineSmall.copy(fontFamily = Inter),
        titleLarge = titleLarge.copy(fontFamily = Inter),
        titleMedium = titleMedium.copy(fontFamily = Inter),
        titleSmall = titleSmall.copy(fontFamily = Inter),
        bodyLarge = bodyLarge.copy(fontFamily = Inter),
        bodyMedium = bodyMedium.copy(fontFamily = Inter),
        bodySmall = bodySmall.copy(fontFamily = Inter),
        labelLarge = labelLarge.copy(fontFamily = Inter),
        labelMedium = labelMedium.copy(fontFamily = Inter),
        labelSmall = labelSmall.copy(fontFamily = Inter),
    )
}

class MainActivity : ComponentActivity() {
    private val model: AfterglowViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val insets = WindowCompat.getInsetsController(window, window.decorView)
        insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insets.hide(WindowInsetsCompat.Type.systemBars())
        lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && model.playback?.source?.url == null) {
                model.exitPlayback()
            }
        })
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                background = Ink, surface = Slate, onSurface = Porcelain, primary = Porcelain,
                onBackground = Porcelain, onPrimary = Ink, onSurfaceVariant = Fog, outline = Fog
            ), typography = InterTypography) {
                ProvideTextStyle(InterTypography.bodyLarge.copy(letterSpacing = 0.sp)) { TvApp(model) }
            }
        }
    }
}

internal class FocusMemory {
    private val focused = mutableMapOf<String, String>()
    fun get(scope: String) = focused[scope]
    fun set(scope: String, id: String) { focused[scope] = id }
}

internal class FocusArea(
    val memory: FocusMemory,
    val scope: String,
    initialTarget: String?,
    val entry: FocusRequester?
) {
    var target by mutableStateOf(initialTarget)
    var settled by mutableStateOf(false)
}
internal val LocalFocusArea = compositionLocalOf<FocusArea?> { null }

@Composable
internal fun FocusScope(
    memory: FocusMemory, scope: String, entry: FocusRequester? = null, content: @Composable () -> Unit
) {
    key(scope) {
        val area = remember(memory, scope, entry) { FocusArea(memory, scope, memory.get(scope), entry) }
        LaunchedEffect(area) {
            if (!area.settled && area.target != null) {
                withFrameNanos { }
                withFrameNanos { }
                if (!area.settled) area.target = null
            }
        }
        CompositionLocalProvider(LocalFocusArea provides area, content = content)
    }
}

@Composable
internal fun RemoteButton(
    id: String, modifier: Modifier = Modifier, preferred: Boolean = false,
    enabled: Boolean = true, filled: Boolean = false, radius: Int = 16,
    focusBorderColor: Color = Color.Transparent,
    onLongClick: (() -> Unit)? = null, onLongClickLabel: String? = null,
    onClick: () -> Unit, content: @Composable (Boolean) -> Unit
) {
    val area = LocalFocusArea.current
    val ownRequester = remember { FocusRequester() }
    val isEntryTarget = area != null && (area.target == id || (area.target == null && preferred))
    val requester = area?.entry?.takeIf { isEntryTarget } ?: ownRequester
    var focused by remember { mutableStateOf(false) }
    var keyPressStartedHere by remember { mutableStateOf(false) }
    val lift by animateFloatAsState(if (focused) 1f else 0f, tween(155), label = "remote focus")
    val shape = remember(radius) { RoundedCornerShape(radius.dp) }
    val shouldAutoFocus = enabled && area != null && !area.settled && isEntryTarget
    LaunchedEffect(area, id, shouldAutoFocus) {
        if (shouldAutoFocus) {
            if (!requester.tryFocus()) {
                withFrameNanos { }
                if (!area.settled) requester.tryFocus()
            }
        }
    }
    Box(
        modifier.zIndex(if (focused) 1f else 0f)
            .focusRequester(requester)
            .onFocusChanged {
                focused = it.isFocused
                if (!focused) keyPressStartedHere = false
                if (focused && area != null) {
                    area.settled = true
                    area.memory.set(area.scope, id)
                }
            }
            .onPreviewKeyEvent { event ->
                val code = event.nativeKeyEvent.keyCode
                val isSelect = code == KeyEvent.KEYCODE_DPAD_CENTER ||
                               code == KeyEvent.KEYCODE_ENTER ||
                               code == KeyEvent.KEYCODE_NUMPAD_ENTER
                if (!isSelect) return@onPreviewKeyEvent false
                when (event.type) {
                    KeyEventType.KeyDown -> {
                        if (event.nativeKeyEvent.repeatCount == 0) {
                            keyPressStartedHere = true
                            false
                        } else if (!keyPressStartedHere) {
                            true
                        } else {
                            false
                        }
                    }
                    KeyEventType.KeyUp -> {
                        if (!keyPressStartedHere) {
                            true
                        } else {
                            keyPressStartedHere = false
                            false
                        }
                    }
                    else -> false
                }
            }
            .graphicsLayer {
                scaleX = 1f + .04f * lift
                scaleY = scaleX
                translationY = -2.dp.toPx() * lift
                shadowElevation = 13.dp.toPx() * lift
                ambientShadowColor = Ink
                spotShadowColor = Ink
                this.shape = shape
                alpha = if (enabled) 1f else .48f
            }
            .clip(shape)
            .background(if (filled) Porcelain else if (focused) Slate else Color.Transparent)
            .then(
                if (focused && focusBorderColor != Color.Transparent) {
                    Modifier.border(2.dp, focusBorderColor, shape)
                } else {
                    Modifier
                }
            )
            .combinedClickable(remember { MutableInteractionSource() }, indication = null, enabled = enabled,
                role = Role.Button, onLongClick = onLongClick, onLongClickLabel = onLongClickLabel, onClick = onClick),
        contentAlignment = Alignment.CenterStart
    ) { content(focused) }
}

@Composable
internal fun Action(
    text: String, icon: TvGlyph, id: String = text, preferred: Boolean = false, enabled: Boolean = true,
    primary: Boolean = false, onClick: () -> Unit
) {
    RemoteButton(id, preferred = preferred, enabled = enabled, filled = primary, radius = 24, onClick = onClick) { focused ->
        val tint = if (primary || focused) Ink else Porcelain
        Row(
            Modifier.background(if (primary || focused) Porcelain else Slate)
                .padding(horizontal = 13.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Glyph(icon, tint, Modifier.size(17.dp))
            Text(text, color = tint, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 18.sp)
        }
    }
}

@Composable
internal fun LoadingIndicator(progress: Float?, modifier: Modifier = Modifier) {
    if (progress == null) {
        CircularProgressIndicator(
            modifier,
            color = Color.White,
            trackColor = Color.White.copy(alpha = 0.20f),
            strokeWidth = 2.5.dp
        )
    } else {
        val fraction = progress.coerceIn(0f, 1f)
        CircularProgressIndicator(
            progress = { fraction },
            modifier = modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) },
            color = Color.White,
            trackColor = Color.White.copy(alpha = 0.20f),
            strokeWidth = 2.5.dp
        )
    }
}

@Composable
internal fun Heading(text: String, modifier: Modifier = Modifier, size: Int = 24) {
    Text(text, modifier.semantics { heading() }, color = Porcelain, fontSize = size.sp,
        lineHeight = (size + 5).sp, fontWeight = FontWeight.SemiBold)
}

@Composable
internal fun Muted(text: String, modifier: Modifier = Modifier, size: Int = 14, maxLines: Int = Int.MAX_VALUE) {
    Text(text, modifier, color = Fog, fontSize = size.sp, lineHeight = (size + 5).sp, maxLines = maxLines,
        overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun Artwork(url: String, allowHttp: Boolean, modifier: Modifier = Modifier,
                     scale: ContentScale = ContentScale.Crop, alignment: Alignment = Alignment.Center,
                     colorFilter: ColorFilter? = null, onLoaded: (() -> Unit)? = null) {
    val context = LocalContext.current
    val safe = remember(url, allowHttp) { url.httpUrl()?.takeIf { allowHttp || it.isHttps } }
    val loader = remember(context, allowHttp) { ArtworkLoaders.get(context, allowHttp) }
    if (safe != null) AsyncImage(
        remember(safe) { ImageRequest.Builder(context).data(safe.toString()).crossfade(true).build() },
        contentDescription = null, imageLoader = loader, contentScale = scale, alignment = alignment,
        modifier = modifier, colorFilter = colorFilter, onSuccess = { onLoaded?.invoke() }
    )
}

private object ArtworkLoaders {
    private val loaders = mutableMapOf<Boolean, ImageLoader>()
    private var sharedDiskCache: DiskCache? = null
    private var sharedMemoryCache: MemoryCache? = null

    private fun diskCache(app: Context): DiskCache = sharedDiskCache ?: DiskCache.Builder()
        .directory(app.cacheDir.resolve("image_cache"))
        .maxSizeBytes(64L * 1024 * 1024)
        .build().also { sharedDiskCache = it }

    private fun memoryCache(app: Context): MemoryCache = sharedMemoryCache ?: MemoryCache.Builder(app)
        .maxSizePercent(0.20)
        .build().also { sharedMemoryCache = it }

    fun get(context: Context, http: Boolean): ImageLoader = synchronized(this) {
        loaders.getOrPut(http) {
            val app = context.applicationContext
            ImageLoader.Builder(app)
                .okHttpClient { Network.client(http) }
                .diskCache { diskCache(app) }
                .memoryCache { memoryCache(app) }
                .crossfade(true)
                .build()
        }
    }
}

private val PrismBackgroundColors = listOf(Ink, Color(0xFF101216), Color(0xFF17202C))

@Composable
internal fun Prism(modifier: Modifier = Modifier, accent: Color = Glacier) {
    val bandPath = remember { Path() }
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRect(Brush.linearGradient(PrismBackgroundColors,
            start = Offset.Zero, end = Offset(w * .92f, h * .76f)))
        for (index in 0..3) {
            val x = w * (.39f + index * .155f)
            val tip = x + w * .32f
            bandPath.rewind()
            bandPath.moveTo(x - w * .11f, h)
            bandPath.lineTo(x + w * .03f, 0f)
            bandPath.lineTo(tip, 0f)
            bandPath.lineTo(tip - w * .22f, h)
            bandPath.close()
            drawPath(bandPath, Brush.linearGradient(
                listOf(accent.copy(alpha = .03f), accent.copy(alpha = .22f - index * .03f), Ink.copy(alpha = .22f)),
                start = Offset(x, h * .89f), end = Offset(tip, h * .19f)
            ))
            drawLine(accent.copy(alpha = .22f), Offset(x - w * .11f, h), Offset(x + w * .03f, 0f), 1.1.dp.toPx())
        }
    }
}

@Composable
private fun TvApp(model: AfterglowViewModel) {
    val memory = remember { FocusMemory() }
    val saved = rememberSaveableStateHolder()
    var enterTabContent by remember { mutableStateOf(false) }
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
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (playback == null || minimized) {
            when {
                !model.ready -> DashSplash()
                model.needsSetup -> FocusScope(memory, "setup") { WelcomeSetup(model) }
                sourceSetup != null -> {
                    BackHandler(onBack = model::closeSourceSetup)
                    FocusScope(memory, "source-setup/$sourceSetup") {
                        SettingsScreen(model, sourceSetup, model::closeSourceSetup)
                    }
                }
                detail != null -> {
                    BackHandler(onBack = model::backFromDetails)
                    val stage = when {
                        !detail.showSources -> "overview"
                        detail.sources.isNotEmpty() -> "sources"
                        detail.findingSources -> "finding"
                        else -> "empty"
                    }
                    val episodeKey = detail.episode?.id.orEmpty().takeIf { detail.showSources }.orEmpty()
                    val scope = "detail/${detail.title.key}/$episodeKey/$stage"
                    saved.SaveableStateProvider(scope) {
                        FocusScope(memory, scope) { DetailScreen(detail, model) }
                    }
                }
                model.classify -> {
                    BackHandler { model.showGroups(false) }
                    FocusScope(memory, "groups") { GroupsScreen(model) }
                }
                catalog != null || resumeCatalog != null || showAllResumes -> {
                    BackHandler { model.openCatalog(null) }
                    val scope = "catalog/${model.catalog}"
                    saved.SaveableStateProvider(scope) {
                        FocusScope(memory, scope) {
                            if (catalog != null) CatalogScreen(catalog, model)
                            else ContinueScreen(model.continueWatching.filter { resumeCatalog == null || it.title.kind == resumeCatalog }, model)
                        }
                    }
                }
                else -> {
                    BackHandler(model.tab != Tab.HOME || minimized) {
                        if (model.tab != Tab.HOME) model.go(Tab.HOME) else model.exitPlayback()
                    }
                    val scope = "tab/${model.tab.name}"
                    val entry = remember(scope) { FocusRequester() }
                    val content = remember(scope) { FocusRequester() }
                    LaunchedEffect(scope, enterTabContent) {
                        if (enterTabContent) {
                            withFrameNanos { }
                            if (!entry.tryFocus()) content.tryFocus()
                            enterTabContent = false
                        }
                    }
                    saved.SaveableStateProvider(scope) {
                        FocusScope(memory, scope, entry) {
                            Box(Modifier.fillMaxSize().background(BrowseBackground)) {
                                Box(Modifier.fillMaxSize().focusRequester(content).focusGroup()) {
                                    when (model.tab) {
                                        Tab.HOME -> BrowseScreen(model, browseShelves, null)
                                        Tab.MOVIES -> BrowseScreen(model, browseShelves, Kind.MOVIE)
                                        Tab.SERIES -> BrowseScreen(model, browseShelves, Kind.SERIES)
                                        Tab.LIVE -> LiveScreen(model)
                                        Tab.SEARCH -> SearchScreen(model)
                                        Tab.SETTINGS -> SettingsScreen(model)
                                    }
                                }
                                CompositionLocalProvider(LocalFocusArea provides null) {
                                    Navigation(model, Modifier.align(Alignment.TopCenter), if (minimized) model::expandPlayer else null) { tab ->
                                        if (model.tab != tab) model.go(tab)
                                        enterTabContent = true
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (playback != null) {
            val miniShape = RoundedCornerShape(12.dp)
            val frame = if (minimized) {
                Modifier.align(Alignment.BottomEnd).padding(end = 24.dp, bottom = 22.dp)
                    .width((maxWidth * .31f).coerceIn(220.dp, 340.dp)).aspectRatio(16f / 9)
                    .clip(miniShape)
                    .border(1.dp, Color.White.copy(alpha = 0.20f), miniShape)
            } else Modifier.fillMaxSize()
            FocusScope(memory, "player/${playback.token}") {
                PlaybackScreen(playback, frame, minimized, model::minimize, model::expandPlayer,
                    model, onExit = model::exitPlayback,
                    onStarted = { model.markChannelWatched(playback) }) { position, duration, ended ->
                    model.record(playback, position, duration, ended)
                }
            }
        }
    }
}

internal fun FocusRequester.tryFocus() = try {
    requestFocus(FocusDirection.Enter)
} catch (_: IllegalStateException) {
    false
}

internal fun Modifier.onRemoteDown(action: () -> Boolean): Modifier = onPreviewKeyEvent { event ->
    event.key == Key.DirectionDown && event.type == KeyEventType.KeyDown && action()
}

private val PrimaryNavTabs = listOf(Tab.HOME, Tab.MOVIES, Tab.SERIES, Tab.LIVE)

@Composable
private fun NavPillButton(
    tab: Tab,
    selected: Boolean,
    requester: FocusRequester,
    modifier: Modifier = Modifier,
    onFocusChanged: (Boolean) -> Unit,
    onActivate: () -> Unit,
    content: @Composable (focused: Boolean) -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    var keyPressStartedHere by remember { mutableStateOf(false) }
    Box(
        modifier
            .focusRequester(requester)
            .onFocusChanged {
                focused = it.isFocused
                if (!focused) keyPressStartedHere = false
                onFocusChanged(focused)
            }
            .onRemoteDown {
                onActivate()
                true
            }
            .onPreviewKeyEvent { event ->
                val code = event.nativeKeyEvent.keyCode
                val isSelect = code == KeyEvent.KEYCODE_DPAD_CENTER ||
                    code == KeyEvent.KEYCODE_ENTER ||
                    code == KeyEvent.KEYCODE_NUMPAD_ENTER
                if (!isSelect) return@onPreviewKeyEvent false
                when (event.type) {
                    KeyEventType.KeyDown -> {
                        if (event.nativeKeyEvent.repeatCount == 0) {
                            keyPressStartedHere = true
                            false
                        } else if (!keyPressStartedHere) {
                            true
                        } else {
                            false
                        }
                    }
                    KeyEventType.KeyUp -> {
                        if (!keyPressStartedHere) {
                            true
                        } else {
                            keyPressStartedHere = false
                            false
                        }
                    }
                    else -> false
                }
            }
            .semantics {
                this.selected = selected
                contentDescription = tab.title
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Tab,
                onClick = onActivate
            ),
        contentAlignment = Alignment.Center
    ) {
        content(focused)
    }
}

private val NavigationBarGradient = Brush.verticalGradient(
    listOf(
        BrowseBackground.copy(alpha = 0.88f),
        BrowseBackground.copy(alpha = 0.44f),
        Color.Transparent
    )
)

@Composable
private fun Navigation(
    model: AfterglowViewModel, modifier: Modifier, expandPlayer: (() -> Unit)?, enter: (Tab) -> Unit
) {
    val tabRequesters = remember { Tab.entries.associateWith { FocusRequester() } }
    var focusedTab by remember { mutableStateOf<Tab?>(null) }
    val scrollState = rememberScrollState()
    val density = LocalDensity.current
    val tabBounds = remember { mutableStateMapOf<Tab, Pair<Float, Float>>() }
    val activePrimaryTab = model.tab.takeIf { it in PrimaryNavTabs }
    val focusedPrimaryTab = focusedTab?.takeIf { it in PrimaryNavTabs }
    val highlightedTab = focusedPrimaryTab ?: activePrimaryTab
    val focusOnRightIcon = focusedTab == Tab.SEARCH || focusedTab == Tab.SETTINGS
    val targetBounds = highlightedTab?.let { tabBounds[it] }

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

    LaunchedEffect(highlightedTab, targetBounds) {
        val (x, width) = targetBounds ?: return@LaunchedEffect
        val viewport = scrollState.viewportSize
        if (viewport > 0 && scrollState.maxValue > 0) {
            val targetScroll = (x + width / 2f - viewport / 2f)
                .roundToInt()
                .coerceIn(0, scrollState.maxValue)
            scrollState.animateScrollTo(targetScroll, tween(220, easing = FastOutSlowInEasing))
        }
    }

    val indicatorAlpha by animateFloatAsState(
        if (highlightedTab != null && indicatorReady) 1f else 0f,
        tween(150),
        label = "nav pill alpha"
    )
    val pillColor by animateColorAsState(
        if (focusOnRightIcon) Color.White.copy(alpha = 0.14f) else Porcelain,
        tween(180),
        label = "nav pill color"
    )

    BoxWithConstraints(
        modifier.fillMaxWidth()
            .background(NavigationBarGradient)
            .padding(horizontal = BrowseRail, vertical = 14.dp)
            .focusGroup()
    ) {
        val showBrand = maxWidth >= 740.dp
        if (showBrand) {
            Box(Modifier.align(Alignment.CenterStart)) { Brand() }
        }
        val pillMaxWidth = if (showBrand) {
            maxWidth - if (expandPlayer != null) 280.dp else 240.dp
        } else {
            maxWidth - if (expandPlayer != null) 116.dp else 0.dp
        }
        Row(
            Modifier
                .align(if (showBrand || expandPlayer == null) Alignment.Center else Alignment.CenterStart)
                .widthIn(max = pillMaxWidth.coerceAtLeast(220.dp))
                .graphicsLayer {
                    shadowElevation = 14.dp.toPx()
                    shape = CircleShape
                    ambientShadowColor = Ink
                    spotShadowColor = Ink
                }
                .clip(CircleShape)
                .background(Color(0xFF14161B).copy(alpha = 0.90f))
                .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                .padding(horizontal = 6.dp, vertical = 5.dp)
                .focusRestorer(tabRequesters.getValue(model.tab))
                .focusGroup(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .weight(1f, fill = false)
                    .horizontalScroll(scrollState)
            ) {
                if (indicatorAlpha > 0f && indicatorWidth.value > 0f) {
                    Box(Modifier.matchParentSize()) {
                        val wDp = with(density) { indicatorWidth.value.toDp() }
                        Box(
                            Modifier
                                .offset { IntOffset(indicatorX.value.roundToInt(), 0) }
                                .width(wDp)
                                .fillMaxHeight()
                                .graphicsLayer { alpha = indicatorAlpha }
                                .background(pillColor, CircleShape)
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    for (tab in PrimaryNavTabs) {
                        val selected = tab == model.tab
                        val activeOnPill = tab == highlightedTab && !focusOnRightIcon
                        val textColor by animateColorAsState(
                            when {
                                activeOnPill -> Ink
                                selected -> Porcelain
                                else -> Color(0xFFC6CCD6)
                            },
                            tween(180),
                            label = "nav tab text"
                        )
                        NavPillButton(
                            tab = tab,
                            selected = selected,
                            requester = tabRequesters.getValue(tab),
                            modifier = Modifier.onGloballyPositioned { coords ->
                                tabBounds[tab] = coords.positionInParent().x to coords.size.width.toFloat()
                            },
                            onFocusChanged = { isFocused ->
                                if (isFocused) focusedTab = tab
                                else if (focusedTab == tab) focusedTab = null
                            },
                            onActivate = { enter(tab) }
                        ) {
                            Text(
                                tab.title,
                                color = textColor,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 17.dp, vertical = 9.dp)
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.width(6.dp))
            Box(Modifier.width(1.dp).height(20.dp).background(Color.White.copy(alpha = 0.14f)))
            Spacer(Modifier.width(6.dp))
            NavPillButton(
                tab = Tab.SEARCH,
                selected = model.tab == Tab.SEARCH,
                requester = tabRequesters.getValue(Tab.SEARCH),
                onFocusChanged = { isFocused ->
                    if (isFocused) focusedTab = Tab.SEARCH
                    else if (focusedTab == Tab.SEARCH) focusedTab = null
                },
                onActivate = { enter(Tab.SEARCH) }
            ) { focused ->
                val active = focused || (model.tab == Tab.SEARCH && focusedTab == null)
                val bg by animateColorAsState(
                    when {
                        active -> Porcelain
                        model.tab == Tab.SEARCH -> Color.White.copy(alpha = 0.16f)
                        else -> Color.Transparent
                    },
                    tween(180),
                    label = "nav search bg"
                )
                Box(
                    Modifier.size(38.dp).clip(CircleShape).background(bg),
                    contentAlignment = Alignment.Center
                ) {
                    Glyph(TvGlyph.SEARCH, if (active) Ink else Porcelain.copy(alpha = 0.88f), Modifier.size(19.dp))
                }
            }
            Spacer(Modifier.width(6.dp))
            NavPillButton(
                tab = Tab.SETTINGS,
                selected = model.tab == Tab.SETTINGS,
                requester = tabRequesters.getValue(Tab.SETTINGS),
                onFocusChanged = { isFocused ->
                    if (isFocused) focusedTab = Tab.SETTINGS
                    else if (focusedTab == Tab.SETTINGS) focusedTab = null
                },
                onActivate = { enter(Tab.SETTINGS) }
            ) { focused ->
                val active = focused || (model.tab == Tab.SETTINGS && focusedTab == null)
                val bg by animateColorAsState(
                    if (active) Porcelain else Color.White.copy(alpha = 0.14f),
                    tween(180),
                    label = "nav settings bg"
                )
                Box(
                    Modifier.size(38.dp).clip(CircleShape).background(bg),
                    contentAlignment = Alignment.Center
                ) {
                    Glyph(TvGlyph.SETTINGS, if (active) Ink else Porcelain, Modifier.size(19.dp))
                }
            }
        }
        if (expandPlayer != null) {
            Row(
                Modifier.align(Alignment.CenterEnd).focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconAction(TvGlyph.EXPAND, "Return to playback", "nav/live-player", onClick = expandPlayer)
                IconAction(TvGlyph.CLOSE, "Close playback", "nav/close-player", onClick = model::exitPlayback)
            }
        }
    }
}

@Composable
internal fun Brand() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Image(painterResource(R.drawable.dash_mark), contentDescription = null, modifier = Modifier.size(29.dp))
        Text("DASH", color = Porcelain, fontSize = 19.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
    }
}

@Composable
internal fun EmptyPanel(title: String, note: String, action: String, click: () -> Unit) {
    Column(Modifier.padding(horizontal = Rail, vertical = 25.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Heading(title)
        Muted(note)
        Action(action, TvGlyph.SETTINGS, preferred = true, primary = true, onClick = click)
    }
}

@Composable
internal fun CatalogScreen(shelf: Shelf, model: AfterglowViewModel) {
    val favorites = remember(model.favorites) { model.favorites.mapTo(hashSetOf(), Title::key) }
    val ranked = shelf.id.startsWith("ranked/")
    BoxWithConstraints(Modifier.fillMaxSize().background(BrowseBackground)) {
        val gap = 20.dp
        val gridWidth = (maxWidth - BrowseRail * 2).coerceAtLeast(1.dp)
        val columns = ((gridWidth + gap) / (148.dp + gap)).toInt().coerceAtLeast(2)
        val cardWidth = (gridWidth - gap * (columns - 1)) / columns
        val rows = remember(shelf.titles, columns) { shelf.titles.withIndex().chunked(columns) }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = BrowseRail, top = 28.dp, end = BrowseRail, bottom = 56.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp)
        ) {
            item("catalog/header") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    IconAction(TvGlyph.BACK, "Back", "catalog/back", preferred = shelf.titles.isEmpty()) {
                        model.openCatalog(null)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Heading(shelf.name, size = 34)
                        Muted("${shelf.titles.size} titles · Hold Select to favorite", size = 13)
                    }
                }
            }
            items(rows, key = { row -> row.first().value.key }) { row ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(gap)
                ) {
                    for ((index, title) in row) {
                        val favorite = FavoriteAction(title.key in favorites) { model.toggleFavorite(title) }
                        PortraitCard(
                            title = title,
                            id = "catalog/${title.key}",
                            width = cardWidth,
                            rank = if (ranked) index + 1 else null,
                            preferred = index == 0,
                            favorite = favorite
                        ) { model.open(title) }
                    }
                    val remainder = columns - row.size
                    if (remainder > 0) {
                        repeat(remainder) {
                            Spacer(Modifier.width(cardWidth))
                        }
                    }
                }
            }
            if (shelf.nextOffset != null) item("catalog/load-more") {
                Action(if (model.busy) "Loading…" else "Load more", TvGlyph.ADD, enabled = !model.busy) {
                    model.nextPage(shelf)
                }
            }
            model.notice?.let { item("catalog/notice") { Muted(it) } }
        }
    }
}

@Composable
internal fun ListItem(
    id: String, title: String, subtitle: String = "", image: String = "", allowHttp: Boolean = false,
    preferred: Boolean = false, icon: TvGlyph = TvGlyph.NEXT, subtitleLines: Int = 1, onClick: () -> Unit
) {
    RemoteButton(id, Modifier.fillMaxWidth(), preferred, onClick = onClick) { focused ->
        val tint = if (focused) Ink else Porcelain
        Row(Modifier.fillMaxWidth().background(if (focused) Porcelain else Slate).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(13.dp)) {
            if (image.isNotBlank()) Artwork(image, allowHttp, Modifier.size(48.dp, 30.dp), ContentScale.Fit)
            Column(Modifier.weight(1f)) {
                Text(title, color = tint, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotBlank()) Text(subtitle, color = if (focused) Ink.copy(alpha = .70f) else Fog,
                    fontSize = 12.sp, lineHeight = 17.sp, maxLines = subtitleLines, overflow = TextOverflow.Ellipsis)
            }
            Glyph(icon, tint, Modifier.size(19.dp))
        }
    }
}
