import Foundation

private let infoHashRegex = try! NSRegularExpression(pattern: #"^[0-9a-fA-F]{40}$"#, options: [])
private let yearRegex = try! NSRegularExpression(pattern: #"\b(?:18|19|20|21)\d{2}\b"#, options: [])
private let hlsBadgeRegex = try! NSRegularExpression(pattern: #"(?:^|[\s•|(\[/\-])(HLS|M3U8)(?:$|[\s•)\]/,\-])"#, options: [.caseInsensitive])
private let progressiveBadgeRegex = try! NSRegularExpression(pattern: #"(?:^|[\s•|(\[/\-])(MP4|MKV|WEBM|AVI)(?:$|[\s•)\]/,\-])"#, options: [.caseInsensitive])

public func extractYear(_ raw: String) -> String {
    let ns = raw as NSString
    guard let match = yearRegex.firstMatch(in: raw, range: NSRange(location: 0, length: ns.length)) else { return "" }
    return ns.substring(with: match.range)
}

public func inferStreamMime(url: URL?, description: String) -> String? {
    if let url, let mime = guessMime(url: url) { return mime }
    let nsDesc = description as NSString
    let fullRange = NSRange(location: 0, length: nsDesc.length)
    let hasHLS = hlsBadgeRegex.firstMatch(in: description, range: fullRange) != nil
    let hasProgressive = progressiveBadgeRegex.firstMatch(in: description, range: fullRange) != nil
    if hasHLS && !hasProgressive {
        return "application/x-mpegURL"
    }
    return nil
}

public final class StremioClient: @unchecked Sendable {
    private let network: NetworkClient

    public init(network: NetworkClient = .shared) {
        self.network = network
    }

    private func fetchJSON(url: URL, allowHttp: Bool) async throws -> (URL, [String: Any]) {
        let (finalURL, data) = try await network.fetchData(url: url, allowHttp: allowHttp, maxBytes: 16 * 1024 * 1024)
        guard let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw FeedError("The add-on returned invalid data.")
        }
        return (finalURL, object)
    }

    public func install(input: String, allowHttp: Bool) async throws -> Addon {
        var normalized = input.trimmingCharacters(in: .whitespacesAndNewlines)
        if normalized.lowercased().hasPrefix("stremio://") {
            normalized = "https://" + normalized.dropFirst("stremio://".count)
        }
        let url = try validatedHTTPURL(normalized, allowHttp: allowHttp)
        let (resolved, root) = try await fetchJSON(url: url, allowHttp: allowHttp)

        let id = stringValue(root["id"])
        let name = stringValue(root["name"])
        guard resolved.lastPathComponent == "manifest.json", !id.isEmpty, !name.isEmpty else {
            throw FeedError("Enter the add-on’s manifest.json URL.")
        }

        let resources: [AddonResource] = arrayValue(root["resources"]).compactMap { item in
            if let dict = item as? [String: Any] {
                let resName = stringValue(dict["name"])
                guard !resName.isEmpty else { return nil }
                return AddonResource(
                    name: resName,
                    types: stringArray(dict["types"]),
                    prefixes: stringArray(dict["idPrefixes"])
                )
            } else if let str = item as? String, !str.isEmpty {
                return AddonResource(name: str)
            }
            return nil
        }

        let catalogs: [Catalog] = arrayValue(root["catalogs"]).compactMap { raw in
            guard let dict = raw as? [String: Any] else { return nil }
            let catId = stringValue(dict["id"])
            let type = stringValue(dict["type"])
            guard !catId.isEmpty, Kind.fromStremioType(type) != nil else { return nil }
            let extras = arrayValue(dict["extra"]).compactMap { $0 as? [String: Any] }
            let supported = extras.map { stringValue($0["name"]) } + stringArray(dict["extraSupported"])
            let required = extras.filter { boolValue($0["isRequired"]) }.map { stringValue($0["name"]) } + stringArray(dict["extraRequired"])
            let catName = stringValue(dict["name"])
            return Catalog(
                id: catId,
                type: type,
                name: catName.isEmpty ? name : catName,
                search: supported.contains("search"),
                skip: supported.contains("skip"),
                required: required
            )
        }

        return Addon(
            url: resolved.absoluteString,
            name: name,
            allowHttp: allowHttp,
            types: stringArray(root["types"]),
            prefixes: stringArray(root["idPrefixes"]),
            resources: resources,
            catalogs: catalogs,
            enabled: true
        )
    }

    public func endpoint(
        addon: Addon,
        resource: String,
        type: String,
        id: String,
        extra: (String, String)? = nil
    ) throws -> URL {
        let base = try validatedHTTPURL(addon.url, allowHttp: addon.allowHttp)
        var url = base.deletingLastPathComponent()
        url.appendPathComponent(resource)
        url.appendPathComponent(type)
        if let extra {
            url.appendPathComponent(id)
            url.appendPathComponent("\(extra.0)=\(extra.1).json")
        } else {
            url.appendPathComponent("\(id).json")
        }
        return url
    }

    public func catalog(addon: Addon, spec: Catalog, offset: Int = 0, query: String? = nil) async throws -> Shelf {
        let extra: (String, String)? = {
            if let query { return ("search", query) }
            if offset > 0 { return ("skip", String(offset)) }
            return nil
        }()
        let url = try endpoint(addon: addon, resource: "catalog", type: spec.type, id: spec.id, extra: extra)
        let (base, response) = try await fetchJSON(url: url, allowHttp: addon.allowHttp)
        guard let kind = Kind.fromStremioType(spec.type) else {
            throw FeedError("Unsupported catalog type.")
        }
        guard let rawMetas = response["metas"] as? [Any] else {
            throw FeedError("The add-on returned an invalid catalog.")
        }

        var seen = Set<String>()
        var titles: [Title] = []
        for item in rawMetas {
            if let dict = item as? [String: Any],
               let title = parseTitle(dict, kind: kind, addon: addon, base: base),
               seen.insert(title.key).inserted {
                titles.append(title)
            }
        }
        let nextOffset: Int? = (spec.skip && query == nil && !rawMetas.isEmpty) ? (offset + rawMetas.count) : nil
        return Shelf(id: "\(addon.key)/\(spec.type)/\(spec.id)", name: spec.name, kind: kind, titles: titles, nextOffset: nextOffset)
    }

    public func metadata(addon: Addon, title: Title) async throws -> Title? {
        let url = try endpoint(addon: addon, resource: "meta", type: title.kind.stremioType, id: title.id)
        let (base, response) = try await fetchJSON(url: url, allowHttp: addon.allowHttp)
        guard let meta = response["meta"] as? [String: Any] else { return nil }
        return parseTitle(meta, kind: title.kind, addon: addon, base: base)
    }

    public func streams(addon: Addon, type: String, id: String) async throws -> [Source] {
        let url = try endpoint(addon: addon, resource: "stream", type: type, id: id)
        let (base, response) = try await fetchJSON(url: url, allowHttp: addon.allowHttp)
        let rawStreams = arrayValue(response["streams"])

        var seen = Set<String>()
        var sources: [Source] = []
        let blockedHeaders: Set<String> = ["host", "content-length", "connection", "transfer-encoding"]

        for element in rawStreams {
            guard let item = element as? [String: Any] else { continue }
            let rawUrl = stringValue(item["url"])
            let directUrl = rawUrl.isEmpty ? nil : parseHTTPURL(rawUrl)

            let rawHash = stringValue(item["infoHash"])
            let hashMatch: String? = {
                let ns = rawHash as NSString
                guard infoHashRegex.firstMatch(in: rawHash, range: NSRange(location: 0, length: ns.length)) != nil else { return nil }
                return rawHash
            }()

            let hashMagnet: String? = hashMatch.map { value in
                let existingTrackers = stringArray(item["sources"])
                    .filter { $0.hasPrefix("tracker:") }
                    .map { String($0.dropFirst("tracker:".count)) }
                var seenTrackers = Set<String>()
                let trackers = (existingTrackers + defaultTrackers).filter { seenTrackers.insert($0).inserted }
                var str = "magnet:?xt=urn:btih:\(value)"
                for tracker in trackers {
                    let encoded = tracker.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? tracker
                    str += "&tr=\(encoded)"
                }
                return str
            }

            let rawMagnet: String? = rawUrl.lowercased().hasPrefix("magnet:?") ? rawUrl : nil
            let magnet: String? = {
                if let raw = rawMagnet {
                    if !raw.contains("&tr=") {
                        var str = raw
                        for tracker in defaultTrackers {
                            let encoded = tracker.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? tracker
                            str += "&tr=\(encoded)"
                        }
                        return str
                    }
                    return raw
                }
                return hashMagnet
            }()

            guard directUrl != nil || magnet != nil else { continue }

            let subtitles: [Subtitle] = arrayValue(item["subtitles"]).compactMap { raw in
                guard let sub = raw as? [String: Any] else { return nil }
                let rawSubUrl = stringValue(sub["url"])
                guard !rawSubUrl.isEmpty,
                      let resolvedSub = resolveHTTPURL(rawSubUrl, relativeTo: base),
                      resolvedSub.scheme?.lowercased() == "https" || addon.allowHttp else {
                    return nil
                }
                return Subtitle(url: resolvedSub.absoluteString, language: stringValue(sub["lang"]))
            }

            var headers: [String: String] = [:]
            if let hints = item["behaviorHints"] as? [String: Any] {
                let proxyHeaders = hints["proxyHeaders"] as? [String: Any]
                let reqHeaders = (proxyHeaders?["request"] as? [String: Any]) ?? (hints["headers"] as? [String: Any])
                if let reqHeaders {
                    for (name, rawVal) in reqHeaders {
                        let cleanName = name.trimmingCharacters(in: .whitespacesAndNewlines)
                        let val = stringValue(rawVal)
                        if !cleanName.isEmpty,
                           !blockedHeaders.contains(cleanName.lowercased()),
                           !cleanName.contains("\r"), !cleanName.contains("\n"),
                           !val.contains("\r"), !val.contains("\n") {
                            headers[cleanName] = val
                        }
                    }
                }
            }

            let labelLines = stringValue(item["name"])
                .split(whereSeparator: \.isNewline)
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { !$0.isEmpty }
            let joinedLabel = labelLines.joined(separator: " · ")
            let descriptionRaw = stringValue(item["description"])
            let description = descriptionRaw.isEmpty ? stringValue(item["title"]) : descriptionRaw
            let fileIdx = intValue(item["fileIdx"])
            let seeds = intValue(item["seeders"]) ?? intValue(item["seeds"])

            let dedupKey = "\(directUrl?.absoluteString ?? "")|\(magnet ?? "")|\(fileIdx.map(String.init) ?? "")"
            guard seen.insert(dedupKey).inserted else { continue }

            sources.append(Source(
                provider: addon.name,
                label: joinedLabel.isEmpty ? (directUrl != nil ? "Direct stream" : "Torrent") : joinedLabel,
                url: directUrl?.absoluteString,
                magnet: magnet,
                fileIndex: fileIdx,
                mime: inferStreamMime(url: directUrl, description: description),
                subtitles: subtitles,
                allowHttp: addon.allowHttp,
                headers: headers,
                description: description,
                seeds: seeds
            ))
        }
        return sources
    }

    public func subtitles(addon: Addon, type: String, id: String) async throws -> [Subtitle] {
        let url = try endpoint(addon: addon, resource: "subtitles", type: type, id: id)
        let (base, response) = try await fetchJSON(url: url, allowHttp: addon.allowHttp)
        return arrayValue(response["subtitles"]).compactMap { element in
            guard let item = element as? [String: Any] else { return nil }
            let rawUrl = stringValue(item["url"])
            guard !rawUrl.isEmpty,
                  let resolved = resolveHTTPURL(rawUrl, relativeTo: base),
                  resolved.scheme?.lowercased() == "https" || addon.allowHttp else {
                return nil
            }
            let lang = stringValue(item["lang"])
            let effectiveLang = lang.isEmpty ? "und" : lang
            let fileName = stringValue(item["subtitleFileName"])
            let releaseName = stringValue(item["movieReleaseName"])
            let releaseGroup = stringValue(item["releaseGroup"])
            let label: String = {
                if !fileName.isEmpty { return fileName }
                if !releaseName.isEmpty { return releaseName }
                if !releaseGroup.isEmpty { return "[\(releaseGroup)]" }
                return "\(effectiveLang) subtitle"
            }()
            return Subtitle(url: resolved.absoluteString, language: effectiveLang, label: label, source: addon.name)
        }
    }

    private func parseTitle(_ dict: [String: Any], kind: Kind, addon: Addon, base: URL) -> Title? {
        let id = stringValue(dict["id"])
        guard !id.isEmpty else { return nil }

        func image(_ field: String) -> String {
            let raw = stringValue(dict[field])
            guard !raw.isEmpty else { return "" }
            return resolveHTTPURL(raw, relativeTo: base)?.absoluteString ?? ""
        }

        let episodes: [Episode] = arrayValue(dict["videos"]).compactMap { raw in
            guard let item = raw as? [String: Any] else { return nil }
            let epId = stringValue(item["id"])
            guard !epId.isEmpty else { return nil }
            let number = intValue(item["episode"]) ?? intValue(item["number"])
            let season = intValue(item["season"])
            let candidates = [
                stringValue(item["title"]),
                stringValue(item["name"]),
                stringValue(item["episodeName"])
            ].map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
            let preferredName = candidates.first(where: { !isGenericEpisodeName($0, number: number) }) ?? candidates.first
            let displayName = preferredName ?? (number.map { "Episode \($0)" } ?? "Episode")
            let thumbRaw = stringValue(item["thumbnail"])
            let thumb = thumbRaw.isEmpty ? "" : (resolveHTTPURL(thumbRaw, relativeTo: base)?.absoluteString ?? "")
            let released = stringValue(item["released"])
            let firstAired = stringValue(item["firstAired"])
            let yearRaw = stringValue(item["year"])
            let yearSource = !released.isEmpty ? released : (!firstAired.isEmpty ? firstAired : yearRaw)
            let overviewRaw = stringValue(item["overview"])
            let overview = !overviewRaw.isEmpty ? overviewRaw : stringValue(item["description"])
            return Episode(id: epId, name: displayName, season: season, number: number, thumbnail: thumb, year: extractYear(yearSource), overview: overview)
        }

        var genreList: [String] = []
        genreList.append(contentsOf: stringArray(dict["genres"]))
        genreList.append(contentsOf: stringArray(dict["genre"]))
        if let genreStr = dict["genre"] as? String {
            genreList.append(contentsOf: genreStr.split(separator: ",").map(String.init))
        }
        var seenGenres = Set<String>()
        let parsedGenres = genreList
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty && seenGenres.insert($0).inserted }

        let name = stringValue(dict["name"])
        let releaseInfo = stringValue(dict["releaseInfo"])
        let year = !releaseInfo.isEmpty ? releaseInfo : stringValue(dict["year"])
        let cast = Array(stringArray(dict["cast"]).filter { !$0.isEmpty }.prefix(5))

        return Title(
            id: id,
            kind: kind,
            name: name.isEmpty ? id : name,
            poster: image("poster"),
            backdrop: image("background"),
            description: stringValue(dict["description"]),
            year: year,
            provider: addon.name,
            episodes: episodes,
            allowHttp: addon.allowHttp,
            iptv: false,
            genre: parsedGenres.first ?? "",
            logo: image("logo"),
            runtime: stringValue(dict["runtime"]),
            cast: cast,
            genres: parsedGenres
        )
    }
}

// MARK: - Dynamic JSON Extraction Helpers

private func stringValue(_ value: Any?) -> String {
    switch value {
    case let s as String: return s
    case let n as NSNumber:
        if CFGetTypeID(n) == CFBooleanGetTypeID() { return n.boolValue ? "true" : "false" }
        return n.stringValue
    default: return ""
    }
}

private func intValue(_ value: Any?) -> Int? {
    switch value {
    case let i as Int: return i
    case let n as NSNumber:
        if CFGetTypeID(n) == CFBooleanGetTypeID() { return nil }
        return n.intValue
    case let s as String: return Int(s)
    default: return nil
    }
}

private func boolValue(_ value: Any?) -> Bool {
    switch value {
    case let b as Bool: return b
    case let n as NSNumber: return n.boolValue
    case let s as String: return s.lowercased() == "true"
    default: return false
    }
}

private func arrayValue(_ value: Any?) -> [Any] {
    (value as? [Any]) ?? []
}

private func stringArray(_ value: Any?) -> [String] {
    arrayValue(value).compactMap { item in
        let s = stringValue(item)
        return s.isEmpty ? nil : s
    }
}
