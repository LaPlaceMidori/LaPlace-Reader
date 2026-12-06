import LaPlaceCore
import LaPlaceEngine
import LaPlaceUI
import SwiftUI

public enum ReaderSidebarTab: String, CaseIterable, Identifiable, Sendable {
    case toc
    case bookmarks
    case search

    public var id: String { rawValue }

    public var title: String {
        switch self {
        case .toc: return "目录"
        case .bookmarks: return "书签"
        case .search: return "搜索"
        }
    }

    public var icon: String {
        switch self {
        case .toc: return "list.bullet.indent"
        case .bookmarks: return "bookmark"
        case .search: return "magnifyingglass"
        }
    }
}

/// 3-tab Reader Inspector Sidebar:
/// 1. Hierarchical expandable Table of Contents with active chapter highlight
/// 2. Bookmarks list with chapter & date info, jump, and delete
/// 3. In-book full-text search with snippet match highlighting
///
/// Visual language: a translucent *sidebar* (material supplied by the host window, not floating glass), a custom
/// icon-capsule switcher with a sliding indicator, solid tinted rows / cards, no list dividers.
public struct ReaderSidebarView: View {
    @Binding public var selectedTab: ReaderSidebarTab
    public let tocItems: [BookTOCItem]
    public let currentChapterIndex: Int
    public let bookmarks: [BookNote]
    @Binding public var searchQuery: String
    public let searchResults: [BookSearchHit]
    public let isSearching: Bool

    public let onSelectTOCItem: (BookTOCItem) -> Void
    public let onSelectBookmark: (BookNote) -> Void
    public let onDeleteBookmark: (BookNote) -> Void
    public let onSearchSubmit: (String) -> Void
    public let onSelectSearchHit: (BookSearchHit) -> Void

    @FocusState private var isSearchFieldFocused: Bool
    @State private var collapsedTOCIDs: Set<String> = []
    @Namespace private var tabIndicator
    @DSAmbient private var ambient

    public init(
        selectedTab: Binding<ReaderSidebarTab>,
        tocItems: [BookTOCItem],
        currentChapterIndex: Int,
        bookmarks: [BookNote],
        searchQuery: Binding<String>,
        searchResults: [BookSearchHit],
        isSearching: Bool,
        onSelectTOCItem: @escaping (BookTOCItem) -> Void,
        onSelectBookmark: @escaping (BookNote) -> Void,
        onDeleteBookmark: @escaping (BookNote) -> Void,
        onSearchSubmit: @escaping (String) -> Void,
        onSelectSearchHit: @escaping (BookSearchHit) -> Void
    ) {
        self._selectedTab = selectedTab
        self.tocItems = tocItems
        self.currentChapterIndex = currentChapterIndex
        self.bookmarks = bookmarks
        self._searchQuery = searchQuery
        self.searchResults = searchResults
        self.isSearching = isSearching
        self.onSelectTOCItem = onSelectTOCItem
        self.onSelectBookmark = onSelectBookmark
        self.onDeleteBookmark = onDeleteBookmark
        self.onSearchSubmit = onSearchSubmit
        self.onSelectSearchHit = onSelectSearchHit
    }

    public var body: some View {
        VStack(spacing: 0) {
            tabSwitcher
                .padding(.horizontal, Theme.Space.m)
                .padding(.top, Theme.Space.m)
                .padding(.bottom, Theme.Space.s + 2)

            Rectangle()
                .fill(ambient.hairline)
                .frame(height: ambient.hairlineWidth)

            Group {
                switch selectedTab {
                case .toc:
                    tocTabView
                case .bookmarks:
                    bookmarksTabView
                case .search:
                    searchTabView
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .frame(minWidth: 240, idealWidth: 275, maxWidth: 340)
        // Background intentionally clear: the window hosts this view inside its own sidebar material.
        .onChange(of: selectedTab) { _, newTab in
            if newTab == .search {
                isSearchFieldFocused = true
            }
        }
    }

    // MARK: - Tab switcher (icon capsule with sliding indicator)

    private var tabSwitcher: some View {
        HStack(spacing: 2) {
            ForEach(ReaderSidebarTab.allCases) { tab in
                tabButton(tab)
            }
        }
        .padding(3)
        .background(
            Capsule(style: .continuous)
                .fill(ambient.eInk ? Color.clear : Color.primary.opacity(0.06))
        )
        .overlay {
            if ambient.eInk {
                Capsule(style: .continuous).strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth)
            }
        }
    }

    private func tabButton(_ tab: ReaderSidebarTab) -> some View {
        let isSelected = selectedTab == tab
        return Button {
            withAnimation(ambient.animation(.smooth(duration: 0.28))) {
                selectedTab = tab
            }
        } label: {
            HStack(spacing: 5) {
                Image(systemName: tab.icon)
                    .symbolVariant(isSelected ? .fill : .none)
                    .font(.system(size: 12, weight: .medium))
                Text(tab.title)
                    .font(.system(size: 12, weight: isSelected ? .semibold : .medium))
                    .lineLimit(1)
                if tab == .bookmarks && !bookmarks.isEmpty {
                    Text("\(bookmarks.count)")
                        .font(Theme.Typography.numeric(11, weight: .semibold))
                        .foregroundStyle(isSelected ? ambient.accent : Color.secondary)
                        .padding(.horizontal, 5)
                        .frame(minWidth: 16, minHeight: 15)
                        .background(
                            Capsule(style: .continuous)
                                .fill(isSelected ? ambient.accentTintFill : Color.primary.opacity(0.07))
                        )
                        .contentTransition(.numericText())
                }
            }
            .foregroundStyle(isSelected ? Color.primary : Color.secondary)
            .minimumScaleFactor(0.85)
            .frame(maxWidth: .infinity)
            .frame(height: 28)
            .background {
                if isSelected {
                    Capsule(style: .continuous)
                        .fill(selectedPlateColor)
                        .overlay {
                            if ambient.eInk {
                                Capsule(style: .continuous).strokeBorder(Color.primary, lineWidth: 1)
                            }
                        }
                        .shadow(color: .black.opacity(ambient.flatDepth ? 0 : 0.10), radius: 3, x: 0, y: 1)
                        .matchedGeometryEffect(id: "sidebarTabIndicator", in: tabIndicator)
                }
            }
            .contentShape(Capsule(style: .continuous))
        }
        .buttonStyle(SidebarRowButtonStyle())
        .accessibilityLabel(tab.title)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .help(tab.title)
    }

    private var selectedPlateColor: Color {
        if ambient.eInk { return .clear }
        return ambient.isDark ? Color.white.opacity(0.14) : Color.white.opacity(0.92)
    }

    // MARK: - 1. Hierarchical Expandable TOC

    private struct TOCFlatRow: Identifiable {
        let item: BookTOCItem
        let depth: Int
        let hasChildren: Bool
        var id: String { item.id }
    }

    private var activeTOCID: String? {
        tocItems.flatMap { $0.flattened() }.first(where: { $0.chapterIndex == currentChapterIndex })?.id
    }

    private var visibleTOCRows: [TOCFlatRow] {
        var rows: [TOCFlatRow] = []
        func walk(_ items: [BookTOCItem], depth: Int) {
            for item in items {
                rows.append(TOCFlatRow(item: item, depth: depth, hasChildren: !item.children.isEmpty))
                if !item.children.isEmpty && !collapsedTOCIDs.contains(item.id) {
                    walk(item.children, depth: depth + 1)
                }
            }
        }
        walk(tocItems, depth: 0)
        return rows
    }

    /// IDs of every ancestor on the path to the active chapter (so it can be revealed).
    private func ancestorIDsOfActive() -> [String] {
        func path(_ items: [BookTOCItem], _ trail: [String]) -> [String]? {
            for item in items {
                if item.chapterIndex == currentChapterIndex { return trail }
                if let found = path(item.children, trail + [item.id]) { return found }
            }
            return nil
        }
        return path(tocItems, []) ?? []
    }

    @ViewBuilder
    private var tocTabView: some View {
        if tocItems.isEmpty {
            SidebarEmptyState(
                symbol: "list.bullet.indent",
                title: "暂无目录",
                message: "本书未包含章节目录结构。"
            )
        } else {
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(spacing: 1) {
                        ForEach(visibleTOCRows) { row in
                            TOCRow(
                                item: row.item,
                                depth: row.depth,
                                hasChildren: row.hasChildren,
                                isExpanded: !collapsedTOCIDs.contains(row.item.id),
                                isActive: row.item.id == activeTOCID,
                                onToggle: { toggleTOC(row.item) },
                                onSelect: { onSelectTOCItem(row.item) }
                            )
                            .id(row.item.id)
                        }
                    }
                    .padding(.horizontal, Theme.Space.s)
                    .padding(.vertical, Theme.Space.s)
                }
                .scrollIndicators(.never)
                .task {
                    revealActive()
                    try? await Task.sleep(nanoseconds: 80_000_000)
                    scrollToActive(proxy, animated: false)
                }
                .onChange(of: currentChapterIndex) { _, _ in
                    revealActive()
                    Task { @MainActor in
                        try? await Task.sleep(nanoseconds: 40_000_000)
                        scrollToActive(proxy, animated: true)
                    }
                }
            }
        }
    }

    private func toggleTOC(_ item: BookTOCItem) {
        withAnimation(ambient.animation(.smooth(duration: 0.26))) {
            if collapsedTOCIDs.contains(item.id) {
                collapsedTOCIDs.remove(item.id)
            } else {
                collapsedTOCIDs.insert(item.id)
            }
        }
    }

    private func revealActive() {
        let ancestors = Set(ancestorIDsOfActive())
        if !ancestors.isDisjoint(with: collapsedTOCIDs) {
            collapsedTOCIDs.subtract(ancestors)
        }
    }

    private func scrollToActive(_ proxy: ScrollViewProxy, animated: Bool) {
        guard let id = activeTOCID else { return }
        if animated {
            withAnimation(ambient.animation(.smooth(duration: 0.35))) {
                proxy.scrollTo(id, anchor: .center)
            }
        } else {
            proxy.scrollTo(id, anchor: .center)
        }
    }

    // MARK: - 2. Bookmarks

    @ViewBuilder
    private var bookmarksTabView: some View {
        if bookmarks.isEmpty {
            SidebarEmptyState(
                symbol: "bookmark",
                title: "暂无书签",
                message: "按 ⌘B 或点击工具栏中的书签按钮即可保存阅读位置。"
            )
        } else {
            ScrollView {
                LazyVStack(spacing: Theme.Space.s) {
                    ForEach(bookmarks) { bookmark in
                        BookmarkCard(
                            bookmark: bookmark,
                            onSelect: { onSelectBookmark(bookmark) },
                            onDelete: { onDeleteBookmark(bookmark) }
                        )
                    }
                }
                .padding(Theme.Space.m)
            }
            .scrollIndicators(.never)
        }
    }

    // MARK: - 3. In-Book Full-Text Search

    private var trimmedQuery: String {
        searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var searchTabView: some View {
        VStack(spacing: 0) {
            SearchField(
                text: $searchQuery,
                isFocused: $isSearchFieldFocused,
                onSubmit: { onSearchSubmit(searchQuery) },
                onClear: {
                    searchQuery = ""
                    onSearchSubmit("")
                }
            )
            .padding(.horizontal, Theme.Space.m)
            .padding(.top, Theme.Space.m)
            .padding(.bottom, Theme.Space.s)
            .onChange(of: searchQuery) { _, newValue in
                onSearchSubmit(newValue)
            }

            if !trimmedQuery.isEmpty {
                HStack(spacing: 6) {
                    if isSearching {
                        ProgressView().controlSize(.mini)
                    }
                    Text(isSearching ? "正在搜索…" : "找到 \(searchResults.count) 处匹配")
                        .font(Theme.Typography.micro)
                        .foregroundStyle(.secondary)
                        .contentTransition(.numericText())
                    Spacer()
                }
                .padding(.horizontal, Theme.Space.l)
                .padding(.bottom, Theme.Space.s)
            }

            if isSearching {
                SearchSkeleton()
            } else if trimmedQuery.isEmpty {
                SidebarEmptyState(
                    symbol: "text.magnifyingglass",
                    title: "书内搜索",
                    message: "在全书所有章节中查找词语、人名或句子。"
                )
            } else if searchResults.isEmpty {
                SidebarEmptyState(
                    symbol: "magnifyingglass",
                    title: "无匹配结果",
                    message: "未找到包含“\(searchQuery)”的内容。"
                )
            } else {
                ScrollView {
                    LazyVStack(spacing: 2) {
                        ForEach(searchResults) { hit in
                            SearchHitRow(
                                chapterLabel: hit.chapterTitle.isEmpty ? "第 \(hit.chapterIndex + 1) 章" : hit.chapterTitle,
                                snippet: highlightedSnippetText(for: hit),
                                onSelect: { onSelectSearchHit(hit) }
                            )
                        }
                    }
                    .padding(.horizontal, Theme.Space.s)
                    .padding(.bottom, Theme.Space.s)
                }
                .scrollIndicators(.never)
            }
        }
    }

    private func highlightedSnippetText(for hit: BookSearchHit) -> Text {
        var attributed = AttributedString(hit.snippet)
        let ns = hit.snippet as NSString
        let range = hit.matchRangeInSnippet
        if range.location != NSNotFound, range.length > 0, NSMaxRange(range) <= ns.length,
           let swiftRange = Range(range, in: hit.snippet),
           let lower = AttributedString.Index(swiftRange.lowerBound, within: attributed),
           let upper = AttributedString.Index(swiftRange.upperBound, within: attributed)
        {
            // Accent-independent soft amber, tuned per scheme so it stays readable in dark mode.
            let amber = Theme.warning.opacity(ambient.isDark ? 0.34 : 0.42)
            attributed[lower..<upper].backgroundColor = ambient.eInk ? Color.primary.opacity(0.18) : amber
            attributed[lower..<upper].foregroundColor = .primary
            attributed[lower..<upper].font = Theme.Typography.calloutEmphasis
        }
        return Text(attributed)
    }
}

// MARK: - Shared small styles

/// Plain button style with a subtle pressed dim (no system chrome).
private struct SidebarRowButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .opacity(configuration.isPressed ? 0.7 : 1)
    }
}

/// Quiet hover plate behind sidebar rows.
private struct SidebarHoverPlate: ViewModifier {
    var radius: CGFloat = 8
    var base: Color = .clear
    @State private var hovering = false
    @DSAmbient private var ambient

    func body(content: Content) -> some View {
        content
            .background(
                RoundedRectangle(cornerRadius: radius, style: .continuous)
                    .fill(hovering && !ambient.eInk ? Color.primary.opacity(0.06) : base)
            )
            .onHover { hovering = $0 }
            .animation(ambient.animation(.smooth(duration: 0.15)), value: hovering)
    }
}

// MARK: - Empty state

private struct SidebarEmptyState: View {
    let symbol: String
    let title: String
    let message: String
    @DSAmbient private var ambient

    var body: some View {
        VStack(spacing: Theme.Space.m) {
            ZStack {
                Circle()
                    .fill(ambient.accentTintFill)
                    .frame(width: 64, height: 64)
                    .overlay {
                        if ambient.eInk {
                            Circle().strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth)
                        }
                    }
                Image(systemName: symbol)
                    .font(.system(size: 26, weight: .medium))
                    .symbolRenderingMode(.hierarchical)
                    .foregroundStyle(ambient.accent)
            }
            VStack(spacing: 4) {
                Text(title)
                    .font(Theme.Typography.headline)
                Text(message)
                    .font(Theme.Typography.caption)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(.horizontal, Theme.Space.xl)
        .padding(.bottom, Theme.Space.xl)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .combine)
    }
}

// MARK: - TOC row

private struct TOCRow: View {
    let item: BookTOCItem
    let depth: Int
    let hasChildren: Bool
    let isExpanded: Bool
    let isActive: Bool
    let onToggle: () -> Void
    let onSelect: () -> Void

    @DSAmbient private var ambient
    @State private var hovering = false

    var body: some View {
        HStack(spacing: 2) {
            Color.clear.frame(width: CGFloat(min(depth, 5)) * 14, height: 1)

            if hasChildren {
                Button(action: onToggle) {
                    Image(systemName: "chevron.right")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(.tertiary)
                        .rotationEffect(.degrees(isExpanded ? 90 : 0))
                        .animation(ambient.animation(.smooth(duration: 0.22)), value: isExpanded)
                        .frame(width: 28, height: 28)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(isExpanded ? "收起“\(item.title)”" : "展开“\(item.title)”")
                .help(isExpanded ? "收起" : "展开")
            } else {
                Color.clear.frame(width: 14, height: 28)
            }

            Button(action: onSelect) {
                Text(item.title)
                    .font(.system(size: 13, weight: isActive ? .semibold : .regular))
                    .foregroundStyle(isActive ? ambient.accent : Color.primary)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.vertical, 6)
                    .padding(.trailing, 6)
                    .contentShape(Rectangle())
            }
            .buttonStyle(SidebarRowButtonStyle())
            .accessibilityAddTraits(isActive ? .isSelected : [])
        }
        .padding(.leading, 6)
        .background(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(rowFill)
        )
        .overlay(alignment: .leading) {
            if isActive {
                Capsule(style: .continuous)
                    .fill(ambient.accent)
                    .frame(width: 3, height: 16)
                    .padding(.leading, 1)
                    .transition(.opacity)
            }
        }
        .overlay {
            if ambient.eInk && isActive {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .strokeBorder(Color.primary, lineWidth: 1)
            }
        }
        .contentShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
        .onHover { hovering = $0 }
        .animation(ambient.animation(.smooth(duration: 0.2)), value: isActive)
        .animation(ambient.animation(.smooth(duration: 0.15)), value: hovering)
    }

    private var rowFill: Color {
        if isActive { return ambient.accentSelectionFill }
        if hovering && !ambient.eInk { return Color.primary.opacity(0.06) }
        return .clear
    }
}

// MARK: - Bookmark card

private struct BookmarkCard: View {
    let bookmark: BookNote
    let onSelect: () -> Void
    let onDelete: () -> Void

    @DSAmbient private var ambient
    @State private var hovering = false

    private var progressText: String? {
        guard let pct = Double(bookmark.colorHex) else { return nil }
        return "\(Int((min(max(pct, 0), 1) * 100).rounded()))%"
    }

    private var title: String {
        bookmark.chapter.isEmpty ? "书签" : bookmark.chapter
    }

    var body: some View {
        ZStack(alignment: .topTrailing) {
            Button(action: onSelect) {
                VStack(alignment: .leading, spacing: 6) {
                    HStack(alignment: .firstTextBaseline, spacing: 6) {
                        Image(systemName: "bookmark.fill")
                            .font(.system(size: 11, weight: .medium))
                            .foregroundStyle(ambient.accent)
                        Text(title)
                            .font(.system(size: 13, weight: .semibold))
                            .lineLimit(1)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        // Reserve room for the hover trash button.
                        Color.clear.frame(width: 28, height: 1)
                    }
                    if !bookmark.content.isEmpty {
                        Text(bookmark.content)
                            .font(.system(size: 12, design: .serif))
                            .foregroundStyle(.secondary)
                            .lineLimit(2)
                            .multilineTextAlignment(.leading)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    HStack(spacing: 6) {
                        if let progressText {
                            Text(progressText)
                                .font(Theme.Typography.numeric(11, weight: .semibold))
                                .foregroundStyle(ambient.accent)
                                .padding(.horizontal, 7)
                                .padding(.vertical, 2)
                                .background(
                                    Capsule(style: .continuous)
                                        .fill(ambient.accentTintFill)
                                )
                        }
                        Text(UIFormatters.formatDate(bookmark.createTime, includeTime: true))
                            .font(.system(size: 11))
                            .foregroundStyle(.tertiary)
                            .lineLimit(1)
                        Spacer(minLength: 0)
                    }
                }
                .padding(Theme.Space.m)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(
                    RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                        .fill(ambient.eInk ? Color.clear : Color.primary.opacity(hovering ? 0.08 : 0.05))
                )
                .overlay {
                    RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                        .strokeBorder(ambient.hairline, lineWidth: ambient.eInk ? 1 : 0)
                }
                .contentShape(RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous))
            }
            .buttonStyle(SidebarRowButtonStyle())
            .accessibilityLabel("书签：\(title)")
            .accessibilityHint("跳转到该阅读位置")

            Button(action: onDelete) {
                Image(systemName: "trash")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(ambient.eInk ? Color.primary : Theme.danger)
                    .frame(width: 28, height: 28)
                    .background(Circle().fill(ambient.eInk ? Color.primary.opacity(0.08) : Theme.danger.opacity(0.12)))
                    .contentShape(Circle())
            }
            .buttonStyle(.plain)
            .padding(6)
            .opacity(hovering ? 1 : 0)
            .scaleEffect(hovering || ambient.still ? 1 : 0.85)
            .allowsHitTesting(hovering)
            .accessibilityLabel("删除书签")
            .help("删除书签")
        }
        .onHover { hovering = $0 }
        .animation(ambient.animation(.smooth(duration: 0.18)), value: hovering)
        .contextMenu {
            Button("跳转到书签") { onSelect() }
            Button("删除书签", role: .destructive) { onDelete() }
        }
    }
}

// MARK: - Search

private struct SearchField: View {
    @Binding var text: String
    var isFocused: FocusState<Bool>.Binding
    let onSubmit: () -> Void
    let onClear: () -> Void

    @DSAmbient private var ambient

    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: "magnifyingglass")
                .font(.system(size: 12, weight: .medium))
                .foregroundStyle(isFocused.wrappedValue ? ambient.accent : Color.secondary)
            TextField("在书中搜索…", text: $text)
                .textFieldStyle(.plain)
                .font(.system(size: 13))
                .focused(isFocused)
                .onSubmit(onSubmit)
            if !text.isEmpty {
                Button(action: onClear) {
                    Image(systemName: "xmark.circle.fill")
                        .font(.system(size: 13, weight: .medium))
                        .foregroundStyle(.tertiary)
                        .frame(width: 28, height: 28)
                        .contentShape(Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("清除搜索")
                .help("清除搜索")
                .transition(.opacity)
            }
        }
        .padding(.horizontal, 10)
        .frame(height: 34)
        .background(
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .fill(ambient.eInk ? Color.clear : ambient.surface(.inset))
        )
        .overlay {
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .strokeBorder(
                    ambient.eInk ? Color.primary : ambient.accent.opacity(isFocused.wrappedValue ? 0.55 : 0),
                    lineWidth: ambient.eInk ? (isFocused.wrappedValue ? 1.5 : 0.5) : 1.5
                )
        }
        .animation(ambient.animation(.smooth(duration: 0.2)), value: isFocused.wrappedValue)
        .animation(ambient.animation(.smooth(duration: 0.2)), value: text.isEmpty)
    }
}

private struct SearchHitRow: View {
    let chapterLabel: String
    let snippet: Text
    let onSelect: () -> Void

    @DSAmbient private var ambient

    var body: some View {
        Button(action: onSelect) {
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 4) {
                    Image(systemName: "location")
                        .font(.system(size: 11, weight: .medium))
                    Text(chapterLabel)
                        .font(.system(size: 11, weight: .semibold))
                        .lineLimit(1)
                }
                .foregroundStyle(.secondary)

                snippet
                    .font(Theme.Typography.callout)
                    .foregroundStyle(.primary.opacity(0.85))
                    .lineLimit(3)
                    .multilineTextAlignment(.leading)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(.horizontal, Theme.Space.m)
            .padding(.vertical, 10)
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(RoundedRectangle(cornerRadius: Theme.Radius.chip + 2, style: .continuous))
        }
        .buttonStyle(SidebarRowButtonStyle())
        .modifier(SidebarHoverPlate(radius: Theme.Radius.chip + 2))
        .accessibilityElement(children: .combine)
        .accessibilityHint("跳转到该处")
    }
}

private struct SearchSkeleton: View {
    @DSAmbient private var ambient
    @State private var phase = false

    var body: some View {
        VStack(spacing: Theme.Space.m) {
            ForEach(0..<4, id: \.self) { index in
                VStack(alignment: .leading, spacing: 6) {
                    bar(width: 70 + CGFloat(index % 2) * 20, height: 9)
                    bar(width: nil, height: 11)
                    bar(width: 150 - CGFloat(index) * 14, height: 11)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, Theme.Space.l)
        .padding(.top, Theme.Space.s)
        .onAppear {
            guard !ambient.still else { return }
            withAnimation(.easeInOut(duration: 0.9).repeatForever(autoreverses: true)) {
                phase = true
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("正在搜索")
    }

    private func bar(width: CGFloat?, height: CGFloat) -> some View {
        RoundedRectangle(cornerRadius: height / 2, style: .continuous)
            .fill(Color.primary.opacity(phase ? 0.10 : 0.05))
            .frame(width: width, height: height)
            .frame(maxWidth: width == nil ? .infinity : nil, alignment: .leading)
    }
}
