package tv.afterglow

import android.content.Context
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.ImageRequest

internal val Ink = Color(0xFF000000)
internal val Slate = Color(0xFF1A1C20)
internal val Fog = Color(0xFFA8B0BC)
internal val Porcelain = Color(0xFFF6F7FA)
internal val Glacier = Color(0xFFB9EBFF)
internal val BrowseBackground = Color(0xFF000000)
internal val CardBorder = Color(0xFF747474).copy(alpha = .52f)

internal val CardGradient = Brush.verticalGradient(
    0f to Color.Black.copy(alpha = .32f), .30f to Color.Transparent,
    .58f to Color.Transparent, 1f to Color.Black.copy(alpha = .9f)
)
internal val RankGradient = Brush.verticalGradient(
    listOf(Color.White, Color.White, Color.White.copy(alpha = .42f))
)
internal val BackdropHorizontalGradient = Brush.horizontalGradient(
    0f to Ink, .28f to Ink.copy(alpha = .95f), .46f to Ink.copy(alpha = .62f),
    .68f to Ink.copy(alpha = .14f), 1f to Ink.copy(alpha = .08f)
)
internal val EpisodeCardGradient = Brush.verticalGradient(
    0f to Color.Transparent, .34f to Color.Transparent, 1f to Ink.copy(alpha = .97f)
)
internal val VideoOverlayGradient = Brush.verticalGradient(
    0f to Color.Transparent,
    0.35f to Color.Black.copy(alpha = 0.50f),
    0.72f to Color.Black.copy(alpha = 0.85f),
    1f to Color.Black.copy(alpha = 0.96f)
)
internal val MiniPlayerGradient = Brush.verticalGradient(
    listOf(Color.Transparent, Color.Black.copy(alpha = .88f))
)

internal val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold)
)

internal val InterTypography = Typography().run {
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

@Composable
internal fun DashTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            background = Ink, surface = Slate, onSurface = Porcelain, primary = Porcelain,
            onBackground = Porcelain, onPrimary = Ink, onSurfaceVariant = Fog, outline = Fog
        ),
        typography = InterTypography
    ) {
        ProvideTextStyle(InterTypography.bodyLarge.copy(letterSpacing = 0.sp), content = content)
    }
}

@Composable
internal fun DashSplash() {
    Box(Modifier.fillMaxSize().background(Ink), contentAlignment = Alignment.Center) {
        Image(painterResource(R.drawable.dash_mark), contentDescription = "DASH", modifier = Modifier.size(96.dp))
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
    Text(
        text,
        modifier.semantics { heading() },
        color = Porcelain,
        fontSize = size.sp,
        lineHeight = (size + 5).sp,
        fontWeight = FontWeight.SemiBold
    )
}

@Composable
internal fun Muted(text: String, modifier: Modifier = Modifier, size: Int = 14, maxLines: Int = Int.MAX_VALUE) {
    Text(
        text,
        modifier,
        color = Fog,
        fontSize = size.sp,
        lineHeight = (size + 5).sp,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
internal fun Artwork(
    url: String, allowHttp: Boolean, modifier: Modifier = Modifier,
    scale: ContentScale = ContentScale.Crop, alignment: Alignment = Alignment.Center,
    colorFilter: ColorFilter? = null, onLoaded: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val safe = remember(url, allowHttp) { url.httpUrl()?.takeIf { allowHttp || it.isHttps } }
    val loader = remember(context, allowHttp) { ArtworkLoaders.get(context, allowHttp) }
    if (safe != null) AsyncImage(
        remember(context, safe) { ImageRequest.Builder(context).data(safe.toString()).crossfade(120).build() },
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
        .maxSizeBytes(128L * 1024 * 1024)
        .build().also { sharedDiskCache = it }

    private fun memoryCache(app: Context): MemoryCache = sharedMemoryCache ?: MemoryCache.Builder(app)
        .maxSizePercent(0.25)
        .build().also { sharedMemoryCache = it }

    fun get(context: Context, http: Boolean): ImageLoader = synchronized(this) {
        loaders.getOrPut(http) {
            val app = context.applicationContext
            ImageLoader.Builder(app)
                .okHttpClient { Network.client(http) }
                .diskCache { diskCache(app) }
                .memoryCache { memoryCache(app) }
                .allowRgb565(true)
                .crossfade(120)
                .build()
        }
    }
}

private val PrismBackgroundColors = listOf(Ink, Color(0xFF101216), Color(0xFF17202C))

@Composable
internal fun Prism(modifier: Modifier = Modifier, accent: Color = Glacier) {
    Box(
        modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val bgBrush = Brush.linearGradient(
                PrismBackgroundColors,
                start = Offset.Zero,
                end = Offset(w * .92f, h * .76f)
            )
            val strokePx = 1.1.dp.toPx()
            val lineColor = accent.copy(alpha = .22f)
            val bands = Array(4) { index ->
                val x = w * (.39f + index * .155f)
                val tip = x + w * .32f
                val path = Path().apply {
                    moveTo(x - w * .11f, h)
                    lineTo(x + w * .03f, 0f)
                    lineTo(tip, 0f)
                    lineTo(tip - w * .22f, h)
                    close()
                }
                val brush = Brush.linearGradient(
                    listOf(accent.copy(alpha = .03f), accent.copy(alpha = .22f - index * .03f), Ink.copy(alpha = .22f)),
                    start = Offset(x, h * .89f),
                    end = Offset(tip, h * .19f)
                )
                Triple(path, brush, Offset(x - w * .11f, h) to Offset(x + w * .03f, 0f))
            }
            onDrawBehind {
                drawRect(bgBrush)
                for ((path, brush, line) in bands) {
                    drawPath(path, brush)
                    drawLine(lineColor, line.first, line.second, strokePx)
                }
            }
        }
    )
}

@Composable
internal fun BoxScope.SpotlightBackdrop(title: Title, floor: Color) {
    Prism(Modifier.matchParentSize())
    val target = Triple(title.backdrop.ifBlank { title.poster }, title.backdrop.isNotBlank(), title.allowHttp)
    Crossfade(
        targetState = target,
        animationSpec = tween(350),
        modifier = Modifier.matchParentSize(),
        label = "spotlightBackdrop"
    ) { (artworkUrl, hasBackdrop, allowHttp) ->
        Box(Modifier.fillMaxSize()) {
            if (artworkUrl.isNotBlank()) {
                Artwork(
                    artworkUrl, allowHttp,
                    Modifier.align(Alignment.CenterEnd).fillMaxWidth(if (hasBackdrop) 1f else .64f).fillMaxHeight(),
                    alignment = Alignment.CenterEnd
                )
            }
        }
    }
    Box(Modifier.matchParentSize().background(BackdropHorizontalGradient))
    val floorGradient = remember(floor) {
        Brush.verticalGradient(
            0f to Ink.copy(alpha = .58f), .27f to Color.Transparent, .58f to Color.Transparent,
            .87f to floor.copy(alpha = .62f), 1f to floor
        )
    }
    Box(Modifier.matchParentSize().background(floorGradient))
}

@Composable
internal fun SpotlightMetadata(title: Title) {
    val format = if (title.kind == Kind.SERIES) "TV Show" else "Movie"
    Muted(
        listOf(format, title.genre, title.year, title.runtime).filter(String::isNotBlank).joinToString("  ·  "),
        size = 14, maxLines = 1
    )
}
