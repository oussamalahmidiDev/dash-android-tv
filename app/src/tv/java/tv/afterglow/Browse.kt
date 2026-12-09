package tv.afterglow

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.launch
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.LocalTextStyle

internal val BrowseRail = 30.dp
private val CardShape = RoundedCornerShape(14.dp)
private val CardBadgeShape = RoundedCornerShape(15.dp)
private val ProgressBarShape = RoundedCornerShape(2.dp)
private val CategoryPillShape = RoundedCornerShape(20.dp)

@OptIn(ExperimentalFoundationApi::class)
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
    var returnFocus by remember { mutableStateOf<String?>(null) }
    var menuTarget by remember { mutableStateOf<Pair<Title, Resume?>?>(null) }

    BoxWithConstraints(Modifier.fillMaxSize().background(BrowseBackground)) {
        val landscapeWidth = (maxWidth * .222f).coerceAtLeast(150.dp)
        val portraitWidth = (maxWidth * .140f).coerceAtLeast(98.dp)
        val gap = (maxWidth * .020f).coerceAtLeast(12.dp)
        val stageHeight = (maxHeight * .80f).coerceAtLeast(310.dp)
        val listState = rememberLazyListState(prefetchStrategy = remember { LazyListPrefetchStrategy(nestedPrefetchItemCount = 6) })
        val coroutineScope = rememberCoroutineScope()
        var carouselHasFocus by remember { mutableStateOf(false) }
        val categoriesFocus = remember { FocusRequester() }
        val afterCategoriesFocus = remember { FocusRequester() }
        val hasCategories = kind != null && categories.isNotEmpty()
        val hasCategoryResults = activeCategory != "All" && categoryTitles.isNotEmpty()
        val hasRowBelowCategories = hasCategoryResults || visibleShelves.isNotEmpty()
        val firstShelfAfterCategoriesIndex = listOf(
            featured.isNotEmpty(),
            progress.isNotEmpty(),
            favorites.isNotEmpty(),
            favoriteChannels.isNotEmpty(),
            hasCategories
        ).count { it }
        SpotlightColumn(
            state = listState,
            contentPadding = PaddingValues(top = if (featured.isEmpty()) 74.dp else 0.dp, bottom = 56.dp),
            topInset = 66.dp,
            bottomInset = 56.dp
        ) {
            if (featured.isNotEmpty()) item("featured", contentType = "featured") {
                Box(Modifier.onFocusChanged { state ->
                    val isFocused = state.hasFocus
                    if (isFocused && (!carouselHasFocus || listState.firstVisibleItemScrollOffset > 0 || listState.firstVisibleItemIndex > 0)) {
                        coroutineScope.launch {
                            listState.animateScrollToItem(0, 0)
                        }
                    }
                    carouselHasFocus = isFocused
                }) {
                    FeaturedCarousel(model, featured, stageHeight)
                }
                Spacer(Modifier.height(13.dp))
            }
            if (progress.isNotEmpty()) item("continue", contentType = "shelf") {
                BrowseShelf("Continue Watching", "continue", onOpen = { model.openCatalog(continueCatalog(kind)) }) {
                    ShelfStrip(gap) {
                        itemsIndexed(progress.take(30), key = { _, resume -> resume.title.key }, contentType = { _, _ -> "continue-card" }) { index, resume ->
                            val titleKey = resume.title.key
                            ContinueCard(resume, landscapeWidth, featured.isEmpty() && index == 0,
                                confirming = removal == titleKey, restoreFocus = returnFocus == titleKey,
                                onFocusRestored = { returnFocus = null },
                                onRequestRemove = { menuTarget = resume.title to resume },
                                onCancel = { removal = null; returnFocus = titleKey },
                                onRemove = {
                                    returnFocus = (progress.getOrNull(index + 1)?.takeIf { index < 29 }
                                        ?: progress.getOrNull(index - 1))?.title?.key
                                    removal = null
                                    model.removeFromContinueWatching(resume.title)
                                },
                                open = { model.openContinueWatching(resume) })
                        }
                        if (progress.size > 6) {
                            item("continue/see-all") {
                                SeeAllCard("continue/see-all", landscapeWidth, landscapeWidth * .70f) {
                                    model.openCatalog(continueCatalog(kind))
                                }
                            }
                        }
                    }
                }
            }
            if (favorites.isNotEmpty()) item("favorites", contentType = "shelf") {
                BrowseShelf("Favorites", "favorites") {
                    ShelfStrip(gap) {
                        itemsIndexed(favorites, key = { _, title -> title.key }, contentType = { _, _ -> "portrait" }) { index, title ->
                            PortraitCard(
                                title, "favorites/${title.key}", portraitWidth, null,
                                featured.isEmpty() && progress.isEmpty() && index == 0,
                                onLongClick = {
                                    menuTarget = title to model.continueWatching.firstOrNull { it.title.key == title.key }
                                }
                            ) { model.open(title) }
                        }
                    }
                }
            }
            if (favoriteChannels.isNotEmpty()) item("favorite-channels") {
                BrowseShelf("Favorite Channels", "favorite-channels", icon = TvGlyph.STAR) {
                    ShelfStrip(gap) {
                        itemsIndexed(favoriteChannels, key = { _, channel -> channel.key }) { index, channel ->
                            val favorite = FavoriteAction(true) { model.toggleFavorite(channel) }
                            ChannelCard(channel, "favorite-channels/${channel.key}", landscapeWidth * .86f,
                                preferred = featured.isEmpty() && progress.isEmpty() && favorites.isEmpty() && index == 0,
                                favorite = favorite) { model.open(channel) }
                        }
                    }
                }
            }
            if (kind != null && categories.isNotEmpty()) item("categories") {
                val allCategories = listOf("All") + categories
                BrowseShelf("Categories", "categories") {
                    LazyRow(
                        modifier = Modifier
                            .focusRequester(categoriesFocus)
                            .focusRestorer()
                            .then(
                                if (hasRowBelowCategories) {
                                    Modifier.onRemoteDown {
                                        if (!afterCategoriesFocus.tryFocus()) {
                                            coroutineScope.launch {
                                                listState.animateScrollToItem(firstShelfAfterCategoriesIndex)
                                                withFrameNanos { }
                                                afterCategoriesFocus.tryFocus()
                                            }
                                        }
                                        true
                                    }
                                } else {
                                    Modifier
                                }
                            )
                            .focusGroup(),
                        contentPadding = PaddingValues(start = BrowseRail, end = BrowseRail, top = 4.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        itemsIndexed(allCategories, key = { _, cat -> cat }) { _, category ->
                            val selected = activeCategory == category
                            RemoteButton(
                                id = "browse/category/${kind.name}/$category",
                                preferred = featured.isEmpty() && progress.isEmpty() && favorites.isEmpty() && favoriteChannels.isEmpty() && category == "All",
                                radius = 20,
                                onClick = { selectedCategory = category }
                            ) { focused ->
                                val bg = when {
                                    focused || selected -> Porcelain
                                    else -> Slate
                                }
                                val fg = if (focused || selected) Ink else Porcelain
                                Text(
                                    category,
                                    color = fg,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .background(bg, RoundedCornerShape(20.dp))
                                        .padding(horizontal = 16.dp, vertical = 9.dp)
                                )
                            }
                        }
                    }
                }
            }
            if (hasCategoryResults) item("category-results") {
                val label = "$activeCategory ${if (kind == Kind.SERIES) "TV Shows" else "Movies"}"
                BrowseShelf(label, "category-results") {
                    key(activeCategory) {
                        ShelfStrip(gap, Modifier.focusRequester(afterCategoriesFocus).focusRestorer()) {
                            itemsIndexed(categoryTitles.take(30), key = { _, title -> title.key }) { _, title ->
                                PortraitCard(
                                    title,
                                    "category/$activeCategory/${title.key}",
                                    portraitWidth,
                                    null,
                                    false,
                                    modifier = Modifier.focusProperties { if (hasCategories) up = categoriesFocus },
                                    onLongClick = {
                                        menuTarget = title to model.continueWatching.firstOrNull { it.title.key == title.key }
                                    }
                                ) {
                                    model.open(title)
                                }
                            }
                        }
                    }
                }
            }
            itemsIndexed(visibleShelves, key = { _, shelf -> shelf.id }, contentType = { _, _ -> "shelf" }) { shelfIndex, shelf ->
                val ranked = shelf.id.startsWith("ranked/")
                val isFirstAfterCategories = hasCategories && !hasCategoryResults && shelfIndex == 0
                val stripModifier = if (isFirstAfterCategories) {
                    Modifier.focusRequester(afterCategoriesFocus).focusRestorer()
                } else {
                    Modifier
                }
                val cardUpModifier = if (isFirstAfterCategories) {
                    Modifier.focusProperties { up = categoriesFocus }
                } else {
                    Modifier
                }
                val shelfTitles = remember(shelf.titles) { shelf.titles.take(24) }
                BrowseShelf(shelf.name, shelf.id, onOpen = { model.openCatalog(shelf.id) }) {
                    ShelfStrip(gap, stripModifier) {
                        itemsIndexed(shelfTitles, key = { _, title -> title.key }, contentType = { _, _ -> "portrait" }) { index, title ->
                            PortraitCard(title, "${shelf.id}/${title.key}", portraitWidth,
                                if (ranked) index + 1 else null,
                                featured.isEmpty() && progress.isEmpty() && favorites.isEmpty() && favoriteChannels.isEmpty() && categories.isEmpty() && shelfIndex == 0 && index == 0,
                                modifier = cardUpModifier,
                                onLongClick = {
                                    menuTarget = title to model.continueWatching.firstOrNull { it.title.key == title.key }
                                }
                            ) { model.open(title) }
                        }
                        if (!ranked && activeCategory == "All" && (shelf.titles.size > 12 || shelf.nextOffset != null)) {
                            item("${shelf.id}/see-all") {
                                SeeAllCard("${shelf.id}/see-all", portraitWidth, portraitWidth * 1.5f, cardUpModifier) {
                                    model.openCatalog(shelf.id)
                                }
                            }
                        }
                    }
                }
            }
            if (progress.isEmpty() && favoriteChannels.isEmpty() && available.isEmpty() && favorites.isEmpty()) item("empty") {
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
        menuTarget?.let { (targetTitle, targetResume) ->
            val resolvedResume = targetResume ?: model.latestTitleProgress(targetTitle)
            val isFav = model.favorites.any { it.key == targetTitle.key }
            val inContinue = progress.any { it.title.key == targetTitle.key }
            CardActionMenu(
                title = targetTitle,
                episode = resolvedResume?.episode,
                resume = resolvedResume,
                isFavorite = isFav,
                inContinueWatching = inContinue,
                onPlay = {
                    menuTarget = null
                    if (resolvedResume != null && resolvedResume.canResume) {
                        model.openContinueWatching(resolvedResume)
                    } else if (targetTitle.kind == Kind.MOVIE) {
                        model.open(targetTitle)
                        model.playOrPickSources(targetTitle, null)
                    } else {
                        model.open(targetTitle)
                    }
                },
                onPlayFromBeginning = if (resolvedResume != null && resolvedResume.canResume && targetTitle.kind != Kind.LIVE) ({
                    menuTarget = null
                    model.open(targetTitle)
                    model.resumePlayback(targetTitle, resolvedResume, fromBeginning = true)
                }) else null,
                onChooseSource = if (targetTitle.kind != Kind.LIVE && (targetTitle.kind == Kind.MOVIE || resolvedResume?.episode != null)) ({
                    menuTarget = null
                    model.openSourcePickerFor(targetTitle, resolvedResume?.episode)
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
    name: String, id: String, onOpen: (() -> Unit)? = null, icon: TvGlyph? = null,
    cards: @Composable () -> Unit
) {
    Column(Modifier.padding(bottom = 29.dp)) {
        Row(Modifier.padding(start = BrowseRail, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            icon?.let { Glyph(it, Fog, Modifier.size(18.dp)) }
            Heading(name, size = 19)
        }
        cards()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ShelfStrip(
    gap: Dp,
    modifier: Modifier = Modifier,
    state: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit
) {
    val horizontalSmooth = rememberSmoothBringIntoViewSpec(leadingInset = BrowseRail, trailingInset = BrowseRail * 2)
    CompositionLocalProvider(LocalBringIntoViewSpec provides horizontalSmooth) {
        LazyRow(
            modifier = modifier.focusGroup(),
            state = state,
            contentPadding = PaddingValues(start = BrowseRail, end = BrowseRail, top = 9.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(gap),
            content = content
        )
    }
}

@Composable
private fun SeeAllCard(id: String, width: Dp, height: Dp, modifier: Modifier = Modifier, onClick: () -> Unit) {
    RemoteButton(id, modifier.size(width, height), radius = 14, onClick = onClick) { focused ->
        val shape = RoundedCornerShape(14.dp)
        val tint = if (focused) Ink else Porcelain
        Column(
            Modifier.fillMaxSize()
                .background(if (focused) Porcelain else Slate, shape)
                .border(1.dp, CardBorder, shape),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Glyph(TvGlyph.NEXT, tint, Modifier.size(26.dp))
            Spacer(Modifier.height(6.dp))
            Text("See all", color = tint, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
internal fun PortraitCard(
    title: Title, id: String, width: Dp, rank: Int?, preferred: Boolean,
    modifier: Modifier = Modifier, favorite: FavoriteAction? = null, height: Dp = width * 1.5f,
    onLongClick: (() -> Unit)? = favorite?.toggle, onLongClickLabel: String? = if (onLongClick != null && favorite == null) "Options" else favorite?.label,
    open: () -> Unit
) {
    ArtworkCard(title, title.poster.ifBlank { title.backdrop }, id, width, height, preferred, open,
        focusIcon = TvGlyph.NEXT, favorite = favorite, modifier = modifier,
        onLongClick = onLongClick, onLongClickLabel = onLongClickLabel) {
        if (rank != null) {
            Text(rank.toString(), Modifier.align(Alignment.TopStart).padding(start = 10.dp, top = 5.dp),
                style = LocalTextStyle.current.merge(TextStyle(brush = RankGradient)),
                fontSize = 39.sp, lineHeight = 47.sp, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 8.dp, vertical = 11.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title.name, color = Porcelain, fontWeight = FontWeight.Bold, fontSize = 15.sp, lineHeight = 17.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            title.genre.takeIf(String::isNotBlank)?.let {
                Text(it, color = Color(0xFFD0D0D0), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ContinueCard(
    resume: Resume, width: Dp, preferred: Boolean, confirming: Boolean, restoreFocus: Boolean,
    onFocusRestored: () -> Unit, onRequestRemove: () -> Unit, onCancel: () -> Unit,
    onRemove: () -> Unit, open: () -> Unit
) {
    val title = resume.title
    val requester = remember { FocusRequester() }
    val height = width * .70f
    LaunchedEffect(restoreFocus, confirming) {
        if (restoreFocus && !confirming) {
            withFrameNanos { }
            if (requester.tryFocus()) onFocusRestored()
        }
    }
    if (confirming) {
        BackHandler(onBack = onCancel)
        val memory = remember { FocusMemory() }
        val confirmRequester = remember { FocusRequester() }
        var hadConfirmFocus by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            confirmRequester.tryFocus()
        }
        FocusScope(memory, "continue/confirm/${title.key}", entry = confirmRequester) {
            Column(
                Modifier.size(width, height).background(Slate, RoundedCornerShape(14.dp))
                    .border(1.dp, CardBorder, RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp)
                    .onFocusChanged { state ->
                        if (state.hasFocus) hadConfirmFocus = true
                        else if (hadConfirmFocus) onCancel()
                    }
                    .focusGroup(),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    "Remove from Continue Watching?", color = Porcelain, fontSize = 13.sp,
                    lineHeight = 17.sp, fontWeight = FontWeight.SemiBold
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ContinueConfirmButton("Keep", true, onCancel)
                    ContinueConfirmButton("Remove", false, onRemove)
                }
            }
        }
        return
    }
    ArtworkCard(title, title.backdrop.ifBlank { title.poster }, "continue/${title.key}",
        width, height, preferred, open, modifier = Modifier.focusRequester(requester),
        onLongClick = onRequestRemove, onLongClickLabel = "Options") {
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 12.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title.name, color = Porcelain, fontSize = 16.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Glyph(TvGlyph.PLAY, Porcelain, Modifier.size(13.dp))
                resume.duration?.takeIf { it > 0 }?.let { duration ->
                    Box(Modifier.width(26.dp).height(4.dp).background(Color.White.copy(alpha = .28f), RoundedCornerShape(2.dp))) {
                        Box(Modifier.fillMaxWidth((resume.position.toDouble() / duration).toFloat().coerceIn(0f, 1f))
                            .fillMaxHeight().background(Porcelain, RoundedCornerShape(2.dp)))
                    }
                }
                Text(resumeCaption(resume), color = Color(0xFFD0D0D0), fontSize = 12.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ContinueConfirmButton(label: String, preferred: Boolean, onClick: () -> Unit) {
    RemoteButton("continue/confirm/$label", preferred = preferred, radius = 10, onClick = onClick) { focused ->
        Text(
            label,
            Modifier
                .background(if (focused) Porcelain else Ink, RoundedCornerShape(10.dp))
                .padding(horizontal = 14.dp, vertical = 7.dp),
            color = if (focused) Ink else Porcelain,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun ArtworkCard(
    title: Title, artwork: String, id: String, width: Dp, height: Dp, preferred: Boolean, open: () -> Unit,
    modifier: Modifier = Modifier, focusIcon: TvGlyph? = null, favorite: FavoriteAction? = null,
    onLongClick: (() -> Unit)? = favorite?.toggle, onLongClickLabel: String? = favorite?.label,
    content: @Composable BoxScope.() -> Unit
) {
    RemoteButton("artwork/$id", modifier.size(width, height).favoriteState(favorite), preferred, radius = 14,
        focusBorderColor = Porcelain.copy(alpha = 0.85f),
        onLongClick = onLongClick, onLongClickLabel = onLongClickLabel, onClick = open) { focused ->
        Box(Modifier.fillMaxSize().background(Slate, CardShape).border(1.dp, CardBorder, CardShape)) {
            if (artwork.isBlank()) {
                Prism(Modifier.fillMaxSize(), Fog.copy(alpha = 0.65f))
            } else {
                Artwork(artwork, title.allowHttp,
                    if (title.kind == Kind.LIVE) Modifier.align(Alignment.TopCenter).padding(8.dp).fillMaxSize(.63f)
                    else Modifier.fillMaxSize(),
                    if (title.kind == Kind.LIVE) ContentScale.Fit else ContentScale.Crop)
            }
            Box(Modifier.fillMaxSize().background(CardGradient))
            content()
            val badge = if (favorite?.isFavorite == true) TvGlyph.STAR_FILLED else focusIcon.takeIf { focused }
            if (badge != null) {
                Box(Modifier.align(Alignment.TopEnd).padding(8.dp).size(30.dp)
                    .background(Porcelain, CardBadgeShape), contentAlignment = Alignment.Center) {
                    Glyph(badge, Ink, Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
internal fun ChannelCard(
    channel: Title, id: String, width: Dp, modifier: Modifier = Modifier,
    preferred: Boolean = false, favorite: FavoriteAction? = null, open: () -> Unit
) {
    RemoteButton("channel/$id", modifier.size(width, width * .57f).favoriteState(favorite), preferred,
        onLongClick = favorite?.toggle, onLongClickLabel = favorite?.label, onClick = open) { focused ->
        val tint = if (focused) Ink else Porcelain
        Column(
            Modifier.fillMaxSize().background(if (focused) Porcelain else Slate).padding(11.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(Modifier.fillMaxWidth().height(35.dp), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                if (channel.poster.isBlank()) Glyph(TvGlyph.LIVE, tint, Modifier.size(27.dp))
                else Artwork(channel.poster, channel.allowHttp, Modifier.width(62.dp).fillMaxHeight(), ContentScale.Fit)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (favorite?.isFavorite == true) Glyph(TvGlyph.STAR_FILLED, tint, Modifier.size(19.dp))
                    Glyph(TvGlyph.PLAY, tint, Modifier.size(20.dp))
                }
            }
            Text(channel.name, color = tint, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun Modifier.favoriteState(favorite: FavoriteAction?): Modifier =
    if (favorite?.isFavorite == true) semantics { stateDescription = "Favorite" } else this

@Composable
internal fun ContinueScreen(progress: List<Resume>, model: AfterglowViewModel) {
    var menuResume by remember { mutableStateOf<Resume?>(null) }
    var returnFocus by remember { mutableStateOf<String?>(null) }
    BoxWithConstraints(Modifier.fillMaxSize().background(BrowseBackground)) {
        val gap = 20.dp
        val gridWidth = (maxWidth - BrowseRail * 2).coerceAtLeast(1.dp)
        val columns = ((gridWidth + gap) / (230.dp + gap)).toInt().coerceAtLeast(2)
        val cardWidth = (gridWidth - gap * (columns - 1)) / columns
        val rows = remember(progress, columns) { progress.withIndex().chunked(columns) }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = BrowseRail, top = 28.dp, end = BrowseRail, bottom = 56.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp)
        ) {
            item("continue/header") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    IconAction(TvGlyph.BACK, "Back", "continue/back", preferred = progress.isEmpty()) {
                        model.openCatalog(null)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Heading("Continue Watching", size = 34)
                        Muted("Pick up where you left off · Hold Select for options", size = 13)
                    }
                }
            }
            items(rows, key = { row -> row.first().value.key }) { row ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(gap)
                ) {
                    for ((index, resume) in row) {
                        val titleKey = resume.title.key
                        ContinueCard(
                            resume = resume,
                            width = cardWidth,
                            preferred = index == 0,
                            confirming = false,
                            restoreFocus = returnFocus == titleKey,
                            onFocusRestored = { returnFocus = null },
                            onRequestRemove = { menuResume = resume },
                            onCancel = { returnFocus = titleKey },
                            onRemove = { model.removeFromContinueWatching(resume.title) },
                            open = { model.openContinueWatching(resume) }
                        )
                    }
                    val remainder = columns - row.size
                    if (remainder > 0) {
                        repeat(remainder) {
                            Spacer(Modifier.width(cardWidth))
                        }
                    }
                }
            }
        }
        menuResume?.let { target ->
            val isFav = model.favorites.any { it.key == target.title.key }
            CardActionMenu(
                title = target.title,
                episode = target.episode,
                resume = target,
                isFavorite = isFav,
                inContinueWatching = true,
                onPlay = {
                    menuResume = null
                    model.openContinueWatching(target)
                },
                onPlayFromBeginning = if (target.canResume && target.title.kind != Kind.LIVE) ({
                    menuResume = null
                    model.open(target.title)
                    model.resumePlayback(target.title, target, fromBeginning = true)
                }) else null,
                onChooseSource = if (target.title.kind != Kind.LIVE) ({
                    menuResume = null
                    model.openSourcePickerFor(target.title, target.episode)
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
                onDismiss = {
                    returnFocus = target.title.key
                    menuResume = null
                }
            )
        }
    }
}

@Composable
internal fun CardActionMenu(
    title: Title,
    episode: Episode?,
    resume: Resume?,
    isFavorite: Boolean,
    inContinueWatching: Boolean,
    onPlay: () -> Unit,
    onPlayFromBeginning: (() -> Unit)?,
    onChooseSource: (() -> Unit)?,
    onToggleFavorite: (() -> Unit)?,
    onToggleWatched: (() -> Unit)?,
    onRemoveContinue: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    val memory = remember { FocusMemory() }
    val shape = RoundedCornerShape(16.dp)
    val subtitle = episode?.let { "${episodeShortLabel(it)} · ${it.name}" }
        ?: listOf(title.year, title.genre).filter(String::isNotBlank).joinToString(" · ")
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        FocusScope(memory, "card/actions") {
            Column(
                Modifier
                    .widthIn(max = 380.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .background(Slate, shape)
                    .border(1.dp, CardBorder, shape)
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.padding(bottom = 4.dp)) {
                    Heading(title.name, size = 20)
                    if (subtitle.isNotBlank()) Muted(subtitle, size = 13, maxLines = 1)
                }
                val primaryLabel = when {
                    resume?.canResume == true -> "Resume"
                    episode != null || title.kind == Kind.MOVIE -> "Play"
                    else -> "View details"
                }
                CardMenuItem("card/action/play", primaryLabel, TvGlyph.PLAY, preferred = true, onClick = onPlay)
                onPlayFromBeginning?.let {
                    CardMenuItem("card/action/restart", "Play from beginning", TvGlyph.RETRY, onClick = it)
                }
                onChooseSource?.let {
                    CardMenuItem("card/action/sources", "Choose source", TvGlyph.GRID, onClick = it)
                }
                onToggleFavorite?.let {
                    CardMenuItem(
                        "card/action/favorite",
                        if (isFavorite) "Remove from favorites" else "Add to favorites",
                        if (isFavorite) TvGlyph.STAR_FILLED else TvGlyph.STAR,
                        onClick = it
                    )
                }
                onToggleWatched?.let {
                    val watched = resume?.isWatched == true
                    CardMenuItem(
                        "card/action/watched",
                        if (watched) "Mark as unwatched" else "Mark as watched",
                        if (watched) TvGlyph.EYE_OFF else TvGlyph.CHECK,
                        onClick = it
                    )
                }
                if (inContinueWatching && onRemoveContinue != null) {
                    CardMenuItem("card/action/remove", "Remove from Continue Watching", TvGlyph.TRASH, onClick = onRemoveContinue)
                }
            }
        }
    }
}

@Composable
private fun CardMenuItem(
    id: String,
    label: String,
    icon: TvGlyph,
    preferred: Boolean = false,
    onClick: () -> Unit
) {
    RemoteButton(id = id, modifier = Modifier.fillMaxWidth(), preferred = preferred, radius = 12, onClick = onClick) { focused ->
        val tint = if (focused) Ink else Porcelain
        Row(
            Modifier
                .fillMaxWidth()
                .background(if (focused) Porcelain else Ink, RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Glyph(icon, tint, Modifier.size(17.dp))
            Text(label, color = tint, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
