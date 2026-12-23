package tv.afterglow

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun BrowseScreen(model: AfterglowViewModel, shelves: List<Shelf>, kind: Kind?) {
    val available = remember(shelves, kind) { shelves.filter { kind == null || it.kind == kind } }
    val categories = remember(available, kind) {
        if (kind == null) emptyList() else extractBrowseCategories(available)
    }
    var selectedCategory by rememberSaveable(kind) { mutableStateOf("All") }
    val activeCategory = if (selectedCategory == "All" || selectedCategory in categories) selectedCategory else "All"
    val categoryTitles = remember(available, activeCategory) {
        if (activeCategory == "All") emptyList() else filterTitlesByCategory(available, activeCategory)
    }
    val visibleShelves = remember(available, activeCategory) {
        if (activeCategory == "All") available
        else available.mapNotNull { shelf ->
            val filtered = shelf.titles.filter { title ->
                title.allGenres.any { it.equals(activeCategory, ignoreCase = true) }
            }
            if (filtered.isEmpty()) null else shelf.copy(titles = filtered)
        }
    }
    val featured = remember(available, kind) { featuredTitles(available, kind) }
    val progress = remember(model.continueWatching, kind) {
        model.continueWatching.filter { kind == null || it.title.kind == kind }
    }
    val favorites = remember(model.favorites, kind) {
        model.favorites.filter { it.kind in VideoKinds && (kind == null || kind == it.kind) }
    }
    val favoriteChannels = remember(kind, model.favorites, model.local) {
        if (kind != null) emptyList()
        else {
            val keys = model.favorites.asSequence().filter { it.kind == Kind.LIVE }.map(Title::key).toSet()
            model.local.liveTitles.filter { it.key in keys }
        }
    }
    var removal by remember { mutableStateOf<String?>(null) }
    var menuTarget by remember { mutableStateOf<Pair<Title, Resume?>?>(null) }
    val favoriteKeys = remember(model.favorites) { model.favorites.mapTo(hashSetOf(), Title::key) }
    val bottomPadding = LocalBottomChromePadding.current

    BoxWithConstraints(Modifier.fillMaxSize().background(BrowseBackground)) {
        val portraitWidth = (maxWidth * .31f).coerceIn(112.dp, 150.dp)
        val landscapeWidth = (maxWidth * .56f).coerceIn(196.dp, 256.dp)
        val gap = 12.dp
        val stageHeight = if (maxWidth > maxHeight) {
            (maxHeight * .74f).coerceAtLeast(310.dp)
        } else {
            (maxHeight * .54f).coerceIn(370.dp, 470.dp)
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = if (featured.isEmpty()) 88.dp else 0.dp,
                bottom = bottomPadding
            )
        ) {
            if (featured.isNotEmpty()) item("featured") {
                FeaturedCarousel(model, featured, stageHeight)
                Spacer(Modifier.height(14.dp))
            }
            if (progress.isNotEmpty()) item("continue") {
                BrowseShelf("Continue Watching", onOpen = { model.openCatalog(continueCatalog(kind)) }) {
                    ShelfStrip(gap) {
                        itemsIndexed(progress.take(30), key = { _, resume -> resume.title.key }) { _, resume ->
                            val titleKey = resume.title.key
                            val isOffline = model.isDownloaded(resume.title, resume.episode)
                            ContinueCard(
                                resume = resume,
                                width = landscapeWidth,
                                isOffline = isOffline,
                                confirming = removal == titleKey,
                                onRequestRemove = { removal = titleKey },
                                onLongPress = { menuTarget = resume.title to resume },
                                onCancel = { removal = null },
                                onRemove = {
                                    removal = null
                                    model.removeFromContinueWatching(resume.title)
                                },
                                open = { model.openContinueWatching(resume) }
                            )
                        }
                        if (progress.size > 6) {
                            item("continue/see-all") {
                                SeeAllCard(landscapeWidth, landscapeWidth * .62f) {
                                    model.openCatalog(continueCatalog(kind))
                                }
                            }
                        }
                    }
                }
            }
            if (favorites.isNotEmpty()) item("favorites") {
                BrowseShelf("Favorites") {
                    ShelfStrip(gap) {
                        itemsIndexed(favorites, key = { _, title -> title.key }) { _, title ->
                            val latest = model.latestTitleProgress(title)
                            val dlState = if (title.kind == Kind.MOVIE) model.downloads.state(title, null) else null
                            PortraitCard(
                                title = title,
                                width = portraitWidth,
                                rank = null,
                                favorite = FavoriteAction(true) { model.toggleFavorite(title) },
                                watched = latest?.isWatched == true,
                                downloadState = dlState,
                                onLongClick = {
                                    menuTarget = title to model.continueWatching.firstOrNull { it.title.key == title.key }
                                },
                                onLongClickLabel = "Options"
                            ) { model.open(title) }
                        }
                    }
                }
            }
            if (favoriteChannels.isNotEmpty()) item("favorite-channels") {
                BrowseShelf("Favorite Channels", icon = TvGlyph.STAR) {
                    ShelfStrip(gap) {
                        itemsIndexed(favoriteChannels, key = { _, channel -> channel.key }) { _, channel ->
                            val favorite = FavoriteAction(true) { model.toggleFavorite(channel) }
                            ChannelCard(
                                channel = channel,
                                width = (landscapeWidth * .82f).coerceAtLeast(164.dp),
                                favorite = favorite
                            ) { model.open(channel) }
                        }
                    }
                }
            }
            if (kind != null && categories.isNotEmpty()) item("categories") {
                val allCategories = listOf("All") + categories
                BrowseShelf("Categories") {
                    LazyRow(
                        contentPadding = PaddingValues(start = PhoneMargin, end = PhoneMargin, top = 2.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(allCategories, key = { _, cat -> cat }) { _, category ->
                            val selected = activeCategory == category
                            Surface(
                                onClick = { selectedCategory = category },
                                shape = RoundedCornerShape(20.dp),
                                color = if (selected) Porcelain else Slate,
                                border = if (selected) null else BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
                            ) {
                                Text(
                                    category,
                                    color = if (selected) Ink else Porcelain,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 15.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }
            }
            if (activeCategory != "All" && categoryTitles.isNotEmpty()) item("category-results") {
                val label = "$activeCategory ${if (kind == Kind.SERIES) "TV Shows" else "Movies"}"
                BrowseShelf(label) {
                    ShelfStrip(gap) {
                        itemsIndexed(categoryTitles.take(30), key = { _, title -> title.key }) { _, title ->
                            val latest = model.latestTitleProgress(title)
                            val dlState = if (title.kind == Kind.MOVIE) model.downloads.state(title, null) else null
                            PortraitCard(
                                title = title,
                                width = portraitWidth,
                                rank = null,
                                favorite = if (title.key in favoriteKeys) FavoriteAction(true) { model.toggleFavorite(title) } else null,
                                watched = latest?.isWatched == true,
                                downloadState = dlState,
                                onLongClick = {
                                    menuTarget = title to model.continueWatching.firstOrNull { it.title.key == title.key }
                                },
                                onLongClickLabel = "Options"
                            ) { model.open(title) }
                        }
                    }
                }
            }
            itemsIndexed(visibleShelves, key = { _, shelf -> shelf.id }) { _, shelf ->
                val ranked = shelf.id.startsWith("ranked/")
                BrowseShelf(shelf.name, onOpen = { model.openCatalog(shelf.id) }) {
                    ShelfStrip(gap) {
                        itemsIndexed(shelf.titles.take(24), key = { _, title -> title.key }) { index, title ->
                            val latest = model.latestTitleProgress(title)
                            val dlState = if (title.kind == Kind.MOVIE) model.downloads.state(title, null) else null
                            PortraitCard(
                                title = title,
                                width = portraitWidth,
                                rank = if (ranked) index + 1 else null,
                                favorite = if (title.key in favoriteKeys) FavoriteAction(true) { model.toggleFavorite(title) } else null,
                                watched = latest?.isWatched == true,
                                downloadState = dlState,
                                onLongClick = {
                                    menuTarget = title to model.continueWatching.firstOrNull { it.title.key == title.key }
                                },
                                onLongClickLabel = "Options"
                            ) { model.open(title) }
                        }
                        if (!ranked && activeCategory == "All" && (shelf.titles.size > 12 || shelf.nextOffset != null)) {
                            item("${shelf.id}/see-all") {
                                SeeAllCard(portraitWidth, portraitWidth * 1.5f) {
                                    model.openCatalog(shelf.id)
                                }
                            }
                        }
                    }
                }
            }
            if (progress.isEmpty() && favoriteChannels.isEmpty() && available.isEmpty() && favorites.isEmpty()) {
                item("empty") {
                    EmptyPanel(
                        kind?.label ?: "Your library",
                        when {
                            model.loadingCinemeta -> "Loading Cinemeta catalogs…"
                            model.addons.any { it.url == CINEMETA_MANIFEST } -> "Refresh your catalogs in Settings to load titles."
                            else -> "Add an add-on or an IPTV playlist to start watching."
                        },
                        if (kind == null && model.addons.isEmpty()) "Add a source" else "Open Settings"
                    ) { model.go(Tab.SETTINGS) }
                }
            }
        }
        menuTarget?.let { (targetTitle, targetResume) ->
            val resolvedResume = targetResume ?: model.latestTitleProgress(targetTitle)
            val isFav = targetTitle.key in favoriteKeys
            val inContinue = progress.any { it.title.key == targetTitle.key }
            val dlEpisode = if (targetTitle.kind == Kind.MOVIE) null else resolvedResume?.episode
            val canDownload = targetTitle.kind == Kind.MOVIE || dlEpisode != null
            val dlState = if (canDownload) model.downloads.state(targetTitle, dlEpisode) else null
            PhoneCardActionSheet(
                title = targetTitle,
                episode = resolvedResume?.episode,
                resume = resolvedResume,
                downloadState = dlState,
                isFavorite = isFav,
                inContinueWatching = inContinue,
                onPlay = {
                    menuTarget = null
                    if (resolvedResume != null && resolvedResume.canResume) {
                        model.openContinueWatching(resolvedResume)
                    } else if (targetTitle.kind == Kind.MOVIE) {
                        model.playOrPickSources(targetTitle, null)
                    } else {
                        model.open(targetTitle)
                    }
                },
                onPlayFromBeginning = if (resolvedResume != null && resolvedResume.canResume && targetTitle.kind != Kind.LIVE) ({
                    menuTarget = null
                    model.resumePlayback(targetTitle, resolvedResume, fromBeginning = true)
                }) else null,
                onChooseSource = if (targetTitle.kind != Kind.LIVE && (targetTitle.kind == Kind.MOVIE || resolvedResume?.episode != null)) ({
                    menuTarget = null
                    model.openSourcePickerFor(targetTitle, resolvedResume?.episode)
                }) else null,
                onStartDownload = if (canDownload) ({
                    menuTarget = null
                    model.downloadOrPickSource(targetTitle, dlEpisode)
                }) else null,
                onCancelDownload = if (canDownload) ({
                    menuTarget = null
                    model.downloads.cancelDownload(targetTitle, dlEpisode)
                }) else null,
                onDeleteDownload = if (canDownload) ({
                    menuTarget = null
                    model.downloads.deleteCompleted(targetTitle, dlEpisode)
                }) else null,
                onToggleFavorite = {
                    menuTarget = null
                    model.toggleFavorite(targetTitle)
                },
                onToggleWatched = if (targetTitle.kind != Kind.LIVE && (targetTitle.kind == Kind.MOVIE || resolvedResume?.episode != null)) ({
                    menuTarget = null
                    if (resolvedResume?.isWatched == true) model.markUnwatched(targetTitle, resolvedResume.episode)
                    else model.markWatched(targetTitle, resolvedResume?.episode)
                }) else null,
                onRemoveContinue = if (inContinue) ({
                    menuTarget = null
                    model.removeFromContinueWatching(targetTitle)
                }) else null,
                onDismiss = { menuTarget = null }
            )
        }
    }
}

@Composable
internal fun BrowseShelf(
    name: String,
    onOpen: (() -> Unit)? = null,
    icon: TvGlyph? = null,
    cards: @Composable () -> Unit
) {
    Column(Modifier.padding(bottom = 24.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .then(
                    if (onOpen != null) {
                        Modifier.clickable(role = Role.Button, onClick = onOpen)
                    } else Modifier
                )
                .padding(horizontal = PhoneMargin, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                icon?.let { Glyph(it, Fog, Modifier.size(18.dp)) }
                Heading(name, size = 18)
            }
            if (onOpen != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text("See all", color = Fog, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    Glyph(TvGlyph.NEXT, Fog, Modifier.size(15.dp))
                }
            }
        }
        cards()
    }
}

@Composable
internal fun ShelfStrip(gap: Dp, modifier: Modifier = Modifier, content: LazyListScope.() -> Unit) {
    LazyRow(
        modifier = modifier,
        contentPadding = PaddingValues(start = PhoneMargin, end = PhoneMargin, top = 4.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(gap),
        content = content
    )
}

@Composable
private fun SeeAllCard(width: Dp, height: Dp, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Surface(
        onClick = onClick,
        modifier = Modifier.size(width, height),
        shape = shape,
        color = Slate,
        border = BorderStroke(1.dp, CardBorder)
    ) {
        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Glyph(TvGlyph.NEXT, Porcelain, Modifier.size(26.dp))
            Spacer(Modifier.height(6.dp))
            Text("See all", color = Porcelain, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
internal fun PortraitCard(
    title: Title,
    width: Dp,
    rank: Int?,
    modifier: Modifier = Modifier,
    favorite: FavoriteAction? = null,
    watched: Boolean = false,
    downloadState: ActiveDownloadState? = null,
    height: Dp = width * 1.5f,
    onLongClick: (() -> Unit)? = favorite?.toggle,
    onLongClickLabel: String? = if (onLongClick != null && favorite == null) "Options" else favorite?.label,
    open: () -> Unit
) {
    ArtworkCard(
        title = title,
        artwork = title.poster.ifBlank { title.backdrop },
        width = width,
        height = height,
        open = open,
        favorite = favorite,
        watched = watched,
        onLongClick = onLongClick,
        onLongClickLabel = onLongClickLabel,
        modifier = modifier
    ) {
        if (rank != null) {
            Text(
                rank.toString(),
                Modifier.align(Alignment.TopStart).padding(start = 9.dp, top = 4.dp),
                style = LocalTextStyle.current.merge(TextStyle(brush = RankGradient)),
                fontSize = 34.sp,
                lineHeight = 40.sp,
                fontWeight = FontWeight.Bold
            )
        } else if (downloadState != null && downloadState.phase !is DownloadPhase.Idle) {
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp)
                    .background(Ink.copy(alpha = 0.72f), CircleShape)
                    .padding(3.dp)
            ) {
                CircularDownloadControl(
                    state = downloadState,
                    diameter = 22.dp,
                    tint = Glacier,
                    onStart = open,
                    onCancel = open,
                    onPlayDownloaded = open
                )
            }
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                title.name,
                color = Porcelain,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                lineHeight = 16.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            val sub = listOf(title.year, title.genre).filter(String::isNotBlank).joinToString(" · ")
            if (sub.isNotBlank()) {
                Text(sub, color = Color(0xFFD0D0D0), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ContinueCard(
    resume: Resume,
    width: Dp,
    isOffline: Boolean = false,
    confirming: Boolean,
    onRequestRemove: () -> Unit,
    onLongPress: () -> Unit = onRequestRemove,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
    open: () -> Unit
) {
    val title = resume.title
    val height = width * .62f
    if (confirming) {
        Column(
            Modifier
                .size(width, height)
                .background(Slate, RoundedCornerShape(14.dp))
                .border(1.dp, CardBorder, RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "Remove from Continue Watching?",
                color = Porcelain,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(onClick = onCancel, shape = RoundedCornerShape(10.dp), color = Porcelain) {
                    Text(
                        "Keep",
                        Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        color = Ink,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Surface(onClick = onRemove, shape = RoundedCornerShape(10.dp), color = Ink) {
                    Text(
                        "Remove",
                        Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        color = Porcelain,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
        return
    }
    val cardArt = resume.episode?.thumbnail?.takeIf(String::isNotBlank)
        ?: title.backdrop.ifBlank { title.poster }
    ArtworkCard(
        title = title,
        artwork = cardArt,
        width = width,
        height = height,
        open = open,
        onLongClick = onLongPress,
        onLongClickLabel = "Options"
    ) {
        if (isOffline) {
            Row(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp)
                    .background(Ink.copy(alpha = 0.72f), CircleShape)
                    .border(1.dp, DownloadGreen.copy(alpha = 0.65f), CircleShape)
                    .padding(horizontal = 7.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Glyph(TvGlyph.CHECK, DownloadGreen, Modifier.size(11.dp))
                Text("Offline", color = Porcelain, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(7.dp)
                .size(28.dp)
                .clip(CircleShape)
                .background(Ink.copy(alpha = 0.65f))
                .semantics { contentDescription = "Remove ${title.name} from Continue Watching" }
                .clickable(onClick = onRequestRemove),
            contentAlignment = Alignment.Center
        ) {
            Glyph(TvGlyph.CLOSE, Porcelain, Modifier.size(14.dp))
        }
        Column(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                title.name,
                color = Porcelain,
                fontSize = 15.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Glyph(if (title.kind == Kind.LIVE) TvGlyph.LIVE else TvGlyph.PLAY, Porcelain, Modifier.size(12.dp))
                Text(
                    resumeCaption(resume),
                    color = Color(0xFFD0D0D0),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            resume.duration?.takeIf { it > 0 && title.kind != Kind.LIVE }?.let { duration ->
                val frac = (resume.position.toDouble() / duration).toFloat().coerceIn(0.03f, 1f)
                Box(Modifier.fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = .26f), RoundedCornerShape(2.dp))) {
                    Box(
                        Modifier
                            .fillMaxWidth(frac)
                            .fillMaxHeight()
                            .background(Porcelain, RoundedCornerShape(2.dp))
                    )
                }
            }
        }
    }
}

@Composable
private fun ArtworkCard(
    title: Title,
    artwork: String,
    width: Dp,
    height: Dp,
    open: () -> Unit,
    modifier: Modifier = Modifier,
    favorite: FavoriteAction? = null,
    watched: Boolean = false,
    onLongClick: (() -> Unit)? = favorite?.toggle,
    onLongClickLabel: String? = favorite?.label,
    content: @Composable BoxScope.() -> Unit
) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier
            .size(width, height)
            .favoriteState(favorite)
            .clip(shape)
            .background(Slate, shape)
            .border(1.dp, CardBorder, shape)
            .combinedClickable(
                role = Role.Button,
                onLongClick = onLongClick,
                onLongClickLabel = onLongClickLabel,
                onClick = open
            )
    ) {
        if (artwork.isBlank()) {
            Prism(Modifier.fillMaxSize(), Fog.copy(alpha = 0.65f))
        } else {
            Artwork(
                artwork,
                title.allowHttp,
                if (title.kind == Kind.LIVE) Modifier.align(Alignment.TopCenter).padding(8.dp).fillMaxSize(.63f)
                else Modifier.fillMaxSize(),
                if (title.kind == Kind.LIVE) ContentScale.Fit else ContentScale.Crop
            )
        }
        Box(Modifier.fillMaxSize().background(CardGradient))
        content()
        if (watched) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(7.dp)
                    .size(24.dp)
                    .background(Ink.copy(alpha = 0.84f), CircleShape)
                    .border(1.dp, Porcelain.copy(alpha = 0.42f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Glyph(TvGlyph.CHECK, Porcelain, Modifier.size(13.dp))
            }
        } else if (favorite?.isFavorite == true) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(7.dp)
                    .size(26.dp)
                    .background(Porcelain, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Glyph(TvGlyph.STAR_FILLED, Ink, Modifier.size(15.dp))
            }
        }
    }
}

@Composable
internal fun ChannelCard(
    channel: Title,
    width: Dp,
    modifier: Modifier = Modifier,
    favorite: FavoriteAction? = null,
    open: () -> Unit
) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier
            .size(width, width * .58f)
            .favoriteState(favorite)
            .clip(shape)
            .background(Slate, shape)
            .border(1.dp, Color.White.copy(alpha = 0.08f), shape)
            .combinedClickable(
                role = Role.Button,
                onLongClick = favorite?.toggle,
                onLongClickLabel = favorite?.label,
                onClick = open
            )
    ) {
        Column(
            Modifier.fillMaxSize().padding(11.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                Modifier.fillMaxWidth().height(34.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (channel.poster.isBlank()) Glyph(TvGlyph.LIVE, Porcelain, Modifier.size(24.dp))
                else Artwork(channel.poster, channel.allowHttp, Modifier.width(58.dp).fillMaxHeight(), ContentScale.Fit)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (favorite?.isFavorite == true) Glyph(TvGlyph.STAR_FILLED, Porcelain, Modifier.size(18.dp))
                    Glyph(TvGlyph.PLAY, Porcelain, Modifier.size(18.dp))
                }
            }
            Text(
                channel.name,
                color = Porcelain,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                lineHeight = 18.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun Modifier.favoriteState(favorite: FavoriteAction?): Modifier =
    if (favorite?.isFavorite == true) semantics { stateDescription = "Favorite" } else this

@Composable
internal fun ContinueScreen(progress: List<Resume>, model: AfterglowViewModel) {
    var removal by remember { mutableStateOf<String?>(null) }
    var menuResume by remember { mutableStateOf<Resume?>(null) }
    val bottomPadding = LocalBottomChromePadding.current
    BoxWithConstraints(Modifier.fillMaxSize().background(BrowseBackground)) {
        val gap = 14.dp
        val gridWidth = (maxWidth - PhoneMargin * 2).coerceAtLeast(1.dp)
        val columns = if (maxWidth >= 560.dp) 2 else 1
        val cardWidth = (gridWidth - gap * (columns - 1)) / columns
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = PhoneMargin, end = PhoneMargin, top = 16.dp, bottom = bottomPadding),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(span = { GridItemSpan(columns) }, key = "continue/header") {
                Row(
                    Modifier.statusBarsPadding().padding(bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    PhoneIconAction(TvGlyph.BACK, "Back") { model.openCatalog(null) }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Heading("Continue Watching", size = 24)
                        Muted("Pick up where you left off · Long-press for options", size = 12)
                    }
                }
            }
            items(progress, key = Resume::key) { resume ->
                val titleKey = resume.title.key
                ContinueCard(
                    resume = resume,
                    width = cardWidth,
                    isOffline = model.isDownloaded(resume.title, resume.episode),
                    confirming = removal == titleKey,
                    onRequestRemove = { removal = titleKey },
                    onLongPress = { menuResume = resume },
                    onCancel = { removal = null },
                    onRemove = {
                        removal = null
                        model.removeFromContinueWatching(resume.title)
                    },
                    open = { model.openContinueWatching(resume) }
                )
            }
        }
        menuResume?.let { target ->
            val isFav = model.favorites.any { it.key == target.title.key }
            val canDownload = target.title.kind != Kind.LIVE && (target.title.kind == Kind.MOVIE || target.episode != null)
            val dlState = if (canDownload) model.downloads.state(target.title, target.episode) else null
            PhoneCardActionSheet(
                title = target.title,
                episode = target.episode,
                resume = target,
                downloadState = dlState,
                isFavorite = isFav,
                inContinueWatching = true,
                onPlay = {
                    menuResume = null
                    model.openContinueWatching(target)
                },
                onPlayFromBeginning = if (target.canResume && target.title.kind != Kind.LIVE) ({
                    menuResume = null
                    model.resumePlayback(target.title, target, fromBeginning = true)
                }) else null,
                onChooseSource = if (target.title.kind != Kind.LIVE) ({
                    menuResume = null
                    model.openSourcePickerFor(target.title, target.episode)
                }) else null,
                onStartDownload = if (canDownload) ({
                    menuResume = null
                    model.downloadOrPickSource(target.title, target.episode)
                }) else null,
                onCancelDownload = if (canDownload) ({
                    menuResume = null
                    model.downloads.cancelDownload(target.title, target.episode)
                }) else null,
                onDeleteDownload = if (canDownload) ({
                    menuResume = null
                    model.downloads.deleteCompleted(target.title, target.episode)
                }) else null,
                onToggleFavorite = {
                    menuResume = null
                    model.toggleFavorite(target.title)
                },
                onToggleWatched = if (target.title.kind != Kind.LIVE) ({
                    menuResume = null
                    model.markWatched(target.title, target.episode)
                }) else null,
                onRemoveContinue = {
                    menuResume = null
                    model.removeFromContinueWatching(target.title)
                },
                onDismiss = { menuResume = null }
            )
        }
    }
}
