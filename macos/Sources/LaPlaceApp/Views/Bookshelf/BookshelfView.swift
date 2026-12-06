import AppKit
import LaPlaceCore
import LaPlaceEngine
import LaPlaceUI
import SwiftUI

/// Apple-Books-grade native macOS Bookshelf: large title, 继续阅读 carousel, adaptive grid with
/// generated fallback covers, glass folder tiles, tidy filter row, refined list mode,
/// floating batch-action bar, and a designed empty state that doubles as a drop target.
public struct BookshelfView: View {
    @Bindable var appState: AppState
    let onOpenBook: (Book, BookLocation?) -> Void

    @State private var detailBook: Book? = nil
    @State private var inlineFilterText: String = ""
    @State private var listWidth: CGFloat = 900

    // Folder dialogs
    @State private var showCreateFolderAlert: Bool = false
    @State private var createFolderParentId: Int64 = 0
    @State private var newFolderName: String = ""
    @State private var renamingGroup: BookGroup? = nil
    @State private var renameFolderText: String = ""
    @State private var dissolvingGroup: BookGroup? = nil

    // Batch actions
    @State private var showBatchDeleteConfirm: Bool = false
    @State private var showBatchTagSheet: Bool = false
    @State private var deletingBook: Book? = nil

    @DSAmbient private var ambient

    private let pagePadding: CGFloat = 28

    private var eInk: Bool { appState.appearance.eInkMode }
    private var oledDark: Bool { appState.appearance.oledTrueDark }

    // MARK: - Computed Hierarchy & Filtering

    private var breadcrumbGroups: [BookGroup] {
        var chain: [BookGroup] = []
        var cursorId: Int64? = appState.activeGroupId
        var guardDepth = 0
        while let cid = cursorId, cid != 0, guardDepth < 16 {
            guardDepth += 1
            if let grp = appState.groups.first(where: { $0.id == cid && !$0.isDeleted }) {
                chain.append(grp)
                cursorId = grp.parentId
            } else {
                break
            }
        }
        return chain.reversed()
    }

    private var currentSubfolders: [BookGroup] {
        let parentId = appState.activeGroupId
        return appState.groups
            .filter { group in
                guard group.id != 0 && !group.isDeleted else { return false }
                let gp = group.parentId ?? 0
                return gp == parentId
            }
            .sorted { UIFormatters.pinyinSortKey($0.name) < UIFormatters.pinyinSortKey($1.name) }
    }

    private var filteredSortedBooks: [Book] {
        let isSearchingOrFiltering = appState.readingStatusFilter != .all
            || !appState.selectedTagFilterIds.isEmpty
            || appState.filterUntaggedOnly
            || !inlineFilterText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty

        let query = inlineFilterText.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()

        let filtered = appState.books.filter { book in
            guard !book.isDeleted else { return false }

            // Folder scoping (when actively filtering at root, search across all books; inside folder, scope to folder)
            if appState.activeGroupId != 0 {
                guard book.groupId == appState.activeGroupId else { return false }
            } else if !isSearchingOrFiltering {
                guard book.groupId == 0 else { return false }
            }

            // Status filter
            switch appState.readingStatusFilter {
            case .all: break
            case .reading: guard book.isReading else { return false }
            case .finished: guard book.isFinished else { return false }
            case .unread: guard book.isUnread else { return false }
            }

            // Tag / Untagged filter
            let bookTagIds = Set((appState.bookTagsMap[book.id] ?? []).map(\.id))
            if appState.filterUntaggedOnly {
                guard bookTagIds.isEmpty else { return false }
            } else if !appState.selectedTagFilterIds.isEmpty {
                guard appState.selectedTagFilterIds.isSubset(of: bookTagIds) else { return false }
            }

            // Quick inline filter
            if !query.isEmpty {
                let matchTitle = book.title.lowercased().contains(query)
                let matchAuthor = book.author.lowercased().contains(query)
                guard matchTitle || matchAuthor else { return false }
            }
            return true
        }

        let field = appState.appearance.sortField
        let ascending = appState.appearance.sortOrder == .ascending

        return filtered.sorted { lhs, rhs in
            let comparison: Bool
            switch field {
            case .title:
                let lk = UIFormatters.pinyinSortKey(lhs.title)
                let rk = UIFormatters.pinyinSortKey(rhs.title)
                comparison = lk < rk
            case .author:
                let lk = UIFormatters.pinyinSortKey(lhs.author)
                let rk = UIFormatters.pinyinSortKey(rhs.author)
                comparison = lk == rk ? UIFormatters.pinyinSortKey(lhs.title) < UIFormatters.pinyinSortKey(rhs.title) : lk < rk
            case .lastReadTime:
                let ld = lhs.lastReadTime ?? lhs.createTime
                let rd = rhs.lastReadTime ?? rhs.createTime
                comparison = ld < rd
            case .readingPercentage:
                comparison = lhs.readingPercentage < rhs.readingPercentage
            case .createTime:
                comparison = lhs.createTime < rhs.createTime
            case .rating:
                comparison = lhs.rating < rhs.rating
            }
            return ascending ? comparison : !comparison
        }
    }

    // MARK: - Derived state

    private var trimmedQuery: String {
        inlineFilterText.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var isFiltering: Bool {
        appState.readingStatusFilter != .all
            || !appState.selectedTagFilterIds.isEmpty
            || appState.filterUntaggedOnly
            || !trimmedQuery.isEmpty
    }

    private var activeFolder: BookGroup? {
        guard appState.activeGroupId != 0 else { return nil }
        return appState.groups.first { $0.id == appState.activeGroupId && !$0.isDeleted }
    }

    private var continueBooks: [Book] {
        appState.books
            .filter { !$0.isDeleted && $0.isReading }
            .sorted { ($0.lastReadTime ?? .distantPast) > ($1.lastReadTime ?? .distantPast) }
            .prefix(10)
            .map { $0 }
    }

    private var showsContinueSection: Bool {
        appState.activeGroupId == 0 && !isFiltering && !appState.isBookshelfMultiSelect && !continueBooks.isEmpty
    }

    private var isLibraryEmpty: Bool {
        appState.books.filter { !$0.isDeleted }.isEmpty
            && currentSubfolders.isEmpty
            && appState.activeGroupId == 0
            && !isFiltering
    }

    private var coverColumnWidth: CGFloat {
        CGFloat(min(max(appState.appearance.bookCoverWidth, 120), 220))
    }

    private var coverStyle: ShelfCoverStyle {
        ShelfCoverStyle(
            storage: appState.storage,
            cacheBuster: appState.coverCacheBuster,
            eInk: appState.appearance.eInkMode,
            showTitle: appState.appearance.showBookTitleOnDefaultCover,
            showAuthor: appState.appearance.showAuthorOnDefaultCover
        )
    }

    private enum ShelfDisplayItem: Identifiable {
        case folder(BookGroup)
        case book(Book)

        var id: String {
            switch self {
            case .folder(let g): return "folder-\(g.id)"
            case .book(let b): return "book-\(b.id)"
            }
        }
    }

    private var shouldShowFolders: Bool {
        appState.readingStatusFilter == .all
            && appState.selectedTagFilterIds.isEmpty
            && !appState.filterUntaggedOnly
            && trimmedQuery.isEmpty
    }

    private var shelfDisplayItems: [ShelfDisplayItem] {
        var items: [ShelfDisplayItem] = []
        if shouldShowFolders {
            items.append(contentsOf: currentSubfolders.map(ShelfDisplayItem.folder))
        }
        items.append(contentsOf: filteredSortedBooks.map(ShelfDisplayItem.book))
        return items
    }

    // MARK: - Body

    public var body: some View {
        content
            .onChange(of: appState.newFolderTrigger) { _, _ in
                createFolderParentId = appState.activeGroupId
                newFolderName = ""
                showCreateFolderAlert = true
            }
            .sheet(item: $detailBook) { book in
                BookDetailSheet(appState: appState, book: book, onOpenBook: onOpenBook)
            }
            .sheet(isPresented: $showBatchTagSheet) {
                BatchAssignTagsSheet(appState: appState, bookIds: Array(appState.selectedBookshelfIds))
            }
            .alert(
                "新建书架分组",
                isPresented: $showCreateFolderAlert
            ) {
                TextField("分组名称", text: $newFolderName)
                Button("创建") {
                    let trimmed = newFolderName.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard !trimmed.isEmpty else { return }
                    Task {
                        _ = try? await appState.groupRepo.insert(name: trimmed, parentId: createFolderParentId)
                        await appState.refreshGroups()
                    }
                }
                Button("取消", role: .cancel) {}
            }
            .alert(
                "重命名分组",
                isPresented: Binding(
                    get: { renamingGroup != nil },
                    set: { if !$0 { renamingGroup = nil } }
                )
            ) {
                TextField("新名称", text: $renameFolderText)
                Button("保存") {
                    if let grp = renamingGroup {
                        let trimmed = renameFolderText.trimmingCharacters(in: .whitespacesAndNewlines)
                        guard !trimmed.isEmpty else { return }
                        Task {
                            try? await appState.groupRepo.rename(id: grp.id, name: trimmed)
                            await appState.refreshGroups()
                            renamingGroup = nil
                        }
                    }
                }
                Button("取消", role: .cancel) { renamingGroup = nil }
            }
            .confirmationDialog(
                "解散分组“\(dissolvingGroup?.name ?? "")”？",
                isPresented: Binding(
                    get: { dissolvingGroup != nil },
                    set: { if !$0 { dissolvingGroup = nil } }
                ),
                titleVisibility: .visible
            ) {
                Button("解散分组（书籍移至上级）", role: .destructive) {
                    if let grp = dissolvingGroup {
                        Task {
                            try? await appState.groupRepo.dissolve(id: grp.id)
                            if appState.activeGroupId == grp.id {
                                appState.activeGroupId = grp.parentId ?? 0
                            }
                            await appState.refreshAll()
                            dissolvingGroup = nil
                        }
                    }
                }
                Button("取消", role: .cancel) { dissolvingGroup = nil }
            }
            .confirmationDialog(
                "删除选中的 \(appState.selectedBookshelfIds.count) 本书籍？",
                isPresented: $showBatchDeleteConfirm,
                titleVisibility: .visible
            ) {
                Button("删除所选书籍", role: .destructive) {
                    Task { await batchDeleteSelected() }
                }
                Button("取消", role: .cancel) {}
            }
            .confirmationDialog(
                "确认删除《\(deletingBook?.title ?? "")》？",
                isPresented: Binding(
                    get: { deletingBook != nil },
                    set: { if !$0 { deletingBook = nil } }
                ),
                titleVisibility: .visible
            ) {
                Button("删除书籍与本地文件", role: .destructive) {
                    if let book = deletingBook {
                        Task {
                            await deleteSingleBook(book)
                            deletingBook = nil
                        }
                    }
                }
                Button("取消", role: .cancel) { deletingBook = nil }
            }
    }

    @ViewBuilder
    private var content: some View {
        if !appState.isBootstrapped {
            loadingView
        } else if isLibraryEmpty {
            ShelfEmptyLibraryView(
                isDropTargeted: appState.isFileDropTargeted,
                onImport: { appState.presentImportPicker() }
            )
        } else {
            mainScroll
        }
    }

    // MARK: - Main scroll

    private var mainScroll: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Theme.Space.l + 2) {
                headerView
                    .padding(.horizontal, pagePadding)

                if showsContinueSection {
                    continueReadingSection
                }

                filterSection
                    .padding(.horizontal, pagePadding)

                shelfBody
                    .padding(.horizontal, pagePadding)
            }
            .padding(.top, Theme.Space.xs)
            .padding(.bottom, Theme.Space.xxl + Theme.Space.l)
        }
        .scrollIndicators(.automatic)
        .scrollEdgeEffectStyle(ambient.flatChrome ? .hard : .soft, for: .top)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if appState.isBookshelfMultiSelect {
                batchActionBar
                    .padding(.bottom, Theme.Space.l)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .dsAnimation(Theme.Motion.snappy, value: appState.isBookshelfMultiSelect)
    }

    // MARK: - Header (large title + breadcrumb)

    private var headerView: some View {
        let ancestors = Array(breadcrumbGroups.dropLast())
        let readingCount = appState.books.filter { !$0.isDeleted && $0.isReading }.count
        let totalCount = appState.books.filter { !$0.isDeleted }.count
        let subtitle: String = {
            if let folder = activeFolder {
                let n = appState.books.filter { $0.groupId == folder.id && !$0.isDeleted }.count
                let k = currentSubfolders.count
                return k > 0 ? "\(n) 本书 · \(k) 个子分组" : "\(n) 本书"
            }
            return readingCount > 0 ? "共 \(totalCount) 本 · \(readingCount) 本在读" : "共 \(totalCount) 本"
        }()

        return VStack(alignment: .leading, spacing: Theme.Space.xs) {
            if appState.activeGroupId != 0 {
                HStack(spacing: 6) {
                    Button {
                        appState.activeGroupId = 0
                    } label: {
                        Label("书架", systemImage: "chevron.left")
                            .font(Theme.Typography.captionEmphasis)
                    }
                    .buttonStyle(.plain)
                    .foregroundStyle(ambient.accent)
                    .help("返回全部书架")

                    ForEach(ancestors) { grp in
                        Image(systemName: "chevron.right")
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundStyle(.tertiary)
                        Button(grp.name) {
                            appState.activeGroupId = grp.id
                        }
                        .buttonStyle(.plain)
                        .font(Theme.Typography.captionEmphasis)
                        .foregroundStyle(ambient.accent)
                    }
                }
                .padding(.bottom, 2)
            }

            HStack(alignment: .bottom, spacing: Theme.Space.m) {
                VStack(alignment: .leading, spacing: Theme.Space.xs) {
                    Text(activeFolder?.name ?? "书架")
                        .dsLargeTitle()
                        .lineLimit(1)

                    Text(subtitle)
                        .font(Theme.Typography.callout)
                        .foregroundStyle(.secondary)
                        .monospacedDigit()
                }

                Spacer(minLength: Theme.Space.m)

                HStack(spacing: Theme.Space.s) {
                    ShelfViewModeControl(selection: Binding(
                        get: { appState.appearance.bookshelfViewMode },
                        set: { appState.appearance.bookshelfViewMode = $0 }
                    ))

                    sortMenuButton
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var sortMenuButton: some View {
        Menu {
            Picker("排序方式", selection: Binding(
                get: { appState.appearance.sortField },
                set: { appState.appearance.sortField = $0 }
            )) {
                ForEach(BookSortField.allCases, id: \.self) { field in
                    Text(sortFieldTitle(field)).tag(field)
                }
            }
            .pickerStyle(.inline)

            Divider()

            Picker("顺序", selection: Binding(
                get: { appState.appearance.sortOrder },
                set: { appState.appearance.sortOrder = $0 }
            )) {
                ForEach(SortOrder.allCases, id: \.self) { order in
                    Text(order.displayName).tag(order)
                }
            }
            .pickerStyle(.inline)
        } label: {
            HStack(spacing: 5) {
                Image(systemName: "arrow.up.arrow.down")
                    .font(.system(size: 12, weight: .medium))
                Text(sortFieldTitle(appState.appearance.sortField))
                    .font(Theme.Typography.captionEmphasis)
                    .lineLimit(1)
            }
            .foregroundStyle(.primary)
            .padding(.horizontal, Theme.Space.m)
            .frame(minHeight: 32)
            .background(
                Capsule(style: .continuous)
                    .fill(ambient.surface(.inset))
            )
            .overlay(
                Capsule(style: .continuous)
                    .strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth)
            )
            .contentShape(Capsule(style: .continuous))
        }
        .menuStyle(.borderlessButton)
        .menuIndicator(.hidden)
        .fixedSize()
        .help("排序方式")
        .accessibilityLabel("排序方式：\(sortFieldTitle(appState.appearance.sortField))")
    }

    private func sortFieldTitle(_ field: BookSortField) -> String {
        switch field {
        case .title: return "书名（拼音）"
        default: return field.displayName
        }
    }

    // MARK: - 继续阅读 carousel

    private var continueReadingSection: some View {
        VStack(alignment: .leading, spacing: Theme.Space.xs + 2) {
            SectionHeader("继续阅读", subtitle: "回到你停下的地方")
                .padding(.horizontal, pagePadding)

            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(spacing: Theme.Space.l) {
                    ForEach(continueBooks) { book in
                        ContinueReadingCard(
                            book: book,
                            style: coverStyle,
                            onOpen: { onOpenBook(book, BookLocation.decode(from: book.lastReadPosition)) }
                        ) {
                            bookContextMenu(book)
                        }
                    }
                }
                .scrollTargetLayout()
                .padding(.horizontal, pagePadding)
                .padding(.vertical, Theme.Space.xs)
            }
            .scrollTargetBehavior(.viewAligned)
        }
    }

    // MARK: - Filter row

    private var filterSection: some View {
        VStack(alignment: .leading, spacing: Theme.Space.m) {
            HStack(spacing: Theme.Space.s + 2) {
                ShelfStatusSegmentedControl(selection: $appState.readingStatusFilter)

                HStack(spacing: 6) {
                    Image(systemName: "magnifyingglass")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(.secondary)
                        .accessibilityHidden(true)
                    TextField("筛选书名或作者", text: $inlineFilterText)
                        .textFieldStyle(.plain)
                        .font(Theme.Typography.caption)
                        .accessibilityLabel("筛选书名或作者")
                    if !inlineFilterText.isEmpty {
                        Button {
                            inlineFilterText = ""
                        } label: {
                            Image(systemName: "xmark.circle.fill")
                                .font(.system(size: 12, weight: .medium))
                                .foregroundStyle(.secondary)
                        }
                        .buttonStyle(.plain)
                        .help("清除筛选词")
                        .accessibilityLabel("清除筛选词")
                    }
                }
                .padding(.horizontal, Theme.Space.m)
                .frame(minWidth: 140, idealWidth: 196, maxWidth: 230, minHeight: 32)
                .background(
                    Capsule(style: .continuous)
                        .fill(ambient.surface(.inset))
                )
                .overlay(
                    Capsule(style: .continuous)
                        .strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth)
                )

                Spacer(minLength: Theme.Space.xs)

                Button {
                    createFolderParentId = appState.activeGroupId
                    newFolderName = ""
                    showCreateFolderAlert = true
                } label: {
                    Label("新建分组", systemImage: "folder.badge.plus")
                }
                .buttonStyle(.dsSecondary(compact: true))
                .help("新建分组 (⇧⌘N)")

                Button {
                    appState.isBookshelfMultiSelect.toggle()
                    if !appState.isBookshelfMultiSelect {
                        appState.selectedBookshelfIds.removeAll()
                    }
                } label: {
                    Label(
                        appState.isBookshelfMultiSelect ? "完成" : "多选",
                        systemImage: appState.isBookshelfMultiSelect ? "checkmark" : "checklist"
                    )
                }
                .buttonStyle(.dsSecondary(compact: true))
                .help(appState.isBookshelfMultiSelect ? "退出多选" : "进入多选模式")
            }

            if !appState.tags.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: Theme.Space.s) {
                        TintedChip(
                            "无标签",
                            systemImage: "tag.slash",
                            tint: .secondary,
                            isSelected: appState.filterUntaggedOnly
                        ) {
                            appState.filterUntaggedOnly.toggle()
                            if appState.filterUntaggedOnly {
                                appState.selectedTagFilterIds.removeAll()
                            }
                        }

                        ForEach(appState.tags) { tag in
                            let selected = appState.selectedTagFilterIds.contains(tag.id)
                            TintedChip(
                                tag.name,
                                systemImage: "circle.fill",
                                tint: Color(laPlaceRGB: tag.colorRGB),
                                isSelected: selected
                            ) {
                                appState.filterUntaggedOnly = false
                                if selected {
                                    appState.selectedTagFilterIds.remove(tag.id)
                                } else {
                                    appState.selectedTagFilterIds.insert(tag.id)
                                }
                            }
                        }

                        if !appState.selectedTagFilterIds.isEmpty || appState.filterUntaggedOnly {
                            Button {
                                appState.selectedTagFilterIds.removeAll()
                                appState.filterUntaggedOnly = false
                            } label: {
                                Label("清除", systemImage: "xmark.circle.fill")
                                    .font(Theme.Typography.captionEmphasis)
                            }
                            .buttonStyle(.plain)
                            .foregroundStyle(.secondary)
                            .help("清除标签筛选")
                        }
                    }
                    .padding(.vertical, 2)
                }
            }
        }
    }

    // MARK: - Shelf body (grid / list / empty)

    @ViewBuilder
    private var shelfBody: some View {
        if shelfDisplayItems.isEmpty {
            emptyShelfView
        } else {
            VStack(alignment: .leading, spacing: Theme.Space.m) {
                SectionHeader(
                    shelfSectionTitle,
                    subtitle: shelfSectionSubtitle
                )
                if appState.appearance.bookshelfViewMode == .grid {
                    gridShelfView
                } else {
                    listShelfView
                }
            }
        }
    }

    private var shelfSectionTitle: String {
        if isFiltering { return "筛选结果" }
        return appState.activeGroupId == 0 ? "全部书籍" : "本分组书籍"
    }

    private var shelfSectionSubtitle: String {
        let folderCount = shouldShowFolders ? currentSubfolders.count : 0
        let bookCount = filteredSortedBooks.count
        if folderCount > 0 && bookCount > 0 {
            return "\(folderCount) 个分组 · \(bookCount) 本书"
        } else if folderCount > 0 {
            return "\(folderCount) 个分组"
        }
        return "\(bookCount) 本"
    }

    private var gridShelfView: some View {
        let width = coverColumnWidth
        let columns = [GridItem(.adaptive(minimum: width, maximum: width + 40), spacing: Theme.Space.xl, alignment: .top)]

        return LazyVGrid(columns: columns, alignment: .leading, spacing: Theme.Space.xl + Theme.Space.s) {
            ForEach(shelfDisplayItems) { item in
                switch item {
                case .folder(let group):
                    folderTile(group)
                case .book(let book):
                    bookGridCard(book)
                }
            }
        }
        .padding(.top, Theme.Space.xs)
    }

    private func folderTile(_ group: BookGroup) -> some View {
        let booksInFolder = appState.books.filter { $0.groupId == group.id && !$0.isDeleted }
        let subCount = appState.groups.filter { ($0.parentId ?? 0) == group.id && !$0.isDeleted }.count
        return FolderCardView(
            group: group,
            previewBooks: booksInFolder,
            totalBookCount: booksInFolder.count,
            subfolderCount: subCount,
            folderStyle: appState.appearance.bookshelfFolderStyle,
            storage: appState.storage,
            coverCacheBuster: appState.coverCacheBuster,
            eInkMode: appState.appearance.eInkMode,
            oledDark: appState.appearance.oledTrueDark,
            onOpen: { appState.activeGroupId = group.id },
            onRename: {
                renamingGroup = group
                renameFolderText = group.name
            },
            onCreateSubfolder: {
                createFolderParentId = group.id
                newFolderName = ""
                showCreateFolderAlert = true
            },
            onDissolve: { dissolvingGroup = group },
            onDropBookId: { droppedBookId in
                moveBook(droppedBookId, to: group)
            }
        )
    }

    private func moveBook(_ bookId: Int64, to group: BookGroup) {
        Task {
            try? await appState.bookRepo.updateGroup(bookIds: [bookId], groupId: group.id)
            await appState.refreshBooks()
            appState.showToast("已移入分组“\(group.name)”", kind: .success)
        }
    }

    private func bookGridCard(_ book: Book) -> some View {
        ShelfBookCard(
            book: book,
            style: coverStyle,
            isMultiSelect: appState.isBookshelfMultiSelect,
            isSelected: appState.selectedBookshelfIds.contains(book.id),
            syncStatus: appState.bookSyncStatuses[book.id] ?? .localOnly,
            onTap: { activate(book) }
        ) {
            bookContextMenu(book)
        }
        .contextMenu { bookContextMenu(book) }
    }

    private func activate(_ book: Book) {
        if appState.isBookshelfMultiSelect {
            toggleSelection(book.id)
        } else {
            onOpenBook(book, BookLocation.decode(from: book.lastReadPosition))
        }
    }

    // MARK: - List mode

    private var listShelfView: some View {
        let wide = listWidth > 760
        return VStack(spacing: 2) {
            ShelfListHeader(wide: wide, isMultiSelect: appState.isBookshelfMultiSelect)
                .padding(.bottom, Theme.Space.xs)

            ForEach(shelfDisplayItems) { item in
                switch item {
                case .folder(let group):
                    let count = appState.books.filter { $0.groupId == group.id && !$0.isDeleted }.count
                    let subCount = appState.groups.filter { ($0.parentId ?? 0) == group.id && !$0.isDeleted }.count
                    FolderListRow(
                        group: group,
                        bookCount: count,
                        subfolderCount: subCount,
                        onOpen: { appState.activeGroupId = group.id },
                        onRename: {
                            renamingGroup = group
                            renameFolderText = group.name
                        },
                        onCreateSubfolder: {
                            createFolderParentId = group.id
                            newFolderName = ""
                            showCreateFolderAlert = true
                        },
                        onDissolve: { dissolvingGroup = group },
                        onDropBookId: { moveBook($0, to: group) }
                    )
                case .book(let book):
                    ShelfListRow(
                        book: book,
                        style: coverStyle,
                        tags: appState.bookTagsMap[book.id] ?? [],
                        readingSeconds: appState.readingSecondsByBook[book.id] ?? 0,
                        isMultiSelect: appState.isBookshelfMultiSelect,
                        isSelected: appState.selectedBookshelfIds.contains(book.id),
                        syncStatus: appState.bookSyncStatuses[book.id] ?? .localOnly,
                        wide: wide,
                        onTap: { activate(book) },
                        onDetail: { detailBook = book }
                    ) {
                        bookContextMenu(book)
                    }
                }
            }
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { listWidth = $0 }
    }

    // MARK: - Floating batch bar

    private var batchActionBar: some View {
        let hasSelection = !appState.selectedBookshelfIds.isEmpty
        let allSelected = !filteredSortedBooks.isEmpty && appState.selectedBookshelfIds.count == filteredSortedBooks.count

        return HStack(spacing: 2) {
            Text("已选 \(appState.selectedBookshelfIds.count) 本")
                .font(Theme.Typography.calloutEmphasis)
                .monospacedDigit()
                .contentTransition(.numericText())
                .padding(.horizontal, Theme.Space.m)

            Button(allSelected ? "全不选" : "全选") {
                if allSelected {
                    appState.selectedBookshelfIds.removeAll()
                } else {
                    appState.selectedBookshelfIds = Set(filteredSortedBooks.map(\.id))
                }
            }
            .buttonStyle(BatchBarButtonStyle())

            Divider().frame(height: 18).padding(.horizontal, 4)

            Menu {
                Button("标记为已读完 (100%)") {
                    Task { await batchMarkProgress(1.0) }
                }
                Button("标记为未开始 (0%)") {
                    Task { await batchMarkProgress(0.0, clearLastRead: true) }
                }
            } label: {
                Label("标记状态", systemImage: "checkmark.circle")
                    .font(Theme.Typography.captionEmphasis)
                    .padding(.horizontal, 10)
                    .frame(minHeight: 30)
            }
            .menuStyle(.borderlessButton)
            .menuIndicator(.hidden)
            .fixedSize()
            .disabled(!hasSelection)

            Button {
                showBatchTagSheet = true
            } label: {
                Label("分配标签", systemImage: "tag")
            }
            .buttonStyle(BatchBarButtonStyle())
            .disabled(!hasSelection)

            Menu {
                Button("书架根目录") {
                    Task { await batchMoveToGroup(0) }
                }
                ForEach(appState.groups.filter { $0.id != 0 && !$0.isDeleted }) { grp in
                    Button(grp.name) {
                        Task { await batchMoveToGroup(grp.id) }
                    }
                }
            } label: {
                Label("移至分组", systemImage: "folder")
                    .font(Theme.Typography.captionEmphasis)
                    .padding(.horizontal, 10)
                    .frame(minHeight: 30)
            }
            .menuStyle(.borderlessButton)
            .menuIndicator(.hidden)
            .fixedSize()
            .disabled(!hasSelection)

            Button {
                Task { await batchReleaseLocalSpace() }
            } label: {
                Image(systemName: "icloud.and.arrow.up")
            }
            .buttonStyle(BatchBarButtonStyle())
            .disabled(!hasSelection)
            .help("释放本地空间")
            .accessibilityLabel("释放本地空间")

            Button(role: .destructive) {
                showBatchDeleteConfirm = true
            } label: {
                Image(systemName: "trash")
            }
            .buttonStyle(BatchBarButtonStyle(destructive: true))
            .disabled(!hasSelection)
            .help("删除所选书籍")
            .accessibilityLabel("删除所选书籍")
        }
        .font(Theme.Typography.captionEmphasis)
        .padding(.horizontal, Theme.Space.s)
        .padding(.vertical, Theme.Space.xs + 2)
        .dsGlassCapsule()
        .dsShadow(Theme.Shadow.floating)
        .frame(maxWidth: .infinity)
    }

    // MARK: - Loading skeleton

    private var loadingView: some View {
        let width = coverColumnWidth
        let columns = [GridItem(.adaptive(minimum: width, maximum: width + 40), spacing: Theme.Space.xl, alignment: .top)]
        return ScrollView {
            VStack(alignment: .leading, spacing: Theme.Space.xl) {
                VStack(alignment: .leading, spacing: Theme.Space.s) {
                    SkeletonBlock(height: 34, radius: 8).frame(width: 140)
                    SkeletonBlock(height: 14, radius: 6).frame(width: 90)
                }
                LazyVGrid(columns: columns, alignment: .leading, spacing: Theme.Space.xl) {
                    ForEach(0..<10, id: \.self) { _ in
                        VStack(alignment: .leading, spacing: Theme.Space.s) {
                            SkeletonBlock(height: width * 1.5, radius: Theme.Radius.cover)
                            SkeletonBlock(height: 13, radius: 5)
                            SkeletonBlock(height: 11, radius: 5).frame(width: 60)
                        }
                    }
                }
            }
            .padding(pagePadding)
        }
        .accessibilityLabel("正在载入书架")
    }

    // MARK: - Context menu & empty state

    @ViewBuilder
    private func bookContextMenu(_ book: Book) -> some View {
        Button {
            onOpenBook(book, BookLocation.decode(from: book.lastReadPosition))
        } label: {
            Label("打开阅读", systemImage: "book.pages")
        }

        Button {
            detailBook = book
        } label: {
            Label("书籍详情与标签…", systemImage: "info.circle")
        }

        Divider()

        Menu {
            ForEach([5, 4, 3, 2, 1], id: \.self) { stars in
                Button("\(stars) 星") { setRating(Double(stars), for: book) }
            }
            Divider()
            Button("清除评分") { setRating(0, for: book) }
        } label: {
            Label("评分", systemImage: "star")
        }

        if !appState.tags.isEmpty {
            let attached = Set((appState.bookTagsMap[book.id] ?? []).map(\.id))
            Menu {
                ForEach(appState.tags) { tag in
                    Button {
                        toggleTag(tag, attached: attached.contains(tag.id), for: book)
                    } label: {
                        if attached.contains(tag.id) {
                            Label(tag.name, systemImage: "checkmark")
                        } else {
                            Text(tag.name)
                        }
                    }
                }
            } label: {
                Label("标签", systemImage: "tag")
            }
        }

        Menu {
            Button("书架根目录") {
                Task {
                    try? await appState.bookRepo.updateGroup(bookIds: [book.id], groupId: 0)
                    await appState.refreshBooks()
                }
            }
            ForEach(appState.groups.filter { $0.id != 0 && !$0.isDeleted }) { grp in
                Button(grp.name) {
                    Task {
                        try? await appState.bookRepo.updateGroup(bookIds: [book.id], groupId: grp.id)
                        await appState.refreshBooks()
                    }
                }
            }
        } label: {
            Label("移动到分组", systemImage: "folder")
        }

        Menu {
            Button("标记为已读完") {
                Task {
                    var copy = book
                    copy.readingPercentage = 1.0
                    copy.lastReadTime = Date()
                    try? await appState.bookRepo.update(copy)
                    await appState.refreshBooks()
                }
            }
            Button("标记为未开始") {
                Task {
                    var copy = book
                    copy.readingPercentage = 0.0
                    copy.lastReadTime = nil
                    copy.lastReadPosition = ""
                    try? await appState.bookRepo.update(copy)
                    await appState.refreshBooks()
                }
            }
        } label: {
            Label("阅读状态", systemImage: "checkmark.circle")
        }

        Divider()

        Button {
            NSPasteboard.general.clearContents()
            NSPasteboard.general.setString(book.title, forType: .string)
            appState.showToast("已复制书名", kind: .info)
        } label: {
            Label("复制书名", systemImage: "doc.on.doc")
        }

        Button {
            let url = book.resolvedFileURL(storage: appState.storage)
            if FileManager.default.fileExists(atPath: url.path) {
                NSWorkspace.shared.activateFileViewerSelecting([url])
            } else {
                appState.showToast("本地文件不存在（可能仅在云端）", kind: .warning)
            }
        } label: {
            Label("在访达中显示", systemImage: "finder")
        }

        Button {
            Task {
                do {
                    try await appState.syncCoordinator.releaseLocalBook(
                        book,
                        config: appState.syncPrefs.webDAV.enabled ? appState.syncPrefs.webDAV : nil,
                        verifyCloudCopy: appState.syncPrefs.webDAV.enabled
                    )
                    await appState.refreshSyncStatuses(checkRemote: appState.syncPrefs.webDAV.enabled)
                    appState.showToast("已释放本地空间", kind: .success)
                } catch {
                    appState.showToast(error.localizedDescription, kind: .error)
                }
            }
        } label: {
            Label("释放本地空间", systemImage: "icloud.and.arrow.up")
        }

        Divider()

        Button(role: .destructive) {
            deletingBook = book
        } label: {
            Label("删除书籍", systemImage: "trash")
        }
    }

    private func setRating(_ value: Double, for book: Book) {
        Task {
            var copy = book
            copy.rating = value
            try? await appState.bookRepo.update(copy)
            await appState.refreshBooks()
        }
    }

    private func toggleTag(_ tag: BookTag, attached: Bool, for book: Book) {
        Task {
            if attached {
                try? await appState.tagRepo.removeTag(tagId: tag.id, fromBookId: book.id)
            } else {
                try? await appState.tagRepo.addTag(tagId: tag.id, toBookId: book.id)
            }
            await appState.refreshTags()
        }
    }

    @ViewBuilder
    private var emptyShelfView: some View {
        if isFiltering {
            EmptyStateView(
                systemImage: "line.3.horizontal.decrease.circle",
                title: "没有符合筛选条件的书籍",
                message: "清除筛选条件以查看所有藏书。",
                actionTitle: "清除筛选",
                action: {
                    appState.readingStatusFilter = .all
                    appState.selectedTagFilterIds.removeAll()
                    appState.filterUntaggedOnly = false
                    inlineFilterText = ""
                }
            )
            .frame(minHeight: 320)
        } else {
            ShelfEmptyLibraryView(
                isDropTargeted: appState.isFileDropTargeted,
                onImport: { appState.presentImportPicker() },
                title: "分组为空",
                message: "拖入或导入书籍"
            )
            .frame(height: 460)
            .padding(-Theme.Space.xl)
        }
    }

    // MARK: - Selection & Batch Operations

    private func toggleSelection(_ bookId: Int64) {
        if appState.selectedBookshelfIds.contains(bookId) {
            appState.selectedBookshelfIds.remove(bookId)
        } else {
            appState.selectedBookshelfIds.insert(bookId)
        }
    }

    private func batchMarkProgress(_ pct: Double, clearLastRead: Bool = false) async {
        let ids = appState.selectedBookshelfIds
        for var book in appState.books where ids.contains(book.id) {
            book.readingPercentage = pct
            book.lastReadTime = clearLastRead ? nil : Date()
            if clearLastRead { book.lastReadPosition = "" }
            try? await appState.bookRepo.update(book)
        }
        await appState.refreshBooks()
        appState.showToast("已更新 \(ids.count) 本书的状态", kind: .success)
    }

    private func batchMoveToGroup(_ groupId: Int64) async {
        let ids = Array(appState.selectedBookshelfIds)
        try? await appState.bookRepo.updateGroup(bookIds: ids, groupId: groupId)
        await appState.refreshBooks()
        appState.selectedBookshelfIds.removeAll()
        appState.isBookshelfMultiSelect = false
        appState.showToast("已移动 \(ids.count) 本书", kind: .success)
    }

    private func batchReleaseLocalSpace() async {
        let targets = appState.books.filter { appState.selectedBookshelfIds.contains($0.id) }
        var released = 0
        for book in targets {
            if (try? await appState.syncCoordinator.releaseLocalBook(
                book,
                config: appState.syncPrefs.webDAV.enabled ? appState.syncPrefs.webDAV : nil,
                verifyCloudCopy: appState.syncPrefs.webDAV.enabled
            )) != nil {
                released += 1
            }
        }
        await appState.refreshSyncStatuses(checkRemote: appState.syncPrefs.webDAV.enabled)
        appState.showToast("已释放 \(released) 本书的本地空间", kind: .success)
    }

    private func batchDeleteSelected() async {
        let targets = appState.books.filter { appState.selectedBookshelfIds.contains($0.id) }
        for book in targets {
            await deleteSingleBook(book, refresh: false)
        }
        appState.selectedBookshelfIds.removeAll()
        appState.isBookshelfMultiSelect = false
        await appState.refreshAll()
        appState.showToast("已删除 \(targets.count) 本书籍", kind: .info)
    }

    private func deleteSingleBook(_ book: Book, refresh: Bool = true) async {
        try? await appState.bookRepo.softDelete(id: book.id)
        try? FileManager.default.removeItem(at: book.resolvedFileURL(storage: appState.storage))
        if let coverURL = book.resolvedCoverURL(storage: appState.storage) {
            try? FileManager.default.removeItem(at: coverURL)
        }
        if refresh {
            await appState.refreshAll()
        }
    }
}

/// Sheet for batch assigning tags to multiple selected books.
private struct BatchAssignTagsSheet: View {
    @Bindable var appState: AppState
    let bookIds: [Int64]

    @Environment(\.dismiss) private var dismiss
    @DSAmbient private var ambient
    @State private var chosenTagIds: Set<Int64> = []
    @State private var newTagName: String = ""
    @State private var newTagColor: Color = Color(laPlaceRGB: LaPlacePalette.tagRGBPresets[0])

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.l) {
            HStack(spacing: Theme.Space.m) {
                IconTile("tag.fill", tint: ambient.accent, size: 40)
                VStack(alignment: .leading, spacing: 2) {
                    Text("分配标签")
                        .dsTitle2()
                    Text("为 \(bookIds.count) 本书籍添加标签")
                        .font(Theme.Typography.callout)
                        .foregroundStyle(.secondary)
                }
            }

            if !appState.tags.isEmpty {
                SoftCard(radius: Theme.Radius.control, padding: Theme.Space.m, level: .inset, shadow: nil) {
                    FlowLayout(spacing: 8, rowSpacing: 8) {
                        ForEach(appState.tags) { tag in
                            let selected = chosenTagIds.contains(tag.id)
                            TintedChip(
                                tag.name,
                                systemImage: selected ? "checkmark" : "circle.fill",
                                tint: Color(laPlaceRGB: tag.colorRGB),
                                isSelected: selected
                            ) {
                                if selected { chosenTagIds.remove(tag.id) } else { chosenTagIds.insert(tag.id) }
                            }
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            }

            HStack(spacing: Theme.Space.s) {
                TextField("或创建新标签…", text: $newTagName)
                    .textFieldStyle(.roundedBorder)
                    .onSubmit(createTag)
                ColorPicker("标签颜色", selection: $newTagColor, supportsOpacity: false)
                    .labelsHidden()
                Button("创建", action: createTag)
                    .buttonStyle(.dsSecondary(compact: true))
                    .disabled(newTagName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }

            HStack {
                Button("取消") { dismiss() }
                    .buttonStyle(.dsSecondary)
                    .keyboardShortcut(.cancelAction)
                Spacer()
                Button("应用标签") {
                    Task {
                        for bookId in bookIds {
                            for tagId in chosenTagIds {
                                try? await appState.tagRepo.addTag(tagId: tagId, toBookId: bookId)
                            }
                        }
                        await appState.refreshTags()
                        appState.showToast("已批量应用标签", kind: .success)
                        dismiss()
                    }
                }
                .buttonStyle(.dsPrimary)
                .keyboardShortcut(.defaultAction)
                .disabled(chosenTagIds.isEmpty)
            }
        }
        .padding(Theme.Space.xl)
        .background(ambient.surface(.canvas))
        .frame(width: 460)
    }

    private func createTag() {
        let trimmed = newTagName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        Task {
            if let tag = try? await appState.tagRepo.upsertTag(name: trimmed, colorRGB: newTagColor.laPlaceRGBInt) {
                await appState.refreshTags()
                chosenTagIds.insert(tag.id)
                newTagName = ""
            }
        }
    }
}
