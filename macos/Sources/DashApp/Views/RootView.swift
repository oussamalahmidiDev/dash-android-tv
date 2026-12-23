import AppKit
import DashCore
import SwiftUI

struct RootView: View {
    @Bindable var model: DashViewModel
    @State private var columnVisibility: NavigationSplitViewVisibility = .automatic
    @State private var sidebarSelection: SidebarDestination? = .home

    private var isFullscreenPlayer: Bool {
        model.playback != nil && !model.playerMinimized
    }

    var body: some View {
        ZStack {
            if !model.ready {
                splashView
            } else if model.needsSetup {
                WelcomeSetupView(model: model)
            } else {
                // Keep mainWorkspace mounted while playing so Search query, navPath, and scroll state NEVER reset!
                mainWorkspace
                    .opacity(isFullscreenPlayer ? 0 : 1)
                    .allowsHitTesting(!isFullscreenPlayer)

                if let request = model.playback, !model.playerMinimized {
                    PlaybackOverlayView(model: model, request: request)
                        .transition(.opacity.animation(.easeInOut(duration: 0.16)))
                        .zIndex(50)
                }
            }

            // Non-intrusive toast notice
            if let notice = model.notice {
                VStack {
                    Spacer()
                    HStack(spacing: 10) {
                        Image(systemName: "info.circle.fill")
                            .foregroundStyle(.secondary)
                        Text(notice)
                            .font(.callout)
                        Button {
                            withAnimation { model.notice = nil }
                        } label: {
                            Image(systemName: "xmark")
                                .font(.caption.bold())
                        }
                        .buttonStyle(.plain)
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                    .background(.regularMaterial, in: Capsule())
                    .overlay(Capsule().strokeBorder(Color.primary.opacity(0.12), lineWidth: 1))
                    .shadow(color: .black.opacity(0.25), radius: 14, y: 6)
                    .padding(.bottom, 24)
                }
                .transition(.move(edge: .bottom).combined(with: .opacity))
                .zIndex(60)
            }
        }
        .background(PlayerWindowChromeBridge(isPlayerActive: isFullscreenPlayer))
        .onChange(of: model.playerMinimized) { _, _ in
            DashPiPController.shared.sync(model: model)
        }
        .onChange(of: model.playback?.source.id) { _, _ in
            DashPiPController.shared.sync(model: model)
        }
        .onChange(of: model.playback?.episode?.id) { _, _ in
            DashPiPController.shared.sync(model: model)
        }
        .onDisappear {
            DashPiPController.shared.hide()
        }
        .sheet(item: $model.sourcePickerContext) { ctx in
            SourcePickerSheet(model: model, title: ctx.title, episode: ctx.episode)
                .frame(minWidth: 680, idealWidth: 760, minHeight: 500, idealHeight: 580)
        }
        .animation(.easeInOut(duration: 0.2), value: model.notice)
    }

    private var splashView: some View {
        ZStack {
            Color(nsColor: .windowBackgroundColor).ignoresSafeArea()
            VStack(spacing: 16) {
                DashBrandMark(size: 56)
                Text("DASH")
                    .font(.system(size: 20, weight: .bold, design: .rounded))
                    .tracking(4)
                ProgressView()
                    .controlSize(.small)
            }
        }
    }

    private var mainWorkspace: some View {
        NavigationSplitView(columnVisibility: $columnVisibility) {
            sidebar
                .navigationSplitViewColumnWidth(min: 200, ideal: 228, max: 270)
        } detail: {
            NavigationStack(path: $model.navPath) {
                detailRoot
                    .navigationDestination(for: NavRoute.self) { route in
                        switch route {
                        case .title(let title):
                            TitleDetailView(model: model, initialTitle: title)
                        case .shelf(let shelfId):
                            if let shelf = model.allBrowseShelves.first(where: { $0.id == shelfId }) {
                                ShelfGridView(model: model, shelf: shelf)
                            } else {
                                ContentUnavailableView("Catalog Unavailable", systemImage: "film.stack")
                            }
                        case .category(let kind, let category):
                            CategoryGridView(model: model, kind: kind, category: category)
                        }
                    }
            }
            .toolbar {
                ToolbarItemGroup(placement: .primaryAction) {
                    if model.isOffline {
                        let offlineCount = model.downloadManager.completedList.count
                        Button {
                            if offlineCount > 0 {
                                model.navigate(to: .downloads)
                            }
                        } label: {
                            HStack(spacing: 5) {
                                Image(systemName: "wifi.slash")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(.orange)
                                Text("Offline")
                                    .font(.caption.weight(.semibold))
                            }
                            .padding(.horizontal, 9)
                            .padding(.vertical, 4)
                            .background(Color.orange.opacity(0.16), in: Capsule())
                            .overlay(Capsule().strokeBorder(Color.orange.opacity(0.45), lineWidth: 1))
                        }
                        .buttonStyle(.plain)
                        .help(
                            offlineCount > 0
                                ? "No internet connection · Click to open \(offlineCount) downloaded \(offlineCount == 1 ? "title" : "titles")"
                                : "No internet connection"
                        )
                    }

                    if model.loadingCinemeta || model.busy {
                        ProgressView()
                            .controlSize(.small)
                            .help("Syncing catalogs…")
                    }

                    Button {
                        if model.destination == .live && !model.local.activeFeeds.isEmpty {
                            model.refreshAllPlaylists()
                        } else {
                            model.refreshCatalogs()
                        }
                    } label: {
                        Label("Refresh", systemImage: "arrow.clockwise")
                    }
                    .help("Refresh Catalogs (⌘R)")
                    .disabled(model.busy)

                    if model.playback != nil && model.playerMinimized {
                        Button {
                            model.expandPlayer()
                        } label: {
                            Label("Now Playing", systemImage: "play.rectangle.fill")
                        }
                        .help("Return to Video Player")
                    }
                }
            }
        }
        .navigationSplitViewStyle(.balanced)
        .searchable(
            text: $model.query,
            placement: .toolbar,
            prompt: "Movies, TV shows, channels…"
        )
        .onSubmit(of: .search) {
            model.addRecentSearch(model.query)
        }
        .onChange(of: sidebarSelection) { _, newValue in
            if let newValue, newValue != model.destination {
                model.navigate(to: newValue)
            }
        }
        .onChange(of: model.destination) { _, newValue in
            if sidebarSelection != newValue {
                sidebarSelection = newValue
            }
        }
    }

    private var sidebar: some View {
        List(selection: $sidebarSelection) {
            Section("Browse") {
                sidebarRow(.home)
                sidebarRow(.movies)
                sidebarRow(.series)
                sidebarRow(.live, badge: model.cachedLiveTitles.count)
            }

            Section("Library") {
                sidebarRow(.continueWatching, badge: model.continueWatching.count)
                sidebarRow(.favorites, badge: model.favorites.count)
                sidebarRow(.downloads, badge: model.downloadManager.completedList.count + model.downloadManager.activeCount)
            }

            Section("Sources") {
                if model.local.hasPlaylists {
                    sidebarRow(.iptvGroups)
                }
                sidebarRow(.settings)
            }
        }
        .listStyle(.sidebar)
        .safeAreaInset(edge: .top, spacing: 0) {
            HStack(spacing: 10) {
                DashBrandMark(size: 20)
                Text("DASH")
                    .font(.system(size: 16, weight: .bold, design: .rounded))
                    .tracking(2.2)
                Spacer()
            }
            .padding(.horizontal, 18)
            .padding(.top, 10)
            .padding(.bottom, 8)
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if model.isOffline {
                let offlineCount = model.downloadManager.completedList.count
                Button {
                    if offlineCount > 0 {
                        model.navigate(to: .downloads)
                    }
                } label: {
                    HStack(spacing: 8) {
                        Image(systemName: "wifi.slash")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.orange)
                        VStack(alignment: .leading, spacing: 1) {
                            Text("You’re Offline")
                                .font(.caption.weight(.semibold))
                            Text(
                                offlineCount > 0
                                    ? "\(offlineCount) available offline"
                                    : "Check your connection"
                            )
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                        }
                        Spacer(minLength: 0)
                        if offlineCount > 0 {
                            Image(systemName: "chevron.right")
                                .font(.caption2.weight(.semibold))
                                .foregroundStyle(.secondary)
                        }
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 9)
                    .background(Color.orange.opacity(0.12), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .strokeBorder(Color.orange.opacity(0.35), lineWidth: 1)
                    )
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                }
                .buttonStyle(.plain)
            }
        }
    }

    @ViewBuilder
    private func sidebarRow(_ dest: SidebarDestination, badge: Int = 0) -> some View {
        Button {
            sidebarSelection = dest
            model.navigate(to: dest)
        } label: {
            HStack(spacing: 8) {
                Label(dest.label, systemImage: dest.systemImage)
                Spacer()
                if badge > 0 {
                    Text("\(badge)")
                        .font(.caption.monospacedDigit())
                        .foregroundStyle(.secondary)
                        .padding(.horizontal, 6)
                        .padding(.vertical, 1)
                        .background(Color.primary.opacity(0.08), in: Capsule())
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .tag(dest)
    }

    @ViewBuilder
    private var detailRoot: some View {
        if model.hasActiveSearch {
            SearchResultsView(model: model)
        } else {
            switch model.destination {
            case .home:
                BrowseScreen(model: model, kind: nil)
                    .id("browse-home")
            case .movies:
                BrowseScreen(model: model, kind: .movie)
                    .id("browse-movies")
            case .series:
                BrowseScreen(model: model, kind: .series)
                    .id("browse-series")
            case .live:
                LiveTVView(model: model)
            case .continueWatching:
                ContinueWatchingGridView(model: model)
            case .favorites:
                FavoritesGridView(model: model)
            case .downloads:
                DownloadsGridView(model: model)
            case .iptvGroups:
                IPTVGroupsView(model: model)
            case .settings:
                DashSettingsView(model: model, isWindowScene: false)
            }
        }
    }
}

private struct PlayerWindowChromeBridge: NSViewRepresentable {
    let isPlayerActive: Bool

    final class Coordinator {
        weak var observedWindow: NSWindow?
        var lastAppliedPlayerActive: Bool?
        var desiredPlayerActive = false
        var isInFullScreenTransition = false
        var observers: [NSObjectProtocol] = []

        func attach(window: NSWindow?, desired: Bool) {
            desiredPlayerActive = desired
            guard let window else { return }

            if observedWindow !== window {
                detachObservers()
                observedWindow = window
                if !window.collectionBehavior.contains(.fullScreenPrimary) {
                    window.collectionBehavior.insert(.fullScreenPrimary)
                }
                let nc = NotificationCenter.default
                observers.append(nc.addObserver(forName: NSWindow.willEnterFullScreenNotification, object: window, queue: .main) { [weak self] _ in
                    self?.isInFullScreenTransition = true
                })
                observers.append(nc.addObserver(forName: NSWindow.willExitFullScreenNotification, object: window, queue: .main) { [weak self] _ in
                    self?.isInFullScreenTransition = true
                })
                observers.append(nc.addObserver(forName: NSWindow.didEnterFullScreenNotification, object: window, queue: .main) { [weak self] _ in
                    guard let self else { return }
                    self.isInFullScreenTransition = false
                    self.applyIfNeeded(force: true)
                })
                observers.append(nc.addObserver(forName: NSWindow.didExitFullScreenNotification, object: window, queue: .main) { [weak self] _ in
                    guard let self else { return }
                    self.isInFullScreenTransition = false
                    self.applyIfNeeded(force: true)
                })
            }

            applyIfNeeded(force: false)
        }

        private func applyIfNeeded(force: Bool) {
            guard !isInFullScreenTransition, let window = observedWindow else { return }
            guard force || lastAppliedPlayerActive != desiredPlayerActive else { return }
            lastAppliedPlayerActive = desiredPlayerActive

            if desiredPlayerActive {
                if window.toolbar?.isVisible != false {
                    window.toolbar?.isVisible = false
                }
                if window.titleVisibility != .hidden {
                    window.titleVisibility = .hidden
                }
                if !window.titlebarAppearsTransparent {
                    window.titlebarAppearsTransparent = true
                }
                window.backgroundColor = .black
                if !window.styleMask.contains(.fullSizeContentView) {
                    window.styleMask.insert(.fullSizeContentView)
                }
            } else {
                if window.toolbar?.isVisible != true {
                    window.toolbar?.isVisible = true
                }
                if window.titleVisibility != .visible {
                    window.titleVisibility = .visible
                }
                if window.titlebarAppearsTransparent {
                    window.titlebarAppearsTransparent = false
                }
                window.backgroundColor = .windowBackgroundColor
            }
        }

        func detachObservers() {
            for obs in observers {
                NotificationCenter.default.removeObserver(obs)
            }
            observers.removeAll()
            observedWindow = nil
        }

        deinit {
            detachObservers()
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeNSView(context: Context) -> NSView {
        let view = NSView()
        let desired = isPlayerActive
        DispatchQueue.main.async {
            context.coordinator.attach(window: view.window, desired: desired)
        }
        return view
    }

    func updateNSView(_ nsView: NSView, context: Context) {
        let desired = isPlayerActive
        if context.coordinator.observedWindow === nsView.window &&
            context.coordinator.desiredPlayerActive == desired &&
            context.coordinator.lastAppliedPlayerActive == desired {
            return
        }
        DispatchQueue.main.async {
            context.coordinator.attach(window: nsView.window, desired: desired)
        }
    }

    static func dismantleNSView(_ nsView: NSView, coordinator: Coordinator) {
        coordinator.detachObservers()
    }
}
