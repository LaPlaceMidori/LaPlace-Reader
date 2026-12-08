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
        let (database, syncCoordinator, webDAVConfig, shouldBackgroundSync) = MainActor.assumeIsolated {
            let state = AppState.shared
            state.ttsCoordinator.stop()
            let shouldSync = state.syncPrefs.webDAV.enabled
                && state.syncPrefs.syncOnBackground
                && state.hasUnsyncedLocalChanges
                && !state.syncPrefs.webDAV.url.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                && !state.syncSnapshot.isSyncing
            return (state.database, state.syncCoordinator, state.syncPrefs.webDAV, shouldSync)
        }
        let semaphore = DispatchSemaphore(value: 0)
        Task.detached(priority: .userInitiated) {
            if shouldBackgroundSync {
                _ = try? await syncCoordinator.sync(
                    config: webDAVConfig,
                    direction: .both,
                    trigger: .background
                )
            }
            _ = try? await database.checkpointWAL()
            await database.close()
            semaphore.signal()
        }
        let timeoutSeconds: TimeInterval = shouldBackgroundSync ? 4.0 : 2.0
        _ = semaphore.wait(timeout: .now() + timeoutSeconds)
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
