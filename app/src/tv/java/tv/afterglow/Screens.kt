package tv.afterglow

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun LiveScreen(model: AfterglowViewModel) {
    val local = model.local
    val channels = remember(local) { local.liveTitles }
    val groups = remember(channels) { channels.map(Title::group).distinct() }
    val favoriteKeys = remember(model.favorites) { model.favorites.filter { it.kind == Kind.LIVE }.mapTo(hashSetOf(), Title::key) }
    val selected = model.liveGroup
    val visible = remember(channels, selected, favoriteKeys) {
        when (selected) {
            null -> channels
            FAVORITES_GROUP -> channels.filter { it.key in favoriteKeys }
            else -> channels.filter { it.group == selected }
        }
    }
    val resultFocus = remember { FocusRequester() }
    val categoryFocus = remember { FocusRequester() }
    val backToCategories = Modifier.onPreviewKeyEvent { event ->
        event.key == Key.DirectionUp && event.type == KeyEventType.KeyDown && categoryFocus.tryFocus()
    }
    val resultState = rememberLazyListState()
    var openGroup by remember { mutableIntStateOf(0) }
    LaunchedEffect(openGroup) {
        if (openGroup != 0) {
            resultState.scrollToItem(0)
            withFrameNanos { }
            resultFocus.tryFocus()
        }
    }
    fun enterGroup(group: String?) {
        model.group(group)
        openGroup++
    }

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(30_000)
        }
    }
    Column(Modifier.fillMaxSize().padding(top = 77.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Column(Modifier.padding(horizontal = Rail)) {
            Heading("Live TV", size = 38)
            Muted("Your channels, now and next.")
        }
        if (channels.isEmpty()) {
            Column(Modifier.padding(horizontal = Rail), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Muted(when {
                    !local.hasPlaylists -> "Add an IPTV playlist to tune live channels."
                    local.activeFeeds.isEmpty() -> "Enable an IPTV playlist in Settings to see channels here."
                    else -> "Set at least one playlist group to Live TV to see channels here."
                })
                Action("Open Settings", TvGlyph.SETTINGS, preferred = true, primary = true) { model.go(Tab.SETTINGS) }
            }
        } else {
            LazyRow(
                Modifier.focusRequester(categoryFocus).focusRestorer().onRemoteDown { resultFocus.tryFocus() },
                horizontalArrangement = Arrangement.spacedBy(9.dp),
                contentPadding = PaddingValues(horizontal = Rail, vertical = 7.dp)
            ) {
                item {
                    Action("All channels", TvGlyph.GRID, "live/all", preferred = true, primary = selected == null) {
                        enterGroup(null)
                    }
                }
                item {
                    Action("Favorites", TvGlyph.STAR, "live/favs", primary = selected == FAVORITES_GROUP) {
                        enterGroup(FAVORITES_GROUP)
                    }
                }
                items(groups, key = { it }) { group ->
                    Action(group, TvGlyph.FOLDER, "live/group/$group", primary = selected == group) { enterGroup(group) }
                }
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth().focusRequester(resultFocus).focusGroup(),
                state = resultState,
                contentPadding = PaddingValues(start = Rail, end = Rail, bottom = 56.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                item("columns") {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                        Muted("Channel", Modifier.weight(.32f), size = 13)
                        Muted("On now", Modifier.weight(.36f), size = 13)
                        Muted("Up next", Modifier.weight(.32f), size = 13)
                        Spacer(Modifier.width(65.dp))
                    }
                }
                if (visible.isEmpty()) item {
                    Column(backToCategories, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Muted("Add a channel to Favorites using the star beside it.")
                        Action("Browse all channels", TvGlyph.GRID, "live/browse-all") { enterGroup(null) }
                    }
                }
                items(visible, key = Title::key, contentType = { "channel" }) { channel ->
                    val entry = local.entryIndex[channel.id.removePrefix("iptv:")]
                    val guide = local.schedule[entry?.channelId].orEmpty()
                    val current = guide.lastOrNull { it.start <= now && it.end > now }
                    val next = guide.firstOrNull { it.start > now }
                    val favorite = channel.key in favoriteKeys
                    val back = if (channel == visible.firstOrNull()) backToCategories else Modifier
                    Row(Modifier.fillMaxWidth().then(back), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RemoteButton(
                            "live/channel/${channel.key}",
                            Modifier.weight(1f),
                            focusBorderColor = Porcelain.copy(alpha = 0.85f),
                            onClick = { model.open(channel) }
                        ) {
                            Row(Modifier.fillMaxWidth().background(Slate).padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Row(Modifier.weight(.32f).padding(end = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (channel.poster.isNotBlank()) {
                                        Artwork(channel.poster, channel.allowHttp, Modifier.size(37.dp, 25.dp),
                                            androidx.compose.ui.layout.ContentScale.Fit)
                                    }
                                    if (channel.poster.isBlank()) Glyph(TvGlyph.LIVE, Fog, Modifier.size(22.dp))
                                    Text(channel.name, fontSize = 14.sp, color = Porcelain, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                                }
                                Programme(current, "No programme listed", Modifier.weight(.36f).padding(end = 9.dp))
                                Programme(next, "—", Modifier.weight(.32f).padding(end = 9.dp))
                                Glyph(TvGlyph.PLAY, Porcelain, Modifier.size(18.dp))
                            }
                        }
                        IconAction(
                            if (favorite) TvGlyph.STAR_FILLED else TvGlyph.STAR,
                            if (favorite) "Remove ${channel.name} from favorites" else "Add ${channel.name} to favorites",
                            "live/favorite/${channel.key}"
                        ) { model.toggleFavorite(channel) }
                    }
                }
            }
        }
    }
}

private val guideClock = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
private val defaultZoneId: ZoneId by lazy { ZoneId.systemDefault() }

@Composable
private fun Programme(program: Program?, fallback: String, modifier: Modifier) {
    Column(modifier) {
        Text(program?.title ?: fallback, color = if (program == null) Fog else Porcelain,
            fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (program != null) {
            val from = guideClock.format(Instant.ofEpochMilli(program.start).atZone(defaultZoneId))
            val to = guideClock.format(Instant.ofEpochMilli(program.end).atZone(defaultZoneId))
            Muted("$from – $to", size = 10, maxLines = 1)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsScreen(
    model: AfterglowViewModel, initialSection: SettingsSection = SettingsSection.IPTV, returnToSources: (() -> Unit)? = null
) {
    var sectionLabel by rememberSaveable { mutableStateOf(initialSection.label) }
    val section = SettingsSection.entries.firstOrNull { it.label == sectionLabel } ?: SettingsSection.IPTV
    var enterSection by remember { mutableStateOf(false) }
    val sectionEntry = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    var playlistUrl by remember { mutableStateOf("") }
    var guideUrl by remember { mutableStateOf("") }
    var playlistHttp by rememberSaveable { mutableStateOf(false) }
    var editingPlaylist by remember { mutableStateOf<Playlist?>(null) }
    var confirmRemovePlaylistKey by remember { mutableStateOf<String?>(null) }
    var addonUrl by remember { mutableStateOf("") }
    var addonHttp by rememberSaveable { mutableStateOf(false) }
    var editingAddon by remember { mutableStateOf<Addon?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    var resetFailed by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val status = model.settingsStatus?.takeIf { it.section == section || it.phase == StatusPhase.WORKING }
    val openSection: (SettingsSection) -> Unit = {
        sectionLabel = it.label
        confirm = false
        enterSection = true
    }
    LaunchedEffect(section, enterSection) {
        if (enterSection) {
            withFrameNanos { }
            sectionEntry.tryFocus()
            enterSection = false
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = listState,
            contentPadding = PaddingValues(start = Rail, end = Rail, top = if (returnToSources == null) 77.dp else 25.dp,
            bottom = if (status == null) 56.dp else 96.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp)) {
            item {
                if (returnToSources != null) {
                    IconAction(TvGlyph.BACK, "Back to sources", "settings/back-to-sources", onClick = returnToSources)
                    Spacer(Modifier.height(10.dp))
                }
                Heading("Settings", size = 38)
                Muted("Manage the sources and playback on this TV.")
            }
            item("sections") {
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp), modifier = Modifier.focusGroup()) {
                    val sections = if (returnToSources == null) SettingsSection.entries else listOf(initialSection)
                    for (page in sections) {
                        Box(Modifier.onRemoteDown { openSection(page); true }) {
                            val icon = when (page) {
                                SettingsSection.IPTV -> TvGlyph.LIVE
                                SettingsSection.ADDONS -> TvGlyph.LINK
                                SettingsSection.PLAYBACK -> TvGlyph.PLAY
                            }
                            Action(page.label, icon, "settings/${page.label}", preferred = page == initialSection,
                                primary = section == page) { openSection(page) }
                        }
                    }
                }
            }
            if (status == null && (model.busy || model.notice != null)) item("notice") {
                Muted(if (model.busy) "Working…" else model.notice.orEmpty())
            }
            when (section) {
                SettingsSection.IPTV -> {
                    val isEditingPlaylist = editingPlaylist != null
                    val feeds = model.local.feeds
                    item("iptv-title") {
                        Heading(if (isEditingPlaylist) "Edit IPTV playlist" else "IPTV playlists", size = 23)
                        Muted(when {
                            isEditingPlaylist -> "Update the playlist URL, XMLTV guide URL, or connection security for ${editingPlaylist?.displayName.orEmpty()}."
                            feeds.isEmpty() -> "Add one or more M3U playlist URLs and optional XMLTV guides. Multiple playlists merge automatically."
                            else -> "${model.local.entries.size} merged entries across ${model.local.activeFeeds.size} of ${feeds.size} ${if (feeds.size == 1) "playlist" else "playlists"}. Add another URL below to merge more channels."
                        })
                    }
                    item("iptv-fields") {
                        Row(Modifier.focusRequester(sectionEntry), horizontalArrangement = Arrangement.spacedBy(15.dp)) {
                            TvField(playlistUrl, { playlistUrl = it }, "M3U playlist URL", "settings/m3u",
                                Modifier.weight(1f), url = true)
                            TvField(guideUrl, { guideUrl = it }, "XMLTV guide URL (optional)", "settings/xmltv",
                                Modifier.weight(1f), url = true)
                        }
                    }
                    item("iptv-controls") {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Action(if (playlistHttp) "HTTP allowed" else "HTTPS only",
                                if (playlistHttp) TvGlyph.UNLOCK else TvGlyph.LOCK, "settings/m3u-http", enabled = !model.busy) {
                                playlistHttp = !playlistHttp
                            }
                            Action(if (isEditingPlaylist) "Save" else "Add playlist",
                                if (isEditingPlaylist) TvGlyph.CHECK else TvGlyph.DOWNLOAD, "settings/m3u-import",
                                enabled = !model.busy && playlistUrl.isNotBlank(), primary = true) {
                                keyboard?.hide()
                                val current = editingPlaylist
                                model.importPlaylist(playlistUrl, guideUrl, playlistHttp, showGroups = false, editing = current) {
                                    editingPlaylist = null
                                    playlistUrl = ""
                                    guideUrl = ""
                                    playlistHttp = false
                                    confirmRemovePlaylistKey = null
                                }
                            }
                            if (isEditingPlaylist) {
                                Action("Cancel", TvGlyph.CLOSE, "settings/m3u-cancel-edit", enabled = !model.busy) {
                                    editingPlaylist = null
                                    playlistUrl = ""
                                    guideUrl = ""
                                    playlistHttp = false
                                }
                            }
                        }
                    }
                    if (feeds.isNotEmpty()) {
                        item("iptv-actions") {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Action("Classify groups", TvGlyph.GRID, "settings/classify", enabled = !model.busy) { model.showGroups(true) }
                                Action("Refresh all", TvGlyph.RETRY, "settings/m3u-refresh-all",
                                    enabled = !model.busy && model.local.activeFeeds.isNotEmpty(), onClick = model::refreshAllPlaylists)
                            }
                        }
                        items(feeds, key = { it.playlist.key }) { feed ->
                            val pl = feed.playlist
                            val confirming = confirmRemovePlaylistKey == pl.key
                            Row(Modifier.fillMaxWidth().background(Slate).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(pl.displayName, color = if (pl.enabled) Porcelain else Fog, fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        if (!pl.enabled) {
                                            Text("(Disabled)", color = Fog, fontSize = 12.sp)
                                        }
                                    }
                                    val guideSuffix = if (pl.guide.isNotBlank()) "  /  EPG (${feed.guide.size})" else ""
                                    Muted("${feed.entries.size} entries  /  ${if (pl.allowHttp) "HTTP allowed" else "HTTPS only"}$guideSuffix", size = 12)
                                    Muted(pl.url, size = 11, maxLines = 1)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Action(if (pl.enabled) "Disable" else "Enable",
                                        if (pl.enabled) TvGlyph.LOCK else TvGlyph.UNLOCK,
                                        "settings/playlist-toggle/${pl.key}", enabled = !model.busy) {
                                        confirmRemovePlaylistKey = null
                                        model.togglePlaylist(pl)
                                    }
                                    Action("Refresh", TvGlyph.RETRY, "settings/playlist-refresh/${pl.key}", enabled = !model.busy) {
                                        confirmRemovePlaylistKey = null
                                        model.refreshPlaylist(pl)
                                    }
                                    Action("Edit", TvGlyph.EDIT, "settings/playlist-edit/${pl.key}", enabled = !model.busy) {
                                        confirmRemovePlaylistKey = null
                                        editingPlaylist = pl
                                        playlistUrl = pl.url
                                        guideUrl = pl.guide
                                        playlistHttp = pl.allowHttp
                                        coroutineScope.launch {
                                            listState.animateScrollToItem(0)
                                            withFrameNanos { }
                                            sectionEntry.tryFocus()
                                        }
                                    }
                                    Action(if (confirming) "Confirm" else "Remove", TvGlyph.TRASH,
                                        "settings/playlist-remove/${pl.key}", enabled = !model.busy) {
                                        if (confirming) {
                                            if (editingPlaylist?.key == pl.key) {
                                                editingPlaylist = null
                                                playlistUrl = ""
                                                guideUrl = ""
                                                playlistHttp = false
                                            }
                                            confirmRemovePlaylistKey = null
                                            model.removePlaylist(pl)
                                        } else {
                                            confirmRemovePlaylistKey = pl.key
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                SettingsSection.ADDONS -> {
                    val isEditing = editingAddon != null
                    item("addons-title") {
                        Heading(if (isEditing) "Edit add-on" else "Add-ons", size = 23)
                        Muted(if (isEditing) "Update the manifest URL or connection security for ${editingAddon?.name.orEmpty()}."
                              else "Add an add-on using the URL to its manifest.json.")
                    }
                    item("addons-controls") {
                        Row(Modifier.focusRequester(sectionEntry), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            TvField(addonUrl, { addonUrl = it }, "Manifest URL", "settings/manifest", Modifier.weight(1f), url = true)
                            Action(if (addonHttp) "HTTP allowed" else "HTTPS only", if (addonHttp) TvGlyph.UNLOCK else TvGlyph.LOCK, "settings/addon-http") { addonHttp = !addonHttp }
                            Action(if (isEditing) "Save" else "Install", if (isEditing) TvGlyph.CHECK else TvGlyph.DOWNLOAD,
                                "settings/install", enabled = !model.busy && addonUrl.isNotBlank(), primary = true) {
                                keyboard?.hide()
                                val current = editingAddon
                                if (current != null) {
                                    model.updateAddon(current, addonUrl, addonHttp) {
                                        editingAddon = null
                                        addonUrl = ""
                                        addonHttp = false
                                    }
                                } else {
                                    model.installAddon(addonUrl, addonHttp) {
                                        addonUrl = ""
                                        addonHttp = false
                                    }
                                }
                            }
                            if (isEditing) {
                                Action("Cancel", TvGlyph.CLOSE, "settings/addon-cancel-edit", enabled = !model.busy) {
                                    editingAddon = null
                                    addonUrl = ""
                                    addonHttp = false
                                }
                            }
                        }
                    }
                    if (model.addons.isNotEmpty()) {
                        item("addons-refresh") {
                            Action("Refresh catalogs", TvGlyph.RETRY, "settings/addon-refresh", enabled = !model.busy, onClick = model::refreshCatalogs)
                        }
                    }
                    items(model.addons, key = Addon::key) { addon ->
                        Row(Modifier.fillMaxWidth().background(Slate).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(addon.name, color = if (addon.enabled) Porcelain else Fog, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                    if (!addon.enabled) {
                                        Text("(Disabled)", color = Fog, fontSize = 12.sp)
                                    }
                                }
                                Muted("${addon.catalogs.size} catalogs  /  ${if (addon.allowHttp) "HTTP allowed" else "HTTPS only"}", size = 12)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Action(if (addon.enabled) "Disable" else "Enable",
                                    if (addon.enabled) TvGlyph.LOCK else TvGlyph.UNLOCK,
                                    "settings/addon-toggle/${addon.key}", enabled = !model.busy) {
                                    model.toggleAddon(addon)
                                }
                                Action("Edit", TvGlyph.EDIT, "settings/addon-edit/${addon.key}", enabled = !model.busy) {
                                    editingAddon = addon
                                    addonUrl = addon.url
                                    addonHttp = addon.allowHttp
                                    coroutineScope.launch {
                                        listState.animateScrollToItem(0)
                                        withFrameNanos { }
                                        sectionEntry.tryFocus()
                                    }
                                }
                                Action("Remove", TvGlyph.TRASH, "settings/addon-remove/${addon.key}", enabled = !model.busy) {
                                    if (editingAddon?.key == addon.key) {
                                        editingAddon = null
                                        addonUrl = ""
                                        addonHttp = false
                                    }
                                    model.removeAddon(addon)
                                }
                            }
                        }
                    }
                }
                SettingsSection.PLAYBACK -> {
                    item("playback-subtitles-title") {
                        Heading("Default subtitle language", size = 23)
                        Muted("Automatically enable subtitles matching this language on playback.")
                    }
                    item("playback-subtitles-actions") {
                        val subtitles = listOf("English", "Spanish", "French", "German", "Arabic", "Off")
                        FlowRow(
                            Modifier.focusRequester(sectionEntry),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            subtitles.forEach { lang ->
                                val selected = model.defaultSubtitleLanguage.equals(lang, ignoreCase = true)
                                Action(lang, if (selected) TvGlyph.CHECK else TvGlyph.SUBTITLES, "settings/subtitle/$lang",
                                    primary = selected) {
                                    model.updateDefaultSubtitleLanguage(lang)
                                }
                            }
                        }
                    }
                    item("playback-audio-lang-title") {
                        Spacer(Modifier.height(4.dp))
                        Heading("Default audio language", size = 23)
                        Muted("Automatically select an embedded audio track matching this language when available.")
                    }
                    item("playback-audio-lang-actions") {
                        val audioLangs = listOf("Auto", "English", "French", "Spanish", "German", "Arabic", "Japanese")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            audioLangs.forEach { lang ->
                                val selected = model.defaultAudioLanguage.equals(lang, ignoreCase = true)
                                Action(lang, if (selected) TvGlyph.CHECK else TvGlyph.AUDIO_TRACKS, "settings/audio-lang/$lang",
                                    primary = selected) {
                                    model.updateDefaultAudioLanguage(lang)
                                }
                            }
                        }
                    }
                    item("playback-quality-title") {
                        Spacer(Modifier.height(4.dp))
                        Heading("Preferred quality", size = 23)
                        Muted("Highlight streams matching this resolution in the source picker.")
                    }
                    item("playback-quality-actions") {
                        val qualities = listOf("4K", "1080p", "720p")
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            qualities.forEach { q ->
                                val selected = model.defaultQuality.equals(q, ignoreCase = true)
                                Action(q, if (selected) TvGlyph.CHECK else TvGlyph.MOVIES, "settings/quality/$q",
                                    primary = selected) {
                                    model.updateDefaultQuality(q)
                                }
                            }
                        }
                    }
                    item("playback-subtitle-style-title") {
                        Spacer(Modifier.height(4.dp))
                        Heading("Subtitle appearance", size = 23)
                        Muted("Adjust text size and backdrop for external subtitles.")
                    }
                    item("playback-subtitle-style-actions") {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf("Small" to 18, "Medium" to 22, "Large" to 28).forEach { (label, sizeSp) ->
                                val selected = model.subtitleFontSize == sizeSp
                                Action("Size: $label", if (selected) TvGlyph.CHECK else TvGlyph.SUBTITLES,
                                    "settings/sub-size/$sizeSp", primary = selected) {
                                    model.updateSubtitleFontSize(sizeSp)
                                }
                            }
                            listOf("Dark box" to 0.72f, "Soft box" to 0.40f, "No box" to 0f).forEach { (label, alpha) ->
                                val selected = kotlin.math.abs(model.subtitleBgAlpha - alpha) < 0.05f
                                Action(label, if (selected) TvGlyph.CHECK else TvGlyph.EYE,
                                    "settings/sub-bg/$label", primary = selected) {
                                    model.updateSubtitleBgAlpha(alpha)
                                }
                            }
                        }
                    }
                    item("audio-output-title") {
                        Spacer(Modifier.height(4.dp))
                        Heading("Audio output", size = 23)
                        Muted("Decode audio to PCM so your TV remote volume always works, or pass bitstreams directly to an AVR.")
                    }
                    item("audio-output-actions") {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Action("PCM (Volume control)", if (!model.audioPassthrough) TvGlyph.CHECK else TvGlyph.AUDIO,
                                "settings/audio-pcm", primary = !model.audioPassthrough) {
                                model.updateAudioPassthrough(false)
                            }
                            Action("AVR Passthrough", if (model.audioPassthrough) TvGlyph.CHECK else TvGlyph.AUDIO_TRACKS,
                                "settings/audio-passthrough", primary = model.audioPassthrough) {
                                model.updateAudioPassthrough(true)
                            }
                        }
                    }
                    item("auto-fallback-title") {
                        Spacer(Modifier.height(4.dp))
                        Heading("Source failover", size = 23)
                        Muted("Automatically switch to the next available source if a stream fails to start.")
                    }
                    item("auto-fallback-actions") {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Action("Manual", if (!model.autoFallbackSource) TvGlyph.CHECK else TvGlyph.GRID,
                                "settings/fallback-off", primary = !model.autoFallbackSource) {
                                model.updateAutoFallbackSource(false)
                            }
                            Action("Auto-try next source", if (model.autoFallbackSource) TvGlyph.CHECK else TvGlyph.SKIP_NEXT,
                                "settings/fallback-on", primary = model.autoFallbackSource) {
                                model.updateAutoFallbackSource(true)
                            }
                        }
                    }
                    item("p2p-copy") {
                        Spacer(Modifier.height(4.dp))
                        Heading("Peer-to-peer playback", size = 23)
                        Muted("When you play a torrent, peers can see your connection IP and receive pieces uploaded by this TV.")
                    }
                    item("p2p-actions") {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Action(when {
                                model.p2p -> "Turn off torrents"
                                confirm -> "Confirm and enable torrents"
                                else -> "Enable torrents"
                            }, TvGlyph.LINK, "settings/p2p", enabled = !model.busy, primary = true) {
                                if (model.p2p || confirm) {
                                    model.setPeerPlayback(!model.p2p)
                                    confirm = false
                                } else confirm = true
                            }
                            if (confirm) Action("Cancel", TvGlyph.CLOSE, "settings/p2p-cancel") { confirm = false }
                        }
                    }
                }
            }
            if (returnToSources == null && section == SettingsSection.PLAYBACK) item("reset") {
                Spacer(Modifier.height(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Heading("App Data", size = 20)
                    Muted("Clear DASH data on this device and start setup again.")
                    Action("Reset DASH", TvGlyph.TRASH, "settings/reset", enabled = !model.busy) {
                        resetFailed = false
                        confirmReset = true
                    }
                    if (resetFailed) Muted("Android couldn’t clear DASH data.")
                }
            }
        }
        if (confirmReset) {
            ConfirmDashAction("Reset DASH?", "This clears your sources, favorites, watch history, settings, and cache. Open DASH again to start setup.",
                "Cancel", "Reset DASH", onDismiss = { confirmReset = false }) {
                confirmReset = false
                val manager = context.getSystemService(android.app.ActivityManager::class.java)
                resetFailed = manager?.clearApplicationUserData() != true
            }
        }
        if (status != null) {
            SettingsFeedback(status, Modifier.align(Alignment.BottomCenter)
                .padding(horizontal = Rail, vertical = 16.dp))
        }
    }
}

@Composable
private fun SettingsFeedback(status: SettingsStatus, modifier: Modifier = Modifier) {
    val tint = if (status.phase == StatusPhase.ERROR) MaterialTheme.colorScheme.error else Porcelain
    Row(modifier.widthIn(max = 690.dp).fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }
        .background(Slate, RoundedCornerShape(15.dp)).padding(horizontal = 15.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        when (status.phase) {
            StatusPhase.WORKING -> CircularProgressIndicator(Modifier.size(18.dp), color = tint, strokeWidth = 2.dp)
            StatusPhase.SUCCESS -> Glyph(TvGlyph.CHECK, tint, Modifier.size(19.dp))
            StatusPhase.ERROR -> Glyph(TvGlyph.CLOSE, tint, Modifier.size(19.dp))
        }
        Text(status.message, color = if (status.phase == StatusPhase.ERROR) tint else Porcelain,
            fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
internal fun GroupsScreen(model: AfterglowViewModel) {
    val entries = remember(model.local) { model.local.entries.groupingBy(FeedEntry::group).eachCount().entries.sortedBy { it.key } }
    val groups = model.local.groups
    LazyColumn(Modifier.fillMaxSize().background(Ink), contentPadding = PaddingValues(start = Rail, top = 26.dp, end = Rail, bottom = 56.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Action("Done", TvGlyph.CHECK, "groups/done", preferred = true, primary = true) { model.showGroups(false) }
            Spacer(Modifier.height(11.dp))
            Heading("Classify playlist groups", size = 36)
            Muted("Choose where each group appears. Changes save as you go.")
        }
        model.settingsStatus?.takeIf { it.section == SettingsSection.IPTV && it.phase == StatusPhase.SUCCESS }
            ?.let { status -> item("import-status") { SettingsFeedback(status) } }
        model.notice?.let { item { Muted(it) } }
        items(entries, key = { it.key }) { entry ->
            val current = groups[entry.key] ?: Kind.LIVE
            Row(Modifier.fillMaxWidth().background(Slate).padding(13.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(entry.key, color = Porcelain, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Muted("${entry.value} entries", size = 12)
                }
                Kind.entries.forEach { kind ->
                    Action(kind.label, kind.glyph, "groups/${entry.key}/$kind", primary = current == kind) {
                        if (!model.busy) model.classify(entry.key, kind)
                    }
                }
            }
        }
    }
}

@Composable
internal fun DetailScreen(detail: Details, model: AfterglowViewModel) {
    if (detail.showSources) {
        SourcePicker(detail, model)
        return
    }
    val title = detail.title
    val favorite = model.favorites.any { it.key == title.key }
    val seasons = remember(title.episodes) { title.episodes.groupBy(Episode::season) }
    val seasonNumbers = remember(seasons) { seasons.keys.toList() }
    val seasonRowFocus = remember { FocusRequester() }
    val episodesListFocus = remember { FocusRequester() }
    var season by rememberSaveable(title.key) { mutableStateOf<Int?>(null) }
    val resume = model.continueWatching.firstOrNull { it.title.key == title.key }
    val lastPlayed = model.latestTitleProgress(title)
    val first = title.episodes.firstOrNull { (it.season ?: 1) > 0 } ?: title.episodes.firstOrNull()
    val nextUpEpisode = if (title.kind == Kind.SERIES && resume == null && lastPlayed?.isWatched == true) {
        nextEpisodeAfter(title.episodes, lastPlayed.episode)
    } else null
    val preferredEpisode = resume?.episode ?: nextUpEpisode ?: lastPlayed?.episode
    val preferredSeason = preferredEpisode?.season?.takeIf { it in seasons }
    val activeSeason = when {
        season == -1 && null in seasons -> null
        season != null && season in seasons -> season
        preferredSeason != null -> preferredSeason
        else -> seasons.keys.firstOrNull { it != null && it > 0 } ?: seasons.keys.firstOrNull()
    }
    val targetEpisode = if (title.kind == Kind.SERIES) (nextUpEpisode ?: first) else null
    val hasTargetSavedSource = model.hasSavedPlayableSource(title, targetEpisode)
    val resumeRemainingMin = resume?.duration?.takeIf { it > 0L }?.let { total ->
        ((total - resume.position).coerceAtLeast(0L) / 60_000L).takeIf { it > 0L }
    }
    val action = when {
        resume != null -> {
            val base = resume.episode?.let { ep ->
                val tag = listOfNotNull(ep.season?.let { "S$it" }, ep.number?.let { "E$it" }).joinToString(" ")
                if (tag.isNotBlank()) "Resume $tag" else "Resume ${episodeShortLabel(ep)}"
            } ?: "Resume"
            if (resumeRemainingMin != null) "$base · ${resumeRemainingMin}m left" else base
        }
        title.kind == Kind.MOVIE -> if (hasTargetSavedSource) "Play" else "Choose a source"
        nextUpEpisode != null -> "Play ${episodeShortLabel(nextUpEpisode)}"
        first != null -> "Play first episode"
        else -> null
    }
    var episodeMenuTarget by remember { mutableStateOf<Episode?>(null) }
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    var overviewHasFocus by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize().background(BrowseBackground)) {
        val series = title.kind == Kind.SERIES
        val stageHeight = (maxHeight * (if (series) .82f else 1f)).coerceAtLeast(310.dp)
        val descriptionWidth = (maxWidth * .46f).coerceAtLeast(240.dp)
        val episodeWidth = (maxWidth * .218f).coerceAtLeast(150.dp)
        val castWidth = (maxWidth * .24f).takeIf { maxWidth >= 660.dp }
        val actionsWidth = (maxWidth - (castWidth ?: 0.dp) - BrowseRail * 2).coerceAtLeast(descriptionWidth)
        SpotlightColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = if (series) 56.dp else 48.dp),
            bottomInset = 56.dp
        ) {
            item("overview") {
                Box(Modifier.fillMaxWidth().height(stageHeight).onFocusChanged { state ->
                    val isFocused = state.hasFocus
                    if (isFocused && (!overviewHasFocus || listState.firstVisibleItemScrollOffset > 0 || listState.firstVisibleItemIndex > 0)) {
                        coroutineScope.launch {
                            listState.animateScrollToItem(0, 0)
                        }
                    }
                    overviewHasFocus = isFocused
                }) {
                    SpotlightBackdrop(title, BrowseBackground)
                    IconAction(TvGlyph.BACK, "Back", "detail/back",
                        Modifier.align(Alignment.TopStart).padding(start = BrowseRail, top = 21.dp),
                        preferred = action == null, onClick = model::backFromDetails)
                    Column(Modifier.align(Alignment.BottomStart).padding(start = BrowseRail, bottom = if (series) 32.dp else 48.dp)
                        .widthIn(max = actionsWidth),
                        verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        SpotlightTitle(title, compact = stageHeight < 370.dp)
                        SpotlightMetadata(title)
                        if (title.description.isNotBlank()) {
                            Box(Modifier.width(descriptionWidth)) {
                                Muted(title.description, size = 15, maxLines = 4)
                            }
                        }
                        Row(
                            Modifier.padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (resume != null) {
                                ExpandingIconAction(TvGlyph.PLAY, action ?: "Resume", "detail/resume", preferred = true) {
                                    model.resumePlayback(title, resume, fromBeginning = false)
                                }
                                ExpandingIconAction(TvGlyph.RETRY, "Start from beginning", "detail/restart") {
                                    model.resumePlayback(title, resume, fromBeginning = true)
                                }
                                ExpandingIconAction(TvGlyph.GRID, "Start with different source", "detail/sources") {
                                    model.pickSources(resume.episode)
                                }
                            } else if (action != null) {
                                ExpandingIconAction(TvGlyph.PLAY, action, "detail/watch", preferred = true) {
                                    model.playOrPickSources(title, targetEpisode)
                                }
                                if (hasTargetSavedSource) {
                                    ExpandingIconAction(TvGlyph.GRID, "Start with different source", "detail/sources") {
                                        model.pickSources(targetEpisode)
                                    }
                                }
                            }
                            SpotlightFavorite(favorite, "detail/favorite") { model.toggleFavorite(title) }
                        }
                    }
                    if (title.cast.isNotEmpty() && castWidth != null) {
                        Column(Modifier.align(Alignment.BottomEnd).padding(end = BrowseRail, bottom = if (series) 36.dp else 48.dp)
                            .width(castWidth), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Starring", color = Porcelain, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Muted(title.cast.take(3).joinToString(", "), size = 13, maxLines = 2)
                        }
                    }
                }
            }
            if (series) {
                item("seasons-and-episodes") {
                    Column {
                        if (seasons.isEmpty()) {
                            Column(Modifier.padding(horizontal = BrowseRail, vertical = 12.dp)) {
                                Heading("Episodes", size = 21)
                                Muted(if (detail.loading) "Loading episodes…" else "This add-on hasn’t supplied episodes.")
                            }
                        } else if (seasons.size == 1) {
                            Heading(seasonLabel(activeSeason), Modifier.padding(start = BrowseRail, top = 12.dp), size = 22)
                        } else {
                            LazyRow(
                                Modifier.focusRequester(seasonRowFocus).focusRestorer().focusGroup(),
                                contentPadding = PaddingValues(horizontal = BrowseRail, vertical = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(seasonNumbers, key = { it ?: -1 }) { number ->
                                    val isSelected = number == activeSeason
                                    Box(Modifier.onRemoteDown { episodesListFocus.tryFocus() }) {
                                        RemoteButton(
                                            id = "detail/season/$number",
                                            radius = 20,
                                            onClick = { season = number ?: -1 }
                                        ) { focused ->
                                            val active = focused || isSelected
                                            Text(
                                                seasonLabel(number),
                                                color = if (active) Ink else Porcelain,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier
                                                    .background(if (active) Porcelain else Slate, RoundedCornerShape(20.dp))
                                                    .padding(horizontal = 16.dp, vertical = 8.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        val episodes = seasons[activeSeason].orEmpty()
                        if (episodes.isNotEmpty()) key(activeSeason) {
                            val initialEpisodeIndex = remember(episodes, preferredEpisode?.id) {
                                val target = preferredEpisode ?: return@remember 0
                                val idx = episodes.indexOfFirst {
                                    it.id == target.id || (target.season != null && target.number != null &&
                                        it.season == target.season && it.number == target.number)
                                }
                                idx.coerceAtLeast(0)
                            }
                            val episodesRowState = rememberLazyListState(initialFirstVisibleItemIndex = initialEpisodeIndex)
                            ShelfStrip(14.dp, Modifier.focusRequester(episodesListFocus).focusRestorer(), state = episodesRowState) {
                                items(episodes, key = Episode::id, contentType = { "episode" }) { episode ->
                                    EpisodeCard(
                                        title, episode, episodeWidth,
                                        model.getResume(title, episode),
                                        Modifier.focusProperties { if (seasons.size > 1) up = seasonRowFocus },
                                        onLongPress = { episodeMenuTarget = episode }
                                    ) {
                                        model.playOrPickSources(title, episode)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        episodeMenuTarget?.let { ep ->
            val epResume = model.getResume(title, ep)
            CardActionMenu(
                title = title,
                episode = ep,
                resume = epResume,
                isFavorite = favorite,
                inContinueWatching = false,
                onPlay = {
                    episodeMenuTarget = null
                    model.playOrPickSources(title, ep)
                },
                onPlayFromBeginning = {
                    episodeMenuTarget = null
                    model.playOrPickSources(title, ep, fromBeginning = true)
                },
                onChooseSource = {
                    episodeMenuTarget = null
                    model.pickSources(ep)
                },
                onToggleFavorite = null,
                onToggleWatched = {
                    episodeMenuTarget = null
                    if (epResume?.isWatched == true) model.markUnwatched(title, ep)
                    else model.markWatched(title, ep)
                },
                onRemoveContinue = null,
                onDismiss = { episodeMenuTarget = null }
            )
        }
    }
}

@Composable
private fun EpisodeCard(
    title: Title, episode: Episode, width: androidx.compose.ui.unit.Dp, resume: Resume?,
    modifier: Modifier = Modifier, onLongPress: (() -> Unit)? = null, open: () -> Unit
) {
    RemoteButton("detail/episode/${episode.id}", modifier.width(width), radius = 13,
        focusBorderColor = Porcelain.copy(alpha = 0.85f),
        onLongClick = onLongPress, onLongClickLabel = "Episode options", onClick = open) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).background(Slate)) {
            val thumb = episode.thumbnail.ifBlank { title.backdrop }
            if (thumb.isBlank()) Prism(Modifier.matchParentSize())
            else Artwork(thumb, title.allowHttp, Modifier.matchParentSize())
            Box(Modifier.matchParentSize().background(EpisodeCardGradient))
            if (resume?.isWatched == true) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(8.dp).size(22.dp)
                        .background(Ink.copy(alpha = 0.88f), CircleShape)
                        .border(1.dp, Porcelain.copy(alpha = 0.35f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Glyph(TvGlyph.CHECK, Porcelain, Modifier.size(13.dp))
                }
            }
            Column(
                Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        val label = episode.number?.let { "$it. ${episode.name}" } ?: episode.name
                        Text(label, color = Porcelain, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        when {
                            resume == null -> Unit
                            resume.isWatched -> Muted("Watched", size = 11, maxLines = 1)
                            resume.canResume -> {
                                val total = resume.duration?.takeIf { it > 0 }
                                val remainingMin = total?.let { ((it - resume.position).coerceAtLeast(0L)) / 60_000L }
                                val caption = if (remainingMin != null && remainingMin > 0) "${remainingMin}m left" else "Resume"
                                Muted(caption, size = 11, maxLines = 1)
                            }
                        }
                    }
                    Glyph(TvGlyph.PLAY, Porcelain, Modifier.size(14.dp))
                }
                if (resume != null && (resume.isWatched || resume.canResume)) {
                    val fraction = when {
                        resume.isWatched -> 1f
                        resume.duration != null && resume.duration > 0 ->
                            (resume.position.toDouble() / resume.duration).toFloat().coerceIn(0.03f, 1f)
                        else -> 0f
                    }
                    if (fraction > 0f) {
                        Box(Modifier.fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = .24f), RoundedCornerShape(2.dp))) {
                            Box(Modifier.fillMaxWidth(fraction).fillMaxHeight()
                                .background(if (resume.isWatched) Porcelain.copy(alpha = 0.72f) else Porcelain, RoundedCornerShape(2.dp)))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SourcePicker(detail: Details, model: AfterglowViewModel) {
    val title = detail.title
    val sourceId = detail.episode?.id ?: title.id
    var inspectedSource by remember { mutableStateOf<Source?>(null) }
    var selectedTab by remember(detail.episode?.id ?: detail.title.id) { mutableStateOf("All") }
    val hasStreamAddon = model.addons.any { it.supports("stream", title.kind.stremioType(), sourceId) }

    val streamAddonNames = remember(model.addons, title, sourceId) {
        model.addons
            .filter { it.enabled && it.supports("stream", title.kind.stremioType(), sourceId) }
            .map { it.name }
    }
    val sourceProviders = remember(detail.sources) {
        detail.sources.map { it.provider }.filter { it.isNotBlank() }.distinct()
    }
    val addonTabs = remember(streamAddonNames, sourceProviders) {
        (streamAddonNames + sourceProviders).distinct()
    }
    val showTabs = addonTabs.size > 1
    val currentTab = if (selectedTab == "All" || selectedTab in addonTabs) selectedTab else "All"

    val filteredSources = remember(detail.sources, currentTab, showTabs) {
        if (!showTabs || currentTab == "All") detail.sources
        else detail.sources.filter { it.provider.equals(currentTab, ignoreCase = true) }
    }
    val lastUsedSource = remember(title, detail.episode, model.p2p) {
        model.savedPlayableSource(title, detail.episode)
    }
    val lastUsedIndex = remember(filteredSources, lastUsedSource) {
        filteredSources.indexOfFirst { it.matchesSavedSource(lastUsedSource) }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Ink)) {
        val columns = if (maxWidth >= 900.dp) 3 else 2
        val chunked = remember(filteredSources, columns) { filteredSources.withIndex().chunked(columns) }
        Box(Modifier.fillMaxWidth().height(290.dp)) { SpotlightBackdrop(title, Ink) }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Rail, top = 27.dp, end = Rail, bottom = 56.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item("source-header") {
                IconAction(TvGlyph.BACK, "Back", "detail/back",
                    preferred = detail.findingSources && detail.sources.isEmpty(), onClick = model::backFromDetails)
                Spacer(Modifier.height(14.dp))
                SpotlightTitle(title, compact = true)
                SpotlightMetadata(title)
            }
            item("source-heading") {
                Heading(detail.episode?.name?.let { "Sources for $it" } ?: "Choose a source")
                if (detail.findingSources) {
                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LoadingIndicator(detail.sourceProgress, Modifier.size(17.dp))
                        Muted(if (detail.sources.isEmpty()) "Finding streams…" else "Looking for more sources…")
                    }
                } else if (detail.sources.isEmpty()) {
                    Muted(detail.error ?: when {
                        title.iptv -> "This playlist entry is no longer available."
                        hasStreamAddon -> "Your streaming add-ons returned no playable streams for this title."
                        else -> "Add a compatible stream add-on to play this title."
                    })
                    if (!title.iptv && !hasStreamAddon) {
                        Muted("Cinemeta supplies title information. A torrent source appears here when a stream add-on offers one.")
                    }
                } else detail.error?.let { Muted(it) }
            }
            if (showTabs) {
                item("source-tabs") {
                    val tabs = listOf("All") + addonTabs
                    LazyRow(
                        modifier = Modifier.padding(vertical = 4.dp).focusGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(tabs, key = { it }) { tabName ->
                            val isSelected = currentTab == tabName
                            val count = if (tabName == "All") detail.sources.size
                                else detail.sources.count { it.provider.equals(tabName, ignoreCase = true) }
                            RemoteButton(
                                id = "detail/source-tab/$tabName",
                                preferred = tabName == "All",
                                radius = 18,
                                onClick = { selectedTab = tabName }
                            ) { focused ->
                                val active = focused || isSelected
                                Row(
                                    Modifier.background(if (active) Porcelain else Slate, RoundedCornerShape(18.dp))
                                        .padding(horizontal = 14.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    Text(
                                        tabName,
                                        color = if (active) Ink else Porcelain,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    if (count > 0 || !detail.findingSources) {
                                        Box(
                                            Modifier.background(
                                                if (active) Ink.copy(alpha = 0.12f) else Porcelain.copy(alpha = 0.14f),
                                                RoundedCornerShape(6.dp)
                                            ).padding(horizontal = 5.dp, vertical = 1.dp)
                                        ) {
                                            Text(
                                                "$count",
                                                color = if (active) Ink else Porcelain,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (showTabs && filteredSources.isEmpty() && detail.sources.isNotEmpty()) {
                item("source-tab-empty") {
                    Muted("No sources available from $currentTab.")
                }
            }
            items(chunked, key = { row -> currentTab + "_" + row.first().value.provider + "_" + row.first().value.label + "_" + row.first().index }, contentType = { "source-row" }) { row ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    for ((index, source) in row) {
                        Box(Modifier.weight(1f)) {
                            val isLastUsed = index == lastUsedIndex
                            SourceGridCard(
                                id = "detail/source/$currentTab/$index",
                                source = source,
                                p2p = model.p2p,
                                preferred = !showTabs && if (lastUsedIndex >= 0) isLastUsed else index == 0,
                                matchesQuality = sourceQuality(source)?.equals(model.defaultQuality, ignoreCase = true) == true,
                                isLastUsed = isLastUsed,
                                onInspect = { inspectedSource = source },
                                onClick = { model.selectSource(source) }
                            )
                        }
                    }
                    val remainder = columns - row.size
                    if (remainder > 0) {
                        repeat(remainder) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
            if (!detail.findingSources && detail.sources.isEmpty()) item("retry") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!title.iptv) {
                        Action("Add-ons", TvGlyph.LINK, "detail/add-ons", preferred = !hasStreamAddon) {
                            model.openSourceSetup(SettingsSection.ADDONS)
                        }
                    }
                    Action("Try again", TvGlyph.RETRY, "detail/retry", preferred = title.iptv || hasStreamAddon) {
                        model.pickSources(detail.episode, force = true)
                    }
                }
            }
        }
        inspectedSource?.let { SourceDetails(it) { inspectedSource = null } }
    }
}

@Composable
private fun SourceGridCard(
    id: String, source: Source, p2p: Boolean, preferred: Boolean = false, matchesQuality: Boolean = false,
    isLastUsed: Boolean = false, onInspect: () -> Unit, onClick: () -> Unit
) {
    val transport = if (source.url != null) "Direct" else if (p2p) "Torrent" else "Torrent off"
    val disabledTorrent = source.url == null && !p2p
    val seeds = remember(source) { source.seedCount() }
    val size = remember(source) { source.fileSize() }
    val origin = remember(source) { source.originName() }
    val cardShape = RoundedCornerShape(14.dp)
    RemoteButton(id, Modifier.fillMaxWidth(), preferred = preferred, radius = 14,
        onLongClick = onInspect, onLongClickLabel = "Source details", onClick = onClick) { focused ->
        val tint = if (focused) Ink else Porcelain
        val mutedTint = if (focused) Ink.copy(alpha = 0.72f) else Fog
        val chipBg = if (focused) Ink.copy(alpha = 0.12f) else Porcelain.copy(alpha = 0.14f)
        Box(
            Modifier.fillMaxWidth()
                .background(if (focused) Porcelain else Slate, cardShape)
                .then(
                    if (isLastUsed && !focused) Modifier.border(1.dp, Porcelain.copy(alpha = 0.28f), cardShape)
                    else Modifier
                )
        ) {
            if (isLastUsed) {
                Box(
                    Modifier.align(Alignment.CenterStart)
                        .padding(start = 5.dp, top = 12.dp, bottom = 12.dp)
                        .width(3.dp)
                        .height(34.dp)
                        .background(
                            if (focused) Ink.copy(alpha = 0.45f) else Porcelain.copy(alpha = 0.88f),
                            RoundedCornerShape(2.dp)
                        )
                )
            }
            Column(
                Modifier.fillMaxWidth()
                    .padding(
                        start = if (isLastUsed) 16.dp else 14.dp,
                        end = 14.dp,
                        top = 12.dp,
                        bottom = 12.dp
                    ),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SourceHealthDot(source, focused)
                        Box(
                            Modifier.background(chipBg, RoundedCornerShape(6.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                transport,
                                color = tint,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (matchesQuality) {
                            Glyph(
                                TvGlyph.STAR_FILLED,
                                if (focused) Ink else Porcelain.copy(alpha = 0.90f),
                                Modifier.size(13.dp)
                            )
                        }
                    }
                    if (isLastUsed) {
                        Row(
                            Modifier.background(chipBg, RoundedCornerShape(999.dp))
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Glyph(TvGlyph.CLOCK, tint, Modifier.size(11.dp))
                            Text(
                                "Last used",
                                color = tint,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    } else {
                        Glyph(
                            if (disabledTorrent) TvGlyph.SETTINGS else TvGlyph.PLAY,
                            tint,
                            Modifier.size(16.dp)
                        )
                    }
                }
                Text(
                    source.label,
                    color = tint,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val hasMeta = seeds != null || size != null || origin != null
                if (hasMeta) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (seeds != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Glyph(TvGlyph.PEERS, mutedTint, Modifier.size(12.dp))
                                Text(
                                    "$seeds",
                                    color = mutedTint,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1
                                )
                            }
                        }
                        if (size != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Glyph(TvGlyph.STORAGE, mutedTint, Modifier.size(12.dp))
                                Text(
                                    size,
                                    color = mutedTint,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1
                                )
                            }
                        }
                        if (origin != null) {
                            Row(
                                Modifier.weight(1f, fill = false),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Glyph(TvGlyph.SERVER, mutedTint, Modifier.size(12.dp))
                                Text(
                                    origin,
                                    color = mutedTint,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                } else if (source.provider.isNotBlank() && !source.label.contains(source.provider, ignoreCase = true)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Glyph(TvGlyph.SERVER, mutedTint, Modifier.size(12.dp))
                        Text(
                            source.provider,
                            color = mutedTint,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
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
private fun TvField(
    value: String, change: (String) -> Unit, label: String, id: String,
    modifier: Modifier = Modifier, preferred: Boolean = false, secret: Boolean = false,
    url: Boolean = false
) {
    var editing by remember { mutableStateOf(false) }
    val field = rememberEditorFocus(editing)
    RemoteButton(id, modifier.focusRequester(field), preferred = preferred, onClick = { editing = true }) { focused ->
        val tint = if (focused) Ink else Porcelain
        Row(Modifier.fillMaxWidth().background(if (focused) Porcelain else Slate).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Glyph(if (url) TvGlyph.LINK else TvGlyph.EDIT, tint, Modifier.size(20.dp))
            Column(Modifier.weight(1f)) {
                Text(label, color = if (focused) Ink.copy(alpha = .70f) else Fog, fontSize = 12.sp,
                    lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val text = when {
                    value.isEmpty() -> "Select to enter"
                    secret -> "•".repeat(value.length.coerceAtMost(40))
                    else -> value
                }
                Text(text, color = tint, fontSize = 14.sp, lineHeight = 20.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    if (editing) {
        TvTextEntry(label, id, value, change, secret = secret, url = url,
            onDismiss = { editing = false }, onSubmit = { editing = false })
    }
}

@Composable
internal fun rememberEditorFocus(editing: Boolean): FocusRequester {
    val field = remember { FocusRequester() }
    var returnFocus by remember { mutableStateOf(false) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(editing, windowFocused) {
        if (editing) {
            returnFocus = true
        } else if (returnFocus && windowFocused) {
            withFrameNanos { }
            field.requestFocus()
            returnFocus = false
        }
    }
    return field
}

@Composable
internal fun TvTextEntry(
    label: String, id: String, value: String, change: (String) -> Unit, secret: Boolean = false,
    url: Boolean = false, onDismiss: () -> Unit, onSubmit: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val keyboard = LocalSoftwareKeyboardController.current
        val focus = remember { FocusRequester() }
        val finish = {
            keyboard?.hide()
            onSubmit()
        }
        LaunchedEffect(Unit) {
            withFrameNanos { }
            focus.requestFocus()
            keyboard?.show()
        }
        Column(Modifier.widthIn(min = 420.dp, max = 590.dp).background(Slate, RoundedCornerShape(22.dp))
            .padding(20.dp), verticalArrangement = Arrangement.spacedBy(13.dp)) {
            Heading(label, size = 21)
            OutlinedTextField(value, change, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
                shape = RoundedCornerShape(15.dp),
                visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (url) KeyboardType.Uri else KeyboardType.Text,
                    autoCorrectEnabled = !url, imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(onDone = { finish() }))
            Action("Done", TvGlyph.CHECK, "$id/done", primary = true, onClick = finish)
        }
    }
}
