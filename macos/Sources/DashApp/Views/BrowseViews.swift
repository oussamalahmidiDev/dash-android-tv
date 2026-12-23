import AppKit
import DashCore
import SwiftUI

struct BrowseScreen: View {
    @Bindable var model: DashViewModel
    let kind: Kind?

    @State private var selectedCategory: String? = nil

    private var shelves: [Shelf] {
        let all = model.allBrowseShelves
        if let kind { return all.filter { $0.kind == kind } }
        return all
    }

    private var featured: [Title] {
        featuredTitles(shelves: shelves, kind: kind)
    }

    private var categories: [String] {
        guard kind != nil else { return [] }
        return extractBrowseCategories(shelves: shelves, limit: 18)
    }

    private var continueItems: [Resume] {
        if let kind {
            return model.continueWatching.filter { $0.title.kind == kind }
        }
        return model.continueWatching
    }

    private var favoriteItems: [Title] {
        if let kind {
            return model.favorites.filter { $0.kind == kind }
        }
        return model.favorites.filter { $0.kind != .live }
    }

    private var favoriteChannels: [Title] {
        guard kind == nil else { return [] }
        return model.favorites.filter { $0.kind == .live }
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 28) {
                if !featured.isEmpty {
                    FeaturedSpotlightBanner(model: model, titles: featured)
                }

                if !categories.isEmpty, let kind {
                    categoryFilterBar(kind: kind)
                }

                if let selectedCategory, let kind {
                    let filtered = filterTitlesByCategory(shelves: shelves, category: selectedCategory)
                    VStack(alignment: .leading, spacing: 14) {
                        HStack {
                            Text("\(selectedCategory) \(kind.label)")
                                .font(.system(size: 24, weight: .bold))
                            Spacer()
                            Button("Clear Filter") {
                                withAnimation { self.selectedCategory = nil }
                            }
                            .buttonStyle(.link)
                        }
                        .padding(.horizontal, 28)

                        PosterAdaptiveGrid(model: model, titles: filtered)
                            .padding(.horizontal, 28)
                    }
                } else {
                    if !continueItems.isEmpty {
                        ContinueWatchingShelfRow(model: model, items: continueItems)
                    }

                    if !favoriteItems.isEmpty {
                        TitleShelfRow(
                            model: model,
                            title: kind == nil ? "Favorites" : "Favorite \(kind!.label)",
                            titles: favoriteItems,
                            isRanked: false,
                            onSeeAll: { model.navigate(to: .favorites) }
                        )
                    }

                    if !favoriteChannels.isEmpty {
                        ChannelShelfRow(model: model, title: "Favorite Channels", channels: favoriteChannels)
                    }

                    ForEach(shelves) { shelf in
                        TitleShelfRow(
                            model: model,
                            title: shelf.name,
                            titles: shelf.titles,
                            isRanked: shelf.id.hasPrefix("ranked/"),
                            onSeeAll: { model.openShelf(shelf) }
                        )
                    }

                    if shelves.isEmpty && continueItems.isEmpty && !model.loadingCinemeta {
                        emptyCatalogState
                    }
                }
            }
            .padding(.bottom, model.playerMinimized ? 120 : 40)
        }
        .navigationTitle(kind?.label ?? "Home")
        .onChange(of: kind) { _, _ in
            selectedCategory = nil
        }
    }

    private func categoryFilterBar(kind: Kind) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                FilterChip(title: "All \(kind.label)", isSelected: selectedCategory == nil) {
                    withAnimation(.easeInOut(duration: 0.16)) { selectedCategory = nil }
                }
                ForEach(categories, id: \.self) { category in
                    FilterChip(title: category, isSelected: selectedCategory == category) {
                        withAnimation(.easeInOut(duration: 0.16)) {
                            selectedCategory = (selectedCategory == category) ? nil : category
                        }
                    }
                }
            }
            .padding(.horizontal, 28)
        }
    }

    private var emptyCatalogState: some View {
        ContentUnavailableView {
            Label("No Catalogs Yet", systemImage: "film.stack")
        } description: {
            Text("Enable Cinemeta or add a Stremio add-on or IPTV playlist in Settings to populate your library.")
        } actions: {
            Button("Open Settings") {
                model.navigate(to: .settings)
            }
            .buttonStyle(.borderedProminent)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 80)
    }
}

// MARK: - Featured Spotlight Carousel

struct FeaturedSpotlightBanner: View {
    @Bindable var model: DashViewModel
    let titles: [Title]

    @State private var index: Int = 0
    @State private var hoveringBanner = false

    private var activeTitle: Title {
        guard !titles.isEmpty else {
            return Title(id: "", kind: .movie, name: "")
        }
        return titles[min(index, titles.count - 1)]
    }

    var body: some View {
        let title = activeTitle
        let artworkURL = title.backdrop.isEmpty ? title.poster : title.backdrop
        let isFav = model.isFavorite(title)

        ZStack(alignment: .bottomLeading) {
            DashPrismBackground()
                .overlay {
                    DashArtwork(url: artworkURL, allowHttp: title.allowHttp, contentMode: .fill, alignment: .center)
                        .id(title.key)
                        .transition(.opacity.animation(.easeInOut(duration: 0.35)))
                }
                .clipped()

            // Cinematic macOS legibility scrims
            LinearGradient(
                stops: [
                    .init(color: Color.black.opacity(0.84), location: 0.0),
                    .init(color: Color.black.opacity(0.62), location: 0.38),
                    .init(color: Color.black.opacity(0.18), location: 0.70),
                    .init(color: Color.black.opacity(0.05), location: 1.0)
                ],
                startPoint: .leading,
                endPoint: .trailing
            )
            LinearGradient(
                stops: [
                    .init(color: Color.black.opacity(0.25), location: 0.0),
                    .init(color: Color.clear, location: 0.35),
                    .init(color: Color.black.opacity(0.88), location: 1.0)
                ],
                startPoint: .top,
                endPoint: .bottom
            )

            // Foreground Content
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 8) {
                    Text(title.kind.singularLabel.uppercased())
                        .font(.caption.weight(.bold))
                        .tracking(1.1)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 3)
                        .background(.ultraThinMaterial, in: Capsule())

                    let meta = [title.genre, title.year, title.runtime].filter { !$0.isEmpty }.joined(separator: "  ·  ")
                    if !meta.isEmpty {
                        Text(meta)
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(.white.opacity(0.82))
                    }
                }

                if !title.logo.isEmpty {
                    DashArtwork(url: title.logo, allowHttp: title.allowHttp, contentMode: .fit, alignment: .leading)
                        .frame(maxWidth: 340, maxHeight: 74, alignment: .leading)
                } else {
                    Text(title.name)
                        .font(.system(size: 36, weight: .bold, design: .rounded))
                        .foregroundStyle(.white)
                        .lineLimit(2)
                        .shadow(color: .black.opacity(0.5), radius: 8, y: 2)
                }

                if !title.description.isEmpty {
                    Text(title.description)
                        .font(.body)
                        .foregroundStyle(.white.opacity(0.84))
                        .lineLimit(3)
                        .frame(maxWidth: 540, alignment: .leading)
                }

                HStack(spacing: 10) {
                    Button {
                        model.openTitle(title)
                    } label: {
                        Label("View Details", systemImage: "info.circle.fill")
                            .font(.body.weight(.semibold))
                            .padding(.horizontal, 6)
                            .padding(.vertical, 3)
                    }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.large)
                    .tint(.white)
                    .foregroundStyle(.black)

                    Button {
                        model.playOrPickSources(title: title, episode: nil)
                    } label: {
                        Label("Watch", systemImage: "play.fill")
                            .font(.body.weight(.semibold))
                            .padding(.horizontal, 4)
                            .padding(.vertical, 3)
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.large)
                    .tint(.white)

                    Button {
                        model.toggleFavorite(title)
                    } label: {
                        Image(systemName: isFav ? "heart.fill" : "heart")
                            .foregroundStyle(isFav ? Color.pink : .white)
                            .frame(width: 22, height: 22)
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.large)
                    .tint(.white)
                    .help(isFav ? "Remove from Favorites" : "Add to Favorites")

                    Spacer()

                    if titles.count > 1 {
                        HStack(spacing: 6) {
                            ForEach(0..<titles.count, id: \.self) { idx in
                                Button {
                                    withAnimation(.easeInOut(duration: 0.25)) { index = idx }
                                } label: {
                                    Capsule()
                                        .fill(idx == index ? Color.white : Color.white.opacity(0.35))
                                        .frame(width: idx == index ? 20 : 7, height: 7)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .background(.ultraThinMaterial, in: Capsule())
                    }
                }
                .padding(.top, 4)
            }
            .environment(\.colorScheme, .dark)
            .padding(.horizontal, 28)
            .padding(.bottom, 26)
            .padding(.top, 44)

            // Hover Navigation Chevrons
            if titles.count > 1 && hoveringBanner {
                HStack {
                    SpotlightChevronButton(systemImage: "chevron.left") {
                        withAnimation(.easeInOut(duration: 0.25)) {
                            index = (index - 1 + titles.count) % titles.count
                        }
                    }
                    Spacer()
                    SpotlightChevronButton(systemImage: "chevron.right") {
                        withAnimation(.easeInOut(duration: 0.25)) {
                            index = (index + 1) % titles.count
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.bottom, 145)
                .transition(.opacity.animation(.easeInOut(duration: 0.15)))
            }
        }
        .frame(height: 390)
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .strokeBorder(Color.primary.opacity(0.12), lineWidth: 1)
        )
        .shadow(color: .black.opacity(0.22), radius: 18, y: 8)
        .padding(.horizontal, 28)
        .padding(.top, 12)
        .onHover { hoveringBanner = $0 }
        .onChange(of: titles.count) { _, newCount in
            if index >= newCount { index = 0 }
        }
    }
}

private struct SpotlightChevronButton: View {
    let systemImage: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.system(size: 15, weight: .semibold))
                .foregroundStyle(.white)
                .frame(width: 34, height: 34)
                .background(.ultraThinMaterial, in: Circle())
                .overlay(Circle().strokeBorder(.white.opacity(0.22), lineWidth: 1))
        }
        .buttonStyle(.plain)
    }
}

// MARK: - Shelves & Cards

struct ContinueWatchingShelfRow: View {
    @Bindable var model: DashViewModel
    let items: [Resume]

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            ShelfHeader(title: "Continue Watching") {
                model.navigate(to: .continueWatching)
            }
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(spacing: 16) {
                    ForEach(items) { item in
                        ContinueWatchingCard(model: model, resume: item)
                    }
                }
                .padding(.horizontal, 28)
                .padding(.vertical, 4)
            }
        }
    }
}

struct TitleShelfRow: View {
    @Bindable var model: DashViewModel
    let title: String
    let titles: [Title]
    let isRanked: Bool
    let onSeeAll: (() -> Void)?

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            ShelfHeader(title: title, onSeeAll: onSeeAll)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(spacing: isRanked ? 22 : 16) {
                    ForEach(Array(titles.prefix(24).enumerated()), id: \.element.key) { idx, item in
                        if isRanked {
                            RankedPosterCard(model: model, title: item, rank: idx + 1)
                        } else {
                            PosterCard(model: model, title: item)
                        }
                    }
                }
                .padding(.horizontal, 28)
                .padding(.vertical, 4)
            }
        }
    }
}

struct ChannelShelfRow: View {
    @Bindable var model: DashViewModel
    let title: String
    let channels: [Title]

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            ShelfHeader(title: title) {
                model.navigate(to: .live)
            }
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(spacing: 14) {
                    ForEach(channels, id: \.key) { channel in
                        LiveChannelCard(model: model, channel: channel)
                            .frame(width: 270)
                    }
                }
                .padding(.horizontal, 28)
                .padding(.vertical, 4)
            }
        }
    }
}

struct ShelfHeader: View {
    let title: String
    var onSeeAll: (() -> Void)? = nil

    var body: some View {
        HStack(alignment: .firstTextBaseline) {
            Text(title)
                .font(.system(size: 22, weight: .bold))
            Spacer()
            if let onSeeAll {
                Button(action: onSeeAll) {
                    HStack(spacing: 3) {
                        Text("See All")
                        Image(systemName: "chevron.right")
                            .font(.caption.weight(.semibold))
                    }
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(.secondary)
                }
                .buttonStyle(.plain)
            }
        }
        .padding(.horizontal, 28)
    }
}

struct FilterChip: View {
    let title: String
    let isSelected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(title)
                .font(.subheadline.weight(isSelected ? .semibold : .medium))
                .padding(.horizontal, 13)
                .padding(.vertical, 6)
                .background(
                    isSelected ? Color.accentColor : Color(nsColor: .controlBackgroundColor),
                    in: Capsule()
                )
                .foregroundStyle(isSelected ? Color.white : Color.primary)
                .overlay(
                    Capsule().strokeBorder(
                        isSelected ? Color.clear : Color.primary.opacity(0.12),
                        lineWidth: 1
                    )
                )
        }
        .buttonStyle(.plain)
    }
}

struct PosterCard: View {
    @Bindable var model: DashViewModel
    let title: Title
    var width: CGFloat = 154

    @State private var isHovering = false

    private var height: CGFloat { width * 1.48 }

    var body: some View {
        let isFav = model.isFavorite(title)
        let latest = model.latestTitleProgress(for: title)
        let movieDownloadState = title.kind == .movie ? model.downloadManager.state(for: title, episode: nil) : nil

        VStack(alignment: .leading, spacing: 7) {
            DashPrismBackground()
                .overlay {
                    DashArtwork(url: title.poster.isEmpty ? title.backdrop : title.poster, allowHttp: title.allowHttp)
                }
                .overlay {
                    if isHovering {
                        Color.black.opacity(0.30)
                            .overlay {
                                Image(systemName: "play.circle.fill")
                                    .font(.system(size: 38))
                                    .foregroundStyle(.white.opacity(0.95))
                                    .shadow(radius: 8)
                            }
                            .transition(.opacity.animation(.easeInOut(duration: 0.14)))
                    }
                }
                .overlay(alignment: .topLeading) {
                    if let dl = movieDownloadState, dl.phase != .idle || isHovering {
                        CircularDownloadControl(
                            state: dl,
                            diameter: 26,
                            tint: .white,
                            tooltipEdge: .bottom,
                            onStart: { model.downloadOrPickSource(title: title, episode: nil) },
                            onCancel: { model.downloadManager.cancelDownload(title: title, episode: nil) },
                            onPlayDownloaded: { model.playOrPickSources(title: title, episode: nil) },
                            onDelete: { model.downloadManager.deleteCompleted(title: title, episode: nil) }
                        )
                        .padding(3)
                        .background(.ultraThinMaterial, in: Circle())
                        .environment(\.colorScheme, .dark)
                        .padding(8)
                    }
                }
                .overlay(alignment: .topTrailing) {
                    if latest?.isWatched == true {
                        Image(systemName: "checkmark.circle.fill")
                            .font(.system(size: 16))
                            .foregroundStyle(.white)
                            .padding(6)
                            .background(.ultraThinMaterial, in: Circle())
                            .padding(8)
                    } else if isFav {
                        Image(systemName: "heart.fill")
                            .font(.system(size: 12))
                            .foregroundStyle(.pink)
                            .padding(6)
                            .background(.ultraThinMaterial, in: Circle())
                            .padding(8)
                    }
                }
                .frame(width: width, height: height)
                .clipShape(RoundedRectangle(cornerRadius: 11, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 11, style: .continuous)
                        .strokeBorder(
                            Color.primary.opacity(isHovering ? 0.20 : 0.10),
                            lineWidth: 1
                        )
                )
                .shadow(color: .black.opacity(isHovering ? 0.28 : 0.14), radius: isHovering ? 12 : 6, y: isHovering ? 6 : 3)
                .scaleEffect(isHovering ? 1.025 : 1.0)
                .animation(.easeOut(duration: 0.15), value: isHovering)

            VStack(alignment: .leading, spacing: 2) {
                Text(title.name)
                    .font(.subheadline.weight(.medium))
                    .lineLimit(1)
                let subtitle = [title.year, title.genre].filter { !$0.isEmpty }.joined(separator: " · ")
                if !subtitle.isEmpty {
                    Text(subtitle)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }
            .frame(width: width, alignment: .leading)
        }
        .frame(width: width, alignment: .leading)
        .contentShape(Rectangle())
        .onHover { isHovering = $0 }
        .onTapGesture { model.openTitle(title) }
        .contextMenu {
            TitleCardContextMenu(model: model, title: title)
        }
    }
}

struct RankedPosterCard: View {
    @Bindable var model: DashViewModel
    let title: Title
    let rank: Int

    var body: some View {
        HStack(alignment: .bottom, spacing: -14) {
            Text("\(rank)")
                .font(.system(size: 74, weight: .black, design: .rounded))
                .foregroundStyle(
                    LinearGradient(
                        colors: [Color.primary.opacity(0.75), Color.primary.opacity(0.18)],
                        startPoint: .top,
                        endPoint: .bottom
                    )
                )
                .frame(minWidth: rank >= 10 ? 70 : 46, alignment: .trailing)
                .padding(.bottom, 18)
                .zIndex(0)

            PosterCard(model: model, title: title, width: 148)
                .zIndex(1)
        }
    }
}

struct ContinueWatchingCard: View {
    @Bindable var model: DashViewModel
    let resume: Resume

    @State private var isHovering = false

    var body: some View {
        let artworkURL = resume.episode?.thumbnail.isEmpty == false
            ? resume.episode!.thumbnail
            : (resume.title.backdrop.isEmpty ? resume.title.poster : resume.title.backdrop)

        VStack(alignment: .leading, spacing: 7) {
            DashPrismBackground()
                .overlay {
                    DashArtwork(url: artworkURL, allowHttp: resume.title.allowHttp)
                }
                .overlay {
                    LinearGradient(
                        colors: [.clear, .black.opacity(0.78)],
                        startPoint: .center,
                        endPoint: .bottom
                    )
                }
                .overlay(alignment: .topTrailing) {
                    if isHovering {
                        Button {
                            model.removeFromContinueWatching(resume.title)
                        } label: {
                            Image(systemName: "xmark")
                                .font(.caption.bold())
                                .foregroundStyle(.white)
                                .frame(width: 24, height: 24)
                                .background(.ultraThinMaterial, in: Circle())
                        }
                        .buttonStyle(.plain)
                        .help("Remove from Continue Watching")
                        .padding(8)
                        .environment(\.colorScheme, .dark)
                    }
                }
                .overlay(alignment: .bottomLeading) {
                    VStack(alignment: .leading, spacing: 6) {
                        HStack(spacing: 6) {
                            Image(systemName: resume.title.kind == .live ? "dot.radiowaves.left.and.right" : "play.fill")
                                .font(.caption2.bold())
                            Text(resumeCaption(resume))
                                .font(.caption.weight(.medium))
                                .lineLimit(1)
                        }
                        .foregroundStyle(.white.opacity(0.92))

                        if resume.title.kind != .live && resume.progressFraction > 0 {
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
                    .padding(12)
                }
                .frame(width: 268, height: 150)
                .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .strokeBorder(Color.primary.opacity(isHovering ? 0.20 : 0.10), lineWidth: 1)
                )
                .shadow(color: .black.opacity(isHovering ? 0.28 : 0.14), radius: isHovering ? 12 : 6, y: isHovering ? 6 : 3)
                .scaleEffect(isHovering ? 1.02 : 1.0)
                .animation(.easeOut(duration: 0.15), value: isHovering)

            VStack(alignment: .leading, spacing: 2) {
                Text(resume.title.name)
                    .font(.subheadline.weight(.semibold))
                    .lineLimit(1)
                if let ep = resume.episode {
                    let resolvedEp = model.resolvedTitle(resume.title).episodes.first(where: { $0.id == ep.id }) ?? ep
                    if !isGenericEpisodeName(resolvedEp.name, number: resolvedEp.number) {
                        Text(resolvedEp.name)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                }
            }
            .frame(width: 268, alignment: .leading)
        }
        .frame(width: 268, alignment: .leading)
        .contentShape(Rectangle())
        .onHover { isHovering = $0 }
        .onTapGesture { model.openContinueWatching(resume) }
        .contextMenu {
            Button("Resume") { model.openContinueWatching(resume) }
            if resume.title.kind != .live {
                Button("View Details") { model.openTitle(resume.title) }
                if !model.isDownloaded(title: resume.title, episode: resume.episode) {
                    Button("Choose Source…") { model.openSourcePicker(for: resume.title, episode: resume.episode) }
                }
                Button("Mark as Watched") { model.markWatched(title: resume.title, episode: resume.episode) }
            }
            Divider()
            Button("Remove from Continue Watching", role: .destructive) {
                model.removeFromContinueWatching(resume.title)
            }
        }
    }
}

struct TitleCardContextMenu: View {
    @Bindable var model: DashViewModel
    let title: Title

    var body: some View {
        Button(title.kind == .live ? "Tune Channel" : "View Details") {
            model.openTitle(title)
        }
        if title.kind != .live && !model.isDownloaded(title: title, episode: nil) {
            Button("Choose Source…") {
                model.openSourcePicker(for: title)
            }
        }
        Divider()
        let isFav = model.isFavorite(title)
        Button(isFav ? "Remove from Favorites" : "Add to Favorites") {
            model.toggleFavorite(title)
        }
        if title.kind != .live {
            let watched = model.latestTitleProgress(for: title)?.isWatched == true
            Button(watched ? "Mark as Unwatched" : "Mark as Watched") {
                if watched {
                    model.markUnwatched(title: title)
                } else {
                    model.markWatched(title: title)
                }
            }
        }
    }
}

// MARK: - Responsive Grids

struct PosterAdaptiveGrid: View {
    @Bindable var model: DashViewModel
    let titles: [Title]

    private let columns = [GridItem(.adaptive(minimum: 154, maximum: 184), spacing: 18)]

    var body: some View {
        LazyVGrid(columns: columns, spacing: 22) {
            ForEach(titles, id: \.key) { title in
                PosterCard(model: model, title: title)
            }
        }
    }
}

struct ShelfGridView: View {
    @Bindable var model: DashViewModel
    let shelf: Shelf

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                PosterAdaptiveGrid(model: model, titles: shelf.titles)

                if shelf.nextOffset != nil {
                    HStack {
                        Spacer()
                        Button {
                            model.nextPage(for: shelf)
                        } label: {
                            if model.busy {
                                ProgressView().controlSize(.small)
                            } else {
                                Text("Load More Titles")
                            }
                        }
                        .buttonStyle(.borderedProminent)
                        .controlSize(.large)
                        .disabled(model.busy)
                        Spacer()
                    }
                    .padding(.top, 8)
                }
            }
            .padding(28)
            .padding(.bottom, model.playerMinimized ? 100 : 20)
        }
        .navigationTitle(shelf.name)
    }
}

struct CategoryGridView: View {
    @Bindable var model: DashViewModel
    let kind: Kind
    let category: String

    var body: some View {
        let shelves = model.allBrowseShelves.filter { $0.kind == kind }
        let titles = filterTitlesByCategory(shelves: shelves, category: category)
        ScrollView {
            PosterAdaptiveGrid(model: model, titles: titles)
                .padding(28)
                .padding(.bottom, model.playerMinimized ? 100 : 20)
        }
        .navigationTitle("\(category) \(kind.label)")
    }
}

struct ContinueWatchingGridView: View {
    @Bindable var model: DashViewModel

    private let columns = [GridItem(.adaptive(minimum: 268, maximum: 320), spacing: 18)]

    var body: some View {
        Group {
            if model.continueWatching.isEmpty {
                ContentUnavailableView(
                    "Nothing in Progress",
                    systemImage: "play.circle",
                    description: Text("Movies, TV episodes, and live channels you watch will appear here.")
                )
            } else {
                ScrollView {
                    LazyVGrid(columns: columns, spacing: 20) {
                        ForEach(model.continueWatching) { item in
                            ContinueWatchingCard(model: model, resume: item)
                        }
                    }
                    .padding(28)
                    .padding(.bottom, model.playerMinimized ? 100 : 20)
                }
            }
        }
        .navigationTitle("Continue Watching")
    }
}

struct FavoritesGridView: View {
    @Bindable var model: DashViewModel
    @State private var filterKind: Kind? = nil

    private var filtered: [Title] {
        guard let filterKind else { return model.favorites }
        return model.favorites.filter { $0.kind == filterKind }
    }

    var body: some View {
        Group {
            if model.favorites.isEmpty {
                ContentUnavailableView(
                    "No Favorites Yet",
                    systemImage: "heart",
                    description: Text("Right-click any movie, TV show, or channel—or click the heart button—to save it here.")
                )
            } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: 20) {
                        Picker("Filter", selection: $filterKind) {
                            Text("All").tag(Optional<Kind>.none)
                            Text("Movies").tag(Optional<Kind>.some(.movie))
                            Text("TV Shows").tag(Optional<Kind>.some(.series))
                            Text("Live TV").tag(Optional<Kind>.some(.live))
                        }
                        .pickerStyle(.segmented)
                        .frame(maxWidth: 360)

                        let videoFavs = filtered.filter { $0.kind != .live }
                        let channelFavs = filtered.filter { $0.kind == .live }

                        if !videoFavs.isEmpty {
                            PosterAdaptiveGrid(model: model, titles: videoFavs)
                        }
                        if !channelFavs.isEmpty {
                            if !videoFavs.isEmpty {
                                Text("Favorite Channels")
                                    .font(.system(size: 22, weight: .bold))
                                    .padding(.top, 8)
                            }
                            LazyVGrid(columns: [GridItem(.adaptive(minimum: 260, maximum: 320), spacing: 14)], spacing: 14) {
                                ForEach(channelFavs, id: \.key) { channel in
                                    LiveChannelCard(model: model, channel: channel)
                                }
                            }
                        }
                    }
                    .padding(28)
                    .padding(.bottom, model.playerMinimized ? 100 : 20)
                }
            }
        }
        .navigationTitle("Favorites")
    }
}

struct DownloadsGridView: View {
    @Bindable var model: DashViewModel

    private var activeDownloads: [ActiveDownloadState] {
        model.downloadManager.active.values.sorted { $0.title.name < $1.title.name }
    }

    private var completedDownloads: [DownloadRecord] {
        model.downloadManager.completedList
    }

    var body: some View {
        Group {
            if activeDownloads.isEmpty && completedDownloads.isEmpty {
                ContentUnavailableView(
                    "No Downloads Yet",
                    systemImage: "arrow.down.circle",
                    description: Text("Click the download button on any movie, episode, or source to save it for offline playback.")
                )
            } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: 24) {
                        if !activeDownloads.isEmpty {
                            VStack(alignment: .leading, spacing: 12) {
                                Text("Downloading")
                                    .font(.system(size: 22, weight: .bold))
                                ForEach(activeDownloads, id: \.key) { item in
                                    downloadRow(
                                        title: item.title,
                                        episode: item.episode,
                                        state: item,
                                        onPlay: { model.playOrPickSources(title: item.title, episode: item.episode) },
                                        onCancel: { model.downloadManager.cancelDownload(key: item.key, removeFiles: true) },
                                        onDelete: { model.downloadManager.deleteCompleted(key: item.key) }
                                    )
                                }
                            }
                        }

                        if !completedDownloads.isEmpty {
                            VStack(alignment: .leading, spacing: 12) {
                                Text("Available Offline")
                                    .font(.system(size: 22, weight: .bold))
                                ForEach(completedDownloads) { record in
                                    let state = model.downloadManager.state(for: record.title, episode: record.episode)
                                    downloadRow(
                                        title: record.title,
                                        episode: record.episode,
                                        state: state,
                                        onPlay: { model.playOrPickSources(title: record.title, episode: record.episode) },
                                        onCancel: { model.downloadManager.cancelDownload(key: record.key, removeFiles: true) },
                                        onDelete: { model.downloadManager.deleteCompleted(key: record.key) }
                                    )
                                }
                            }
                        }
                    }
                    .padding(28)
                    .padding(.bottom, model.playerMinimized ? 120 : 32)
                }
            }
        }
        .navigationTitle("Downloads")
    }

    private func downloadRow(
        title: Title,
        episode: Episode?,
        state: ActiveDownloadState,
        onPlay: @escaping () -> Void,
        onCancel: @escaping () -> Void,
        onDelete: @escaping () -> Void
    ) -> some View {
        HStack(spacing: 14) {
            DashPrismBackground()
                .overlay {
                    let img = episode?.thumbnail.isEmpty == false ? episode!.thumbnail : (title.poster.isEmpty ? title.backdrop : title.poster)
                    DashArtwork(url: img, allowHttp: title.allowHttp)
                }
                .frame(width: 92, height: 54)
                .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))

            VStack(alignment: .leading, spacing: 3) {
                Text(title.name)
                    .font(.headline)
                    .lineLimit(1)
                if let ep = episode {
                    let resolvedEp = model.resolvedTitle(title).episodes.first(where: { $0.id == ep.id }) ?? ep
                    Text(episodeDisplayLine(resolvedEp))
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                } else {
                    Text(title.year.isEmpty ? title.kind.singularLabel : "\(title.kind.singularLabel) · \(title.year)")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
            }

            Spacer()

            HStack(spacing: 8) {
                switch state.phase {
                case .preparing, .downloading:
                    CircularDownloadControl(
                        state: state,
                        diameter: 30,
                        tint: .accentColor,
                        onStart: { model.downloadOrPickSource(title: title, episode: episode) },
                        onCancel: onCancel,
                        onPlayDownloaded: onPlay,
                        onDelete: onDelete
                    )

                    CircleIconButton(systemImage: "xmark", tooltip: "Cancel Download", role: .destructive) {
                        onCancel()
                    }

                case .completed:
                    CircleIconButton(systemImage: "play.fill", tooltip: "Play Offline", prominent: true) {
                        onPlay()
                    }

                    if let path = state.localPath {
                        CircleIconButton(systemImage: "folder", tooltip: "Show in Finder") {
                            NSWorkspace.shared.activateFileViewerSelecting([URL(fileURLWithPath: path)])
                        }
                    }

                    CircleIconButton(systemImage: "trash", tooltip: "Delete Download", role: .destructive) {
                        onDelete()
                    }

                case .failed:
                    CircleIconButton(systemImage: "arrow.clockwise", tooltip: "Retry Download", prominent: true) {
                        model.downloadOrPickSource(title: title, episode: episode)
                    }
                    CircleIconButton(systemImage: "xmark", tooltip: "Remove", role: .destructive) {
                        onCancel()
                    }

                case .idle:
                    EmptyView()
                }
            }
        }
        .padding(12)
        .background(Color(nsColor: .controlBackgroundColor), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).strokeBorder(Color.primary.opacity(0.10), lineWidth: 1))
        .contentShape(Rectangle())
        .onTapGesture {
            model.openTitle(title)
        }
        .contextMenu {
            Button("View Details") { model.openTitle(title) }
            if state.phase == .completed {
                Button("Play Offline") { onPlay() }
                if let path = state.localPath {
                    Button("Show in Finder") {
                        NSWorkspace.shared.activateFileViewerSelecting([URL(fileURLWithPath: path)])
                    }
                }
                Divider()
                Button("Delete Download", role: .destructive) { onDelete() }
            } else {
                Button("Cancel Download", role: .destructive) { onCancel() }
            }
        }
    }
}

struct CircleIconButton: View {
    let systemImage: String
    let tooltip: String
    var prominent: Bool = false
    var role: ButtonRole? = nil
    var diameter: CGFloat = 30
    let action: () -> Void

    @State private var isHovering = false

    private var foregroundColor: Color {
        if prominent { return .white }
        if role == .destructive && isHovering { return .red }
        return .primary
    }

    private var backgroundColor: Color {
        if prominent { return Color.accentColor.opacity(isHovering ? 0.9 : 1.0) }
        if role == .destructive && isHovering { return Color.red.opacity(0.14) }
        return Color.primary.opacity(isHovering ? 0.14 : 0.08)
    }

    var body: some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.system(size: diameter * 0.42, weight: .semibold))
                .foregroundStyle(foregroundColor)
                .frame(width: diameter, height: diameter)
                .background(backgroundColor, in: Circle())
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .onHover { isHovering = $0 }
        .dashLiveTooltip(tooltip)
    }
}
