import DashCore
import SwiftUI

struct LiveTVView: View {
    @Bindable var model: DashViewModel

    private var channels: [Title] {
        model.cachedLiveTitles
    }

    private var groups: [String] {
        var seen = Set<String>()
        var result: [String] = []
        for ch in channels where seen.insert(ch.group).inserted {
            result.append(ch.group)
        }
        return result
    }

    private var favoriteChannels: [Title] {
        let favKeys = model.favoriteKeySet
        return channels.filter { favKeys.contains($0.key) }
    }

    private var visibleChannels: [Title] {
        switch model.liveGroup {
        case nil:
            return channels
        case favoritesGroupKey:
            return favoriteChannels
        case let group?:
            return channels.filter { $0.group == group }
        }
    }

    var body: some View {
        Group {
            if channels.isEmpty {
                ContentUnavailableView {
                    Label("No Live TV Channels", systemImage: "dot.radiowaves.left.and.right")
                } description: {
                    Text(
                        !model.local.hasPlaylists
                            ? "Import one or more M3U playlists in Settings → IPTV to watch Live TV channels and EPG guides."
                            : (model.local.activeFeeds.isEmpty
                                ? "Enable an IPTV playlist in Settings → IPTV to show its channels here."
                                : "Assign at least one playlist group to Live TV to see channels here.")
                    )
                } actions: {
                    Button("Configure IPTV") {
                        model.selectedSettingsSection = .iptv
                        model.navigate(to: .settings)
                    }
                    .buttonStyle(.borderedProminent)
                }
            } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: 18) {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 8) {
                                FilterChip(title: "All (\(channels.count))", isSelected: model.liveGroup == nil) {
                                    model.liveGroup = nil
                                }
                                if !favoriteChannels.isEmpty {
                                    FilterChip(title: "Favorites (\(favoriteChannels.count))", isSelected: model.liveGroup == favoritesGroupKey) {
                                        model.liveGroup = favoritesGroupKey
                                    }
                                }
                                ForEach(groups, id: \.self) { group in
                                    FilterChip(title: group, isSelected: model.liveGroup == group) {
                                        model.liveGroup = group
                                    }
                                }
                            }
                            .padding(.horizontal, 28)
                        }

                        LazyVGrid(columns: [GridItem(.adaptive(minimum: 270, maximum: 340), spacing: 14)], spacing: 14) {
                            ForEach(visibleChannels, id: \.key) { channel in
                                LiveChannelCard(model: model, channel: channel)
                            }
                        }
                        .padding(.horizontal, 28)
                    }
                    .padding(.top, 16)
                    .padding(.bottom, model.playerMinimized ? 120 : 32)
                }
            }
        }
        .navigationTitle("Live TV")
    }
}

struct LiveChannelCard: View {
    @Bindable var model: DashViewModel
    let channel: Title

    @State private var isHovering = false

    var body: some View {
        let now = currentTimeMillis()
        let program = model.currentLiveProgram(for: channel, at: now)
        let nextProgram = model.nextLiveProgram(for: channel, at: now)
        let isFav = model.isFavorite(channel)
        let isNowPlaying = model.playback?.title.key == channel.key

        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 12) {
                ZStack {
                    RoundedRectangle(cornerRadius: 9, style: .continuous)
                        .fill(Color.primary.opacity(0.06))
                    if !channel.poster.isEmpty {
                        DashArtwork(url: channel.poster, allowHttp: channel.allowHttp, contentMode: .fit)
                            .padding(6)
                    } else {
                        Image(systemName: "tv")
                            .font(.title3)
                            .foregroundStyle(.secondary)
                    }
                }
                .frame(width: 52, height: 40)

                VStack(alignment: .leading, spacing: 3) {
                    HStack(spacing: 6) {
                        Text(channel.name)
                            .font(.subheadline.weight(.semibold))
                            .lineLimit(1)
                        if isNowPlaying {
                            Text("PLAYING")
                                .font(.system(size: 9, weight: .bold))
                                .padding(.horizontal, 5)
                                .padding(.vertical, 1.5)
                                .background(Color.red, in: Capsule())
                                .foregroundStyle(.white)
                        }
                    }
                    Text(channel.group)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }

                Spacer()

                Button {
                    model.toggleFavorite(channel)
                } label: {
                    Image(systemName: isFav ? "heart.fill" : "heart")
                        .foregroundStyle(isFav ? .pink : .secondary)
                }
                .buttonStyle(.plain)
                .help(isFav ? "Remove from Favorites" : "Add to Favorites")
            }

            if let program {
                VStack(alignment: .leading, spacing: 5) {
                    HStack(spacing: 6) {
                        Circle()
                            .fill(.red)
                            .frame(width: 6, height: 6)
                        Text(program.title)
                            .font(.caption.weight(.medium))
                            .lineLimit(1)
                    }
                    ProgressView(value: program.progress(at: now))
                        .progressViewStyle(.linear)
                        .tint(.accentColor)

                    if let nextProgram {
                        Text("Up next: \(nextProgram.title)")
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                }
            } else {
                HStack(spacing: 6) {
                    Circle().fill(.red.opacity(0.8)).frame(width: 6, height: 6)
                    Text("Live stream")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
        }
        .padding(13)
        .background(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(isHovering ? Color.primary.opacity(0.05) : Color(nsColor: .controlBackgroundColor))
        )
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .strokeBorder(
                    isNowPlaying ? Color.red.opacity(0.6) : Color.primary.opacity(isHovering ? 0.20 : 0.10),
                    lineWidth: isNowPlaying ? 1.5 : 1
                )
        )
        .contentShape(Rectangle())
        .onHover { isHovering = $0 }
        .onTapGesture {
            model.openTitle(channel)
        }
        .contextMenu {
            Button("Tune Channel") { model.openTitle(channel) }
            Button(isFav ? "Remove from Favorites" : "Add to Favorites") {
                model.toggleFavorite(channel)
            }
        }
    }
}

// MARK: - Search Results View

struct SearchResultsView: View {
    @Bindable var model: DashViewModel

    private var trimmedQuery: String {
        model.query.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var filtered: [Title] {
        guard let kind = model.searchFilterKind else { return model.searchResults }
        return model.searchResults.filter { $0.kind == kind }
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 22) {
                if trimmedQuery.isEmpty {
                    if !model.recentSearches.isEmpty {
                        VStack(alignment: .leading, spacing: 10) {
                            HStack {
                                Text("Recent Searches")
                                    .font(.headline)
                                Spacer()
                                Button("Clear History") { model.clearRecentSearches() }
                                    .buttonStyle(.link)
                            }
                            ScrollView(.horizontal, showsIndicators: false) {
                                HStack(spacing: 8) {
                                    ForEach(model.recentSearches, id: \.self) { term in
                                        FilterChip(title: term, isSelected: false) {
                                            model.query = term
                                        }
                                        .contextMenu {
                                            Button("Remove", role: .destructive) {
                                                model.removeRecentSearch(term)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        ContentUnavailableView(
                            "Search DASH",
                            systemImage: "magnifyingglass",
                            description: Text("Use the search field in the toolbar to search movies, TV shows, and live channels.")
                        )
                        .padding(.top, 56)
                    }
                } else {
                    HStack(spacing: 12) {
                        Text("Results for “\(trimmedQuery)”")
                            .font(.system(size: 24, weight: .bold))
                        if model.searching {
                            ProgressView().controlSize(.small)
                        }
                        Spacer()
                        if !model.searchResults.isEmpty {
                            Picker("Filter", selection: $model.searchFilterKind) {
                                Text("All").tag(Optional<Kind>.none)
                                Text("Movies").tag(Optional<Kind>.some(.movie))
                                Text("TV Shows").tag(Optional<Kind>.some(.series))
                                Text("Live TV").tag(Optional<Kind>.some(.live))
                            }
                            .pickerStyle(.segmented)
                            .frame(width: 320)
                        }
                    }

                    if filtered.isEmpty && !model.searching {
                        ContentUnavailableView.search(text: trimmedQuery)
                            .padding(.top, 40)
                    } else {
                        let videoTitles = filtered.filter { $0.kind != .live }
                        let liveChannels = filtered.filter { $0.kind == .live }

                        if !videoTitles.isEmpty {
                            PosterAdaptiveGrid(model: model, titles: videoTitles)
                        }
                        if !liveChannels.isEmpty {
                            if !videoTitles.isEmpty {
                                Text("Live Channels")
                                    .font(.system(size: 22, weight: .bold))
                                    .padding(.top, 8)
                            }
                            LazyVGrid(columns: [GridItem(.adaptive(minimum: 270, maximum: 340), spacing: 14)], spacing: 14) {
                                ForEach(liveChannels, id: \.key) { channel in
                                    LiveChannelCard(model: model, channel: channel)
                                }
                            }
                        }
                    }
                }
            }
            .padding(28)
            .padding(.bottom, model.playerMinimized ? 120 : 32)
        }
        .navigationTitle("Search")
    }
}

// MARK: - IPTV Group Classification View

struct IPTVGroupsView: View {
    @Bindable var model: DashViewModel
    @State private var filterText = ""

    private var groups: [(name: String, count: Int, kind: Kind)] {
        let counts = Dictionary(grouping: model.cachedMergedEntries, by: \.group).mapValues(\.count)
        let savedGroups = model.local.groups
        return counts.keys
            .sorted { $0.localizedCaseInsensitiveCompare($1) == .orderedAscending }
            .filter { filterText.isEmpty || $0.localizedCaseInsensitiveContains(filterText) }
            .map { ($0, counts[$0] ?? 0, savedGroups[$0] ?? .live) }
    }

    var body: some View {
        Group {
            if !model.local.hasPlaylists {
                ContentUnavailableView(
                    "No IPTV Playlist",
                    systemImage: "rectangle.3.group",
                    description: Text("Import an M3U playlist in Settings → IPTV to classify channel groups.")
                )
            } else {
                VStack(spacing: 0) {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Classify IPTV Groups")
                                .font(.system(size: 24, weight: .bold))
                            Text("Assign each group to Live TV, Movies, TV Shows, or Hidden. Changes apply immediately.")
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        TextField("Filter groups…", text: $filterText)
                            .textFieldStyle(.roundedBorder)
                            .frame(width: 220)
                    }
                    .padding(20)

                    Divider()

                    List(groups, id: \.name) { item in
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(item.name)
                                    .font(.body.weight(.medium))
                                Text("\(item.count) \(item.count == 1 ? "entry" : "entries")")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()
                            Picker("Category", selection: Binding<Kind>(
                                get: { item.kind },
                                set: { model.classifyGroup(item.name, as: $0) }
                            )) {
                                ForEach(Kind.allCases, id: \.self) { kind in
                                    Text(kind.label).tag(kind)
                                }
                            }
                            .pickerStyle(.segmented)
                            .labelsHidden()
                            .frame(width: 310)
                        }
                        .padding(.vertical, 4)
                    }
                    .listStyle(.inset(alternatesRowBackgrounds: true))
                }
            }
        }
        .navigationTitle("IPTV Groups")
    }
}
