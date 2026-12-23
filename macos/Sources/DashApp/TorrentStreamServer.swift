import CTorrentBridge
import DashCore
import Foundation
import Network

struct TorrentLiveStats: Equatable, Sendable {
    let peers: Int
    let seeds: Int
    let downloadBytesPerSec: Int64
    let hasMetadata: Bool

    var formattedSpeed: String {
        if downloadBytesPerSec >= 1_048_576 {
            return String(format: "%.1f MB/s", Double(downloadBytesPerSec) / 1_048_576.0)
        }
        if downloadBytesPerSec >= 1024 {
            return String(format: "%.0f KB/s", Double(downloadBytesPerSec) / 1024.0)
        }
        return "\(downloadBytesPerSec) B/s"
    }
}

final class TorrentStreamServer: @unchecked Sendable {
    private let lock = NSLock()
    private var handle: OpaquePointer?
    private var listener: NWListener?
    private var activeConnections: [ObjectIdentifier: NWConnection] = [:]
    private var fileSize: Int64 = 0
    private var mimeType: String = "video/x-matroska"
    private var stopped = false
    private var statsTask: Task<Void, Never>?

    private let ioQueue = DispatchQueue(label: "tv.afterglow.torrent.http", qos: .userInitiated, attributes: .concurrent)

    func start(
        magnet: String,
        fileIndex: Int?,
        onStats: @escaping @MainActor (TorrentLiveStats) -> Void
    ) async throws -> (streamURL: URL, videoName: String, fileSize: Int64) {
        stop()

        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        let rootDir = caches.appendingPathComponent("DASH-Torrents", isDirectory: true)
        let metaCacheDir = rootDir.appendingPathComponent("meta", isDirectory: true)
        let pieceCacheDir = rootDir.appendingPathComponent("pieces", isDirectory: true)
        // Clean stale temp playback directories while ALWAYS preserving persistent piece & metadata caches!
        if let contents = try? FileManager.default.contentsOfDirectory(at: rootDir, includingPropertiesForKeys: nil) {
            for item in contents where item.lastPathComponent != "meta" && item.lastPathComponent != "pieces" {
                try? FileManager.default.removeItem(at: item)
            }
        }
        let sessionDir = rootDir.appendingPathComponent(UUID().uuidString, isDirectory: true)

        var errBuf = [CChar](repeating: 0, count: 512)
        let created = magnet.withCString { magPtr in
            sessionDir.path.withCString { dirPtr in
                metaCacheDir.path.withCString { metaPtr in
                    pieceCacheDir.path.withCString { piecePtr in
                        dash_torrent_create(magPtr, dirPtr, metaPtr, piecePtr, Int32(fileIndex ?? -1), &errBuf, errBuf.count)
                    }
                }
            }
        }
        guard let torrentHandle = created else {
            let msg = String(cString: errBuf)
            throw FeedError(msg.isEmpty ? "Couldn’t start torrent session." : msg)
        }

        setInitialHandle(torrentHandle)

        // Start polling live stats for the player UI
        statsTask = Task.detached(priority: .utility) { [weak self] in
            while !Task.isCancelled {
                guard let self, let h = self.retainCurrentHandle() else { break }
                var raw = DashTorrentStats()
                dash_torrent_get_stats(h, &raw)
                dash_torrent_destroy(h)
                let snap = TorrentLiveStats(
                    peers: Int(raw.peers),
                    seeds: Int(raw.seeds),
                    downloadBytesPerSec: raw.download_rate,
                    hasMetadata: raw.has_metadata != 0
                )
                await onStats(snap)
                try? await Task.sleep(nanoseconds: 750_000_000)
            }
        }

        // Wait for torrent metadata on a background thread
        let metaResult: (videoName: String, fileSize: Int64) = try await withCheckedThrowingContinuation { cont in
            ioQueue.async { [weak self] in
                guard let h = self?.retainCurrentHandle() else {
                    cont.resume(throwing: CancellationError())
                    return
                }
                defer { dash_torrent_destroy(h) }
                var pathBuf = [CChar](repeating: 0, count: 1024)
                var nameBuf = [CChar](repeating: 0, count: 512)
                var metaErrBuf = [CChar](repeating: 0, count: 512)
                var outSize: Int64 = 0
                let rc = dash_torrent_wait_metadata(
                    h,
                    45_000,
                    &pathBuf,
                    pathBuf.count,
                    &outSize,
                    &nameBuf,
                    nameBuf.count,
                    &metaErrBuf,
                    metaErrBuf.count
                )
                if rc == 0 {
                    cont.resume(returning: (String(cString: nameBuf), outSize))
                } else if rc == -2 {
                    cont.resume(throwing: CancellationError())
                } else {
                    let msg = String(cString: metaErrBuf)
                    cont.resume(throwing: FeedError(msg.isEmpty ? "Couldn’t fetch torrent metadata." : msg))
                }
            }
        }

        if isStopped() {
            throw CancellationError()
        }

        let ext = (metaResult.videoName as NSString).pathExtension.lowercased()
        let mime: String = {
            switch ext {
            case "mp4", "m4v": return "video/mp4"
            case "mov": return "video/quicktime"
            case "webm": return "video/webm"
            case "avi": return "video/x-msvideo"
            case "ts", "m2ts", "mts": return "video/mp2t"
            default: return "video/x-matroska"
            }
        }()

        setMediaInfo(fileSize: metaResult.fileSize, mimeType: mime)

        // Start localhost HTTP range server
        let port = try await startLocalHTTPServer()
        let safeExt = ext.isEmpty ? "mkv" : ext
        let streamURL = URL(string: "http://127.0.0.1:\(port)/stream.\(safeExt)")!
        return (streamURL, metaResult.videoName, metaResult.fileSize)
    }

    private func setInitialHandle(_ torrentHandle: OpaquePointer) {
        lock.withLock {
            self.handle = torrentHandle
            self.stopped = false
        }
    }

    private func setMediaInfo(fileSize: Int64, mimeType: String) {
        lock.withLock {
            self.fileSize = fileSize
            self.mimeType = mimeType
        }
    }

    private func setListener(_ listener: NWListener) {
        lock.withLock {
            self.listener = listener
        }
    }

    func stop() {
        statsTask?.cancel()
        statsTask = nil

        lock.lock()
        stopped = true
        let oldHandle = handle
        handle = nil
        let oldListener = listener
        listener = nil
        let conns = Array(activeConnections.values)
        activeConnections.removeAll()
        lock.unlock()

        if let oldHandle {
            dash_torrent_cancel(oldHandle)
        }
        oldListener?.cancel()
        for conn in conns {
            conn.forceCancel()
        }
        if let oldHandle {
            ioQueue.async {
                dash_torrent_destroy(oldHandle)
            }
        }
    }

    deinit {
        stop()
    }

    private func retainCurrentHandle() -> OpaquePointer? {
        lock.withLock {
            guard !stopped, let h = handle else { return nil }
            dash_torrent_retain(h)
            return h
        }
    }

    private func isStopped() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return stopped
    }

    private func startLocalHTTPServer() async throws -> UInt16 {
        let params = NWParameters.tcp
        params.requiredLocalEndpoint = NWEndpoint.hostPort(host: .ipv4(.loopback), port: .any)
        let listener = try NWListener(using: params)
        setListener(listener)

        return try await withCheckedThrowingContinuation { cont in
            var resumed = false
            listener.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    if !resumed, let port = listener.port?.rawValue {
                        resumed = true
                        cont.resume(returning: port)
                    }
                case .failed(let err):
                    if !resumed {
                        resumed = true
                        cont.resume(throwing: FeedError("Local stream server failed: \(err.localizedDescription)"))
                    }
                default:
                    break
                }
            }
            listener.newConnectionHandler = { [weak self] conn in
                self?.handleConnection(conn)
            }
            listener.start(queue: ioQueue)
        }
    }

    private func handleConnection(_ conn: NWConnection) {
        let key = ObjectIdentifier(conn)
        lock.lock()
        if stopped {
            lock.unlock()
            conn.cancel()
            return
        }
        activeConnections[key] = conn
        lock.unlock()

        conn.stateUpdateHandler = { [weak self] state in
            switch state {
            case .failed, .cancelled:
                self?.removeConnection(key)
            default:
                break
            }
        }
        conn.start(queue: ioQueue)
        readHTTPRequest(conn: conn, accumulated: Data())
    }

    private func removeConnection(_ key: ObjectIdentifier) {
        lock.lock()
        activeConnections.removeValue(forKey: key)
        lock.unlock()
    }

    private func readHTTPRequest(conn: NWConnection, accumulated: Data) {
        conn.receive(minimumIncompleteLength: 1, maximumLength: 8192) { [weak self] data, _, isComplete, error in
            guard let self else { return }
            if error != nil || self.isStopped() {
                conn.cancel()
                return
            }
            var buffer = accumulated
            if let data { buffer.append(data) }
            let headerEnd = Data("\r\n\r\n".utf8)
            if let range = buffer.range(of: headerEnd) {
                let headerText = String(data: buffer[..<range.lowerBound], encoding: .utf8) ?? ""
                self.serveHTTPRequest(headerText: headerText, conn: conn)
            } else if isComplete || buffer.count > 16384 {
                conn.cancel()
            } else {
                self.readHTTPRequest(conn: conn, accumulated: buffer)
            }
        }
    }

    private func serveHTTPRequest(headerText: String, conn: NWConnection) {
        let lines = headerText.components(separatedBy: "\r\n")
        guard let requestLine = lines.first else {
            conn.cancel()
            return
        }
        let parts = requestLine.split(separator: " ")
        let method = parts.first.map(String.init)?.uppercased() ?? "GET"

        lock.lock()
        let totalSize = self.fileSize
        let mime = self.mimeType
        lock.unlock()

        var rangeHeader: String?
        for line in lines.dropFirst() {
            if line.lowercased().hasPrefix("range:") {
                rangeHeader = line.dropFirst("range:".count).trimmingCharacters(in: .whitespaces)
                break
            }
        }

        var startOffset: Int64 = 0
        var endOffset: Int64 = max(0, totalSize - 1)
        var isPartial = false

        if let rangeHeader, rangeHeader.lowercased().hasPrefix("bytes=") {
            let spec = rangeHeader.dropFirst("bytes=".count).split(separator: ",").first.map(String.init) ?? ""
            let bounds = spec.split(separator: "-", omittingEmptySubsequences: false).map(String.init)
            if bounds.count == 2 {
                if let s = Int64(bounds[0]) {
                    startOffset = max(0, min(s, totalSize - 1))
                    if let e = Int64(bounds[1]) {
                        endOffset = max(startOffset, min(e, totalSize - 1))
                    } else {
                        endOffset = max(startOffset, totalSize - 1)
                    }
                    isPartial = true
                } else if let suffix = Int64(bounds[1]), suffix > 0 {
                    startOffset = max(0, totalSize - suffix)
                    endOffset = max(startOffset, totalSize - 1)
                    isPartial = true
                }
            }
        }

        let contentLength = totalSize > 0 ? (endOffset - startOffset + 1) : 0
        var response = isPartial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n"
        response += "Content-Type: \(mime)\r\n"
        response += "Accept-Ranges: bytes\r\n"
        response += "Content-Length: \(contentLength)\r\n"
        if isPartial {
            response += "Content-Range: bytes \(startOffset)-\(endOffset)/\(totalSize)\r\n"
        }
        response += "Connection: close\r\n\r\n"

        let headerData = Data(response.utf8)
        if method == "HEAD" || contentLength <= 0 {
            conn.send(content: headerData, completion: .contentProcessed { _ in
                conn.cancel()
            })
            return
        }

        conn.send(content: headerData, completion: .contentProcessed { [weak self] err in
            guard let self, err == nil, !self.isStopped() else {
                conn.cancel()
                return
            }
            self.streamBytes(conn: conn, offset: startOffset, endOffset: endOffset, isFirstChunk: true)
        })
    }

    private func streamBytes(conn: NWConnection, offset: Int64, endOffset: Int64, isFirstChunk: Bool) {
        guard offset <= endOffset, !isStopped(), let h = retainCurrentHandle() else {
            conn.cancel()
            return
        }
        defer { dash_torrent_destroy(h) }

        let chunkSize = Int(min(131_072, endOffset - offset + 1))
        var buf = Data(count: chunkSize)
        let bytesRead: Int64 = buf.withUnsafeMutableBytes { rawBuf in
            guard let ptr = rawBuf.bindMemory(to: UInt8.self).baseAddress else { return -1 }
            return dash_torrent_prioritize_and_read(
                h,
                offset,
                ptr,
                chunkSize,
                isFirstChunk ? 1 : 0,
                45_000
            )
        }

        guard bytesRead > 0, !isStopped() else {
            conn.cancel()
            return
        }

        let payload = Int(bytesRead) == chunkSize ? buf : buf.prefix(Int(bytesRead))
        let nextOffset = offset + bytesRead
        conn.send(content: payload, completion: .contentProcessed { [weak self] err in
            guard let self, err == nil, !self.isStopped() else {
                conn.cancel()
                return
            }
            if nextOffset <= endOffset {
                self.ioQueue.async {
                    self.streamBytes(conn: conn, offset: nextOffset, endOffset: endOffset, isFirstChunk: false)
                }
            } else {
                conn.cancel()
            }
        })
    }
}
