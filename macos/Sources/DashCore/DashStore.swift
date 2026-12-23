import Foundation

public struct SavedLibraryState: Codable, Equatable, Sendable {
    public var setupCompleted: Bool
    public var cinemetaDefaultAdded: Bool
    public var local: LocalLibrary
    public var addons: [Addon]
    public var shelves: [Shelf]
    public var favorites: [Title]
    public var progress: [Resume]
    public var recentChannels: [RecentChannel]
    public var recentSearches: [String]
    public var p2p: Bool
    public var defaultQuality: String
    public var defaultSubtitleLanguage: String
    public var defaultAudioLanguage: String
    public var autoFallbackSource: Bool
    public var subtitleFontSize: Int
    public var subtitleBgAlpha: Double
    public var lastCatalogRefresh: Int64
    public var appearance: AppAppearance
    public var preferredExternalPlayer: String

    public init(
        setupCompleted: Bool = false,
        cinemetaDefaultAdded: Bool = false,
        local: LocalLibrary = LocalLibrary(),
        addons: [Addon] = [],
        shelves: [Shelf] = [],
        favorites: [Title] = [],
        progress: [Resume] = [],
        recentChannels: [RecentChannel] = [],
        recentSearches: [String] = [],
        p2p: Bool = false,
        defaultQuality: String = "1080p",
        defaultSubtitleLanguage: String = "English",
        defaultAudioLanguage: String = "Auto",
        autoFallbackSource: Bool = false,
        subtitleFontSize: Int = 22,
        subtitleBgAlpha: Double = 0.72,
        lastCatalogRefresh: Int64 = 0,
        appearance: AppAppearance = .system,
        preferredExternalPlayer: String = "Auto"
    ) {
        self.setupCompleted = setupCompleted
        self.cinemetaDefaultAdded = cinemetaDefaultAdded
        self.local = local
        self.addons = addons
        self.shelves = shelves
        self.favorites = favorites
        self.progress = progress
        self.recentChannels = recentChannels
        self.recentSearches = recentSearches
        self.p2p = p2p
        self.defaultQuality = defaultQuality
        self.defaultSubtitleLanguage = defaultSubtitleLanguage
        self.defaultAudioLanguage = defaultAudioLanguage
        self.autoFallbackSource = autoFallbackSource
        self.subtitleFontSize = subtitleFontSize
        self.subtitleBgAlpha = subtitleBgAlpha
        self.lastCatalogRefresh = lastCatalogRefresh
        self.appearance = appearance
        self.preferredExternalPlayer = preferredExternalPlayer
    }
}

public actor DashStore {
    private let directoryURL: URL
    private let stateFileURL: URL
    private let encoder: JSONEncoder
    private let decoder: JSONDecoder

    public init(directoryURL: URL? = nil) {
        if let directoryURL {
            self.directoryURL = directoryURL
        } else {
            let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
                ?? FileManager.default.temporaryDirectory
            self.directoryURL = appSupport.appendingPathComponent("DASH", isDirectory: true)
        }
        self.stateFileURL = self.directoryURL.appendingPathComponent("library-state.json")
        self.encoder = JSONEncoder()
        self.encoder.outputFormatting = [.sortedKeys]
        self.decoder = JSONDecoder()
    }

    public func load() -> SavedLibraryState {
        guard let data = try? Data(contentsOf: stateFileURL),
              let state = try? decoder.decode(SavedLibraryState.self, from: data) else {
            return SavedLibraryState()
        }
        return state
    }

    public func save(_ state: SavedLibraryState) throws {
        try FileManager.default.createDirectory(at: directoryURL, withIntermediateDirectories: true)
        let data = try encoder.encode(state)
        try data.write(to: stateFileURL, options: [.atomic])
    }

    public func reset() throws {
        if FileManager.default.fileExists(atPath: stateFileURL.path) {
            try FileManager.default.removeItem(at: stateFileURL)
        }
    }
}
