import AppKit
import CTorrentBridge
import Darwin
import DashCore
import Foundation
import Observation
import SwiftUI

enum DownloadPhase: Equatable {
    case idle
    case preparing
    case downloading(progress: Double)
    case completed
    case failed(String)
}

struct DownloadRecord: Codable, Equatable, Identifiable, Sendable {
    var key: String
    var title: Title
    var episode: Episode?
    var sourceId: String
    var sourceLabel: String
    var localPath: String
    var fileSize: Int64
    var completedAt: Int64

    var id: String { key }
}

struct ActiveDownloadState: Equatable {
    var key: String
    var title: Title
    var episode: Episode?
    var sourceId: String
    var phase: DownloadPhase
    var bytesDone: Int64 = 0
    var totalBytes: Int64 = 0
    var speedBytesPerSec: Int64 = 0
    var peers: Int = 0
    var seeds: Int = 0
    var localPath: String? = nil

    var tooltipText: String {
        switch phase {
        case .idle:
            return "Download for offline playback"
        case .preparing:
            if peers > 0 || seeds > 0 {
                return "Preparing download · \(seeds) seeds · \(peers) peers"
            }
            return "Preparing download… Click to cancel"
        case .downloading(let progress):
            let pct = Int((progress * 100).rounded())
            var parts: [String] = ["Downloading \(pct)%"]
            if speedBytesPerSec > 0 {
                parts.append(formatByteSpeed(speedBytesPerSec))
            }
            if totalBytes > 0 {
                parts.append("\(formatBytes(bytesDone)) / \(formatBytes(totalBytes))")
            }
            if peers > 0 {
                parts.append("\(peers) peers")
            }
            parts.append("Click to cancel")
            return parts.joined(separator: " · ")
        case .completed:
            if totalBytes > 0 {
                return "Downloaded (\(formatBytes(totalBytes))) · Click to play offline"
            }
            return "Downloaded · Click to play offline"
        case .failed(let msg):
            return "Download failed: \(msg) · Click to retry"
        }
    }
}

private func formatBytes(_ bytes: Int64) -> String {
    let formatter = ByteCountFormatter()
    formatter.countStyle = .file
    formatter.allowedUnits = [.useMB, .useGB]
    return formatter.string(fromByteCount: max(0, bytes))
}

private func formatByteSpeed(_ bytesPerSec: Int64) -> String {
    if bytesPerSec >= 1_048_576 {
        return String(format: "%.1f MB/s", Double(bytesPerSec) / 1_048_576.0)
    }
    if bytesPerSec >= 1024 {
        return String(format: "%.0f KB/s", Double(bytesPerSec) / 1024.0)
    }
    return "\(bytesPerSec) B/s"
}

struct PendingDownloadRecord: Codable, Equatable, Sendable {
    var key: String
    var title: Title
    var episode: Episode?
    var source: Source
}

@MainActor
@Observable
final class DownloadManager {
    private(set) var active: [String: ActiveDownloadState] = [:]
    private(set) var completed: [String: DownloadRecord] = [:]
    private var pendingRecords: [String: PendingDownloadRecord] = [:]

    private let downloadsDir: URL
    private let indexURL: URL
    private let pendingIndexURL: URL
    private let metaCacheDir: URL

    private var torrentTasks: [String: Task<Void, Never>] = [:]
    private var torrentHandles: [String: OpaquePointer] = [:]
    private var httpSegmentedTasks: [String: Task<Void, Never>] = [:]
    private var httpTasks: [String: URLSessionDownloadTask] = [:]
    private var httpProgressObs: [String: NSKeyValueObservation] = [:]
    private let session: URLSession

    init() {
        let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        let baseDir = appSupport.appendingPathComponent("DASH", isDirectory: true)
        self.downloadsDir = baseDir.appendingPathComponent("Downloads", isDirectory: true)
        self.indexURL = baseDir.appendingPathComponent("downloads-index.json")
        self.pendingIndexURL = baseDir.appendingPathComponent("downloads-pending.json")

        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        self.metaCacheDir = caches.appendingPathComponent("DASH-Torrents/meta", isDirectory: true)

        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 30
        config.timeoutIntervalForResource = 60 * 60 * 6
        self.session = URLSession(configuration: config)

        loadCompletedIndex()
        resumeSavedPendingDownloads()
    }

    var completedList: [DownloadRecord] {
        completed.values.sorted { $0.completedAt > $1.completedAt }
    }

    var activeCount: Int {
        active.values.filter {
            switch $0.phase {
            case .preparing, .downloading: return true
            default: return false
            }
        }.count
    }

    func state(for title: Title, episode: Episode?) -> ActiveDownloadState {
        let key = playbackKey(title: title, episode: episode)
        if let running = active[key] { return running }
        if let done = completed[key] {
            if FileManager.default.fileExists(atPath: done.localPath) {
                return ActiveDownloadState(
                    key: key,
                    title: done.title,
                    episode: done.episode,
                    sourceId: done.sourceId,
                    phase: .completed,
                    bytesDone: done.fileSize,
                    totalBytes: done.fileSize,
                    localPath: done.localPath
                )
            } else {
                // File was removed externally
                completed.removeValue(forKey: key)
                saveCompletedIndex()
            }
        }
        return ActiveDownloadState(key: key, title: title, episode: episode, sourceId: "", phase: .idle)
    }

    func state(for title: Title, episode: Episode?, source: Source) -> ActiveDownloadState {
        let base = state(for: title, episode: episode)
        if base.sourceId == source.id { return base }
        if case .completed = base.phase { return base }
        return ActiveDownloadState(key: base.key, title: title, episode: episode, sourceId: source.id, phase: .idle)
    }

    func completedFileURL(for title: Title, episode: Episode?) -> URL? {
        let key = playbackKey(title: title, episode: episode)
        guard let record = completed[key], FileManager.default.fileExists(atPath: record.localPath) else {
            return nil
        }
        return URL(fileURLWithPath: record.localPath)
    }

    func startDownload(title: Title, episode: Episode?, source: Source) {
        let key = playbackKey(title: title, episode: episode)
        cancelDownload(key: key, removeFiles: false)

        pendingRecords[key] = PendingDownloadRecord(key: key, title: title, episode: episode, source: source)
        savePendingIndex()

        active[key] = ActiveDownloadState(
            key: key,
            title: title,
            episode: episode,
            sourceId: source.id,
            phase: .preparing
        )

        if source.isTorrent, let magnet = source.magnet {
            startTorrentDownload(key: key, title: title, episode: episode, source: source, magnet: magnet)
        } else if let urlStr = source.url {
            startDirectDownload(key: key, title: title, episode: episode, source: source, rawURL: urlStr)
        } else {
            active[key]?.phase = .failed("No playable address")
        }
    }

    func cancelDownload(title: Title, episode: Episode?) {
        cancelDownload(key: playbackKey(title: title, episode: episode), removeFiles: true)
    }

    func cancelDownload(key: String, removeFiles: Bool) {
        if removeFiles {
            pendingRecords.removeValue(forKey: key)
            savePendingIndex()
        }
        torrentTasks[key]?.cancel()
        torrentTasks.removeValue(forKey: key)
        if let handle = torrentHandles.removeValue(forKey: key) {
            DispatchQueue.global(qos: .utility).async {
                dash_torrent_download_stop(handle, removeFiles ? 1 : 0)
            }
        }
        httpSegmentedTasks[key]?.cancel()
        httpSegmentedTasks.removeValue(forKey: key)
        httpProgressObs[key]?.invalidate()
        httpProgressObs.removeValue(forKey: key)
        httpTasks[key]?.cancel()
        httpTasks.removeValue(forKey: key)
        active.removeValue(forKey: key)
    }

    func deleteCompleted(title: Title, episode: Episode?) {
        deleteCompleted(key: playbackKey(title: title, episode: episode))
    }

    func deleteCompleted(key: String) {
        cancelDownload(key: key, removeFiles: true)
        if let record = completed.removeValue(forKey: key) {
            let fileURL = URL(fileURLWithPath: record.localPath)
            try? FileManager.default.removeItem(at: fileURL)
            // Only remove per-item folder if it belongs exclusively to this download key (not shared season packs)
            let itemDir = downloadsDir.appendingPathComponent(sha256Digest(key), isDirectory: true)
            if FileManager.default.fileExists(atPath: itemDir.path) {
                try? FileManager.default.removeItem(at: itemDir)
            }
            saveCompletedIndex()
        }
    }

    // MARK: - Torrent Download

    private func startTorrentDownload(key: String, title: Title, episode: Episode?, source: Source, magnet: String) {
        let destDir = downloadsDir.appendingPathComponent(sha256Digest(key), isDirectory: true)
        let metaDir = metaCacheDir

        let task = Task {
            let startResult: Result<OpaquePointer, FeedError> = await Task.detached(priority: .utility) {
                var errBuf = [CChar](repeating: 0, count: 512)
                let handle = magnet.withCString { magPtr in
                    destDir.path.withCString { destPtr in
                        metaDir.path.withCString { metaPtr in
                            dash_torrent_download_start(magPtr, destPtr, metaPtr, Int32(source.fileIndex ?? -1), &errBuf, errBuf.count)
                        }
                    }
                }
                if let handle { return .success(handle) }
                let msg = String(cString: errBuf)
                return .failure(FeedError(msg.isEmpty ? "Couldn’t start torrent download." : msg))
            }.value

            guard !Task.isCancelled else { return }
            let handle: OpaquePointer
            switch startResult {
            case .success(let h):
                handle = h
                torrentHandles[key] = h
            case .failure(let err):
                active[key]?.phase = .failed(err.message)
                return
            }

            while !Task.isCancelled {
                var st = DashTorrentDownloadStatus()
                var pathBuf = [CChar](repeating: 0, count: 1024)
                var errBuf = [CChar](repeating: 0, count: 512)
                dash_torrent_download_poll(handle, &st, &pathBuf, pathBuf.count, &errBuf, errBuf.count)

                let path = String(cString: pathBuf)
                let errMsg = String(cString: errBuf)

                if st.state == -1 {
                    active[key]?.phase = .failed(errMsg.isEmpty ? "Torrent error" : errMsg)
                    if let h = torrentHandles.removeValue(forKey: key) {
                        DispatchQueue.global(qos: .utility).async { dash_torrent_download_stop(h, 1) }
                    }
                    return
                } else if st.state == 0 {
                    active[key]?.phase = .preparing
                    active[key]?.peers = Int(st.peers)
                    active[key]?.seeds = Int(st.seeds)
                } else if st.state == 1 {
                    active[key]?.phase = .downloading(progress: st.progress)
                    active[key]?.bytesDone = st.bytes_done
                    active[key]?.totalBytes = st.total_bytes
                    active[key]?.speedBytesPerSec = st.download_rate
                    active[key]?.peers = Int(st.peers)
                    active[key]?.seeds = Int(st.seeds)
                } else if st.state == 2 {
                    // Finished! Stop torrent seeding handle without deleting the downloaded file.
                    if let h = torrentHandles.removeValue(forKey: key) {
                        DispatchQueue.global(qos: .utility).async { dash_torrent_download_stop(h, 0) }
                    }
                    let record = DownloadRecord(
                        key: key,
                        title: title,
                        episode: episode,
                        sourceId: source.id,
                        sourceLabel: source.label,
                        localPath: path,
                        fileSize: st.total_bytes,
                        completedAt: currentTimeMillis()
                    )
                    completed[key] = record
                    active.removeValue(forKey: key)
                    pendingRecords.removeValue(forKey: key)
                    saveCompletedIndex()
                    savePendingIndex()
                    return
                }

                try? await Task.sleep(nanoseconds: 700_000_000)
            }
        }
        torrentTasks[key] = task
    }

    // MARK: - Multi-Threaded Direct HTTP Download (6 Parallel Range Workers + Single-Stream Fallback)

    private func startDirectDownload(key: String, title: Title, episode: Episode?, source: Source, rawURL: String) {
        guard let url = try? validatedHTTPURL(rawURL, allowHttp: source.allowHttp) else {
            active[key]?.phase = .failed("Invalid or blocked HTTP stream URL")
            return
        }

        let itemDir = downloadsDir.appendingPathComponent(sha256Digest(key), isDirectory: true)
        let ext = url.pathExtension.isEmpty ? "mp4" : url.pathExtension
        let destURL = itemDir.appendingPathComponent("video.\(ext)")

        let task = Task {
            // Probe server for Accept-Ranges & Content-Length to use 6 parallel segments when supported
            var probeReq = URLRequest(url: url)
            probeReq.httpMethod = "HEAD"
            for (k, v) in source.headers { probeReq.setValue(v, forHTTPHeaderField: k) }

            var totalLength: Int64 = -1
            var supportsRanges = false
            if let (_, resp) = try? await session.data(for: probeReq),
               let http = resp as? HTTPURLResponse,
               (200...299).contains(http.statusCode) {
                totalLength = http.expectedContentLength
                let accept = http.value(forHTTPHeaderField: "Accept-Ranges")?.lowercased() ?? ""
                supportsRanges = accept.contains("bytes")
            }

            guard !Task.isCancelled else { return }

            if supportsRanges && totalLength >= 4 * 1024 * 1024 {
                await runSegmentedHTTPDownload(
                    key: key,
                    title: title,
                    episode: episode,
                    source: source,
                    url: url,
                    itemDir: itemDir,
                    destURL: destURL,
                    totalLength: totalLength,
                    segmentCount: 6
                )
            } else {
                startSingleStreamHTTPDownload(
                    key: key,
                    title: title,
                    episode: episode,
                    source: source,
                    url: url,
                    itemDir: itemDir,
                    destURL: destURL
                )
            }
        }
        httpSegmentedTasks[key] = task
    }

    private func runSegmentedHTTPDownload(
        key: String,
        title: Title,
        episode: Episode?,
        source: Source,
        url: URL,
        itemDir: URL,
        destURL: URL,
        totalLength: Int64,
        segmentCount: Int
    ) async {
        do {
            try FileManager.default.createDirectory(at: itemDir, withIntermediateDirectories: true)
            let tmpURL = itemDir.appendingPathComponent("video.part")
            if FileManager.default.fileExists(atPath: tmpURL.path) {
                try FileManager.default.removeItem(at: tmpURL)
            }
            FileManager.default.createFile(atPath: tmpURL.path, contents: nil)
            let fd = open(tmpURL.path, O_RDWR | O_CREAT, 0o644)
            guard fd >= 0 else {
                active[key]?.phase = .failed("Couldn’t open destination file")
                return
            }
            ftruncate(fd, off_t(totalLength))
            defer { close(fd) }

            let progressLock = NSLock()
            var totalDownloaded: Int64 = 0
            var lastSampleBytes: Int64 = 0
            var lastSampleTime = Date()

            let progressReporter = Task {
                while !Task.isCancelled {
                    try? await Task.sleep(nanoseconds: 500_000_000)
                    guard !Task.isCancelled else { break }
                    let (done, speed): (Int64, Int64) = progressLock.withLock {
                        let now = Date()
                        let dt = max(0.1, now.timeIntervalSince(lastSampleTime))
                        let spd = Int64(Double(totalDownloaded - lastSampleBytes) / dt)
                        lastSampleBytes = totalDownloaded
                        lastSampleTime = now
                        return (totalDownloaded, max(0, spd))
                    }
                    let frac = Double(done) / Double(max(1, totalLength))
                    if active[key] != nil {
                        active[key]?.phase = .downloading(progress: min(max(frac, 0), 1))
                        active[key]?.bytesDone = done
                        active[key]?.totalBytes = totalLength
                        active[key]?.speedBytesPerSec = speed
                    }
                }
            }
            defer { progressReporter.cancel() }

            let segSize = totalLength / Int64(segmentCount)
            try await withThrowingTaskGroup(of: Void.self) { group in
                for seg in 0..<segmentCount {
                    let start = Int64(seg) * segSize
                    let end = (seg == segmentCount - 1) ? (totalLength - 1) : (start + segSize - 1)
                    group.addTask { [session] in
                        var req = URLRequest(url: url)
                        req.setValue("bytes=\(start)-\(end)", forHTTPHeaderField: "Range")
                        for (k, v) in source.headers { req.setValue(v, forHTTPHeaderField: k) }

                        let (bytes, resp) = try await session.bytes(for: req)
                        guard let http = resp as? HTTPURLResponse,
                              http.statusCode == 206 || http.statusCode == 200 else {
                            throw FeedError("Server refused range segment")
                        }
                        var writeOffset = start
                        var chunk: [UInt8] = []
                        chunk.reserveCapacity(65_536)

                        for try await byte in bytes {
                            if Task.isCancelled { throw CancellationError() }
                            chunk.append(byte)
                            if chunk.count >= 65_536 {
                                let count = chunk.count
                                _ = chunk.withUnsafeBytes { ptr in
                                    pwrite(fd, ptr.baseAddress, count, off_t(writeOffset))
                                }
                                writeOffset += Int64(count)
                                progressLock.withLock { totalDownloaded += Int64(count) }
                                chunk.removeAll(keepingCapacity: true)
                            }
                        }
                        if !chunk.isEmpty {
                            let count = chunk.count
                            _ = chunk.withUnsafeBytes { ptr in
                                pwrite(fd, ptr.baseAddress, count, off_t(writeOffset))
                            }
                            progressLock.withLock { totalDownloaded += Int64(count) }
                        }
                    }
                }
                try await group.waitForAll()
            }

            guard !Task.isCancelled else {
                try? FileManager.default.removeItem(at: tmpURL)
                return
            }

            if FileManager.default.fileExists(atPath: destURL.path) {
                try FileManager.default.removeItem(at: destURL)
            }
            try FileManager.default.moveItem(at: tmpURL, to: destURL)
            let record = DownloadRecord(
                key: key,
                title: title,
                episode: episode,
                sourceId: source.id,
                sourceLabel: source.label,
                localPath: destURL.path,
                fileSize: totalLength,
                completedAt: currentTimeMillis()
            )
            completed[key] = record
            active.removeValue(forKey: key)
            pendingRecords.removeValue(forKey: key)
            httpSegmentedTasks.removeValue(forKey: key)
            saveCompletedIndex()
            savePendingIndex()
        } catch is CancellationError {
            try? FileManager.default.removeItem(at: itemDir.appendingPathComponent("video.part"))
        } catch {
            try? FileManager.default.removeItem(at: itemDir.appendingPathComponent("video.part"))
            // Fall back cleanly to single-stream download if range requests were rejected mid-flight
            startSingleStreamHTTPDownload(
                key: key,
                title: title,
                episode: episode,
                source: source,
                url: url,
                itemDir: itemDir,
                destURL: destURL
            )
        }
    }

    private func startSingleStreamHTTPDownload(
        key: String,
        title: Title,
        episode: Episode?,
        source: Source,
        url: URL,
        itemDir: URL,
        destURL: URL
    ) {
        var request = URLRequest(url: url)
        for (k, v) in source.headers {
            request.setValue(v, forHTTPHeaderField: k)
        }

        let downloadTask = session.downloadTask(with: request) { [weak self] tempURL, response, error in
            Task { @MainActor [weak self] in
                guard let self else { return }
                self.httpProgressObs.removeValue(forKey: key)?.invalidate()
                self.httpTasks.removeValue(forKey: key)
                self.httpSegmentedTasks.removeValue(forKey: key)

                if let error = error as NSError? {
                    if error.code == NSURLErrorCancelled { return }
                    self.active[key]?.phase = .failed(error.localizedDescription)
                    return
                }
                guard let tempURL else {
                    self.active[key]?.phase = .failed("No file received")
                    return
                }
                do {
                    try FileManager.default.createDirectory(at: itemDir, withIntermediateDirectories: true)
                    if FileManager.default.fileExists(atPath: destURL.path) {
                        try FileManager.default.removeItem(at: destURL)
                    }
                    try FileManager.default.moveItem(at: tempURL, to: destURL)
                    let attrs = try? FileManager.default.attributesOfItem(atPath: destURL.path)
                    let size = (attrs?[.size] as? Int64) ?? response?.expectedContentLength ?? 0
                    let record = DownloadRecord(
                        key: key,
                        title: title,
                        episode: episode,
                        sourceId: source.id,
                        sourceLabel: source.label,
                        localPath: destURL.path,
                        fileSize: size,
                        completedAt: currentTimeMillis()
                    )
                    self.completed[key] = record
                    self.active.removeValue(forKey: key)
                    self.pendingRecords.removeValue(forKey: key)
                    self.saveCompletedIndex()
                    self.savePendingIndex()
                } catch {
                    self.active[key]?.phase = .failed(error.localizedDescription)
                }
            }
        }

        let obs = downloadTask.progress.observe(\.fractionCompleted, options: [.new]) { [weak self] prog, _ in
            let fraction = prog.fractionCompleted
            let done = prog.completedUnitCount
            let total = prog.totalUnitCount
            Task { @MainActor [weak self] in
                guard let self, self.active[key] != nil else { return }
                self.active[key]?.phase = .downloading(progress: fraction)
                self.active[key]?.bytesDone = done
                self.active[key]?.totalBytes = total
            }
        }

        httpTasks[key] = downloadTask
        httpProgressObs[key] = obs
        downloadTask.resume()
    }

    // MARK: - Persistence

    private func loadCompletedIndex() {
        guard let data = try? Data(contentsOf: indexURL),
              let records = try? JSONDecoder().decode([DownloadRecord].self, from: data) else {
            return
        }
        var valid: [String: DownloadRecord] = [:]
        for r in records where FileManager.default.fileExists(atPath: r.localPath) {
            valid[r.key] = r
        }
        completed = valid
    }

    private func saveCompletedIndex() {
        let dir = indexURL.deletingLastPathComponent()
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        if let data = try? JSONEncoder().encode(Array(completed.values)) {
            try? data.write(to: indexURL, options: [.atomic])
        }
    }

    private func savePendingIndex() {
        let dir = pendingIndexURL.deletingLastPathComponent()
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        if let data = try? JSONEncoder().encode(Array(pendingRecords.values)) {
            try? data.write(to: pendingIndexURL, options: [.atomic])
        }
    }

    private func resumeSavedPendingDownloads() {
        guard let data = try? Data(contentsOf: pendingIndexURL),
              let records = try? JSONDecoder().decode([PendingDownloadRecord].self, from: data) else {
            return
        }
        for rec in records where completed[rec.key] == nil {
            startDownload(title: rec.title, episode: rec.episode, source: rec.source)
        }
    }
}

// MARK: - Instant Live-Updating macOS Floating Tooltip (Unclipped & Opaque)

private struct DashTooltipBubble: View {
    let text: String

    var body: some View {
        Text(text)
            .font(.system(size: 11, weight: .medium))
            .foregroundStyle(Color(red: 0.96, green: 0.96, blue: 0.97))
            .multilineTextAlignment(.center)
            .fixedSize(horizontal: true, vertical: true)
            .padding(.horizontal, 9)
            .padding(.vertical, 5)
            .background(
                RoundedRectangle(cornerRadius: 6, style: .continuous)
                    .fill(Color(red: 0.11, green: 0.11, blue: 0.12))
            )
            .overlay(
                RoundedRectangle(cornerRadius: 6, style: .continuous)
                    .strokeBorder(Color(red: 0.25, green: 0.25, blue: 0.27), lineWidth: 0.5)
            )
    }
}

private final class TooltipAnchorNSView: NSView {
    override func hitTest(_ point: NSPoint) -> NSView? { nil }
}

private struct TooltipAnchorProbe: NSViewRepresentable {
    final class Box {
        weak var view: NSView?
    }

    let box: Box

    func makeNSView(context: Context) -> NSView {
        let view = TooltipAnchorNSView()
        box.view = view
        return view
    }

    func updateNSView(_ nsView: NSView, context: Context) {
        box.view = nsView
    }
}

@MainActor
private final class DashTooltipPresenter {
    static let shared = DashTooltipPresenter()

    private var panel: NSPanel?
    private var hostingView: NSHostingView<DashTooltipBubble>?
    private var activeOwnerID: UUID?

    private func ensurePanel() -> (NSPanel, NSHostingView<DashTooltipBubble>) {
        if let panel, let hostingView {
            return (panel, hostingView)
        }
        let panel = NSPanel(
            contentRect: NSRect(x: 0, y: 0, width: 100, height: 32),
            styleMask: [.borderless, .nonactivatingPanel],
            backing: .buffered,
            defer: false
        )
        panel.isFloatingPanel = true
        panel.level = .popUpMenu
        panel.backgroundColor = .clear
        panel.isOpaque = false
        panel.hasShadow = true
        panel.ignoresMouseEvents = true
        panel.hidesOnDeactivate = true
        panel.animationBehavior = .none
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .transient, .ignoresCycle]

        let hostingView = NSHostingView(rootView: DashTooltipBubble(text: ""))
        hostingView.wantsLayer = true
        hostingView.layer?.backgroundColor = NSColor.clear.cgColor
        panel.contentView = hostingView

        self.panel = panel
        self.hostingView = hostingView
        return (panel, hostingView)
    }

    func show(ownerID: UUID, text: String, anchorView: NSView, edge: Edge) {
        guard !text.isEmpty, let window = anchorView.window, window.isVisible else {
            hide(ownerID: ownerID)
            return
        }

        let (panel, hostingView) = ensurePanel()
        activeOwnerID = ownerID

        hostingView.rootView = DashTooltipBubble(text: text)
        hostingView.layoutSubtreeIfNeeded()
        let size = hostingView.fittingSize
        guard size.width > 0, size.height > 0 else { return }

        let anchorInWindow = anchorView.convert(anchorView.bounds, to: nil)
        let anchorInScreen = window.convertToScreen(anchorInWindow)
        let screenFrame = (window.screen ?? NSScreen.main)?.visibleFrame ?? NSRect(x: 0, y: 0, width: 1920, height: 1080)

        let gap: CGFloat = 6
        let margin: CGFloat = 10

        var x = anchorInScreen.midX - size.width / 2
        x = max(screenFrame.minX + margin, min(x, screenFrame.maxX - size.width - margin))

        let aboveY = anchorInScreen.maxY + gap
        let belowY = anchorInScreen.minY - size.height - gap

        var y: CGFloat
        if edge == .bottom {
            y = belowY >= screenFrame.minY + margin ? belowY : aboveY
        } else {
            y = aboveY + size.height <= screenFrame.maxY - margin ? aboveY : belowY
        }
        y = max(screenFrame.minY + margin, min(y, screenFrame.maxY - size.height - margin))

        let frame = NSRect(x: round(x), y: round(y), width: ceil(size.width), height: ceil(size.height))
        hostingView.frame = NSRect(origin: .zero, size: frame.size)
        panel.setFrame(frame, display: true)
        panel.invalidateShadow()
        if !panel.isVisible {
            panel.orderFront(nil)
        }
    }

    func hide(ownerID: UUID) {
        guard activeOwnerID == ownerID else { return }
        activeOwnerID = nil
        panel?.orderOut(nil)
    }
}

struct DashLiveTooltipModifier: ViewModifier {
    let text: String
    var edge: Edge = .top

    @State private var ownerID = UUID()
    @State private var anchorBox = TooltipAnchorProbe.Box()
    @State private var showTooltip = false
    @State private var hoverTask: Task<Void, Never>?

    func body(content: Content) -> some View {
        content
            .background(
                TooltipAnchorProbe(box: anchorBox)
                    .allowsHitTesting(false)
            )
            .onHover { hovering in
                hoverTask?.cancel()
                if hovering {
                    hoverTask = Task { @MainActor in
                        try? await Task.sleep(nanoseconds: 140_000_000)
                        guard !Task.isCancelled else { return }
                        showTooltip = true
                        if let view = anchorBox.view {
                            DashTooltipPresenter.shared.show(
                                ownerID: ownerID,
                                text: text,
                                anchorView: view,
                                edge: edge
                            )
                        }
                    }
                } else {
                    showTooltip = false
                    DashTooltipPresenter.shared.hide(ownerID: ownerID)
                }
            }
            .onChange(of: text) { _, newText in
                guard showTooltip else { return }
                if newText.isEmpty {
                    DashTooltipPresenter.shared.hide(ownerID: ownerID)
                } else if let view = anchorBox.view {
                    DashTooltipPresenter.shared.show(
                        ownerID: ownerID,
                        text: newText,
                        anchorView: view,
                        edge: edge
                    )
                }
            }
            .onDisappear {
                hoverTask?.cancel()
                showTooltip = false
                DashTooltipPresenter.shared.hide(ownerID: ownerID)
            }
    }
}

extension View {
    func dashLiveTooltip(_ text: String, edge: Edge = .top) -> some View {
        modifier(DashLiveTooltipModifier(text: text, edge: edge))
    }
}

// MARK: - Apple TV / Netflix Style Circular Download Control (Details in Live Hover Tooltip Only)

struct CircularDownloadControl: View {
    let state: ActiveDownloadState
    var diameter: CGFloat = 26
    var tint: Color = .accentColor
    var tooltipEdge: Edge = .top
    var onStart: () -> Void
    var onCancel: () -> Void
    var onPlayDownloaded: () -> Void
    var onDelete: () -> Void

    @State private var isSpinning = false

    var body: some View {
        Button {
            switch state.phase {
            case .idle, .failed:
                onStart()
            case .preparing, .downloading:
                onCancel()
            case .completed:
                onPlayDownloaded()
            }
        } label: {
            ZStack {
                switch state.phase {
                case .idle:
                    Circle()
                        .strokeBorder(Color.primary.opacity(0.28), lineWidth: 1.6)
                    Image(systemName: "arrow.down")
                        .font(.system(size: diameter * 0.44, weight: .semibold))
                        .foregroundStyle(.primary)

                case .preparing:
                    Circle()
                        .stroke(Color.primary.opacity(0.18), lineWidth: 2.2)
                    Circle()
                        .trim(from: 0, to: 0.28)
                        .stroke(tint, style: StrokeStyle(lineWidth: 2.2, lineCap: .round))
                        .rotationEffect(.degrees(isSpinning ? 360 : 0))
                        .animation(.linear(duration: 0.9).repeatForever(autoreverses: false), value: isSpinning)
                        .onAppear { isSpinning = true }
                        .onDisappear { isSpinning = false }
                    RoundedRectangle(cornerRadius: 1.5)
                        .fill(tint)
                        .frame(width: diameter * 0.26, height: diameter * 0.26)

                case .downloading(let progress):
                    Circle()
                        .stroke(Color.primary.opacity(0.18), lineWidth: 2.4)
                    Circle()
                        .trim(from: 0, to: max(0.03, min(1.0, progress)))
                        .stroke(tint, style: StrokeStyle(lineWidth: 2.4, lineCap: .round))
                        .rotationEffect(.degrees(-90))
                        .animation(.easeOut(duration: 0.25), value: progress)
                    RoundedRectangle(cornerRadius: 1.5)
                        .fill(tint)
                        .frame(width: diameter * 0.26, height: diameter * 0.26)

                case .completed:
                    Circle()
                        .fill(Color.green.opacity(0.18))
                    Circle()
                        .strokeBorder(Color.green, lineWidth: 1.8)
                    Image(systemName: "checkmark")
                        .font(.system(size: diameter * 0.44, weight: .bold))
                        .foregroundStyle(.green)

                case .failed:
                    Circle()
                        .strokeBorder(Color.orange, lineWidth: 1.8)
                    Image(systemName: "exclamationmark")
                        .font(.system(size: diameter * 0.44, weight: .bold))
                        .foregroundStyle(.orange)
                }
            }
            .frame(width: diameter, height: diameter)
            .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .dashLiveTooltip(state.tooltipText, edge: tooltipEdge)
        .contextMenu {
            switch state.phase {
            case .completed:
                Button("Play Offline") { onPlayDownloaded() }
                Divider()
                Button("Delete Download", role: .destructive) { onDelete() }
            case .preparing, .downloading:
                Button("Cancel Download", role: .destructive) { onCancel() }
            case .idle, .failed:
                Button("Download") { onStart() }
            }
        }
    }
}
