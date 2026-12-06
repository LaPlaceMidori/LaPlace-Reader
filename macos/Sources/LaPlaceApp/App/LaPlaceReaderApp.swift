import AppKit
import LaPlaceCore
import SwiftUI

/// AppKit delegate handling Finder "Open With" file launches and clean `applicationWillTerminate`
/// teardown (graceful SQLite WAL checkpoint & TTS shutdown).
public final class LaPlaceAppDelegate: NSObject, NSApplicationDelegate {
    public func application(_ application: NSApplication, open urls: [URL]) {
        Task { @MainActor in
            AppState.shared.handleFinderOpenURLs(urls)
        }
    }

    public func applicationWillTerminate(_ notification: Notification) {
        MainActor.assumeIsolated {
            AppState.shared.ttsCoordinator.stop()
        }
        let database = MainActor.assumeIsolated { AppState.shared.database }
        let semaphore = DispatchSemaphore(value: 0)
        Task.detached(priority: .userInitiated) {
            _ = try? await database.checkpointWAL()
            await database.close()
            semaphore.signal()
        }
        _ = semaphore.wait(timeout: .now() + 2.0)
    }
}

@main
public struct LaPlaceReaderApp: App {
    @NSApplicationDelegateAdaptor(LaPlaceAppDelegate.self) private var appDelegate
    @State private var appState = AppState.shared

    public init() {}

    public var body: some Scene {
        // True single-window macOS application (Library, inline Reader, and inline Settings all in one window)
        Window("LaPlace Reader", id: "main") {
            MainWindowView(appState: appState)
                .dsAppearance(
                    eInk: appState.appearance.eInkMode,
                    oled: appState.appearance.oledTrueDark,
                    accent: appState.accentColor
                )
                .tint(appState.accentColor)
                .transaction { tx in
                    if appState.appearance.eInkMode {
                        tx.animation = nil
                        tx.disablesAnimations = true
                    }
                }
                .onOpenURL { url in
                    appState.handleFinderOpenURLs([url])
                }
                .frame(minWidth: 900, minHeight: 600)
        }
        .windowToolbarStyle(.unified(showsTitle: false))
        .defaultSize(width: 1180, height: 760)
        .handlesExternalEvents(matching: Set(["main", "laplace-reader"]))
        .commands {
            AppCommands(appState: appState)
        }
    }
}
