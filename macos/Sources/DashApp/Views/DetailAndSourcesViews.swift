import AppKit
import DashCore
import SwiftUI

struct TitleDetailView: View {
    @Bindable var model: DashViewModel
    let initialTitle: Title

    @State private var selectedSeason: Int? = nil

    private var title: Title {
        model.resolvedTitle(initialTitle)
    }

    private var seasons: [Int?] {
        let grouped = Dictionary(grouping: title.episodes, by: \.season)
        return grouped.keys.sorted { lhs, rhs in
            let l = lhs ?? Int.max
            let r = rhs ?? Int.max
            if l == 0 && r != 0 { return false }
            if r == 0 && l != 0 { return true }
            return l < r
        }
    }

    private var activeSeason: Int? {
        if let selectedSeason, seasons.contains(selectedSeason) { return selectedSeason }
        return seasons.first ?? nil
    }

    private var visibleEpisodes: [Episode] {
        guard title.kind == .series else { return [] }
        return title.episodes
            .filter { $0.season == activeSeason }
            .sorted { ($0.number ?? Int.max) < ($1.number ?? Int.max) }
    }

    private var primaryEpisode: Episode? {
        model.preferredDefaultEpisode(for: title)
    }

    var body: some View {
        let isFav = model.isFavorite(title)
        let latest = model.latestTitleProgress(for: title)
        let isLoading = model.loadingDetailsKey == title.key

        ScrollView {
            VStack(alignment: .leading, spacing: 28) {
                heroHeader(isFav: isFav, latest: latest, isLoading: isLoading)

                if title.kind == .series {
                    episodesSection(isLoading: isLoading)
                }
            }
            .padding(.bottom, model.playerMinimized ? 120 : 44)
        }
        .navigationTitle(title.name)
        .onAppear {
            if model.expandedTitles[initialTitle.key] == nil {
                model.loadDetails(for: initialTitle)
            }
            if selectedSeason == nil {
                selectedSeason = primaryEpisode?.season ?? seasons.first ?? nil
            }
        }
        .onChange(of: title.episodes.count) { _, _ in
            if selectedSeason == nil {
                selectedSeason = primaryEpisode?.season ?? seasons.first ?? nil
            }
        }
    }

    private func heroHeader(isFav: Bool, latest: Resume?, isLoading: Bool) -> some View {
        let backdropURL = title.backdrop.isEmpty ? title.poster : title.backdrop

        return ZStack(alignment: .bottomLeading) {
            DashPrismBackground()
                .overlay {
                    DashArtwork(url: backdropURL, allowHttp: title.allowHttp, contentMode: .fill, alignment: .center)
                }
                .clipped()

            LinearGradient(
                stops: [
                    .init(color: Color.black.opacity(0.86), location: 0.0),
                    .init(color: Color.black.opacity(0.68), location: 0.45),
                    .init(color: Color.black.opacity(0.28), location: 1.0)
                ],
                startPoint: .leading,
                endPoint: .trailing
            )
            LinearGradient(
                colors: [.clear, Color.black.opacity(0.88)],
                startPoint: .top,
                endPoint: .bottom
            )

            HStack(alignment: .bottom, spacing: 24) {
                if !title.poster.isEmpty {
                    DashArtwork(url: title.poster, allowHttp: title.allowHttp, contentMode: .fill)
                        .frame(width: 164, height: 244)
                        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                        .overlay(
                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                .strokeBorder(.white.opacity(0.18), lineWidth: 1)
                        )
                        .shadow(color: .black.opacity(0.45), radius: 16, y: 8)
                }

                VStack(alignment: .leading, spacing: 12) {
                    if !title.logo.isEmpty {
                        DashArtwork(url: title.logo, allowHttp: title.allowHttp, contentMode: .fit, alignment: .leading)
                            .frame(maxWidth: 360, maxHeight: 72, alignment: .leading)
                    } else {
                        Text(title.name)
                            .font(.system(size: 34, weight: .bold, design: .rounded))
                            .foregroundStyle(.white)
                    }

                    HStack(spacing: 8) {
                        Text(title.kind.singularLabel)
                            .font(.caption.weight(.semibold))
                            .padding(.horizontal, 8)
                            .padding(.vertical, 3)
                            .background(.ultraThinMaterial, in: Capsule())

                        let meta = ([title.year, title.runtime] + title.allGenres.prefix(3))
                            .filter { !$0.isEmpty }
                            .joined(separator: "  ·  ")
                        if !meta.isEmpty {
                            Text(meta)
                                .font(.subheadline)
                                .foregroundStyle(.white.opacity(0.84))
                        }

                        if isLoading {
                            ProgressView().controlSize(.mini)
                        }
                    }

                    if !title.description.isEmpty {
                        Text(title.description)
                            .font(.body)
                            .foregroundStyle(.white.opacity(0.88))
                            .lineLimit(4)
                            .frame(maxWidth: 680, alignment: .leading)
                    }

                    if !title.cast.isEmpty {
                        Text("Cast: \(title.cast.joined(separator: ", "))")
                            .font(.caption)
                            .foregroundStyle(.white.opacity(0.68))
                            .lineLimit(1)
                    }

                    HStack(spacing: 10) {
                        let targetEpisode = primaryEpisode
                        let epResume = model.getResume(title: title, episode: targetEpisode)
                        let playLabel: String = {
                            if let epResume, epResume.canResume {
                                if let ep = targetEpisode {
                                    return "Resume \(episodeShortLabel(ep))"
                                }
                                return "Resume"
                            }
                            if let ep = targetEpisode {
                                return "Play \(episodeShortLabel(ep))"
                            }
                            return "Watch"
                        }()

                        let dlState = model.downloadManager.state(for: title, episode: targetEpisode)
                        let isTargetDownloaded = (dlState.phase == .completed)

                        Button {
                            model.playOrPickSources(title: title, episode: targetEpisode)
                        } label: {
                            Label(playLabel, systemImage: "play.fill")
                                .font(.body.weight(.semibold))
                                .padding(.horizontal, 8)
                                .padding(.vertical, 3)
                        }
                        .buttonStyle(.borderedProminent)
                        .controlSize(.large)
                        .tint(.white)
                        .foregroundStyle(.black)

                        if !isTargetDownloaded {
                            Button {
                                model.openSourcePicker(for: title, episode: targetEpisode)
                            } label: {
                                Label("Choose Source", systemImage: "square.stack.3d.up")
                            }
                            .buttonStyle(.bordered)
                            .controlSize(.large)
                            .tint(.white)
                        }

                        if epResume?.canResume == true {
                            Button {
                                model.playOrPickSources(title: title, episode: targetEpisode, fromBeginning: true)
                            } label: {
                                Label("Start Over", systemImage: "arrow.counterclockwise")
                            }
                            .buttonStyle(.bordered)
                            .controlSize(.large)
                            .tint(.white)
                        }

                        Button {
                            model.toggleFavorite(title)
                        } label: {
                            Label(isFav ? "Favorited" : "Favorite", systemImage: isFav ? "heart.fill" : "heart")
                                .foregroundStyle(isFav ? .pink : .white)
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.large)
                        .tint(.white)

                        // Movie / Primary Episode Download control (details on hover tooltip only)
                        CircularDownloadControl(
                            state: dlState,
                            diameter: 32,
                            tint: .white,
                            onStart: { model.downloadOrPickSource(title: title, episode: targetEpisode) },
                            onCancel: { model.downloadManager.cancelDownload(title: title, episode: targetEpisode) },
                            onPlayDownloaded: { model.playOrPickSources(title: title, episode: targetEpisode) },
                            onDelete: { model.downloadManager.deleteCompleted(title: title, episode: targetEpisode) }
                        )
                        .padding(.leading, 2)

                        if title.kind == .movie {
                            let watched = latest?.isWatched == true
                            Button {
                                if watched {
                                    model.markUnwatched(title: title)
                                } else {
                                    model.markWatched(title: title)
                                }
                            } label: {
                                Image(systemName: watched ? "checkmark.circle.fill" : "checkmark.circle")
                            }
                            .buttonStyle(.bordered)
                            .controlSize(.large)
                            .tint(.white)
                            .help(watched ? "Mark as Unwatched" : "Mark as Watched")
                        }
                    }
                    .padding(.top, 4)
                }
                Spacer(minLength: 0)
            }
            .environment(\.colorScheme, .dark)
            .padding(28)
        }
        .frame(minHeight: 360)
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .strokeBorder(Color.primary.opacity(0.12), lineWidth: 1)
        )
        .padding(.horizontal, 28)
        .padding(.top, 12)
    }

    private func episodesSection(isLoading: Bool) -> some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack {
                Text("Episodes")
                    .font(.system(size: 22, weight: .bold))
                Spacer()
                if seasons.count > 1 {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(seasons, id: \.self) { season in
                                FilterChip(title: seasonLabel(season), isSelected: activeSeason == season) {
                                    selectedSeason = season
                                }
                            }
                        }
                    }
                } else if let only = seasons.first {
                    Text(seasonLabel(only))
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
            }
            .padding(.horizontal, 28)

            if visibleEpisodes.isEmpty {
                if isLoading {
                    HStack(spacing: 10) {
                        ProgressView().controlSize(.small)
                        Text("Loading episodes…").foregroundStyle(.secondary)
                    }
                    .padding(.horizontal, 28)
                } else {
                    Text("No episodes available from installed metadata add-ons.")
                        .foregroundStyle(.secondary)
                        .padding(.horizontal, 28)
                }
            } else {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 270, maximum: 340), spacing: 16)], spacing: 16) {
                    ForEach(visibleEpisodes) { episode in
                        EpisodeCardView(model: model, title: title, episode: episode)
                    }
                }
                .padding(.horizontal, 28)
            }
        }
    }
}

private struct EpisodeCardView: View {
    @Bindable var model: DashViewModel
    let title: Title
    let episode: Episode

    @State private var isHovering = false

    var body: some View {
        let resume = model.getResume(title: title, episode: episode)
        let thumbURL = episode.thumbnail.isEmpty ? (title.backdrop.isEmpty ? title.poster : title.backdrop) : episode.thumbnail
        let dlState = model.downloadManager.state(for: title, episode: episode)

        VStack(alignment: .leading, spacing: 8) {
            DashPrismBackground()
                .overlay {
                    DashArtwork(url: thumbURL, allowHttp: title.allowHttp)
                }
                .overlay {
                    LinearGradient(colors: [.clear, .black.opacity(0.75)], startPoint: .center, endPoint: .bottom)
                }
                .overlay {
                    if isHovering {
                        Color.black.opacity(0.28)
                            .overlay {
                                Image(systemName: "play.circle.fill")
                                    .font(.system(size: 38))
                                    .foregroundStyle(.white.opacity(0.95))
                                    .shadow(radius: 6)
                            }
                            .transition(.opacity.animation(.easeInOut(duration: 0.14)))
                    }
                }
                .overlay(alignment: .topTrailing) {
                    CircularDownloadControl(
                        state: dlState,
                        diameter: 28,
                        tint: .white,
                        tooltipEdge: .bottom,
                        onStart: { model.downloadOrPickSource(title: title, episode: episode) },
                        onCancel: { model.downloadManager.cancelDownload(title: title, episode: episode) },
                        onPlayDownloaded: { model.playOrPickSources(title: title, episode: episode) },
                        onDelete: { model.downloadManager.deleteCompleted(title: title, episode: episode) }
                    )
                    .padding(4)
                    .background(.ultraThinMaterial, in: Circle())
                    .environment(\.colorScheme, .dark)
                    .padding(8)
                }
                .overlay(alignment: .bottomLeading) {
                    VStack(alignment: .leading, spacing: 5) {
                        HStack {
                            Text(episodeShortLabel(episode))
                                .font(.caption.weight(.bold))
                                .padding(.horizontal, 7)
                                .padding(.vertical, 2)
                                .background(.ultraThinMaterial, in: Capsule())

                            Spacer()

                            if resume?.isWatched == true {
                                Label("Watched", systemImage: "checkmark.circle.fill")
                                    .font(.caption2.weight(.semibold))
                                    .padding(.horizontal, 7)
                                    .padding(.vertical, 2)
                                    .background(.ultraThinMaterial, in: Capsule())
                            }
                        }
                        .foregroundStyle(.white)

                        if let resume, resume.canResume, resume.progressFraction > 0 {
                            GeometryReader { geo in
                                ZStack(alignment: .leading) {
                                    Capsule().fill(.white.opacity(0.28))
                                    Capsule().fill(.white)
                                        .frame(width: geo.size.width * resume.progressFraction)
                                }
                            }
                            .frame(height: 3.5)
                        }
                    }
                    .environment(\.colorScheme, .dark)
                    .padding(10)
                }
                .frame(height: 152)
                .clipShape(RoundedRectangle(cornerRadius: 11, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 11, style: .continuous)
                        .strokeBorder(Color.primary.opacity(isHovering ? 0.20 : 0.10), lineWidth: 1)
                )

            VStack(alignment: .leading, spacing: 3) {
                Text(episode.name)
                    .font(.subheadline.weight(.semibold))
                    .lineLimit(1)
                if !episode.overview.isEmpty {
                    Text(episode.overview)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(2)
                } else if let resume, resume.canResume {
                    Text(resumeCaption(resume))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                } else if !episode.year.isEmpty {
                    Text(episode.year)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
        }
        .contentShape(Rectangle())
        .onHover { isHovering = $0 }
        .onTapGesture {
            model.playOrPickSources(title: title, episode: episode)
        }
        .contextMenu {
            Button("Play Episode") {
                model.playOrPickSources(title: title, episode: episode)
            }
            if dlState.phase != .completed {
                Button("Choose Source…") {
                    model.openSourcePicker(for: title, episode: episode)
                }
            }
            Divider()
            let watched = resume?.isWatched == true
            Button(watched ? "Mark as Unwatched" : "Mark as Watched") {
                if watched {
                    model.markUnwatched(title: title, episode: episode)
                } else {
                    model.markWatched(title: title, episode: episode)
                }
            }
        }
    }
}

// MARK: - Source Picker Modal Sheet

struct SourcePickerSheet: View {
    @Bindable var model: DashViewModel
    let title: Title
    let episode: Episode?

    @Environment(\.dismiss) private var dismiss
    @State private var selectedProvider: String? = nil
    @State private var qualityFilter: String? = nil
    @State private var ccOnly = false
    @State private var sortMode: SourceSortMode = .best

    private var providers: [(name: String, count: Int)] {
        var order: [String] = []
        var counts: [String: Int] = [:]
        for src in model.discoveredSources {
            if counts[src.provider] == nil { order.append(src.provider) }
            counts[src.provider, default: 0] += 1
        }
        return order.map { ($0, counts[$0] ?? 0) }
    }

    private var availableQualities: [String] {
        let standard = ["4K", "1440p", "1080p", "720p", "480p"]
        let present = Set(model.discoveredSources.compactMap(\.qualityLabel))
        return standard.filter { q in present.contains(where: { $0.caseInsensitiveCompare(q) == .orderedSame }) }
    }

    private var filteredSources: [Source] {
        filterAndSortSources(
            model.discoveredSources,
            providerFilter: selectedProvider,
            qualityFilter: qualityFilter,
            ccOnly: ccOnly,
            sortMode: sortMode
        )
    }

    var body: some View {
        let savedSource = model.savedPlayableSource(title: title, episode: episode)

        VStack(spacing: 0) {
            // Sheet Header
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title.name)
                        .font(.headline)
                        .lineLimit(1)
                    if let episode {
                        Text(episodeDisplayLine(episode))
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    } else {
                        Text("Choose a streaming source")
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                    }
                }
                Spacer()
                if model.findingSources {
                    ProgressView()
                        .controlSize(.small)
                }
                Button {
                    model.refreshSourcesInPicker()
                } label: {
                    Label("Refresh", systemImage: "arrow.clockwise")
                }
                .disabled(model.findingSources)

                Button("Done") {
                    dismiss()
                }
                .keyboardShortcut(.cancelAction)
            }
            .padding(18)

            if model.findingSources, let progress = model.sourceDiscoveryProgress {
                ProgressView(value: progress)
                    .progressViewStyle(.linear)
                    .padding(.horizontal, 18)
                    .padding(.bottom, 8)
            }

            // Filter & Sort Toolbar
            if !model.discoveredSources.isEmpty {
                VStack(alignment: .leading, spacing: 10) {
                    if providers.count > 1 {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 8) {
                                FilterChip(title: "All (\(model.discoveredSources.count))", isSelected: selectedProvider == nil) {
                                    selectedProvider = nil
                                }
                                ForEach(providers, id: \.name) { provider in
                                    FilterChip(title: "\(provider.name) (\(provider.count))", isSelected: selectedProvider == provider.name) {
                                        selectedProvider = provider.name
                                    }
                                }
                            }
                        }
                    }

                    HStack(spacing: 8) {
                        if !availableQualities.isEmpty {
                            FilterChip(title: "Any Quality", isSelected: qualityFilter == nil) {
                                qualityFilter = nil
                            }
                            ForEach(availableQualities, id: \.self) { q in
                                FilterChip(title: q, isSelected: qualityFilter == q) {
                                    qualityFilter = (qualityFilter == q) ? nil : q
                                }
                            }
                        }

                        FilterChip(title: "CC", isSelected: ccOnly) {
                            ccOnly.toggle()
                        }

                        Spacer(minLength: 12)

                        HStack(spacing: 8) {
                            Text("Sort")
                                .font(.caption.weight(.medium))
                                .foregroundStyle(.secondary)
                                .fixedSize()

                            Picker("Sort", selection: $sortMode) {
                                ForEach(SourceSortMode.allCases, id: \.self) { mode in
                                    Text(mode.label).tag(mode)
                                }
                            }
                            .pickerStyle(.segmented)
                            .labelsHidden()
                            .frame(width: 174)
                        }
                    }
                }
                .padding(.horizontal, 18)
                .padding(.bottom, 12)
            }

            Divider()

            // Source List
            if let error = model.sourceDiscoveryError, model.discoveredSources.isEmpty {
                ContentUnavailableView {
                    Label("Couldn’t Load Sources", systemImage: "exclamationmark.triangle")
                } description: {
                    Text(error)
                } actions: {
                    Button("Try Again") { model.refreshSourcesInPicker() }
                        .buttonStyle(.borderedProminent)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else if model.discoveredSources.isEmpty && !model.findingSources {
                let hasStreamProvider = model.hasStreamAddon(for: title, episode: episode)
                ContentUnavailableView {
                    Label(
                        hasStreamProvider ? "No Streams Found" : "No Stream Add-ons Installed",
                        systemImage: hasStreamProvider ? "film.stack" : "puzzlepiece.extension"
                    )
                } description: {
                    if hasStreamProvider {
                        Text("Your enabled stream add-ons didn’t return any sources for this \(episode != nil ? "episode" : "title"). Try refreshing or picking another episode.")
                    } else {
                        Text("Cinemeta provides metadata only. Install a Stremio stream add-on in Settings → Add-ons to play this title.")
                    }
                } actions: {
                    if hasStreamProvider {
                        Button("Try Again") {
                            model.refreshSourcesInPicker()
                        }
                        .buttonStyle(.borderedProminent)
                    }
                    Button("Open Add-on Settings") {
                        dismiss()
                        model.selectedSettingsSection = .addons
                        model.navigate(to: .settings)
                    }
                    .buttonStyle(.bordered)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else if filteredSources.isEmpty && !model.findingSources {
                ContentUnavailableView(
                    "No Matching Sources",
                    systemImage: "line.3.horizontal.decrease.circle",
                    description: Text("Try clearing the quality or caption filters.")
                )
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                ScrollView {
                    LazyVStack(spacing: 10) {
                        if !model.p2p && filteredSources.contains(where: \.isTorrent) {
                            HStack(spacing: 10) {
                                Image(systemName: "info.circle.fill")
                                    .foregroundStyle(.orange)
                                Text("Torrent playback (P2P) is currently disabled. Enable it to open magnet sources.")
                                    .font(.caption)
                                Spacer()
                                Button("Enable P2P") {
                                    model.p2p = true
                                    model.savePreferences()
                                }
                                .buttonStyle(.borderedProminent)
                                .controlSize(.small)
                            }
                            .padding(11)
                            .background(Color.orange.opacity(0.12), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                        }

                        ForEach(filteredSources) { source in
                            SourceRowCard(
                                source: source,
                                downloadState: model.downloadManager.state(for: title, episode: episode, source: source),
                                isSaved: source.matchesSavedSource(savedSource),
                                p2pEnabled: model.p2p,
                                preferredExternalPlayer: model.preferredExternalPlayer,
                                onSelect: {
                                    model.selectSource(source, for: title, episode: episode)
                                },
                                onDownload: {
                                    model.startDownload(title: title, episode: episode, source: source)
                                },
                                onCancelDownload: {
                                    model.downloadManager.cancelDownload(title: title, episode: episode)
                                },
                                onPlayDownloaded: {
                                    model.sourcePickerContext = nil
                                    model.playOrPickSources(title: title, episode: episode)
                                },
                                onDeleteDownload: {
                                    model.downloadManager.deleteCompleted(title: title, episode: episode)
                                }
                            )
                        }
                    }
                    .padding(18)
                }
            }
        }
    }
}

private struct SourceRowCard: View {
    let source: Source
    let downloadState: ActiveDownloadState
    let isSaved: Bool
    let p2pEnabled: Bool
    let preferredExternalPlayer: String
    let onSelect: () -> Void
    let onDownload: () -> Void
    let onCancelDownload: () -> Void
    let onPlayDownloaded: () -> Void
    let onDeleteDownload: () -> Void

    @State private var isHovering = false

    private var healthColor: Color {
        switch source.health {
        case .direct: return .blue
        case .high: return .green
        case .medium: return .orange
        case .low: return .red
        case .unknown: return .secondary
        }
    }

    var body: some View {
        let releaseTitle = source.cleanedReleaseTitle
        let extraTags = source.extraLabelTags
        let primaryHeadline = !releaseTitle.isEmpty ? releaseTitle : (!extraTags.isEmpty ? extraTags : source.label)

        return HStack(spacing: 14) {
            Circle()
                .fill(healthColor)
                .frame(width: 9, height: 9)

            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 7) {
                    if let quality = source.qualityLabel {
                        Text(quality)
                            .font(.caption.weight(.bold))
                            .padding(.horizontal, 7)
                            .padding(.vertical, 2)
                            .background(Color.accentColor.opacity(0.16), in: RoundedRectangle(cornerRadius: 5, style: .continuous))
                            .foregroundStyle(Color.accentColor)
                    }

                    if !extraTags.isEmpty && primaryHeadline != extraTags {
                        Text(extraTags)
                            .font(.caption.weight(.semibold))
                            .padding(.horizontal, 7)
                            .padding(.vertical, 2)
                            .background(Color.primary.opacity(0.08), in: RoundedRectangle(cornerRadius: 5, style: .continuous))
                            .foregroundStyle(.primary)
                            .lineLimit(1)
                    }

                    if isSaved {
                        Text("Last Used")
                            .font(.caption2.weight(.semibold))
                            .padding(.horizontal, 6)
                            .padding(.vertical, 2)
                            .background(Color.green.opacity(0.18), in: Capsule())
                            .foregroundStyle(.green)
                    }

                    if source.isTorrent {
                        Text(p2pEnabled ? "P2P" : "P2P Off")
                            .font(.caption2.weight(.medium))
                            .padding(.horizontal, 6)
                            .padding(.vertical, 2)
                            .background(Color.orange.opacity(0.16), in: Capsule())
                            .foregroundStyle(.orange)
                    }
                }

                Text(primaryHeadline)
                    .font(.subheadline.weight(.medium))
                    .lineLimit(2)

                HStack(spacing: 12) {
                    Label(source.provider, systemImage: "puzzlepiece.extension")
                    if let size = source.fileSizeText {
                        Label(size, systemImage: "internaldrive")
                    }
                    if let seeds = source.seedCount {
                        Label("\(seeds) seeds", systemImage: "person.2")
                    }
                    if let origin = source.originName,
                       origin.caseInsensitiveCompare(source.provider) != .orderedSame {
                        Label(origin, systemImage: "globe")
                    }
                    if source.hasSubtitlesHint {
                        Label("CC", systemImage: "captions.bubble")
                    }
                }
                .font(.caption)
                .foregroundStyle(.secondary)
            }

            Spacer()

            HStack(spacing: 8) {
                if isHovering {
                    CircleIconButton(systemImage: "arrow.up.forward.app", tooltip: "Open in External Player", diameter: 28) {
                        _ = ExternalPlayerManager.open(source: source, preferredName: preferredExternalPlayer)
                    }
                }

                CircularDownloadControl(
                    state: downloadState,
                    diameter: 28,
                    tint: .accentColor,
                    onStart: onDownload,
                    onCancel: onCancelDownload,
                    onPlayDownloaded: onPlayDownloaded,
                    onDelete: onDeleteDownload
                )

                CircleIconButton(systemImage: "play.fill", tooltip: "Play", prominent: true, diameter: 28) {
                    onSelect()
                }
            }
        }
        .padding(13)
        .background(
            RoundedRectangle(cornerRadius: 11, style: .continuous)
                .fill(isHovering ? Color.primary.opacity(0.05) : Color(nsColor: .controlBackgroundColor))
        )
        .overlay(
            RoundedRectangle(cornerRadius: 11, style: .continuous)
                .strokeBorder(Color.primary.opacity(isHovering ? 0.20 : 0.10), lineWidth: 1)
        )
        .contentShape(Rectangle())
        .onHover { isHovering = $0 }
        .onTapGesture(perform: onSelect)
        .contextMenu {
            Button("Play in DASH") { onSelect() }
            Menu("Open in External Player") {
                ForEach(ExternalPlayerManager.installedPlayers()) { player in
                    Button(player.name) {
                        _ = ExternalPlayerManager.openInSpecificPlayer(source: source, player: player)
                    }
                }
            }
            if let link = source.url ?? source.magnet {
                Divider()
                Button("Copy Stream Address") {
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(link, forType: .string)
                }
            }
        }
    }
}
