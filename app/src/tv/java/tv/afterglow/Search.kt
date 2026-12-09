package tv.afterglow

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private data class SearchRowGroup(val rows: List<List<Title>>, val cardWidth: Dp)

private val SearchFieldShape = RoundedCornerShape(12.dp)
private val KeyTileShape = RoundedCornerShape(8.dp)
private val FilterPillShape = RoundedCornerShape(18.dp)
private val KeyIdleBackground = Color.White.copy(alpha = 0.05f)
private val KeyUtilityBackground = Color.White.copy(alpha = 0.10f)
private val SearchFieldBackground = Color(0xFF14161B)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SearchScreen(model: AfterglowViewModel) {
    var symbolsMode by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val keyboardFocus = remember { FocusRequester() }
    val rightPaneFocus = remember { FocusRequester() }
    val firstResult = remember { FocusRequester() }
    val filters = remember { List(SearchKinds.size + 1) { FocusRequester() } }
    val grid = rememberLazyListState()
    val visibleKinds = SearchKinds.getOrNull(filter - 1)?.let(::listOf) ?: SearchKinds
    val hasResults = shouldShowSearchFilterTabs(model.query, model.results.isNotEmpty())
    val results = remember(model.results, filter) {
        model.results.filter { it.kind in visibleKinds }.groupBy(Title::kind)
    }
    val firstKind = visibleKinds.firstOrNull(results::containsKey)
    val favorites = remember(model.favorites) { model.favorites.mapTo(hashSetOf(), Title::key) }
    val disabledAddonKeys = remember(model.addons) {
        model.addons.filterNot(Addon::enabled).mapTo(hashSetOf(), Addon::key)
    }
    val discoverTitles = remember(model.shelves, disabledAddonKeys) {
        model.shelves.asSequence()
            .filter { shelf -> disabledAddonKeys.none { shelf.id.startsWith("$it/") } }
            .flatMap { it.titles.asSequence() }
            .filter { it.kind in VideoKinds && (it.poster.isNotBlank() || it.backdrop.isNotBlank()) }
            .distinctBy(Title::key)
            .take(12)
            .toList()
    }
    val hasRightPaneItems = when {
        model.query.isBlank() -> model.recentSearches.isNotEmpty() || discoverTitles.isNotEmpty()
        else -> hasResults || firstKind != null
    }
    val feedback = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(model.query) {
        if (model.query.isBlank()) filter = 0
        grid.scrollToItem(0)
    }

    val cursorTransition = rememberInfiniteTransition(label = "search-cursor")
    val cursorAlpha by cursorTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse),
        label = "cursor-alpha"
    )

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(BrowseBackground)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val native = event.nativeKeyEvent
                when {
                    native.keyCode == AndroidKeyEvent.KEYCODE_DEL -> {
                        if (model.query.isNotEmpty()) {
                            model.search(backspaceSearchQuery(model.query))
                            true
                        } else false
                    }
                    native.keyCode == AndroidKeyEvent.KEYCODE_SPACE -> {
                        model.search(appendSearchKey(model.query, " "))
                        true
                    }
                    native.unicodeChar > 0 && !native.isCtrlPressed && !native.isAltPressed -> {
                        val ch = native.unicodeChar.toChar()
                        if (!ch.isISOControl()) {
                            model.search(appendSearchKey(model.query, ch.toString()))
                            true
                        } else false
                    }
                    else -> false
                }
            }
    ) {
        val paneGap = 28.dp
        val keyboardPaneWidth = (maxWidth * 0.235f).coerceIn(206.dp, 230.dp)
        val rightPaneWidth = (maxWidth - BrowseRail * 2 - keyboardPaneWidth - paneGap).coerceAtLeast(220.dp)
        val gap = 14.dp
        val posterColumns = ((rightPaneWidth + gap) / (118.dp + gap)).toInt().coerceIn(2, 5)
        val posterCardWidth = (rightPaneWidth - gap * (posterColumns - 1)) / posterColumns
        val channelColumns = ((rightPaneWidth + gap) / (156.dp + gap)).toInt().coerceIn(2, 4)
        val channelCardWidth = (rightPaneWidth - gap * (channelColumns - 1)) / channelColumns

        val chunkedResults = remember(results, visibleKinds, posterColumns, posterCardWidth, channelColumns, channelCardWidth) {
            visibleKinds.associateWith { kind ->
                val matches = results[kind].orEmpty()
                if (kind == Kind.LIVE) SearchRowGroup(matches.chunked(channelColumns), channelCardWidth)
                else SearchRowGroup(matches.chunked(posterColumns), posterCardWidth)
            }
        }
        val discoverRows = remember(discoverTitles, posterColumns) {
            discoverTitles.chunked(posterColumns)
        }

        Row(
            Modifier
                .fillMaxSize()
                .padding(start = BrowseRail, end = BrowseRail, top = 74.dp),
            horizontalArrangement = Arrangement.spacedBy(paneGap)
        ) {
            // Left Pane: Apple TV Grid Keyboard
            Column(
                Modifier
                    .width(keyboardPaneWidth)
                    .fillMaxHeight()
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Search Query Bar
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .background(SearchFieldBackground, SearchFieldShape)
                        .border(1.dp, Color.White.copy(alpha = 0.13f), SearchFieldShape)
                        .padding(horizontal = 12.dp)
                        .semantics {
                            contentDescription = if (model.query.isBlank()) "Search input empty"
                            else "Search query: ${model.query}"
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Glyph(
                        TvGlyph.SEARCH,
                        if (model.query.isBlank()) Fog else Porcelain,
                        Modifier.size(17.dp)
                    )
                    Row(
                        Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (model.query.isEmpty()) {
                            Text(
                                "Search",
                                color = Fog.copy(alpha = 0.72f),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else {
                            Text(
                                model.query,
                                modifier = Modifier.weight(1f, fill = false),
                                color = Porcelain,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.StartEllipsis
                            )
                            Spacer(Modifier.width(2.dp))
                            Box(
                                Modifier
                                    .width(2.dp)
                                    .height(18.dp)
                                    .graphicsLayer { alpha = cursorAlpha }
                                    .background(Porcelain, RoundedCornerShape(1.dp))
                            )
                        }
                    }
                    if (model.searching) {
                        CircularProgressIndicator(Modifier.size(14.dp), color = Porcelain, strokeWidth = 2.dp)
                    }
                }

                // Grid Keyboard + Utility Bar
                Column(
                    Modifier
                        .fillMaxWidth()
                        .focusRequester(keyboardFocus)
                        .focusRestorer()
                        .focusGroup(),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    // Utility action row: Space | Delete | Clear | #+=
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        KeyboardActionKey(
                            id = "search/key/space",
                            label = "Space",
                            modifier = Modifier.weight(1.45f),
                            onClick = { model.search(appendSearchKey(model.query, " ")) }
                        )
                        KeyboardIconKey(
                            id = "search/key/backspace",
                            icon = TvGlyph.BACKSPACE,
                            description = "Delete character. Hold to clear search.",
                            modifier = Modifier.weight(0.95f),
                            enabled = model.query.isNotEmpty(),
                            onLongClick = { model.search("") },
                            onLongClickLabel = "Clear search",
                            onClick = { model.search(backspaceSearchQuery(model.query)) }
                        )
                        KeyboardActionKey(
                            id = "search/key/clear",
                            label = "Clear",
                            modifier = Modifier.weight(1.1f),
                            enabled = model.query.isNotEmpty(),
                            onClick = { model.search("") }
                        )
                        KeyboardActionKey(
                            id = "search/key/mode",
                            label = if (symbolsMode) "abc" else "#+=",
                            modifier = Modifier
                                .weight(0.95f)
                                .focusProperties {
                                    if (hasRightPaneItems) right = rightPaneFocus
                                },
                            onClick = { symbolsMode = !symbolsMode }
                        )
                    }

                    Spacer(Modifier.height(2.dp))

                    // 6-column Apple TV Grid (narrow vertical keys)
                    val rows = if (symbolsMode) AppleTvSymbolGridRows else AppleTvAlphaGridRows
                    rows.forEachIndexed { rowIndex, rowKeys ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            rowKeys.forEachIndexed { colIndex, charKey ->
                                val isRightEdge = colIndex == rowKeys.lastIndex
                                KeyboardCharKey(
                                    id = "search/key/${if (symbolsMode) "sym" else "abc"}/$rowIndex/$colIndex",
                                    label = charKey,
                                    preferred = !symbolsMode && rowIndex == 0 && colIndex == 0,
                                    modifier = Modifier
                                        .weight(1f)
                                        .then(
                                            if (isRightEdge && hasRightPaneItems) {
                                                Modifier.focusProperties { right = rightPaneFocus }
                                            } else Modifier
                                        ),
                                    onClick = { model.search(appendSearchKey(model.query, charKey)) }
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(2.dp))
                Text(
                    "Hold Delete to clear",
                    color = Fog.copy(alpha = 0.64f),
                    fontSize = 11.sp,
                    lineHeight = 14.sp
                )
            }

            // Right Pane: Filter Tabs + Results / Recent Searches / Popular
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .focusRequester(rightPaneFocus)
                    .focusRestorer()
                    .focusGroup()
            ) {
                if (hasResults) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp)
                            .focusGroup(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("All", "Movies", "Series", "Channels").forEachIndexed { index, label ->
                                val selectedFilter = filter == index
                                RemoteButton(
                                    "search/filter/$index",
                                    Modifier
                                        .focusRequester(filters[index])
                                        .focusProperties {
                                            if (index == 0) left = keyboardFocus
                                            if (firstKind != null && grid.firstVisibleItemIndex == 0) down = firstResult
                                        }
                                        .semantics { selected = selectedFilter },
                                    radius = 18,
                                    onClick = {
                                        if (filter != index) {
                                            filter = index
                                            scope.launch { grid.scrollToItem(0) }
                                        }
                                    }
                                ) { focused ->
                                    Text(
                                        label,
                                        Modifier
                                            .background(if (focused || selectedFilter) Porcelain else Slate, FilterPillShape)
                                            .padding(horizontal = 14.dp, vertical = 7.dp),
                                        color = if (focused || selectedFilter) Ink else Fog,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                        if (model.searching) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(Modifier.size(14.dp), color = Porcelain, strokeWidth = 2.dp)
                                Muted("Searching…", size = 12)
                            }
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    state = grid,
                    contentPadding = PaddingValues(top = 4.dp, bottom = 56.dp),
                    verticalArrangement = Arrangement.spacedBy(gap)
                ) {
                    if (model.query.isBlank()) {
                        if (model.recentSearches.isNotEmpty()) {
                            item("recent-searches-header", contentType = "section-header") {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Glyph(TvGlyph.CLOCK, Fog, Modifier.size(17.dp))
                                        Heading("Recent Searches", size = 18)
                                    }
                                    Action("Clear", TvGlyph.TRASH, "search/clear-history") {
                                        model.clearRecentSearches()
                                    }
                                }
                            }
                            item("recent-searches-list", contentType = "recent-chips") {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth().focusGroup(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    model.recentSearches.forEachIndexed { index, term ->
                                        RemoteButton(
                                            "search/recent/$index",
                                            modifier = if (index == 0) {
                                                Modifier.focusProperties { left = keyboardFocus }
                                            } else Modifier,
                                            radius = 18,
                                            onClick = { model.search(term) }
                                        ) { focused ->
                                            Row(
                                                Modifier
                                                    .background(if (focused) Porcelain else Slate, FilterPillShape)
                                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                                            ) {
                                                Glyph(TvGlyph.CLOCK, if (focused) Ink else Fog, Modifier.size(14.dp))
                                                Text(
                                                    term,
                                                    color = if (focused) Ink else Porcelain,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.Medium
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (discoverRows.isNotEmpty()) {
                            item("discover-header", contentType = "section-header") {
                                Heading("Popular on DASH", size = 18)
                            }
                            itemsIndexed(
                                discoverRows,
                                key = { index, _ -> "discover/$index" },
                                contentType = { _, _ -> "poster-row" }
                            ) { _, row ->
                                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                                    for ((column, title) in row.withIndex()) key(title.key) {
                                        val leftMod = if (column == 0) {
                                            Modifier.focusProperties { left = keyboardFocus }
                                        } else Modifier
                                        val favorite = FavoriteAction(title.key in favorites) {
                                            model.toggleFavorite(title) { added ->
                                                feedback.currentSnackbarData?.dismiss()
                                                scope.launch {
                                                    feedback.showSnackbar(
                                                        if (added) "Added to favorites" else "Removed from favorites"
                                                    )
                                                }
                                            }
                                        }
                                        PortraitCard(
                                            title = title,
                                            id = "search/discover/${title.key}",
                                            width = posterCardWidth,
                                            rank = null,
                                            preferred = false,
                                            favorite = favorite,
                                            modifier = leftMod
                                        ) {
                                            model.open(title)
                                        }
                                    }
                                }
                            }
                        } else if (model.recentSearches.isEmpty()) {
                            item("hint", contentType = "hint") {
                                Column(
                                    Modifier.padding(top = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Heading("Search", size = 22)
                                    Muted("Use the keyboard to search movies, TV shows, and live channels.")
                                }
                            }
                        }
                    } else {
                        if (results.isEmpty()) {
                            if (model.searching) {
                                item("searching", contentType = "status") {
                                    Row(
                                        Modifier.padding(top = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(11.dp)
                                    ) {
                                        CircularProgressIndicator(Modifier.size(18.dp), color = Porcelain, strokeWidth = 2.dp)
                                        Muted("Searching your sources…")
                                    }
                                }
                            } else {
                                item("no-results", contentType = "status") {
                                    Column(
                                        Modifier.padding(top = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(7.dp)
                                    ) {
                                        Heading("No results", size = 21)
                                        Muted("Try another name for “${model.query.trim()}”.")
                                    }
                                }
                            }
                        }

                        model.notice?.let { message ->
                            item("notice", contentType = "status") { Muted(message) }
                        }

                        for (kind in visibleKinds) {
                            val group = chunkedResults[kind] ?: continue
                            if (group.rows.isEmpty()) continue
                            item("header/$kind", contentType = "section-header") {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Glyph(kind.glyph, Fog, Modifier.size(17.dp))
                                    Heading(kind.label, size = 18)
                                }
                            }
                            itemsIndexed(
                                group.rows,
                                key = { index, _ -> "search/$kind/$index" },
                                contentType = { _, _ -> if (kind == Kind.LIVE) "channel-row" else "poster-row" }
                            ) { index, row ->
                                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                                    for ((column, title) in row.withIndex()) key(title.key) {
                                        val isFirstCard = kind == firstKind && index == 0 && column == 0
                                        val isTopRow = kind == firstKind && index == 0
                                        val cardFocus = Modifier
                                            .then(if (isFirstCard) Modifier.focusRequester(firstResult) else Modifier)
                                            .focusProperties {
                                                if (column == 0) left = keyboardFocus
                                                if (isTopRow && hasResults) up = filters[filter]
                                            }
                                        val favorite = FavoriteAction(title.key in favorites) {
                                            model.toggleFavorite(title) { added ->
                                                feedback.currentSnackbarData?.dismiss()
                                                scope.launch {
                                                    feedback.showSnackbar(
                                                        if (added) "Added to favorites" else "Removed from favorites"
                                                    )
                                                }
                                            }
                                        }
                                        if (kind == Kind.LIVE) {
                                            ChannelCard(
                                                title,
                                                "search/${title.key}",
                                                group.cardWidth,
                                                favorite = favorite,
                                                modifier = cardFocus
                                            ) {
                                                if (model.query.isNotBlank()) model.addRecentSearch(model.query)
                                                model.open(title)
                                            }
                                        } else {
                                            PortraitCard(
                                                title = title,
                                                id = "search/${title.key}",
                                                width = group.cardWidth,
                                                rank = null,
                                                preferred = false,
                                                favorite = favorite,
                                                modifier = cardFocus
                                            ) {
                                                if (model.query.isNotBlank()) model.addRecentSearch(model.query)
                                                model.open(title)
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

        SnackbarHost(
            feedback,
            Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = BrowseRail, vertical = 12.dp)
                .widthIn(max = 340.dp)
        )
    }
}

@Composable
private fun KeyboardCharKey(
    id: String,
    label: String,
    preferred: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    RemoteButton(
        id = id,
        modifier = modifier.height(42.dp).semantics { contentDescription = label },
        preferred = preferred,
        radius = 8,
        onClick = onClick
    ) { focused ->
        Box(
            Modifier
                .fillMaxSize()
                .background(if (focused) Porcelain else KeyIdleBackground, KeyTileShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                color = if (focused) Ink else Porcelain.copy(alpha = 0.92f),
                fontSize = 16.sp,
                fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
                textAlign = TextAlign.Center,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun KeyboardActionKey(
    id: String,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    RemoteButton(
        id = id,
        modifier = modifier.height(34.dp).semantics { contentDescription = label },
        enabled = enabled,
        radius = 8,
        onClick = onClick
    ) { focused ->
        Box(
            Modifier
                .fillMaxSize()
                .background(if (focused) Porcelain else KeyUtilityBackground, KeyTileShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                color = if (focused) Ink else Porcelain,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun KeyboardIconKey(
    id: String,
    icon: TvGlyph,
    description: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    onClick: () -> Unit
) {
    RemoteButton(
        id = id,
        modifier = modifier.height(34.dp).semantics { contentDescription = description },
        enabled = enabled,
        radius = 8,
        onLongClick = onLongClick,
        onLongClickLabel = onLongClickLabel,
        onClick = onClick
    ) { focused ->
        Box(
            Modifier
                .fillMaxSize()
                .background(if (focused) Porcelain else KeyUtilityBackground, KeyTileShape),
            contentAlignment = Alignment.Center
        ) {
            Glyph(icon, if (focused) Ink else Porcelain, Modifier.size(16.dp))
        }
    }
}
