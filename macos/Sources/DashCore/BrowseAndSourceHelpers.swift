import Foundation

public let videoKinds: [Kind] = [.series, .movie]

public func browseShelves(addons: [Shelf], local: [Title], disabledAddonKeys: Set<String> = []) -> [Shelf] {
    let activeAddons: [Shelf]
    if disabledAddonKeys.isEmpty {
        activeAddons = addons
    } else {
        activeAddons = addons.filter { shelf in
            !disabledAddonKeys.contains(where: { shelf.id.hasPrefix("\($0)/") })
        }
    }

    var localGroupOrder: [(Kind, String)] = []
    var localGrouped: [String: [Title]] = [:]
    for title in local where videoKinds.contains(title.kind) {
        let composite = "\(title.kind.rawValue)|\(title.group)"
        if localGrouped[composite] == nil {
            localGroupOrder.append((title.kind, title.group))
        }
        localGrouped[composite, default: []].append(title)
    }

    let localShelves: [Shelf] = localGroupOrder.compactMap { (kind, group) in
        let composite = "\(kind.rawValue)|\(group)"
        guard let titles = localGrouped[composite], !titles.isEmpty else { return nil }
        return Shelf(id: "iptv/\(kind.rawValue)/\(sha256Digest(group))", name: group, kind: kind, titles: titles)
    }

    let catalogs = (activeAddons + localShelves).filter { !$0.titles.isEmpty }
    let ranked: [Shelf] = videoKinds.compactMap { kind in
        var seen = Set<String>()
        var picked: [Title] = []
        for shelf in catalogs where shelf.kind == kind {
            for title in shelf.titles {
                if seen.insert(title.key).inserted {
                    picked.append(title)
                    if picked.count == 10 { break }
                }
            }
            if picked.count == 10 { break }
        }
        guard !picked.isEmpty else { return nil }
        let singular = kind == .series ? "TV Show" : "Movie"
        let name = picked.count == 1 ? "Top \(singular)" : "Top \(picked.count) \(singular)s"
        return Shelf(id: "ranked/\(kind.rawValue)", name: name, kind: kind, titles: picked)
    }

    return ranked + catalogs
}

public func extractBrowseCategories(shelves: [Shelf], limit: Int = 18) -> [String] {
    var counts: [String: Int] = [:]
    var seen = Set<String>()
    for shelf in shelves {
        for title in shelf.titles {
            guard seen.insert(title.key).inserted else { continue }
            for genre in title.allGenres {
                counts[genre, default: 0] += 1
            }
        }
    }
    return counts
        .sorted { lhs, rhs in
            if lhs.value != rhs.value { return lhs.value > rhs.value }
            return lhs.key < rhs.key
        }
        .prefix(limit)
        .map(\.key)
}

public func filterTitlesByCategory(shelves: [Shelf], category: String) -> [Title] {
    var seen = Set<String>()
    var matched: [Title] = []
    for shelf in shelves {
        for title in shelf.titles {
            guard seen.insert(title.key).inserted else { continue }
            if title.allGenres.contains(where: { $0.caseInsensitiveCompare(category) == .orderedSame }) {
                matched.append(title)
            }
        }
    }
    return matched
}

public func featuredTitles(shelves: [Shelf], kind: Kind?) -> [Title] {
    let cinemetaPrefix = "\(cinemetaDefaultAddon.key)/"
    let ordered = shelves.sorted { lhs, rhs in
        let l = lhs.id.hasPrefix(cinemetaPrefix)
        let r = rhs.id.hasPrefix(cinemetaPrefix)
        return l && !r
    }

    func collect(_ targetKind: Kind) -> [Title] {
        var seen = Set<String>()
        var result: [Title] = []
        for shelf in ordered where shelf.kind == targetKind {
            for title in shelf.titles where (!title.backdrop.isEmpty || !title.poster.isEmpty) {
                if seen.insert(title.key).inserted {
                    result.append(title)
                    if result.count == 8 { return result }
                }
            }
        }
        return result
    }

    if let kind { return collect(kind) }
    let movies = collect(.movie)
    let shows = collect(.series)
    var interleaved: [Title] = []
    let count = max(movies.count, shows.count)
    for i in 0..<count {
        if i < movies.count { interleaved.append(movies[i]) }
        if i < shows.count { interleaved.append(shows[i]) }
        if interleaved.count >= 8 { break }
    }
    return Array(interleaved.prefix(8))
}

// MARK: - Source Metadata, Filtering & Sorting

private let qualityRegex = try! NSRegularExpression(pattern: #"\b(4k|2160p|1440p|1080p|720p|480p|360p)\b"#, options: [.caseInsensitive])
private let seedRegex = try! NSRegularExpression(
    pattern: #"(?:\b(?:seeds?|seeders?)\s*[:=]?\s*|👤\s*)([0-9]+(?:,[0-9]{3})*)|\b([0-9]+(?:,[0-9]{3})*)\s+(?:seeds?|seeders?)\b"#,
    options: [.caseInsensitive]
)
private let sizeRegex = try! NSRegularExpression(pattern: #"\b(\d+(?:[.,]\d+)?)\s*(TB|GB|MB|TiB|GiB|MiB)\b"#, options: [.caseInsensitive])
private let sourcePrefixRegex = try! NSRegularExpression(pattern: #"(?:🛰️?\s*)?\bSource\s*:\s*([^|\n•]+)"#, options: [.caseInsensitive])
private let trackerGearRegex = try! NSRegularExpression(pattern: #"(?:⚙️?|🔍)\s*([^\n|•💾👤🌐🔍⚙️📝🎧]+)"#, options: [])
private let subtitleHintRegex = try! NSRegularExpression(
    pattern: #"📝\s*Subtitles?|\bSubtitles?\s*:|\b(?:Multi[- ]?Sub(?:s|titles)?|HardSub|SoftSub|EngSub|Subbed|Closed\s*Captions?|CC)\b"#,
    options: [.caseInsensitive]
)
private let infoHashExtractRegex = try! NSRegularExpression(pattern: #"xt=urn:btih:([0-9a-fA-F]{40}|[A-Za-z2-7]{32})"#, options: [.caseInsensitive])
private let metadataInlineStripRegex = try! NSRegularExpression(
    pattern: #"(?:👤|💾|⚙️?|🔍|🛰️?|📝|🎧|🌐|🇬🇧|🇺🇸|🇫🇷|🇪🇸|🇩🇪|🇮🇹|🇵🇹|🇷🇺|🇮🇳|🇦🇪|🇲🇦|🇸🇦|🇯🇵|🇰🇷|🇨🇳|🇧🇷|🇵🇱|🇳🇱|🇹🇷|⭐).*$"#,
    options: []
)
private let sourceMetaPrefixRegex = try! NSRegularExpression(
    pattern: #"\b(?:Source|Seeds?|Seeders?|Size|Subtitles?)\s*:.*$"#,
    options: [.caseInsensitive]
)

public enum SourceSortMode: String, CaseIterable, Hashable, Sendable {
    case best = "Best"
    case seeds = "Seeds"
    case size = "Size"

    public var label: String { rawValue }
}

public enum SourceHealth: Sendable {
    case direct
    case unknown
    case high
    case medium
    case low
}

public extension Source {
    var qualityLabel: String? {
        let combined = "\(label) \(description)"
        let ns = combined as NSString
        guard let match = qualityRegex.firstMatch(in: combined, range: NSRange(location: 0, length: ns.length)) else { return nil }
        let raw = ns.substring(with: match.range).lowercased()
        return (raw == "2160p" || raw == "4k") ? "4K" : raw
    }

    var seedCount: Int? {
        if let seeds, seeds >= 0 { return seeds }
        let combined = "\(label) \(description)"
        let ns = combined as NSString
        guard let match = seedRegex.firstMatch(in: combined, range: NSRange(location: 0, length: ns.length)) else { return nil }
        for group in 1...2 {
            let r = match.range(at: group)
            if r.location != NSNotFound {
                let text = ns.substring(with: r).replacingOccurrences(of: ",", with: "")
                if let val = Int(text) { return val }
            }
        }
        return nil
    }

    var fileSizeText: String? {
        let combined = "\(description) \(label)"
        let ns = combined as NSString
        guard let match = sizeRegex.firstMatch(in: combined, range: NSRange(location: 0, length: ns.length)) else { return nil }
        let amount = ns.substring(with: match.range(at: 1)).replacingOccurrences(of: ",", with: ".")
        let unitRaw = ns.substring(with: match.range(at: 2)).uppercased()
        let unit: String
        switch unitRaw {
        case "TIB", "TB": unit = "TB"
        case "GIB", "GB": unit = "GB"
        default: unit = "MB"
        }
        return "\(amount) \(unit)"
    }

    var fileSizeBytes: Int64? {
        let combined = "\(description) \(label)"
        let ns = combined as NSString
        guard let match = sizeRegex.firstMatch(in: combined, range: NSRange(location: 0, length: ns.length)),
              let amount = Double(ns.substring(with: match.range(at: 1)).replacingOccurrences(of: ",", with: ".")) else {
            return nil
        }
        let unitRaw = ns.substring(with: match.range(at: 2)).uppercased()
        let multiplier: Double
        switch unitRaw {
        case "TIB", "TB": multiplier = 1024.0 * 1024.0 * 1024.0 * 1024.0
        case "GIB", "GB": multiplier = 1024.0 * 1024.0 * 1024.0
        default: multiplier = 1024.0 * 1024.0
        }
        return Int64(amount * multiplier)
    }

    var originName: String? {
        func clean(_ raw: String?) -> String? {
            guard let raw else { return nil }
            let stripped = raw
                .replacingOccurrences(of: "\u{FE0F}", with: "")
                .replacingOccurrences(of: "\u{200D}", with: "")
                .trimmingCharacters(in: CharacterSet(charactersIn: " ·•|-:\t\r\n"))
            guard !stripped.isEmpty else { return nil }
            let ns = stripped as NSString
            if let q = qualityRegex.firstMatch(in: stripped, range: NSRange(location: 0, length: ns.length)),
               q.range.length == ns.length {
                return nil
            }
            return stripped
        }

        let nsDesc = description as NSString
        let descRange = NSRange(location: 0, length: nsDesc.length)
        if let m = sourcePrefixRegex.firstMatch(in: description, range: descRange),
           m.range(at: 1).location != NSNotFound,
           let cleaned = clean(nsDesc.substring(with: m.range(at: 1))) {
            return cleaned
        }
        if let m = trackerGearRegex.firstMatch(in: description, range: descRange),
           m.range(at: 1).location != NSNotFound,
           let cleaned = clean(nsDesc.substring(with: m.range(at: 1))) {
            return cleaned
        }
        if let bullet = label.range(of: "•") {
            if let cleaned = clean(String(label[bullet.upperBound...])) {
                return cleaned
            }
        }
        return nil
    }

    var hasSubtitlesHint: Bool {
        if !subtitles.isEmpty { return true }
        let combined = "\(label) \(description)"
        let ns = combined as NSString
        return subtitleHintRegex.firstMatch(in: combined, range: NSRange(location: 0, length: ns.length)) != nil
    }

    /// Clean release title extracted from `description` without repeated emoji stats (seeds, size, tracker, flags).
    var cleanedReleaseTitle: String {
        let rawLines = description
            .split(whereSeparator: \.isNewline)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }

        var cleanLines: [String] = []
        for line in rawLines {
            let ns = line as NSString
            var stripped = metadataInlineStripRegex.stringByReplacingMatches(
                in: line,
                range: NSRange(location: 0, length: ns.length),
                withTemplate: ""
            )
            let ns2 = stripped as NSString
            stripped = sourceMetaPrefixRegex.stringByReplacingMatches(
                in: stripped,
                range: NSRange(location: 0, length: ns2.length),
                withTemplate: ""
            )
            stripped = stripped.trimmingCharacters(in: CharacterSet(charactersIn: " ·•|-/\t"))
            if !stripped.isEmpty {
                cleanLines.append(stripped)
            }
        }
        // Prefer the most specific line (often the filename line if there are 2 lines like folder + file)
        if cleanLines.count >= 2 {
            return cleanLines.last ?? cleanLines.first ?? ""
        }
        return cleanLines.first ?? ""
    }

    /// Additional non-redundant tags from `label` (excluding provider name and quality already shown as badges).
    var extraLabelTags: String {
        let tokens = label
            .components(separatedBy: CharacterSet(charactersIn: "·•|\n"))
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
        let q = qualityLabel?.lowercased()
        let filtered = tokens.filter { token in
            let lower = token.lowercased()
            if lower == provider.lowercased() { return false }
            if let q, (lower == q || (q == "4k" && lower == "2160p")) { return false }
            if lower == "direct stream" || lower == "torrent" { return false }
            return true
        }
        return filtered.joined(separator: " · ")
    }

    var health: SourceHealth {
        if url != nil { return .direct }
        guard let count = seedCount else { return .unknown }
        if count >= 50 { return .high }
        if count >= 10 { return .medium }
        return .low
    }

    func matchesSavedSource(_ saved: Source?) -> Bool {
        guard let saved else { return false }
        if self == saved { return true }
        if let magnet, let savedMagnet = saved.magnet,
           let hash = magnetInfoHash(magnet),
           let savedHash = magnetInfoHash(savedMagnet),
           hash == savedHash && fileIndex == saved.fileIndex {
            return true
        }
        if let url, let savedUrl = saved.url {
            if url == savedUrl { return true }
            if provider.caseInsensitiveCompare(saved.provider) == .orderedSame &&
                label == saved.label &&
                originName == saved.originName &&
                fileSizeText == saved.fileSizeText {
                return true
            }
        }
        return false
    }
}

private func magnetInfoHash(_ magnet: String) -> String? {
    let ns = magnet as NSString
    guard let match = infoHashExtractRegex.firstMatch(in: magnet, range: NSRange(location: 0, length: ns.length)),
          match.range(at: 1).location != NSNotFound else {
        return nil
    }
    return ns.substring(with: match.range(at: 1)).lowercased()
}

public func filterAndSortSources(
    _ sources: [Source],
    providerFilter: String? = nil,
    qualityFilter: String? = nil,
    ccOnly: Bool = false,
    sortMode: SourceSortMode = .best
) -> [Source] {
    let filtered = sources.filter { source in
        let matchesProvider = providerFilter == nil || source.provider == providerFilter
        let matchesQuality = qualityFilter == nil ||
            (source.qualityLabel?.caseInsensitiveCompare(qualityFilter!) == .orderedSame)
        let matchesCC = !ccOnly || source.hasSubtitlesHint
        return matchesProvider && matchesQuality && matchesCC
    }

    switch sortMode {
    case .best:
        return filtered
    case .seeds:
        return filtered.sorted { lhs, rhs in
            let ls = lhs.seedCount ?? -1
            let rs = rhs.seedCount ?? -1
            if ls != rs { return ls > rs }
            return lhs.isDirect && !rhs.isDirect
        }
    case .size:
        return filtered.sorted { ($0.fileSizeBytes ?? -1) > ($1.fileSizeBytes ?? -1) }
    }
}

private func qualityScore(_ quality: String?) -> Int {
    guard let q = quality?.lowercased() else { return 1080 }
    if q.contains("4k") || q.contains("2160") { return 2160 }
    if q.contains("1440") { return 1440 }
    if q.contains("1080") || q.contains("fhd") { return 1080 }
    if q.contains("720") || q.contains("hd") { return 720 }
    if q.contains("480") || q.contains("sd") { return 480 }
    return 1080
}

public func pickBestSource(_ sources: [Source], preferredQuality: String, p2p: Bool) -> Source? {
    let playable = sources.filter { $0.url != nil || p2p }
    guard !playable.isEmpty else { return nil }
    let targetScore = qualityScore(preferredQuality)
    return playable.min { lhs, rhs in
        let ld = abs(qualityScore(lhs.qualityLabel) - targetScore)
        let rd = abs(qualityScore(rhs.qualityLabel) - targetScore)
        if ld != rd { return ld < rd }
        if lhs.isDirect != rhs.isDirect { return lhs.isDirect }
        return (lhs.seedCount ?? 0) > (rhs.seedCount ?? 0)
    }
}
