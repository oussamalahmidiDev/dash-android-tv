import Foundation

public struct SubtitleCue: Equatable, Hashable, Sendable {
    public let startMs: Int64
    public let endMs: Int64
    public let text: String

    public init(startMs: Int64, endMs: Int64, text: String) {
        self.startMs = startMs
        self.endMs = endMs
        self.text = text
    }
}

private let timestampRegex = try! NSRegularExpression(
    pattern: #"(?:(\d{1,3}):)?(\d{2}):(\d{2})[,.](\d{2,3})\s*-->\s*(?:(\d{1,3}):)?(\d{2}):(\d{2})[,.](\d{2,3})"#,
    options: []
)
private let htmlTagRegex = try! NSRegularExpression(pattern: #"<[^>]*>"#, options: [])

private func parseTimestamp(hours: String?, minutes: String, seconds: String, millis: String) -> Int64 {
    let h = Int64(hours ?? "") ?? 0
    let m = Int64(minutes) ?? 0
    let s = Int64(seconds) ?? 0
    let rawMs = Int64(millis) ?? 0
    let ms = millis.count == 2 ? rawMs * 10 : rawMs
    return h * 3_600_000 + m * 60_000 + s * 1_000 + ms
}

public func parseSubtitles(_ content: String) -> [SubtitleCue] {
    var clean = content
    if clean.hasPrefix("\u{FEFF}") { clean.removeFirst() }
    clean = clean.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
    let lines = clean.split(separator: "\n", omittingEmptySubsequences: false).map(String.init)
    var cues: [SubtitleCue] = []
    var i = 0
    while i < lines.count {
        let line = lines[i].trimmingCharacters(in: .whitespaces)
        let nsLine = line as NSString
        if let match = timestampRegex.firstMatch(in: line, range: NSRange(location: 0, length: nsLine.length)) {
            func group(_ idx: Int) -> String? {
                let r = match.range(at: idx)
                guard r.location != NSNotFound else { return nil }
                let str = nsLine.substring(with: r)
                return str.isEmpty ? nil : str
            }
            let startMs = parseTimestamp(
                hours: group(1),
                minutes: group(2) ?? "0",
                seconds: group(3) ?? "0",
                millis: group(4) ?? "0"
            )
            let endMs = parseTimestamp(
                hours: group(5),
                minutes: group(6) ?? "0",
                seconds: group(7) ?? "0",
                millis: group(8) ?? "0"
            )
            i += 1
            var textLines: [String] = []
            while i < lines.count {
                let rawText = lines[i]
                if rawText.trimmingCharacters(in: .whitespaces).isEmpty { break }
                let nsText = rawText as NSString
                if timestampRegex.firstMatch(in: rawText, range: NSRange(location: 0, length: nsText.length)) != nil {
                    break
                }
                var stripped = htmlTagRegex.stringByReplacingMatches(
                    in: rawText,
                    range: NSRange(location: 0, length: nsText.length),
                    withTemplate: ""
                )
                stripped = stripped
                    .replacingOccurrences(of: "&nbsp;", with: " ")
                    .replacingOccurrences(of: "&quot;", with: "\"")
                    .replacingOccurrences(of: "&apos;", with: "'")
                    .replacingOccurrences(of: "&lt;", with: "<")
                    .replacingOccurrences(of: "&gt;", with: ">")
                    .replacingOccurrences(of: "&amp;", with: "&")
                    .trimmingCharacters(in: .whitespaces)
                if !stripped.isEmpty {
                    textLines.append(stripped)
                }
                i += 1
            }
            if !textLines.isEmpty && endMs > startMs {
                cues.append(SubtitleCue(startMs: startMs, endMs: endMs, text: textLines.joined(separator: "\n")))
            }
        } else {
            i += 1
        }
    }
    return cues.sorted { $0.startMs < $1.startMs }
}

public func activeSubtitleText(cues: [SubtitleCue], targetMs: Int64) -> String? {
    guard !cues.isEmpty else { return nil }
    var active: [String] = []
    for cue in cues {
        if cue.startMs > targetMs { break }
        if targetMs <= cue.endMs && !active.contains(cue.text) {
            active.append(cue.text)
        }
    }
    return active.isEmpty ? nil : active.joined(separator: "\n")
}

public func normalizeLanguage(_ code: String) -> String {
    let clean = code.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    if clean == "en" || clean == "eng" || clean.hasPrefix("en-") || clean.hasPrefix("en_") || clean == "english" { return "English" }
    if clean == "fr" || clean == "fre" || clean == "fra" || clean.hasPrefix("fr-") || clean.hasPrefix("fr_") || clean == "french" || clean == "français" || clean == "francais" { return "Français" }
    if clean == "ar" || clean == "ara" || clean.hasPrefix("ar-") || clean.hasPrefix("ar_") || clean == "arabic" || clean == "العربية" { return "العربية" }
    if clean == "es" || clean == "spa" || clean.hasPrefix("es-") || clean.hasPrefix("es_") || clean == "spanish" || clean == "español" || clean == "espanol" { return "Español" }
    if clean == "de" || clean == "ger" || clean == "deu" || clean.hasPrefix("de-") || clean.hasPrefix("de_") || clean == "german" || clean == "deutsch" { return "Deutsch" }
    if clean == "it" || clean == "ita" || clean.hasPrefix("it-") || clean.hasPrefix("it_") || clean == "italian" || clean == "italiano" { return "Italiano" }
    if clean == "pt" || clean == "por" || clean.hasPrefix("pt-") || clean.hasPrefix("pt_") || clean == "portuguese" || clean == "português" || clean == "portugues" { return "Português" }
    if clean == "ru" || clean == "rus" || clean.hasPrefix("ru-") || clean.hasPrefix("ru_") || clean == "russian" || clean == "русский" { return "Русский" }
    if let localized = Locale.current.localizedString(forLanguageCode: clean), !localized.isEmpty {
        return localized.prefix(1).uppercased() + localized.dropFirst()
    }
    return code.prefix(1).uppercased() + code.dropFirst()
}

public func languagesMatch(_ candidate: String, _ preferred: String) -> Bool {
    let cand = candidate.trimmingCharacters(in: .whitespacesAndNewlines)
    let pref = preferred.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !cand.isEmpty, !pref.isEmpty, pref.caseInsensitiveCompare("Off") != .orderedSame else { return false }
    let normCand = normalizeLanguage(cand)
    let normPref = normalizeLanguage(pref)
    if normCand.caseInsensitiveCompare(normPref) == .orderedSame { return true }
    if cand.caseInsensitiveCompare(pref) == .orderedSame { return true }
    let token = cand.split(whereSeparator: { " ([-".contains($0) }).first.map(String.init) ?? ""
    if !token.isEmpty && normalizeLanguage(token).caseInsensitiveCompare(normPref) == .orderedSame { return true }
    return cand.localizedCaseInsensitiveContains(pref) || cand.localizedCaseInsensitiveContains(normPref)
}

public func findMatchingExternalSubtitle(_ subtitles: [Subtitle], preferredLanguage: String) -> Subtitle? {
    guard !preferredLanguage.isEmpty, preferredLanguage.caseInsensitiveCompare("Off") != .orderedSame else { return nil }
    return subtitles.first { languagesMatch($0.language, preferredLanguage) }
}

// MARK: - Title Normalization & Subtitle Lookup IDs

private let iptvPrefixRegex = try! NSRegularExpression(
    pattern: #"^(?:\|[A-Za-z0-9]{2,5}\|\s*|\[[A-Za-z0-9]{2,5}\]\s*|(?:[A-Z]{2,4}|VOD|MULTI|FR|EN|AR|ES|DE|US|UK)\s*[-:|/]\s*)+"#,
    options: []
)
private let bracketedMetaRegex = try! NSRegularExpression(pattern: #"[\[(][^\]()]*[\])]"#, options: [])
private let releaseTagRegex = try! NSRegularExpression(
    pattern: #"\b(?:2160p|1080p|720p|480p|4k|uhd|fhd|hd|sd|hdr10?\+?|dolby\s*vision|dv|web[-.\s]?dl|webrip|bluray|blu[-.\s]?ray|bdrip|dvdrip|hdtv|remux|x264|x265|h\.?264|h\.?265|hevc|av1|aac|ac3|eac3|dts|atmos|multi|truefrench|vostfr|french|vf|vff|vfq|vo|subfrench|dubbed|subbed|extended|unrated|directors?\.?\s*cut|proper|repack)\b.*$"#,
    options: [.caseInsensitive]
)
private let trailingYearRegex = try! NSRegularExpression(pattern: #"(?<=.{2})\s+(?:19|20)\d{2}\s*$"#, options: [])
private let trailingSepRegex = try! NSRegularExpression(pattern: #"\s+[-:|/]\s*$"#, options: [])
private let multiSpaceRegex = try! NSRegularExpression(pattern: #"\s+"#, options: [])
private let nonAlnumRegex = try! NSRegularExpression(pattern: #"[^a-z0-9]+"#, options: [])

private func replaceRegex(_ regex: NSRegularExpression, in text: String, with template: String) -> String {
    let ns = text as NSString
    return regex.stringByReplacingMatches(in: text, range: NSRange(location: 0, length: ns.length), withTemplate: template)
}

public func cleanTitleForSubtitleLookup(_ rawName: String) -> String {
    var cleaned = rawName.trimmingCharacters(in: .whitespacesAndNewlines)
    cleaned = replaceRegex(iptvPrefixRegex, in: cleaned, with: "")
    cleaned = replaceRegex(bracketedMetaRegex, in: cleaned, with: " ")
    cleaned = cleaned.replacingOccurrences(of: ".", with: " ").replacingOccurrences(of: "_", with: " ")
    cleaned = replaceRegex(releaseTagRegex, in: cleaned, with: " ")
    cleaned = replaceRegex(trailingYearRegex, in: cleaned, with: "")
    cleaned = replaceRegex(trailingSepRegex, in: cleaned, with: "")
    return replaceRegex(multiSpaceRegex, in: cleaned, with: " ").trimmingCharacters(in: .whitespacesAndNewlines)
}

public func normalizeTitleForLooseMatch(_ name: String) -> String {
    let cleaned = cleanTitleForSubtitleLookup(name)
    let folded = cleaned.folding(options: [.diacriticInsensitive, .caseInsensitive], locale: Locale(identifier: "en_US_POSIX"))
        .replacingOccurrences(of: "&", with: " and ")
    return replaceRegex(nonAlnumRegex, in: folded, with: " ").trimmingCharacters(in: .whitespacesAndNewlines)
}

public func scoreTitleLooseMatch(_ queryName: String, _ candidateName: String) -> Int {
    let q = normalizeTitleForLooseMatch(queryName)
    let c = normalizeTitleForLooseMatch(candidateName)
    guard !q.isEmpty, !c.isEmpty else { return 0 }
    if q == c { return 100 }
    if c.hasPrefix("\(q) ") || q.hasPrefix("\(c) ") { return 85 }
    if (q.count >= 3 && c.contains(q)) || (c.count >= 3 && q.contains(c)) { return 75 }
    let qTokens = Set(q.split(separator: " ").map(String.init))
    let cTokens = Set(c.split(separator: " ").map(String.init))
    guard !qTokens.isEmpty, !cTokens.isEmpty else { return 0 }
    let overlap = qTokens.intersection(cTokens).count
    let minSize = min(qTokens.count, cTokens.count)
    let maxSize = max(qTokens.count, cTokens.count)
    if overlap == minSize && minSize >= 2 { return 70 }
    let ratio = Double(overlap) / Double(maxSize)
    return ratio >= 0.60 ? (50 + Int(ratio * 20.0)) : 0
}

public func buildSubtitleCandidateIds(title: Title, episode: Episode?, resolvedImdbId: String? = nil) -> [String] {
    var ids: [String] = []
    func appendUnique(_ value: String) {
        if !value.isEmpty && !ids.contains(value) { ids.append(value) }
    }
    appendUnique(episode?.id ?? title.id)
    if let ep = episode, title.id.hasPrefix("tt"), let season = ep.season, let number = ep.number {
        appendUnique("\(title.id):\(season):\(number)")
    }
    if let imdb = resolvedImdbId, !imdb.isEmpty {
        if title.kind == .series, let ep = episode, let season = ep.season, let number = ep.number {
            appendUnique("\(imdb):\(season):\(number)")
        } else if title.kind == .movie {
            appendUnique(imdb)
        }
    }
    return ids
}

// MARK: - Formatting Helpers

public func formatPlaybackTime(millis: Int64) -> String {
    let total = max(0, millis) / 1_000
    let hours = total / 3600
    let minutes = (total / 60) % 60
    let seconds = total % 60
    if hours > 0 {
        return String(format: "%d:%02d:%02d", hours, minutes, seconds)
    }
    return String(format: "%d:%02d", minutes, seconds)
}

public func formatSubtitleDelay(delayMs: Int64) -> String {
    if delayMs > 0 {
        return String(format: "+%.1fs", Double(delayMs) / 1000.0)
    }
    if delayMs < 0 {
        return String(format: "-%.1fs", Double(-delayMs) / 1000.0)
    }
    return "0.0s"
}

public func formatSeekDelta(deltaMs: Int64) -> String {
    let sign = deltaMs >= 0 ? "+" : "-"
    let totalSec = abs(deltaMs) / 1_000
    let mins = totalSec / 60
    let secs = totalSec % 60
    if mins > 0 && secs > 0 { return "\(sign)\(mins)m \(secs)s" }
    if mins > 0 { return "\(sign)\(mins)m" }
    return "\(sign)\(secs)s"
}

public func playbackTitle(request: PlayRequest) -> String {
    guard let ep = request.episode else { return request.title.name }
    return episodeDisplayLine(ep)
}

public func playbackYear(request: PlayRequest) -> String? {
    guard let ep = request.episode else {
        let trimmed = request.title.year.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }
    let seasonYear: String? = ep.season.flatMap { seasonNum in
        guard seasonNum > 0 else { return nil }
        return request.title.episodes
            .filter { $0.season == seasonNum && !$0.year.isEmpty }
            .sorted { ($0.number ?? Int.max) < ($1.number ?? Int.max) }
            .first?.year
    }
    let epYear = !ep.year.isEmpty
        ? ep.year
        : request.title.episodes.first(where: { $0.id == ep.id && !$0.year.isEmpty })?.year
    let resolved = (ep.season == nil || ep.season == 0) ? (epYear ?? seasonYear) : (seasonYear ?? epYear)
    if let resolved, !resolved.isEmpty { return resolved }
    let titleYear = request.title.year.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !titleYear.isEmpty, !titleYear.contains("-"), !titleYear.contains("–"), !titleYear.contains("—") else {
        return nil
    }
    return titleYear
}
