import LaPlaceCore
import LaPlaceEngine
import LaPlaceUI
import SwiftUI

/// Spotlight-style global search across 书籍 / 笔记 / 标签 / 分组 with full keyboard navigation
/// (↑↓ 选择 · ↩ 打开 · esc 关闭). Used both as the ⌘K floating palette and as the 搜索 page.
public struct GlobalSearchView: View {
    public enum Style { case page, palette }

    @Bindable var appState: AppState
    let style: Style
    let onOpenBook: (Book, BookLocation?) -> Void
    let onSelectGroup: (BookGroup) -> Void
    let onSelectTag: (BookTag) -> Void
    let onDismiss: () -> Void

    @State private var query: String = ""
    @State private var matchingBooks: [Book] = []
    @State private var matchingNotes: [BookNote] = []
    @State private var matchingTags: [BookTag] = []
    @State private var matchingGroups: [BookGroup] = []
    @State private var isSearching: Bool = false
    @State private var selectedScope: SearchScope = .all
    @State private var searchTask: Task<Void, Never>?
    @State private var selectedHitId: String?
    @FocusState private var searchFieldFocused: Bool
    @DSAmbient private var ambient

    init(
        appState: AppState,
        style: Style = .page,
        onOpenBook: @escaping (Book, BookLocation?) -> Void,
        onSelectGroup: @escaping (BookGroup) -> Void,
        onSelectTag: @escaping (BookTag) -> Void,
        onDismiss: @escaping () -> Void = {}
    ) {
        self.appState = appState
        self.style = style
        self.onOpenBook = onOpenBook
        self.onSelectGroup = onSelectGroup
        self.onSelectTag = onSelectTag
        self.onDismiss = onDismiss
    }

    enum SearchScope: String, CaseIterable, Identifiable {
        case all
        case books
        case notes
        case tags
        case folders

        var id: String { rawValue }

        var title: String {
            switch self {
            case .all: return "全部"
            case .books: return "书籍"
            case .notes: return "笔记"
            case .tags: return "标签"
            case .folders: return "分组"
            }
        }

        var systemImage: String {
            switch self {
            case .all: return "square.grid.2x2"
            case .books: return "books.vertical"
            case .notes: return "highlighter"
            case .tags: return "tag"
            case .folders: return "folder"
            }
        }
    }

    // MARK: - Hit model

    private enum Hit: Identifiable {
        case book(Book)
        case note(BookNote, Book?)
        case tag(BookTag)
        case group(BookGroup, Int)

        var id: String {
            switch self {
            case .book(let b): return "book-\(b.id)"
            case .note(let n, _): return "note-\(n.id)"
            case .tag(let t): return "tag-\(t.id)"
            case .group(let g, _): return "group-\(g.id)"
            }
        }
    }

    private struct HitSection: Identifiable {
        let id: String
        let title: String
        let systemImage: String
        let hits: [Hit]
    }

    private var eInk: Bool { appState.appearance.eInkMode }
    private var trimmedQuery: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var hasQuery: Bool { !trimmedQuery.isEmpty }

    private var bookLookup: [Int64: Book] {
        Dictionary(appState.books.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
    }

    private func groupCount(_ group: BookGroup) -> Int {
        appState.books.filter { $0.groupId == group.id && !$0.isDeleted }.count
    }

    private var sections: [HitSection] {
        var result: [HitSection] = []
        if hasQuery {
            if selectedScope == .all || selectedScope == .books, !matchingBooks.isEmpty {
                result.append(HitSection(id: "books", title: "书籍", systemImage: "books.vertical", hits: matchingBooks.map(Hit.book)))
            }
            if selectedScope == .all || selectedScope == .folders, !matchingGroups.isEmpty {
                result.append(HitSection(id: "groups", title: "分组", systemImage: "folder", hits: matchingGroups.map { .group($0, groupCount($0)) }))
            }
            if selectedScope == .all || selectedScope == .tags, !matchingTags.isEmpty {
                result.append(HitSection(id: "tags", title: "标签", systemImage: "tag", hits: matchingTags.map(Hit.tag)))
            }
            if selectedScope == .all || selectedScope == .notes, !matchingNotes.isEmpty {
                let lookup = bookLookup
                let notes = matchingNotes.sorted { $0.updateTime > $1.updateTime }
                result.append(HitSection(id: "notes", title: "笔记与高亮", systemImage: "highlighter", hits: notes.map { .note($0, lookup[$0.bookId]) }))
            }
        } else {
            // Suggestions while the field is empty — also keyboard navigable.
            let recent = appState.books
                .filter { !$0.isDeleted }
                .sorted { lhs, rhs in
                    switch (lhs.lastReadTime, rhs.lastReadTime) {
                    case let (l?, r?): return l > r
                    case (_?, nil): return true
                    case (nil, _?): return false
                    case (nil, nil): return lhs.updateTime > rhs.updateTime
                    }
                }
                .prefix(5)
            if (selectedScope == .all || selectedScope == .books), !recent.isEmpty {
                result.append(HitSection(id: "recent", title: "最近阅读", systemImage: "clock", hits: recent.map(Hit.book)))
            }
            let folders = appState.groups.filter { $0.id != 0 && !$0.isDeleted }.prefix(6)
            if (selectedScope == .all || selectedScope == .folders), !folders.isEmpty {
                result.append(HitSection(id: "folders", title: "书架分组", systemImage: "folder", hits: folders.map { .group($0, groupCount($0)) }))
            }
            let tags = appState.tags.prefix(8)
            if (selectedScope == .all || selectedScope == .tags), !tags.isEmpty {
                result.append(HitSection(id: "alltags", title: "按标签浏览", systemImage: "tag", hits: tags.map(Hit.tag)))
            }
        }
        return result
    }

    private var flatHits: [Hit] { sections.flatMap(\.hits) }

    private var totalResultCount: Int {
        matchingBooks.count + matchingNotes.count + matchingTags.count + matchingGroups.count
    }

    private func count(for scope: SearchScope) -> Int? {
        guard hasQuery else { return nil }
        switch scope {
        case .all: return totalResultCount
        case .books: return matchingBooks.count
        case .notes: return matchingNotes.count
        case .tags: return matchingTags.count
        case .folders: return matchingGroups.count
        }
    }

    // MARK: - Body

    public var body: some View {
        Group {
            switch style {
            case .palette:
                paletteContainer
            case .page:
                pageContainer
            }
        }
        .onAppear {
            searchFieldFocused = true
            selectFirstIfNeeded()
        }
        .onChange(of: appState.focusedSearchTrigger) { _, _ in
            searchFieldFocused = true
        }
        .onChange(of: query) { _, newValue in
            scheduleSearch(for: newValue)
        }
        .onChange(of: selectedScope) { _, _ in
            selectedHitId = flatHits.first?.id
        }
        .onChange(of: flatHits.map(\.id)) { _, ids in
            if let sel = selectedHitId, ids.contains(sel) { return }
            selectedHitId = ids.first
        }
        .onExitCommand {
            if hasQuery {
                query = ""
                clearResults()
            } else if style == .palette {
                onDismiss()
            }
        }
    }

    private var paletteContainer: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.Radius.hero, style: .continuous)
        return searchPanel
            .background {
                shape.fill(ambient.surface(.raised).opacity(ambient.flatChrome ? 1.0 : 0.48))
            }
            .dsGlass(in: shape)
            .overlay(shape.strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth))
            .clipShape(shape)
            .dsShadow(Theme.Shadow.floating)
    }

    private var pageContainer: some View {
        VStack(alignment: .leading, spacing: Theme.Space.l) {
            Text("搜索")
                .dsLargeTitle()
                .padding(.horizontal, Theme.Space.xs)

            let shape = RoundedRectangle(cornerRadius: Theme.Radius.hero, style: .continuous)
            searchPanel
                .background(shape.fill(ambient.surface(.raised)))
                .overlay(shape.strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth))
                .clipShape(shape)
                .dsShadow(Theme.Shadow.card)
        }
        .frame(maxWidth: Theme.Width.chat)
        .padding(.horizontal, Theme.Space.xl)
        .padding(.top, Theme.Space.s)
        .padding(.bottom, Theme.Space.xl)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
    }

    // MARK: - Panel

    private var searchPanel: some View {
        VStack(spacing: 0) {
            searchField
            scopeRow
            Rectangle()
                .fill(ambient.hairline)
                .frame(height: ambient.hairlineWidth)
            resultsArea
            if style == .palette {
                Rectangle()
                    .fill(ambient.hairline)
                    .frame(height: ambient.hairlineWidth)
                footerHints
            }
        }
    }

    private var searchField: some View {
        HStack(spacing: Theme.Space.m) {
            Image(systemName: "magnifyingglass")
                .font(.system(size: 20, weight: .medium))
                .foregroundStyle(.secondary)
                .symbolRenderingMode(.hierarchical)

            TextField("搜索书名、作者、笔记、标签或分组…", text: $query)
                .textFieldStyle(.plain)
                .font(.system(size: 20, weight: .regular))
                .focused($searchFieldFocused)
                .onSubmit(activateSelected)
                .onKeyPress(.downArrow) { moveSelection(1); return .handled }
                .onKeyPress(.upArrow) { moveSelection(-1); return .handled }
                .onKeyPress(.escape) {
                    if hasQuery {
                        query = ""
                        clearResults()
                    } else if style == .palette {
                        onDismiss()
                    }
                    return .handled
                }
                .accessibilityLabel("全局搜索")

            if isSearching {
                ProgressView()
                    .controlSize(.small)
            }

            if !query.isEmpty {
                Button {
                    query = ""
                    clearResults()
                    searchFieldFocused = true
                } label: {
                    Image(systemName: "xmark.circle.fill")
                }
                .buttonStyle(.dsQuietIcon)
                .help("清除搜索")
                .accessibilityLabel("清除搜索")
            }
        }
        .padding(.horizontal, Theme.Space.l)
        .padding(.vertical, Theme.Space.m + 2)
    }

    private var scopeRow: some View {
        HStack(spacing: Theme.Space.s) {
            ForEach(SearchScope.allCases) { scope in
                TintedChip(
                    count(for: scope).map { "\(scope.title) \($0)" } ?? scope.title,
                    systemImage: scope.systemImage,
                    isSelected: selectedScope == scope,
                    compact: true
                ) {
                    selectedScope = scope
                    searchFieldFocused = true
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, Theme.Space.l)
        .padding(.bottom, Theme.Space.m)
    }

    // MARK: - Results

    @ViewBuilder
    private var resultsArea: some View {
        if hasQuery && isSearching && totalResultCount == 0 {
            VStack(spacing: Theme.Space.m) {
                ForEach(0..<3, id: \.self) { _ in
                    HStack(spacing: Theme.Space.m) {
                        SkeletonBlock(height: 42, radius: 8).frame(width: 28)
                        VStack(alignment: .leading, spacing: 6) {
                            SkeletonBlock(height: 13, radius: 5).frame(width: 180)
                            SkeletonBlock(height: 11, radius: 5).frame(width: 110)
                        }
                        Spacer()
                    }
                }
            }
            .padding(Theme.Space.l)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            .accessibilityLabel("正在搜索")
        } else if hasQuery && totalResultCount == 0 {
            EmptyStateView(
                systemImage: "magnifyingglass",
                title: "未找到匹配结果",
                message: "“\(trimmedQuery)”"
            )
            .frame(minHeight: 240)
        } else if sections.isEmpty {
            EmptyStateView(
                systemImage: "magnifyingglass",
                title: "全局搜索",
                message: "书名 · 作者 · 笔记 · 标签"
            )
            .frame(minHeight: 240)
        } else {
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: Theme.Space.s, pinnedViews: []) {
                        ForEach(sections) { section in
                            VStack(alignment: .leading, spacing: 2) {
                                HStack(spacing: 6) {
                                    Text(section.title)
                                        .font(Theme.Typography.micro)
                                        .foregroundStyle(.secondary)
                                        .tracking(0.4)
                                    Text("\(section.hits.count)")
                                        .font(Theme.Typography.numeric(11, weight: .medium))
                                        .foregroundStyle(.tertiary)
                                }
                                .padding(.horizontal, Theme.Space.m)
                                .padding(.top, Theme.Space.s)
                                .padding(.bottom, Theme.Space.xs)

                                ForEach(section.hits) { hit in
                                    row(for: hit)
                                        .id(hit.id)
                                }
                            }
                        }
                    }
                    .padding(Theme.Space.s)
                }
                .onChange(of: selectedHitId) { _, id in
                    guard let id else { return }
                    withAnimation(ambient.animation(Theme.Motion.snappy)) {
                        proxy.scrollTo(id, anchor: nil)
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func row(for hit: Hit) -> some View {
        let selected = selectedHitId == hit.id
        switch hit {
        case .book(let book):
            PaletteRow(isSelected: selected, action: { open(hit) }) {
                BookCoverView(
                    title: book.title,
                    author: book.author,
                    coverURL: book.resolvedCoverURL(storage: appState.storage),
                    formatBadge: nil,
                    showTitleOnDefault: false,
                    showAuthorOnDefault: false,
                    eInkMode: eInk,
                    cornerRadius: 4,
                    cacheBuster: appState.coverCacheBuster
                )
                .frame(width: 30)
            } content: {
                VStack(alignment: .leading, spacing: 2) {
                    highlighted(book.title)
                        .font(Theme.Typography.serif(14, weight: .semibold))
                        .lineLimit(1)
                    HStack(spacing: 6) {
                        if !book.author.isEmpty {
                            highlighted(book.author)
                                .lineLimit(1)
                            Text("·")
                        }
                        Text(book.format.displayName)
                        Text("·")
                        Text(UIFormatters.formatPercentage(book.readingPercentage))
                            .monospacedDigit()
                    }
                    .font(Theme.Typography.caption)
                    .foregroundStyle(.secondary)
                }
            } trailing: {
                Text("打开书籍")
            }
        case .note(let note, let book):
            PaletteRow(isSelected: selected, action: { open(hit) }) {
                RoundedRectangle(cornerRadius: 2, style: .continuous)
                    .fill(eInk ? Color.primary : Color(laPlaceHex: note.colorHex))
                    .frame(width: 4, height: 34)
                    .padding(.horizontal, 13)
            } content: {
                VStack(alignment: .leading, spacing: 3) {
                    highlighted(note.content)
                        .font(Theme.Typography.serif(13, weight: .regular))
                        .lineLimit(2)
                        .multilineTextAlignment(.leading)
                    HStack(spacing: 6) {
                        Text(book.map { "《\($0.title)》" } ?? "书籍 #\(note.bookId)")
                            .lineLimit(1)
                        if !note.chapter.isEmpty {
                            Text("·")
                            Text(note.chapter).lineLimit(1)
                        }
                    }
                    .font(Theme.Typography.caption)
                    .foregroundStyle(.secondary)
                    if let readerNote = note.readerNote, !readerNote.isEmpty {
                        highlighted(readerNote)
                            .font(Theme.Typography.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                }
            } trailing: {
                Text("跳转到原文")
            }
            .disabled(book == nil)
        case .tag(let tag):
            PaletteRow(isSelected: selected, action: { open(hit) }) {
                IconTile("tag.fill", tint: eInk ? Color.primary : Color(laPlaceRGB: tag.colorRGB), size: 30)
            } content: {
                VStack(alignment: .leading, spacing: 2) {
                    highlighted(tag.name)
                        .font(Theme.Typography.calloutEmphasis)
                        .lineLimit(1)
                    Text("标签")
                        .font(Theme.Typography.caption)
                        .foregroundStyle(.secondary)
                }
            } trailing: {
                Text("按标签筛选")
            }
        case .group(let group, let n):
            PaletteRow(isSelected: selected, action: { open(hit) }) {
                IconTile("folder.fill", tint: ambient.accent, size: 30)
            } content: {
                VStack(alignment: .leading, spacing: 2) {
                    highlighted(group.name)
                        .font(Theme.Typography.calloutEmphasis)
                        .lineLimit(1)
                    Text("\(n) 本书")
                        .font(Theme.Typography.caption)
                        .foregroundStyle(.secondary)
                }
            } trailing: {
                Text("打开分组")
            }
        }
    }

    private var footerHints: some View {
        HStack(spacing: Theme.Space.l) {
            hint(keys: ["↑", "↓"], text: "选择")
            hint(keys: ["↩"], text: "打开")
            hint(keys: ["esc"], text: "关闭")
            Spacer()
            if hasQuery {
                Text("共 \(totalResultCount) 条结果")
                    .font(Theme.Typography.caption)
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
            }
        }
        .padding(.horizontal, Theme.Space.l)
        .padding(.vertical, Theme.Space.s + 2)
    }

    private func hint(keys: [String], text: String) -> some View {
        HStack(spacing: 4) {
            ForEach(keys, id: \.self) { KeyCap($0) }
            Text(text)
                .font(Theme.Typography.caption)
                .foregroundStyle(.secondary)
        }
    }

    // MARK: - Matching text

    private func highlighted(_ text: String) -> Text {
        guard hasQuery else { return Text(text) }
        var attributed = AttributedString(text)
        if let range = attributed.range(of: trimmedQuery, options: [.caseInsensitive, .diacriticInsensitive]) {
            attributed[range].foregroundColor = eInk ? .primary : ambient.accent
            attributed[range].inlinePresentationIntent = .stronglyEmphasized
        }
        return Text(attributed)
    }

    // MARK: - Keyboard & activation

    private func selectFirstIfNeeded() {
        if selectedHitId == nil { selectedHitId = flatHits.first?.id }
    }

    private func moveSelection(_ delta: Int) {
        let hits = flatHits
        guard !hits.isEmpty else { return }
        let current = hits.firstIndex { $0.id == selectedHitId } ?? (delta > 0 ? -1 : hits.count)
        let next = min(max(current + delta, 0), hits.count - 1)
        selectedHitId = hits[next].id
    }

    private func activateSelected() {
        guard let hit = flatHits.first(where: { $0.id == selectedHitId }) ?? flatHits.first else { return }
        open(hit)
    }

    private func open(_ hit: Hit) {
        switch hit {
        case .book(let book):
            onOpenBook(book, nil)
        case .note(let note, let book):
            if let book { onOpenBook(book, BookLocation.decode(from: note.location)) }
        case .tag(let tag):
            onSelectTag(tag)
        case .group(let group, _):
            onSelectGroup(group)
        }
    }

    // MARK: - Search

    private func scheduleSearch(for text: String) {
        searchTask?.cancel()
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            clearResults()
            return
        }

        isSearching = true
        searchTask = Task {
            try? await Task.sleep(for: .milliseconds(250))
            guard !Task.isCancelled else { return }

            async let booksRes = (try? appState.bookRepo.search(query: trimmed)) ?? []
            async let notesRes = (try? appState.noteRepo.search(query: trimmed)) ?? []
            async let tagsRes = (try? appState.tagRepo.search(query: trimmed)) ?? []
            async let groupsRes = (try? appState.groupRepo.search(query: trimmed)) ?? []

            let (b, n, t, g) = await (booksRes, notesRes, tagsRes, groupsRes)
            guard !Task.isCancelled else { return }

            matchingBooks = b
            matchingNotes = n
            matchingTags = t
            matchingGroups = g
            isSearching = false
        }
    }

    private func clearResults() {
        searchTask?.cancel()
        matchingBooks = []
        matchingNotes = []
        matchingTags = []
        matchingGroups = []
        isSearching = false
    }
}

// MARK: - Palette row

private struct PaletteRow<Leading: View, Content: View, Trailing: View>: View {
    let isSelected: Bool
    let action: () -> Void
    @ViewBuilder var leading: () -> Leading
    @ViewBuilder var content: () -> Content
    @ViewBuilder var trailing: () -> Trailing

    @State private var hovering = false
    @DSAmbient private var ambient

    var body: some View {
        Button(action: action) {
            HStack(spacing: Theme.Space.m) {
                leading()
                    .frame(minWidth: 30)
                content()
                    .frame(maxWidth: .infinity, alignment: .leading)
                if isSelected {
                    HStack(spacing: 6) {
                        trailing()
                            .font(Theme.Typography.caption)
                            .foregroundStyle(.secondary)
                        KeyCap("↩")
                    }
                    .transition(.opacity)
                }
            }
            .padding(.horizontal, Theme.Space.m)
            .padding(.vertical, Theme.Space.s)
            .background(
                RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                    .fill(
                        isSelected
                            ? ambient.accentSelectionFill
                            : (hovering ? Theme.Surface.hover : Color.clear)
                    )
            )
            .overlay(
                RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                    .strokeBorder(ambient.eInk && isSelected ? ambient.hairline : Color.clear, lineWidth: ambient.hairlineWidth)
            )
            .contentShape(RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous))
        }
        .buttonStyle(.plain)
        .onHover { hovering = $0 }
        .dsAnimation(Theme.Motion.hover, value: hovering)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }
}
