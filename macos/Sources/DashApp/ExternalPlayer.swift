import AppKit
import DashCore
import Foundation

struct ExternalPlayerApp: Identifiable, Hashable {
    let id: String
    let name: String
    let appURL: URL
    let supportsMagnet: Bool
}

enum ExternalPlayerManager {
    private static let candidates: [(name: String, bundleIDs: [String], paths: [String], magnet: Bool)] = [
        ("IINA", ["com.colliderli.iina"], ["/Applications/IINA.app"], false),
        ("VLC", ["org.videolan.vlc"], ["/Applications/VLC.app"], false),
        ("Infuse", ["com.firecore.infuse"], ["/Applications/Infuse.app"], false),
        ("Stremio", ["com.stremio.stremio", "com.smartcode.stremio"], ["/Applications/Stremio.app"], true),
        ("QuickTime Player", ["com.apple.QuickTimePlayerX"], ["/System/Applications/QuickTime Player.app"], false)
    ]

    static func installedPlayers() -> [ExternalPlayerApp] {
        var found: [ExternalPlayerApp] = []
        let fm = FileManager.default
        for entry in candidates {
            var resolvedURL: URL?
            for bundleID in entry.bundleIDs {
                if let url = NSWorkspace.shared.urlForApplication(withBundleIdentifier: bundleID) {
                    resolvedURL = url
                    break
                }
            }
            if resolvedURL == nil {
                for path in entry.paths where fm.fileExists(atPath: path) {
                    resolvedURL = URL(fileURLWithPath: path)
                    break
                }
            }
            if let appURL = resolvedURL {
                found.append(ExternalPlayerApp(id: entry.name, name: entry.name, appURL: appURL, supportsMagnet: entry.magnet))
            }
        }
        return found
    }

    @MainActor
    static func open(source: Source, preferredName: String = "Auto") -> Bool {
        let targetString = source.url ?? source.magnet
        guard let targetString, let targetURL = URL(string: targetString) else { return false }

        if source.isTorrent {
            if let player = pickPlayer(named: preferredName, forMagnet: true) {
                let config = NSWorkspace.OpenConfiguration()
                NSWorkspace.shared.open([targetURL], withApplicationAt: player.appURL, configuration: config)
                return true
            }
            return NSWorkspace.shared.open(targetURL)
        }

        if let player = pickPlayer(named: preferredName, forMagnet: false) {
            let config = NSWorkspace.OpenConfiguration()
            NSWorkspace.shared.open([targetURL], withApplicationAt: player.appURL, configuration: config)
            return true
        }
        return NSWorkspace.shared.open(targetURL)
    }

    @MainActor
    static func openInSpecificPlayer(source: Source, player: ExternalPlayerApp) -> Bool {
        guard let targetString = source.url ?? source.magnet,
              let targetURL = URL(string: targetString) else { return false }
        let config = NSWorkspace.OpenConfiguration()
        NSWorkspace.shared.open([targetURL], withApplicationAt: player.appURL, configuration: config)
        return true
    }

    private static func pickPlayer(named preferred: String, forMagnet: Bool) -> ExternalPlayerApp? {
        let players = installedPlayers()
        if preferred != "Auto", let exact = players.first(where: { $0.name == preferred }) {
            if !forMagnet || exact.supportsMagnet { return exact }
        }
        if forMagnet {
            return players.first(where: { $0.supportsMagnet })
        }
        return players.first(where: { $0.name == "IINA" || $0.name == "VLC" || $0.name == "Infuse" }) ?? players.first
    }
}
