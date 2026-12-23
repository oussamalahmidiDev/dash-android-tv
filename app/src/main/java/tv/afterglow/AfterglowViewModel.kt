package tv.afterglow

import android.app.Application
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class Tab(val title: String) {
    HOME("Home"), SEARCH("Search"), MOVIES("Movies"), SERIES("Series"), LIVE("Live TV"), SETTINGS("Settings")
}

internal enum class SettingsSection(val label: String) {
    IPTV("IPTV"), ADDONS("Add-ons"), PLAYBACK("Advanced")
}
internal enum class StatusPhase { WORKING, SUCCESS, ERROR }
internal data class SettingsStatus(val section: SettingsSection, val message: String, val phase: StatusPhase)

internal data class Details(
    val title: Title, val loading: Boolean = true, val episode: Episode? = null,
    val showSources: Boolean = false, val findingSources: Boolean = false,
    val sources: List<Source> = emptyList(), val error: String? = null, val sourceProgress: Float? = null
)

internal class AfterglowViewModel(application: Application) : AndroidViewModel(application) {
    private val library = Library(application)
    private val networkMonitor = NetworkMonitor(application)
    val downloads = DownloadManager(application, viewModelScope)
    private val progressWrites = Mutex()
    private val recentWrites = Mutex()
    private val favoriteWrites = Mutex()
    private var detailsJob: Job? = null
    private var sourceJob: Job? = null
    private var searchJob: Job? = null
    private var playerSourceJob: Job? = null
    private var dismissedPlaybackToken: Long? = null

    var ready by mutableStateOf(false); private set
    var isOffline by mutableStateOf(networkMonitor.isOffline.value); private set
    var busy by mutableStateOf(false); private set
    var needsSetup by mutableStateOf(false); private set
    var setupErrors by mutableStateOf(emptyList<String>()); private set
    var notice by mutableStateOf<String?>(null); private set
    var settingsStatus by mutableStateOf<SettingsStatus?>(null); private set
    var local by mutableStateOf(LocalLibrary()); private set
    var addons by mutableStateOf(emptyList<Addon>()); private set
    var loadingCinemeta by mutableStateOf(false); private set
    var shelves by mutableStateOf(emptyList<Shelf>()); private set
    var favorites by mutableStateOf(emptyList<Title>()); private set
    private var progress by mutableStateOf(emptyList<Resume>())
    private var recentChannels by mutableStateOf(emptyList<RecentChannel>())
    var p2p by mutableStateOf(false); private set
    var tab by mutableStateOf(Tab.HOME); private set
    var details by mutableStateOf<Details?>(null); private set
    var playback by mutableStateOf<PlayRequest?>(null); private set
    var playerMinimized by mutableStateOf(false); private set
    var sourceSetup by mutableStateOf<SettingsSection?>(null); private set
    var query by mutableStateOf(""); private set
    var searching by mutableStateOf(false); private set
    var results by mutableStateOf(emptyList<Title>()); private set
    var liveGroup by mutableStateOf<String?>(null); private set
    var catalog by mutableStateOf<String?>(null); private set
    var classify by mutableStateOf(false); private set
    var showDownloads by mutableStateOf(false); private set
    var recentSearches by mutableStateOf<List<String>>(emptyList()); private set
    var defaultQuality by mutableStateOf("1080p"); private set
    var defaultSubtitleLanguage by mutableStateOf("English"); private set
    var defaultAudioLanguage by mutableStateOf("Auto"); private set
    var audioPassthrough by mutableStateOf(false); private set
    var autoFallbackSource by mutableStateOf(false); private set
    var subtitleFontSize by mutableStateOf(22); private set
    var subtitleBgAlpha by mutableStateOf(0.72f); private set

    init {
        viewModelScope.launch {
            networkMonitor.isOffline.collect { offline ->
                isOffline = offline
            }
        }
        viewModelScope.launch {
            try {
                needsSetup = library.needsSetup()
                val saved = library.restore()
                local = saved.local
                addons = saved.addons
                shelves = saved.shelves
                favorites = saved.favorites
                progress = saved.progress
                saved.progress.forEach { item ->
                    item.source?.let { source ->
                        lastChosenSources.putIfAbsent(item.key, source)
                    }
                }
                recentChannels = saved.recentChannels
                p2p = saved.p2p
                recentSearches = saved.recentSearches
                defaultQuality = saved.defaultQuality
                defaultSubtitleLanguage = saved.defaultSubtitleLanguage
                defaultAudioLanguage = saved.defaultAudioLanguage
                audioPassthrough = saved.audioPassthrough
                autoFallbackSource = saved.autoFallbackSource
                subtitleFontSize = saved.subtitleFontSize
                subtitleBgAlpha = saved.subtitleBgAlpha
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notice = "Saved settings couldn’t be opened."
            } finally {
                ready = true
            }
            if (!needsSetup) {
                loadCinemetaCatalogs()
                checkDailyCatalogRefresh()
                startDailyCatalogRefreshLoop()
            }
        }
    }

    fun finishSetup(addIptv: Boolean, addTorrentio: Boolean) =
        change("Couldn’t save setup. Try again.") {
            setupErrors = emptyList()
            val errors = mutableListOf<String>()
            if (addIptv && local.playlists.none { it.url == STARTER_IPTV }) {
                val imported = attempt { library.importPlaylist(local, Playlist(STARTER_IPTV, allowHttp = true)) }
                if (imported != null) local = imported else errors += "Couldn’t import the public IPTV playlist."
            }
            if (addTorrentio && addons.none { it.url == STARTER_TORRENTIO.httpUrl()?.toString() }) {
                val addon = attempt { library.install(STARTER_TORRENTIO, false) }
                if (addon == null) errors += "Couldn’t install Torrentio."
                else {
                    val updated = addons.filterNot { it.key == addon.key } + addon
                    library.saveAddons(updated, shelves)
                    addons = updated
                }
            }
            setupErrors = errors
            if (errors.isEmpty()) {
                library.completeSetup()
                needsSetup = false
                viewModelScope.launch {
                    loadCinemetaCatalogs()
                    checkDailyCatalogRefresh()
                    startDailyCatalogRefreshLoop()
                }
            }
        }

    private var dailyRefreshJob: Job? = null

    private suspend fun checkDailyCatalogRefresh() {
        if (addons.none(Addon::enabled)) return
        val last = library.lastCatalogRefresh()
        val now = System.currentTimeMillis()
        if (now - last >= 86_400_000L) {
            try {
                val (updated, failed) = library.shelves(addons, shelves)
                if (updated.isNotEmpty()) {
                    library.saveAddons(addons, updated)
                    shelves = updated
                }
                if (failed < updated.size) {
                    library.saveCatalogRefresh(now)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep cached catalogs on daily refresh failure
            }
        }
    }

    private fun startDailyCatalogRefreshLoop() {
        dailyRefreshJob?.cancel()
        dailyRefreshJob = viewModelScope.launch {
            while (isActive) {
                delay(3_600_000L)
                if (!needsSetup) {
                    attempt { checkDailyCatalogRefresh() }
                }
            }
        }
    }

    private suspend fun loadCinemetaCatalogs() {
        val addon = addons.firstOrNull { it.url == CINEMETA_MANIFEST } ?: return
        val prefix = "${addon.key}/"
        val cached = shelves.filter { it.id.startsWith(prefix) }
        if (cached.size >= addon.catalogs.count { it.required.isEmpty() }) return

        loadingCinemeta = true
        try {
            val (loaded, _) = library.shelves(listOf(addon), cached)
            if (loaded.isEmpty()) return

            // Download without blocking Settings, then merge against the latest saved sources.
            snapshotFlow { busy }.first { !it }
            if (addon !in addons) return
            val existing = shelves.mapTo(hashSetOf(), Shelf::id)
            val newShelves = loaded.filterNot { it.id in existing }
            if (newShelves.isEmpty()) return

            busy = true
            try {
                val updated = shelves + newShelves
                library.saveAddons(addons, updated)
                shelves = updated
            } finally {
                busy = false
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Saved catalogs remain available and the user can refresh in Settings.
        } finally {
            loadingCinemeta = false
        }
    }

    override fun onCleared() {
        networkMonitor.close()
        downloads.close()
        super.onCleared()
    }

    fun go(next: Tab) {
        detailsJob?.cancel()
        sourceJob?.cancel()
        searchJob?.cancel()
        tab = next
        catalog = null
        details = null
        sourceSetup = null
        classify = false
        showDownloads = false
        notice = null
    }

    fun openCatalog(id: String?) { catalog = id; showDownloads = false; notice = null }
    fun openDownloads(show: Boolean) {
        if (show) {
            detailsJob?.cancel()
            sourceJob?.cancel()
            details = null
            catalog = null
            classify = false
            sourceSetup = null
        }
        showDownloads = show
        notice = null
    }
    fun group(value: String?) { liveGroup = value }
    fun showGroups(show: Boolean) { classify = show; notice = null }

    private fun change(fallback: String, action: suspend () -> Unit) {
        if (busy || !ready) return
        busy = true
        notice = null
        viewModelScope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { notice = failure.display(fallback) }
            finally { busy = false }
        }
    }

    private fun settingsChange(
        section: SettingsSection, pending: String, fallback: String, action: suspend () -> String
    ) = change(fallback) {
        settingsStatus = SettingsStatus(section, pending, StatusPhase.WORKING)
        try {
            settingsStatus = SettingsStatus(section, action(), StatusPhase.SUCCESS)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            settingsStatus = SettingsStatus(section, failure.display(fallback), StatusPhase.ERROR)
            throw failure
        }
    }

    fun installAddon(url: String, http: Boolean, success: () -> Unit) =
        settingsChange(SettingsSection.ADDONS, "Installing add-on…", "Couldn’t install this add-on. Check its URL and try again.") {
            val addon = library.install(url, http)
            val next = addons.filterNot { it.key == addon.key } + addon
            val hasCatalogs = addon.catalogs.any { it.required.isEmpty() }
            val retained = if (hasCatalogs) shelves else shelves.filterNot { it.id.startsWith("${addon.key}/") }
            library.saveAddons(next, retained)
            addons = next
            shelves = retained
            success()
            val catalogFailed = hasCatalogs && refreshCatalogsInternal() > 0
            if (catalogFailed) "Added ${addon.name}. Some catalogs couldn’t refresh."
            else "Added ${addon.name}."
        }

    fun toggleAddon(addon: Addon) = change("Couldn’t update the add-on.") {
        val nextEnabled = !addon.enabled
        val updated = addon.copy(enabled = nextEnabled)
        val next = addons.map { if (it.key == addon.key) updated else it }
        addons = next
        library.saveAddons(next, shelves)
        if (nextEnabled) {
            val hasCatalogs = addon.catalogs.any { it.required.isEmpty() }
            val missing = hasCatalogs && shelves.none { it.id.startsWith("${addon.key}/") }
            if (missing) {
                attempt { refreshCatalogsInternal() }
            }
        }
        notice = if (nextEnabled) "Enabled ${addon.name}." else "Disabled ${addon.name}."
    }

    fun updateAddon(addon: Addon, newUrl: String, http: Boolean, success: () -> Unit) =
        settingsChange(SettingsSection.ADDONS, "Updating add-on…", "Couldn’t update this add-on. Check its URL and try again.") {
            val updated = library.install(newUrl, http).copy(enabled = addon.enabled)
            val next = addons.map { if (it.key == addon.key) updated else it }.distinctBy(Addon::key)
            val hasCatalogs = updated.catalogs.any { it.required.isEmpty() }
            val retained = shelves.filterNot { it.id.startsWith("${addon.key}/") }
            library.saveAddons(next, retained)
            addons = next
            shelves = retained
            success()
            val catalogFailed = hasCatalogs && updated.enabled && refreshCatalogsInternal() > 0
            if (catalogFailed) "Updated ${updated.name}. Some catalogs couldn’t refresh."
            else "Updated ${updated.name}."
        }

    fun removeAddon(addon: Addon) = change("Couldn’t remove the add-on.") {
        val next = addons.filterNot { it.key == addon.key }
        val nextShelves = shelves.filterNot { it.id.startsWith("${addon.key}/") }
        library.saveAddons(next, nextShelves)
        addons = next
        shelves = nextShelves
        notice = "Removed ${addon.name}."
    }

    fun refreshCatalogs() =
        settingsChange(SettingsSection.ADDONS, "Refreshing catalogs…", "Couldn’t refresh add-on catalogs.") {
            val failed = refreshCatalogsInternal()
            library.saveCatalogRefresh(System.currentTimeMillis())
            if (failed > 0) "Some catalogs couldn’t refresh. Saved titles are still available."
            else "Catalogs refreshed."
        }

    private suspend fun refreshCatalogsInternal(): Int {
        val (updated, failed) = library.shelves(addons, shelves)
        library.saveAddons(addons, updated)
        shelves = updated
        return failed
    }

    fun nextPage(shelf: Shelf) = change("Couldn’t load more titles. Try again.") {
        val updated = library.next(addons, shelf)
        val next = shelves.map { if (it.id == updated.id) updated else it }
        library.saveAddons(addons, next)
        shelves = next
    }

    fun importPlaylist(
        url: String,
        guide: String,
        http: Boolean,
        showGroups: Boolean,
        editing: Playlist? = null,
        success: () -> Unit = {}
    ) =
        settingsChange(
            SettingsSection.IPTV,
            if (editing != null) "Updating IPTV playlist…" else "Importing IPTV playlist…",
            "Couldn’t import the feeds. Check the URLs and try again."
        ) {
            val target = Playlist(
                url = url.trim(),
                guide = guide.trim(),
                allowHttp = http,
                enabled = editing?.enabled ?: true
            )
            local = library.importPlaylist(local, target, replaceKey = editing?.key)
            liveGroup = null
            success()
            if (showGroups) classify = true
            val action = if (editing != null) "Playlist updated." else "Playlist added."
            "$action ${local.entries.size} total entries across ${local.activeFeeds.size} active ${if (local.activeFeeds.size == 1) "playlist" else "playlists"}."
        }

    fun togglePlaylist(playlist: Playlist) = change("Couldn’t update the playlist.") {
        val nextEnabled = !playlist.enabled
        local = library.togglePlaylist(local, playlist.key)
        liveGroup = null
        notice = if (nextEnabled) "Enabled ${playlist.displayName}." else "Disabled ${playlist.displayName}."
    }

    fun refreshPlaylist(playlist: Playlist) =
        settingsChange(SettingsSection.IPTV, "Refreshing ${playlist.displayName}…", "Couldn’t refresh ${playlist.displayName}.") {
            local = library.importPlaylist(local, playlist, replaceKey = playlist.key)
            "Refreshed ${playlist.displayName}. ${local.entries.size} total entries available."
        }

    fun refreshAllPlaylists() =
        settingsChange(SettingsSection.IPTV, "Refreshing IPTV playlists…", "Couldn’t refresh IPTV playlists.") {
            val (updated, failed) = library.refreshAllPlaylists(local)
            local = updated
            if (failed > 0) "Some playlists couldn’t refresh. ${local.entries.size} entries still available."
            else "All active playlists refreshed. ${local.entries.size} entries available."
        }

    fun classify(group: String, kind: Kind) = change("Couldn’t save the playlist group.") {
        local = library.classify(local, group, kind)
        if (liveGroup == group && kind != Kind.LIVE) liveGroup = null
    }

    fun removePlaylist(playlist: Playlist) = change("Couldn’t remove the playlist.") {
        local = library.removePlaylist(local, playlist.key)
        liveGroup = null
        if (!local.hasPlaylists) classify = false
        notice = "Removed ${playlist.displayName}."
    }

    fun setPeerPlayback(enabled: Boolean) =
        settingsChange(SettingsSection.PLAYBACK, "Saving playback setting…", "Couldn’t save this setting.") {
            library.p2p(enabled)
            p2p = enabled
            if (enabled) "Torrent playback enabled." else "Torrent playback disabled."
        }

    fun search(text: String) {
        val previousTerm = query.trim()
        query = text
        val term = text.trim()
        if (term == previousTerm) return

        searchJob?.cancel()
        if (term.isEmpty()) {
            results = emptyList()
            searching = false
            return
        }
        searching = true
        searchJob = viewModelScope.launch {
            try {
                delay(180)
                val disabledKeys = addons.filterNot(Addon::enabled).mapTo(hashSetOf(), Addon::key)
                val cached = library.searchCached(local, shelves, term, disabledKeys)
                results = cached
                if (addons.any { addon -> addon.enabled && addon.catalogs.any(Catalog::search) }) {
                    delay(200)
                    val found = library.searchAddons(addons, term)
                    results = (cached + found).distinctBy(Title::key)
                }
            } finally {
                if (isActive) searching = false
            }
        }
    }

    fun addRecentSearch(text: String) {
        val term = text.trim()
        if (term.length < 2) return
        val updated = (listOf(term) + recentSearches.filterNot { it.equals(term, ignoreCase = true) }).take(10)
        recentSearches = updated
        viewModelScope.launch { attempt { library.saveRecentSearches(updated) } }
    }

    fun clearRecentSearches() {
        recentSearches = emptyList()
        viewModelScope.launch { attempt { library.saveRecentSearches(emptyList()) } }
    }

    fun removeRecentSearch(term: String) {
        val updated = recentSearches.filterNot { it.equals(term, ignoreCase = true) }
        recentSearches = updated
        viewModelScope.launch { attempt { library.saveRecentSearches(updated) } }
    }

    fun updateDefaultQuality(quality: String) {
        defaultQuality = quality
        viewModelScope.launch { attempt { library.saveDefaultQuality(quality) } }
    }

    fun updateDefaultSubtitleLanguage(lang: String) {
        defaultSubtitleLanguage = lang
        viewModelScope.launch { attempt { library.saveDefaultSubtitleLanguage(lang) } }
    }

    fun updateDefaultAudioLanguage(lang: String) {
        defaultAudioLanguage = lang
        viewModelScope.launch { attempt { library.saveDefaultAudioLanguage(lang) } }
    }

    fun updateAudioPassthrough(enabled: Boolean) {
        audioPassthrough = enabled
        viewModelScope.launch { attempt { library.saveAudioPassthrough(enabled) } }
    }

    fun updateAutoFallbackSource(enabled: Boolean) {
        autoFallbackSource = enabled
        viewModelScope.launch { attempt { library.saveAutoFallbackSource(enabled) } }
    }

    fun updateSubtitleFontSize(sizeSp: Int) {
        subtitleFontSize = sizeSp
        viewModelScope.launch { attempt { library.saveSubtitleFontSize(sizeSp) } }
    }

    fun updateSubtitleBgAlpha(alpha: Float) {
        subtitleBgAlpha = alpha
        viewModelScope.launch { attempt { library.saveSubtitleBgAlpha(alpha) } }
    }

    val continueWatching by derivedStateOf {
        val channels = recentChannels.mapNotNull { recent ->
            local.channelIndex[recent.id]?.let { Resume(it, null, 0L, recent.updated) }
        }
        (latestResumes(progress) + channels).sortedByDescending(Resume::updated)
    }

    fun removeFromContinueWatching(title: Title) {
        playback?.takeIf { it.title.key == title.key }?.let { dismissedPlaybackToken = it.token }
        if (title.kind == Kind.LIVE) {
            recentChannels = recentChannels.filterNot { it.id == title.id }
            saveRecentChannels()
        } else {
            val keys = progress.filter { it.title.key == title.key }.map(Resume::key)
            progress = progress.filterNot { it.title.key == title.key }
            viewModelScope.launch {
                progressWrites.withLock { attempt { library.clearProgress(keys) } }
            }
        }
    }

    fun markWatched(title: Title, episode: Episode? = null) {
        if (title.kind == Kind.LIVE) return
        val key = playbackKey(title, episode)
        val existing = progress.firstOrNull { it.key == key }
        val updated = Resume(
            title = title,
            episode = episode,
            position = 0L,
            updated = System.currentTimeMillis(),
            duration = existing?.duration,
            source = existing?.source ?: lastChosenSources[key],
            subtitleUrl = existing?.subtitleUrl,
            subtitleLanguage = existing?.subtitleLanguage,
            subtitleDelayMs = existing?.subtitleDelayMs ?: 0L,
            ended = true,
            subtitleMode = existing?.subtitleMode,
            subtitleLabel = existing?.subtitleLabel,
            subtitleTrackIndex = existing?.subtitleTrackIndex
        )
        progress = listOf(updated) + progress.filterNot { it.key == key }
        viewModelScope.launch {
            progressWrites.withLock { attempt { library.progress(key, updated) } }
        }
    }

    fun markUnwatched(title: Title, episode: Episode? = null) {
        if (title.kind == Kind.LIVE) return
        val key = playbackKey(title, episode)
        progress = progress.filterNot { it.key == key }
        viewModelScope.launch {
            progressWrites.withLock { attempt { library.clearProgress(listOf(key)) } }
        }
    }

    fun openSourcePickerFor(title: Title, episode: Episode? = null) {
        if (title.kind == Kind.LIVE) {
            open(title)
            return
        }
        detailsJob?.cancel()
        sourceJob?.cancel()
        val existing = getResume(title, episode)
        targetResumePosition = existing?.takeIf(Resume::canResume)?.position
        details = Details(title, episode = episode, showSources = true, loading = false)
        pickSources(episode)
    }

    private fun saveRecentChannels() {
        viewModelScope.launch {
            recentWrites.withLock { attempt { library.recentChannels(recentChannels) } }
        }
    }

    fun markChannelWatched(request: PlayRequest) {
        if (request.title.kind != Kind.LIVE || playback?.token != request.token ||
            dismissedPlaybackToken == request.token) return
        val id = request.title.id
        val watched = RecentChannel(id, System.currentTimeMillis())
        recentChannels = (listOf(watched) + recentChannels.filterNot { it.id == id }).take(20)
        saveRecentChannels()
    }

    suspend fun featuredDetails(title: Title): Title = attempt { library.detail(addons, title) } ?: title

    var targetResumePosition by mutableStateOf<Long?>(null); private set

    fun open(title: Title) {
        if (title.kind == Kind.LIVE) {
            val entryId = title.id.removePrefix("iptv:")
            val entry = local.entryIndex[entryId] ?: return
            start(title, null, Source("IPTV", entry.title, entry.url, mime = entry.mime,
                allowHttp = local.allowHttpFor(entryId), headers = entry.headers))
            return
        }
        detailsJob?.cancel()
        sourceJob?.cancel()
        details = Details(title)
        detailsJob = viewModelScope.launch {
            val expanded = attempt { library.detail(addons, title) } ?: title
            if (details?.title?.key == title.key) {
                details = details?.copy(title = expanded, loading = false)
            }
        }
    }

    fun pickSources(episode: Episode?, force: Boolean = false) {
        val title = details?.title ?: return
        sourceJob?.cancel()
        details = details?.copy(episode = episode, showSources = true, findingSources = true,
            sources = emptyList(), error = null, sourceProgress = null)
        sourceJob = viewModelScope.launch {
            try {
                var completed = 0
                library.sources(addons, local, title, episode, force = force) { batch, total ->
                    withContext(Dispatchers.Main) {
                        completed++
                        details = details?.let {
                            val combined = (it.sources + batch).distinctBy { s -> Triple(s.url, s.magnet, s.fileIndex) }
                            it.copy(sources = combined, sourceProgress = completed.toFloat() / total)
                        }
                    }
                }
                details = details?.copy(findingSources = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                details = details?.copy(findingSources = false, error = failure.display("Couldn’t load streams."))
            }
        }
    }

    fun backFromDetails() {
        sourceJob?.cancel()
        if (details?.showSources == true) details = details?.copy(showSources = false)
        else {
            detailsJob?.cancel()
            details = null
        }
    }

    fun openSourceSetup(section: SettingsSection) {
        if (details?.showSources == true) sourceSetup = section
    }

    fun closeSourceSetup() {
        sourceSetup = null
        details?.let { pickSources(it.episode) }
    }

    val lastChosenSources = mutableMapOf<String, Source>()
    var playerSources by mutableStateOf<List<Source>>(emptyList()); private set
    var loadingPlayerSources by mutableStateOf(false); private set

    fun loadSourcesForPlayer(title: Title, episode: Episode?) {
        playerSourceJob?.cancel()
        val known = details?.takeIf {
            it.showSources && it.title.key == title.key && it.episode?.id == episode?.id
                && !it.findingSources && it.sources.isNotEmpty()
        }
        playerSources = known?.sources.orEmpty()
        loadingPlayerSources = known == null
        if (known != null) return

        playerSourceJob = viewModelScope.launch {
            try {
                playerSources = library.sources(addons, local, title, episode)
                loadingPlayerSources = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                loadingPlayerSources = false
            }
        }
    }

    fun rememberSource(title: Title, episode: Episode?, source: Source) {
        val key = playbackKey(title, episode)
        lastChosenSources[key] = source
        val current = playback
        if (current != null && current.token == dismissedPlaybackToken &&
            playbackKey(current.title, current.episode) == key) return
        val existing = progress.firstOrNull { it.key == key }
        val updated = if (existing != null) {
            existing.copy(source = source)
        } else {
            Resume(title, episode, 0L, System.currentTimeMillis(), null, source)
        }
        progress = listOf(updated) + progress.filterNot { it.key == key }
        viewModelScope.launch {
            progressWrites.withLock { attempt { library.progress(key, updated) } }
        }
    }

    fun selectSource(source: Source) {
        val active = details ?: return
        if (source.url == null && !p2p) {
            openSourceSetup(SettingsSection.PLAYBACK)
            return
        }
        val targetPos = targetResumePosition
        targetResumePosition = null
        rememberSource(active.title, active.episode, source)
        start(active.title, active.episode, source, targetPos)
    }

    fun savedPlayableSource(title: Title, episode: Episode?): Source? {
        val key = playbackKey(title, episode)
        val source = lastChosenSources[key] ?: getResume(title, episode)?.source ?: return null
        return source.takeIf { it.url != null || p2p }
    }

    fun hasSavedPlayableSource(title: Title, episode: Episode?): Boolean =
        savedPlayableSource(title, episode) != null

    fun downloadedSource(title: Title, episode: Episode?): Source? {
        val file = downloads.completedFile(title, episode) ?: return null
        return Source(
            provider = "Downloaded",
            label = "Offline File",
            url = android.net.Uri.fromFile(file).toString(),
            allowHttp = true
        )
    }

    fun isDownloaded(title: Title, episode: Episode?): Boolean =
        downloads.completedFile(title, episode) != null

    fun startDownload(title: Title, episode: Episode?, source: Source) {
        if (source.isTorrent && !p2p) {
            p2p = true
            viewModelScope.launch { attempt { library.p2p(true) } }
        }
        downloads.startDownload(title, episode, source)
    }

    fun downloadOrPickSource(title: Title, episode: Episode?) {
        if (title.kind == Kind.LIVE) return
        val saved = savedPlayableSource(title, episode)
        if (saved != null) {
            startDownload(title, episode, saved)
            return
        }
        viewModelScope.launch {
            val found = attempt { library.sources(addons, local, title, episode) }.orEmpty()
            val best = pickBestSource(found, defaultQuality, p2p)
                ?: pickBestSource(found, defaultQuality, p2p = true)
            if (best != null) {
                startDownload(title, episode, best)
            } else {
                openSourcePickerFor(title, episode)
            }
        }
    }

    fun playOrPickSources(title: Title, episode: Episode?, fromBeginning: Boolean = false) {
        val existing = getResume(title, episode)
        val targetPos = when {
            fromBeginning -> 0L
            existing?.canResume == true -> existing.position
            else -> 0L
        }
        val offlineSource = downloadedSource(title, episode)
        if (offlineSource != null) {
            start(title, episode, offlineSource, targetPos, reuse = !fromBeginning)
            return
        }
        val savedSource = savedPlayableSource(title, episode)
        if (savedSource != null) {
            start(title, episode, savedSource, targetPos, reuse = !fromBeginning)
        } else {
            targetResumePosition = if (fromBeginning) 0L else existing?.takeIf(Resume::canResume)?.position
            if (details?.title?.key != title.key) {
                details = Details(title, episode = episode, showSources = true, loading = false)
            }
            pickSources(episode)
        }
    }

    fun openContinueWatching(resume: Resume) {
        if (resume.title.kind == Kind.LIVE) {
            open(resume.title)
            return
        }
        val targetPos = if (resume.canResume) resume.position else 0L
        val offlineSource = downloadedSource(resume.title, resume.episode)
        if (offlineSource != null) {
            start(resume.title, resume.episode, offlineSource, targetPos, reuse = true)
            return
        }
        val savedSource = savedPlayableSource(resume.title, resume.episode)
        open(resume.title)
        if (savedSource != null) {
            start(
                resume.title,
                resume.episode,
                savedSource,
                targetPos,
                reuse = true
            )
        }
    }

    fun resumePlayback(title: Title, resume: Resume, fromBeginning: Boolean = false) {
        val targetPos = if (fromBeginning) 0L else resume.position
        val offlineSource = downloadedSource(title, resume.episode)
        if (offlineSource != null) {
            start(title, resume.episode, offlineSource, targetPos, reuse = !fromBeginning)
            return
        }
        val key = playbackKey(title, resume.episode)
        val savedSource = lastChosenSources[key] ?: resume.source
        if (savedSource != null && (savedSource.url != null || p2p)) {
            start(title, resume.episode, savedSource, targetPos, reuse = !fromBeginning)
        } else {
            targetResumePosition = targetPos
            pickSources(resume.episode)
        }
    }

    fun changeSource() {
        val current = playback ?: return
        val title = current.title
        val episode = current.episode
        val pos = current.resume
        exitPlayback()
        details = Details(title, episode = episode, showSources = true)
        targetResumePosition = pos
        pickSources(episode)
    }

    private fun start(
        title: Title, episode: Episode?, source: Source, startPosition: Long? = null, reuse: Boolean = true
    ) {
        val key = playbackKey(title, episode)
        val current = playback
        if (playerMinimized && current != null && playbackKey(current.title, current.episode) == key
            && current.source == source && reuse) {
            expandPlayer()
            return
        }
        playerSourceJob?.cancel()
        playerMinimized = false
        val pos = startPosition ?: (getResume(title, episode)?.takeIf(Resume::canResume)?.position ?: 0)
        playback = PlayRequest(title, episode, source, pos)
    }

    fun minimize() {
        if (playback != null) playerMinimized = true
    }

    fun expandPlayer() { playerMinimized = false }

    fun switchPlayerSource(source: Source, currentPosition: Long? = null) {
        val current = playback ?: return
        val resumePos = currentPosition?.takeIf { it > 0L } ?: current.resume
        rememberSource(current.title, current.episode, source)
        playback = current.copy(source = source, resume = resumePos)
    }

    fun openEpisodeSources(title: Title, episode: Episode) {
        exitPlayback()
        val baseTitle = details?.title?.takeIf { it.key == title.key } ?: title
        details = Details(baseTitle, loading = false)
        playOrPickSources(baseTitle, episode)
    }

    fun autoPlayNextEpisode(title: Title, nextEpisode: Episode) {
        val baseTitle = details?.title?.takeIf { it.key == title.key } ?: title
        val offlineSource = downloadedSource(baseTitle, nextEpisode)
        if (offlineSource != null) {
            details = Details(baseTitle, loading = false)
            start(baseTitle, nextEpisode, offlineSource, startPosition = 0L, reuse = false)
            return
        }
        val savedSource = savedPlayableSource(baseTitle, nextEpisode)
        if (savedSource != null) {
            details = Details(baseTitle, loading = false)
            start(baseTitle, nextEpisode, savedSource, startPosition = 0L, reuse = false)
            return
        }
        playerSourceJob?.cancel()
        playerSourceJob = viewModelScope.launch {
            val found = attempt { library.sources(addons, local, baseTitle, nextEpisode) }.orEmpty()
            val best = pickBestSource(found, defaultQuality, p2p)
            if (best != null) {
                rememberSource(baseTitle, nextEpisode, best)
                details = Details(baseTitle, loading = false)
                start(baseTitle, nextEpisode, best, startPosition = 0L, reuse = false)
            } else {
                openEpisodeSources(baseTitle, nextEpisode)
            }
        }
    }

    fun nextFallbackSource(current: Source, tried: List<Source>): Source? {
        val pool = (playerSources + details?.sources.orEmpty())
            .distinctBy { Triple(it.url, it.magnet, it.fileIndex) }
            .filter { candidate ->
                (candidate.url != null || p2p) &&
                    !candidate.matchesSavedSource(current) &&
                    tried.none { prev -> candidate.matchesSavedSource(prev) }
            }
        return pickBestSource(pool, defaultQuality, p2p)
    }

    fun switchLiveChannel(delta: Int): Boolean {
        val current = playback ?: return false
        if (current.title.kind != Kind.LIVE) return false
        val channels = local.liveTitles
        val filtered = when (liveGroup) {
            null -> channels
            "\u0000favorites" -> {
                val favKeys = favorites.asSequence().filter { it.kind == Kind.LIVE }.mapTo(hashSetOf(), Title::key)
                channels.filter { it.key in favKeys }
            }
            else -> channels.filter { it.group == liveGroup }
        }.ifEmpty { channels }
        if (filtered.size <= 1) return false
        val idx = filtered.indexOfFirst { it.key == current.title.key }
        val nextIdx = if (idx < 0) 0 else (idx + delta + filtered.size) % filtered.size
        val next = filtered[nextIdx]
        if (next.key == current.title.key) return false
        open(next)
        return true
    }

    fun currentLiveProgram(title: Title, now: Long = System.currentTimeMillis()): Program? {
        if (title.kind != Kind.LIVE) return null
        val entry = local.entryIndex[title.id.removePrefix("iptv:")] ?: return null
        val guide = local.schedule[entry.channelId].orEmpty()
        return guide.lastOrNull { it.start <= now && it.end > now }
    }

    suspend fun getSubtitles(title: Title, episode: Episode?): List<Subtitle> {
        return library.fetchSubtitles(addons, title, episode)
    }

    fun getResume(title: Title, episode: Episode?): Resume? {
        val key = playbackKey(title, episode)
        progress.firstOrNull { it.key == key }?.let { return it }
        if (episode?.season != null && episode.number != null) {
            return progress.firstOrNull {
                it.title.key == title.key &&
                    it.episode?.season == episode.season &&
                    it.episode.number == episode.number
            }
        }
        return null
    }

    fun latestTitleProgress(title: Title): Resume? = latestTitleActivity(progress, title.key)

    fun saveSubtitlePreference(
        request: PlayRequest,
        subtitleMode: String? = null,
        subtitleUrl: String? = null,
        subtitleLanguage: String? = null,
        subtitleLabel: String? = null,
        subtitleTrackIndex: Int? = null,
        subtitleDelayMs: Long? = null,
        updateSubtitleSelection: Boolean = false
    ) {
        if (request.title.kind == Kind.LIVE || dismissedPlaybackToken == request.token) return
        val key = playbackKey(request.title, request.episode)
        val prev = progress.firstOrNull { it.key == key }
        val base = prev ?: Resume(
            request.title, request.episode, 0L, System.currentTimeMillis(), null,
            lastChosenSources[key] ?: request.source
        )
        val updated = base.copy(
            source = lastChosenSources[key] ?: base.source ?: request.source,
            subtitleMode = if (updateSubtitleSelection) subtitleMode else base.subtitleMode,
            subtitleUrl = if (updateSubtitleSelection) subtitleUrl else base.subtitleUrl,
            subtitleLanguage = if (updateSubtitleSelection) subtitleLanguage else base.subtitleLanguage,
            subtitleLabel = if (updateSubtitleSelection) subtitleLabel else base.subtitleLabel,
            subtitleTrackIndex = if (updateSubtitleSelection) subtitleTrackIndex else base.subtitleTrackIndex,
            subtitleDelayMs = subtitleDelayMs ?: base.subtitleDelayMs
        )
        progress = listOf(updated) + progress.filterNot { it.key == key }
        viewModelScope.launch {
            progressWrites.withLock { attempt { library.progress(key, updated) } }
        }
    }

    fun exitPlayback() {
        playerSourceJob?.cancel()
        playback = null
        playerMinimized = false
    }

    fun toggleFavorite(title: Title, onSaved: (Boolean) -> Unit = {}) {
        if (!ready) return
        val previous = favorites
        val added = previous.none { it.key == title.key }
        favorites = if (added) previous + title else previous.filterNot { it.key == title.key }
        onSaved(added)
        viewModelScope.launch {
            favoriteWrites.withLock {
                try {
                    library.favorite(title, added)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    favorites = previous
                    notice = failure.display("Couldn’t update favorites.")
                }
            }
        }
    }

    fun record(
        request: PlayRequest, position: Long, duration: Long, ended: Boolean,
        subtitleUrl: String? = null, subtitleLanguage: String? = null, subtitleDelayMs: Long? = null,
        clearSubtitle: Boolean = false
    ) {
        if (request.title.kind == Kind.LIVE || dismissedPlaybackToken == request.token ||
            (!ended && position < 1_000L)) return
        val key = playbackKey(request.title, request.episode)
        val prev = progress.firstOrNull { it.key == key }
        val knownDuration = duration.takeIf { it > 0 } ?: prev?.duration
        val completed = ended || isPositionWatched(position, knownDuration)
        if (completed && prev?.ended == true) return
        val item = Resume(
            request.title, request.episode, if (ended) 0L else position, System.currentTimeMillis(), knownDuration,
            lastChosenSources[key] ?: request.source,
            subtitleUrl = if (clearSubtitle) null else (subtitleUrl ?: prev?.subtitleUrl),
            subtitleLanguage = if (clearSubtitle) null else (subtitleLanguage ?: prev?.subtitleLanguage),
            subtitleDelayMs = subtitleDelayMs ?: prev?.subtitleDelayMs ?: 0L,
            ended = completed,
            subtitleMode = if (clearSubtitle) null else (if (subtitleUrl != null) "external" else prev?.subtitleMode),
            subtitleLabel = if (clearSubtitle) null else prev?.subtitleLabel,
            subtitleTrackIndex = if (clearSubtitle) null else prev?.subtitleTrackIndex
        )
        progress = listOf(item) + progress.filterNot { it.key == key }
        viewModelScope.launch {
            progressWrites.withLock { attempt { library.progress(key, item) } }
        }
    }
}

private fun Exception.display(fallback: String) = (this as? FeedError)?.message ?: fallback
