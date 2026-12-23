import AppKit
import DashCore
import SwiftUI

final class DashAppDelegate: NSObject, NSApplicationDelegate {
    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.regular)
        NSApp.activate(ignoringOtherApps: true)
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        true
    }
}

@main
struct DashMacApp: App {
    @NSApplicationDelegateAdaptor(DashAppDelegate.self) private var appDelegate
    @State private var model = DashViewModel()

    var body: some Scene {
        WindowGroup("DASH") {
            RootView(model: model)
                .preferredColorScheme(model.preferredColorScheme)
                .frame(minWidth: 960, minHeight: 620)
        }
        .windowStyle(.titleBar)
        .windowToolbarStyle(.unified(showsTitle: true))
        .defaultSize(width: 1280, height: 820)
        .commands {
            CommandGroup(replacing: .newItem) {}

            CommandMenu("Navigate") {
                Button("Home") { model.navigate(to: .home) }
                    .keyboardShortcut("1", modifiers: .command)
                Button("Search") { model.focusSearch() }
                    .keyboardShortcut("f", modifiers: .command)
                Button("Movies") { model.navigate(to: .movies) }
                    .keyboardShortcut("2", modifiers: .command)
                Button("TV Shows") { model.navigate(to: .series) }
                    .keyboardShortcut("3", modifiers: .command)
                Button("Live TV") { model.navigate(to: .live) }
                    .keyboardShortcut("4", modifiers: .command)
                Divider()
                Button("Continue Watching") { model.navigate(to: .continueWatching) }
                    .keyboardShortcut("5", modifiers: .command)
                Button("Favorites") { model.navigate(to: .favorites) }
                    .keyboardShortcut("6", modifiers: .command)
                Divider()
                Button("Refresh Catalogs") { model.refreshCatalogs() }
                    .keyboardShortcut("r", modifiers: .command)
                    .disabled(model.busy)
            }

            CommandMenu("Playback") {
                Button(model.playerController.isPlaying ? "Pause" : "Play") {
                    model.playerController.togglePlayPause()
                }
                .disabled(model.playback == nil)

                Button("Skip Back 10 Seconds") {
                    model.playerController.seekBy(deltaMs: -10_000)
                }
                .disabled(model.playback == nil)

                Button("Skip Forward 30 Seconds") {
                    model.playerController.seekBy(deltaMs: 30_000)
                }
                .disabled(model.playback == nil)

                Divider()

                Button(model.playerController.isMuted ? "Unmute" : "Mute") {
                    model.playerController.isMuted.toggle()
                }
                .disabled(model.playback == nil)

                Button(model.playerMinimized ? "Return to Full Player" : "Picture in Picture") {
                    if model.playerMinimized {
                        model.expandPlayer()
                    } else {
                        model.minimizePlayer()
                    }
                }
                .keyboardShortcut("p", modifiers: [.command, .shift])
                .disabled(model.playback == nil)

                Button("Stop Playback") {
                    model.exitPlayback()
                }
                .keyboardShortcut(".", modifiers: .command)
                .disabled(model.playback == nil)
            }
        }

        Settings {
            DashSettingsView(model: model, isWindowScene: true)
                .preferredColorScheme(model.preferredColorScheme)
                .frame(width: 680, height: 540)
        }
    }
}
