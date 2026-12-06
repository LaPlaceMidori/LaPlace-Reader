import LaPlaceCore
import SwiftUI

/// Native macOS MenuBar keyboard commands (`⌘,`, `⌘O`, `⌘K`, `⌘R`, `⌘\`, `⌘L`, `⌘1-6`, `⌘[`, `⌘+`/`⌘-`/`⌘0`).
public struct AppCommands: Commands {
    @Bindable var appState: AppState

    public init(appState: AppState) {
        self.appState = appState
    }

    public var body: some Commands {
        CommandGroup(replacing: .appSettings) {
            Button("设置…") {
                appState.openSettings()
            }
            .keyboardShortcut(",", modifiers: [.command])
        }

        CommandGroup(replacing: .newItem) {
            Button("导入书籍…") {
                appState.presentImportPicker()
            }
            .keyboardShortcut("o", modifiers: [.command])

            Button("新建书架分组") {
                appState.navigateToSection(.bookshelf)
                appState.newFolderTrigger += 1
            }
            .keyboardShortcut("n", modifiers: [.command, .shift])

            Divider()

            Button("立即同步") {
                Task { await appState.triggerSync(direction: .both, trigger: .manual) }
            }
            .keyboardShortcut("r", modifiers: [.command])
        }

        CommandMenu("导航") {
            Button("书架") {
                appState.navigateToSection(.bookshelf)
            }
            .keyboardShortcut("1", modifiers: [.command])

            Button("笔记") {
                appState.navigateToSection(.notes)
            }
            .keyboardShortcut("2", modifiers: [.command])

            Button("统计") {
                appState.navigateToSection(.statistics)
            }
            .keyboardShortcut("3", modifiers: [.command])

            Button("AI 助手") {
                appState.navigateToSection(.ai)
            }
            .keyboardShortcut("4", modifiers: [.command])

            Button("搜索页面") {
                appState.navigateToSection(.search)
                appState.focusedSearchTrigger += 1
            }
            .keyboardShortcut("5", modifiers: [.command])

            Button("设置") {
                appState.openSettings()
            }
            .keyboardShortcut("6", modifiers: [.command])

            Divider()

            Button("快速搜索…") {
                appState.showSearchPalette.toggle()
            }
            .keyboardShortcut("k", modifiers: [.command])

            Button("切换侧边栏") {
                appState.sidebarToggleTrigger += 1
            }
            .keyboardShortcut("\\", modifiers: [.command])
            .disabled(appState.activeReaderPayload != nil)

            Button("切换 AI 助手面板") {
                appState.aiPanelToggleTrigger += 1
            }
            .keyboardShortcut("l", modifiers: [.command])
        }

        CommandMenu("阅读") {
            Button("返回书架") {
                appState.closeReader()
            }
            .keyboardShortcut("[", modifiers: [.command])
            .disabled(appState.activeReaderPayload == nil)

            Divider()

            Button("放大字号") {
                appState.adjustFontSize(delta: 1.5)
            }
            .keyboardShortcut("+", modifiers: [.command])

            Button("缩小字号") {
                appState.adjustFontSize(delta: -1.5)
            }
            .keyboardShortcut("-", modifiers: [.command])

            Button("重置默认字号") {
                appState.resetFontSize()
            }
            .keyboardShortcut("0", modifiers: [.command])
        }
    }
}
