import AppKit
import DashCore
import SwiftUI

struct PlaybackOverlayView: View {
    @Bindable var model: DashViewModel
    let request: PlayRequest

    @State private var controlsVisible = true
    @State private var hideTimerTask: Task<Void, Never>?
    @State private var isScrubbing = false
    @State private var scrubTargetMs: Int64 = 0

    @State private var showSubtitlesPopover = false
    @State private var showAudioPopover = false
    @State private var showSourcesPopover = false
    @State private var subtitleLangFilter = ""
    @State private var isFullScreen = false
    @State private var isTransitioningFullScreen = false
    @State private var keyMonitor: Any?

    private var controller: PlayerController { model.playerController }

    private var resolvedEpisode: Episode? {
        guard let ep = request.episode else { return nil }
        let resolved = model.resolvedTitle(request.title)
        if let fresh = resolved.episodes.first(where: { $0.id == ep.id }) {
            if !isGenericEpisodeName(fresh.name, number: fresh.number) || isGenericEpisodeName(ep.name, number: ep.number) {
                return fresh
            }
        }
        return ep
    }

    private var nextEpisode: Episode? {
        guard request.title.kind == .series else { return nil }
        let resolved = model.resolvedTitle(request.title)
        return nextEpisodeAfter(resolved.episodes, current: resolvedEpisode ?? request.episode)
    }

    private var isOfflinePlayback: Bool {
        request.source.provider == "Downloaded"
            || (request.source.url?.hasPrefix("file://") == true)
            || model.isDownloaded(title: request.title, episode: request.episode)
    }

    private var showUpNextCard: Bool {
        guard request.title.kind == .series,
              nextEpisode != nil,
              controller.durationMs > 120_000,
              controller.currentTimeMs > 0 else { return false }
        return (controller.durationMs - controller.currentTimeMs) <= 60_000
    }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()

            // Video Layer (embedded libmpv with VideoToolbox hardware acceleration)
            MpvVideoSurface(engine: controller.mpv)
                .ignoresSafeArea()
                .onTapGesture(count: 2) {
                    togglePlayerFullScreen()
                }
                .onTapGesture(count: 1) {
                    revealControls(autoHide: true)
                }

            // Loading / Error / Magnet States
            centerStatusOverlay

            // External Subtitle Rendering
            if let subtitleLine = controller.activeSubtitleLine, !subtitleLine.isEmpty {
                VStack {
                    Spacer()
                    Text(subtitleLine)
                        .font(.system(size: CGFloat(model.subtitleFontSize), weight: .semibold))
                        .foregroundStyle(.white)
                        .multilineTextAlignment(.center)
                        .shadow(color: .black.opacity(0.95), radius: 3, y: 1)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 6)
                        .background(
                            Color.black.opacity(model.subtitleBgAlpha),
                            in: RoundedRectangle(cornerRadius: 8, style: .continuous)
                        )
                        .padding(.horizontal, 48)
                        .padding(.bottom, controlsVisible ? 132 : 34)
                }
                .allowsHitTesting(false)
                .animation(.easeInOut(duration: 0.2), value: controlsVisible)
            }

            // Up Next Card for Series
            if showUpNextCard, let nextEp = nextEpisode {
                VStack {
                    Spacer()
                    HStack {
                        Spacer()
                        upNextCard(episode: nextEp)
                            .padding(.trailing, 28)
                            .padding(.bottom, controlsVisible ? 142 : 36)
                    }
                }
                .transition(.move(edge: .trailing).combined(with: .opacity))
            }

            // HUD Controls
            if controlsVisible || !controller.isPlaying || showSubtitlesPopover || showAudioPopover || showSourcesPopover {
                VStack(spacing: 0) {
                    topBar
                    Spacer()
                    bottomControlBar
                }
                .transition(.opacity.animation(.easeInOut(duration: 0.2)))
            }
        }
        .environment(\.colorScheme, .dark)
        .onContinuousHover { phase in
            switch phase {
            case .active:
                revealControls(autoHide: true)
            case .ended:
                break
            }
        }
        .onAppear {
            syncFullScreenState()
            revealControls(autoHide: true)
            installKeyMonitor()
        }
        .onReceive(NotificationCenter.default.publisher(for: NSWindow.willEnterFullScreenNotification)) { _ in
            isTransitioningFullScreen = true
        }
        .onReceive(NotificationCenter.default.publisher(for: NSWindow.didEnterFullScreenNotification)) { _ in
            isTransitioningFullScreen = false
            isFullScreen = true
        }
        .onReceive(NotificationCenter.default.publisher(for: NSWindow.willExitFullScreenNotification)) { _ in
            isTransitioningFullScreen = true
        }
        .onReceive(NotificationCenter.default.publisher(for: NSWindow.didExitFullScreenNotification)) { _ in
            isTransitioningFullScreen = false
            isFullScreen = false
        }
        .onDisappear {
            hideTimerTask?.cancel()
            removeKeyMonitor()
        }
    }

    private func loadingTooltip(_ status: String) -> String {
        var parts = [status]
        if let stats = controller.torrentStats {
            parts.append("\(stats.seeds) seeds · \(stats.peers) peers · \(stats.formattedSpeed)")
        }
        parts.append("\(request.source.provider) · \(request.source.label)")
        return parts.joined(separator: "\n")
    }

    @ViewBuilder
    private var centerStatusOverlay: some View {
        switch controller.phase {
        case .idle:
            EmptyView()
        case .preparing(let status):
            ProgressView()
                .controlSize(.large)
                .padding(18)
                .background(.ultraThinMaterial, in: Circle())
                .dashLiveTooltip(loadingTooltip(status), edge: .bottom)
        case .ready:
            if controller.isBuffering {
                ProgressView()
                    .controlSize(.large)
                    .padding(18)
                    .background(.ultraThinMaterial, in: Circle())
                    .dashLiveTooltip(loadingTooltip("Buffering…"), edge: .bottom)
            }
        case .failed(let message):
            VStack(spacing: 16) {
                Image(systemName: "exclamationmark.triangle.fill")
                    .font(.system(size: 36))
                    .foregroundStyle(.yellow)
                Text("Playback Error")
                    .font(.title3.weight(.semibold))
                Text(message)
                    .font(.body)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: 440)
                HStack(spacing: 12) {
                    Button("Retry") {
                        controller.retry(savedResume: model.getResume(title: request.title, episode: request.episode))
                    }
                    .buttonStyle(.borderedProminent)

                    Button("Open in External Player") {
                        _ = ExternalPlayerManager.open(source: request.source, preferredName: model.preferredExternalPlayer)
                    }
                    .buttonStyle(.bordered)

                    if !isOfflinePlayback {
                        Button("Choose Source") {
                            let t = request.title
                            let ep = request.episode
                            model.exitPlayback()
                            model.openSourcePicker(for: t, episode: ep)
                        }
                        .buttonStyle(.bordered)
                    }
                }
            }
            .padding(28)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
        }
    }

    private var topBar: some View {
        HStack(spacing: 14) {
            Button {
                model.minimizePlayer()
            } label: {
                Image(systemName: "pip.enter")
                    .frame(width: 30, height: 30)
            }
            .buttonStyle(.plain)
            .background(.ultraThinMaterial, in: Circle())
            .help("Picture in Picture (Esc)")

            Button {
                model.exitPlayback()
            } label: {
                Image(systemName: "xmark")
                    .font(.body.weight(.semibold))
                    .frame(width: 30, height: 30)
            }
            .buttonStyle(.plain)
            .background(.ultraThinMaterial, in: Circle())
            .help("Stop Playback (⌘.)")

            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 8) {
                    if request.title.kind == .live {
                        Text("LIVE")
                            .font(.caption2.weight(.bold))
                            .padding(.horizontal, 6)
                            .padding(.vertical, 2)
                            .background(.red, in: Capsule())
                    }
                    Text(request.episode != nil ? request.title.name : playbackTitle(request: request))
                        .font(.headline)
                        .lineLimit(1)
                    if let year = playbackYear(request: request), request.title.kind != .live {
                        Text(year)
                            .font(.subheadline)
                            .foregroundStyle(.white.opacity(0.68))
                    }
                }
                if let ep = resolvedEpisode {
                    Text(episodeDisplayLine(ep))
                        .font(.subheadline)
                        .foregroundStyle(.white.opacity(0.78))
                        .lineLimit(1)
                } else if request.title.kind == .live, let program = model.currentLiveProgram(for: request.title) {
                    Text(program.title)
                        .font(.subheadline)
                        .foregroundStyle(.white.opacity(0.78))
                        .lineLimit(1)
                }
            }

            Spacer()

            HStack(spacing: 8) {
                if let quality = request.source.qualityLabel {
                    Text(quality)
                        .font(.caption.weight(.bold))
                        .padding(.horizontal, 8)
                        .padding(.vertical, 4)
                        .background(.ultraThinMaterial, in: Capsule())
                }

                Menu {
                    ForEach(ExternalPlayerManager.installedPlayers()) { app in
                        Button("Open in \(app.name)") {
                            _ = ExternalPlayerManager.openInSpecificPlayer(source: request.source, player: app)
                        }
                    }
                    if let urlStr = request.source.url ?? request.source.magnet {
                        Divider()
                        Button("Copy Stream URL") {
                            NSPasteboard.general.clearContents()
                            NSPasteboard.general.setString(urlStr, forType: .string)
                        }
                    }
                } label: {
                    Image(systemName: "arrow.up.forward.app")
                        .frame(width: 30, height: 30)
                        .background(.ultraThinMaterial, in: Circle())
                }
                .menuStyle(.borderlessButton)
                .frame(width: 30, height: 30)
                .help("Open in External Player")

                Button {
                    togglePlayerFullScreen()
                } label: {
                    Image(systemName: isFullScreen ? "arrow.down.right.and.arrow.up.left" : "arrow.up.left.and.arrow.down.right")
                        .frame(width: 30, height: 30)
                }
                .buttonStyle(.plain)
                .background(.ultraThinMaterial, in: Circle())
                .disabled(isTransitioningFullScreen)
                .help(isFullScreen ? "Exit Fullscreen" : "Enter Fullscreen")
            }
        }
        .padding(.horizontal, 24)
        .padding(.top, 34)
        .padding(.bottom, 18)
        .background(
            LinearGradient(colors: [Color.black.opacity(0.84), .clear], startPoint: .top, endPoint: .bottom)
        )
    }

    private var bottomControlBar: some View {
        let displayedPos = isScrubbing ? scrubTargetMs : controller.currentTimeMs
        let duration = max(1, controller.durationMs)
        let remaining = max(0, controller.durationMs - displayedPos)

        return VStack(spacing: 12) {
            if request.title.kind != .live && controller.durationMs > 0 {
                // Apple TV / macOS Scrubber with Buffered Track
                VStack(spacing: 5) {
                    GeometryReader { geo in
                        let fraction = min(max(Double(displayedPos) / Double(duration), 0), 1)
                        ZStack(alignment: .leading) {
                            Capsule()
                                .fill(Color.white.opacity(0.22))
                                .frame(height: isScrubbing ? 7 : 5)

                            Capsule()
                                .fill(Color.white.opacity(0.45))
                                .frame(width: geo.size.width * controller.bufferedFraction, height: isScrubbing ? 7 : 5)

                            Capsule()
                                .fill(Color.white)
                                .frame(width: geo.size.width * fraction, height: isScrubbing ? 7 : 5)

                            Circle()
                                .fill(Color.white)
                                .frame(width: isScrubbing ? 15 : 11, height: isScrubbing ? 15 : 11)
                                .shadow(radius: 4)
                                .offset(x: max(0, min(geo.size.width - 12, geo.size.width * fraction - 6)))
                        }
                        .frame(maxHeight: .infinity)
                        .contentShape(Rectangle())
                        .gesture(
                            DragGesture(minimumDistance: 0)
                                .onChanged { value in
                                    isScrubbing = true
                                    let ratio = min(max(value.location.x / max(1, geo.size.width), 0), 1)
                                    scrubTargetMs = Int64(ratio * Double(controller.durationMs))
                                    revealControls(autoHide: false)
                                }
                                .onEnded { value in
                                    let ratio = min(max(value.location.x / max(1, geo.size.width), 0), 1)
                                    let target = Int64(ratio * Double(controller.durationMs))
                                    controller.seek(toMs: target)
                                    isScrubbing = false
                                    revealControls(autoHide: true)
                                }
                        )
                    }
                    .frame(height: 20)

                    HStack {
                        Text(formatPlaybackTime(millis: displayedPos))
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(.white.opacity(0.86))
                        Spacer()
                        Text("-\(formatPlaybackTime(millis: remaining))")
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(.white.opacity(0.72))
                    }
                }
            }

            HStack(spacing: 16) {
                // Transport Buttons
                if request.title.kind == .live {
                    Button {
                        controller.rewindLive30s()
                    } label: {
                        Image(systemName: "gobackward.30").font(.title3)
                    }
                    .buttonStyle(.plain)
                    .help("Rewind 30s")

                    Button {
                        controller.togglePlayPause()
                    } label: {
                        Image(systemName: controller.isPlaying ? "pause.fill" : "play.fill")
                            .font(.title2)
                            .frame(width: 34, height: 34)
                    }
                    .buttonStyle(.plain)

                    Button {
                        controller.jumpToLiveEdge()
                    } label: {
                        Label("Live", systemImage: "dot.radiowaves.left.and.right")
                            .font(.caption.weight(.semibold))
                            .padding(.horizontal, 8)
                            .padding(.vertical, 4)
                            .background(.red.opacity(0.85), in: Capsule())
                    }
                    .buttonStyle(.plain)

                    Divider().frame(height: 18)

                    Button { _ = model.switchLiveChannel(delta: -1) } label: {
                        Label("CH-", systemImage: "chevron.down")
                            .font(.caption.weight(.semibold))
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)

                    Button { _ = model.switchLiveChannel(delta: 1) } label: {
                        Label("CH+", systemImage: "chevron.up")
                            .font(.caption.weight(.semibold))
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                } else {
                    Button {
                        controller.seekBy(deltaMs: -10_000)
                    } label: {
                        Image(systemName: "gobackward.10").font(.title3)
                    }
                    .buttonStyle(.plain)
                    .help("Skip Back 10s (←)")

                    Button {
                        controller.togglePlayPause()
                    } label: {
                        Image(systemName: controller.isPlaying ? "pause.fill" : "play.fill")
                            .font(.title2)
                            .frame(width: 36, height: 36)
                    }
                    .buttonStyle(.plain)
                    .help("Play / Pause (Space)")

                    Button {
                        controller.seekBy(deltaMs: 30_000)
                    } label: {
                        Image(systemName: "goforward.30").font(.title3)
                    }
                    .buttonStyle(.plain)
                    .help("Skip Forward 30s (→)")

                    if let nextEp = nextEpisode {
                        Button {
                            model.autoPlayNextEpisode(title: request.title, nextEpisode: nextEp)
                        } label: {
                            Label("Next", systemImage: "forward.end.fill")
                                .font(.caption.weight(.semibold))
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                        .help("Play \(episodeShortLabel(nextEp))")
                    }
                }

                Spacer()

                // Volume Control
                HStack(spacing: 8) {
                    Button {
                        controller.isMuted.toggle()
                    } label: {
                        Image(systemName: controller.isMuted || controller.volume == 0 ? "speaker.slash.fill" : "speaker.wave.2.fill")
                            .frame(width: 20)
                    }
                    .buttonStyle(.plain)
                    .help("Mute (M)")

                    Slider(
                        value: Binding(
                            get: { Double(controller.isMuted ? 0 : controller.volume) },
                            set: { newVal in
                                controller.isMuted = (newVal == 0)
                                controller.volume = Float(newVal)
                            }
                        ),
                        in: 0...1
                    )
                    .frame(width: 96)
                    .tint(.white)
                }

                // Track & Source Popovers
                HStack(spacing: 10) {
                    if request.title.kind != .live {
                        Button {
                            showSubtitlesPopover.toggle()
                        } label: {
                            Image(systemName: (controller.selectedExternalSubtitle != nil || controller.embeddedSubtitles.contains(where: \.isSelected)) ? "captions.bubble.fill" : "captions.bubble")
                                .font(.title3)
                        }
                        .buttonStyle(.plain)
                        .help("Subtitles & Timing")
                        .popover(isPresented: $showSubtitlesPopover, arrowEdge: .top) {
                            subtitlesPopover
                        }
                    }

                    Button {
                        showAudioPopover.toggle()
                    } label: {
                        Image(systemName: "waveform")
                            .font(.title3)
                    }
                    .buttonStyle(.plain)
                    .help("Audio Tracks & Speed")
                    .popover(isPresented: $showAudioPopover, arrowEdge: .top) {
                        audioPopover
                    }

                    if request.title.kind != .live && !isOfflinePlayback {
                        Button {
                            showSourcesPopover.toggle()
                        } label: {
                            Image(systemName: "square.stack.3d.up")
                                .font(.title3)
                        }
                        .buttonStyle(.plain)
                        .help("Switch Stream Source")
                        .popover(isPresented: $showSourcesPopover, arrowEdge: .top) {
                            sourcesPopover
                        }
                    }
                }
            }
        }
        .padding(.horizontal, 26)
        .padding(.vertical, 18)
        .background(
            LinearGradient(
                stops: [
                    .init(color: .clear, location: 0),
                    .init(color: Color.black.opacity(0.65), location: 0.35),
                    .init(color: Color.black.opacity(0.92), location: 1)
                ],
                startPoint: .top,
                endPoint: .bottom
            )
        )
    }

    private func upNextCard(episode: Episode) -> some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 3) {
                Text("UP NEXT")
                    .font(.caption2.weight(.bold))
                    .foregroundStyle(.secondary)
                Text(episodeDisplayLine(episode))
                    .font(.subheadline.weight(.semibold))
                    .lineLimit(1)
            }
            Button("Play Next") {
                model.autoPlayNextEpisode(title: request.title, nextEpisode: episode)
            }
            .buttonStyle(.borderedProminent)
            .controlSize(.small)
        }
        .padding(14)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).strokeBorder(.white.opacity(0.18), lineWidth: 1))
        .shadow(radius: 14)
    }

    // MARK: - Popovers

    private var subtitlesPopover: some View {
        let filteredExternal = controller.externalSubtitles.filter {
            subtitleLangFilter.isEmpty ||
                normalizeLanguage($0.language).localizedCaseInsensitiveContains(subtitleLangFilter) ||
                $0.label.localizedCaseInsensitiveContains(subtitleLangFilter)
        }

        return VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("Subtitles")
                    .font(.headline)
                Spacer()
                if controller.loadingSubtitles || controller.downloadingSubtitleURL != nil {
                    ProgressView().controlSize(.small)
                }
            }

            if let subErr = controller.subtitleDownloadError {
                Text(subErr)
                    .font(.caption)
                    .foregroundStyle(.orange)
            }

            // Live Subtitle Sync Bar
            HStack(spacing: 8) {
                Text("Sync:")
                    .font(.caption.weight(.medium))
                    .foregroundStyle(.secondary)
                Button("-0.5s") { controller.adjustSubtitleDelay(deltaMs: -500) }
                    .buttonStyle(.bordered)
                    .controlSize(.mini)
                Text(formatSubtitleDelay(delayMs: controller.subtitleDelayMs))
                    .font(.caption.monospacedDigit().weight(.semibold))
                    .frame(minWidth: 46)
                Button("+0.5s") { controller.adjustSubtitleDelay(deltaMs: 500) }
                    .buttonStyle(.bordered)
                    .controlSize(.mini)
                if controller.subtitleDelayMs != 0 {
                    Button("Reset") { controller.resetSubtitleDelay() }
                        .buttonStyle(.link)
                        .font(.caption)
                }
            }

            TextField("Filter language…", text: $subtitleLangFilter)
                .textFieldStyle(.roundedBorder)
                .controlSize(.small)

            ScrollView {
                VStack(alignment: .leading, spacing: 4) {
                    let isOff = controller.selectedExternalSubtitle == nil && !controller.embeddedSubtitles.contains(where: \.isSelected)
                    popoverRow(title: "Off", subtitle: nil, selected: isOff) {
                        controller.disableSubtitles()
                    }

                    if !controller.embeddedSubtitles.isEmpty {
                        Text("Embedded")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.secondary)
                            .padding(.top, 6)
                        ForEach(controller.embeddedSubtitles) { track in
                            popoverRow(title: track.label, subtitle: track.language.isEmpty ? nil : normalizeLanguage(track.language), selected: track.isSelected) {
                                controller.selectEmbeddedSubtitle(trackId: track.trackId)
                            }
                        }
                    }

                    if !filteredExternal.isEmpty {
                        Text("Add-on Subtitles (\(filteredExternal.count))")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.secondary)
                            .padding(.top, 6)
                        ForEach(filteredExternal.prefix(60)) { sub in
                            let selected = controller.selectedExternalSubtitle?.url == sub.url
                            popoverRow(
                                title: normalizeLanguage(sub.language),
                                subtitle: [sub.label, sub.source].filter { !$0.isEmpty }.joined(separator: " · "),
                                selected: selected
                            ) {
                                controller.selectExternalSubtitle(sub)
                            }
                        }
                    }
                }
            }
            .frame(maxHeight: 280)
        }
        .padding(14)
        .frame(width: 320)
    }

    private var audioPopover: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Audio & Speed")
                .font(.headline)

            if !controller.audioTracks.isEmpty {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Audio Tracks")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    ForEach(controller.audioTracks) { track in
                        popoverRow(title: track.label, subtitle: nil, selected: track.isSelected) {
                            controller.selectAudioTrack(trackId: track.trackId)
                        }
                    }
                }
                Divider()
            }

            if request.title.kind != .live {
                VStack(alignment: .leading, spacing: 6) {
                    Text("Playback Speed")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    HStack(spacing: 6) {
                        ForEach([Float(0.5), 0.75, 1.0, 1.25, 1.5, 2.0], id: \.self) { rate in
                            Button(rate == 1.0 ? "1×" : String(format: "%.2g×", rate)) {
                                controller.playbackRate = rate
                            }
                            .buttonStyle(.bordered)
                            .tint(controller.playbackRate == rate ? .accentColor : nil)
                            .controlSize(.small)
                        }
                    }
                }
            }
        }
        .padding(14)
        .frame(width: 280)
    }

    private var sourcesPopover: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("Switch Source")
                    .font(.headline)
                Spacer()
                if model.loadingPlayerSources {
                    ProgressView().controlSize(.small)
                }
            }

            if model.playerSources.isEmpty && !model.loadingPlayerSources {
                Text("No alternative sources available.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: 6) {
                        ForEach(model.playerSources) { src in
                            let isCurrent = src.matchesSavedSource(request.source)
                            popoverRow(
                                title: [src.qualityLabel, src.label].compactMap { $0 }.joined(separator: " · "),
                                subtitle: [src.provider, src.fileSizeText, src.seedCount.map { "\($0) seeds" }].compactMap { $0 }.joined(separator: " · "),
                                selected: isCurrent
                            ) {
                                showSourcesPopover = false
                                if !isCurrent {
                                    model.switchPlayerSource(src, at: controller.currentTimeMs)
                                }
                            }
                        }
                    }
                }
                .frame(maxHeight: 280)
            }
        }
        .padding(14)
        .frame(width: 340)
    }

    private func popoverRow(title: String, subtitle: String?, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 8) {
                Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(selected ? Color.accentColor : Color.secondary)
                VStack(alignment: .leading, spacing: 1) {
                    Text(title)
                        .font(.subheadline.weight(selected ? .semibold : .regular))
                        .lineLimit(1)
                    if let subtitle, !subtitle.isEmpty {
                        Text(subtitle)
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                }
                Spacer()
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 5)
            .background(selected ? Color.accentColor.opacity(0.14) : Color.clear, in: RoundedRectangle(cornerRadius: 7))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private func installKeyMonitor() {
        removeKeyMonitor()
        keyMonitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { event in
            // Only handle playback keys while the full player overlay is active
            guard model.playback != nil, !model.playerMinimized else { return event }
            // Never intercept shortcuts with Cmd/Ctrl/Option or while typing in a text field
            let blockedMods: NSEvent.ModifierFlags = [.command, .control, .option]
            guard event.modifierFlags.intersection(blockedMods).isEmpty else { return event }
            if let responder = NSApp.keyWindow?.firstResponder,
               responder is NSTextView || responder is NSTextField {
                return event
            }

            switch event.keyCode {
            case 49: // Spacebar -> Play / Pause
                controller.togglePlayPause()
                revealControls(autoHide: true)
                return nil
            case 123: // Left Arrow -> Skip Back 10s
                if request.title.kind == .live {
                    controller.rewindLive30s()
                } else {
                    controller.seekBy(deltaMs: -10_000)
                }
                revealControls(autoHide: true)
                return nil
            case 124: // Right Arrow -> Skip Forward 30s
                if request.title.kind != .live {
                    controller.seekBy(deltaMs: 30_000)
                    revealControls(autoHide: true)
                }
                return nil
            case 126: // Up Arrow -> Volume Up
                controller.isMuted = false
                controller.volume = min(1.0, controller.volume + 0.05)
                revealControls(autoHide: true)
                return nil
            case 125: // Down Arrow -> Volume Down
                controller.volume = max(0.0, controller.volume - 0.05)
                if controller.volume == 0 { controller.isMuted = true }
                revealControls(autoHide: true)
                return nil
            case 53: // Escape -> close popovers, exit fullscreen, or enter PiP
                if showSubtitlesPopover || showAudioPopover || showSourcesPopover {
                    showSubtitlesPopover = false
                    showAudioPopover = false
                    showSourcesPopover = false
                } else if isFullScreen {
                    togglePlayerFullScreen()
                } else {
                    model.minimizePlayer()
                }
                return nil
            default:
                break
            }

            let key = event.charactersIgnoringModifiers?.lowercased()
            if key == "m" {
                controller.isMuted.toggle()
                revealControls(autoHide: true)
                return nil
            }
            if key == "f" {
                togglePlayerFullScreen()
                return nil
            }
            return event
        }
    }

    private func removeKeyMonitor() {
        if let monitor = keyMonitor {
            NSEvent.removeMonitor(monitor)
            keyMonitor = nil
        }
    }

    private func primaryDashWindow() -> NSWindow? {
        if let main = NSApp.mainWindow, !(main is NSPanel) {
            return main
        }
        if let key = NSApp.keyWindow, !(key is NSPanel) {
            return key
        }
        return NSApp.windows.first(where: { $0.canBecomeMain && !($0 is NSPanel) && $0.isVisible })
    }

    private func syncFullScreenState() {
        isFullScreen = primaryDashWindow()?.styleMask.contains(.fullScreen) ?? false
    }

    private func togglePlayerFullScreen() {
        guard !isTransitioningFullScreen, let window = primaryDashWindow() else { return }
        isTransitioningFullScreen = true
        window.toggleFullScreen(nil)
        // Safety fallback in case macOS cancels a fullscreen transition
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.2) {
            if isTransitioningFullScreen {
                isTransitioningFullScreen = false
                syncFullScreenState()
            }
        }
    }

    private func revealControls(autoHide: Bool) {
        controlsVisible = true
        hideTimerTask?.cancel()
        guard autoHide else { return }
        hideTimerTask = Task {
            try? await Task.sleep(nanoseconds: 3_500_000_000)
            guard !Task.isCancelled else { return }
            if controller.isPlaying && !isScrubbing && !showSubtitlesPopover && !showAudioPopover && !showSourcesPopover {
                withAnimation(.easeInOut(duration: 0.25)) {
                    controlsVisible = false
                }
            }
        }
    }
}

// MARK: - Floating Picture-in-Picture (PiP) Window & View

private final class DashPiPPanel: NSPanel {
    override var canBecomeKey: Bool { false }
    override var canBecomeMain: Bool { false }
}

@MainActor
final class DashPiPController {
    static let shared = DashPiPController()

    private var panel: DashPiPPanel?
    private var hostingView: NSHostingView<PiPPlayerView>?
    private var lastFrame: NSRect?
    private var activePlaybackKey: String?

    func sync(model: DashViewModel) {
        guard let request = model.playback, model.playerMinimized else {
            hide()
            return
        }
        show(model: model, request: request)
    }

    private func show(model: DashViewModel, request: PlayRequest) {
        let key = "\(request.title.key)#\(request.episode?.id ?? "")#\(request.source.id)"
        if let panel, let hostingView {
            if activePlaybackKey != key {
                hostingView.rootView = PiPPlayerView(model: model, request: request)
                activePlaybackKey = key
            }
            if !panel.isVisible {
                if let saved = lastFrame {
                    panel.setFrame(saved, display: true)
                }
                panel.orderFrontRegardless()
            }
            return
        }

        let defaultSize = NSSize(width: 400, height: 225)
        let screenFrame = (NSApp.mainWindow?.screen ?? NSScreen.main)?.visibleFrame
            ?? NSRect(x: 0, y: 0, width: 1440, height: 900)
        let initialFrame = lastFrame ?? NSRect(
            x: screenFrame.maxX - defaultSize.width - 24,
            y: screenFrame.minY + 24,
            width: defaultSize.width,
            height: defaultSize.height
        )

        // Using .titled + .fullSizeContentView with hidden titlebar & buttons gives native
        // macOS hardware-composited rounded corners (clipping NSOpenGLView cleanly!),
        // native drag-resizing on all edges, and a native floating shadow.
        let panel = DashPiPPanel(
            contentRect: initialFrame,
            styleMask: [.titled, .resizable, .fullSizeContentView, .nonactivatingPanel],
            backing: .buffered,
            defer: false
        )
        panel.titleVisibility = .hidden
        panel.titlebarAppearsTransparent = true
        panel.standardWindowButton(.closeButton)?.isHidden = true
        panel.standardWindowButton(.miniaturizeButton)?.isHidden = true
        panel.standardWindowButton(.zoomButton)?.isHidden = true
        panel.isFloatingPanel = true
        panel.level = .floating
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        panel.isMovableByWindowBackground = true
        panel.backgroundColor = .black
        panel.hasShadow = true
        panel.hidesOnDeactivate = false
        panel.aspectRatio = NSSize(width: 16, height: 9)
        panel.minSize = NSSize(width: 280, height: 158)
        panel.maxSize = NSSize(width: 720, height: 405)

        let rootView = PiPPlayerView(model: model, request: request)
        let hosting = NSHostingView(rootView: rootView)
        hosting.frame = NSRect(origin: .zero, size: initialFrame.size)
        hosting.autoresizingMask = [.width, .height]
        panel.contentView = hosting

        self.panel = panel
        self.hostingView = hosting
        self.activePlaybackKey = key
        panel.orderFrontRegardless()
    }

    func hide() {
        guard let panel else { return }
        lastFrame = panel.frame
        panel.orderOut(nil)
        // Clear contentView so MpvVideoSurface dismantles cleanly before full player attaches
        panel.contentView = nil
        self.hostingView = nil
        self.panel = nil
        self.activePlaybackKey = nil
    }
}

struct PiPPlayerView: View {
    @Bindable var model: DashViewModel
    let request: PlayRequest

    @State private var isHovering = false
    private var controller: PlayerController { model.playerController }

    private var progressFraction: Double {
        guard request.title.kind != .live, controller.durationMs > 0 else { return 0 }
        return min(max(Double(controller.currentTimeMs) / Double(controller.durationMs), 0), 1)
    }

    var body: some View {
        ZStack {
            Color.black

            // Live video playback for movies, TV shows, downloaded files, and Live TV
            MpvVideoSurface(engine: controller.mpv, onDoubleClick: expandToMainWindow)

            // Buffering / Preparing indicator
            if case .preparing = controller.phase {
                ProgressView()
                    .controlSize(.small)
                    .padding(10)
                    .background(Color.black.opacity(0.65), in: Circle())
            } else if controller.isBuffering {
                ProgressView()
                    .controlSize(.small)
                    .padding(10)
                    .background(Color.black.opacity(0.65), in: Circle())
            }

            // Hover-only Apple TV / Safari style PiP HUD
            if isHovering || !controller.isPlaying {
                ZStack {
                    VStack(spacing: 0) {
                        LinearGradient(
                            colors: [Color.black.opacity(0.72), .clear],
                            startPoint: .top,
                            endPoint: .bottom
                        )
                        .frame(height: 54)
                        Spacer()
                        LinearGradient(
                            colors: [.clear, Color.black.opacity(0.80)],
                            startPoint: .top,
                            endPoint: .bottom
                        )
                        .frame(height: 60)
                    }
                    .allowsHitTesting(false)

                    // Top bar: Close & Return to Full Player
                    VStack {
                        HStack {
                            Button {
                                model.exitPlayback()
                            } label: {
                                Image(systemName: "xmark")
                                    .font(.system(size: 11, weight: .bold))
                                    .foregroundStyle(.white)
                                    .frame(width: 26, height: 26)
                                    .background(Color.black.opacity(0.62), in: Circle())
                            }
                            .buttonStyle(.plain)
                            .dashLiveTooltip("Stop Playback", edge: .bottom)

                            Spacer()

                            Button {
                                expandToMainWindow()
                            } label: {
                                Image(systemName: "pip.exit")
                                    .font(.system(size: 11, weight: .bold))
                                    .foregroundStyle(.white)
                                    .frame(width: 26, height: 26)
                                    .background(Color.black.opacity(0.62), in: Circle())
                            }
                            .buttonStyle(.plain)
                            .dashLiveTooltip("Return to Full Player", edge: .bottom)
                        }
                        .padding(10)

                        Spacer()
                    }

                    // Center transport controls
                    HStack(spacing: 20) {
                        if request.title.kind != .live {
                            Button {
                                controller.seekBy(deltaMs: -10_000)
                            } label: {
                                Image(systemName: "gobackward.10")
                                    .font(.system(size: 17, weight: .semibold))
                                    .foregroundStyle(.white)
                                    .frame(width: 34, height: 34)
                                    .background(Color.black.opacity(0.55), in: Circle())
                            }
                            .buttonStyle(.plain)
                        }

                        Button {
                            controller.togglePlayPause()
                        } label: {
                            Image(systemName: controller.isPlaying ? "pause.fill" : "play.fill")
                                .font(.system(size: 20, weight: .bold))
                                .foregroundStyle(.white)
                                .frame(width: 44, height: 44)
                                .background(Color.black.opacity(0.65), in: Circle())
                        }
                        .buttonStyle(.plain)

                        if request.title.kind != .live {
                            Button {
                                controller.seekBy(deltaMs: 10_000)
                            } label: {
                                Image(systemName: "goforward.10")
                                    .font(.system(size: 17, weight: .semibold))
                                    .foregroundStyle(.white)
                                    .frame(width: 34, height: 34)
                                    .background(Color.black.opacity(0.55), in: Circle())
                            }
                            .buttonStyle(.plain)
                        }
                    }

                    // Bottom title + progress bar
                    VStack(spacing: 6) {
                        Spacer()
                        HStack(spacing: 6) {
                            if request.title.kind == .live {
                                Text("LIVE")
                                    .font(.system(size: 9, weight: .bold))
                                    .padding(.horizontal, 5)
                                    .padding(.vertical, 1.5)
                                    .background(.red, in: Capsule())
                            }
                            Text(pipSubtitle)
                                .font(.caption.weight(.medium))
                                .foregroundStyle(.white.opacity(0.92))
                                .lineLimit(1)
                            Spacer()
                            if request.title.kind != .live && controller.durationMs > 0 {
                                Text("-\(formatPlaybackTime(millis: max(0, controller.durationMs - controller.currentTimeMs)))")
                                    .font(.caption2.monospacedDigit())
                                    .foregroundStyle(.white.opacity(0.76))
                            }
                        }
                        .padding(.horizontal, 12)

                        if request.title.kind != .live && controller.durationMs > 0 {
                            GeometryReader { geo in
                                ZStack(alignment: .leading) {
                                    Capsule()
                                        .fill(Color.white.opacity(0.26))
                                    Capsule()
                                        .fill(Color.white)
                                        .frame(width: geo.size.width * progressFraction)
                                }
                            }
                            .frame(height: 3)
                            .padding(.horizontal, 12)
                        }
                    }
                    .padding(.bottom, 10)
                    .allowsHitTesting(false)
                }
                .transition(.opacity.animation(.easeInOut(duration: 0.14)))
            }
        }
        .environment(\.colorScheme, .dark)
        .onHover { hovering in
            withAnimation(.easeInOut(duration: 0.14)) {
                isHovering = hovering
            }
        }
    }

    private var pipSubtitle: String {
        if let ep = request.episode {
            let resolved = model.resolvedTitle(request.title).episodes.first(where: { $0.id == ep.id }) ?? ep
            return "\(request.title.name) · \(episodeDisplayLine(resolved))"
        }
        return request.title.name
    }

    private func expandToMainWindow() {
        model.expandPlayer()
        NSApp.activate(ignoringOtherApps: true)
        if let main = NSApp.windows.first(where: { $0.canBecomeMain && !($0 is NSPanel) }) {
            main.makeKeyAndOrderFront(nil)
        }
    }
}
