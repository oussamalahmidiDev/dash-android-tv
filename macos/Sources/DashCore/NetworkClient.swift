import Foundation
import zlib

public struct FeedError: LocalizedError, Equatable, Sendable {
    public let message: String

    public init(_ message: String) {
        self.message = message
    }

    public var errorDescription: String? { message }
}

public func parseHTTPURL(_ raw: String) -> URL? {
    let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !trimmed.isEmpty,
          let components = URLComponents(string: trimmed),
          let scheme = components.scheme?.lowercased(),
          scheme == "http" || scheme == "https",
          let host = components.host, !host.isEmpty,
          (components.user ?? "").isEmpty,
          (components.password ?? "").isEmpty else {
        return nil
    }
    return components.url
}

public func validatedHTTPURL(_ raw: String, allowHttp: Bool) throws -> URL {
    guard let url = parseHTTPURL(raw) else {
        throw FeedError("Enter an HTTPS address without embedded credentials.")
    }
    if url.scheme?.lowercased() != "https" && !allowHttp {
        throw FeedError("Enable HTTP allowed to use an HTTP address.")
    }
    return url
}

public func resolveHTTPURL(_ raw: String, relativeTo base: URL) -> URL? {
    let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !trimmed.isEmpty, let resolved = URL(string: trimmed, relativeTo: base)?.absoluteURL else {
        return nil
    }
    return parseHTTPURL(resolved.absoluteString)
}

public func decompressIfGzip(_ data: Data, maxBytes: Int) throws -> Data {
    guard data.count >= 2, data[data.startIndex] == 0x1f, data[data.index(after: data.startIndex)] == 0x8b else {
        if data.count > maxBytes {
            throw FeedError("This feed exceeds the import limit.")
        }
        return data
    }

    var stream = z_stream()
    let initStatus = inflateInit2_(&stream, 16 + MAX_WBITS, ZLIB_VERSION, Int32(MemoryLayout<z_stream>.size))
    guard initStatus == Z_OK else {
        throw FeedError("Couldn’t decompress this gzip feed.")
    }
    defer { inflateEnd(&stream) }

    var output = Data()
    let chunkSize = 64 * 1024
    var buffer = [UInt8](repeating: 0, count: chunkSize)

    let status: Int32 = data.withUnsafeBytes { rawBuffer in
        guard let baseAddress = rawBuffer.bindMemory(to: Bytef.self).baseAddress else {
            return Z_DATA_ERROR
        }
        stream.next_in = UnsafeMutablePointer(mutating: baseAddress)
        stream.avail_in = uInt(data.count)

        var code: Int32 = Z_OK
        while code == Z_OK {
            let bufferCount = buffer.count
            code = buffer.withUnsafeMutableBytes { outBuf in
                stream.next_out = outBuf.bindMemory(to: Bytef.self).baseAddress
                stream.avail_out = uInt(bufferCount)
                return inflate(&stream, Z_NO_FLUSH)
            }
            let produced = bufferCount - Int(stream.avail_out)
            if produced > 0 {
                if output.count + produced > maxBytes {
                    return Z_BUF_ERROR
                }
                output.append(buffer, count: produced)
            }
        }
        return code
    }

    if status == Z_BUF_ERROR {
        throw FeedError("This feed exceeds the import limit.")
    }
    guard status == Z_STREAM_END else {
        throw FeedError("This gzip feed appears to be corrupted.")
    }
    return output
}

public final class NetworkClient: @unchecked Sendable {
    public static let shared = NetworkClient()

    private let session: URLSession

    public init(configuration: URLSessionConfiguration? = nil) {
        let config = configuration ?? URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 20
        config.timeoutIntervalForResource = 60
        config.waitsForConnectivity = false
        config.httpAdditionalHeaders = [
            "User-Agent": "DASH-macOS/3.0"
        ]
        self.session = URLSession(configuration: config)
    }

    public func fetchData(
        url: URL,
        allowHttp: Bool,
        maxBytes: Int = 16 * 1024 * 1024,
        headers: [String: String] = [:]
    ) async throws -> (finalURL: URL, data: Data) {
        if url.scheme?.lowercased() != "https" && !allowHttp {
            throw FeedError("Enable HTTP allowed to use an HTTP address.")
        }
        var request = URLRequest(url: url)
        request.timeoutInterval = 25
        for (key, value) in headers {
            request.setValue(value, forHTTPHeaderField: key)
        }

        let (data, response): (Data, URLResponse)
        do {
            (data, response) = try await session.data(for: request)
        } catch let error as URLError where error.code == .cancelled {
            throw CancellationError()
        } catch {
            throw FeedError("Couldn’t connect to the server. Check your network and try again.")
        }

        guard let httpResponse = response as? HTTPURLResponse else {
            throw FeedError("The server returned an unexpected response.")
        }
        let finalURL = httpResponse.url ?? url
        if finalURL.scheme?.lowercased() != "https" && !allowHttp {
            throw FeedError("The server redirected to an insecure HTTP address.")
        }
        guard (200...299).contains(httpResponse.statusCode) else {
            throw FeedError("The server returned HTTP \(httpResponse.statusCode).")
        }
        let payload = try decompressIfGzip(data, maxBytes: maxBytes)
        return (finalURL, payload)
    }

    public func probeDirectStream(source: Source) async throws -> (playbackURL: URL, detectedMime: String?) {
        guard let raw = source.url else {
            throw FeedError("This source has no direct stream URL.")
        }
        let url = try validatedHTTPURL(raw, allowHttp: source.allowHttp)
        let ext = url.pathExtension.lowercased()
        let directExtensions: Set<String> = ["m3u8", "mpd", "ism", "isml", "mp4", "m4v", "mkv", "webm", "mov", "ts", "m2ts", "avi"]
        let lower = url.absoluteString.lowercased()
        let presetMime = source.mime ?? (lower.contains(".m3u8") ? "application/x-mpegURL" : (lower.contains(".mpd") ? "application/dash+xml" : nil))
        if presetMime != nil || directExtensions.contains(ext) {
            return (url, presetMime ?? guessMime(url: url))
        }

        var request = URLRequest(url: url)
        request.timeoutInterval = 12
        request.setValue("bytes=0-1023", forHTTPHeaderField: "Range")
        for (key, value) in source.headers {
            request.setValue(value, forHTTPHeaderField: key)
        }

        do {
            let (data, response) = try await session.data(for: request)
            guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) || http.statusCode == 206 else {
                return (url, nil)
            }
            let finalURL = http.url ?? url
            let safeFinalURL = (finalURL.scheme?.lowercased() == "https" || source.allowHttp) ? finalURL : url
            let contentType = http.value(forHTTPHeaderField: "Content-Type")
            let prefix = String(data: data.prefix(1024), encoding: .utf8)
            let detected = sniffStreamMimeType(finalURLPath: safeFinalURL.path, contentType: contentType, bodyPrefix: prefix)
            if detected == nil,
               contentType?.lowercased().contains("text/html") == true {
                let trimmed = prefix?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
                if trimmed.hasPrefix("<!doctype") || trimmed.hasPrefix("<html") {
                    throw FeedError("This web source returned a webpage instead of a playable stream.")
                }
            }
            return (safeFinalURL, detected)
        } catch let err as FeedError {
            throw err
        } catch {
            return (url, nil)
        }
    }
}

public func sniffStreamMimeType(finalURLPath: String, contentType: String?, bodyPrefix: String?) -> String? {
    let ext = (finalURLPath as NSString).pathExtension.lowercased()
    if ext == "m3u8" { return "application/x-mpegURL" }
    if ext == "mpd" { return "application/dash+xml" }

    let cleanType = contentType?.split(separator: ";").first?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    switch cleanType {
    case "application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl":
        return "application/x-mpegURL"
    case "application/dash+xml":
        return "application/dash+xml"
    default:
        break
    }

    let prefix = bodyPrefix?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
    if prefix.hasPrefix("#extm3u") { return "application/x-mpegURL" }
    if prefix.hasPrefix("<mpd") || (prefix.hasPrefix("<?xml") && prefix.contains("<mpd")) {
        return "application/dash+xml"
    }
    return nil
}
