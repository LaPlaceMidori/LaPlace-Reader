import LaPlaceCore
import LaPlaceUI
import SwiftUI

public enum SettingsPaneKind: String, CaseIterable, Identifiable, Hashable, Sendable {
    case appearance
    case reading
    case sync
    case ai
    case translation
    case tts
    case storage
    case searchImport
    case network
    case diagnostics

    public var id: String { rawValue }

    public var systemImage: String {
        switch self {
        case .appearance: return "paintpalette"
        case .reading: return "text.book.closed"
        case .sync: return "icloud.and.arrow.up"
        case .ai: return "sparkles"
        case .translation: return "globe"
        case .tts: return "waveform"
        case .storage: return "internaldrive"
        case .searchImport: return "doc.text.magnifyingglass"
        case .network: return "network.badge.shield.half.filled"
        case .diagnostics: return "stethoscope"
        }
    }

    public var title: String {
        switch self {
        case .appearance: return "外观"
        case .reading: return "阅读"
        case .sync: return "同步与备份"
        case .ai: return "AI 配置"
        case .translation: return "翻译"
        case .tts: return "听书"
        case .storage: return "存储"
        case .searchImport: return "搜索与导入"
        case .network: return "网络与安全"
        case .diagnostics: return "诊断与关于"
        }
    }

    fileprivate var descriptor: LPSettingsPaneDescriptor<SettingsPaneKind> {
        LPSettingsPaneDescriptor(
            id: self,
            title: title,
            subtitle: "",
            systemImage: systemImage
        )
    }
}

/// Inline single-window Settings hosted inside `MainWindowView`'s detail column,
/// backed directly by `LaPlaceUI.LPSettingsShell` (188pt rail + hairline + pane header).
public struct SettingsView: View {
    @Bindable var appState: AppState

    public init(appState: AppState) {
        self.appState = appState
    }

    private static let paneDescriptors: [LPSettingsPaneDescriptor<SettingsPaneKind>] =
        SettingsPaneKind.allCases.map(\.descriptor)

    public var body: some View {
        LPSettingsShell(
            selection: $appState.selectedSettingsPane,
            panes: Self.paneDescriptors,
            railTitle: "设置",
            railWidth: 188
        ) { pane in
            detail(for: pane)
        }
    }

    @ViewBuilder
    private func detail(for pane: SettingsPaneKind) -> some View {
        switch pane {
        case .appearance: AppearanceSettingsPane(appState: appState)
        case .reading: ReadingDefaultsSettingsPane(appState: appState)
        case .sync: SyncAndBackupSettingsPane(appState: appState)
        case .ai: AIConfigSettingsPane(appState: appState)
        case .translation: TranslationSettingsPane(appState: appState)
        case .tts: TTSSettingsPane(appState: appState)
        case .storage: StorageSettingsPane(appState: appState)
        case .searchImport: SearchAndImportSettingsPane(appState: appState)
        case .network: NetworkSecuritySettingsPane(appState: appState)
        case .diagnostics: DiagnosticsAboutSettingsPane(appState: appState)
        }
    }
}
