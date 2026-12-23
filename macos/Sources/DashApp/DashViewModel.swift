import AppKit
import CTorrentBridge
import DashCore
import Foundation
import Observation
import SwiftUI

enum SidebarDestination: String, CaseIterable, Identifiable, Hashable {
    case home
    case movies
    case series
    case live
    case continueWatching
    case favorites
    case downloads
    case iptvGroups
    case settings

    var id: String { rawValue }

    var label: String {
        switch self {
        case .home: return "Home"
        case .movies: return "Movies"
        case .series: return "TV Shows"
        case .live: return "Live TV"
        case .continueWatching: return "Continue Watching"
        case .favorites: return "Favorites"
        case .downloads: return "Downloads"
        case .iptvGroups: return "IPTV Groups"
        case .settings: return "Settings"
        }
    }

    var systemImage: String {
        switch self {
        case .home: return "house"
        case .movies: return "film"
        case .series: return "tv"
        case .live: return "dot.radiowaves.left.and.right"
        case .continueWatching: return "play.circle"
        case .favorites: return "heart"
        case .downloads: return "arrow.down.circle"
        case .iptvGroups: return "rectangle.3.group"
        case .settings: return "gearshape"
        }
    }
}

enum SettingsSection: String, CaseIterable, Identifiable {
    case iptv = "IPTV"
    case addons = "Add-ons"
    case playback = "Playback"

    var id: String { rawValue }

    var systemImage: String {
        switch self {
        case .iptv: return "antenna.radiowaves.left.and.right"
        case .addons: return "puzzlepiece.extension"
        case .playback: return "play.rectangle"
        }
    }
}

enum StatusPhase {
    case working, success, error
}

struct SettingsStatus: Equatable {
    let section: SettingsSection
    let message: String
    let phase: StatusPhase
}

enum NavRoute: Hashable {
    case title(Title)
    case shelf(String)
    case category(Kind, String)
}

struct SourcePickerContext: Identifiable, Equatable {
    let id = UUID()
    let title: Title
    let episode: Episode?
}

@MainActor
@Observable
final class DashViewModel {
    private let library = LibraryService()
    private var saveTask: Task<Void, Never>?
    private var searchTask: Task<Void, Never>?
    private var detailsTask: Task<Void, Never>?
    private var sourceTask: Task<Void, Never>?
    private var playerSourceTask: Task<Void, Never>?
    private var dailyRefreshTask: Task<Void, Never>?
    private var dismissedPlaybackToken: UUID?
    private var networkMonitor: NetworkMonitor?

    // Core persisted state
    var ready = false
    var isOffline = false
    var busy = false
    var needsSetup = false
    var cinemetaDefaultAdded = false
    var setupErrors: [String] = []
    var notice: String?
    var settingsStatus: SettingsStatus?
    var loadingCinemeta = false

    var local = LocalLibrary() {
        didSet { rebuildLocalCache() }
    }
    private(set) var cachedLocalTitles: [Title] = []
    private(set) var cachedLiveTitles: [Title] = []
    private(set) var cachedMergedEntries: [FeedEntry] = []
    private(set) var cachedEntryIndex: [String: FeedEntry] = [:]
    private(set) var cachedEntryAllowHttp: [String: Bool] = [:]
    private(set) var cachedSchedule: [String: [Program]] = [:]
    private(set) var cachedChannelIndex: [String: Title] = [:]

    private func rebuildLocalCache() {
        let mergedEntries = local.entries
        let allowMap = local.entryAllowHttp
        let computedTitles = local.activeFeeds.isEmpty
            ? []
            : playlistTitles(groups: local.groups, entries: mergedEntries) { allowMap[$0] == true }
        cachedMergedEntries = mergedEntries
        cachedEntryAllowHttp = allowMap
        cachedLocalTitles = computedTitles
        cachedLiveTitles = computedTitles.filter { $0.kind == .live }
        cachedEntryIndex = Dictionary(mergedEntries.map { ($0.id, $0) }, uniquingKeysWith: { _, latest in latest })
        cachedSchedule = local.schedule
        cachedChannelIndex = Dictionary(cachedLiveTitles.map { ($0.id, $0) }, uniquingKeysWith: { _, latest in latest })
    }
    var addons: [Addon] = []
    var shelves: [Shelf] = []
    var favorites: [Title] = []
    var progress: [Resume] = []
    var recentChannels: [RecentChannel] = []
    var recentSearches: [String] = []

    // Preferences
    var p2p = false
    var defaultQuality = "1080p"
    var defaultSubtitleLanguage = "English"
    var defaultAudioLanguage = "Auto"
    var autoFallbackSource = false
    var subtitleFontSize = 22
    var subtitleBgAlpha: Double = 0.72
    var lastCatalogRefresh: Int64 = 0
    var appearance: AppAppearance = .system
    var preferredExternalPlayer = "Auto"

    // Navigation & UI state
    var destination: SidebarDestination = .home
    var navPath: [NavRoute] = []
    var selectedSettingsSection: SettingsSection = .iptv
    var isSearchPresented = false

    // Search state
    var query = "" {
        didSet { handleQueryChange(oldValue: oldValue) }
    }
    var searching = false
    var searchResults: [Title] = []
    var searchFilterKind: Kind? = nil

    // Live TV state
    var liveGroup: String? = nil

    // Details & Source discovery state
    var expandedTitles: [String: Title] = [:]
    var loadingDetailsKey: String? = nil
    var sourcePickerContext: SourcePickerContext? = nil
    var findingSources = false
    var discoveredSources: [Source] = []
    var sourceDiscoveryProgress: Double? = nil
    var sourceDiscoveryError: String? = nil
    var targetResumePosition: Int64? = nil

    // Playback state
    var playback: PlayRequest? = nil
    var playerMinimized = false
    var lastChosenSources: [String: Source] = [:]
    var playerSources: [Source] = []
    var loadingPlayerSources = false

    let playerController = PlayerController()
    let downloadManager = DownloadManager()

    init() {
        playerController.onProgressUpdate = { [weak self] request, pos, dur, ended in
            self?.recordProgress(request: request, positionMs: pos, durationMs: dur, ended: ended)
        }
        playerController.onRequestAutoFallback = { [weak self] current, tried in
            self?.nextFallbackSource(current: current, tried: tried)
        }
        playerController.onSubtitlePreferenceChanged = { [weak self] request, mode, url, lang, label, trackIdx, delayMs, updateSelection in
            self?.saveSubtitlePreference(
                request: request,
                subtitleMode: mode,
                subtitleUrl: url,
                subtitleLanguage: lang,
                subtitleLabel: label,
                subtitleTrackIndex: trackIdx,
                subtitleDelayMs: delayMs,
                updateSubtitleSelection: updateSelection
            )
        }
        playerController.onFetchExternalSubtitles = { [weak self] title, episode in
            guard let self else { return [] }
            return await self.getSubtitles(title: title, episode: episode)
        }
        playerController.onDownloadSubtitleFile = { [weak self] url in
            guard let self else { throw FeedError("Unavailable") }
            return try await self.library.downloadSubtitleFile(url: url, allowHttp: true)
        }
        playerController.onChannelPlaybackStarted = { [weak self] request in
            self?.markChannelWatched(request: request)
        }

        networkMonitor = NetworkMonitor { [weak self] offline in
            Task { @MainActor [weak self] in
                self?.isOffline = offline
            }
        }

        Task {
            await bootstrap()
        }
    }

    var preferredColorScheme: ColorScheme? {
        switch appearance {
        case .system: return nil
        case .dark: return .dark
        case .light: return .light
        }
    }

    var disabledAddonKeys: Set<String> {
        Set(addons.filter { !$0.enabled }.map(\.key))
    }

    var allBrowseShelves: [Shelf] {
        browseShelves(addons: shelves, local: cachedLocalTitles, disabledAddonKeys: disabledAddonKeys)
    }

    var continueWatching: [Resume] {
        let channels: [Resume] = recentChannels.compactMap { recent in
            cachedChannelIndex[recent.id].map { Resume(title: $0, episode: nil, position: 0, updated: recent.updated) }
        }
        return (latestResumes(progress) + channels).sorted { $0.updated > $1.updated }
    }

    var favoriteKeySet: Set<String> {
        Set(favorites.map(\.key))
    }

    var hasActiveSearch: Bool {
        !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    // MARK: - Bootstrap & Persistence

    private func bootstrap() async {
        let saved = await library.restore()
        local = saved.local
        addons = saved.addons
        shelves = saved.shelves
        favorites = saved.favorites
        progress = saved.progress
        for item in saved.progress {
            if let source = item.source, lastChosenSources[item.key] == nil {
                lastChosenSources[item.key] = source
            }
        }
        recentChannels = saved.recentChannels
        recentSearches = saved.recentSearches
        p2p = saved.p2p
        defaultQuality = saved.defaultQuality
        defaultSubtitleLanguage = saved.defaultSubtitleLanguage
        defaultAudioLanguage = saved.defaultAudioLanguage
        autoFallbackSource = saved.autoFallbackSource
        subtitleFontSize = saved.subtitleFontSize
        subtitleBgAlpha = saved.subtitleBgAlpha
        lastCatalogRefresh = saved.lastCatalogRefresh
        appearance = saved.appearance
        preferredExternalPlayer = saved.preferredExternalPlayer
        cinemetaDefaultAdded = saved.cinemetaDefaultAdded
        needsSetup = !saved.setupCompleted
        ready = true

        if !needsSetup {
            if p2p {
                DispatchQueue.global(qos: .utility).async {
                    dash_torrent_warmup()
                }
            }
            await loadCinemetaCatalogsIfNeeded()
            await checkDailyCatalogRefresh()
            startDailyCatalogRefreshLoop()
        }
    }

    private func snapshotState() -> SavedLibraryState {
        SavedLibraryState(
            setupCompleted: !needsSetup,
            cinemetaDefaultAdded: cinemetaDefaultAdded,
            local: local,
            addons: addons,
            shelves: shelves,
            favorites: favorites,
            progress: progress,
            recentChannels: recentChannels,
            recentSearches: recentSearches,
            p2p: p2p,
            defaultQuality: defaultQuality,
            defaultSubtitleLanguage: defaultSubtitleLanguage,
            defaultAudioLanguage: defaultAudioLanguage,
            autoFallbackSource: autoFallbackSource,
            subtitleFontSize: subtitleFontSize,
            subtitleBgAlpha: subtitleBgAlpha,
            lastCatalogRefresh: lastCatalogRefresh,
            appearance: appearance,
            preferredExternalPlayer: preferredExternalPlayer
        )
    }

    private func persist(immediate: Bool = false) {
        let snapshot = snapshotState()
        saveTask?.cancel()
        if immediate {
            Task { try? await library.saveState(snapshot) }
        } else {
            saveTask = Task {
                try? await Task.sleep(nanoseconds: 250_000_000)
                guard !Task.isCancelled else { return }
                try? await library.saveState(snapshot)
            }
        }
    }

    // MARK: - Setup & Refresh

    func finishSetup(addIptv: Bool, addTorrentio: Bool) {
        guard !busy, ready else { return }
        busy = true
        setupErrors = []
        notice = nil
        Task {
            defer { busy = false }
            var errors: [String] = []
            if addIptv && !local.playlists.contains(where: { $0.url == starterIptvURL }) {
                do {
                    local = try await library.importPlaylist(into: local, source: Playlist(url: starterIptvURL, allowHttp: true))
                } catch {
                    errors.append("Couldn’t import the public IPTV playlist.")
                }
            }
            if addTorrentio && !addons.contains(where: { $0.url == parseHTTPURL(starterTorrentioURL)?.absoluteString }) {
                do {
                    let addon = try await library.installAddon(url: starterTorrentioURL, allowHttp: false)
                    addons = addons.filter { $0.key != addon.key } + [addon]
                } catch {
                    errors.append("Couldn’t install Torrentio.")
                }
            }
            setupErrors = errors
            if errors.isEmpty {
                needsSetup = false
                persist(immediate: true)
                await loadCinemetaCatalogsIfNeeded()
                await checkDailyCatalogRefresh()
                startDailyCatalogRefreshLoop()
            }
        }
    }

    private func loadCinemetaCatalogsIfNeeded() async {
        guard let cinemeta = addons.first(where: { $0.url == cinemetaManifestURL && $0.enabled }) else { return }
        let prefix = "\(cinemeta.key)/"
        let cached = shelves.filter { $0.id.hasPrefix(prefix) }
        let expectedCount = cinemeta.catalogs.filter { $0.required.isEmpty }.count
        if cached.count >= expectedCount { return }

        loadingCinemeta = true
        defer { loadingCinemeta = false }
        let (loaded, _) = await library.refreshShelves(addons: [cinemeta], previous: cached)
        guard !loaded.isEmpty else { return }
        let existingIds = Set(shelves.map(\.id))
        let newShelves = loaded.filter { !existingIds.contains($0.id) }
        if !newShelves.isEmpty {
            shelves.append(contentsOf: newShelves)
            persist(immediate: true)
        }
    }

    private func checkDailyCatalogRefresh() async {
        guard addons.contains(where: \.enabled) else { return }
        let now = currentTimeMillis()
        guard now - lastCatalogRefresh >= 86_400_000 else { return }
        let (updated, failed) = await library.refreshShelves(addons: addons, previous: shelves)
        if !updated.isEmpty {
            shelves = updated
        }
        if failed < updated.count {
            lastCatalogRefresh = now
        }
        persist()
    }

    private func startDailyCatalogRefreshLoop() {
        dailyRefreshTask?.cancel()
        dailyRefreshTask = Task {
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 3_600_000_000_000)
                guard !Task.isCancelled else { break }
                if !needsSetup {
                    await checkDailyCatalogRefresh()
                }
            }
        }
    }

    // MARK: - Navigation

    func navigate(to next: SidebarDestination) {
        destination = next
        navPath = []
        isSearchPresented = false
        if hasActiveSearch {
            query = ""
        }
        notice = nil
    }

    func focusSearch() {
        if let toolbar = NSApp.keyWindow?.toolbar {
            for item in toolbar.items {
                if let searchItem = item as? NSSearchToolbarItem {
                    searchItem.beginSearchInteraction()
                    return
                }
            }
        }
    }

    func hasStreamAddon(for title: Title, episode: Episode?) -> Bool {
        if title.iptv { return true }
        let id = episode?.id ?? title.id
        let type = title.kind.stremioType
        return addons.contains { $0.supports(resource: "stream", type: type, id: id) }
    }

    func prefetchSources(for title: Title, episode: Episode?) {
        guard title.kind != .live else { return }
        if title.kind == .series && episode == nil { return }
        if downloadManager.completedFileURL(for: title, episode: episode) != nil { return }
        Task {
            _ = try? await library.fetchSources(addons: addons, local: local, title: title, episode: episode)
        }
    }

    func openTitle(_ title: Title) {
        if title.kind == .live {
            let entryId = title.id.hasPrefix("iptv:") ? String(title.id.dropFirst("iptv:".count)) : title.id
            guard let entry = cachedEntryIndex[entryId] else { return }
            startPlayback(
                title: title,
                episode: nil,
                source: Source(
                    provider: "IPTV",
                    label: entry.title,
                    url: entry.url,
                    mime: entry.mime,
                    allowHttp: cachedEntryAllowHttp[entryId] == true,
                    headers: entry.headers
                )
            )
            return
        }
        navPath.append(.title(title))
        loadDetails(for: title)
    }

    func openShelf(_ shelf: Shelf) {
        navPath.append(.shelf(shelf.id))
    }

    func openCategory(kind: Kind, category: String) {
        navPath.append(.category(kind, category))
    }

    func resolvedTitle(_ title: Title) -> Title {
        expandedTitles[title.key] ?? title
    }

    func loadDetails(for title: Title) {
        guard !title.iptv else { return }
        detailsTask?.cancel()
        loadingDetailsKey = title.key
        detailsTask = Task {
            let expanded = await library.detail(addons: addons, title: title)
            guard !Task.isCancelled else { return }
            expandedTitles[title.key] = expanded
            if loadingDetailsKey == title.key {
                loadingDetailsKey = nil
            }
            if expanded.kind == .movie {
                prefetchSources(for: expanded, episode: nil)
            } else if expanded.kind == .series {
                let firstEp = preferredDefaultEpisode(for: expanded)
                prefetchSources(for: expanded, episode: firstEp)
            }
        }
    }

    func preferredDefaultEpisode(for title: Title) -> Episode? {
        guard title.kind == .series else { return nil }
        if let latest = latestTitleProgress(for: title) {
            if latest.canResume, let ep = latest.episode { return ep }
            if latest.isWatched, let next = nextEpisodeAfter(title.episodes, current: latest.episode) { return next }
        }
        return title.episodes.first(where: { ($0.season ?? 0) > 0 }) ?? title.episodes.first
    }

    func nextPage(for shelf: Shelf) {
        guard !busy, shelf.nextOffset != nil else { return }
        busy = true
        Task {
            defer { busy = false }
            do {
                let updated = try await library.nextPage(addons: addons, shelf: shelf)
                shelves = shelves.map { $0.id == updated.id ? updated : $0 }
                persist()
            } catch {
                notice = displayError(error, fallback: "Couldn’t load more titles. Try again.")
            }
        }
    }

    // MARK: - Search

    private func handleQueryChange(oldValue: String) {
        let prev = oldValue.trimmingCharacters(in: .whitespacesAndNewlines)
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard term != prev else { return }
        searchTask?.cancel()
        if term.isEmpty {
            searchResults = []
            searching = false
            searchFilterKind = nil
            return
        }
        searching = true
        searchTask = Task {
            try? await Task.sleep(nanoseconds: 180_000_000)
            guard !Task.isCancelled else { return }
            let cached = await library.searchCached(local: local, shelves: shelves, query: term, disabledKeys: disabledAddonKeys)
            guard !Task.isCancelled else { return }
            searchResults = cached
            if addons.contains(where: { $0.enabled && $0.catalogs.contains(where: \.search) }) {
                try? await Task.sleep(nanoseconds: 180_000_000)
                guard !Task.isCancelled else { return }
                let found = await library.searchAddons(addons: addons, query: term)
                guard !Task.isCancelled else { return }
                var seen = Set<String>()
                searchResults = (cached + found).filter { seen.insert($0.key).inserted }
            }
            if !Task.isCancelled { searching = false }
        }
    }

    func addRecentSearch(_ text: String) {
        let term = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard term.count >= 2 else { return }
        recentSearches = ([term] + recentSearches.filter { $0.caseInsensitiveCompare(term) != .orderedSame }).prefix(10).map { $0 }
        persist()
    }

    func removeRecentSearch(_ term: String) {
        recentSearches.removeAll { $0.caseInsensitiveCompare(term) == .orderedSame }
        persist()
    }

    func clearRecentSearches() {
        recentSearches = []
        persist()
    }

    // MARK: - Sources & Playback

    func downloadedSource(for title: Title, episode: Episode?) -> Source? {
        guard let localFileURL = downloadManager.completedFileURL(for: title, episode: episode) else {
            return nil
        }
        return Source(
            provider: "Downloaded",
            label: "Offline File",
            url: localFileURL.absoluteString,
            allowHttp: true
        )
    }

    func isDownloaded(title: Title, episode: Episode?) -> Bool {
        let resolved = resolvedTitle(title)
        if resolved.kind == .series && episode == nil {
            guard let ep = preferredDefaultEpisode(for: resolved) else { return false }
            return downloadManager.completedFileURL(for: resolved, episode: ep) != nil
        }
        return downloadManager.completedFileURL(for: resolved, episode: episode) != nil
    }

    func openSourcePicker(for title: Title, episode: Episode? = nil, force: Bool = false) {
        if title.kind == .live {
            openTitle(title)
            return
        }
        let resolved = resolvedTitle(title)
        if resolved.kind == .series && episode == nil {
            if let ep = preferredDefaultEpisode(for: resolved) {
                openSourcePicker(for: resolved, episode: ep, force: force)
                return
            }
            // Episodes aren't loaded yet — load metadata first, then fetch sources for S1E1.
            sourcePickerContext = SourcePickerContext(title: resolved, episode: nil)
            findingSources = true
            discoveredSources = []
            sourceDiscoveryError = nil
            sourceTask?.cancel()
            sourceTask = Task { [weak self] in
                guard let self else { return }
                let expanded = await self.library.detail(addons: self.addons, title: resolved)
                guard !Task.isCancelled else { return }
                self.expandedTitles[resolved.key] = expanded
                let ep = self.preferredDefaultEpisode(for: expanded)
                if self.downloadedSource(for: expanded, episode: ep) != nil {
                    self.sourcePickerContext = nil
                    self.findingSources = false
                    self.playOrPickSources(title: expanded, episode: ep)
                    return
                }
                self.sourcePickerContext = SourcePickerContext(title: expanded, episode: ep)
                self.discoverSources(title: expanded, episode: ep, force: force)
            }
            return
        }
        // If already downloaded locally, play the offline file directly instead of showing sources.
        if downloadedSource(for: resolved, episode: episode) != nil {
            playOrPickSources(title: resolved, episode: episode)
            return
        }
        if targetResumePosition == nil {
            let existing = getResume(title: resolved, episode: episode)
            targetResumePosition = existing?.canResume == true ? existing?.position : nil
        }
        sourcePickerContext = SourcePickerContext(title: resolved, episode: episode)
        discoverSources(title: resolved, episode: episode, force: force)
    }

    func refreshSourcesInPicker() {
        guard let ctx = sourcePickerContext else { return }
        discoverSources(title: ctx.title, episode: ctx.episode, force: true)
    }

    private func discoverSources(title: Title, episode: Episode?, force: Bool) {
        sourceTask?.cancel()
        findingSources = true
        discoveredSources = []
        sourceDiscoveryProgress = nil
        sourceDiscoveryError = nil

        sourceTask = Task { [weak self] in
            guard let self else { return }
            do {
                _ = try await self.library.fetchSources(
                    addons: self.addons,
                    local: self.local,
                    title: title,
                    episode: episode,
                    force: force
                ) { batch, completed, total in
                    await self.appendSourceBatch(batch, completed: completed, total: total)
                }
                guard !Task.isCancelled else { return }
                self.findingSources = false
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled else { return }
                self.findingSources = false
                self.sourceDiscoveryError = self.displayError(error, fallback: "Couldn’t load streams.")
            }
        }
    }

    private func appendSourceBatch(_ batch: [Source], completed: Int, total: Int) {
        var seen = Set(discoveredSources.map(\.id))
        for src in batch where seen.insert(src.id).inserted {
            discoveredSources.append(src)
        }
        sourceDiscoveryProgress = total > 0 ? Double(completed) / Double(total) : nil
    }

    func savedPlayableSource(title: Title, episode: Episode?) -> Source? {
        let key = playbackKey(title: title, episode: episode)
        guard let src = lastChosenSources[key] ?? getResume(title: title, episode: episode)?.source else { return nil }
        return (src.isDirect || p2p) ? src : nil
    }

    func playOrPickSources(title: Title, episode: Episode?, fromBeginning: Bool = false) {
        let resolved = resolvedTitle(title)
        let targetEpisode: Episode? = (resolved.kind == .series && episode == nil)
            ? preferredDefaultEpisode(for: resolved)
            : episode
        let existing = getResume(title: resolved, episode: targetEpisode)
        if let offlineSource = downloadedSource(for: resolved, episode: targetEpisode) {
            let targetPos: Int64 = fromBeginning ? 0 : (existing?.canResume == true ? (existing?.position ?? 0) : 0)
            startPlayback(title: resolved, episode: targetEpisode, source: offlineSource, startPosition: targetPos, reuse: !fromBeginning)
            return
        }
        if let savedSource = savedPlayableSource(title: resolved, episode: targetEpisode) {
            let targetPos: Int64 = fromBeginning ? 0 : (existing?.canResume == true ? (existing?.position ?? 0) : 0)
            startPlayback(title: resolved, episode: targetEpisode, source: savedSource, startPosition: targetPos, reuse: !fromBeginning)
        } else {
            targetResumePosition = fromBeginning ? 0 : (existing?.canResume == true ? existing?.position : 0)
            openSourcePicker(for: resolved, episode: targetEpisode)
        }
    }

    func startDownload(title: Title, episode: Episode?, source: Source) {
        if source.isTorrent && !p2p {
            p2p = true
            savePreferences()
        }
        downloadManager.startDownload(title: title, episode: episode, source: source)
    }

    func downloadOrPickSource(title: Title, episode: Episode?) {
        let resolved = resolvedTitle(title)
        if let saved = savedPlayableSource(title: resolved, episode: episode) {
            startDownload(title: resolved, episode: episode, source: saved)
            return
        }
        // Try fetching best source automatically; if multiple or none, open Source Picker
        Task {
            let found = (try? await library.fetchSources(addons: addons, local: local, title: resolved, episode: episode)) ?? []
            if let best = pickBestSource(found, preferredQuality: defaultQuality, p2p: p2p) ?? pickBestSource(found, preferredQuality: defaultQuality, p2p: true) {
                startDownload(title: resolved, episode: episode, source: best)
            } else {
                openSourcePicker(for: resolved, episode: episode)
            }
        }
    }

    func selectSource(_ source: Source, for title: Title, episode: Episode?) {
        if source.isTorrent && !p2p {
            sourcePickerContext = nil
            selectedSettingsSection = .playback
            destination = .settings
            notice = "Enable Torrent Playback (P2P) under Playback settings to open magnet sources."
            return
        }
        let targetPos = targetResumePosition
        targetResumePosition = nil
        sourcePickerContext = nil
        rememberSource(title: title, episode: episode, source: source)
        startPlayback(title: title, episode: episode, source: source, startPosition: targetPos)
    }

    func openContinueWatching(_ resume: Resume) {
        if resume.title.kind == .live {
            openTitle(resume.title)
            return
        }
        let resolved = resolvedTitle(resume.title)
        let targetPos: Int64 = resume.canResume ? resume.position : 0
        if let offlineSource = downloadedSource(for: resolved, episode: resume.episode) {
            startPlayback(
                title: resolved,
                episode: resume.episode,
                source: offlineSource,
                startPosition: targetPos,
                reuse: true
            )
            return
        }
        if let savedSource = savedPlayableSource(title: resolved, episode: resume.episode) {
            startPlayback(
                title: resolved,
                episode: resume.episode,
                source: savedSource,
                startPosition: targetPos,
                reuse: true
            )
        } else {
            openTitle(resolved)
        }
    }

    func startPlayback(
        title: Title,
        episode: Episode?,
        source: Source,
        startPosition: Int64? = nil,
        reuse: Bool = true
    ) {
        // Always prefer the local downloaded file if one exists on disk — zero buffering!
        let effectiveSource = downloadedSource(for: title, episode: episode) ?? source
        let isOfflineFile = (effectiveSource.url?.hasPrefix("file://") == true) || effectiveSource.provider == "Downloaded"

        let key = playbackKey(title: title, episode: episode)
        if playerMinimized,
           let current = playback,
           playbackKey(title: current.title, episode: current.episode) == key,
           current.source == effectiveSource,
           reuse {
            expandPlayer()
            return
        }
        playerSourceTask?.cancel()
        playerMinimized = false
        let existing = getResume(title: title, episode: episode)
        let pos = startPosition ?? (existing?.canResume == true ? (existing?.position ?? 0) : 0)
        let request = PlayRequest(title: title, episode: episode, source: effectiveSource, resumeMs: pos)
        playback = request
        playerController.applySubtitleStyle(fontSize: subtitleFontSize, bgAlpha: subtitleBgAlpha)
        playerController.load(
            request: request,
            savedResume: existing,
            defaultAudioLanguage: defaultAudioLanguage,
            defaultSubtitleLanguage: defaultSubtitleLanguage,
            autoFallback: isOfflineFile ? false : autoFallbackSource
        )
        if isOfflineFile {
            playerSources = []
            loadingPlayerSources = false
        } else {
            loadSourcesForPlayer(title: title, episode: episode)
        }
    }

    func loadSourcesForPlayer(title: Title, episode: Episode?) {
        playerSourceTask?.cancel()
        if let ctx = sourcePickerContext,
           ctx.title.key == title.key,
           ctx.episode?.id == episode?.id,
           !findingSources,
           !discoveredSources.isEmpty {
            playerSources = discoveredSources
            loadingPlayerSources = false
            return
        }
        playerSources = []
        loadingPlayerSources = true
        playerSourceTask = Task {
            let found = (try? await library.fetchSources(addons: addons, local: local, title: title, episode: episode)) ?? []
            guard !Task.isCancelled else { return }
            playerSources = found
            loadingPlayerSources = false
        }
    }

    func switchPlayerSource(_ source: Source, at positionMs: Int64? = nil) {
        guard let current = playback else { return }
        if source.isTorrent && !p2p {
            notice = "Enable Torrent Playback (P2P) in Settings to open magnet sources."
            return
        }
        let resumePos = (positionMs ?? 0) > 0 ? positionMs! : current.resumeMs
        rememberSource(title: current.title, episode: current.episode, source: source)
        let next = PlayRequest(title: current.title, episode: current.episode, source: source, resumeMs: resumePos)
        playback = next
        playerController.load(
            request: next,
            savedResume: getResume(title: current.title, episode: current.episode),
            defaultAudioLanguage: defaultAudioLanguage,
            defaultSubtitleLanguage: defaultSubtitleLanguage,
            autoFallback: autoFallbackSource
        )
    }

    func minimizePlayer() {
        guard playback != nil else { return }
        playerMinimized = true
    }

    func expandPlayer() {
        guard playback != nil else { return }
        playerMinimized = false
    }

    func exitPlayback() {
        playerSourceTask?.cancel()
        playerController.stop()
        playback = nil
        playerMinimized = false
    }

    func autoPlayNextEpisode(title: Title, nextEpisode: Episode) {
        let baseTitle = resolvedTitle(title)
        if let offlineSource = downloadedSource(for: baseTitle, episode: nextEpisode) {
            startPlayback(title: baseTitle, episode: nextEpisode, source: offlineSource, startPosition: 0, reuse: false)
            return
        }
        if let savedSource = savedPlayableSource(title: baseTitle, episode: nextEpisode) {
            startPlayback(title: baseTitle, episode: nextEpisode, source: savedSource, startPosition: 0, reuse: false)
            return
        }
        playerSourceTask?.cancel()
        playerSourceTask = Task {
            let found = (try? await library.fetchSources(addons: addons, local: local, title: baseTitle, episode: nextEpisode)) ?? []
            guard !Task.isCancelled else { return }
            if let best = pickBestSource(found, preferredQuality: defaultQuality, p2p: p2p) {
                rememberSource(title: baseTitle, episode: nextEpisode, source: best)
                startPlayback(title: baseTitle, episode: nextEpisode, source: best, startPosition: 0, reuse: false)
            } else {
                exitPlayback()
                openSourcePicker(for: baseTitle, episode: nextEpisode)
            }
        }
    }

    func nextFallbackSource(current: Source, tried: [Source]) -> Source? {
        var seen = Set<String>()
        let pool = (playerSources + discoveredSources).filter { seen.insert($0.id).inserted }
        let eligible = pool.filter { candidate in
            (candidate.isDirect || p2p) &&
                !candidate.matchesSavedSource(current) &&
                !tried.contains(where: { candidate.matchesSavedSource($0) })
        }
        return pickBestSource(eligible, preferredQuality: defaultQuality, p2p: p2p)
    }

    // MARK: - Live TV & EPG

    func switchLiveChannel(delta: Int) -> Bool {
        guard let current = playback, current.title.kind == .live else { return false }
        let channels = cachedLiveTitles
        let filtered: [Title] = {
            switch liveGroup {
            case nil:
                return channels
            case favoritesGroupKey:
                let favKeys = Set(favorites.filter { $0.kind == .live }.map(\.key))
                let subset = channels.filter { favKeys.contains($0.key) }
                return subset.isEmpty ? channels : subset
            case let group?:
                let subset = channels.filter { $0.group == group }
                return subset.isEmpty ? channels : subset
            }
        }()
        guard filtered.count > 1 else { return false }
        let idx = filtered.firstIndex(where: { $0.key == current.title.key }) ?? 0
        let nextIdx = (idx + delta + filtered.count) % filtered.count
        let next = filtered[nextIdx]
        guard next.key != current.title.key else { return false }
        openTitle(next)
        return true
    }

    func currentLiveProgram(for title: Title, at nowMs: Int64 = currentTimeMillis()) -> Program? {
        guard title.kind == .live else { return nil }
        let entryId = title.id.hasPrefix("iptv:") ? String(title.id.dropFirst("iptv:".count)) : title.id
        guard let entry = cachedEntryIndex[entryId], !entry.channelId.isEmpty else { return nil }
        return cachedSchedule[entry.channelId]?.last(where: { $0.start <= nowMs && $0.end > nowMs })
    }

    func nextLiveProgram(for title: Title, at nowMs: Int64 = currentTimeMillis()) -> Program? {
        guard title.kind == .live else { return nil }
        let entryId = title.id.hasPrefix("iptv:") ? String(title.id.dropFirst("iptv:".count)) : title.id
        guard let entry = cachedEntryIndex[entryId], !entry.channelId.isEmpty else { return nil }
        return cachedSchedule[entry.channelId]?.first(where: { $0.start > nowMs })
    }

    func markChannelWatched(request: PlayRequest) {
        guard request.title.kind == .live,
              playback?.token == request.token,
              dismissedPlaybackToken != request.token else { return }
        let watched = RecentChannel(id: request.title.id, updated: currentTimeMillis())
        recentChannels = ([watched] + recentChannels.filter { $0.id != request.title.id }).prefix(20).map { $0 }
        persist()
    }

    // MARK: - Favorites, History & Subtitles

    func isFavorite(_ title: Title) -> Bool {
        favoriteKeySet.contains(title.key)
    }

    func toggleFavorite(_ title: Title) {
        if isFavorite(title) {
            favorites.removeAll { $0.key == title.key }
        } else {
            favorites.insert(title, at: 0)
        }
        persist()
    }

    func getResume(title: Title, episode: Episode?) -> Resume? {
        let key = playbackKey(title: title, episode: episode)
        if let exact = progress.first(where: { $0.key == key }) { return exact }
        if let season = episode?.season, let number = episode?.number {
            return progress.first {
                $0.title.key == title.key && $0.episode?.season == season && $0.episode?.number == number
            }
        }
        return nil
    }

    func latestTitleProgress(for title: Title) -> Resume? {
        latestTitleActivity(progress, titleKey: title.key)
    }

    func rememberSource(title: Title, episode: Episode?, source: Source) {
        let key = playbackKey(title: title, episode: episode)
        lastChosenSources[key] = source
        if let current = playback, current.token == dismissedPlaybackToken,
           playbackKey(title: current.title, episode: current.episode) == key {
            return
        }
        let existing = progress.first { $0.key == key }
        let updated: Resume
        if var prev = existing {
            prev.source = source
            updated = prev
        } else {
            updated = Resume(title: title, episode: episode, position: 0, updated: currentTimeMillis(), duration: nil, source: source)
        }
        progress = [updated] + progress.filter { $0.key != key }
        persist()
    }

    func recordProgress(request: PlayRequest, positionMs: Int64, durationMs: Int64, ended: Bool) {
        guard request.title.kind != .live,
              dismissedPlaybackToken != request.token,
              (ended || positionMs >= 1_000) else { return }
        let key = playbackKey(title: request.title, episode: request.episode)
        let prev = progress.first { $0.key == key }
        let knownDuration = durationMs > 0 ? durationMs : prev?.duration
        let completed = ended || isPositionWatched(positionMs: positionMs, durationMs: knownDuration)
        if completed && prev?.ended == true { return }
        let isOfflineSource = request.source.provider == "Downloaded" || (request.source.url?.hasPrefix("file://") == true)
        let item = Resume(
            title: request.title,
            episode: request.episode,
            position: ended ? 0 : positionMs,
            updated: currentTimeMillis(),
            duration: knownDuration,
            source: isOfflineSource ? request.source : (lastChosenSources[key] ?? request.source),
            subtitleUrl: prev?.subtitleUrl,
            subtitleLanguage: prev?.subtitleLanguage,
            subtitleDelayMs: prev?.subtitleDelayMs ?? 0,
            ended: completed,
            subtitleMode: prev?.subtitleMode,
            subtitleLabel: prev?.subtitleLabel,
            subtitleTrackIndex: prev?.subtitleTrackIndex
        )
        progress = [item] + progress.filter { $0.key != key }
        persist()
    }

    func saveSubtitlePreference(
        request: PlayRequest,
        subtitleMode: String?,
        subtitleUrl: String?,
        subtitleLanguage: String?,
        subtitleLabel: String?,
        subtitleTrackIndex: Int?,
        subtitleDelayMs: Int64?,
        updateSubtitleSelection: Bool
    ) {
        guard request.title.kind != .live, dismissedPlaybackToken != request.token else { return }
        let key = playbackKey(title: request.title, episode: request.episode)
        var base = progress.first { $0.key == key } ?? Resume(
            title: request.title,
            episode: request.episode,
            position: 0,
            updated: currentTimeMillis(),
            duration: nil,
            source: lastChosenSources[key] ?? request.source
        )
        if updateSubtitleSelection {
            base.subtitleMode = subtitleMode
            base.subtitleUrl = subtitleUrl
            base.subtitleLanguage = subtitleLanguage
            base.subtitleLabel = subtitleLabel
            base.subtitleTrackIndex = subtitleTrackIndex
        }
        if let delay = subtitleDelayMs {
            base.subtitleDelayMs = delay
        }
        progress = [base] + progress.filter { $0.key != key }
        persist()
    }

    func markWatched(title: Title, episode: Episode? = nil) {
        guard title.kind != .live else { return }
        let key = playbackKey(title: title, episode: episode)
        let prev = progress.first { $0.key == key }
        let item = Resume(
            title: title,
            episode: episode,
            position: 0,
            updated: currentTimeMillis(),
            duration: prev?.duration,
            source: prev?.source ?? lastChosenSources[key],
            subtitleUrl: prev?.subtitleUrl,
            subtitleLanguage: prev?.subtitleLanguage,
            subtitleDelayMs: prev?.subtitleDelayMs ?? 0,
            ended: true,
            subtitleMode: prev?.subtitleMode,
            subtitleLabel: prev?.subtitleLabel,
            subtitleTrackIndex: prev?.subtitleTrackIndex
        )
        progress = [item] + progress.filter { $0.key != key }
        persist()
    }

    func markUnwatched(title: Title, episode: Episode? = nil) {
        guard title.kind != .live else { return }
        let key = playbackKey(title: title, episode: episode)
        progress.removeAll { $0.key == key }
        persist()
    }

    func removeFromContinueWatching(_ title: Title) {
        if playback?.title.key == title.key {
            dismissedPlaybackToken = playback?.token
        }
        if title.kind == .live {
            recentChannels.removeAll { $0.id == title.id }
        } else {
            progress.removeAll { $0.title.key == title.key }
        }
        persist()
    }

    func getSubtitles(title: Title, episode: Episode?) async -> [Subtitle] {
        await library.fetchSubtitles(addons: addons, title: title, episode: episode)
    }

    // MARK: - Settings Actions (Add-ons, IPTV, Preferences)

    func installAddon(url: String, allowHttp: Bool, onSuccess: @escaping () -> Void = {}) {
        guard !busy, ready else { return }
        busy = true
        settingsStatus = SettingsStatus(section: .addons, message: "Installing add-on…", phase: .working)
        Task {
            defer { busy = false }
            do {
                let addon = try await library.installAddon(url: url, allowHttp: allowHttp)
                addons = addons.filter { $0.key != addon.key } + [addon]
                let hasCatalogs = addon.catalogs.contains { $0.required.isEmpty }
                if !hasCatalogs {
                    shelves.removeAll { $0.id.hasPrefix("\(addon.key)/") }
                }
                persist(immediate: true)
                onSuccess()
                if hasCatalogs {
                    let (updated, failed) = await library.refreshShelves(addons: addons, previous: shelves)
                    shelves = updated
                    persist(immediate: true)
                    let msg = failed > 0 ? "Added \(addon.name). Some catalogs couldn’t refresh." : "Added \(addon.name)."
                    settingsStatus = SettingsStatus(section: .addons, message: msg, phase: .success)
                } else {
                    settingsStatus = SettingsStatus(section: .addons, message: "Added \(addon.name).", phase: .success)
                }
            } catch {
                let msg = displayError(error, fallback: "Couldn’t install this add-on. Check its URL and try again.")
                settingsStatus = SettingsStatus(section: .addons, message: msg, phase: .error)
            }
        }
    }

    func updateAddon(_ addon: Addon, newUrl: String, allowHttp: Bool, onSuccess: @escaping () -> Void = {}) {
        guard !busy, ready else { return }
        busy = true
        settingsStatus = SettingsStatus(section: .addons, message: "Updating add-on…", phase: .working)
        Task {
            defer { busy = false }
            do {
                var updated = try await library.installAddon(url: newUrl, allowHttp: allowHttp)
                updated.enabled = addon.enabled
                var seen = Set<String>()
                addons = addons.map { $0.key == addon.key ? updated : $0 }.filter { seen.insert($0.key).inserted }
                shelves.removeAll { $0.id.hasPrefix("\(addon.key)/") }
                persist(immediate: true)
                onSuccess()
                let hasCatalogs = updated.catalogs.contains { $0.required.isEmpty }
                if hasCatalogs && updated.enabled {
                    let (newShelves, failed) = await library.refreshShelves(addons: addons, previous: shelves)
                    shelves = newShelves
                    persist(immediate: true)
                    let msg = failed > 0 ? "Updated \(updated.name). Some catalogs couldn’t refresh." : "Updated \(updated.name)."
                    settingsStatus = SettingsStatus(section: .addons, message: msg, phase: .success)
                } else {
                    settingsStatus = SettingsStatus(section: .addons, message: "Updated \(updated.name).", phase: .success)
                }
            } catch {
                let msg = displayError(error, fallback: "Couldn’t update this add-on. Check its URL and try again.")
                settingsStatus = SettingsStatus(section: .addons, message: msg, phase: .error)
            }
        }
    }

    func toggleAddon(_ addon: Addon) {
        guard let idx = addons.firstIndex(where: { $0.key == addon.key }) else { return }
        addons[idx].enabled.toggle()
        let updated = addons[idx]
        persist(immediate: true)
        if updated.enabled {
            let hasCatalogs = updated.catalogs.contains { $0.required.isEmpty }
            let missing = hasCatalogs && !shelves.contains(where: { $0.id.hasPrefix("\(updated.key)/") })
            if missing {
                Task {
                    let (newShelves, _) = await library.refreshShelves(addons: addons, previous: shelves)
                    shelves = newShelves
                    persist(immediate: true)
                }
            }
        }
    }

    func removeAddon(_ addon: Addon) {
        addons.removeAll { $0.key == addon.key }
        shelves.removeAll { $0.id.hasPrefix("\(addon.key)/") }
        persist(immediate: true)
        settingsStatus = SettingsStatus(section: .addons, message: "Removed \(addon.name).", phase: .success)
    }

    func refreshCatalogs() {
        guard !busy, ready else { return }
        busy = true
        settingsStatus = SettingsStatus(section: .addons, message: "Refreshing catalogs…", phase: .working)
        Task {
            defer { busy = false }
            let (updated, failed) = await library.refreshShelves(addons: addons, previous: shelves)
            shelves = updated
            lastCatalogRefresh = currentTimeMillis()
            persist(immediate: true)
            if failed > 0 {
                settingsStatus = SettingsStatus(section: .addons, message: "Some catalogs couldn’t refresh. Saved titles are still available.", phase: .success)
            } else {
                settingsStatus = SettingsStatus(section: .addons, message: "Catalogs refreshed.", phase: .success)
            }
        }
    }

    func importPlaylist(
        url: String,
        guide: String,
        allowHttp: Bool,
        openGroupsAfter: Bool = false,
        editing: Playlist? = nil,
        onSuccess: (@MainActor () -> Void)? = nil
    ) {
        guard !busy, ready else { return }
        busy = true
        settingsStatus = SettingsStatus(
            section: .iptv,
            message: editing != nil ? "Updating IPTV playlist…" : "Importing IPTV playlist…",
            phase: .working
        )
        Task {
            defer { busy = false }
            do {
                let target = Playlist(
                    url: url.trimmingCharacters(in: .whitespacesAndNewlines),
                    guide: guide.trimmingCharacters(in: .whitespacesAndNewlines),
                    allowHttp: allowHttp,
                    enabled: editing?.enabled ?? true
                )
                let updated = try await library.importPlaylist(into: local, source: target, replaceKey: editing?.key)
                local = updated
                liveGroup = nil
                persist(immediate: true)
                onSuccess?()
                let verb = editing != nil ? "updated" : "added"
                let activeCount = updated.activeFeeds.count
                settingsStatus = SettingsStatus(
                    section: .iptv,
                    message: "Playlist \(verb). \(cachedMergedEntries.count) total entries across \(activeCount) active \(activeCount == 1 ? "playlist" : "playlists").",
                    phase: .success
                )
                if openGroupsAfter {
                    destination = .iptvGroups
                }
            } catch {
                let msg = displayError(error, fallback: "Couldn’t import the feeds. Check the URLs and try again.")
                settingsStatus = SettingsStatus(section: .iptv, message: msg, phase: .error)
            }
        }
    }

    func togglePlaylist(_ playlist: Playlist) {
        guard !busy, ready else { return }
        let nextEnabled = !playlist.enabled
        var updated = local
        updated.feeds = updated.feeds.map { feed in
            guard feed.playlist.key == playlist.key else { return feed }
            var copy = feed
            copy.playlist.enabled = nextEnabled
            return copy
        }
        local = updated
        liveGroup = nil
        persist(immediate: true)
        settingsStatus = SettingsStatus(
            section: .iptv,
            message: nextEnabled ? "Enabled \(playlist.displayName)." : "Disabled \(playlist.displayName).",
            phase: .success
        )
    }

    func refreshPlaylist(_ playlist: Playlist) {
        guard !busy, ready else { return }
        busy = true
        settingsStatus = SettingsStatus(
            section: .iptv,
            message: "Refreshing \(playlist.displayName)…",
            phase: .working
        )
        Task {
            defer { busy = false }
            do {
                let updated = try await library.importPlaylist(into: local, source: playlist, replaceKey: playlist.key)
                local = updated
                persist(immediate: true)
                settingsStatus = SettingsStatus(
                    section: .iptv,
                    message: "Refreshed \(playlist.displayName). \(cachedMergedEntries.count) total entries available.",
                    phase: .success
                )
            } catch {
                let msg = displayError(error, fallback: "Couldn’t refresh \(playlist.displayName).")
                settingsStatus = SettingsStatus(section: .iptv, message: msg, phase: .error)
            }
        }
    }

    func refreshAllPlaylists() {
        guard !busy, ready, !local.activeFeeds.isEmpty else { return }
        busy = true
        settingsStatus = SettingsStatus(section: .iptv, message: "Refreshing IPTV playlists…", phase: .working)
        Task {
            defer { busy = false }
            let (updated, failed) = await library.refreshAllPlaylists(in: local)
            local = updated
            persist(immediate: true)
            if failed > 0 {
                settingsStatus = SettingsStatus(
                    section: .iptv,
                    message: "Some playlists couldn’t refresh. \(cachedMergedEntries.count) entries still available.",
                    phase: .error
                )
            } else {
                settingsStatus = SettingsStatus(
                    section: .iptv,
                    message: "All active playlists refreshed. \(cachedMergedEntries.count) entries available.",
                    phase: .success
                )
            }
        }
    }

    func classifyGroup(_ group: String, as kind: Kind) {
        guard local.hasPlaylists else { return }
        var updated = local
        updated.groups[group] = kind
        local = updated
        if liveGroup == group && kind != .live {
            liveGroup = nil
        }
        persist(immediate: true)
    }

    func removePlaylist(_ playlist: Playlist) {
        guard !busy, ready else { return }
        var updated = local
        updated.feeds.removeAll { $0.playlist.key == playlist.key }
        if updated.feeds.isEmpty {
            updated.groups = [:]
        }
        local = updated
        liveGroup = nil
        if !updated.hasPlaylists && destination == .iptvGroups {
            destination = .home
        }
        persist(immediate: true)
        settingsStatus = SettingsStatus(section: .iptv, message: "Removed \(playlist.displayName).", phase: .success)
    }

    // Preference updates
    func savePreferences() {
        playerController.applySubtitleStyle(fontSize: subtitleFontSize, bgAlpha: subtitleBgAlpha)
        persist(immediate: true)
    }

    func resetDash() {
        exitPlayback()
        Task {
            try? await library.resetAll()
            local = LocalLibrary()
            addons = [cinemetaDefaultAddon]
            shelves = []
            favorites = []
            progress = []
            recentChannels = []
            recentSearches = []
            lastChosenSources = [:]
            expandedTitles = [:]
            p2p = false
            defaultQuality = "1080p"
            defaultSubtitleLanguage = "English"
            defaultAudioLanguage = "Auto"
            autoFallbackSource = false
            subtitleFontSize = 22
            subtitleBgAlpha = 0.72
            appearance = .system
            preferredExternalPlayer = "Auto"
            cinemetaDefaultAdded = true
            needsSetup = true
            navPath = []
            destination = .home
            settingsStatus = nil
            notice = nil
        }
    }

    private func displayError(_ error: Error, fallback: String) -> String {
        if let feedErr = error as? FeedError { return feedErr.message }
        return fallback
    }
}
