import CryptoKit
import Foundation

public enum Kind: String, Codable, CaseIterable, Hashable, Sendable {
    case live = "LIVE"
    case movie = "MOVIE"
    case series = "SERIES"
    case hidden = "HIDDEN"

    public var label: String {
        switch self {
        case .live: return "Live TV"
        case .movie: return "Movies"
        case .series: return "TV Shows"
        case .hidden: return "Hidden"
        }
    }

    public var singularLabel: String {
        switch self {
        case .live: return "Channel"
        case .movie: return "Movie"
        case .series: return "TV Show"
        case .hidden: return "Hidden"
        }
    }

    public var stremioType: String {
        self == .series ? "series" : "movie"
    }

    public static func fromStremioType(_ type: String) -> Kind? {
        switch type.lowercased() {
        case "movie": return .movie
        case "series": return .series
        default: return nil
        }
    }
}

public enum AppAppearance: String, Codable, CaseIterable, Hashable, Sendable {
    case system
    case dark
    case light

    public var label: String {
        switch self {
        case .system: return "System"
        case .dark: return "Dark"
        case .light: return "Light"
        }
    }
}

public func playlistDisplayName(_ rawURL: String) -> String {
    let trimmed = rawURL.trimmingCharacters(in: .whitespacesAndNewlines)
    if trimmed == starterIptvURL { return "IPTV.org" }
    guard let parsed = parseHTTPURL(trimmed), let host = parsed.host, !host.isEmpty else {
        return trimmed
    }
    let file = parsed.lastPathComponent
    let generic: Set<String> = ["", "/", "index.m3u", "index.m3u8", "playlist.m3u", "playlist.m3u8", "get.php"]
    return !generic.contains(file.lowercased()) ? "\(file) · \(host)" : host
}

public struct Playlist: Codable, Equatable, Hashable, Sendable {
    public var url: String
    public var guide: String
    public var allowHttp: Bool
    public var groups: [String: Kind]
    public var enabled: Bool

    public var key: String { sha256Digest(url) }
    public var displayName: String { playlistDisplayName(url) }

    public init(
        url: String,
        guide: String = "",
        allowHttp: Bool = false,
        groups: [String: Kind] = [:],
        enabled: Bool = true
    ) {
        self.url = url
        self.guide = guide
        self.allowHttp = allowHttp
        self.groups = groups
        self.enabled = enabled
    }

    private enum CodingKeys: String, CodingKey {
        case url, guide, allowHttp, groups, enabled
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.url = try c.decode(String.self, forKey: .url)
        self.guide = try c.decodeIfPresent(String.self, forKey: .guide) ?? ""
        self.allowHttp = try c.decodeIfPresent(Bool.self, forKey: .allowHttp) ?? false
        self.groups = try c.decodeIfPresent([String: Kind].self, forKey: .groups) ?? [:]
        self.enabled = try c.decodeIfPresent(Bool.self, forKey: .enabled) ?? true
    }
}

public struct FeedEntry: Codable, Equatable, Hashable, Identifiable, Sendable {
    public var id: String
    public var title: String
    public var url: String
    public var group: String
    public var channelId: String
    public var image: String
    public var mime: String?
    public var headers: [String: String]

    public init(
        id: String,
        title: String,
        url: String,
        group: String,
        channelId: String = "",
        image: String = "",
        mime: String? = nil,
        headers: [String: String] = [:]
    ) {
        self.id = id
        self.title = title
        self.url = url
        self.group = group
        self.channelId = channelId
        self.image = image
        self.mime = mime
        self.headers = headers
    }

    private enum CodingKeys: String, CodingKey {
        case id, title, url, group, channelId, image, mime, headers
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.id = try c.decode(String.self, forKey: .id)
        self.title = try c.decode(String.self, forKey: .title)
        self.url = try c.decode(String.self, forKey: .url)
        self.group = try c.decode(String.self, forKey: .group)
        self.channelId = try c.decodeIfPresent(String.self, forKey: .channelId) ?? ""
        self.image = try c.decodeIfPresent(String.self, forKey: .image) ?? ""
        self.mime = try c.decodeIfPresent(String.self, forKey: .mime)
        self.headers = try c.decodeIfPresent([String: String].self, forKey: .headers) ?? [:]
    }
}

public struct ImportedPlaylist: Codable, Equatable, Hashable, Identifiable, Sendable {
    public var playlist: Playlist
    public var entries: [FeedEntry]
    public var guide: [Program]

    public var id: String { playlist.key }

    public init(playlist: Playlist, entries: [FeedEntry] = [], guide: [Program] = []) {
        self.playlist = playlist
        self.entries = entries
        self.guide = guide
    }
}

public struct Program: Codable, Equatable, Hashable, Sendable {
    public var channel: String
    public var start: Int64
    public var end: Int64
    public var title: String

    public init(channel: String, start: Int64, end: Int64, title: String) {
        self.channel = channel
        self.start = start
        self.end = end
        self.title = title
    }

    public func progress(at nowMs: Int64 = currentTimeMillis()) -> Double {
        let total = Double(max(1, end - start))
        let elapsed = Double(nowMs - start)
        return min(max(elapsed / total, 0.0), 1.0)
    }
}

public struct Episode: Codable, Equatable, Hashable, Identifiable, Sendable {
    public var id: String
    public var name: String
    public var season: Int?
    public var number: Int?
    public var thumbnail: String
    public var year: String
    public var overview: String

    public init(
        id: String,
        name: String,
        season: Int? = nil,
        number: Int? = nil,
        thumbnail: String = "",
        year: String = "",
        overview: String = ""
    ) {
        self.id = id
        self.name = name
        self.season = season
        self.number = number
        self.thumbnail = thumbnail
        self.year = year
        self.overview = overview
    }

    private enum CodingKeys: String, CodingKey {
        case id, name, season, number, thumbnail, year, overview
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        name = try c.decode(String.self, forKey: .name)
        season = try c.decodeIfPresent(Int.self, forKey: .season)
        number = try c.decodeIfPresent(Int.self, forKey: .number)
        thumbnail = try c.decodeIfPresent(String.self, forKey: .thumbnail) ?? ""
        year = try c.decodeIfPresent(String.self, forKey: .year) ?? ""
        overview = try c.decodeIfPresent(String.self, forKey: .overview) ?? ""
    }
}

public struct Title: Codable, Equatable, Hashable, Identifiable, Sendable {
    public var id: String
    public var kind: Kind
    public var name: String
    public var poster: String
    public var backdrop: String
    public var description: String
    public var year: String
    public var provider: String
    public var group: String
    public var episodes: [Episode]
    public var allowHttp: Bool
    public var iptv: Bool
    public var genre: String
    public var logo: String
    public var runtime: String
    public var cast: [String]
    public var genres: [String]

    public init(
        id: String,
        kind: Kind,
        name: String,
        poster: String = "",
        backdrop: String = "",
        description: String = "",
        year: String = "",
        provider: String = "",
        group: String = "",
        episodes: [Episode] = [],
        allowHttp: Bool = false,
        iptv: Bool = false,
        genre: String = "",
        logo: String = "",
        runtime: String = "",
        cast: [String] = [],
        genres: [String] = []
    ) {
        self.id = id
        self.kind = kind
        self.name = name
        self.poster = poster
        self.backdrop = backdrop
        self.description = description
        self.year = year
        self.provider = provider
        self.group = group
        self.episodes = episodes
        self.allowHttp = allowHttp
        self.iptv = iptv
        self.genre = genre
        self.logo = logo
        self.runtime = runtime
        self.cast = cast
        self.genres = genres
    }

    public var key: String {
        "\(iptv ? "playlist/" : "")\(kind.rawValue):\(id)"
    }

    public var allGenres: [String] {
        if !genres.isEmpty { return genres }
        return genre.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? [] : [genre]
    }
}

public struct Catalog: Codable, Equatable, Hashable, Sendable {
    public var id: String
    public var type: String
    public var name: String
    public var search: Bool
    public var skip: Bool
    public var required: [String]

    public init(id: String, type: String, name: String, search: Bool, skip: Bool, required: [String]) {
        self.id = id
        self.type = type
        self.name = name
        self.search = search
        self.skip = skip
        self.required = required
    }
}

public struct AddonResource: Codable, Equatable, Hashable, Sendable {
    public var name: String
    public var types: [String]
    public var prefixes: [String]

    public init(name: String, types: [String] = [], prefixes: [String] = []) {
        self.name = name
        self.types = types
        self.prefixes = prefixes
    }
}

public struct Addon: Codable, Equatable, Hashable, Identifiable, Sendable {
    public var url: String
    public var name: String
    public var allowHttp: Bool
    public var types: [String]
    public var prefixes: [String]
    public var resources: [AddonResource]
    public var catalogs: [Catalog]
    public var enabled: Bool

    public init(
        url: String,
        name: String,
        allowHttp: Bool,
        types: [String],
        prefixes: [String],
        resources: [AddonResource],
        catalogs: [Catalog],
        enabled: Bool = true
    ) {
        self.url = url
        self.name = name
        self.allowHttp = allowHttp
        self.types = types
        self.prefixes = prefixes
        self.resources = resources
        self.catalogs = catalogs
        self.enabled = enabled
    }

    public var key: String { sha256Digest(url) }
    public var id: String { key }

    public func supports(resource: String, type: String, id: String) -> Bool {
        guard enabled else { return false }
        return resources.contains { res in
            guard res.name == resource else { return false }
            let supportedTypes = res.types.isEmpty ? types : res.types
            let supportedPrefixes = res.prefixes.isEmpty ? prefixes : res.prefixes
            let typeMatch = supportedTypes.isEmpty || supportedTypes.contains(type)
            let prefixMatch = supportedPrefixes.isEmpty || supportedPrefixes.contains(where: { id.hasPrefix($0) })
            return typeMatch && prefixMatch
        }
    }
}

public struct Subtitle: Codable, Equatable, Hashable, Identifiable, Sendable {
    public var url: String
    public var language: String
    public var label: String
    public var source: String

    public var id: String { "\(url)|\(language)|\(label)" }

    public init(url: String, language: String, label: String = "", source: String = "") {
        self.url = url
        self.language = language
        self.label = label
        self.source = source
    }
}

public struct Source: Codable, Equatable, Hashable, Identifiable, Sendable {
    public var provider: String
    public var label: String
    public var url: String?
    public var magnet: String?
    public var fileIndex: Int?
    public var mime: String?
    public var subtitles: [Subtitle]
    public var allowHttp: Bool
    public var headers: [String: String]
    public var description: String
    public var seeds: Int?

    public var id: String {
        "\(provider)|\(url ?? "")|\(magnet ?? "")|\(fileIndex.map(String.init) ?? "")|\(label)"
    }

    public var isDirect: Bool { url != nil }
    public var isTorrent: Bool { url == nil && magnet != nil }

    public init(
        provider: String,
        label: String,
        url: String? = nil,
        magnet: String? = nil,
        fileIndex: Int? = nil,
        mime: String? = nil,
        subtitles: [Subtitle] = [],
        allowHttp: Bool = false,
        headers: [String: String] = [:],
        description: String = "",
        seeds: Int? = nil
    ) {
        self.provider = provider
        self.label = label
        self.url = url
        self.magnet = magnet
        self.fileIndex = fileIndex
        self.mime = mime
        self.subtitles = subtitles
        self.allowHttp = allowHttp
        self.headers = headers
        self.description = description
        self.seeds = seeds
    }
}

public struct Shelf: Codable, Equatable, Hashable, Identifiable, Sendable {
    public var id: String
    public var name: String
    public var kind: Kind
    public var titles: [Title]
    public var nextOffset: Int?

    public init(id: String, name: String, kind: Kind, titles: [Title], nextOffset: Int? = nil) {
        self.id = id
        self.name = name
        self.kind = kind
        self.titles = titles
        self.nextOffset = nextOffset
    }
}

public struct Resume: Codable, Equatable, Hashable, Identifiable, Sendable {
    public var title: Title
    public var episode: Episode?
    public var position: Int64
    public var updated: Int64
    public var duration: Int64?
    public var source: Source?
    public var subtitleUrl: String?
    public var subtitleLanguage: String?
    public var subtitleDelayMs: Int64
    public var ended: Bool
    public var subtitleMode: String?
    public var subtitleLabel: String?
    public var subtitleTrackIndex: Int?

    public var key: String { playbackKey(title: title, episode: episode) }
    public var id: String { key }
    public var isWatched: Bool { ended || isPositionWatched(positionMs: position, durationMs: duration) }
    public var canResume: Bool { !isWatched && position >= 1_000 }
    public var effectiveSubtitleMode: String? {
        subtitleMode ?? ((subtitleUrl?.isEmpty == false) ? "external" : nil)
    }

    public var progressFraction: Double {
        guard let duration, duration > 0 else { return 0 }
        return min(max(Double(position) / Double(duration), 0), 1)
    }

    public init(
        title: Title,
        episode: Episode?,
        position: Int64,
        updated: Int64,
        duration: Int64? = nil,
        source: Source? = nil,
        subtitleUrl: String? = nil,
        subtitleLanguage: String? = nil,
        subtitleDelayMs: Int64 = 0,
        ended: Bool = false,
        subtitleMode: String? = nil,
        subtitleLabel: String? = nil,
        subtitleTrackIndex: Int? = nil
    ) {
        self.title = title
        self.episode = episode
        self.position = position
        self.updated = updated
        self.duration = duration
        self.source = source
        self.subtitleUrl = subtitleUrl
        self.subtitleLanguage = subtitleLanguage
        self.subtitleDelayMs = subtitleDelayMs
        self.ended = ended
        self.subtitleMode = subtitleMode
        self.subtitleLabel = subtitleLabel
        self.subtitleTrackIndex = subtitleTrackIndex
    }
}

public struct RecentChannel: Codable, Equatable, Hashable, Sendable {
    public var id: String
    public var updated: Int64

    public init(id: String, updated: Int64) {
        self.id = id
        self.updated = updated
    }
}

public struct PlayRequest: Equatable, Identifiable, Sendable {
    public var title: Title
    public var episode: Episode?
    public var source: Source
    public var resumeMs: Int64
    public var token: UUID

    public var id: UUID { token }

    public init(title: Title, episode: Episode?, source: Source, resumeMs: Int64, token: UUID = UUID()) {
        self.title = title
        self.episode = episode
        self.source = source
        self.resumeMs = resumeMs
        self.token = token
    }
}

public struct LocalLibrary: Codable, Equatable, Sendable {
    public var feeds: [ImportedPlaylist]
    public var groups: [String: Kind]

    public init(feeds: [ImportedPlaylist] = [], groups: [String: Kind] = [:]) {
        self.feeds = feeds
        self.groups = groups
    }

    public init(playlist: Playlist?, entries: [FeedEntry] = [], guide: [Program] = []) {
        if let playlist {
            let cleaned = Playlist(url: playlist.url, guide: playlist.guide, allowHttp: playlist.allowHttp, groups: [:], enabled: playlist.enabled)
            self.feeds = [ImportedPlaylist(playlist: cleaned, entries: entries, guide: guide)]
            self.groups = playlist.groups
        } else {
            self.feeds = []
            self.groups = [:]
        }
    }

    private enum CodingKeys: String, CodingKey {
        case feeds, groups
        // Legacy keys for automatic migration
        case playlist, entries, guide
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        if let decodedFeeds = try c.decodeIfPresent([ImportedPlaylist].self, forKey: .feeds) {
            self.feeds = decodedFeeds
            self.groups = try c.decodeIfPresent([String: Kind].self, forKey: .groups) ?? [:]
        } else if let legacyPlaylist = try c.decodeIfPresent(Playlist.self, forKey: .playlist) {
            let legacyEntries = try c.decodeIfPresent([FeedEntry].self, forKey: .entries) ?? []
            let legacyGuide = try c.decodeIfPresent([Program].self, forKey: .guide) ?? []
            let cleaned = Playlist(
                url: legacyPlaylist.url,
                guide: legacyPlaylist.guide,
                allowHttp: legacyPlaylist.allowHttp,
                groups: [:],
                enabled: legacyPlaylist.enabled
            )
            self.feeds = [ImportedPlaylist(playlist: cleaned, entries: legacyEntries, guide: legacyGuide)]
            self.groups = legacyPlaylist.groups
        } else {
            self.feeds = []
            self.groups = [:]
        }
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(feeds, forKey: .feeds)
        try c.encode(groups, forKey: .groups)
    }

    public var playlists: [Playlist] {
        feeds.map(\.playlist)
    }

    public var hasPlaylists: Bool {
        !feeds.isEmpty
    }

    public var activeFeeds: [ImportedPlaylist] {
        feeds.filter { $0.playlist.enabled }
    }

    public var entries: [FeedEntry] {
        var orderedKeys: [String] = []
        var byId: [String: FeedEntry] = [:]
        for feed in activeFeeds {
            for entry in feed.entries {
                if byId[entry.id] == nil {
                    orderedKeys.append(entry.id)
                }
                byId[entry.id] = entry
            }
        }
        return orderedKeys.compactMap { byId[$0] }
    }

    public var entryAllowHttp: [String: Bool] {
        var map: [String: Bool] = [:]
        for feed in activeFeeds {
            let allow = feed.playlist.allowHttp
            for entry in feed.entries {
                map[entry.id] = allow
            }
        }
        return map
    }

    public var guide: [Program] {
        var seen = Set<Program>()
        var combined: [Program] = []
        for feed in activeFeeds {
            for prog in feed.guide where seen.insert(prog).inserted {
                combined.append(prog)
            }
        }
        return combined.sorted { $0.start < $1.start }
    }

    public var titles: [Title] {
        guard !activeFeeds.isEmpty else { return [] }
        let allowMap = entryAllowHttp
        return playlistTitles(groups: groups, entries: entries) { allowMap[$0] == true }
    }

    public var liveTitles: [Title] {
        titles.filter { $0.kind == .live }
    }

    public var entryIndex: [String: FeedEntry] {
        Dictionary(entries.map { ($0.id, $0) }, uniquingKeysWith: { _, latest in latest })
    }

    public var schedule: [String: [Program]] {
        Dictionary(grouping: guide, by: \.channel)
    }

    public var channelIndex: [String: Title] {
        Dictionary(liveTitles.map { ($0.id, $0) }, uniquingKeysWith: { _, latest in latest })
    }

    public func allowHttp(for entryId: String) -> Bool {
        entryAllowHttp[entryId] == true
    }
}

// MARK: - Constants & Default Addons

public let cinemetaManifestURL = "https://v3-cinemeta.strem.io/manifest.json"
public let openSubtitlesManifestURL = "https://opensubtitles-v3.strem.io/manifest.json"
public let starterIptvURL = "https://iptv-org.github.io/iptv/index.m3u"
public let starterTorrentioURL = "https://torrentio.strem.fun/providers=yts,1337x,rarbg,thepiratebay|sort=seeders/manifest.json"
public let otherChannelGroup = "Other channels"
public let favoritesGroupKey = "\u{0000}favorites"

public let defaultTrackers: [String] = [
    "udp://tracker.opentrackr.org:1337/announce",
    "udp://open.stealth.si:80/announce",
    "udp://tracker.torrent.eu.org:451/announce",
    "udp://tracker.openbittorrent.com:6969/announce",
    "udp://open.tracker.cl:1337/announce",
    "udp://opentracker.i2p.rocks:6969/announce",
    "udp://explodie.org:6969/announce",
    "http://tracker.openbittorrent.com:80/announce"
]

public let cinemetaDefaultAddon = Addon(
    url: cinemetaManifestURL,
    name: "Cinemeta",
    allowHttp: false,
    types: ["movie", "series"],
    prefixes: ["tt"],
    resources: [AddonResource(name: "catalog"), AddonResource(name: "meta"), AddonResource(name: "addon_catalog")],
    catalogs: ["movie", "series"].flatMap { type in
        [
            Catalog(id: "top", type: type, name: "Popular", search: true, skip: true, required: []),
            Catalog(id: "year", type: type, name: "New", search: false, skip: true, required: ["genre"]),
            Catalog(id: "imdbRating", type: type, name: "Featured", search: false, skip: true, required: [])
        ]
    } + [
        Catalog(id: "last-videos", type: "series", name: "Last videos", search: false, skip: false, required: ["lastVideosIds"]),
        Catalog(id: "calendar-videos", type: "series", name: "Calendar videos", search: false, skip: false, required: ["calendarVideosIds"])
    ]
)

public let openSubtitlesDefaultAddon = Addon(
    url: openSubtitlesManifestURL,
    name: "OpenSubtitles",
    allowHttp: false,
    types: ["movie", "series"],
    prefixes: ["tt"],
    resources: [AddonResource(name: "subtitles")],
    catalogs: []
)

// MARK: - Core Pure Helpers

public func currentTimeMillis() -> Int64 {
    Int64(Date().timeIntervalSince1970 * 1000.0)
}

public func playbackKey(title: Title, episode: Episode?) -> String {
    "\(title.key)/\(episode?.id ?? "")"
}

public func isPositionWatched(positionMs: Int64, durationMs: Int64?) -> Bool {
    guard let durationMs, durationMs > 0, positionMs >= 1_000 else { return false }
    return (durationMs - positionMs) < 60_000 || (durationMs >= 300_000 && positionMs * 100 >= durationMs * 95)
}

public func latestResumes(_ progress: [Resume]) -> [Resume] {
    var seenKeys = Set<String>()
    var result: [Resume] = []
    let sorted = progress
        .filter { $0.isWatched || $0.position >= 1_000 }
        .sorted { $0.updated > $1.updated }
    for item in sorted {
        if seenKeys.insert(item.title.key).inserted && item.canResume {
            result.append(item)
        }
    }
    return result
}

public func latestTitleActivity(_ progress: [Resume], titleKey: String) -> Resume? {
    progress
        .filter { $0.title.key == titleKey && ($0.isWatched || $0.position >= 1_000) }
        .max(by: { $0.updated < $1.updated })
}

public func nextEpisodeAfter(_ episodes: [Episode], current: Episode?) -> Episode? {
    guard let current, !episodes.isEmpty else { return nil }
    if let idx = episodes.firstIndex(where: { $0.id == current.id }) {
        return episodes.indices.contains(idx + 1) ? episodes[idx + 1] : nil
    }
    if let season = current.season, let number = current.number,
       let idx = episodes.firstIndex(where: { $0.season == season && $0.number == number }) {
        return episodes.indices.contains(idx + 1) ? episodes[idx + 1] : nil
    }
    return nil
}

public func isGenericEpisodeName(_ name: String, number: Int? = nil) -> Bool {
    let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
    if trimmed.isEmpty { return true }
    let lower = trimmed.lowercased()
    if lower == "episode" || lower == "ep" { return true }
    if let number {
        let genericForms = [
            "episode \(number)",
            "episode 0\(number)",
            "ep \(number)",
            "ep. \(number)",
            "ep\(number)",
            "e\(number)",
            "e0\(number)"
        ]
        if genericForms.contains(lower) { return true }
    }
    return lower.range(of: #"^(?:episode|ep\.?)\s*\d+$"#, options: .regularExpression) != nil
}

public func episodeShortLabel(_ episode: Episode) -> String {
    if let season = episode.season, let number = episode.number {
        return "S\(season), E\(number)"
    }
    if let number = episode.number {
        return "E\(number)"
    }
    return episode.name
}

public func episodeDisplayLine(_ episode: Episode) -> String {
    let short = episodeShortLabel(episode)
    let trimmed = episode.name.trimmingCharacters(in: .whitespacesAndNewlines)
    if !trimmed.isEmpty,
       !isGenericEpisodeName(trimmed, number: episode.number),
       trimmed.caseInsensitiveCompare(short) != .orderedSame {
        return short.isEmpty ? trimmed : "\(short) · \(trimmed)"
    }
    return short.isEmpty ? trimmed : short
}

public func resumeCaption(_ resume: Resume) -> String {
    if resume.title.kind == .live { return "Live TV" }
    let episodeLabel: String? = {
        guard let ep = resume.episode else { return nil }
        if let s = ep.season, let n = ep.number { return "S\(s), E\(n)" }
        return ep.name
    }()
    let total = resume.duration.flatMap { $0 > 0 ? $0 : nil }
    let minutes = (total.map { max(0, $0 - resume.position) } ?? resume.position) / 60_000
    let timeText: String
    if minutes < 1 {
        timeText = "Just started"
    } else if minutes < 60 {
        timeText = "\(minutes)m left"
    } else {
        timeText = "\(minutes / 60)h \(minutes % 60)m left"
    }
    return [episodeLabel, timeText].compactMap { $0 }.joined(separator: " · ")
}

public func seasonLabel(_ season: Int?) -> String {
    switch season {
    case nil: return "Other Episodes"
    case 0: return "Specials"
    case let value?: return "Season \(value)"
    }
}

public func sha256Digest(_ value: String) -> String {
    let digest = SHA256.hash(data: Data(value.utf8))
    return digest.prefix(16).map { String(format: "%02x", $0) }.joined()
}
