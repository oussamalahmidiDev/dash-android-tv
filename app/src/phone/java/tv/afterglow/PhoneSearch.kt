package tv.afterglow

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private data class PhoneSearchRowGroup(val rows: List<List<Title>>, val cardWidth: Dp)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SearchScreen(model: AfterglowViewModel) {
    var draft by remember(model.query) {
        mutableStateOf(TextFieldValue(model.query, TextRange(model.query.length)))
    }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val visibleKinds = SearchKinds.getOrNull(filter - 1)?.let(::listOf) ?: SearchKinds
    val listState = rememberLazyListState()
    val keyboard = LocalSoftwareKeyboardController.current
    val hasResults = shouldShowSearchFilterTabs(model.query, model.results.isNotEmpty())
    val results = remember(model.results, filter) {
        model.results.filter { it.kind in visibleKinds }.groupBy(Title::kind)
    }
    val favorites = remember(model.favorites) { model.favorites.mapTo(hashSetOf(), Title::key) }
    val feedback = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val bottomPadding = LocalBottomChromePadding.current

    LaunchedEffect(model.query) {
        if (model.query.isBlank()) filter = 0
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(BrowseBackground).imePadding()) {
        val gap = 12.dp
        val gridWidth = (maxWidth - PhoneMargin * 2).coerceAtLeast(1.dp)
        val chunkedResults = remember(results, gridWidth, gap, visibleKinds) {
            visibleKinds.associateWith { kind ->
                val matches = results[kind].orEmpty()
                val columns = if (kind == Kind.LIVE) {
                    if (gridWidth >= 520.dp) 2 else 1
                } else {
                    ((gridWidth + gap) / (104.dp + gap)).toInt().coerceAtLeast(3)
                }
                val cardWidth = (gridWidth - gap * (columns - 1)) / columns
                PhoneSearchRowGroup(matches.chunked(columns), cardWidth)
            }
        }

        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(top = 68.dp)
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = {
                    draft = it
                    model.search(it.text)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = PhoneMargin)
                    .semantics { contentDescription = "Search your library" },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                placeholder = { Text("Movies, series, or live channels", color = Fog, fontSize = 14.sp) },
                leadingIcon = { Glyph(TvGlyph.SEARCH, Porcelain, Modifier.size(20.dp)) },
                trailingIcon = {
                    if (draft.text.isNotEmpty()) {
                        IconButton(onClick = {
                            draft = TextFieldValue()
                            model.search("")
                        }) {
                            Glyph(TvGlyph.CLOSE, Fog, Modifier.size(18.dp))
                        }
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Slate,
                    unfocusedContainerColor = Slate,
                    focusedBorderColor = Porcelain.copy(alpha = 0.45f),
                    unfocusedBorderColor = Color.White.copy(alpha = 0.12f),
                    focusedTextColor = Porcelain,
                    unfocusedTextColor = Porcelain,
                    cursorColor = Porcelain
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    keyboard?.hide()
                    scope.launch { listState.scrollToItem(0) }
                    if (draft.text.isNotBlank()) model.addRecentSearch(draft.text)
                })
            )

            if (hasResults) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = PhoneMargin, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val labels = listOf("All", "Movies", "Series", "Channels")
                    itemsIndexed(labels) { index, label ->
                        val selectedFilter = filter == index
                        Surface(
                            onClick = {
                                if (filter != index) {
                                    filter = index
                                    scope.launch { listState.scrollToItem(0) }
                                }
                            },
                            modifier = Modifier.semantics { selected = selectedFilter },
                            shape = RoundedCornerShape(18.dp),
                            color = if (selectedFilter) Porcelain else Slate,
                            border = if (selectedFilter) null else BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
                        ) {
                            Text(
                                label,
                                color = if (selectedFilter) Ink else Fog,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                state = listState,
                contentPadding = PaddingValues(
                    start = PhoneMargin,
                    end = PhoneMargin,
                    top = if (hasResults) 4.dp else 14.dp,
                    bottom = bottomPadding
                ),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                when {
                    model.query.isBlank() -> {
                        if (model.recentSearches.isNotEmpty()) {
                            item("recent-searches-header") {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Glyph(TvGlyph.CLOCK, Fog, Modifier.size(18.dp))
                                        Heading("Recent searches", size = 18)
                                    }
                                    PhoneAction("Clear", TvGlyph.TRASH) {
                                        model.clearRecentSearches()
                                    }
                                }
                            }
                            item("recent-searches-list") {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    model.recentSearches.forEach { term ->
                                        Surface(
                                            onClick = {
                                                draft = TextFieldValue(term, TextRange(term.length))
                                                keyboard?.hide()
                                                model.search(term)
                                            },
                                            shape = RoundedCornerShape(18.dp),
                                            color = Slate,
                                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
                                        ) {
                                            Row(
                                                Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                                            ) {
                                                Glyph(TvGlyph.CLOCK, Fog, Modifier.size(15.dp))
                                                Text(term, color = Porcelain, fontSize = 13.sp, fontWeight = FontWeight.Medium)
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
                    results.isNotEmpty() -> item("favorites-hint") {
                        Muted("Long-press a result to add or remove it from favorites.", size = 12)
                    }
                    model.searching -> item("searching") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = Porcelain, strokeWidth = 2.dp)
                            Muted("Searching your sources…")
                        }
                    }
                    else -> item("no-results") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Heading("No results", size = 20)
                            Muted("Try another name for “${model.query.trim()}”.")
                        }
                    }
                }

                model.notice?.let { message -> item("notice") { Muted(message) } }

                for (kind in visibleKinds) {
                    val group = chunkedResults[kind] ?: continue
                    if (group.rows.isEmpty()) continue
                    item("header/$kind") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Glyph(kind.glyph, Fog, Modifier.size(18.dp))
                            Heading(kind.label, size = 18)
                        }
                    }
                    itemsIndexed(group.rows, key = { index, _ -> "search/$kind/$index" }) { _, row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                            for (title in row) key(title.key) {
                                val favorite = FavoriteAction(title.key in favorites) {
                                    model.toggleFavorite(title) { added ->
                                        feedback.currentSnackbarData?.dismiss()
                                        scope.launch {
                                            feedback.showSnackbar(if (added) "Added to favorites" else "Removed from favorites")
                                        }
                                    }
                                }
                                if (kind == Kind.LIVE) {
                                    ChannelCard(title, group.cardWidth, favorite = favorite) {
                                        if (model.query.isNotBlank()) model.addRecentSearch(model.query)
                                        model.open(title)
                                    }
                                } else {
                                    val latest = model.latestTitleProgress(title)
                                    val dlState = if (title.kind == Kind.MOVIE) model.downloads.state(title, null) else null
                                    PortraitCard(
                                        title = title,
                                        width = group.cardWidth,
                                        rank = null,
                                        favorite = favorite,
                                        watched = latest?.isWatched == true,
                                        downloadState = dlState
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

        SnackbarHost(
            feedback,
            Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = PhoneMargin)
                .padding(bottom = bottomPadding)
                .widthIn(max = 360.dp)
        )
    }
}
