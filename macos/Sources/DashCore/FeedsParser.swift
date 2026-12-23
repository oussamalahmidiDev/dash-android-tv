import Foundation

private let m3uAttributesRegex = try! NSRegularExpression(
    pattern: #"([\w-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s,]+))"#,
    options: []
)
private let episodePatternRegex = try! NSRegularExpression(
    pattern: #"^(.+?)[\s._-]+S(\d{1,3})E(\d{1,4})(?!\d)[\s._:-]*(.*)$"#,
    options: [.caseInsensitive]
)
private let dotUnderscoreRegex = try! NSRegularExpression(pattern: #"[._]+"#, options: [])
private let xmlZoneRegex = try! NSRegularExpression(pattern: #"^[+-]\d{4}$"#, options: [])

private let blockedM3uHeaders: Set<String> = ["host", "content-length", "connection", "transfer-encoding"]

private func canonicalM3uHeaderName(_ rawKey: String) -> String? {
    switch rawKey.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
    case "http-referrer", "http-referer", "referrer", "referer": return "Referer"
    case "http-user-agent", "user-agent": return "User-Agent"
    case "http-origin", "origin": return "Origin"
    default: return nil
    }
}

private func sanitizeM3uHeader(_ name: String, _ rawValue: String) -> (String, String)? {
    let cleanName = name.trimmingCharacters(in: .whitespacesAndNewlines)
    let cleanValue = rawValue.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !cleanName.isEmpty, !cleanValue.isEmpty else { return nil }
    guard !blockedM3uHeaders.contains(cleanName.lowercased()) else { return nil }
    guard !cleanName.contains("\r"), !cleanName.contains("\n"),
          !cleanValue.contains("\r"), !cleanValue.contains("\n") else { return nil }
    return (cleanName, cleanValue)
}

public func parseM3U(_ content: String, baseURL: URL) throws -> [FeedEntry] {
    struct Pending {
        var name: String
        var attrs: [String: String]
        var group: String = ""
        var headers: [String: String] = [:]
    }

    var pending: Pending?
    var hasHeader = false
    var orderedKeys: [String] = []
    var entriesById: [String: FeedEntry] = [:]

    let lines = content.split(omittingEmptySubsequences: false, whereSeparator: \.isNewline)
    for rawLine in lines {
        var line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
        if line.hasPrefix("\u{FEFF}") {
            line.removeFirst()
        }
        if line.isEmpty { continue }

        if !hasHeader {
            guard line.hasPrefix("#EXTM3U") else {
                throw FeedError("The playlist is missing its M3U header.")
            }
            hasHeader = true
            continue
        }

        let upper = line.uppercased()
        if upper.hasPrefix("#EXTINF:") {
            var activeQuote: Character?
            var commaIdx: String.Index?
            for idx in line.indices {
                let ch = line[idx]
                if ch == activeQuote {
                    activeQuote = nil
                } else if activeQuote == nil && (ch == "\"" || ch == "'") {
                    activeQuote = ch
                } else if ch == "," && activeQuote == nil {
                    commaIdx = idx
                    break
                }
            }

            let headerPart = commaIdx.map { String(line[..<$0]) } ?? line
            let nsHeader = headerPart as NSString
            var attrs: [String: String] = [:]
            for match in m3uAttributesRegex.matches(in: headerPart, range: NSRange(location: 0, length: nsHeader.length)) {
                let key = nsHeader.substring(with: match.range(at: 1)).lowercased()
                var value = ""
                for groupIdx in 2...4 {
                    let r = match.range(at: groupIdx)
                    if r.location != NSNotFound {
                        let candidate = nsHeader.substring(with: r)
                        if !candidate.isEmpty {
                            value = candidate
                            break
                        }
                    }
                }
                attrs[key] = value
            }

            var name = commaIdx.map { String(line[line.index(after: $0)...]).trimmingCharacters(in: .whitespacesAndNewlines) } ?? ""
            if name.isEmpty {
                name = attrs["tvg-name"] ?? ""
            }
            var attrHeaders: [String: String] = [:]
            for (k, v) in attrs {
                if let canonical = canonicalM3uHeaderName(k),
                   let (hn, hv) = sanitizeM3uHeader(canonical, v) {
                    attrHeaders[hn] = hv
                }
            }
            pending = Pending(name: name, attrs: attrs, headers: attrHeaders)
        } else if upper.hasPrefix("#EXTGRP:") {
            if var current = pending {
                if let colon = line.firstIndex(of: ":") {
                    current.group = String(line[line.index(after: colon)...]).trimmingCharacters(in: .whitespacesAndNewlines)
                    pending = current
                }
            }
        } else if upper.hasPrefix("#EXTVLCOPT:") {
            if var current = pending, let colon = line.firstIndex(of: ":") {
                let opt = String(line[line.index(after: colon)...]).trimmingCharacters(in: .whitespacesAndNewlines)
                if let eq = opt.firstIndex(of: "=") {
                    let rawKey = String(opt[..<eq])
                    let rawVal = String(opt[opt.index(after: eq)...])
                    if let canonical = canonicalM3uHeaderName(rawKey),
                       let (hn, hv) = sanitizeM3uHeader(canonical, rawVal) {
                        current.headers[hn] = hv
                        pending = current
                    }
                }
            }
        } else if line.hasPrefix("#") {
            continue
        } else {
            guard let entry = pending else { continue }
            pending = nil
            guard !entry.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { continue }

            var rawStreamURL = line
            var pipeHeaders: [String: String] = [:]
            if let pipeIdx = line.firstIndex(of: "|"), pipeIdx > line.startIndex {
                rawStreamURL = String(line[..<pipeIdx]).trimmingCharacters(in: .whitespacesAndNewlines)
                let suffix = String(line[line.index(after: pipeIdx)...])
                for pair in suffix.split(separator: "&") {
                    if let eq = pair.firstIndex(of: "=") {
                        let rawKey = String(pair[..<eq])
                        let rawVal = String(pair[pair.index(after: eq)...])
                        let decoded = rawVal.replacingOccurrences(of: "+", with: " ").removingPercentEncoding ?? rawVal
                        if let canonical = canonicalM3uHeaderName(rawKey),
                           let (hn, hv) = sanitizeM3uHeader(canonical, decoded) {
                            pipeHeaders[hn] = hv
                        }
                    }
                }
            }

            guard let url = resolveHTTPURL(rawStreamURL, relativeTo: baseURL) else { continue }

            let rawGroup = (entry.attrs["group-title"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let group = !rawGroup.isEmpty ? rawGroup : (!entry.group.isEmpty ? entry.group : otherChannelGroup)
            let channelId = (entry.attrs["tvg-id"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let lastSegment = url.lastPathComponent
            let id = sha256Digest("\(group)\u{0000}\(entry.name)\u{0000}\(channelId)\u{0000}\(url.host ?? "")\(lastSegment)")

            let logo: String = {
                let rawLogo = (entry.attrs["tvg-logo"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                guard !rawLogo.isEmpty else { return "" }
                return resolveHTTPURL(rawLogo, relativeTo: baseURL)?.absoluteString ?? ""
            }()

            var mergedHeaders = entry.headers
            for (k, v) in pipeHeaders { mergedHeaders[k] = v }

            if entriesById[id] == nil {
                orderedKeys.append(id)
            }
            entriesById[id] = FeedEntry(
                id: id,
                title: entry.name,
                url: url.absoluteString,
                group: group,
                channelId: channelId,
                image: logo,
                mime: guessMime(url: url),
                headers: mergedHeaders
            )
            if orderedKeys.count > 100_000 {
                throw FeedError("The playlist exceeds 100,000 entries.")
            }
        }
    }

    guard !orderedKeys.isEmpty else {
        throw FeedError("The playlist has no playable entries.")
    }
    return orderedKeys.compactMap { entriesById[$0] }
}

public func guessMime(url: URL) -> String? {
    let ext = url.pathExtension.lowercased()
    switch ext {
    case "m3u8": return "application/x-mpegURL"
    case "mpd": return "application/dash+xml"
    case "ts", "mts", "m2ts": return "video/mp2t"
    case "mp4", "m4v": return "video/mp4"
    case "mkv": return "video/x-matroska"
    case "webm": return "video/webm"
    default:
        if let components = URLComponents(url: url, resolvingAgainstBaseURL: false),
           let output = components.queryItems?.first(where: { $0.name.lowercased() == "output" })?.value?.lowercased() {
            switch output {
            case "m3u8", "hls": return "application/x-mpegURL"
            case "ts", "mpegts": return "video/mp2t"
            default: return nil
            }
        }
        return nil
    }
}

public func playlistTitles(source: Playlist, entries: [FeedEntry]) -> [Title] {
    playlistTitles(groups: source.groups, entries: entries) { _ in source.allowHttp }
}

public func playlistTitles(
    groups: [String: Kind],
    entries: [FeedEntry],
    allowHttp: (String) -> Bool = { _ in false }
) -> [Title] {
    struct ShowKey: Hashable {
        let group: String
        let normalized: String
    }

    var episodeGroups: [ShowKey: [(FeedEntry, Episode)]] = [:]
    var showOrder: [ShowKey] = []
    var showNames: [ShowKey: String] = [:]
    var singles: [Title] = []

    for entry in entries {
        let kind = groups[entry.group] ?? .live
        if kind == .hidden { continue }

        var matchedEpisode: (show: String, season: Int, number: Int, label: String)?
        if kind == .series {
            let nsTitle = entry.title as NSString
            let range = NSRange(location: 0, length: nsTitle.length)
            if let match = episodePatternRegex.firstMatch(in: entry.title, range: range),
               let season = Int(nsTitle.substring(with: match.range(at: 2))),
               let number = Int(nsTitle.substring(with: match.range(at: 3))) {
                let show = nsTitle.substring(with: match.range(at: 1))
                let label = nsTitle.substring(with: match.range(at: 4))
                matchedEpisode = (show, season, number, label)
            }
        }

        if let ep = matchedEpisode {
            let nsShow = ep.show as NSString
            let displayName = dotUnderscoreRegex
                .stringByReplacingMatches(in: ep.show, range: NSRange(location: 0, length: nsShow.length), withTemplate: " ")
                .trimmingCharacters(in: .whitespacesAndNewlines)
            let key = ShowKey(group: entry.group, normalized: displayName.lowercased())
            if showNames[key] == nil {
                showNames[key] = displayName
                showOrder.append(key)
            }
            let cleanLabel = ep.label.trimmingCharacters(in: .whitespacesAndNewlines)
            let episode = Episode(
                id: entry.id,
                name: cleanLabel.isEmpty ? "Episode \(ep.number)" : cleanLabel,
                season: ep.season,
                number: ep.number
            )
            episodeGroups[key, default: []].append((entry, episode))
        } else {
            let standalone = kind == .series ? [Episode(id: entry.id, name: entry.title)] : []
            singles.append(Title(
                id: "iptv:\(entry.id)",
                kind: kind,
                name: entry.title,
                poster: entry.image,
                provider: "IPTV",
                group: entry.group,
                episodes: standalone,
                allowHttp: allowHttp(entry.id),
                iptv: true
            ))
        }
    }

    let groupedShows: [Title] = showOrder.compactMap { key in
        guard let items = episodeGroups[key], let name = showNames[key] else { return nil }
        let poster = items.first(where: { !$0.0.image.isEmpty })?.0.image ?? ""
        let sortedEpisodes = items.map(\.1).sorted { lhs, rhs in
            let ls = lhs.season ?? Int.max
            let rs = rhs.season ?? Int.max
            if ls != rs { return ls < rs }
            return (lhs.number ?? Int.max) < (rhs.number ?? Int.max)
        }
        let allowAnyHttp = items.contains { allowHttp($0.0.id) }
        return Title(
            id: "iptv-show:\(sha256Digest("\(key.group)/\(key.normalized)"))",
            kind: .series,
            name: name,
            poster: poster,
            provider: "IPTV",
            group: key.group,
            episodes: sortedEpisodes,
            allowHttp: allowAnyHttp,
            iptv: true
        )
    }

    return singles + groupedShows
}

public func parseXmltvTimestamp(_ value: String?) -> Int64? {
    guard let raw = value?.trimmingCharacters(in: .whitespacesAndNewlines), !raw.isEmpty else { return nil }
    let parts = raw.split(separator: " ", maxSplits: 1, omittingEmptySubsequences: true)
    guard let clockSub = parts.first else { return nil }
    let clock = String(clockSub)
    guard clock.count == 12 || clock.count == 14 else { return nil }

    let zoneStr = parts.count > 1 ? String(parts[1]).trimmingCharacters(in: .whitespacesAndNewlines) : nil
    var offsetSeconds = 0
    if let zone = zoneStr, !zone.isEmpty {
        if zone == "Z" || zone == "UTC" || zone == "GMT" {
            offsetSeconds = 0
        } else {
            let nsZone = zone as NSString
            guard xmlZoneRegex.firstMatch(in: zone, range: NSRange(location: 0, length: nsZone.length)) != nil else {
                return nil
            }
            let sign = zone.hasPrefix("-") ? -1 : 1
            let hoursStr = String(zone.dropFirst(1).prefix(2))
            let minsStr = String(zone.dropFirst(3).prefix(2))
            guard let hours = Int(hoursStr), let mins = Int(minsStr) else { return nil }
            offsetSeconds = sign * (hours * 3600 + mins * 60)
        }
    }

    let padded = clock.count == 12 ? clock + "00" : clock
    let chars = Array(padded)
    guard let year = Int(String(chars[0...3])),
          let month = Int(String(chars[4...5])),
          let day = Int(String(chars[6...7])),
          let hour = Int(String(chars[8...9])),
          let minute = Int(String(chars[10...11])),
          let second = Int(String(chars[12...13])) else {
        return nil
    }

    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone(secondsFromGMT: offsetSeconds) ?? TimeZone(secondsFromGMT: 0)!
    var comps = DateComponents()
    comps.year = year
    comps.month = month
    comps.day = day
    comps.hour = hour
    comps.minute = minute
    comps.second = second
    guard let date = calendar.date(from: comps) else { return nil }
    return Int64(date.timeIntervalSince1970 * 1000.0)
}

private final class XMLTVParserDelegate: NSObject, XMLParserDelegate {
    let channels: Set<String>
    let lowerBound: Int64
    let upperBound: Int64

    var hasRoot = false
    var invalidRoot = false
    var exceededLimit = false
    var depth = 0
    var activeProgrammeDepth = -1
    var currentChannel = ""
    var currentStart: Int64 = 0
    var currentEnd: Int64 = 0
    var currentTitle = ""
    var capturingTitle = false
    var programs: [Program] = []

    init(channels: Set<String>, lowerBound: Int64, upperBound: Int64) {
        self.channels = channels
        self.lowerBound = lowerBound
        self.upperBound = upperBound
    }

    func parser(
        _ parser: XMLParser,
        didStartElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?,
        attributes attributeDict: [String: String] = [:]
    ) {
        depth += 1
        if depth == 1 {
            if elementName == "tv" {
                hasRoot = true
            } else {
                invalidRoot = true
                parser.abortParsing()
                return
            }
        }
        if depth == 2 && elementName == "programme" {
            let channelId = attributeDict["channel"] ?? ""
            if channels.contains(channelId),
               let from = parseXmltvTimestamp(attributeDict["start"]),
               let to = parseXmltvTimestamp(attributeDict["stop"]),
               from < to, to > lowerBound, from < upperBound {
                activeProgrammeDepth = depth
                currentChannel = channelId
                currentStart = from
                currentEnd = to
                currentTitle = ""
                capturingTitle = false
            }
        } else if activeProgrammeDepth > 0 && depth == activeProgrammeDepth + 1 && elementName == "title" && currentTitle.isEmpty {
            capturingTitle = true
        }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        if capturingTitle && currentTitle.count < 400 {
            currentTitle.append(string)
        }
    }

    func parser(
        _ parser: XMLParser,
        didEndElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?
    ) {
        if capturingTitle && elementName == "title" {
            capturingTitle = false
        }
        if depth == activeProgrammeDepth && elementName == "programme" {
            let trimmed = String(currentTitle.trimmingCharacters(in: .whitespacesAndNewlines).prefix(400))
            if !trimmed.isEmpty {
                programs.append(Program(channel: currentChannel, start: currentStart, end: currentEnd, title: trimmed))
                if programs.count > 180_000 {
                    exceededLimit = true
                    parser.abortParsing()
                }
            }
            activeProgrammeDepth = -1
        }
        depth -= 1
    }
}

public func parseXMLTV(data: Data, channels: Set<String>, nowMs: Int64 = currentTimeMillis()) throws -> [Program] {
    let delegate = XMLTVParserDelegate(
        channels: channels,
        lowerBound: nowMs - 12 * 3_600_000,
        upperBound: nowMs + 7 * 86_400_000
    )
    let parser = XMLParser(data: data)
    parser.shouldResolveExternalEntities = false
    parser.delegate = delegate
    parser.parse()

    if delegate.exceededLimit {
        throw FeedError("The guide exceeds the programme limit.")
    }
    if delegate.invalidRoot || !delegate.hasRoot {
        throw FeedError("The guide is not an XMLTV document.")
    }

    var seen = Set<Program>()
    let unique = delegate.programs.filter { seen.insert($0).inserted }
    return unique.sorted { $0.start < $1.start }
}
