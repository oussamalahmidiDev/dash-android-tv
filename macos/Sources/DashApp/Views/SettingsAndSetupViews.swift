import CTorrentBridge
import DashCore
import SwiftUI

struct WelcomeSetupView: View {
    @Bindable var model: DashViewModel

    @State private var addIptv = false
    @State private var addTorrentio = false

    var body: some View {
        ZStack {
            DashPrismBackground()
                .opacity(0.22)
                .ignoresSafeArea()

            VStack(spacing: 24) {
                VStack(spacing: 10) {
                    DashBrandMark(size: 46)
                    Text("Welcome to DASH")
                        .font(.system(size: 28, weight: .bold, design: .rounded))
                    Text("Choose the catalogs and sources you’d like to start with. You can customize everything later in Settings.")
                        .font(.body)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: 440)
                }

                VStack(spacing: 0) {
                    setupRow(
                        icon: "film.stack",
                        title: "Cinemeta",
                        subtitle: "Movie and TV show catalogs, search, and metadata.",
                        trailing: {
                            Text("Included")
                                .font(.caption.weight(.semibold))
                                .padding(.horizontal, 9)
                                .padding(.vertical, 3)
                                .background(Color.accentColor.opacity(0.16), in: Capsule())
                                .foregroundStyle(Color.accentColor)
                        }
                    )
                    Divider().padding(.leading, 54)
                    setupRow(
                        icon: "dot.radiowaves.left.and.right",
                        title: "IPTV.org",
                        subtitle: "Public live television channels from around the world.",
                        trailing: {
                            Toggle("", isOn: $addIptv)
                                .labelsHidden()
                                .toggleStyle(.switch)
                                .disabled(model.busy)
                        }
                    )
                    Divider().padding(.leading, 54)
                    setupRow(
                        icon: "puzzlepiece.extension",
                        title: "Torrentio",
                        subtitle: "Community stream provider for movies and TV shows.",
                        trailing: {
                            Toggle("", isOn: $addTorrentio)
                                .labelsHidden()
                                .toggleStyle(.switch)
                                .disabled(model.busy)
                        }
                    )
                }
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                        .strokeBorder(Color.primary.opacity(0.12), lineWidth: 1)
                )
                .frame(maxWidth: 500)

                if model.busy {
                    HStack(spacing: 10) {
                        ProgressView().controlSize(.small)
                        Text("Setting up your sources…")
                            .foregroundStyle(.secondary)
                    }
                }

                if !model.setupErrors.isEmpty {
                    VStack(spacing: 4) {
                        ForEach(model.setupErrors, id: \.self) { err in
                            Text(err)
                                .font(.caption)
                                .foregroundStyle(.red)
                        }
                    }
                }

                HStack(spacing: 12) {
                    Button("Skip Optional Sources") {
                        model.finishSetup(addIptv: false, addTorrentio: false)
                    }
                    .controlSize(.large)
                    .disabled(model.busy)

                    Button("Continue") {
                        model.finishSetup(addIptv: addIptv, addTorrentio: addTorrentio)
                    }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.large)
                    .disabled(model.busy)
                }
            }
            .padding(36)
        }
    }

    private func setupRow<Trailing: View>(
        icon: String,
        title: String,
        subtitle: String,
        @ViewBuilder trailing: () -> Trailing
    ) -> some View {
        HStack(spacing: 14) {
            Image(systemName: icon)
                .font(.title3)
                .foregroundStyle(Color.accentColor)
                .frame(width: 28)

            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.headline)
                Text(subtitle).font(.caption).foregroundStyle(.secondary)
            }
            Spacer()
            trailing()
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
    }
}

// MARK: - Native macOS Settings View

struct DashSettingsView: View {
    @Bindable var model: DashViewModel
    let isWindowScene: Bool

    var body: some View {
        if isWindowScene {
            TabView(selection: $model.selectedSettingsSection) {
                IPTVSettingsTab(model: model)
                    .tabItem { Label("IPTV", systemImage: "antenna.radiowaves.left.and.right") }
                    .tag(SettingsSection.iptv)

                AddonsSettingsTab(model: model)
                    .tabItem { Label("Add-ons", systemImage: "puzzlepiece.extension") }
                    .tag(SettingsSection.addons)

                PlaybackSettingsTab(model: model)
                    .tabItem { Label("Playback", systemImage: "play.rectangle") }
                    .tag(SettingsSection.playback)
            }
            .padding(12)
        } else {
            VStack(spacing: 0) {
                HStack {
                    Picker("Settings Section", selection: $model.selectedSettingsSection) {
                        ForEach(SettingsSection.allCases) { section in
                            Label(section.rawValue, systemImage: section.systemImage).tag(section)
                        }
                    }
                    .pickerStyle(.segmented)
                    .labelsHidden()
                    .frame(maxWidth: 420)
                }
                .padding(.top, 16)
                .padding(.bottom, 8)

                Group {
                    switch model.selectedSettingsSection {
                    case .iptv:
                        IPTVSettingsTab(model: model)
                    case .addons:
                        AddonsSettingsTab(model: model)
                    case .playback:
                        PlaybackSettingsTab(model: model)
                    }
                }
                .frame(maxWidth: 760)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            .navigationTitle("Settings")
        }
    }
}

private struct SettingsStatusBanner: View {
    let status: SettingsStatus

    var body: some View {
        HStack(spacing: 10) {
            switch status.phase {
            case .working:
                ProgressView().controlSize(.small)
            case .success:
                Image(systemName: "checkmark.circle.fill").foregroundStyle(.green)
            case .error:
                Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.red)
            }
            Text(status.message)
                .font(.callout)
            Spacer()
        }
        .padding(.vertical, 4)
    }
}

// MARK: - IPTV Tab

private struct IPTVSettingsTab: View {
    @Bindable var model: DashViewModel

    @State private var playlistURL = ""
    @State private var guideURL = ""
    @State private var allowHttp = false
    @State private var editingPlaylist: Playlist? = nil

    var body: some View {
        Form {
            if let status = model.settingsStatus, status.section == .iptv {
                Section {
                    SettingsStatusBanner(status: status)
                }
            }

            Section(editingPlaylist == nil ? "Add IPTV Playlist" : "Edit IPTV Playlist") {
                TextField("M3U Playlist URL", text: $playlistURL, prompt: Text("https://example.com/playlist.m3u"))
                    .textFieldStyle(.roundedBorder)

                TextField("XMLTV Guide URL (Optional)", text: $guideURL, prompt: Text("https://example.com/guide.xml.gz"))
                    .textFieldStyle(.roundedBorder)

                Toggle("Allow insecure HTTP feeds & streams", isOn: $allowHttp)

                HStack {
                    Button(editingPlaylist == nil ? "Add Playlist" : "Save Playlist") {
                        let current = editingPlaylist
                        model.importPlaylist(url: playlistURL, guide: guideURL, allowHttp: allowHttp, openGroupsAfter: false, editing: current) {
                            editingPlaylist = nil
                            playlistURL = ""
                            guideURL = ""
                            allowHttp = false
                        }
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(model.busy || playlistURL.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)

                    if editingPlaylist != nil {
                        Button("Cancel") {
                            editingPlaylist = nil
                            playlistURL = ""
                            guideURL = ""
                            allowHttp = false
                        }
                        .disabled(model.busy)
                    }

                    Spacer()

                    if model.local.hasPlaylists {
                        Button("Classify Groups…") {
                            model.navigate(to: .iptvGroups)
                        }
                        .disabled(model.busy)

                        Button("Refresh All") {
                            model.refreshAllPlaylists()
                        }
                        .disabled(model.busy || model.local.activeFeeds.isEmpty)
                    }
                }
            }

            if model.local.hasPlaylists {
                Section("Merged Catalog Summary") {
                    LabeledContent("Active Playlists", value: "\(model.local.activeFeeds.count) of \(model.local.feeds.count)")
                    LabeledContent("Merged Entries", value: "\(model.cachedMergedEntries.count)")
                    LabeledContent("Live Channels", value: "\(model.cachedLiveTitles.count)")
                    LabeledContent("EPG Programmes", value: "\(model.local.guide.count)")
                }

                Section("Imported Playlists (\(model.local.feeds.count))") {
                    ForEach(model.local.feeds) { feed in
                        let pl = feed.playlist
                        HStack(alignment: .center, spacing: 12) {
                            VStack(alignment: .leading, spacing: 3) {
                                HStack(spacing: 6) {
                                    Text(pl.displayName)
                                        .font(.body.weight(.semibold))
                                        .foregroundStyle(pl.enabled ? .primary : .secondary)
                                    if !pl.enabled {
                                        Text("Disabled")
                                            .font(.caption2.weight(.medium))
                                            .padding(.horizontal, 6)
                                            .padding(.vertical, 1)
                                            .background(Color.secondary.opacity(0.18), in: Capsule())
                                            .foregroundStyle(.secondary)
                                    }
                                }
                                let guideLabel = pl.guide.isEmpty ? "" : " · EPG (\(feed.guide.count))"
                                Text("\(feed.entries.count) entries · \(pl.allowHttp ? "HTTP allowed" : "HTTPS only")\(guideLabel)")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                Text(pl.url)
                                    .font(.caption2)
                                    .foregroundStyle(.tertiary)
                                    .lineLimit(1)
                                    .truncationMode(.middle)
                            }

                            Spacer()

                            Button(pl.enabled ? "Disable" : "Enable") {
                                model.togglePlaylist(pl)
                            }
                            .disabled(model.busy)

                            Button("Refresh") {
                                model.refreshPlaylist(pl)
                            }
                            .disabled(model.busy)

                            Button("Edit") {
                                editingPlaylist = pl
                                playlistURL = pl.url
                                guideURL = pl.guide
                                allowHttp = pl.allowHttp
                            }
                            .disabled(model.busy)

                            Button("Remove", role: .destructive) {
                                if editingPlaylist?.key == pl.key {
                                    editingPlaylist = nil
                                    playlistURL = ""
                                    guideURL = ""
                                    allowHttp = false
                                }
                                model.removePlaylist(pl)
                            }
                            .disabled(model.busy)
                        }
                        .padding(.vertical, 3)
                    }
                }
            }
        }
        .formStyle(.grouped)
    }
}

// MARK: - Add-ons Tab

private struct AddonsSettingsTab: View {
    @Bindable var model: DashViewModel

    @State private var manifestURL = ""
    @State private var allowHttp = false
    @State private var editingAddon: Addon? = nil

    var body: some View {
        Form {
            if let status = model.settingsStatus, status.section == .addons {
                Section {
                    SettingsStatusBanner(status: status)
                }
            }

            Section("Install Stremio Add-on") {
                TextField("Manifest URL", text: $manifestURL, prompt: Text("https://addon.example/manifest.json"))
                    .textFieldStyle(.roundedBorder)

                Toggle("Allow HTTP for this add-on", isOn: $allowHttp)

                HStack {
                    Button("Install Add-on") {
                        let url = manifestURL
                        model.installAddon(url: url, allowHttp: allowHttp) {
                            manifestURL = ""
                            allowHttp = false
                        }
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(model.busy || manifestURL.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)

                    Spacer()

                    Button("Refresh All Catalogs") {
                        model.refreshCatalogs()
                    }
                    .disabled(model.busy || model.addons.isEmpty)
                }
            }

            Section("Installed Add-ons (\(model.addons.count))") {
                if model.addons.isEmpty {
                    Text("No add-ons installed.")
                        .foregroundStyle(.secondary)
                } else {
                    ForEach(model.addons) { addon in
                        HStack(spacing: 12) {
                            Toggle("", isOn: Binding(
                                get: { addon.enabled },
                                set: { _ in model.toggleAddon(addon) }
                            ))
                            .labelsHidden()
                            .toggleStyle(.switch)

                            VStack(alignment: .leading, spacing: 3) {
                                HStack(spacing: 6) {
                                    Text(addon.name)
                                        .font(.headline)
                                    let caps = addon.resources.map(\.name).joined(separator: ", ")
                                    if !caps.isEmpty {
                                        Text(caps)
                                            .font(.caption2)
                                            .foregroundStyle(.secondary)
                                            .padding(.horizontal, 6)
                                            .padding(.vertical, 2)
                                            .background(Color.primary.opacity(0.06), in: Capsule())
                                    }
                                }
                                Text(addon.url)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                    .lineLimit(1)
                                    .truncationMode(.middle)
                            }

                            Spacer()

                            Button("Edit") {
                                editingAddon = addon
                            }
                            .buttonStyle(.bordered)
                            .controlSize(.small)

                            Button(role: .destructive) {
                                model.removeAddon(addon)
                            } label: {
                                Image(systemName: "trash")
                            }
                            .buttonStyle(.bordered)
                            .controlSize(.small)
                            .help("Remove \(addon.name)")
                        }
                        .padding(.vertical, 3)
                    }
                }
            }
        }
        .formStyle(.grouped)
        .sheet(item: $editingAddon) { addon in
            EditAddonSheet(model: model, addon: addon)
        }
    }
}

private struct EditAddonSheet: View {
    @Bindable var model: DashViewModel
    let addon: Addon
    @Environment(\.dismiss) private var dismiss

    @State private var url: String
    @State private var allowHttp: Bool

    init(model: DashViewModel, addon: Addon) {
        self.model = model
        self.addon = addon
        self._url = State(initialValue: addon.url)
        self._allowHttp = State(initialValue: addon.allowHttp)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("Edit \(addon.name)")
                .font(.headline)
            TextField("Manifest URL", text: $url)
                .textFieldStyle(.roundedBorder)
            Toggle("Allow HTTP", isOn: $allowHttp)
            HStack {
                Spacer()
                Button("Cancel") { dismiss() }
                    .keyboardShortcut(.cancelAction)
                Button("Save") {
                    model.updateAddon(addon, newUrl: url, allowHttp: allowHttp) {
                        dismiss()
                    }
                }
                .buttonStyle(.borderedProminent)
                .keyboardShortcut(.defaultAction)
                .disabled(model.busy || url.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
        }
        .padding(20)
        .frame(width: 460)
    }
}

// MARK: - Playback & Appearance Tab

private struct PlaybackSettingsTab: View {
    @Bindable var model: DashViewModel
    @State private var confirmReset = false
    @State private var cacheBytes: Int64 = 0

    private var torrentCacheRoot: URL {
        (FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory)
            .appendingPathComponent("DASH-Torrents", isDirectory: true)
    }

    private func refreshCacheSize() {
        let path = torrentCacheRoot.path
        DispatchQueue.global(qos: .utility).async {
            let bytes = path.withCString { dash_torrent_cache_size_bytes($0) }
            DispatchQueue.main.async {
                cacheBytes = bytes
            }
        }
    }

    private func clearStreamCache() {
        let path = torrentCacheRoot.path
        DispatchQueue.global(qos: .utility).async {
            path.withCString { dash_torrent_cache_clear($0) }
            DispatchQueue.main.async {
                cacheBytes = 0
            }
        }
    }

    private let qualities = ["4K", "1080p", "720p"]
    private let audioLanguages = ["Auto", "English", "Français", "Español", "Deutsch", "العربية", "Italiano", "Português"]
    private let subtitleLanguages = ["Off", "English", "Français", "Español", "Deutsch", "العربية", "Italiano", "Português"]

    var body: some View {
        let externalPlayers = ["Auto"] + ExternalPlayerManager.installedPlayers().map(\.name)

        Form {
            Section("Appearance") {
                Picker("Theme", selection: $model.appearance) {
                    ForEach(AppAppearance.allCases, id: \.self) { mode in
                        Text(mode.label).tag(mode)
                    }
                }
                .pickerStyle(.segmented)
                .onChange(of: model.appearance) { _, _ in model.savePreferences() }
            }

            Section("Playback Preferences") {
                Picker("Default Quality", selection: $model.defaultQuality) {
                    ForEach(qualities, id: \.self) { Text($0).tag($0) }
                }
                .onChange(of: model.defaultQuality) { _, _ in model.savePreferences() }

                Picker("Default Audio Language", selection: $model.defaultAudioLanguage) {
                    ForEach(audioLanguages, id: \.self) { Text($0).tag($0) }
                }
                .onChange(of: model.defaultAudioLanguage) { _, _ in model.savePreferences() }

                Picker("Default Subtitles", selection: $model.defaultSubtitleLanguage) {
                    ForEach(subtitleLanguages, id: \.self) { Text($0).tag($0) }
                }
                .onChange(of: model.defaultSubtitleLanguage) { _, _ in model.savePreferences() }

                Toggle("Automatically try fallback source on error", isOn: $model.autoFallbackSource)
                    .onChange(of: model.autoFallbackSource) { _, _ in model.savePreferences() }

                Toggle("Enable Torrent / Magnet Sources (P2P)", isOn: $model.p2p)
                    .onChange(of: model.p2p) { _, _ in model.savePreferences() }

                Picker("External Player", selection: $model.preferredExternalPlayer) {
                    ForEach(externalPlayers, id: \.self) { Text($0).tag($0) }
                }
                .onChange(of: model.preferredExternalPlayer) { _, _ in model.savePreferences() }
            }

            Section("Subtitle Appearance") {
                Picker("Text Size", selection: $model.subtitleFontSize) {
                    Text("Small").tag(18)
                    Text("Medium").tag(22)
                    Text("Large").tag(28)
                }
                .pickerStyle(.segmented)
                .onChange(of: model.subtitleFontSize) { _, _ in model.savePreferences() }

                Picker("Backdrop", selection: $model.subtitleBgAlpha) {
                    Text("Dark Box").tag(0.78)
                    Text("Soft Box").tag(0.45)
                    Text("No Box").tag(0.0)
                }
                .pickerStyle(.segmented)
                .onChange(of: model.subtitleBgAlpha) { _, _ in model.savePreferences() }

                // Live Preview
                ZStack {
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .fill(Color.black.opacity(0.85))
                        .frame(height: 62)
                    Text("Subtitle preview — DASH for macOS")
                        .font(.system(size: CGFloat(model.subtitleFontSize), weight: .semibold))
                        .foregroundStyle(.white)
                        .shadow(color: .black.opacity(0.9), radius: 2, y: 1)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 5)
                        .background(
                            Color.black.opacity(model.subtitleBgAlpha),
                            in: RoundedRectangle(cornerRadius: 6, style: .continuous)
                        )
                }
            }

            Section("Stream Cache") {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Persistent Stream Cache")
                            .font(.body.weight(.medium))
                        Text("Keeps up to 400 MB of recent torrent pieces & metadata on disk for instant resume.")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                    Text(ByteCountFormatter.string(fromByteCount: cacheBytes, countStyle: .file))
                        .font(.callout.monospacedDigit())
                        .foregroundStyle(.secondary)
                    Button("Clear Cache") {
                        clearStreamCache()
                    }
                    .disabled(cacheBytes == 0)
                }
            }

            Section("Reset") {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Reset DASH")
                            .font(.body.weight(.medium))
                        Text("Clears add-ons, IPTV playlists, watch history, and preferences.")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button("Reset DASH…", role: .destructive) {
                        confirmReset = true
                    }
                }
            }
        }
        .formStyle(.grouped)
        .onAppear { refreshCacheSize() }
        .confirmationDialog(
            "Reset DASH?",
            isPresented: $confirmReset,
            titleVisibility: .visible
        ) {
            Button("Reset Everything", role: .destructive) {
                model.resetDash()
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("All saved add-ons, playlists, favorites, and playback progress will be removed and setup will run again.")
        }
    }
}
