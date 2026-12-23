import Foundation

public actor LibraryService {
    private let store: DashStore
    private let stremio: StremioClient
    private let network: NetworkClient
    private var sourcesCache: [String: (timestampMs: Int64, sources: [Source])] = [:]
    private var resolvedImdbCache: [String: String] = [:]

    public init(store: DashStore = DashStore(), network: NetworkClient = .shared) {
        self.store = store
        self.network = network
        self.stremio = StremioClient(network: network)
    }

    public func restore() async -> SavedLibraryState {
        var state = await store.load()
        if !state.cinemetaDefaultAdded {
            if !state.addons.contains(where: { $0.url == cinemetaManifestURL }) {
                state.addons.append(cinemetaDefaultAddon)
            }
            state.cinemetaDefaultAdded = true
            try? await store.save(state)
        }
        state.progress.sort { $0.updated > $1.updated }
        return state
    }

    public func saveState(_ state: SavedLibraryState) async throws {
        try await store.save(state)
    }

    public func resetAll() async throws {
        sourcesCache.removeAll()
        resolvedImdbCache.removeAll()
        try await store.reset()
    }

    public func installAddon(url: String, allowHttp: Bool) async throws -> Addon {
        try await stremio.install(input: url, allowHttp: allowHttp)
    }

    public func fetchPlaylistFeed(_ source: Playlist) async throws -> ImportedPlaylist {
        let playlistURL = try validatedHTTPURL(source.url, allowHttp: source.allowHttp)
        let (finalURL, m3uData) = try await network.fetchData(
            url: playlistURL,
            allowHttp: source.allowHttp,
            maxBytes: 48 * 1024 * 1024
        )
        guard let text = String(data: m3uData, encoding: .utf8) ?? String(data: m3uData, encoding: .isoLatin1) else {
            throw FeedError("Couldn’t decode the playlist text.")
        }
        let entries = try parseM3U(text, baseURL: finalURL)

        var guide: [Program] = []
        let guideTrimmed = source.guide.trimmingCharacters(in: .whitespacesAndNewlines)
        if !guideTrimmed.isEmpty {
            let guideURL = try validatedHTTPURL(guideTrimmed, allowHttp: source.allowHttp)
            let channelIds = Set(entries.map(\.channelId).filter { !$0.isEmpty })
            let (_, xmlData) = try await network.fetchData(
                url: guideURL,
                allowHttp: source.allowHttp,
                maxBytes: 128 * 1024 * 1024
            )
            guide = try parseXMLTV(data: xmlData, channels: channelIds)
        }

        let actual = Playlist(
            url: playlistURL.absoluteString,
            guide: guideTrimmed,
            allowHttp: source.allowHttp,
            groups: [:],
            enabled: source.enabled
        )
        return ImportedPlaylist(playlist: actual, entries: entries, guide: guide)
    }

    public func importPlaylist(
        into local: LocalLibrary,
        source: Playlist,
        replaceKey: String? = nil
    ) async throws -> LocalLibrary {
        let imported = try await fetchPlaylistFeed(source)
        let newKey = imported.playlist.key
        var nextFeeds: [ImportedPlaylist] = []
        var replaced = false
        for existing in local.feeds {
            let existingKey = existing.playlist.key
            if existingKey == replaceKey || (replaceKey == nil && existingKey == newKey) {
                if !replaced {
                    nextFeeds.append(imported)
                    replaced = true
                }
            } else if existingKey != newKey {
                nextFeeds.append(existing)
            }
        }
        if !replaced {
            nextFeeds.append(imported)
        }
        return LocalLibrary(feeds: nextFeeds, groups: local.groups)
    }

    public func refreshAllPlaylists(in local: LocalLibrary) async -> (local: LocalLibrary, failed: Int) {
        var failed = 0
        var nextFeeds: [ImportedPlaylist] = []
        for feed in local.feeds {
            guard feed.playlist.enabled else {
                nextFeeds.append(feed)
                continue
            }
            if let refreshed = try? await fetchPlaylistFeed(feed.playlist) {
                nextFeeds.append(refreshed)
            } else {
                failed += 1
                nextFeeds.append(feed)
            }
        }
        return (LocalLibrary(feeds: nextFeeds, groups: local.groups), failed)
    }

    public func refreshShelves(addons: [Addon], previous: [Shelf]) async -> (shelves: [Shelf], failed: Int) {
        let oldById = Dictionary(previous.map { ($0.id, $0) }, uniquingKeysWith: { _, latest in latest })
        let active = addons.filter(\.enabled)
        let disabledKeys = Set(addons.filter { !$0.enabled }.map(\.key))
        let requests: [(Addon, Catalog)] = active.flatMap { addon in
            addon.catalogs.filter { $0.required.isEmpty }.map { (addon, $0) }
        }

        var results: [(index: Int, shelf: Shelf?, failed: Bool)] = []
        await withTaskGroup(of: (Int, Shelf?, Bool).self) { group in
            for (index, req) in requests.enumerated() {
                group.addTask { [stremio] in
                    let id = "\(req.0.key)/\(req.1.type)/\(req.1.id)"
                    if let loaded = try? await stremio.catalog(addon: req.0, spec: req.1) {
                        return (index, loaded, false)
                    } else {
                        return (index, oldById[id], true)
                    }
                }
            }
            for await item in group {
                results.append(item)
            }
        }
        results.sort { $0.index < $1.index }

        let preserved = previous.filter { shelf in
            disabledKeys.contains(where: { shelf.id.hasPrefix("\($0)/") })
        }
        let combined = results.compactMap(\.shelf) + preserved
        let failCount = results.filter(\.failed).count
        return (combined, failCount)
    }

    public func nextPage(addons: [Addon], shelf: Shelf) async throws -> Shelf {
        guard let offset = shelf.nextOffset,
              let addon = addons.first(where: { $0.enabled && shelf.id.hasPrefix("\($0.key)/") }),
              let spec = addon.catalogs.first(where: { shelf.id == "\(addon.key)/\($0.type)/\($0.id)" }) else {
            return shelf
        }
        let page = try await stremio.catalog(addon: addon, spec: spec, offset: offset)
        var seen = Set<String>()
        let combined = (shelf.titles + page.titles).filter { seen.insert($0.key).inserted }
        var updated = shelf
        updated.titles = combined
        updated.nextOffset = combined.count > shelf.titles.count ? page.nextOffset : nil
        return updated
    }

    public func searchCached(local: LocalLibrary, shelves: [Shelf], query: String, disabledKeys: Set<String>) -> [Title] {
        let activeShelves = disabledKeys.isEmpty
            ? shelves
            : shelves.filter { shelf in !disabledKeys.contains(where: { shelf.id.hasPrefix("\($0)/") }) }
        var seen = Set<String>()
        var matches: [Title] = []
        for title in local.titles {
            if title.name.localizedCaseInsensitiveContains(query) && seen.insert(title.key).inserted {
                matches.append(title)
                if matches.count == 300 { return matches }
            }
        }
        for shelf in activeShelves {
            for title in shelf.titles {
                if title.name.localizedCaseInsensitiveContains(query) && seen.insert(title.key).inserted {
                    matches.append(title)
                    if matches.count == 300 { return matches }
                }
            }
        }
        return matches
    }

    public func searchAddons(addons: [Addon], query: String) async -> [Title] {
        let requests: [(Addon, Catalog)] = addons
            .filter(\.enabled)
            .flatMap { addon in
                addon.catalogs
                    .filter { $0.search && $0.required.allSatisfy { $0 == "search" } }
                    .map { (addon, $0) }
            }

        var collected: [(Int, [Title])] = []
        await withTaskGroup(of: (Int, [Title]).self) { group in
            for (idx, req) in requests.enumerated() {
                group.addTask { [stremio] in
                    let titles = (try? await stremio.catalog(addon: req.0, spec: req.1, query: query).titles) ?? []
                    return (idx, titles)
                }
            }
            for await item in group {
                collected.append(item)
            }
        }
        collected.sort { $0.0 < $1.0 }
        return collected.flatMap(\.1)
    }

    public func detail(addons: [Addon], title: Title) async -> Title {
        if title.iptv { return title }
        let type = title.kind.stremioType
        let matches = addons
            .filter { $0.supports(resource: "meta", type: type, id: title.id) }
            .sorted { lhs, rhs in (lhs.name == title.provider) && (rhs.name != title.provider) }

        var metas: [(Int, Title?)] = []
        await withTaskGroup(of: (Int, Title?).self) { group in
            for (idx, addon) in matches.enumerated() {
                group.addTask { [stremio] in
                    let result = try? await stremio.metadata(addon: addon, title: title)
                    return (idx, result)
                }
            }
            for await item in group {
                metas.append(item)
            }
        }
        metas.sort { $0.0 < $1.0 }
        let resolvedMetas = metas.compactMap(\.1)
        guard let preferred = resolvedMetas.first else { return title }

        var episodesById: [String: [Episode]] = [:]
        var episodeOrder: [String] = []
        for ep in title.episodes + resolvedMetas.flatMap(\.episodes) {
            if episodesById[ep.id] == nil { episodeOrder.append(ep.id) }
            episodesById[ep.id, default: []].append(ep)
        }
        let mergedEpisodes: [Episode] = episodeOrder.compactMap { epId in
            guard let versions = episodesById[epId], var base = versions.first else { return nil }
            base.thumbnail = versions.first(where: { !$0.thumbnail.isEmpty })?.thumbnail ?? ""
            base.year = versions.first(where: { !$0.year.isEmpty })?.year ?? ""
            return base
        }.sorted { lhs, rhs in
            func seasonSortKey(_ season: Int?) -> Int {
                guard let season else { return Int.max }
                return season == 0 ? Int.max - 1 : season
            }
            let ls = seasonSortKey(lhs.season)
            let rs = seasonSortKey(rhs.season)
            if ls != rs { return ls < rs }
            return (lhs.number ?? Int.max) < (rhs.number ?? Int.max)
        }

        return Title(
            id: title.id,
            kind: title.kind,
            name: preferred.name,
            poster: preferred.poster.isEmpty ? title.poster : preferred.poster,
            backdrop: preferred.backdrop.isEmpty ? title.backdrop : preferred.backdrop,
            description: preferred.description.isEmpty ? title.description : preferred.description,
            year: preferred.year.isEmpty ? title.year : preferred.year,
            provider: title.provider,
            group: title.group,
            episodes: mergedEpisodes,
            allowHttp: preferred.allowHttp || title.allowHttp,
            iptv: title.iptv,
            genre: preferred.genre.isEmpty ? title.genre : preferred.genre,
            logo: preferred.logo.isEmpty ? title.logo : preferred.logo,
            runtime: preferred.runtime.isEmpty ? title.runtime : preferred.runtime,
            cast: preferred.cast.isEmpty ? title.cast : preferred.cast,
            genres: preferred.genres.isEmpty ? title.genres : preferred.genres
        )
    }

    public func clearSourcesCache() {
        sourcesCache.removeAll()
    }

    public func fetchSources(
        addons: [Addon],
        local: LocalLibrary,
        title: Title,
        episode: Episode?,
        force: Bool = false,
        onBatch: (@Sendable ([Source], Int, Int) async -> Void)? = nil
    ) async throws -> [Source] {
        let id = episode?.id ?? title.id
        let key = playbackKey(title: title, episode: episode)

        if !force && !title.iptv,
           let cached = sourcesCache[key],
           currentTimeMillis() - cached.timestampMs < 1_800_000 {
            await onBatch?(cached.sources, 1, 1)
            return cached.sources
        }

        if title.iptv {
            let entryId = id.hasPrefix("iptv:") ? String(id.dropFirst("iptv:".count)) : id
            guard let entry = local.entryIndex[entryId] else { return [] }
            let sources = [Source(
                provider: "IPTV",
                label: entry.title,
                url: entry.url,
                mime: entry.mime,
                allowHttp: local.allowHttp(for: entryId),
                headers: entry.headers
            )]
            await onBatch?(sources, 1, 1)
            return sources
        }

        let type = title.kind.stremioType
        let matches = addons.filter { $0.supports(resource: "stream", type: type, id: id) }
        guard !matches.isEmpty else { return [] }

        var allResponses: [[Source]?] = []
        var completed = 0
        await withTaskGroup(of: [Source]?.self) { group in
            for addon in matches {
                group.addTask { [stremio] in
                    try? await stremio.streams(addon: addon, type: type, id: id)
                }
            }
            for await result in group {
                completed += 1
                allResponses.append(result)
                await onBatch?(result ?? [], completed, matches.count)
            }
        }

        if allResponses.allSatisfy({ $0 == nil }) {
            throw FeedError("The add-ons couldn’t load streams. Try again.")
        }
        let flattened = allResponses.compactMap { $0 }.flatMap { $0 }
        if !flattened.isEmpty {
            sourcesCache[key] = (currentTimeMillis(), flattened)
        }
        return flattened
    }

    private func resolveImdbIdByName(title: Title) async -> String? {
        if title.id.hasPrefix("tt") { return title.id }
        if let cached = resolvedImdbCache[title.key] {
            return cached.isEmpty ? nil : cached
        }
        let type = title.kind.stremioType
        guard let searchCatalog = cinemetaDefaultAddon.catalogs.first(where: { $0.type == type && $0.search }) else {
            return nil
        }
        let cleanedRaw = cleanTitleForSubtitleLookup(title.name)
        let cleaned = cleanedRaw.isEmpty ? title.name.trimmingCharacters(in: .whitespacesAndNewlines) : cleanedRaw
        guard !cleaned.isEmpty else { return nil }

        var queries = [cleaned]
        if let colonPart = cleaned.split(separator: ":").first.map({ String($0).trimmingCharacters(in: .whitespaces) }),
           colonPart.count >= 3, colonPart != cleaned {
            queries.append(colonPart)
        }
        if let dashRange = cleaned.range(of: " - ") {
            let dashPart = String(cleaned[..<dashRange.lowerBound]).trimmingCharacters(in: .whitespaces)
            if dashPart.count >= 3 && !queries.contains(dashPart) {
                queries.append(dashPart)
            }
        }

        var bestId: String?
        var bestScore = 0
        for q in queries {
            let candidates = (try? await stremio.catalog(addon: cinemetaDefaultAddon, spec: searchCatalog, query: q).titles) ?? []
            for candidate in candidates where candidate.id.hasPrefix("tt") {
                let score = scoreTitleLooseMatch(cleaned, candidate.name)
                if score > bestScore {
                    bestScore = score
                    bestId = candidate.id
                }
            }
            if bestScore >= 85 { break }
        }
        resolvedImdbCache[title.key] = bestId ?? ""
        return bestId
    }

    public func fetchSubtitles(addons: [Addon], title: Title, episode: Episode?) async -> [Subtitle] {
        guard title.kind != .live else { return [] }
        let type = title.kind.stremioType
        let initialIds = buildSubtitleCandidateIds(title: title, episode: episode)
        let resolvedImdb = initialIds.contains(where: { $0.hasPrefix("tt") }) ? nil : await resolveImdbIdByName(title: title)
        let candidateIds = buildSubtitleCandidateIds(title: title, episode: episode, resolvedImdbId: resolvedImdb)
        guard !candidateIds.isEmpty else { return [] }

        var seenAddonUrls = Set<String>()
        let allAddons = (addons + [openSubtitlesDefaultAddon]).filter { seenAddonUrls.insert($0.url).inserted }
        let requests: [(Addon, String)] = candidateIds.flatMap { id in
            allAddons.filter { $0.supports(resource: "subtitles", type: type, id: id) }.map { ($0, id) }
        }

        var results: [Subtitle] = []
        await withTaskGroup(of: [Subtitle].self) { group in
            for (addon, id) in requests {
                group.addTask { [stremio] in
                    (try? await stremio.subtitles(addon: addon, type: type, id: id)) ?? []
                }
            }
            for await batch in group {
                results.append(contentsOf: batch)
            }
        }
        var seenSubUrls = Set<String>()
        return results.filter { seenSubUrls.insert($0.url).inserted }
    }

    public func downloadSubtitleText(url: String, allowHttp: Bool) async throws -> String {
        let (_, text) = try await downloadSubtitleFile(url: url, allowHttp: true)
        return text
    }

    public func downloadSubtitleFile(url: String, allowHttp: Bool = true) async throws -> (localURL: URL, text: String) {
        let validURL = try validatedHTTPURL(url, allowHttp: allowHttp)
        let (finalURL, data) = try await network.fetchData(url: validURL, allowHttp: allowHttp, maxBytes: 8 * 1024 * 1024)

        let decoded: String? = String(data: data, encoding: .utf8)
            ?? String(data: data, encoding: .windowsCP1252)
            ?? String(data: data, encoding: .isoLatin1)
            ?? String(data: data, encoding: String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.windowsArabic.rawValue))))

        guard let text = decoded, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw FeedError("Couldn’t decode the subtitle file.")
        }

        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        let subDir = caches.appendingPathComponent("DASH-Subtitles", isDirectory: true)
        try FileManager.default.createDirectory(at: subDir, withIntermediateDirectories: true)

        let extCandidate = finalURL.pathExtension.lowercased()
        let ext: String
        switch extCandidate {
        case "vtt", "ass", "ssa", "srt":
            ext = extCandidate
        default:
            ext = text.trimmingCharacters(in: .whitespacesAndNewlines).uppercased().hasPrefix("WEBVTT") ? "vtt" : "srt"
        }
        let fileURL = subDir.appendingPathComponent("\(sha256Digest(url)).\(ext)")
        try Data(text.utf8).write(to: fileURL, options: [.atomic])
        return (fileURL, text)
    }
}
