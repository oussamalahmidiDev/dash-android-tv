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
    private val progressWrites = Mutex()
    private val recentWrites = Mutex()
    private var detailsJob: Job? = null
    private var sourceJob: Job? = null
    private var searchJob: Job? = null
    private var playerSourceJob: Job? = null
    private var dismissedPlaybackToken: Long? = null

    var ready by mutableStateOf(false); private set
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
    var recentSearches by mutableStateOf<List<String>>(emptyList()); private set
    var defaultQuality by mutableStateOf("1080p"); private set
    var defaultSubtitleLanguage by mutableStateOf("English"); private set

    init {
        viewModelScope.launch {
            try {
                needsSetup = library.needsSetup()
                val saved = library.restore()
                local = saved.local
                addons = saved.addons
                shelves = saved.shelves
                favorites = saved.favorites
                progress = saved.progress
                recentChannels = saved.recentChannels
                p2p = saved.p2p
                recentSearches = saved.recentSearches
                defaultQuality = saved.defaultQuality
                defaultSubtitleLanguage = saved.defaultSubtitleLanguage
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
            if (addIptv && local.playlist?.url != STARTER_IPTV) {
                val imported = attempt { library.import(Playlist(STARTER_IPTV, allowHttp = true)) }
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

    fun go(next: Tab) {
        detailsJob?.cancel()
        sourceJob?.cancel()
        tab = next
        catalog = null
        details = null
        sourceSetup = null
        classify = false
        notice = null
    }

    fun openCatalog(id: String?) { catalog = id; notice = null }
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

    fun importPlaylist(url: String, guide: String, http: Boolean, showGroups: Boolean) =
        settingsChange(SettingsSection.IPTV, if (showGroups) "Importing IPTV feeds…" else "Refreshing IPTV feeds…",
            "Couldn’t import the feeds. Check the URLs and try again.") {
            val prior = local.playlist
            val groups = prior?.groups?.takeIf { prior.url == url.httpUrl()?.toString() }.orEmpty()
            val hadPlaylist = prior != null
            local = library.import(Playlist(url.trim(), guide.trim(), http, groups))
            liveGroup = null
            classify = showGroups
            if (hadPlaylist) "Playlist refreshed. ${local.entries.size} entries available."
            else "Playlist imported. ${local.entries.size} entries available."
        }

    fun setPlaylistHttp(enabled: Boolean) =
        settingsChange(SettingsSection.IPTV, "Saving IPTV connection setting…", "Couldn’t save the IPTV connection setting.") {
            local = library.setPlaylistHttp(local, enabled)
            if (enabled) "HTTP allowed for this playlist." else "HTTPS required for this playlist."
        }

    fun refreshPlaylist() {
        val playlist = local.playlist ?: return
        importPlaylist(playlist.url, playlist.guide, playlist.allowHttp, false)
    }

    fun classify(group: String, kind: Kind) = change("Couldn’t save the playlist group.") {
        local = library.classify(local, group, kind)
        if (liveGroup == group && kind != Kind.LIVE) liveGroup = null
    }

    fun removePlaylist() = change("Couldn’t remove the playlist.") {
        library.removePlaylist()
        local = LocalLibrary()
        liveGroup = null
        classify = false
        notice = "Playlist removed."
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
                if (cached.isNotEmpty()) addRecentSearch(term)
                if (addons.any { addon -> addon.enabled && addon.catalogs.any(Catalog::search) }) {
                    delay(200)
                    val found = library.searchAddons(addons, term)
                    results = (cached + found).distinctBy(Title::key)
                    if (results.isNotEmpty()) addRecentSearch(term)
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
            val entry = local.entryIndex[title.id.removePrefix("iptv:")] ?: return
            start(title, null, Source("IPTV", entry.title, entry.url, mime = entry.mime,
                allowHttp = local.playlist?.allowHttp == true))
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
                            it.copy(sources = it.sources + batch, sourceProgress = completed.toFloat() / total)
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

    fun playEpisodeAuto(title: Title, episode: Episode?) {
        if (title.kind == Kind.LIVE) {
            open(title)
            return
        }
        val key = playbackKey(title, episode)
        val resume = getResume(title, episode)
        val savedSource = resume?.source ?: lastChosenSources[key]
        if (savedSource != null && (savedSource.url != null || p2p)) {
            val targetPos = resume?.takeIf(Resume::canResume)?.position ?: 0L
            start(title, episode, savedSource, targetPos)
            return
        }

        val cached = library.getCachedSources(title, episode)
        if (cached != null) {
            val best = pickBestSource(cached, defaultQuality, p2p)
            if (best != null) {
                rememberSource(title, episode, best)
                start(title, episode, best, 0L)
                return
            }
        }

        sourceJob?.cancel()
        details = (details ?: Details(title, loading = false)).copy(
            episode = episode, showSources = true, findingSources = true,
            sources = emptyList(), error = null, sourceProgress = null
        )
        sourceJob = viewModelScope.launch {
            try {
                var autoPlayed = false
                var completed = 0
                library.sources(addons, local, title, episode) { batch, total ->
                    withContext(Dispatchers.Main) {
                        completed++
                        val current = details ?: return@withContext
                        val combined = current.sources + batch
                        details = current.copy(sources = combined, sourceProgress = completed.toFloat() / total)
                        if (!autoPlayed && details?.episode?.id == episode?.id) {
                            val best = pickBestSource(combined, defaultQuality, p2p)
                            if (best != null) {
                                val qMatch = sourceQuality(best)?.equals(defaultQuality, ignoreCase = true) == true
                                if (qMatch || completed == total) {
                                    autoPlayed = true
                                    selectSource(best)
                                }
                            }
                        }
                    }
                }
                details = details?.copy(findingSources = false)
                if (!autoPlayed && details?.episode?.id == episode?.id) {
                    val all = details?.sources.orEmpty()
                    val best = pickBestSource(all, defaultQuality, p2p)
                    if (best != null) selectSource(best)
                }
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

    fun resumePlayback(title: Title, resume: Resume, fromBeginning: Boolean = false) {
        val targetPos = if (fromBeginning) 0L else resume.position
        val key = playbackKey(title, resume.episode)
        val savedSource = resume.source ?: lastChosenSources[key]
        if (savedSource != null && (savedSource.url != null || p2p)) {
            start(title, resume.episode, savedSource, targetPos, reuse = !fromBeginning)
        } else {
            sourceJob?.cancel()
            detailsJob?.cancel()
            details = Details(title, episode = resume.episode, showSources = true, findingSources = true, loading = false)
            sourceJob = viewModelScope.launch {
                try {
                    val sources = library.sources(addons, local, title, resume.episode)
                    val best = pickBestSource(sources, defaultQuality, p2p)
                    details = details?.copy(findingSources = false, sources = sources)
                    targetResumePosition = targetPos
                    if (best != null) selectSource(best)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    targetResumePosition = targetPos
                    details = details?.copy(findingSources = false, error = failure.display("Couldn’t load streams."))
                }
            }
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

    fun switchPlayerSource(source: Source) {
        val current = playback ?: return
        rememberSource(current.title, current.episode, source)
        playback = current.copy(source = source)
    }

    suspend fun getSubtitles(title: Title, episode: Episode?): List<Subtitle> {
        return library.fetchSubtitles(addons, title, episode)
    }

    fun getResume(title: Title, episode: Episode?): Resume? {
        val key = playbackKey(title, episode)
        return progress.firstOrNull { it.key == key }
    }

    fun exitPlayback() {
        playerSourceJob?.cancel()
        playback = null
        playerMinimized = false
    }

    fun toggleFavorite(title: Title, onSaved: (Boolean) -> Unit = {}) {
        val added = favorites.none { it.key == title.key }
        change("Couldn’t update favorites.") {
            library.favorite(title, added)
            favorites = if (added) favorites + title else favorites.filterNot { it.key == title.key }
            onSaved(added)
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
        if (ended && prev?.ended == true) return
        val item = Resume(
            request.title, request.episode, position, System.currentTimeMillis(), knownDuration,
            lastChosenSources[key] ?: request.source,
            subtitleUrl = if (clearSubtitle) null else (subtitleUrl ?: prev?.subtitleUrl),
            subtitleLanguage = if (clearSubtitle) null else (subtitleLanguage ?: prev?.subtitleLanguage),
            subtitleDelayMs = subtitleDelayMs ?: prev?.subtitleDelayMs ?: 0L,
            ended = ended
        )
        progress = listOf(item) + progress.filterNot { it.key == key }
        viewModelScope.launch {
            progressWrites.withLock { attempt { library.progress(key, item) } }
        }
    }
}

private fun Exception.display(fallback: String) = (this as? FeedError)?.message ?: fallback
