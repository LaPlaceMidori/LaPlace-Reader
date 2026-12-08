import AppKit
import LaPlaceCore
import LaPlaceEngine
import LaPlaceUI
import SwiftUI
import UniformTypeIdentifiers

/// Sidebar selection model: a top-level section, a root folder, or a tag filter.
private enum SidebarItem: Hashable {
    case section(MainSidebarSection)
    case group(Int64)
    case tag(Int64)
}

/// Primary single-window macOS shell:
/// - Library mode: unified toolbar (100% fixed button positions across every tab), translucent
///   sidebar with dynamic accent selection (阅读库 / 分组 / 标签 + unified footer), inline Settings,
///   ⌘K Spotlight palette, and drag-and-drop import.
/// - Reader mode: renders `ReaderWindowView` full-window inside the SAME window (no popup windows),
///   returning smoothly to the active library section via `← 书架` or `⌘[`.
public struct MainWindowView: View {
    @Bindable var appState: AppState

    @DSAmbient private var ambient
    @AppStorage("sidebar.groups.expanded") private var groupsExpanded: Bool = true
    @AppStorage("sidebar.tags.expanded") private var tagsExpanded: Bool = false
    @State private var columnVisibility: NavigationSplitViewVisibility = .all
    @State private var showSyncPopover: Bool = false
    @State private var showFooterSyncPopover: Bool = false
    @State private var showCreateFolderAlert: Bool = false
    @State private var createFolderParentId: Int64 = 0
    @State private var newFolderName: String = ""
    @State private var showCreateTagAlert: Bool = false
    @State private var newTagName: String = ""

    public init(appState: AppState) {
        self.appState = appState
    }

    private var eInk: Bool { appState.appearance.eInkMode }

    private var visibleLibrarySections: [MainSidebarSection] {
        var sections: [MainSidebarSection] = [.bookshelf]
        if appState.appearance.showNotesTab { sections.append(.notes) }
        if appState.appearance.showStatisticsTab { sections.append(.statistics) }
        if appState.appearance.showAITab { sections.append(.ai) }
        sections.append(.search)
        return sections
    }

    private var rootFolders: [BookGroup] {
        appState.groups
            .filter { $0.id != 0 && !$0.isDeleted && ($0.parentId == nil || $0.parentId == 0) }
            .sorted { UIFormatters.pinyinSortKey($0.name) < UIFormatters.pinyinSortKey($1.name) }
    }

    public var body: some View {
        ZStack {
            if let payload = appState.activeReaderPayload {
                ReaderWindowView(
                    appState: appState,
                    bookId: payload.bookId,
                    initialLocation: payload.initialLocation,
                    onClose: { appState.closeReader() }
                )
                .id(payload)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                NavigationSplitView(columnVisibility: $columnVisibility) {
                    sidebarView
                        .navigationSplitViewColumnWidth(
                            min: LPSidebarLayout.minWidth,
                            ideal: LPSidebarLayout.idealWidth,
                            max: LPSidebarLayout.maxWidth
                        )
                } detail: {
                    detailContent
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .dsCanvasBackground()
                        .toolbar {
                            mainToolbarContent
                        }
                }
                .navigationSplitViewStyle(.balanced)
                .preferredColorScheme(appState.preferredColorScheme)
                .background(
                    MainWindowChromeRestorer(
                        isActive: appState.activeReaderPayload == nil,
                        preferredColorScheme: appState.preferredColorScheme
                    )
                    .frame(width: 0, height: 0)
                )
            }

            if appState.isFileDropTargeted {
                DropImportOverlay()
                    .preferredColorScheme(appState.preferredColorScheme)
                    .allowsHitTesting(false)
                    .transition(.opacity)
            }

            if appState.showSearchPalette {
                SearchPaletteOverlay(appState: appState)
                    .preferredColorScheme(appState.preferredColorScheme)
                    .transition(.opacity)
                    .zIndex(5)
            }

            ToastOverlayView(
                toast: appState.toast.currentToast,
                eInkMode: eInk,
                onDismiss: { appState.toast.dismiss() }
            )
            .zIndex(10)
        }
        .dsAnimation(Theme.Motion.snappy, value: appState.isFileDropTargeted)
        .dsAnimation(Theme.Motion.snappy, value: appState.showSearchPalette)
        .onDrop(of: [.fileURL], isTargeted: $appState.isFileDropTargeted) { providers in
            handleFileDrop(providers)
        }
        .onAppear {
            applyLaunchArgumentsIfNeeded()
        }
        .onChange(of: appState.sidebarToggleTrigger) { _, _ in
            guard appState.activeReaderPayload == nil else { return }
            let next: NavigationSplitViewVisibility = columnVisibility == .detailOnly ? .all : .detailOnly
            if let anim = ambient.animation(LPTheme.Motion.snappy) {
                withAnimation(anim) { columnVisibility = next }
            } else {
                columnVisibility = next
            }
        }
        .onChange(of: appState.newFolderTrigger) { _, _ in
            let parentId = appState.selectedSidebarSection == .bookshelf ? appState.activeGroupId : 0
            presentCreateFolderAlert(parentId: parentId)
        }
        .task {
            await appState.bootstrap()
        }
        .sheet(isPresented: $appState.showImportDialog) {
            ImportDialogView(appState: appState, urls: appState.pendingImportURLs)
                .preferredColorScheme(appState.preferredColorScheme)
        }
        .alert("新建书架分组", isPresented: $showCreateFolderAlert) {
            TextField("分组名称", text: $newFolderName)
            Button("创建") {
                let trimmed = newFolderName.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !trimmed.isEmpty else { return }
                let parentId = createFolderParentId
                Task {
                    _ = try? await appState.groupRepo.insert(name: trimmed, parentId: parentId)
                    await appState.refreshGroups()
                    if parentId == 0 {
                        groupsExpanded = true
                    }
                }
            }
            Button("取消", role: .cancel) {}
        }
        .alert("新建标签", isPresented: $showCreateTagAlert) {
            TextField("标签名称", text: $newTagName)
            Button("创建") {
                let trimmed = newTagName.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !trimmed.isEmpty else { return }
                let colorRGB = LaPlacePalette.tagRGBPresets[appState.tags.count % LaPlacePalette.tagRGBPresets.count]
                Task {
                    _ = try? await appState.tagRepo.upsertTag(name: trimmed, colorRGB: colorRGB)
                    await appState.refreshTags()
                    tagsExpanded = true
                }
            }
            Button("取消", role: .cancel) {}
        }
        .alert(
            "检测到云端同步冲突",
            isPresented: Binding(
                get: { appState.pendingSyncConflict != nil },
                set: { if !$0 { appState.pendingSyncConflict = nil } }
            ),
            presenting: appState.pendingSyncConflict
        ) { _ in
            Button("智能合并") {
                Task { await appState.resolveSyncConflict(.mergeBoth) }
            }
            Button("以本地为准（上传）") {
                Task { await appState.resolveSyncConflict(.useLocal) }
            }
            Button("以云端为准（下载）") {
                Task { await appState.resolveSyncConflict(.useRemote) }
            }
            Button("取消", role: .cancel) {
                Task { await appState.resolveSyncConflict(.cancel) }
            }
        } message: { conflict in
            Text(
                "本地修改时间：\(UIFormatters.formatDate(conflict.localModified, includeTime: true))\n云端修改时间：\(UIFormatters.formatDate(conflict.remoteModified, includeTime: true))\n请选择处理方式：推荐「智能合并」保留双方书籍、笔记与阅读进度。"
            )
        }
    }

    // MARK: - Sidebar (custom dynamic-accent selection — zero static AppKit purple bleed)

    private var currentSidebarItem: SidebarItem {
        if appState.selectedSidebarSection == .bookshelf {
            if appState.activeGroupId != 0 { return .group(appState.activeGroupId) }
            if !appState.filterUntaggedOnly,
               appState.selectedTagFilterIds.count == 1,
               let id = appState.selectedTagFilterIds.first {
                return .tag(id)
            }
        }
        return .section(appState.selectedSidebarSection)
    }

    private func selectSidebarItem(_ newValue: SidebarItem) {
        switch newValue {
        case .section(let section):
            if section == .bookshelf {
                appState.activeGroupId = 0
                if appState.selectedTagFilterIds.count == 1 {
                    appState.selectedTagFilterIds.removeAll()
                }
            }
            appState.selectedSidebarSection = section
        case .group(let id):
            appState.selectedSidebarSection = .bookshelf
            appState.activeGroupId = id
        case .tag(let id):
            appState.selectedSidebarSection = .bookshelf
            appState.activeGroupId = 0
            appState.filterUntaggedOnly = false
            appState.selectedTagFilterIds = [id]
        }
    }

    @ViewBuilder
    private var sidebarView: some View {
        let groupCounts = Dictionary(grouping: appState.books.filter { !$0.isDeleted }, by: \.groupId).mapValues(\.count)
        let tagCounts: [Int64: Int] = {
            var counts: [Int64: Int] = [:]
            for (_, tags) in appState.bookTagsMap {
                for tag in tags { counts[tag.id, default: 0] += 1 }
            }
            return counts
        }()

        List {
            Section("阅读库") {
                ForEach(visibleLibrarySections) { section in
                    let item = SidebarItem.section(section)
                    SidebarNavRow(
                        title: section.title,
                        systemImage: section.systemImage,
                        badge: sidebarBadge(for: section),
                        isSelected: currentSidebarItem == item
                    ) {
                        selectSidebarItem(item)
                    }
                }
            }

            Section {
                if groupsExpanded {
                    if rootFolders.isEmpty {
                        LPSidebarEmptyActionRow("新建分组") {
                            presentCreateFolderAlert()
                        }
                    } else {
                        ForEach(rootFolders) { group in
                            let item = SidebarItem.group(group.id)
                            let isSelected = currentSidebarItem == item
                            SidebarNavRow(
                                title: group.name,
                                systemImage: isSelected ? "folder.fill" : "folder",
                                badge: groupCounts[group.id] ?? 0,
                                isSelected: isSelected
                            ) {
                                selectSidebarItem(item)
                            }
                        }
                    }
                }
            } header: {
                LPSidebarGroupHeader(
                    "分组",
                    count: groupsExpanded ? nil : rootFolders.count,
                    isExpanded: $groupsExpanded,
                    addHelp: "新建分组 (⌘⇧N)"
                ) {
                    groupsExpanded = true
                    presentCreateFolderAlert()
                }
            }

            Section {
                if tagsExpanded {
                    if appState.tags.isEmpty {
                        LPSidebarEmptyActionRow("新建标签") {
                            presentCreateTagAlert()
                        }
                    } else {
                        ForEach(appState.tags) { tag in
                            let item = SidebarItem.tag(tag.id)
                            let isSelected = currentSidebarItem == item
                            SidebarNavRow(
                                title: tag.name,
                                systemImage: "tag",
                                badge: tagCounts[tag.id] ?? 0,
                                isSelected: isSelected,
                                iconTint: isSelected ? nil : Color(laPlaceRGB: tag.colorRGB)
                            ) {
                                selectSidebarItem(item)
                            }
                        }
                    }
                }
            } header: {
                LPSidebarGroupHeader(
                    "标签",
                    count: tagsExpanded ? nil : appState.tags.count,
                    isExpanded: $tagsExpanded,
                    addHelp: "新建标签"
                ) {
                    tagsExpanded = true
                    presentCreateTagAlert()
                }
            }
        }
        .listStyle(.sidebar)
        .listItemTint(.monochrome)
        .scrollEdgeEffectStyle(ambient.flatChrome ? .hard : .soft, for: .top)
        .scrollEdgeEffectStyle(ambient.flatChrome ? .hard : .soft, for: .bottom)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            sidebarFooter
        }
        .navigationTitle("LaPlace Reader")
    }

    private func presentCreateFolderAlert(parentId: Int64 = 0) {
        createFolderParentId = parentId
        newFolderName = ""
        showCreateFolderAlert = true
    }

    private func presentCreateTagAlert() {
        newTagName = ""
        showCreateTagAlert = true
    }

    private func sidebarBadge(for section: MainSidebarSection) -> Int {
        switch section {
        case .bookshelf:
            return appState.books.count
        case .notes:
            return appState.noteCountsByBook.values.reduce(0, +)
        default:
            return 0
        }
    }

    // MARK: - Unified Sidebar Footer (Sync Capsule + App Switcher + Settings)

    private var syncFooterState: (icon: String, title: String, subtitle: String, tint: Color) {
        let snap = appState.syncSnapshot
        if !appState.syncPrefs.webDAV.enabled {
            return ("icloud.slash", "云同步未启用", "点按查看详情", .secondary)
        }
        if snap.isSyncing {
            return ("arrow.triangle.2.circlepath.icloud", "正在同步…", "\(Int((snap.progress * 100).rounded()))%", Theme.info)
        }
        if snap.phase == .conflict {
            return ("exclamationmark.icloud", "同步冲突", "请选择合并或覆盖方式", Theme.warning)
        }
        if let err = snap.errorMessage, !err.isEmpty {
            return ("exclamationmark.icloud", "同步失败", err, Theme.danger)
        }
        let last = appState.syncPrefs.lastSyncDate ?? snap.lastSyncTime
        return ("checkmark.icloud", "已同步", last == nil ? "尚未同步" : RelativeTime.string(from: last!), Theme.success)
    }

    private var sidebarFooter: some View {
        let state = syncFooterState
        return LPSidebarFooter(
            currentApp: .reader,
            isSettingsSelected: appState.selectedSidebarSection == .settings,
            settingsHelp: "设置 (⌘,)",
            onOpenSettings: {
                appState.openSettings()
            }
        ) {
            LPSidebarSyncCapsule(
                icon: state.icon,
                title: state.title,
                subtitle: state.subtitle,
                tint: state.tint,
                isSyncing: appState.syncSnapshot.isSyncing,
                helpText: "云同步状态与操作 (⌘R)"
            ) {
                showFooterSyncPopover.toggle()
            }
            .popover(isPresented: $showFooterSyncPopover, arrowEdge: .trailing) {
                SyncStatusPopover(appState: appState)
            }
        }
    }

    // MARK: - Detail View

    @ViewBuilder
    private var detailContent: some View {
        switch appState.selectedSidebarSection {
        case .bookshelf:
            BookshelfView(
                appState: appState,
                onOpenBook: { book, loc in
                    appState.requestOpenBook(book, location: loc)
                }
            )
        case .notes:
            NotesView(
                appState: appState,
                onOpenBook: { book, loc in
                    appState.requestOpenBook(book, location: loc)
                }
            )
        case .statistics:
            StatisticsDashboardView(
                appState: appState,
                onOpenBook: { book, loc in
                    appState.requestOpenBook(book, location: loc)
                }
            )
        case .ai:
            AIAssistantView(
                appState: appState,
                readingContext: nil,
                showQuickPrompts: true
            )
        case .search:
            GlobalSearchView(
                appState: appState,
                style: .page,
                onOpenBook: { book, loc in
                    appState.requestOpenBook(book, location: loc)
                },
                onSelectGroup: { group in
                    appState.activeGroupId = group.id
                    appState.selectedSidebarSection = .bookshelf
                },
                onSelectTag: { tag in
                    appState.activeGroupId = 0
                    appState.filterUntaggedOnly = false
                    appState.selectedTagFilterIds = [tag.id]
                    appState.selectedSidebarSection = .bookshelf
                }
            )
        case .settings:
            SettingsView(appState: appState)
        }
    }

    // MARK: - Fixed Native macOS Toolbar (100% identical items & coordinates on EVERY tab)

    @ToolbarContentBuilder
    private var mainToolbarContent: some ToolbarContent {
        ToolbarSpacer(.flexible, placement: .primaryAction)

        ToolbarItemGroup(placement: .primaryAction) {
            Button {
                appState.showSearchPalette = true
            } label: {
                Label("搜索", systemImage: "magnifyingglass")
            }
            .help("快速搜索 (⌘K)")

            Button {
                showSyncPopover.toggle()
            } label: {
                if appState.syncSnapshot.isSyncing {
                    ProgressView()
                        .controlSize(.small)
                        .frame(width: 16, height: 16)
                } else {
                    Label(
                        "同步",
                        systemImage: appState.syncPrefs.webDAV.enabled ? "arrow.triangle.2.circlepath.icloud" : "icloud"
                    )
                }
            }
            .help("云同步状态 (⌘R 立即同步)")
            .popover(isPresented: $showSyncPopover, arrowEdge: .bottom) {
                SyncStatusPopover(appState: appState)
            }

            Button {
                appState.presentImportPicker()
            } label: {
                Label("导入书籍", systemImage: "plus")
            }
            .help("导入书籍 (⌘O)")
        }
    }

    // MARK: - Launch Arguments & File Drop

    private func applyLaunchArgumentsIfNeeded() {
        guard !appState.didApplyLaunchArguments else { return }
        appState.didApplyLaunchArguments = true

        let args = ProcessInfo.processInfo.arguments
        for (idx, arg) in args.enumerated() {
            if arg == "--section", idx + 1 < args.count {
                let raw = args[idx + 1].trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                if let section = MainSidebarSection(rawValue: raw) {
                    appState.selectedSidebarSection = section
                }
            } else if arg.hasPrefix("--section=") {
                let raw = String(arg.dropFirst("--section=".count)).trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                if let section = MainSidebarSection(rawValue: raw) {
                    appState.selectedSidebarSection = section
                }
            } else if arg == "--open-settings" {
                appState.openSettings()
            } else if arg == "--settings-pane", idx + 1 < args.count {
                let raw = args[idx + 1].trimmingCharacters(in: .whitespacesAndNewlines)
                if let pane = SettingsPaneKind(rawValue: raw) {
                    appState.openSettings(pane: pane)
                }
            } else if arg.hasPrefix("--settings-pane=") {
                let raw = String(arg.dropFirst("--settings-pane=".count)).trimmingCharacters(in: .whitespacesAndNewlines)
                if let pane = SettingsPaneKind(rawValue: raw) {
                    appState.openSettings(pane: pane)
                }
            }
        }
    }

    private func handleFileDrop(_ providers: [NSItemProvider]) -> Bool {
        let validProviders = providers.filter { $0.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier) }
        guard !validProviders.isEmpty else { return false }

        Task {
            var droppedURLs: [URL] = []
            for provider in validProviders {
                let url: URL? = await withCheckedContinuation { continuation in
                    provider.loadItem(forTypeIdentifier: UTType.fileURL.identifier, options: nil) { item, _ in
                        if let data = item as? Data,
                           let str = String(data: data, encoding: .utf8),
                           let u = URL(string: str) {
                            continuation.resume(returning: u)
                        } else if let u = item as? URL {
                            continuation.resume(returning: u)
                        } else {
                            continuation.resume(returning: nil)
                        }
                    }
                }
                if let url { droppedURLs.append(url) }
            }
            if !droppedURLs.isEmpty {
                appState.stageImportFiles(droppedURLs)
            }
        }
        return true
    }
}

// MARK: - Unified Dynamic-Accent Sidebar Row (delegates directly to LaPlaceUI.LPSidebarRow)

private struct SidebarNavRow: View {
    let title: String
    let systemImage: String
    let badge: Int
    let isSelected: Bool
    var iconTint: Color? = nil
    let action: () -> Void

    var body: some View {
        LPSidebarRow(
            title,
            systemImage: systemImage,
            badge: badge > 0 ? badge : nil,
            isSelected: isSelected,
            iconTint: iconTint,
            action: action
        )
        .listRowInsets(LPSidebarLayout.rowInsets)
    }
}

// MARK: - Main Window Chrome Restorer (ensures clean toolbar & traffic lights after exiting inline Reader)

private struct MainWindowChromeRestorer: NSViewRepresentable {
    let isActive: Bool
    let preferredColorScheme: ColorScheme?

    final class HostView: NSView {
        var isActive: Bool = false
        var onWindowAttached: ((NSWindow) -> Void)?

        override func viewDidMoveToWindow() {
            super.viewDidMoveToWindow()
            guard isActive, let window else { return }
            onWindowAttached?(window)
        }
    }

    func makeNSView(context: Context) -> HostView {
        let view = HostView(frame: .zero)
        let active = isActive
        let scheme = preferredColorScheme
        view.isActive = active
        view.onWindowAttached = { window in
            guard active else { return }
            Self.restoreChrome(on: window, preferredColorScheme: scheme)
        }
        return view
    }

    func updateNSView(_ nsView: HostView, context: Context) {
        let active = isActive
        let scheme = preferredColorScheme
        nsView.isActive = active
        nsView.onWindowAttached = { window in
            guard active else { return }
            Self.restoreChrome(on: window, preferredColorScheme: scheme)
        }
        guard active, let window = nsView.window else { return }
        Self.restoreChrome(on: window, preferredColorScheme: scheme)
    }

    @MainActor
    private static var savedChromeDefaults: (transparent: Bool, separator: NSTitlebarSeparatorStyle)?

    @MainActor
    private static func restoreChrome(on window: NSWindow, preferredColorScheme: ColorScheme?) {
        if let defaults = savedChromeDefaults {
            if window.titlebarAppearsTransparent != defaults.transparent {
                window.titlebarAppearsTransparent = defaults.transparent
            }
            if window.titlebarSeparatorStyle != defaults.separator {
                window.titlebarSeparatorStyle = defaults.separator
            }
        } else {
            savedChromeDefaults = (window.titlebarAppearsTransparent, window.titlebarSeparatorStyle)
        }
        if window.title != "LaPlace Reader" {
            window.title = "LaPlace Reader"
        }
        if let toolbar = window.toolbar, !toolbar.isVisible {
            toolbar.isVisible = true
        }
        for buttonType in [NSWindow.ButtonType.closeButton, .miniaturizeButton, .zoomButton] {
            if let button = window.standardWindowButton(buttonType) {
                if button.isHidden { button.isHidden = false }
                if button.alphaValue < 0.99 { button.alphaValue = 1.0 }
            }
        }
        let targetAppearance: NSAppearance? = {
            switch preferredColorScheme {
            case .dark: return NSAppearance(named: .darkAqua)
            case .light: return NSAppearance(named: .aqua)
            case nil: return nil
            @unknown default: return nil
            }
        }()
        if window.appearance?.name != targetAppearance?.name {
            window.appearance = targetAppearance
        }
    }
}

// MARK: - Relative time helper (简体中文)

enum RelativeTime {
    private static let formatter: RelativeDateTimeFormatter = {
        let f = RelativeDateTimeFormatter()
        f.locale = Locale(identifier: "zh_Hans_CN")
        f.unitsStyle = .short
        return f
    }()

    static func string(from date: Date) -> String {
        if abs(date.timeIntervalSinceNow) < 45 { return "刚刚" }
        return formatter.localizedString(for: date, relativeTo: Date())
    }
}

// MARK: - Drop-to-import overlay

private struct DropImportOverlay: View {
    @DSAmbient private var ambient

    var body: some View {
        ZStack {
            (ambient.eInk ? ambient.surface(.canvas).opacity(0.85) : Color(nsColor: .shadowColor).opacity(0.24))
                .ignoresSafeArea()

            RoundedRectangle(cornerRadius: Theme.Radius.hero, style: .continuous)
                .strokeBorder(
                    ambient.accent,
                    style: StrokeStyle(lineWidth: 2.5, lineCap: .round, dash: [10, 8])
                )
                .padding(Theme.Space.l)

            GlassPanel(radius: Theme.Radius.hero, padding: Theme.Space.xxl) {
                VStack(spacing: Theme.Space.m) {
                    ZStack {
                        Circle()
                            .fill(ambient.eInk ? AnyShapeStyle(Color.primary.opacity(0.08)) : AnyShapeStyle(ambient.accentGradient))
                            .frame(width: 64, height: 64)
                        Image(systemName: "arrow.down.doc.fill")
                            .font(.system(size: 28, weight: .medium))
                            .foregroundStyle(ambient.eInk ? Color.primary : Color(nsColor: .alternateSelectedControlTextColor))
                            .symbolEffect(.bounce, options: .repeating.speed(0.5), isActive: !ambient.still)
                    }
                    Text("松开以导入电子书")
                        .dsTitle2()
                    HStack(spacing: Theme.Space.xs) {
                        ForEach(["EPUB", "PDF", "TXT", "FB2", "MOBI", "AZW3", "CBZ"], id: \.self) { fmt in
                            TintedChip(fmt, compact: true)
                        }
                    }
                }
            }
        }
    }
}

// MARK: - ⌘K palette overlay (backed by LaPlaceUI.LPCommandPaletteOverlay)

private struct SearchPaletteOverlay: View {
    @Bindable var appState: AppState

    var body: some View {
        LPCommandPaletteOverlay(
            maxWidth: 680,
            maxHeight: 520,
            topPadding: 72,
            wrapInGlassPanel: false,
            onDismiss: { appState.showSearchPalette = false }
        ) {
            GlobalSearchView(
                appState: appState,
                style: .palette,
                onOpenBook: { book, loc in
                    appState.showSearchPalette = false
                    appState.requestOpenBook(book, location: loc)
                },
                onSelectGroup: { group in
                    appState.showSearchPalette = false
                    appState.activeGroupId = group.id
                    appState.selectedSidebarSection = .bookshelf
                },
                onSelectTag: { tag in
                    appState.showSearchPalette = false
                    appState.activeGroupId = 0
                    appState.filterUntaggedOnly = false
                    appState.selectedTagFilterIds = [tag.id]
                    appState.selectedSidebarSection = .bookshelf
                },
                onDismiss: { appState.showSearchPalette = false }
            )
        }
    }
}
