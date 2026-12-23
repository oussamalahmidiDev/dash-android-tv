package tv.afterglow

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun FeaturedCarousel(model: AfterglowViewModel, titles: List<Title>, height: Dp) {
    val pagerState = rememberPagerState(pageCount = { titles.size })
    BoxWithConstraints(Modifier.fillMaxWidth().height(height)) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize()
        ) { page ->
            val initial = titles[page]
            var title by remember(initial) { mutableStateOf(initial) }
            LaunchedEffect(initial) {
                if (!initial.iptv && initial.logo.isBlank()) {
                    title = model.featuredDetails(initial)
                }
            }
            val favorite = model.favorites.any { it.key == title.key }
            Box(Modifier.fillMaxSize()) {
                PhoneSpotlightBackdrop(title, BrowseBackground)
                Column(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(start = PhoneMargin, end = PhoneMargin, bottom = 34.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SpotlightTitle(title, compact = true)
                    SpotlightMetadata(title)
                    if (title.description.isNotBlank()) {
                        Muted(title.description, size = 14, maxLines = 2)
                    }
                    Row(
                        Modifier.padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        PhoneAction("View details", TvGlyph.NEXT, primary = true) { model.open(title) }
                        if (title.kind == Kind.MOVIE) {
                            val isOffline = model.isDownloaded(title, null)
                            PhoneAction(if (isOffline) "Play offline" else "Watch", TvGlyph.PLAY) {
                                model.playOrPickSources(title, null)
                            }
                        }
                        PhoneIconAction(
                            icon = if (favorite) TvGlyph.CHECK else TvGlyph.ADD,
                            label = if (favorite) "Remove from favorites" else "Add to favorites"
                        ) { model.toggleFavorite(title) }
                    }
                }
            }
        }
        if (titles.size > 1) {
            Row(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp)
                    .semantics { contentDescription = "Featured title ${pagerState.currentPage + 1} of ${titles.size}" },
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                titles.indices.forEach { page ->
                    Box(
                        Modifier
                            .width(if (page == pagerState.currentPage) 18.dp else 6.dp)
                            .height(6.dp)
                            .background(if (page == pagerState.currentPage) Porcelain else Fog.copy(alpha = .55f), CircleShape)
                    )
                }
            }
        }
    }
}

@Composable
internal fun BoxScope.PhoneSpotlightBackdrop(title: Title, floor: Color) {
    Prism(Modifier.matchParentSize())
    val image = title.backdrop.ifBlank { title.poster }
    Artwork(
        image,
        title.allowHttp,
        Modifier.matchParentSize(),
        scale = ContentScale.Crop,
        alignment = Alignment.TopCenter
    )
    val verticalMask = remember(floor) {
        Brush.verticalGradient(
            0f to Ink.copy(alpha = .55f),
            .25f to Ink.copy(alpha = .18f),
            .55f to floor.copy(alpha = .55f),
            .85f to floor.copy(alpha = .92f),
            1f to floor
        )
    }
    Box(Modifier.matchParentSize().background(verticalMask))
}

@Composable
internal fun SpotlightTitle(title: Title, compact: Boolean = false) {
    var logoReady by remember(title.logo) { mutableStateOf(false) }
    Box(
        Modifier.fillMaxWidth().height(if (compact) 64.dp else 80.dp),
        contentAlignment = Alignment.BottomStart
    ) {
        if (title.logo.isNotBlank()) {
            Artwork(
                title.logo,
                title.allowHttp,
                Modifier
                    .fillMaxHeight()
                    .widthIn(max = 260.dp)
                    .fillMaxWidth(.82f)
                    .semantics { if (logoReady) { heading(); contentDescription = title.name } },
                ContentScale.Fit,
                Alignment.BottomStart,
                colorFilter = null,
                onLoaded = { logoReady = true }
            )
        }
        if (!logoReady) {
            Text(
                title.name,
                Modifier.semantics { heading() },
                color = Porcelain,
                fontSize = if (compact) 30.sp else 36.sp,
                lineHeight = if (compact) 33.sp else 40.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
