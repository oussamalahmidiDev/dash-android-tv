package tv.afterglow

import android.app.ActivityManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val guideClock = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
private val defaultZoneId: ZoneId by lazy { ZoneId.systemDefault() }

@Composable
internal fun LiveScreen(model: AfterglowViewModel) {
    val local = model.local
    val channels = remember(local) { local.liveTitles }
    val groups = remember(channels) { channels.map(Title::group).distinct() }
    val favoriteKeys = remember(model.favorites) {
        model.favorites.filter { it.kind == Kind.LIVE }.mapTo(hashSetOf(), Title::key)
    }
    val selected = model.liveGroup
    val visible = remember(channels, selected, favoriteKeys) {
        when (selected) {
            null -> channels
            FAVORITES_GROUP -> channels.filter { it.key in favoriteKeys }
            else -> channels.filter { it.group == selected }
        }
    }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val bottomPadding = LocalBottomChromePadding.current

    fun enterGroup(group: String?) {
        model.group(group)
        scope.launch { listState.scrollToItem(0) }
    }

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(30_000)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(BrowseBackground)
            .statusBarsPadding()
            .padding(top = 68.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(Modifier.padding(horizontal = PhoneMargin)) {
            Heading("Live TV", size = 28)
            Muted("Your channels, now and next.", size = 13)
        }
        if (channels.isEmpty()) {
            Column(
                Modifier.padding(horizontal = PhoneMargin, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Muted(when {
                    !local.hasPlaylists -> "Add an IPTV playlist to tune live channels."
                    local.activeFeeds.isEmpty() -> "Enable an IPTV playlist in Settings to see channels here."
                    else -> "Set at least one playlist group to Live TV to see channels here."
                })
                PhoneAction("Open Settings", TvGlyph.SETTINGS, primary = true) { model.go(Tab.SETTINGS) }
            }
        } else {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(horizontal = PhoneMargin, vertical = 4.dp)
            ) {
                item {
                    PhoneAction("All channels", TvGlyph.GRID, primary = selected == null) { enterGroup(null) }
                }
                item {
                    PhoneAction("Favorites", TvGlyph.STAR, primary = selected == FAVORITES_GROUP) {
                        enterGroup(FAVORITES_GROUP)
                    }
                }
                items(groups, key = { it }) { group ->
                    PhoneAction(group, TvGlyph.FOLDER, primary = selected == group) { enterGroup(group) }
                }
            }

            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                state = listState,
                contentPadding = PaddingValues(start = PhoneMargin, end = PhoneMargin, top = 4.dp, bottom = bottomPadding),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (visible.isEmpty()) item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Muted("Add a channel to Favorites using the star beside it.")
                        PhoneAction("Browse all channels", TvGlyph.GRID) { enterGroup(null) }
                    }
                }
                items(visible, key = Title::key) { channel ->
                    val entry = local.entryIndex[channel.id.removePrefix("iptv:")]
                    val guide = local.schedule[entry?.channelId].orEmpty()
                    val current = guide.lastOrNull { it.start <= now && it.end > now }
                    val next = guide.firstOrNull { it.start > now }
                    val favorite = channel.key in favoriteKeys

                    Surface(
                        onClick = { model.open(channel) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = Slate,
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(13.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (channel.poster.isNotBlank()) {
                                    Artwork(
                                        channel.poster,
                                        channel.allowHttp,
                                        Modifier.size(44.dp, 28.dp),
                                        ContentScale.Fit
                                    )
                                } else {
                                    Glyph(TvGlyph.LIVE, Fog, Modifier.size(22.dp))
                                }
                                Text(
                                    channel.name,
                                    Modifier.weight(1f),
                                    color = Porcelain,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Box(
                                    Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .semantics {
                                            contentDescription = if (favorite) "Remove ${channel.name} from favorites"
                                            else "Add ${channel.name} to favorites"
                                        }
                                        .clickable { model.toggleFavorite(channel) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Glyph(
                                        if (favorite) TvGlyph.STAR_FILLED else TvGlyph.STAR,
                                        if (favorite) Porcelain else Fog,
                                        Modifier.size(18.dp)
                                    )
                                }
                                Glyph(TvGlyph.PLAY, Porcelain, Modifier.size(18.dp))
                            }
                            if (current != null || next != null) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (current != null) {
                                        ProgrammeLine("On now", current)
                                    }
                                    if (next != null) {
                                        ProgrammeLine("Up next", next, mutedTitle = true)
                                    }
                                }
                            } else {
                                Muted("No programme listed", size = 12)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProgrammeLine(prefix: String, program: Program, mutedTitle: Boolean = false) {
    val from = guideClock.format(Instant.ofEpochMilli(program.start).atZone(defaultZoneId))
    val to = guideClock.format(Instant.ofEpochMilli(program.end).atZone(defaultZoneId))
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "$prefix:",
            color = if (mutedTitle) Fog else Glacier,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            program.title,
            Modifier.weight(1f),
            color = if (mutedTitle) Fog else Porcelain,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text("$from–$to", color = Fog, fontSize = 11.sp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsScreen(
    model: AfterglowViewModel,
    initialSection: SettingsSection = SettingsSection.IPTV,
    returnToSources: (() -> Unit)? = null
) {
    var sectionLabel by rememberSaveable { mutableStateOf(initialSection.label) }
    val section = SettingsSection.entries.firstOrNull { it.label == sectionLabel } ?: SettingsSection.IPTV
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
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val status = model.settingsStatus?.takeIf { it.section == section || it.phase == StatusPhase.WORKING }
    val bottomPadding = LocalBottomChromePadding.current

    val openSection: (SettingsSection) -> Unit = {
        sectionLabel = it.label
        confirm = false
    }

    Box(Modifier.fillMaxSize().background(BrowseBackground).imePadding()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(
                start = PhoneMargin,
                end = PhoneMargin,
                top = if (returnToSources == null) 16.dp else 16.dp,
                bottom = if (status == null) bottomPadding else bottomPadding + 52.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item("header") {
                Column(
                    Modifier
                        .statusBarsPadding()
                        .padding(top = if (returnToSources == null) 54.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (returnToSources != null) {
                        PhoneIconAction(TvGlyph.BACK, "Back to sources", onClick = returnToSources)
                    }
                    Heading("Settings", size = 28)
                    Muted("Manage the sources and playback on this device.", size = 13)
                }
            }
            item("sections") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val sections = if (returnToSources == null) SettingsSection.entries else listOf(initialSection)
                    items(sections) { page ->
                        val icon = when (page) {
                            SettingsSection.IPTV -> TvGlyph.LIVE
                            SettingsSection.ADDONS -> TvGlyph.LINK
                            SettingsSection.PLAYBACK -> TvGlyph.PLAY
                        }
                        PhoneAction(page.label, icon, primary = section == page) { openSection(page) }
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
                        Heading(if (isEditingPlaylist) "Edit IPTV playlist" else "IPTV playlists", size = 20)
                        Spacer(Modifier.height(3.dp))
                        Muted(
                            when {
                                isEditingPlaylist -> "Update the playlist URL, XMLTV guide URL, or connection security for ${editingPlaylist?.displayName.orEmpty()}."
                                feeds.isEmpty() -> "Add one or more M3U playlist URLs and optional XMLTV guides. Multiple playlists merge automatically."
                                else -> "${model.local.entries.size} merged entries across ${model.local.activeFeeds.size} of ${feeds.size} ${if (feeds.size == 1) "playlist" else "playlists"}."
                            },
                            size = 13
                        )
                    }
                    item("iptv-fields") {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            PhoneUrlField(playlistUrl, { playlistUrl = it }, "M3U playlist URL")
                            PhoneUrlField(guideUrl, { guideUrl = it }, "XMLTV guide URL (optional)")
                        }
                    }
                    item("iptv-controls") {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            PhoneAction(
                                if (playlistHttp) "HTTP allowed" else "HTTPS only",
                                if (playlistHttp) TvGlyph.UNLOCK else TvGlyph.LOCK,
                                enabled = !model.busy
                            ) {
                                playlistHttp = !playlistHttp
                            }
                            PhoneAction(
                                if (isEditingPlaylist) "Save" else "Add playlist",
                                if (isEditingPlaylist) TvGlyph.CHECK else TvGlyph.DOWNLOAD,
                                enabled = !model.busy && playlistUrl.isNotBlank(),
                                primary = true
                            ) {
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
                                PhoneAction("Cancel", TvGlyph.CLOSE, enabled = !model.busy) {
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
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                PhoneAction("Classify groups", TvGlyph.GRID, enabled = !model.busy) {
                                    model.showGroups(true)
                                }
                                PhoneAction("Refresh all", TvGlyph.RETRY,
                                    enabled = !model.busy && model.local.activeFeeds.isNotEmpty(),
                                    onClick = model::refreshAllPlaylists)
                            }
                        }
                        items(feeds, key = { it.playlist.key }) { feed ->
                            val pl = feed.playlist
                            val confirming = confirmRemovePlaylistKey == pl.key
                            Surface(
                                Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                color = Slate,
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
                            ) {
                                Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        PhoneAction(
                                            if (pl.enabled) "Disable" else "Enable",
                                            if (pl.enabled) TvGlyph.LOCK else TvGlyph.UNLOCK,
                                            enabled = !model.busy
                                        ) {
                                            confirmRemovePlaylistKey = null
                                            model.togglePlaylist(pl)
                                        }
                                        PhoneAction("Refresh", TvGlyph.RETRY, enabled = !model.busy) {
                                            confirmRemovePlaylistKey = null
                                            model.refreshPlaylist(pl)
                                        }
                                        PhoneAction("Edit", TvGlyph.EDIT, enabled = !model.busy) {
                                            confirmRemovePlaylistKey = null
                                            editingPlaylist = pl
                                            playlistUrl = pl.url
                                            guideUrl = pl.guide
                                            playlistHttp = pl.allowHttp
                                            coroutineScope.launch { listState.animateScrollToItem(0) }
                                        }
                                        PhoneAction(
                                            if (confirming) "Confirm" else "Remove",
                                            TvGlyph.TRASH,
                                            enabled = !model.busy
                                        ) {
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
                }
                SettingsSection.ADDONS -> {
                    val isEditing = editingAddon != null
                    item("addons-title") {
                        Heading(if (isEditing) "Edit add-on" else "Add-ons", size = 20)
                        Spacer(Modifier.height(3.dp))
                        Muted(
                            if (isEditing) "Update the manifest URL or connection security for ${editingAddon?.name.orEmpty()}."
                            else "Add an add-on using the URL to its manifest.json.",
                            size = 13
                        )
                    }
                    item("addons-controls") {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            PhoneUrlField(addonUrl, { addonUrl = it }, "Manifest URL")
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                PhoneAction(
                                    if (addonHttp) "HTTP allowed" else "HTTPS only",
                                    if (addonHttp) TvGlyph.UNLOCK else TvGlyph.LOCK
                                ) { addonHttp = !addonHttp }
                                PhoneAction(
                                    if (isEditing) "Save" else "Install",
                                    if (isEditing) TvGlyph.CHECK else TvGlyph.DOWNLOAD,
                                    enabled = !model.busy && addonUrl.isNotBlank(),
                                    primary = true
                                ) {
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
                                    PhoneAction("Cancel", TvGlyph.CLOSE, enabled = !model.busy) {
                                        editingAddon = null
                                        addonUrl = ""
                                        addonHttp = false
                                    }
                                }
                                if (model.addons.isNotEmpty()) {
                                    PhoneAction("Refresh catalogs", TvGlyph.RETRY, enabled = !model.busy, onClick = model::refreshCatalogs)
                                }
                            }
                        }
                    }
                    items(model.addons, key = Addon::key) { addon ->
                        Surface(
                            Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = Slate,
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            addon.name,
                                            color = if (addon.enabled) Porcelain else Fog,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        if (!addon.enabled) {
                                            Text("(Disabled)", color = Fog, fontSize = 12.sp)
                                        }
                                    }
                                    Muted(
                                        "${addon.catalogs.size} catalogs · ${if (addon.allowHttp) "HTTP allowed" else "HTTPS only"}",
                                        size = 12
                                    )
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    PhoneAction(
                                        if (addon.enabled) "Disable" else "Enable",
                                        if (addon.enabled) TvGlyph.LOCK else TvGlyph.UNLOCK,
                                        enabled = !model.busy
                                    ) { model.toggleAddon(addon) }
                                    PhoneAction("Edit", TvGlyph.EDIT, enabled = !model.busy) {
                                        editingAddon = addon
                                        addonUrl = addon.url
                                        addonHttp = addon.allowHttp
                                        coroutineScope.launch { listState.animateScrollToItem(0) }
                                    }
                                    PhoneAction("Remove", TvGlyph.TRASH, enabled = !model.busy) {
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
                }
                SettingsSection.PLAYBACK -> {
                    item("playback-subtitles-title") {
                        Heading("Default subtitle language", size = 20)
                        Spacer(Modifier.height(3.dp))
                        Muted("Automatically enable subtitles matching this language on playback.", size = 13)
                    }
                    item("playback-subtitles-actions") {
                        val subtitles = listOf("English", "Spanish", "French", "German", "Arabic", "Off")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            subtitles.forEach { lang ->
                                val selected = model.defaultSubtitleLanguage.equals(lang, ignoreCase = true)
                                PhoneAction(lang, if (selected) TvGlyph.CHECK else TvGlyph.SUBTITLES, primary = selected) {
                                    model.updateDefaultSubtitleLanguage(lang)
                                }
                            }
                        }
                    }
                    item("playback-audio-lang-title") {
                        Spacer(Modifier.height(4.dp))
                        Heading("Default audio language", size = 20)
                        Spacer(Modifier.height(3.dp))
                        Muted("Automatically select an embedded audio track matching this language when available.", size = 13)
                    }
                    item("playback-audio-lang-actions") {
                        val audioLangs = listOf("Auto", "English", "French", "Spanish", "German", "Arabic", "Japanese")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            audioLangs.forEach { lang ->
                                val selected = model.defaultAudioLanguage.equals(lang, ignoreCase = true)
                                PhoneAction(lang, if (selected) TvGlyph.CHECK else TvGlyph.AUDIO_TRACKS, primary = selected) {
                                    model.updateDefaultAudioLanguage(lang)
                                }
                            }
                        }
                    }
                    item("playback-quality-title") {
                        Spacer(Modifier.height(4.dp))
                        Heading("Preferred quality", size = 20)
                        Spacer(Modifier.height(3.dp))
                        Muted("Highlight streams matching this resolution in the source picker.", size = 13)
                    }
                    item("playback-quality-actions") {
                        val qualities = listOf("4K", "1080p", "720p")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            qualities.forEach { q ->
                                val selected = model.defaultQuality.equals(q, ignoreCase = true)
                                PhoneAction(q, if (selected) TvGlyph.CHECK else TvGlyph.MOVIES, primary = selected) {
                                    model.updateDefaultQuality(q)
                                }
                            }
                        }
                    }
                    item("playback-subtitle-style-title") {
                        Spacer(Modifier.height(4.dp))
                        Heading("Subtitle appearance", size = 20)
                        Spacer(Modifier.height(3.dp))
                        Muted("Adjust text size and backdrop for external subtitles.", size = 13)
                    }
                    item("playback-subtitle-style-actions") {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf("Small" to 18, "Medium" to 22, "Large" to 28).forEach { (label, sizeSp) ->
                                val selected = model.subtitleFontSize == sizeSp
                                PhoneAction("Size: $label", if (selected) TvGlyph.CHECK else TvGlyph.SUBTITLES, primary = selected) {
                                    model.updateSubtitleFontSize(sizeSp)
                                }
                            }
                            listOf("Dark box" to 0.72f, "Soft box" to 0.40f, "No box" to 0f).forEach { (label, alpha) ->
                                val selected = kotlin.math.abs(model.subtitleBgAlpha - alpha) < 0.05f
                                PhoneAction(label, if (selected) TvGlyph.CHECK else TvGlyph.EYE, primary = selected) {
                                    model.updateSubtitleBgAlpha(alpha)
                                }
                            }
                        }
                    }
                    item("audio-output-title") {
                        Spacer(Modifier.height(4.dp))
                        Heading("Audio output", size = 20)
                        Spacer(Modifier.height(3.dp))
                        Muted("Decode audio to PCM so device volume always works, or pass bitstreams to an external HDMI/USB DAC.", size = 13)
                    }
                    item("audio-output-actions") {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            PhoneAction(
                                "PCM (Volume control)",
                                if (!model.audioPassthrough) TvGlyph.CHECK else TvGlyph.AUDIO,
                                primary = !model.audioPassthrough
                            ) { model.updateAudioPassthrough(false) }
                            PhoneAction(
                                "External Passthrough",
                                if (model.audioPassthrough) TvGlyph.CHECK else TvGlyph.AUDIO_TRACKS,
                                primary = model.audioPassthrough
                            ) { model.updateAudioPassthrough(true) }
                        }
                    }
                    item("auto-fallback-title") {
                        Spacer(Modifier.height(4.dp))
                        Heading("Source failover", size = 20)
                        Spacer(Modifier.height(3.dp))
                        Muted("Automatically switch to the next available source if a stream fails to start.", size = 13)
                    }
                    item("auto-fallback-actions") {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            PhoneAction(
                                "Manual",
                                if (!model.autoFallbackSource) TvGlyph.CHECK else TvGlyph.GRID,
                                primary = !model.autoFallbackSource
                            ) { model.updateAutoFallbackSource(false) }
                            PhoneAction(
                                "Auto-try next source",
                                if (model.autoFallbackSource) TvGlyph.CHECK else TvGlyph.SKIP_NEXT,
                                primary = model.autoFallbackSource
                            ) { model.updateAutoFallbackSource(true) }
                        }
                    }
                    item("p2p-copy") {
                        Spacer(Modifier.height(4.dp))
                        Heading("Peer-to-peer playback", size = 20)
                        Spacer(Modifier.height(3.dp))
                        Muted("When you play a torrent, peers can see your connection IP and receive pieces uploaded by this device.", size = 13)
                    }
                    item("p2p-actions") {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            PhoneAction(
                                when {
                                    model.p2p -> "Turn off torrents"
                                    confirm -> "Confirm and enable torrents"
                                    else -> "Enable torrents"
                                },
                                TvGlyph.LINK,
                                enabled = !model.busy,
                                primary = true
                            ) {
                                if (model.p2p || confirm) {
                                    model.setPeerPlayback(!model.p2p)
                                    confirm = false
                                } else confirm = true
                            }
                            if (confirm) PhoneAction("Cancel", TvGlyph.CLOSE) { confirm = false }
                        }
                    }
                }
            }
            if (returnToSources == null && section == SettingsSection.PLAYBACK) item("reset") {
                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Heading("App Data", size = 18)
                    Muted("Clear DASH data on this device and start setup again.", size = 13)
                    PhoneAction("Reset DASH", TvGlyph.TRASH, enabled = !model.busy) {
                        resetFailed = false
                        confirmReset = true
                    }
                    if (resetFailed) Muted("Android couldn’t clear DASH data.")
                }
            }
        }

        if (confirmReset) {
            ConfirmDashAction(
                "Reset DASH?",
                "This clears your sources, favorites, watch history, settings, and cache. Open DASH again to start setup.",
                "Cancel",
                "Reset DASH",
                onDismiss = { confirmReset = false }
            ) {
                confirmReset = false
                val manager = context.getSystemService(ActivityManager::class.java)
                resetFailed = manager?.clearApplicationUserData() != true
            }
        }
        if (status != null) {
            SettingsFeedback(
                status,
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = PhoneMargin)
                    .padding(bottom = bottomPadding)
            )
        }
    }
}

@Composable
private fun PhoneUrlField(value: String, onValueChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(label, fontSize = 12.sp) },
        leadingIcon = { Glyph(TvGlyph.LINK, Fog, Modifier.size(18.dp)) },
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Slate,
            unfocusedContainerColor = Slate,
            focusedBorderColor = Porcelain.copy(alpha = 0.55f),
            unfocusedBorderColor = Color.White.copy(alpha = 0.14f),
            focusedLabelColor = Porcelain,
            unfocusedLabelColor = Fog,
            focusedTextColor = Porcelain,
            unfocusedTextColor = Porcelain,
            cursorColor = Porcelain
        ),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Uri,
            autoCorrectEnabled = false,
            imeAction = ImeAction.Done
        )
    )
}

@Composable
private fun SettingsFeedback(status: SettingsStatus, modifier: Modifier = Modifier) {
    val tint = if (status.phase == StatusPhase.ERROR) MaterialTheme.colorScheme.error else Porcelain
    Surface(
        modifier.widthIn(max = 520.dp).fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(15.dp),
        color = Slate,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
    ) {
        Row(
            Modifier.padding(horizontal = 15.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            when (status.phase) {
                StatusPhase.WORKING -> CircularProgressIndicator(Modifier.size(18.dp), color = tint, strokeWidth = 2.dp)
                StatusPhase.SUCCESS -> Glyph(TvGlyph.CHECK, tint, Modifier.size(19.dp))
                StatusPhase.ERROR -> Glyph(TvGlyph.CLOSE, tint, Modifier.size(19.dp))
            }
            Text(
                status.message,
                color = if (status.phase == StatusPhase.ERROR) tint else Porcelain,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GroupsScreen(model: AfterglowViewModel) {
    val entries = remember(model.local) {
        model.local.entries.groupingBy(FeedEntry::group).eachCount().entries.sortedBy { it.key }
    }
    val groups = model.local.groups
    val bottomPadding = LocalBottomChromePadding.current
    LazyColumn(
        Modifier.fillMaxSize().background(Ink),
        contentPadding = PaddingValues(start = PhoneMargin, top = 16.dp, end = PhoneMargin, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Column(Modifier.statusBarsPadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PhoneAction("Done", TvGlyph.CHECK, primary = true) { model.showGroups(false) }
                Heading("Classify playlist groups", size = 26)
                Muted("Choose where each group appears. Changes save as you go.", size = 13)
            }
        }
        model.settingsStatus?.takeIf { it.section == SettingsSection.IPTV && it.phase == StatusPhase.SUCCESS }
            ?.let { status -> item("import-status") { SettingsFeedback(status) } }
        model.notice?.let { item { Muted(it) } }
        items(entries, key = { it.key }) { entry ->
            val current = groups[entry.key] ?: Kind.LIVE
            Surface(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = Slate,
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
            ) {
                Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column {
                        Text(
                            entry.key,
                            color = Porcelain,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Muted("${entry.value} entries", size = 12)
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Kind.entries.forEach { kind ->
                            PhoneAction(kind.label, kind.glyph, primary = current == kind) {
                                if (!model.busy) model.classify(entry.key, kind)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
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
    var season by rememberSaveable(title.key) { mutableStateOf<Int?>(null) }
    var expandDescription by rememberSaveable(title.key) { mutableStateOf(false) }
    var episodeMenuTarget by remember { mutableStateOf<Episode?>(null) }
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
    val targetEpisode = if (title.kind == Kind.SERIES) (resume?.episode ?: nextUpEpisode ?: first) else null
    val heroDownloadState = if (title.kind == Kind.MOVIE || targetEpisode != null) {
        model.downloads.state(title, targetEpisode)
    } else null
    val isTargetDownloaded = heroDownloadState?.phase is DownloadPhase.Completed
    val hasTargetSavedSource = model.hasSavedPlayableSource(title, targetEpisode)
    val action = when {
        resume != null && isTargetDownloaded -> resume.episode?.let { "Resume ${episodeShortLabel(it)} Offline" } ?: "Resume Offline"
        resume != null -> resume.episode?.let { "Resume ${episodeShortLabel(it)}" } ?: "Resume"
        isTargetDownloaded -> targetEpisode?.let { "Play ${episodeShortLabel(it)} Offline" } ?: "Play Offline"
        title.kind == Kind.MOVIE -> if (hasTargetSavedSource) "Play" else "Choose a source"
        nextUpEpisode != null -> "Play ${episodeShortLabel(nextUpEpisode)}"
        first != null -> "Play ${episodeShortLabel(first)}"
        else -> null
    }
    val bottomPadding = LocalBottomChromePadding.current
    val series = title.kind == Kind.SERIES

    Box(Modifier.fillMaxSize().background(BrowseBackground)) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = bottomPadding)
        ) {
            item("overview") {
                Box(Modifier.fillMaxWidth().height(340.dp)) {
                    PhoneSpotlightBackdrop(title, BrowseBackground)
                    PhoneIconAction(
                        TvGlyph.BACK,
                        "Back",
                        Modifier.align(Alignment.TopStart).statusBarsPadding().padding(start = PhoneMargin, top = 12.dp),
                        containerColor = Ink.copy(alpha = 0.62f),
                        onClick = model::backFromDetails
                    )
                    Column(
                        Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .padding(horizontal = PhoneMargin, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SpotlightTitle(title, compact = true)
                        SpotlightMetadata(title)
                    }
                }
            }
            item("overview-body") {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = PhoneMargin),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        itemVerticalAlignment = Alignment.CenterVertically
                    ) {
                        if (resume != null) {
                            PhoneAction(action ?: "Resume", TvGlyph.PLAY, primary = true) {
                                model.resumePlayback(title, resume, fromBeginning = false)
                            }
                            PhoneAction("Start over", TvGlyph.RETRY) {
                                model.resumePlayback(title, resume, fromBeginning = true)
                            }
                            if (!isTargetDownloaded) {
                                PhoneAction("Sources", TvGlyph.GRID) {
                                    model.pickSources(resume.episode)
                                }
                            }
                        } else if (action != null) {
                            PhoneAction(action, TvGlyph.PLAY, primary = true) {
                                model.playOrPickSources(title, targetEpisode)
                            }
                            if (hasTargetSavedSource && !isTargetDownloaded) {
                                PhoneAction("Sources", TvGlyph.GRID) {
                                    model.pickSources(targetEpisode)
                                }
                            }
                        }
                        PhoneIconAction(
                            icon = if (favorite) TvGlyph.STAR_FILLED else TvGlyph.STAR,
                            label = if (favorite) "Remove from favorites" else "Add to favorites",
                            primary = favorite
                        ) { model.toggleFavorite(title) }
                        if (heroDownloadState != null) {
                            CircularDownloadControl(
                                state = heroDownloadState,
                                diameter = 42.dp,
                                tint = Glacier,
                                onStart = { model.downloadOrPickSource(title, targetEpisode) },
                                onCancel = { model.downloads.cancelDownload(title, targetEpisode) },
                                onPlayDownloaded = { model.playOrPickSources(title, targetEpisode) },
                                onDelete = { model.downloads.deleteCompleted(title, targetEpisode) }
                            )
                        }
                        if (title.kind == Kind.MOVIE) {
                            val watched = lastPlayed?.isWatched == true
                            PhoneIconAction(
                                icon = if (watched) TvGlyph.CHECK else TvGlyph.EYE,
                                label = if (watched) "Mark as unwatched" else "Mark as watched",
                                primary = watched
                            ) {
                                if (watched) model.markUnwatched(title, null)
                                else model.markWatched(title, null)
                            }
                        }
                    }
                    if (heroDownloadState != null && heroDownloadState.phase !is DownloadPhase.Idle) {
                        val color = when (heroDownloadState.phase) {
                            is DownloadPhase.Completed -> DownloadGreen
                            is DownloadPhase.Failed -> DownloadAmber
                            else -> Glacier
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                heroDownloadState.statusText,
                                color = color,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f, fill = false),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (heroDownloadState.phase is DownloadPhase.Completed) {
                                Text(
                                    "Remove",
                                    color = Fog,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { model.downloads.deleteCompleted(title, targetEpisode) }
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    if (title.description.isNotBlank()) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { expandDescription = !expandDescription },
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Muted(
                                title.description,
                                size = 14,
                                maxLines = if (expandDescription) Int.MAX_VALUE else 4
                            )
                            if (title.description.length > 140) {
                                Text(
                                    if (expandDescription) "Show less" else "Read more",
                                    color = Porcelain,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    if (title.cast.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("Starring", color = Porcelain, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Muted(title.cast.take(5).joinToString(", "), size = 13)
                        }
                    }
                }
            }

            if (series) {
                item("seasons-header") {
                    Spacer(Modifier.height(16.dp))
                    if (seasons.isEmpty()) {
                        Column(Modifier.padding(horizontal = PhoneMargin, vertical = 8.dp)) {
                            Heading("Episodes", size = 20)
                            Muted(if (detail.loading) "Loading episodes…" else "This add-on hasn’t supplied episodes.")
                        }
                    } else if (seasons.size == 1) {
                        Heading(seasonLabel(activeSeason), Modifier.padding(horizontal = PhoneMargin, vertical = 6.dp), size = 20)
                    } else {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = PhoneMargin, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(seasonNumbers, key = { it ?: -1 }) { number ->
                                PhoneAction(
                                    seasonLabel(number),
                                    TvGlyph.SERIES,
                                    primary = number == activeSeason
                                ) { season = number ?: -1 }
                            }
                        }
                    }
                }
                val episodes = seasons[activeSeason].orEmpty()
                items(episodes, key = Episode::id) { episode ->
                    val epDownloadState = model.downloads.state(title, episode)
                    Box(Modifier.padding(horizontal = PhoneMargin, vertical = 5.dp)) {
                        EpisodeRow(
                            title = title,
                            episode = episode,
                            resume = model.getResume(title, episode),
                            downloadState = epDownloadState,
                            onStartDownload = { model.downloadOrPickSource(title, episode) },
                            onCancelDownload = { model.downloads.cancelDownload(title, episode) },
                            onDeleteDownload = { model.downloads.deleteCompleted(title, episode) },
                            onLongPress = { episodeMenuTarget = episode }
                        ) {
                            model.playOrPickSources(title, episode)
                        }
                    }
                }
            }
        }

        episodeMenuTarget?.let { ep ->
            val epResume = model.getResume(title, ep)
            val epDl = model.downloads.state(title, ep)
            PhoneCardActionSheet(
                title = title,
                episode = ep,
                resume = epResume,
                downloadState = epDl,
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
                onStartDownload = {
                    episodeMenuTarget = null
                    model.downloadOrPickSource(title, ep)
                },
                onCancelDownload = {
                    episodeMenuTarget = null
                    model.downloads.cancelDownload(title, ep)
                },
                onDeleteDownload = {
                    episodeMenuTarget = null
                    model.downloads.deleteCompleted(title, ep)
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
private fun EpisodeRow(
    title: Title,
    episode: Episode,
    resume: Resume?,
    downloadState: ActiveDownloadState,
    onStartDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onDeleteDownload: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    open: () -> Unit
) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Slate, shape)
            .border(1.dp, Color.White.copy(alpha = 0.08f), shape)
            .combinedClickable(
                role = Role.Button,
                onLongClick = onLongPress,
                onLongClickLabel = "Episode options",
                onClick = open
            )
    ) {
        Row(
            Modifier.fillMaxWidth().padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                Modifier
                    .width(124.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Ink)
            ) {
                val thumb = episode.thumbnail.ifBlank { title.backdrop }
                if (thumb.isBlank()) Prism(Modifier.matchParentSize())
                else Artwork(thumb, title.allowHttp, Modifier.matchParentSize())
                Box(Modifier.matchParentSize().background(EpisodeCardGradient))
                if (resume?.isWatched == true) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(5.dp)
                            .size(20.dp)
                            .background(Ink.copy(alpha = 0.86f), CircleShape)
                            .border(1.dp, Porcelain.copy(alpha = 0.35f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Glyph(TvGlyph.CHECK, Porcelain, Modifier.size(11.dp))
                    }
                }
                if (resume != null && (resume.isWatched || resume.canResume)) {
                    val fraction = when {
                        resume.isWatched -> 1f
                        resume.duration != null && resume.duration > 0 ->
                            (resume.position.toDouble() / resume.duration).toFloat().coerceIn(0.04f, 1f)
                        else -> 0f
                    }
                    if (fraction > 0f) {
                        Box(
                            Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth()
                                .height(3.dp)
                                .background(Color.White.copy(alpha = .24f))
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth(fraction)
                                    .fillMaxHeight()
                                    .background(if (resume.isWatched) Glacier else Porcelain)
                            )
                        }
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val label = episode.number?.let { "$it. ${episode.name}" } ?: episode.name
                Text(
                    label,
                    color = Porcelain,
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (downloadState.phase !is DownloadPhase.Idle) {
                    val dlColor = when (downloadState.phase) {
                        is DownloadPhase.Completed -> DownloadGreen
                        is DownloadPhase.Failed -> DownloadAmber
                        else -> Glacier
                    }
                    Text(
                        downloadState.statusText,
                        color = dlColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                } else {
                    when {
                        resume == null -> episode.year.takeIf(String::isNotBlank)?.let { Muted(it, size = 11, maxLines = 1) }
                        resume.isWatched -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Glyph(TvGlyph.CHECK, Glacier, Modifier.size(12.dp))
                            Muted("Watched", size = 11, maxLines = 1)
                        }
                        resume.canResume -> {
                            val total = resume.duration?.takeIf { it > 0 }
                            val remainingMin = total?.let { ((it - resume.position).coerceAtLeast(0L)) / 60_000L }
                            val caption = if (remainingMin != null && remainingMin > 0) "${remainingMin}m left" else "Resume"
                            Muted(caption, size = 11, maxLines = 1)
                        }
                    }
                }
            }
            CircularDownloadControl(
                state = downloadState,
                diameter = 32.dp,
                tint = Glacier,
                onStart = onStartDownload,
                onCancel = onCancelDownload,
                onPlayDownloaded = open,
                onDelete = onDeleteDownload
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourcePicker(detail: Details, model: AfterglowViewModel) {
    val title = detail.title
    val sourceId = detail.episode?.id ?: title.id
    var inspectedSource by remember { mutableStateOf<Source?>(null) }
    var selectedTab by remember(detail.episode?.id ?: detail.title.id) { mutableStateOf("All") }
    var qualityFilter by remember(detail.episode?.id ?: detail.title.id) { mutableStateOf<String?>(null) }
    var ccOnly by remember(detail.episode?.id ?: detail.title.id) { mutableStateOf(false) }
    var sortMode by remember(detail.episode?.id ?: detail.title.id) { mutableStateOf(SourceSortMode.DEFAULT) }
    val hasStreamAddon = model.addons.any { it.supports("stream", title.kind.stremioType(), sourceId) }
    val bottomPadding = LocalBottomChromePadding.current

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
    val tabSources = remember(detail.sources, currentTab, showTabs) {
        if (!showTabs || currentTab == "All") detail.sources
        else detail.sources.filter { it.provider.equals(currentTab, ignoreCase = true) }
    }
    val availableQualities = remember(tabSources) {
        val standard = listOf("4K", "1440p", "1080p", "720p", "480p")
        val present = tabSources.mapNotNull(::sourceQuality).toSet()
        standard.filter { q -> present.any { it.equals(q, ignoreCase = true) } }
    }
    val activeQuality = qualityFilter?.takeIf { q -> availableQualities.any { it.equals(q, ignoreCase = true) } }
    val filteredSources = remember(tabSources, activeQuality, ccOnly, sortMode) {
        filterAndSortSources(tabSources, activeQuality, ccOnly, sortMode)
    }
    val lastUsedSource = remember(title, detail.episode, model.p2p) {
        model.savedPlayableSource(title, detail.episode)
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Ink)) {
        val columns = if (maxWidth >= 600.dp) 2 else 1
        val chunked = remember(filteredSources, columns) { filteredSources.withIndex().chunked(columns) }
        Box(Modifier.fillMaxWidth().height(230.dp)) { PhoneSpotlightBackdrop(title, Ink) }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = PhoneMargin, top = 16.dp, end = PhoneMargin, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item("source-header") {
                Row(
                    Modifier.fillMaxWidth().statusBarsPadding(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PhoneIconAction(
                        TvGlyph.BACK,
                        "Back",
                        containerColor = Ink.copy(alpha = 0.62f),
                        onClick = model::backFromDetails
                    )
                    PhoneIconAction(
                        TvGlyph.RETRY,
                        "Refresh sources",
                        enabled = !detail.findingSources,
                        containerColor = Ink.copy(alpha = 0.62f),
                        onClick = { model.pickSources(detail.episode, force = true) }
                    )
                }
                Spacer(Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    SpotlightMetadata(title)
                    Heading(title.name, size = 28)
                }
            }
            item("source-heading") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Heading(detail.episode?.let { "Sources for ${episodeShortLabel(it)} · ${it.name}" } ?: "Choose a source", size = 18)
                    if (detail.findingSources) {
                        Row(
                            Modifier.padding(top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            LoadingIndicator(detail.sourceProgress, Modifier.size(16.dp))
                            Muted(if (detail.sources.isEmpty()) "Finding streams…" else "Looking for more sources…", size = 13)
                        }
                    } else if (detail.sources.isEmpty()) {
                        Muted(
                            detail.error ?: when {
                                title.iptv -> "This playlist entry is no longer available."
                                hasStreamAddon -> "Your streaming add-ons returned no playable streams for this title."
                                else -> "Add a compatible stream add-on to play this title."
                            }
                        )
                        if (!title.iptv && !hasStreamAddon) {
                            Muted("Cinemeta supplies title information. A torrent source appears here when a stream add-on offers one.")
                        }
                    } else {
                        detail.error?.let { Muted(it) }
                    }
                }
            }
            if (showTabs) {
                item("source-tabs") {
                    val tabs = listOf("All") + addonTabs
                    LazyRow(
                        Modifier.padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(tabs, key = { it }) { tabName ->
                            val isSelected = currentTab == tabName
                            val count = if (tabName == "All") detail.sources.size
                            else detail.sources.count { it.provider.equals(tabName, ignoreCase = true) }
                            Surface(
                                onClick = { selectedTab = tabName },
                                shape = RoundedCornerShape(18.dp),
                                color = if (isSelected) Porcelain else Slate,
                                border = if (isSelected) null else BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        tabName,
                                        color = if (isSelected) Ink else Porcelain,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    if (count > 0 || !detail.findingSources) {
                                        Box(
                                            Modifier.background(
                                                if (isSelected) Ink.copy(alpha = 0.12f) else Porcelain.copy(alpha = 0.14f),
                                                RoundedCornerShape(6.dp)
                                            ).padding(horizontal = 5.dp, vertical = 1.dp)
                                        ) {
                                            Text(
                                                "$count",
                                                color = if (isSelected) Ink else Porcelain,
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
            if (detail.sources.isNotEmpty()) {
                item("source-filters") {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (availableQualities.isNotEmpty()) {
                            item("q-any") {
                                SourceFilterChip("Any Quality", activeQuality == null) { qualityFilter = null }
                            }
                            items(availableQualities, key = { "q-$it" }) { q ->
                                SourceFilterChip(q, activeQuality.equals(q, ignoreCase = true)) {
                                    qualityFilter = if (activeQuality.equals(q, ignoreCase = true)) null else q
                                }
                            }
                        }
                        item("filter-cc") {
                            SourceFilterChip("CC", ccOnly) { ccOnly = !ccOnly }
                        }
                        items(SourceSortMode.entries, key = { "sort-${it.name}" }) { mode ->
                            SourceFilterChip("Sort: ${mode.label}", sortMode == mode) { sortMode = mode }
                        }
                    }
                }
            }
            if (filteredSources.isEmpty() && detail.sources.isNotEmpty()) {
                item("source-tab-empty") {
                    Muted(
                        if (activeQuality != null || ccOnly) "No sources match the active filters."
                        else "No sources available from $currentTab."
                    )
                }
            }
            items(
                chunked,
                key = { row ->
                    currentTab + "_" + sortMode.name + "_" + activeQuality.orEmpty() + "_" + ccOnly + "_" + row.first().value.sourceId + "_" + row.first().index
                }
            ) { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for ((_, source) in row) {
                        val isLastUsed = source.matchesSavedSource(lastUsedSource)
                        val dlState = model.downloads.state(title, detail.episode, source)
                        Box(Modifier.weight(1f)) {
                            SourceCard(
                                source = source,
                                p2p = model.p2p,
                                matchesQuality = sourceQuality(source)?.equals(model.defaultQuality, ignoreCase = true) == true,
                                isLastUsed = isLastUsed,
                                downloadState = dlState,
                                onDownload = { model.startDownload(title, detail.episode, source) },
                                onCancelDownload = { model.downloads.cancelDownload(title, detail.episode) },
                                onPlayDownloaded = { model.playOrPickSources(title, detail.episode) },
                                onDeleteDownload = { model.downloads.deleteCompleted(title, detail.episode) },
                                onInspect = { inspectedSource = source },
                                onClick = { model.selectSource(source) }
                            )
                        }
                    }
                    val remainder = columns - row.size
                    if (remainder > 0) repeat(remainder) { Spacer(Modifier.weight(1f)) }
                }
            }
            if (!detail.findingSources && detail.sources.isEmpty()) item("retry") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!title.iptv) {
                        PhoneAction("Add-ons", TvGlyph.LINK, primary = !hasStreamAddon) {
                            model.openSourceSetup(SettingsSection.ADDONS)
                        }
                    }
                    PhoneAction("Try again", TvGlyph.RETRY, primary = title.iptv || hasStreamAddon) {
                        model.pickSources(detail.episode, force = true)
                    }
                }
            }
        }
        inspectedSource?.let { src ->
            SourceDetails(
                source = src,
                onPlay = { model.selectSource(src) },
                onDownload = { model.startDownload(title, detail.episode, src) }
            ) { inspectedSource = null }
        }
    }
}

@Composable
private fun SourceFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (selected) Porcelain else Slate,
        border = if (selected) null else BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
    ) {
        Text(
            label,
            color = if (selected) Ink else Fog,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun SourceCard(
    source: Source,
    p2p: Boolean,
    matchesQuality: Boolean,
    isLastUsed: Boolean,
    downloadState: ActiveDownloadState,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onPlayDownloaded: () -> Unit,
    onDeleteDownload: () -> Unit,
    onInspect: () -> Unit,
    onClick: () -> Unit
) {
    val transport = if (source.url != null) "Direct" else if (p2p) "Torrent" else "Torrent off"
    val disabledTorrent = source.url == null && !p2p
    val quality = remember(source) { sourceQuality(source) }
    val seeds = remember(source) { source.seedCount() }
    val size = remember(source) { source.fileSize() }
    val origin = remember(source) { source.originName() }
    val hasSubs = remember(source) { source.hasSubtitles() }
    val releaseTitle = remember(source) { source.cleanedReleaseTitle() }
    val extraTags = remember(source) { source.extraLabelTags() }
    val headline = releaseTitle.ifBlank { extraTags.ifBlank { source.label } }
    val shape = RoundedCornerShape(14.dp)

    Box(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Slate, shape)
            .border(
                1.dp,
                if (isLastUsed) Porcelain.copy(alpha = 0.34f) else Color.White.copy(alpha = 0.08f),
                shape
            )
            .combinedClickable(
                role = Role.Button,
                onLongClick = onInspect,
                onLongClickLabel = "Source details",
                onClick = onClick
            )
    ) {
        if (isLastUsed) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 5.dp, top = 12.dp, bottom = 12.dp)
                    .width(3.dp)
                    .height(40.dp)
                    .background(Porcelain.copy(alpha = 0.88f), RoundedCornerShape(2.dp))
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(
                    start = if (isLastUsed) 16.dp else 14.dp,
                    end = 13.dp,
                    top = 12.dp,
                    bottom = 12.dp
                ),
            verticalArrangement = Arrangement.spacedBy(7.dp)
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
                    SourceHealthDot(source, inverted = false)
                    if (quality != null) {
                        Box(
                            Modifier
                                .background(Glacier.copy(alpha = 0.18f), RoundedCornerShape(6.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(quality, color = Glacier, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Box(
                        Modifier
                            .background(Porcelain.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(transport, color = Porcelain, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    if (matchesQuality) {
                        Glyph(TvGlyph.STAR_FILLED, Porcelain.copy(alpha = 0.90f), Modifier.size(13.dp))
                    }
                    if (isLastUsed) {
                        Row(
                            Modifier
                                .background(Porcelain.copy(alpha = 0.14f), CircleShape)
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Glyph(TvGlyph.CLOCK, Porcelain, Modifier.size(10.dp))
                            Text("Last used", color = Porcelain, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularDownloadControl(
                        state = downloadState,
                        diameter = 28.dp,
                        tint = Glacier,
                        onStart = onDownload,
                        onCancel = onCancelDownload,
                        onPlayDownloaded = onPlayDownloaded,
                        onDelete = onDeleteDownload
                    )
                    Glyph(
                        if (disabledTorrent) TvGlyph.SETTINGS else TvGlyph.PLAY,
                        Porcelain,
                        Modifier.size(16.dp)
                    )
                }
            }
            Text(
                headline,
                color = Porcelain,
                fontSize = 14.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(11.dp)
            ) {
                if (seeds != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Glyph(TvGlyph.PEERS, Fog, Modifier.size(12.dp))
                        Text("$seeds", color = Fog, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    }
                }
                if (size != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Glyph(TvGlyph.STORAGE, Fog, Modifier.size(12.dp))
                        Text(size, color = Fog, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    }
                }
                val originLabel = origin ?: source.provider.takeIf(String::isNotBlank)
                if (originLabel != null) {
                    Row(
                        Modifier.weight(1f, fill = false),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Glyph(TvGlyph.SERVER, Fog, Modifier.size(12.dp))
                        Text(originLabel, color = Fog, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (hasSubs) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        Glyph(TvGlyph.SUBTITLES, Fog, Modifier.size(12.dp))
                        Text("CC", color = Fog, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            if (downloadState.phase !is DownloadPhase.Idle) {
                val color = when (downloadState.phase) {
                    is DownloadPhase.Completed -> DownloadGreen
                    is DownloadPhase.Failed -> DownloadAmber
                    else -> Glacier
                }
                Text(
                    downloadState.statusText,
                    color = color,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
