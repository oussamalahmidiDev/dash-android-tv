package tv.afterglow

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val SearchKinds = listOf(Kind.MOVIE, Kind.SERIES, Kind.LIVE)

private data class SearchRowGroup(val rows: List<List<Title>>, val cardWidth: Dp)

internal fun shouldShowSearchFilterTabs(query: String, hasResults: Boolean): Boolean =
    query.isNotBlank() && hasResults

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SearchScreen(model: AfterglowViewModel) {
    var editing by remember { mutableStateOf(false) }
    var sawKeyboard by remember { mutableStateOf(false) }
    var draft by remember(editing) { mutableStateOf(TextFieldValue(model.query, TextRange(model.query.length))) }
    val field = rememberEditorFocus(editing)
    val editor = remember { FocusRequester() }
    val firstResult = remember { FocusRequester() }
    val filters = remember { List(SearchKinds.size + 1) { FocusRequester() } }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val visibleKinds = SearchKinds.getOrNull(filter - 1)?.let(::listOf) ?: SearchKinds
    val grid = rememberLazyListState()
    val keyboard = LocalSoftwareKeyboardController.current
    val imeVisible = WindowInsets.isImeVisible
    val hasResults = shouldShowSearchFilterTabs(model.query, model.results.isNotEmpty())
    val results = remember(model.results, filter) {
        model.results.filter { it.kind in visibleKinds }.groupBy(Title::kind)
    }
    val firstKind = visibleKinds.firstOrNull(results::containsKey)
    val favorites = remember(model.favorites) { model.favorites.mapTo(hashSetOf(), Title::key) }
    val feedback = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(model.query) {
        if (model.query.isBlank()) filter = 0
    }

    LaunchedEffect(editing) {
        if (editing) {
            grid.requestScrollToItem(0)
            withFrameNanos { }
            editor.requestFocus()
            keyboard?.show()
        }
    }
    LaunchedEffect(editing, imeVisible) {
        if (!editing) sawKeyboard = false
        else if (imeVisible) sawKeyboard = true
        else if (sawKeyboard) {
            delay(180)
            grid.requestScrollToItem(0)
            editing = false
            if (draft.text.isNotBlank()) model.addRecentSearch(draft.text)
        }
    }
    BackHandler(editing && !imeVisible) { editing = false }

    BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
        val gap = 16.dp
        val gridWidth = (maxWidth - BrowseRail * 2).coerceAtLeast(1.dp)
        val chunkedResults = remember(results, gridWidth, gap, visibleKinds) {
            visibleKinds.associateWith { kind ->
                val matches = results[kind].orEmpty()
                val minWidth = if (kind == Kind.LIVE) 142.dp else 104.dp
                val columns = ((gridWidth + gap) / (minWidth + gap)).toInt().coerceAtLeast(1)
                val cardWidth = (gridWidth - gap * (columns - 1)) / columns
                SearchRowGroup(matches.chunked(columns), cardWidth)
            }
        }
        Column(Modifier.fillMaxSize().padding(top = 79.dp)) {
            Row(Modifier.padding(horizontal = BrowseRail).widthIn(max = 730.dp).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (editing) {
                    OutlinedTextField(
                        value = draft, onValueChange = {
                            draft = it
                            model.search(it.text)
                        },
                        modifier = Modifier.weight(1f).focusRequester(editor)
                            .semantics { contentDescription = "Search your library" },
                        singleLine = true, shape = RoundedCornerShape(28.dp),
                        placeholder = { Text("Movies, series, or live channels", color = Fog) },
                        leadingIcon = { Glyph(TvGlyph.SEARCH, Porcelain, Modifier.size(23.dp)) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = {
                            keyboard?.hide()
                            grid.requestScrollToItem(0)
                            editing = false
                            model.addRecentSearch(draft.text)
                        })
                    )
                } else {
                    RemoteButton(
                        "search/input", Modifier.weight(1f).focusRequester(field)
                            .focusProperties {
                                if (hasResults) down = filters[filter]
                                else if (firstKind != null) down = firstResult
                            }
                            .semantics {
                                contentDescription = if (model.query.isBlank()) "Search your library"
                                else "Edit search for ${model.query}"
                            },
                        preferred = true, radius = 28, onClick = { editing = true }
                    ) { focused ->
                        val tint = if (focused) Ink else Porcelain
                        Row(Modifier.fillMaxWidth().height(56.dp)
                            .background(if (focused) Porcelain else Slate).padding(horizontal = 17.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                            Glyph(TvGlyph.SEARCH, if (focused) Ink else Porcelain, Modifier.size(23.dp))
                            Text(model.query.ifBlank { "Movies, series, or live channels" }, Modifier.weight(1f),
                                color = if (model.query.isBlank() && !focused) Fog else tint, fontSize = 17.sp,
                                lineHeight = 22.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (model.query.isNotEmpty()) {
                    IconAction(TvGlyph.CLOSE, "Clear search", "search/clear") {
                        if (editing) {
                            editor.requestFocus()
                            draft = TextFieldValue()
                        } else field.requestFocus()
                        model.search("")
                    }
                }
            }
            if (hasResults) {
                Row(Modifier.padding(start = BrowseRail, end = BrowseRail, top = 8.dp).focusGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("All", "Movies", "Series", "Channels").forEachIndexed { index, label ->
                        val selectedFilter = filter == index
                        RemoteButton("search/filter/$index", Modifier.focusRequester(filters[index])
                            .focusProperties {
                                up = if (editing) editor else field
                                if (firstKind != null && grid.firstVisibleItemIndex == 0) down = firstResult
                            }.semantics { selected = selectedFilter }, radius = 18, onClick = {
                                if (filter != index) {
                                    filter = index
                                    grid.requestScrollToItem(0)
                                }
                            }) { focused ->
                            Text(label, Modifier.background(if (focused || selectedFilter) Porcelain else Slate)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                                color = if (focused || selectedFilter) Ink else Fog,
                                fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
            LazyColumn(
                modifier = Modifier.weight(1f), state = grid,
                contentPadding = PaddingValues(start = BrowseRail, end = BrowseRail, top = gap, bottom = 56.dp),
                verticalArrangement = Arrangement.spacedBy(gap)
            ) {
                when {
                    model.query.isBlank() -> {
                        if (model.recentSearches.isNotEmpty()) {
                            item("recent-searches-header") {
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Glyph(TvGlyph.CLOCK, Fog, Modifier.size(18.dp))
                                        Heading("Recent searches", size = 18)
                                    }
                                    Action("Clear history", TvGlyph.TRASH, "search/clear-history") {
                                        model.clearRecentSearches()
                                    }
                                }
                            }
                            item("recent-searches-list") {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth().focusGroup(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    model.recentSearches.forEachIndexed { index, term ->
                                        RemoteButton(
                                            "search/recent/$index",
                                            radius = 18,
                                            onClick = {
                                                draft = TextFieldValue(term, TextRange(term.length))
                                                editing = false
                                                keyboard?.hide()
                                                model.search(term)
                                            }
                                        ) { focused ->
                                            Row(
                                                Modifier.background(if (focused) Porcelain else Slate, RoundedCornerShape(18.dp))
                                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                                            ) {
                                                Glyph(TvGlyph.CLOCK, if (focused) Ink else Fog, Modifier.size(15.dp))
                                                Text(term, color = if (focused) Ink else Porcelain, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            item("hint") {
                                Muted("Search across your IPTV playlist and add-ons.")
                            }
                        }
                    }
                    results.isNotEmpty() -> if (!editing) item("favorites-hint") {
                        Muted("Hold Select on a result to add or remove it from favorites.")
                    }
                    model.searching -> item("searching") {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = Porcelain, strokeWidth = 2.dp)
                            Muted("Searching your sources…")
                        }
                    }
                    else -> item("no-results") {
                        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            Heading("No results", size = 21)
                            Muted("Try another name for “${model.query.trim()}”.")
                        }
                    }
                }
                model.notice?.let { message -> item("notice") { Muted(message) } }

                for (kind in visibleKinds) {
                    val group = chunkedResults[kind] ?: continue
                    if (group.rows.isEmpty()) continue
                    item("header/$kind") {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Glyph(kind.glyph, Fog, Modifier.size(18.dp))
                            Heading(kind.label, size = 19)
                        }
                    }
                    itemsIndexed(group.rows, key = { index, _ -> "search/$kind/$index" }) { index, row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                            for ((column, title) in row.withIndex()) key(title.key) {
                                val focus = if (kind == firstKind && index == 0 && column == 0)
                                    Modifier.focusRequester(firstResult).focusProperties {
                                        up = if (hasResults) filters[filter] else if (editing) editor else field
                                    } else Modifier
                                val favorite = FavoriteAction(title.key in favorites) {
                                    model.toggleFavorite(title) { added ->
                                        feedback.currentSnackbarData?.dismiss()
                                        scope.launch {
                                            feedback.showSnackbar(if (added) "Added to favorites" else "Removed from favorites")
                                        }
                                    }
                                }
                                if (kind == Kind.LIVE) {
                                    ChannelCard(title, "search/${title.key}", group.cardWidth, favorite = favorite,
                                        modifier = focus) {
                                        if (model.query.isNotBlank()) model.addRecentSearch(model.query)
                                        model.open(title)
                                    }
                                } else {
                                    PortraitCard(title, "search/${title.key}", group.cardWidth, rank = null,
                                        preferred = false, favorite = favorite,
                                        height = group.cardWidth * (if (editing) .76f else 1.5f), modifier = focus) {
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
        SnackbarHost(feedback, Modifier.align(Alignment.BottomCenter)
            .padding(horizontal = BrowseRail, vertical = 12.dp).widthIn(max = 340.dp))
    }
}
