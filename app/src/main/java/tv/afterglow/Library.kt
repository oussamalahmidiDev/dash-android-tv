package tv.afterglow

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.util.concurrent.ConcurrentHashMap

internal data class LocalLibrary(
    val feeds: List<ImportedPlaylist> = emptyList(),
    val groups: Map<String, Kind> = emptyMap()
) {
    val playlists: List<Playlist> get() = feeds.map(ImportedPlaylist::playlist)
    val hasPlaylists: Boolean get() = feeds.isNotEmpty()
    val activeFeeds: List<ImportedPlaylist> get() = feeds.filter { it.playlist.enabled }

    val entries: List<FeedEntry> by lazy {
        val merged = LinkedHashMap<String, FeedEntry>()
        for (feed in activeFeeds) {
            for (entry in feed.entries) {
                merged[entry.id] = entry
            }
        }
        merged.values.toList()
    }

    val entryAllowHttp: Map<String, Boolean> by lazy {
        val map = HashMap<String, Boolean>()
        for (feed in activeFeeds) {
            val allow = feed.playlist.allowHttp
            for (entry in feed.entries) {
                map[entry.id] = allow
            }
        }
        map
    }

    val guide: List<Program> by lazy {
        activeFeeds.flatMap(ImportedPlaylist::guide).distinct().sortedBy(Program::start)
    }

    val titles: List<Title> by lazy {
        if (activeFeeds.isEmpty()) emptyList()
        else playlistTitles(groups, entries) { entryAllowHttp[it] == true }
    }

    val liveTitles: List<Title> by lazy { titles.filter { it.kind == Kind.LIVE } }
    val entryIndex: Map<String, FeedEntry> by lazy { entries.associateBy(FeedEntry::id) }
    val schedule: Map<String, List<Program>> by lazy { guide.groupBy(Program::channel) }
    val channelIndex: Map<String, Title> by lazy { liveTitles.associateBy(Title::id) }

    fun allowHttpFor(entryId: String): Boolean = entryAllowHttp[entryId] == true

    fun warmUp() {
        entries
        entryAllowHttp
        guide
        titles
        liveTitles
        entryIndex
        schedule
        channelIndex
    }
}

internal data class SavedLibrary(
    val local: LocalLibrary, val addons: List<Addon>, val shelves: List<Shelf>,
    val favorites: List<Title>, val progress: List<Resume>, val p2p: Boolean, val recentChannels: List<RecentChannel>,
    val recentSearches: List<String> = emptyList(),
    val defaultQuality: String = "1080p",
    val defaultSubtitleLanguage: String = "English",
    val defaultAudioLanguage: String = "Auto",
    val audioPassthrough: Boolean = false,
    val autoFallbackSource: Boolean = false,
    val subtitleFontSize: Int = 22,
    val subtitleBgAlpha: Float = 0.72f
)

internal class Library(context: Context) {
    private val store = Store(context)
    private val stremio = Stremio()
    private val slots = Semaphore(6)

    private suspend fun <T> io(action: suspend () -> T): T = withContext(Dispatchers.IO) { action() }

    suspend fun needsSetup(): Boolean = io {
        val completed = store.load<Boolean>("setup-completed")
        if (completed != null) return@io !completed
        val existingInstall = store.load<Boolean>("cinemeta-default-added") == true
        store.change("setup-completed" to json.encodeToString(existingInstall))
        !existingInstall
    }

    suspend fun completeSetup() = io { store.change("setup-completed" to json.encodeToString(true)) }

    suspend fun restore(): SavedLibrary = io {
        val local = restoreLocal()
        // Build large indexes on the IO dispatcher before publishing the library.
        local.warmUp()
        val recents = store.load<List<RecentChannel>>("recent-channel-history")
            ?: store.load<List<String>>("recent-channels").orEmpty().mapIndexed { index, id ->
                RecentChannel(id, -index.toLong())
            }
        val recentSearches = store.load<List<String>>("recent-searches") ?: emptyList()
        val defaultQuality = store.load<String>("default-quality") ?: "1080p"
        val defaultSubtitleLanguage = store.load<String>("default-subtitle-lang") ?: "English"
        val defaultAudioLanguage = store.load<String>("default-audio-lang") ?: "Auto"
        val audioPassthrough = store.load<Boolean>("audio-passthrough") ?: false
        val autoFallbackSource = store.load<Boolean>("auto-fallback-source") ?: false
        val subtitleFontSize = store.load<Int>("subtitle-font-size") ?: 22
        val subtitleBgAlpha = store.load<Float>("subtitle-bg-alpha") ?: 0.72f
        SavedLibrary(local, restoreAddons(), store.load("shelves") ?: emptyList(),
            store.list("favorite/").map { json.decodeFromString<Title>(it) },
            store.list("progress/").map { json.decodeFromString<Resume>(it) }.sortedByDescending(Resume::updated),
            store.load("p2p") ?: false, recents,
            recentSearches, defaultQuality, defaultSubtitleLanguage, defaultAudioLanguage,
            audioPassthrough, autoFallbackSource, subtitleFontSize, subtitleBgAlpha)
    }

    private suspend fun restoreAddons(): List<Addon> {
        val saved = store.load<List<Addon>>("addons").orEmpty()
        if (store.load<Boolean>("cinemeta-default-added") == true) return saved

        val addons = if (saved.any { it.url == CINEMETA_MANIFEST }) saved else saved + cinemetaDefault
        store.change("addons" to json.encodeToString(addons), "cinemeta-default-added" to json.encodeToString(true))
        return addons
    }

    private suspend fun restoreLocal(): LocalLibrary {
        val savedPlaylists = store.load<List<Playlist>>("playlists")
        if (savedPlaylists != null) {
            val groups = store.load<Map<String, Kind>>("playlist-groups")
                ?: savedPlaylists.fold(emptyMap()) { acc, pl -> acc + pl.groups }
            val feeds = savedPlaylists.map { pl ->
                val entries = store.load<List<FeedEntry>>("playlist-entries/${pl.key}") ?: emptyList()
                val guide = store.load<List<Program>>("playlist-guide/${pl.key}") ?: emptyList()
                ImportedPlaylist(pl.copy(groups = emptyMap()), entries, guide)
            }
            return LocalLibrary(feeds, groups)
        }
        val legacyPlaylist = store.load<Playlist>("playlist") ?: return LocalLibrary()
        val legacyEntries = store.load<List<FeedEntry>>("entries") ?: emptyList()
        val legacyGuide = store.load<List<Program>>("guide") ?: emptyList()
        val migratedPlaylist = legacyPlaylist.copy(groups = emptyMap(), enabled = true)
        val migratedGroups = legacyPlaylist.groups
        val local = LocalLibrary(listOf(ImportedPlaylist(migratedPlaylist, legacyEntries, legacyGuide)), migratedGroups)
        store.change(
            "playlists" to json.encodeToString(listOf(migratedPlaylist)),
            "playlist-groups" to json.encodeToString(migratedGroups),
            "playlist-entries/${migratedPlaylist.key}" to json.encodeToString(legacyEntries),
            "playlist-guide/${migratedPlaylist.key}" to json.encodeToString(legacyGuide),
            "playlist" to null,
            "entries" to null,
            "guide" to null
        )
        return local
    }

    private fun fetchPlaylistFeed(source: Playlist): ImportedPlaylist {
        val url = Network.checked(source.url, source.allowHttp)
        val entries = Network.fetch(url, source.allowHttp) { response ->
            val body = response.body ?: throw FeedError("The playlist is empty.")
            openFeed(body.byteStream(), 48L * 1024 * 1024).reader().use { parseM3u(it, response.request.url) }
        }
        val guideTrimmed = source.guide.trim()
        val guide = if (guideTrimmed.isBlank()) emptyList() else {
            val guideUrl = Network.checked(guideTrimmed, source.allowHttp)
            val channels = entries.mapNotNullTo(hashSetOf()) { it.channelId.takeIf(String::isNotBlank) }
            Network.fetch(guideUrl, source.allowHttp) { response ->
                val body = response.body ?: throw FeedError("The guide is empty.")
                openFeed(body.byteStream(), 128L * 1024 * 1024).use { parseXmltv(it, channels) }
            }
        }
        val actual = source.copy(url = url.toString(), guide = guideTrimmed, groups = emptyMap())
        return ImportedPlaylist(actual, entries, guide)
    }

    suspend fun importPlaylist(
        local: LocalLibrary,
        source: Playlist,
        replaceKey: String? = null
    ): LocalLibrary = io {
        val imported = fetchPlaylistFeed(source)
        val newKey = imported.playlist.key
        val nextFeeds = buildList {
            var replaced = false
            for (existing in local.feeds) {
                val existingKey = existing.playlist.key
                if (existingKey == replaceKey || (replaceKey == null && existingKey == newKey)) {
                    if (!replaced) {
                        add(imported)
                        replaced = true
                    }
                } else if (existingKey != newKey) {
                    add(existing)
                }
            }
            if (!replaced) add(imported)
        }
        val result = LocalLibrary(nextFeeds, local.groups)
        result.warmUp()
        val changes = mutableListOf<Pair<String, String?>>(
            "playlists" to json.encodeToString(result.playlists),
            "playlist-groups" to json.encodeToString(result.groups),
            "playlist-entries/$newKey" to json.encodeToString(imported.entries),
            "playlist-guide/$newKey" to json.encodeToString(imported.guide)
        )
        if (replaceKey != null && replaceKey != newKey) {
            changes += "playlist-entries/$replaceKey" to null
            changes += "playlist-guide/$replaceKey" to null
        }
        store.change(*changes.toTypedArray())
        result
    }

    suspend fun refreshAllPlaylists(local: LocalLibrary): Pair<LocalLibrary, Int> = io {
        var failed = 0
        val changes = mutableListOf<Pair<String, String?>>()
        val nextFeeds = local.feeds.map { feed ->
            if (!feed.playlist.enabled) return@map feed
            val refreshed = attempt { fetchPlaylistFeed(feed.playlist) }
            if (refreshed == null) {
                failed++
                feed
            } else {
                val key = refreshed.playlist.key
                changes += "playlist-entries/$key" to json.encodeToString(refreshed.entries)
                changes += "playlist-guide/$key" to json.encodeToString(refreshed.guide)
                refreshed
            }
        }
        val result = LocalLibrary(nextFeeds, local.groups)
        result.warmUp()
        if (changes.isNotEmpty()) {
            changes += "playlists" to json.encodeToString(result.playlists)
            store.change(*changes.toTypedArray())
        }
        result to failed
    }

    suspend fun togglePlaylist(local: LocalLibrary, key: String): LocalLibrary = io {
        val nextFeeds = local.feeds.map { feed ->
            if (feed.playlist.key == key) feed.copy(playlist = feed.playlist.copy(enabled = !feed.playlist.enabled))
            else feed
        }
        val result = LocalLibrary(nextFeeds, local.groups)
        result.warmUp()
        store.change("playlists" to json.encodeToString(result.playlists))
        result
    }

    suspend fun classify(local: LocalLibrary, group: String, kind: Kind): LocalLibrary = io {
        if (!local.hasPlaylists) return@io local
        val updatedGroups = local.groups + (group to kind)
        val result = local.copy(groups = updatedGroups)
        result.warmUp()
        store.change("playlist-groups" to json.encodeToString(updatedGroups))
        result
    }

    suspend fun removePlaylist(local: LocalLibrary, key: String): LocalLibrary = io {
        val nextFeeds = local.feeds.filterNot { it.playlist.key == key }
        val nextGroups = if (nextFeeds.isEmpty()) emptyMap() else local.groups
        val result = LocalLibrary(nextFeeds, nextGroups)
        result.warmUp()
        store.change(
            "playlists" to json.encodeToString(result.playlists),
            "playlist-groups" to json.encodeToString(nextGroups),
            "playlist-entries/$key" to null,
            "playlist-guide/$key" to null
        )
        result
    }
    suspend fun install(url: String, http: Boolean) = io { stremio.install(url, http) }

    suspend fun saveAddons(addons: List<Addon>, shelves: List<Shelf>) = io {
        store.change("addons" to json.encodeToString(addons), "shelves" to json.encodeToString(shelves))
    }

    suspend fun lastCatalogRefresh(): Long = io { store.load<Long>("last-catalog-refresh") ?: 0L }
    suspend fun saveCatalogRefresh(timestamp: Long) = io { store.change("last-catalog-refresh" to json.encodeToString(timestamp)) }

    suspend fun shelves(addons: List<Addon>, previous: List<Shelf>): Pair<List<Shelf>, Int> = io {
        val old = previous.associateBy(Shelf::id)
        val active = addons.filter(Addon::enabled)
        val disabledKeys = addons.filterNot(Addon::enabled).mapTo(hashSetOf(), Addon::key)
        val requests = active.flatMap { addon -> addon.catalogs.filter { it.required.isEmpty() }.map { addon to it } }
        val results = parallel(requests) { (addon, catalog) ->
            val result = attempt { stremio.catalog(addon, catalog) }
            (result ?: old["${addon.key}/${catalog.type}/${catalog.id}"]) to (result == null)
        }
        val preserved = previous.filter { shelf -> disabledKeys.any { shelf.id.startsWith("$it/") } }
        (results.mapNotNull { it.first } + preserved) to results.count { it.second }
    }

    suspend fun next(addons: List<Addon>, shelf: Shelf): Shelf = io {
        val offset = shelf.nextOffset ?: return@io shelf
        val addon = addons.firstOrNull { it.enabled && shelf.id.startsWith("${it.key}/") } ?: return@io shelf
        val spec = addon.catalogs.firstOrNull { shelf.id == "${addon.key}/${it.type}/${it.id}" } ?: return@io shelf
        val page = stremio.catalog(addon, spec, offset)
        val combined = (shelf.titles + page.titles).distinctBy(Title::key)
        shelf.copy(titles = combined, nextOffset = page.nextOffset.takeIf { combined.size > shelf.titles.size })
    }

    suspend fun searchCached(local: LocalLibrary, shelves: List<Shelf>, query: String, disabledKeys: Set<String> = emptySet()): List<Title> = io {
        val activeShelves = if (disabledKeys.isEmpty()) shelves else shelves.filterNot { shelf ->
            disabledKeys.any { shelf.id.startsWith("$it/") }
        }
        (local.titles.asSequence() + activeShelves.asSequence().flatMap { it.titles.asSequence() })
            .filter { it.name.contains(query, ignoreCase = true) }.distinctBy(Title::key).take(300).toList()
    }

    suspend fun searchAddons(addons: List<Addon>, query: String): List<Title> = io {
        val requests = addons.filter(Addon::enabled).flatMap { addon ->
            addon.catalogs.filter { it.search && it.required.all { key -> key == "search" } }.map { addon to it }
        }
        parallel(requests) { (addon, spec) ->
            attempt { stremio.catalog(addon, spec, query = query).titles }.orEmpty()
        }.flatten()
    }

    suspend fun detail(addons: List<Addon>, title: Title): Title = io {
        if (title.iptv) return@io title
        val type = title.kind.stremioType()
        val matches = addons.filter { it.supports("meta", type, title.id) }
            .sortedByDescending { it.name == title.provider }
        val metas = parallel(matches) { addon -> attempt { stremio.metadata(addon, title) } }.filterNotNull()
        val preferred = metas.firstOrNull() ?: return@io title
        title.copy(
            name = preferred.name, poster = preferred.poster.ifBlank { title.poster },
            backdrop = preferred.backdrop.ifBlank { title.backdrop },
            description = preferred.description.ifBlank { title.description },
            genre = preferred.genre.ifBlank { title.genre },
            logo = preferred.logo.ifBlank { title.logo },
            runtime = preferred.runtime.ifBlank { title.runtime },
            cast = preferred.cast.ifEmpty { title.cast },
            year = preferred.year.ifBlank { title.year }, allowHttp = preferred.allowHttp || title.allowHttp,
            episodes = (title.episodes + metas.flatMap(Title::episodes)).groupBy(Episode::id).values
                .map { versions ->
                    val original = versions.first()
                    original.copy(
                        thumbnail = versions.firstNotNullOfOrNull { it.thumbnail.takeIf(String::isNotBlank) }.orEmpty(),
                        year = versions.firstNotNullOfOrNull { it.year.takeIf(String::isNotBlank) }.orEmpty()
                    )
                }
                .sortedWith(compareBy({ it.season ?: Int.MAX_VALUE }, { it.number ?: Int.MAX_VALUE }))
        )
    }

    suspend fun saveRecentSearches(searches: List<String>) = io { store.change("recent-searches" to json.encodeToString(searches)) }

    suspend fun saveDefaultQuality(quality: String) = io { store.change("default-quality" to json.encodeToString(quality)) }
    suspend fun saveDefaultSubtitleLanguage(lang: String) = io { store.change("default-subtitle-lang" to json.encodeToString(lang)) }
    suspend fun saveDefaultAudioLanguage(lang: String) = io { store.change("default-audio-lang" to json.encodeToString(lang)) }
    suspend fun saveAudioPassthrough(enabled: Boolean) = io { store.change("audio-passthrough" to json.encodeToString(enabled)) }
    suspend fun saveAutoFallbackSource(enabled: Boolean) = io { store.change("auto-fallback-source" to json.encodeToString(enabled)) }
    suspend fun saveSubtitleFontSize(sizeSp: Int) = io { store.change("subtitle-font-size" to json.encodeToString(sizeSp)) }
    suspend fun saveSubtitleBgAlpha(alpha: Float) = io { store.change("subtitle-bg-alpha" to json.encodeToString(alpha)) }

    private val sourcesCache = ConcurrentHashMap<String, Pair<Long, List<Source>>>()

    fun getCachedSources(title: Title, episode: Episode?): List<Source>? {
        val key = playbackKey(title, episode)
        val cached = sourcesCache[key] ?: return null
        return if (System.currentTimeMillis() - cached.first < 1_800_000L) cached.second else null
    }

    fun clearSourcesCache() {
        sourcesCache.clear()
    }

    suspend fun sources(
        addons: List<Addon>, local: LocalLibrary, title: Title, episode: Episode?,
        force: Boolean = false,
        onBatch: (suspend (List<Source>, Int) -> Unit)? = null
    ): List<Source> = io {
        val id = episode?.id ?: title.id
        val key = playbackKey(title, episode)
        if (!force && !title.iptv) {
            val cached = sourcesCache[key]
            if (cached != null && System.currentTimeMillis() - cached.first < 1_800_000L) {
                onBatch?.invoke(cached.second, 1)
                return@io cached.second
            }
        }
        if (title.iptv) {
            val entryId = id.removePrefix("iptv:")
            val entry = local.entryIndex[entryId] ?: return@io emptyList()
            val sources = listOf(Source("IPTV", entry.title, url = entry.url, mime = entry.mime,
                allowHttp = local.allowHttpFor(entryId), headers = entry.headers))
            onBatch?.invoke(sources, 1)
            return@io sources
        }
        val type = title.kind.stremioType()
        val matches = addons.filter { it.supports("stream", type, id) }
        val responses = parallel(matches) { addon ->
            val streams = attempt { stremio.streams(addon, type, id) }
            onBatch?.invoke(streams.orEmpty(), matches.size)
            streams
        }
        if (responses.isNotEmpty() && responses.all { it == null }) {
            throw FeedError("The add-ons couldn’t load streams. Try again.")
        }
        val result = responses.filterNotNull().flatten()
        if (result.isNotEmpty()) {
            sourcesCache[key] = System.currentTimeMillis() to result
        }
        result
    }

    private val resolvedImdbCache = ConcurrentHashMap<String, String>()

    private suspend fun resolveImdbIdByName(title: Title): String? {
        if (title.id.startsWith("tt")) return title.id
        resolvedImdbCache[title.key]?.let { return it.takeIf(String::isNotEmpty) }
        val type = title.kind.stremioType()
        val searchCatalog = cinemetaDefault.catalogs.firstOrNull { it.type == type && it.search } ?: return null
        val cleaned = cleanTitleForSubtitleLookup(title.name).ifBlank { title.name.trim() }
        if (cleaned.isBlank()) return null
        val queries = linkedSetOf(cleaned)
        cleaned.substringBefore(':').trim().takeIf { it.length >= 3 && it != cleaned }?.let(queries::add)
        cleaned.substringBefore(" - ").trim().takeIf { it.length >= 3 && it != cleaned }?.let(queries::add)
        var bestId: String? = null
        var bestScore = 0
        for (q in queries) {
            val candidates = attempt { stremio.catalog(cinemetaDefault, searchCatalog, query = q).titles }.orEmpty()
            for (candidate in candidates) {
                if (!candidate.id.startsWith("tt")) continue
                val score = scoreTitleLooseMatch(cleaned, candidate.name)
                if (score > bestScore) {
                    bestScore = score
                    bestId = candidate.id
                }
            }
            if (bestScore >= 85) break
        }
        resolvedImdbCache[title.key] = bestId.orEmpty()
        return bestId
    }

    suspend fun fetchSubtitles(
        addons: List<Addon>, title: Title, episode: Episode?
    ): List<Subtitle> = io {
        if (title.kind == Kind.LIVE) return@io emptyList()
        val type = title.kind.stremioType()
        val initialIds = buildSubtitleCandidateIds(title, episode)
        val resolvedImdb = if (initialIds.none { it.startsWith("tt") }) resolveImdbIdByName(title) else null
        val candidateIds = buildSubtitleCandidateIds(title, episode, resolvedImdb)
        if (candidateIds.isEmpty()) return@io emptyList()
        val allAddons = (addons + openSubtitlesDefault).distinctBy(Addon::url)
        val requests = candidateIds.flatMap { id ->
            allAddons.filter { it.supports("subtitles", type, id) }.map { it to id }
        }
        val responses = parallel(requests) { (addon, id) ->
            attempt { stremio.subtitles(addon, type, id) }
        }
        responses.filterNotNull().flatten().distinctBy { it.url }
    }

    suspend fun favorite(title: Title, added: Boolean) = io {
        store.change("favorite/${digest(title.key)}" to if (added) json.encodeToString(title) else null)
    }

    suspend fun progress(key: String, resume: Resume?) = io {
        store.change("progress/${digest(key)}" to resume?.let { json.encodeToString(it) })
    }

    suspend fun clearProgress(keys: List<String>) = io {
        store.change(*keys.map { "progress/${digest(it)}" to null }.toTypedArray())
    }

    suspend fun recentChannels(channels: List<RecentChannel>) = io {
        store.change("recent-channel-history" to json.encodeToString(channels), "recent-channels" to null)
    }

    suspend fun p2p(enabled: Boolean) = io { store.change("p2p" to json.encodeToString(enabled)) }

    private suspend fun <T, R> parallel(values: List<T>, action: suspend (T) -> R): List<R> =
        coroutineScope { values.map { value -> async { slots.withPermit { action(value) } } }.awaitAll() }
}

internal inline fun <T> attempt(action: () -> T): T? = try {
    action()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}
