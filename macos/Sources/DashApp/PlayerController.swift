import CMpv
import DashCore
import Foundation
import IOKit.pwr_mgt
import Observation

struct MediaTrackOption: Identifiable, Hashable {
    let id: String
    let label: String
    let language: String
    let trackId: Int
    let isSelected: Bool
    let isForced: Bool
}

enum PlayerPhase: Equatable {
    case idle
    case preparing(String)
    case ready
    case failed(String)
}

private final class DisplaySleepGuard {
    private let lock = NSLock()
    private var assertionID: IOPMAssertionID = 0
    private var active = false

    func setActive(_ shouldPreventSleep: Bool) {
        lock.lock()
        defer { lock.unlock() }
        if shouldPreventSleep && !active {
            var id: IOPMAssertionID = 0
            let status = IOPMAssertionCreateWithName(
                kIOPMAssertionTypePreventUserIdleDisplaySleep as CFString,
                IOPMAssertionLevel(kIOPMAssertionLevelOn),
                "DASH video playback" as CFString,
                &id
            )
            if status == kIOReturnSuccess {
                assertionID = id
                active = true
            }
        } else if !shouldPreventSleep && active {
            IOPMAssertionRelease(assertionID)
            assertionID = 0
            active = false
        }
    }

    deinit {
        lock.lock()
        if active {
            IOPMAssertionRelease(assertionID)
            assertionID = 0
            active = false
        }
        lock.unlock()
    }
}

@MainActor
@Observable
final class PlayerController {
    let mpv = MpvEngine()
    private let torrentServer = TorrentStreamServer()

    var currentRequest: PlayRequest? {
        didSet { updateSleepAssertion() }
    }
    var phase: PlayerPhase = .idle {
        didSet { updateSleepAssertion() }
    }
    var isPlaying = false {
        didSet { updateSleepAssertion() }
    }
    var isBuffering = false {
        didSet { updateSleepAssertion() }
    }
    var currentTimeMs: Int64 = 0
    var durationMs: Int64 = 0
    var bufferedFraction: Double = 0
    var torrentStats: TorrentLiveStats? = nil
    var activeVideoFileName: String? = nil

    var volume: Float = 1.0 {
        didSet {
            mpv.setPropertyDouble("volume", Double(volume * 100.0))
        }
    }
    var isMuted = false {
        didSet {
            mpv.setPropertyFlag("mute", isMuted)
        }
    }
    var playbackRate: Float = 1.0 {
        didSet {
            mpv.setPropertyDouble("speed", Double(playbackRate))
        }
    }

    // Audio & Subtitles
    var audioTracks: [MediaTrackOption] = []
    var embeddedSubtitles: [MediaTrackOption] = []
    var externalSubtitles: [Subtitle] = []
    var loadingSubtitles = false
    var downloadingSubtitleURL: String? = nil
    var subtitleDownloadError: String? = nil
    var selectedExternalSubtitle: Subtitle?
    var subtitleCues: [SubtitleCue] = []
    var activeSubtitleLine: String?
    var subtitleDelayMs: Int64 = 0

    // Callbacks wired by DashViewModel
    var onProgressUpdate: ((PlayRequest, Int64, Int64, Bool) -> Void)?
    var onRequestAutoFallback: ((Source, [Source]) -> Source?)?
    var onSubtitlePreferenceChanged: ((PlayRequest, String?, String?, String?, String?, Int?, Int64?, Bool) -> Void)?
    var onFetchExternalSubtitles: ((Title, Episode?) async -> [Subtitle])?
    var onDownloadSubtitleFile: ((String) async throws -> (localURL: URL, text: String))?
    var onChannelPlaybackStarted: ((PlayRequest) -> Void)?

    private var prepareTask: Task<Void, Never>?
    private var subtitleTask: Task<Void, Never>?
    private var subtitleFetchTask: Task<Void, Never>?
    private var lastRecordedProgressMs: Int64 = 0
    private var triedSources: [Source] = []
    private var autoFallbackEnabled = false
    private var preferredAudioLang = "Auto"
    private var preferredSubtitleLang = "English"
    private var savedResumeForCurrent: Resume?
    private var downloadedExternalSubPath: String?
    private var didApplyInitialTracks = false
    private var didRecordChannelStart = false
    private var ignoreEndFileEvents = false
    private let sleepGuard = DisplaySleepGuard()

    init() {
        wireMpvCallbacks()
    }

    private func updateSleepAssertion() {
        let isPreparing: Bool
        if case .preparing = phase {
            isPreparing = true
        } else {
            isPreparing = false
        }
        let shouldPreventSleep = (currentRequest != nil) && (isPlaying || isBuffering || isPreparing)
        sleepGuard.setActive(shouldPreventSleep)
    }

    private func wireMpvCallbacks() {
        mpv.onTimeUpdate = { [weak self] seconds in
            guard let self, let req = self.currentRequest, seconds.isFinite, seconds >= 0 else { return }
            self.currentTimeMs = Int64(seconds * 1000.0)
            self.updateActiveSubtitleLine()

            if req.title.kind == .live && !self.didRecordChannelStart && self.isPlaying {
                self.didRecordChannelStart = true
                self.onChannelPlaybackStarted?(req)
            }
            if req.title.kind != .live && abs(self.currentTimeMs - self.lastRecordedProgressMs) >= 10_000 {
                self.lastRecordedProgressMs = self.currentTimeMs
                self.onProgressUpdate?(req, self.currentTimeMs, self.durationMs, false)
            }
        }

        mpv.onDurationUpdate = { [weak self] seconds in
            guard let self, seconds.isFinite, seconds > 0 else { return }
            self.durationMs = Int64(seconds * 1000.0)
        }

        mpv.onCacheTimeUpdate = { [weak self] cacheSeconds in
            guard let self, cacheSeconds.isFinite, self.durationMs > 0 else { return }
            let fraction = (cacheSeconds * 1000.0) / Double(self.durationMs)
            self.bufferedFraction = min(max(fraction, 0), 1)
        }

        mpv.onPauseChanged = { [weak self] paused in
            guard let self else { return }
            self.isPlaying = !paused
            if paused, let req = self.currentRequest, self.currentTimeMs >= 1_000 {
                self.onProgressUpdate?(req, self.currentTimeMs, self.durationMs, false)
            }
        }

        mpv.onBufferingChanged = { [weak self] buffering in
            guard let self else { return }
            let isLocalFile = self.currentRequest?.source.url?.hasPrefix("file://") == true
            self.isBuffering = isLocalFile ? false : buffering
        }

        mpv.onTracksChanged = { [weak self] tracks in
            guard let self else { return }
            self.updateTrackOptions(tracks)
            if !self.didApplyInitialTracks && (!self.audioTracks.isEmpty || !self.embeddedSubtitles.isEmpty) {
                self.didApplyInitialTracks = true
                self.applyPreferredTracks(savedResume: self.savedResumeForCurrent)
            }
        }

        mpv.onFileLoaded = { [weak self] in
            guard let self else { return }
            self.phase = .ready
            self.isBuffering = false
            self.isPlaying = true
            self.mpv.setPropertyDouble("volume", Double(self.volume * 100.0))
            self.mpv.setPropertyFlag("mute", self.isMuted)
            self.mpv.setPropertyDouble("speed", Double(self.playbackRate))
            self.mpv.setPropertyDouble("sub-delay", Double(self.subtitleDelayMs) / 1000.0)
            if let path = self.downloadedExternalSubPath, let sub = self.selectedExternalSubtitle {
                self.mpv.command(["sub-add", path, "select", sub.label.isEmpty ? normalizeLanguage(sub.language) : sub.label, sub.language])
                self.mpv.setPropertyFlag("sub-visibility", true)
            }
        }

        mpv.onEndFile = { [weak self] reason, errText in
            guard let self, !self.ignoreEndFileEvents, let req = self.currentRequest else { return }
            // MPV_END_FILE_REASON_EOF == 0, ERROR == 4
            if reason == Int32(MPV_END_FILE_REASON_EOF.rawValue) {
                self.isPlaying = false
                self.onProgressUpdate?(req, self.durationMs, self.durationMs, true)
            } else if reason == Int32(MPV_END_FILE_REASON_ERROR.rawValue) {
                let message = errText.map { "Playback failed (\($0)). Try another source." }
                    ?? "This stream couldn’t be played. Try another source."
                self.handlePlaybackFailure(message, request: req, savedResume: self.savedResumeForCurrent)
            }
        }
    }

    func load(
        request: PlayRequest,
        savedResume: Resume?,
        defaultAudioLanguage: String,
        defaultSubtitleLanguage: String,
        autoFallback: Bool
    ) {
        cleanupCurrentItem(recordProgress: true)

        currentRequest = request
        savedResumeForCurrent = savedResume
        preferredAudioLang = defaultAudioLanguage
        preferredSubtitleLang = defaultSubtitleLanguage
        autoFallbackEnabled = autoFallback
        if triedSources.isEmpty || triedSources.last?.id != request.source.id {
            triedSources.append(request.source)
        }
        didApplyInitialTracks = false
        didRecordChannelStart = false
        lastRecordedProgressMs = request.resumeMs
        currentTimeMs = request.resumeMs
        durationMs = savedResume?.duration ?? 0
        bufferedFraction = 0
        torrentStats = nil
        activeVideoFileName = nil
        audioTracks = []
        embeddedSubtitles = []
        externalSubtitles = request.source.subtitles
        selectedExternalSubtitle = nil
        downloadedExternalSubPath = nil
        downloadingSubtitleURL = nil
        subtitleDownloadError = nil
        subtitleCues = []
        activeSubtitleLine = nil
        subtitleDelayMs = savedResume?.subtitleDelayMs ?? 0
        isBuffering = true
        isPlaying = false

        if request.source.isTorrent, let magnet = request.source.magnet {
            phase = .preparing("Connecting to peers & fetching torrent metadata…")
            prepareTask = Task {
                do {
                    let started = try await torrentServer.start(
                        magnet: magnet,
                        fileIndex: request.source.fileIndex
                    ) { [weak self] stats in
                        self?.torrentStats = stats
                    }
                    guard !Task.isCancelled else { return }
                    activeVideoFileName = started.videoName
                    phase = .preparing("Buffering \(started.videoName)…")

                    ignoreEndFileEvents = false
                    mpv.loadURL(
                        started.streamURL,
                        headers: [:],
                        startSeconds: Double(request.resumeMs) / 1000.0,
                        forceLive: false
                    )
                    loadSubtitlesForRequest(request, savedResume: savedResume)
                } catch is CancellationError {
                    return
                } catch {
                    guard !Task.isCancelled else { return }
                    handlePlaybackFailure(error.localizedDescription, request: request, savedResume: savedResume)
                }
            }
            return
        }

        // Offline local file or direct HTTP / HTTPS / HLS / IPTV stream
        if let rawURL = request.source.url, rawURL.hasPrefix("file://"), let fileURL = URL(string: rawURL) {
            phase = .preparing("Opening downloaded file…")
            bufferedFraction = 1.0
            isBuffering = false
            ignoreEndFileEvents = false
            mpv.loadURL(
                fileURL,
                headers: [:],
                startSeconds: Double(request.resumeMs) / 1000.0,
                forceLive: false
            )
            if request.title.kind != .live {
                loadSubtitlesForRequest(request, savedResume: savedResume)
            }
            return
        }

        phase = .preparing("Connecting to stream…")
        prepareTask = Task {
            do {
                let probed = try await NetworkClient.shared.probeDirectStream(source: request.source)
                guard !Task.isCancelled else { return }

                ignoreEndFileEvents = false
                mpv.loadURL(
                    probed.playbackURL,
                    headers: request.source.headers,
                    startSeconds: Double(request.resumeMs) / 1000.0,
                    forceLive: request.title.kind == .live
                )
                if request.title.kind != .live {
                    loadSubtitlesForRequest(request, savedResume: savedResume)
                }
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled else { return }
                handlePlaybackFailure(error.localizedDescription, request: request, savedResume: savedResume)
            }
        }
    }

    func togglePlayPause() {
        if isPlaying {
            pause()
        } else {
            play()
        }
    }

    func play() {
        mpv.setPropertyFlag("pause", false)
        isPlaying = true
    }

    func pause() {
        mpv.setPropertyFlag("pause", true)
        isPlaying = false
    }

    func seek(toMs targetMs: Int64) {
        let clamped = durationMs > 0 ? min(max(0, targetMs), durationMs) : max(0, targetMs)
        currentTimeMs = clamped
        mpv.command(["seek", String(format: "%.3f", Double(clamped) / 1000.0), "absolute"])
        updateActiveSubtitleLine()
    }

    func seekBy(deltaMs: Int64) {
        let deltaSec = Double(deltaMs) / 1000.0
        mpv.command(["seek", String(format: "%.3f", deltaSec), "relative"])
        currentTimeMs = max(0, currentTimeMs + deltaMs)
        updateActiveSubtitleLine()
    }

    func rewindLive30s() {
        seekBy(deltaMs: -30_000)
    }

    func jumpToLiveEdge() {
        mpv.command(["seek", "100", "absolute-percent"])
    }

    func selectAudioTrack(trackId: Int) {
        mpv.setPropertyString("aid", String(trackId))
    }

    func selectEmbeddedSubtitle(trackId: Int, persist: Bool = true) {
        selectedExternalSubtitle = nil
        downloadedExternalSubPath = nil
        downloadingSubtitleURL = nil
        subtitleDownloadError = nil
        subtitleCues = []
        activeSubtitleLine = nil
        mpv.setPropertyString("sid", String(trackId))
        mpv.setPropertyFlag("sub-visibility", true)
        if persist, let req = currentRequest {
            let opt = embeddedSubtitles.first { $0.trackId == trackId }
            onSubtitlePreferenceChanged?(req, "embedded", nil, opt?.language, opt?.label, trackId, nil, true)
        }
    }

    func applySubtitleStyle(fontSize: Int, bgAlpha: Double) {
        mpv.setPropertyDouble("sub-font-size", Double(fontSize) * 1.9)
        let alpha = min(max(bgAlpha, 0.0), 1.0)
        mpv.setPropertyString("sub-back-color", String(format: "0.0/0.0/0.0/%.2f", alpha))
    }

    func selectExternalSubtitle(_ sub: Subtitle, persist: Bool = true) {
        selectedExternalSubtitle = sub
        downloadingSubtitleURL = sub.url
        subtitleDownloadError = nil
        subtitleTask?.cancel()
        subtitleCues = []
        activeSubtitleLine = nil
        mpv.setPropertyString("sid", "no")

        subtitleTask = Task {
            do {
                guard let downloadFile = onDownloadSubtitleFile else { return }
                let (localURL, text) = try await downloadFile(sub.url)
                guard !Task.isCancelled else { return }
                if selectedExternalSubtitle?.url == sub.url {
                    downloadingSubtitleURL = nil
                    downloadedExternalSubPath = localURL.path
                    // Load downloaded subtitle file straight into libmpv (native ASS/SRT/VTT/RTL + sub-delay sync!)
                    if phase == .ready {
                        mpv.command(["sub-add", localURL.path, "select", sub.label.isEmpty ? normalizeLanguage(sub.language) : sub.label, sub.language])
                        mpv.setPropertyFlag("sub-visibility", true)
                        mpv.setPropertyDouble("sub-delay", Double(subtitleDelayMs) / 1000.0)
                    }
                    subtitleCues = []
                    activeSubtitleLine = nil
                    _ = text
                }
            } catch is CancellationError {
                return
            } catch {
                if !Task.isCancelled && selectedExternalSubtitle?.url == sub.url {
                    downloadingSubtitleURL = nil
                    subtitleDownloadError = "Couldn’t download this subtitle. Try another track."
                    subtitleCues = []
                    activeSubtitleLine = nil
                }
            }
        }
        if persist, let req = currentRequest {
            onSubtitlePreferenceChanged?(req, "external", sub.url, sub.language, sub.label, nil, nil, true)
        }
    }

    func disableSubtitles(persist: Bool = true) {
        subtitleTask?.cancel()
        selectedExternalSubtitle = nil
        downloadedExternalSubPath = nil
        downloadingSubtitleURL = nil
        subtitleDownloadError = nil
        subtitleCues = []
        activeSubtitleLine = nil
        mpv.setPropertyString("sid", "no")
        if persist, let req = currentRequest {
            onSubtitlePreferenceChanged?(req, "off", nil, nil, nil, nil, nil, true)
        }
    }

    func adjustSubtitleDelay(deltaMs: Int64) {
        subtitleDelayMs += deltaMs
        mpv.setPropertyDouble("sub-delay", Double(subtitleDelayMs) / 1000.0)
        updateActiveSubtitleLine()
        if let req = currentRequest {
            onSubtitlePreferenceChanged?(req, nil, nil, nil, nil, nil, subtitleDelayMs, false)
        }
    }

    func resetSubtitleDelay() {
        subtitleDelayMs = 0
        mpv.setPropertyDouble("sub-delay", 0.0)
        updateActiveSubtitleLine()
        if let req = currentRequest {
            onSubtitlePreferenceChanged?(req, nil, nil, nil, nil, nil, 0, false)
        }
    }

    func retry(savedResume: Resume?) {
        guard let req = currentRequest else { return }
        triedSources.removeAll { $0.id == req.source.id }
        load(
            request: PlayRequest(title: req.title, episode: req.episode, source: req.source, resumeMs: currentTimeMs),
            savedResume: savedResume,
            defaultAudioLanguage: preferredAudioLang,
            defaultSubtitleLanguage: preferredSubtitleLang,
            autoFallback: autoFallbackEnabled
        )
    }

    func stop() {
        cleanupCurrentItem(recordProgress: true)
        currentRequest = nil
        savedResumeForCurrent = nil
        triedSources = []
        torrentStats = nil
        activeVideoFileName = nil
        phase = .idle
        isPlaying = false
        isBuffering = false
        currentTimeMs = 0
        durationMs = 0
        bufferedFraction = 0
        activeSubtitleLine = nil
        subtitleCues = []
    }

    // MARK: - Internals

    private func cleanupCurrentItem(recordProgress: Bool) {
        if recordProgress, let req = currentRequest, currentTimeMs >= 1_000 {
            onProgressUpdate?(req, currentTimeMs, durationMs, false)
        }
        ignoreEndFileEvents = true
        prepareTask?.cancel()
        subtitleTask?.cancel()
        subtitleFetchTask?.cancel()
        // Stop torrent HTTP server FIRST so libmpv gets immediate EOF/RST and never hangs inside stop!
        torrentServer.stop()
        mpv.stopPlayback()
    }

    private func updateTrackOptions(_ tracks: [MpvTrackInfo]) {
        audioTracks = tracks.filter { $0.type == "audio" }.enumerated().map { idx, t in
            let base = !t.title.isEmpty
                ? t.title
                : (!t.lang.isEmpty && t.lang != "und" ? normalizeLanguage(t.lang) : "Track \(idx + 1)")
            let chStr: String? = {
                switch t.channels {
                case 1: return "Mono"
                case 2: return "Stereo"
                case 6: return "5.1"
                case 8: return "7.1"
                case 3...16: return "\(t.channels)ch"
                default: return nil
                }
            }()
            let codecStr: String? = t.codec.isEmpty ? nil : t.codec.uppercased()
            let details = [chStr, codecStr].compactMap { $0 }.joined(separator: " ")
            let label = details.isEmpty || base.localizedCaseInsensitiveContains(details) ? base : "\(base) · \(details)"
            return MediaTrackOption(
                id: "a-\(t.id)",
                label: label,
                language: t.lang,
                trackId: t.id,
                isSelected: t.selected,
                isForced: t.forced
            )
        }

        embeddedSubtitles = tracks.filter { $0.type == "sub" }.enumerated().map { idx, t in
            let base = !t.title.isEmpty
                ? t.title
                : (!t.lang.isEmpty && t.lang != "und" ? normalizeLanguage(t.lang) : "Subtitle \(idx + 1)")
            return MediaTrackOption(
                id: "s-\(t.id)",
                label: t.forced && !base.localizedCaseInsensitiveContains("forced") ? "\(base) (Forced)" : base,
                language: t.lang,
                trackId: t.id,
                isSelected: t.selected,
                isForced: t.forced
            )
        }
    }

    private func applyPreferredTracks(savedResume: Resume?) {
        if preferredAudioLang.caseInsensitiveCompare("Auto") != .orderedSame,
           let match = audioTracks.first(where: { languagesMatch($0.language, preferredAudioLang) || languagesMatch($0.label, preferredAudioLang) }) {
            selectAudioTrack(trackId: match.trackId)
        }

        let savedMode = savedResume?.effectiveSubtitleMode
        if savedMode == "off" {
            disableSubtitles(persist: false)
            return
        }
        if savedMode == "embedded" {
            if let tid = savedResume?.subtitleTrackIndex, embeddedSubtitles.contains(where: { $0.trackId == tid }) {
                selectEmbeddedSubtitle(trackId: tid, persist: false)
                return
            }
            if let label = savedResume?.subtitleLabel,
               let match = embeddedSubtitles.first(where: { $0.label.caseInsensitiveCompare(label) == .orderedSame }) {
                selectEmbeddedSubtitle(trackId: match.trackId, persist: false)
                return
            }
        }
        if savedMode == "external", let url = savedResume?.subtitleUrl, !url.isEmpty {
            let sub = Subtitle(url: url, language: savedResume?.subtitleLanguage ?? "", label: savedResume?.subtitleLabel ?? "Saved subtitle")
            selectExternalSubtitle(sub, persist: false)
            return
        }

        if preferredSubtitleLang.caseInsensitiveCompare("Off") != .orderedSame {
            let matches = embeddedSubtitles.filter {
                languagesMatch($0.language, preferredSubtitleLang) || languagesMatch($0.label, preferredSubtitleLang)
            }
            if let best = matches.first(where: { !$0.isForced }) ?? matches.first {
                selectEmbeddedSubtitle(trackId: best.trackId, persist: false)
            } else {
                mpv.setPropertyString("sid", "no")
            }
        } else {
            mpv.setPropertyString("sid", "no")
        }
    }

    private func loadSubtitlesForRequest(_ request: PlayRequest, savedResume: Resume?) {
        subtitleFetchTask?.cancel()
        loadingSubtitles = true
        subtitleFetchTask = Task {
            let fetched = await onFetchExternalSubtitles?(request.title, request.episode) ?? []
            guard !Task.isCancelled else { return }
            var seen = Set(request.source.subtitles.map(\.url))
            externalSubtitles = request.source.subtitles + fetched.filter { seen.insert($0.url).inserted }
            loadingSubtitles = false

            if savedResume?.effectiveSubtitleMode == nil,
               selectedExternalSubtitle == nil,
               !embeddedSubtitles.contains(where: \.isSelected),
               let best = findMatchingExternalSubtitle(externalSubtitles, preferredLanguage: preferredSubtitleLang) {
                selectExternalSubtitle(best, persist: false)
            }
        }
    }

    private func updateActiveSubtitleLine() {
        guard !subtitleCues.isEmpty else {
            activeSubtitleLine = nil
            return
        }
        activeSubtitleLine = activeSubtitleText(cues: subtitleCues, targetMs: currentTimeMs - subtitleDelayMs)
    }

    private func handlePlaybackFailure(_ message: String, request: PlayRequest, savedResume: Resume?) {
        isBuffering = false
        isPlaying = false
        torrentServer.stop()
        if autoFallbackEnabled, let fallback = onRequestAutoFallback?(request.source, triedSources) {
            let nextReq = PlayRequest(title: request.title, episode: request.episode, source: fallback, resumeMs: currentTimeMs)
            load(
                request: nextReq,
                savedResume: savedResume,
                defaultAudioLanguage: preferredAudioLang,
                defaultSubtitleLanguage: preferredSubtitleLang,
                autoFallback: autoFallbackEnabled
            )
            return
        }
        phase = .failed(message)
    }
}
