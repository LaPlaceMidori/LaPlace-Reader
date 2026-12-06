import AppKit
import LaPlaceCore
import LaPlaceEngine
import LaPlaceUI
import SwiftUI
import UniformTypeIdentifiers

/// Master-detail Notes & Highlights manager:
/// Left pane lists books (covers, note counts, reading time); right pane shows filterable note
/// cards with Type × Colour filters, bookmark toggle, sorting, inline reader-note editing,
/// multi-select batch delete/export (floating glass bar), click-to-open-in-reader,
/// Excerpt Share Card, and Notes JSON export/import.
public struct NotesView: View {
    @Bindable var appState: AppState
    let onOpenBook: ((Book, BookLocation?) -> Void)?

    public init(
        appState: AppState,
        onOpenBook: ((Book, BookLocation?) -> Void)? = nil
    ) {
        self.appState = appState
        self.onOpenBook = onOpenBook
    }

    @State private var selectedBookId: Int64? = nil
    @State private var bookSearchQuery: String = ""
    @State private var showBooksWithoutNotes: Bool = false

    @State private var notesForSelectedBook: [BookNote] = []
    @State private var noteSearchQuery: String = ""
    @State private var selectedTypes: Set<BookNoteType> = NotesView.defaultTypes
    @State private var showBookmarks: Bool = false
    @State private var selectedColorHexes: Set<String> = []

    @State private var isMultiSelectMode: Bool = false
    @State private var selectedNoteIds: Set<Int64> = []

    @State private var editingNoteId: Int64? = nil
    @State private var editingReaderNoteText: String = ""

    @State private var exportSheetContext: ExportContext? = nil
    @State private var shareCardContext: ShareCardContext? = nil
    @State private var pendingImportConfirmation: PendingNotesImportConfirmation? = nil
    @State private var showDeleteBatchConfirm: Bool = false
    @State private var showColorPopover: Bool = false

    @DSAmbient private var ambient

    static let defaultTypes: Set<BookNoteType> = [.highlight, .underline, .wave]

    struct ExportContext: Identifiable {
        let id = UUID()
        let book: Book
        let notes: [BookNote]
        var format: NotesExportFormat = .markdown
    }

    struct ShareCardContext: Identifiable {
        let id = UUID()
        let excerpt: String
        let bookTitle: String
        let author: String
        let chapter: String
        let readerNote: String?
    }

    private var eInk: Bool { appState.appearance.eInkMode }
    private var oledDark: Bool { appState.appearance.oledTrueDark }

    private var filteredBooks: [Book] {
        let trimmed = bookSearchQuery.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return appState.books
            .filter { book in
                let count = appState.noteCountsByBook[book.id] ?? 0
                if !showBooksWithoutNotes && count == 0 && book.id != selectedBookId {
                    return false
                }
                if trimmed.isEmpty { return true }
                return book.title.lowercased().contains(trimmed) || book.author.lowercased().contains(trimmed)
            }
            .sorted { lhs, rhs in
                let lc = appState.noteCountsByBook[lhs.id] ?? 0
                let rc = appState.noteCountsByBook[rhs.id] ?? 0
                if lc != rc { return lc > rc }
                return (lhs.lastReadTime ?? lhs.updateTime) > (rhs.lastReadTime ?? rhs.updateTime)
            }
    }

    private var selectedBook: Book? {
        guard let id = selectedBookId else { return nil }
        return appState.books.first { $0.id == id }
    }

    private var displayedNotes: [BookNote] {
        let q = noteSearchQuery.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return notesForSelectedBook.filter { note in
            if note.type == .bookmark {
                guard showBookmarks else { return false }
            } else {
                guard selectedTypes.contains(note.type) else { return false }
                if !selectedColorHexes.isEmpty {
                    let norm = note.colorHex.replacingOccurrences(of: "#", with: "").uppercased()
                    guard selectedColorHexes.contains(norm) else { return false }
                }
            }
            if q.isEmpty { return true }
            return note.content.lowercased().contains(q)
                || note.chapter.lowercased().contains(q)
                || (note.readerNote?.lowercased().contains(q) ?? false)
        }
    }

    private var hasActiveFilters: Bool {
        selectedTypes != Self.defaultTypes || showBookmarks || !selectedColorHexes.isEmpty
            || !noteSearchQuery.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    private var typeFilterIsCustom: Bool {
        selectedTypes != Self.defaultTypes || showBookmarks
    }

    public var body: some View {
        HStack(spacing: 0) {
            leftBookListPane
                .frame(width: 268)

            Rectangle()
                .fill(ambient.hairline)
                .frame(width: ambient.hairlineWidth)
                .ignoresSafeArea()

            rightNotesDetailPane
                .frame(minWidth: 380, maxWidth: .infinity)
        }
        .dsCanvasBackground()
        .dsAppearance(eInk: eInk, oled: oledDark, accent: appState.accentColor)
        .task {
            selectInitialBookIfNeeded()
            await reloadSelectedBookNotes()
        }
        .onChange(of: filteredBooks.map(\.id)) { _, _ in
            selectInitialBookIfNeeded()
        }
        .onChange(of: selectedBookId) { _, _ in
            isMultiSelectMode = false
            selectedNoteIds.removeAll()
            editingNoteId = nil
            Task { await reloadSelectedBookNotes() }
        }
        .onChange(of: appState.reading.notesSortField) { _, _ in
            Task { await reloadSelectedBookNotes() }
        }
        .onChange(of: appState.reading.notesSortAscending) { _, _ in
            Task { await reloadSelectedBookNotes() }
        }
        .sheet(item: $exportSheetContext) { ctx in
            NotesExportSheet(appState: appState, book: ctx.book, notes: ctx.notes, initialFormat: ctx.format)
                .dsAppearance(eInk: eInk, oled: oledDark, accent: appState.accentColor)
        }
        .sheet(item: $shareCardContext) { ctx in
            ExcerptShareSheet(
                excerpt: ctx.excerpt,
                bookTitle: ctx.bookTitle,
                author: ctx.author,
                chapter: ctx.chapter,
                readerNote: ctx.readerNote
            )
            .dsAppearance(eInk: eInk, oled: oledDark, accent: appState.accentColor)
        }
        .sheet(item: $pendingImportConfirmation) { pending in
            NotesImportConfirmationSheet(appState: appState, pending: pending) {
                Task { await reloadSelectedBookNotes() }
            }
            .dsAppearance(eInk: eInk, oled: oledDark, accent: appState.accentColor)
        }
        .confirmationDialog(
            "删除选中的 \(selectedNoteIds.count) 条笔记？",
            isPresented: $showDeleteBatchConfirm,
            titleVisibility: .visible
        ) {
            Button("删除", role: .destructive) {
                Task { await deleteSelectedNotes() }
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("此操作无法撤销。")
        }
    }

    // MARK: - Left Book List

    private var leftBookListPane: some View {
        VStack(spacing: 0) {
            VStack(alignment: .leading, spacing: Theme.Space.m) {
                VStack(alignment: .leading, spacing: Theme.Space.xs) {
                    Text("笔记")
                        .dsLargeTitle()
                    let totalNotes = appState.noteCountsByBook.values.reduce(0, +)
                    let bookCount = appState.noteCountsByBook.values.filter { $0 > 0 }.count
                    Text("\(totalNotes) 条笔记 · \(bookCount) 本书")
                        .font(Theme.Typography.caption.monospacedDigit())
                        .foregroundStyle(.secondary)
                        .contentTransition(.numericText())
                }

                NotesSearchField(placeholder: "筛选书籍", text: $bookSearchQuery)

                HStack(spacing: Theme.Space.s) {
                    Text("显示无笔记书籍")
                        .font(Theme.Typography.caption)
                        .foregroundStyle(.secondary)
                    Spacer(minLength: 0)
                    Toggle("显示无笔记书籍", isOn: $showBooksWithoutNotes)
                        .labelsHidden()
                        .toggleStyle(.switch)
                        .controlSize(.mini)
                }
            }
            .padding(.horizontal, Theme.Space.l)
            .padding(.top, Theme.Space.xl)
            .padding(.bottom, Theme.Space.m)

            if filteredBooks.isEmpty {
                NotesEmptyState(
                    icon: "note.text",
                    title: "暂无笔记书籍",
                    message: ""
                )
            } else {
                ScrollView {
                    LazyVStack(spacing: 2) {
                        ForEach(filteredBooks) { book in
                            NotesBookRow(
                                book: book,
                                noteCount: appState.noteCountsByBook[book.id] ?? 0,
                                readSeconds: appState.readingSecondsByBook[book.id] ?? 0,
                                coverURL: book.resolvedCoverURL(storage: appState.storage),
                                coverCacheBuster: appState.coverCacheBuster,
                                isSelected: selectedBookId == book.id
                            ) {
                                withAnimation(ambient.animation(Theme.Motion.snappy)) {
                                    selectedBookId = book.id
                                }
                            }
                        }
                    }
                    .padding(.horizontal, Theme.Space.s)
                    .padding(.bottom, Theme.Space.l)
                }
                .scrollEdgeEffectStyle(ambient.flatChrome ? .hard : .soft, for: .top)
                .clipped()
            }
        }
    }

    // MARK: - Right Notes Detail

    @ViewBuilder
    private var rightNotesDetailPane: some View {
        if let book = selectedBook {
            VStack(spacing: 0) {
                notesHeaderBar(for: book)
                notesFilterBar
                Rectangle()
                    .fill(ambient.hairline)
                    .frame(height: ambient.hairlineWidth)

                ScrollView {
                    if displayedNotes.isEmpty {
                        NotesEmptyState(
                            icon: "highlighter",
                            title: notesForSelectedBook.isEmpty ? "还没有笔记" : "暂无匹配笔记",
                            message: notesForSelectedBook.isEmpty
                                ? "在阅读《\(book.title)》时划选文字，即可添加高亮、书签与批注。"
                                : "调整上方筛选条件，或在阅读《\(book.title)》时添加高亮、书签与批注。",
                            actionTitle: hasActiveFilters && !notesForSelectedBook.isEmpty ? "重置筛选" : "打开书籍阅读",
                            action: {
                                if hasActiveFilters && !notesForSelectedBook.isEmpty {
                                    resetFilters()
                                } else {
                                    openBook(book, location: BookLocation.decode(from: book.lastReadPosition))
                                }
                            }
                        )
                        .frame(minHeight: 360)
                    } else {
                        LazyVStack(spacing: Theme.Space.m) {
                            ForEach(displayedNotes) { note in
                                NoteCard(
                                    note: note,
                                    isMultiSelectMode: isMultiSelectMode,
                                    isSelected: selectedNoteIds.contains(note.id),
                                    isEditing: editingNoteId == note.id,
                                    editingText: $editingReaderNoteText,
                                    onToggleSelect: { toggleSelection(note) },
                                    onOpen: { openBook(book, location: BookLocation.decode(from: note.location)) },
                                    onStartEdit: {
                                        editingNoteId = note.id
                                        editingReaderNoteText = note.readerNote ?? ""
                                    },
                                    onCancelEdit: { editingNoteId = nil },
                                    onSaveEdit: { Task { await saveEditedReaderNote(note) } },
                                    onShare: {
                                        shareCardContext = ShareCardContext(
                                            excerpt: note.content,
                                            bookTitle: book.title,
                                            author: book.author,
                                            chapter: note.chapter,
                                            readerNote: note.readerNote
                                        )
                                    },
                                    onCopy: {
                                        NSPasteboard.general.clearContents()
                                        NSPasteboard.general.setString(note.content, forType: .string)
                                        appState.showToast("已复制摘录", kind: .info)
                                    },
                                    onDelete: { Task { await deleteSingleNote(note) } }
                                )
                            }
                        }
                        .padding(.horizontal, Theme.Space.xl)
                        .padding(.top, Theme.Space.m)
                        .padding(.bottom, isMultiSelectMode ? 96 : Theme.Space.xl)
                        .frame(maxWidth: 820)
                        .frame(maxWidth: .infinity)
                    }
                }
                .scrollEdgeEffectStyle(ambient.flatChrome ? .hard : .soft, for: .top)
                .clipped()
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            .overlay(alignment: .bottom) {
                if isMultiSelectMode {
                    batchBar(for: book)
                        .padding(.bottom, Theme.Space.l)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }
            }
            .animation(ambient.animation(Theme.Motion.snappy), value: isMultiSelectMode)
        } else {
            NotesEmptyState(
                icon: "books.vertical",
                title: "选择一本书籍",
                message: ""
            )
        }
    }

    private func notesHeaderBar(for book: Book) -> some View {
        let readSeconds = appState.readingSecondsByBook[book.id] ?? 0
        return HStack(alignment: .center, spacing: Theme.Space.m) {
            VStack(alignment: .leading, spacing: 4) {
                Text(book.title)
                    .font(Theme.Typography.serif(22, weight: .bold))
                    .lineLimit(2)
                    .minimumScaleFactor(0.85)
                HStack(spacing: Theme.Space.s) {
                    if !book.author.isEmpty {
                        Text(book.author)
                            .lineLimit(1)
                        Text("·").foregroundStyle(.quaternary)
                    }
                    Text("\(displayedNotes.count) / \(notesForSelectedBook.count) 条")
                        .lineLimit(1)
                        .monospacedDigit()
                        .contentTransition(.numericText())
                        .fixedSize(horizontal: true, vertical: false)
                    if readSeconds > 0 {
                        Text("·").foregroundStyle(.quaternary)
                        HStack(spacing: 4) {
                            Image(systemName: "clock")
                            Text(UIFormatters.formatDuration(readSeconds))
                                .lineLimit(1)
                        }
                        .fixedSize(horizontal: true, vertical: false)
                    }
                }
                .font(Theme.Typography.caption)
                .foregroundStyle(.secondary)
            }
            .layoutPriority(1)

            Spacer(minLength: Theme.Space.s)

            Button {
                withAnimation(ambient.animation(Theme.Motion.snappy)) {
                    isMultiSelectMode.toggle()
                    if !isMultiSelectMode { selectedNoteIds.removeAll() }
                }
            } label: {
                Image(systemName: "checklist")
                    .font(.system(size: 13, weight: .medium))
                    .frame(width: 20)
            }
            .buttonStyle(ANChipStyle(isActive: isMultiSelectMode))
            .disabled(displayedNotes.isEmpty)
            .help(isMultiSelectMode ? "退出批量选择" : "批量选择")
            .accessibilityLabel("批量选择")

            exportMenu(for: book)
        }
        .padding(.horizontal, Theme.Space.xl)
        .padding(.top, Theme.Space.xl)
        .padding(.bottom, Theme.Space.m)
    }

    private func exportMenu(for book: Book) -> some View {
        let canExport = !displayedNotes.isEmpty
        return Menu {
            Section("导出当前列表") {
                Button {
                    quickCopyAll(book: book)
                } label: {
                    Label("复制为纯文本", systemImage: "doc.on.doc")
                }
                .disabled(!canExport)
                Button {
                    openExport(book: book, format: .markdown)
                } label: {
                    Label("Markdown…", systemImage: "doc.richtext")
                }
                .disabled(!canExport)
                Button {
                    openExport(book: book, format: .txt)
                } label: {
                    Label("TXT…", systemImage: "doc.plaintext")
                }
                .disabled(!canExport)
                Button {
                    openExport(book: book, format: .csv)
                } label: {
                    Label("CSV…", systemImage: "tablecells")
                }
                .disabled(!canExport)
                Button {
                    openExport(book: book, format: .json)
                } label: {
                    Label("笔记 JSON…", systemImage: "curlybraces")
                }
                .disabled(!canExport)
            }
            Divider()
            Button {
                triggerImportNotesJSON(for: book)
            } label: {
                Label("从 JSON 导入…", systemImage: "square.and.arrow.down")
            }
        } label: {
            HStack(spacing: 6) {
                Image(systemName: "square.and.arrow.up")
                Text("导出")
                Image(systemName: "chevron.down")
                    .font(.system(size: 11, weight: .semibold))
                    .opacity(0.8)
            }
        }
        .menuStyle(.button)
        .buttonStyle(.dsPrimary(compact: true))
        .menuIndicator(.hidden)
        .fixedSize()
        .help("导出笔记或从 JSON 导入")
        .accessibilityLabel("导出与导入")
    }

    private var notesFilterBar: some View {
        VStack(spacing: Theme.Space.s + 2) {
            NotesSearchField(placeholder: "搜索摘录、批注或章节", text: $noteSearchQuery)

            HStack(spacing: Theme.Space.s) {
                typeMenu
                colorFilterButton
                sortMenu

                Spacer(minLength: Theme.Space.s)

                if hasActiveFilters {
                    Button {
                        resetFilters()
                    } label: {
                        HStack(spacing: 4) {
                            Image(systemName: "arrow.counterclockwise")
                            Text("重置")
                        }
                    }
                    .buttonStyle(ANChipStyle())
                    .help("重置全部筛选")
                    .transition(.opacity)
                }
            }
        }
        .padding(.horizontal, Theme.Space.xl)
        .padding(.bottom, Theme.Space.m)
        .animation(ambient.animation(Theme.Motion.snappy), value: hasActiveFilters)
    }

    private var typeMenu: some View {
        Menu {
            Toggle(isOn: typeBinding(.highlight)) { Label("高亮", systemImage: "highlighter") }
            Toggle(isOn: typeBinding(.underline)) { Label("下划线", systemImage: "underline") }
            Toggle(isOn: typeBinding(.wave)) { Label("波浪线", systemImage: "water.waves") }
            Divider()
            Toggle(isOn: $showBookmarks) { Label("书签", systemImage: "bookmark") }
        } label: {
            filterChipLabel(icon: "line.3.horizontal.decrease", text: typeSummary, active: typeFilterIsCustom)
        }
        .menuStyle(.button)
        .buttonStyle(ANChipStyle(isActive: typeFilterIsCustom))
        .menuIndicator(.hidden)
        .fixedSize()
        .help("按笔记类型筛选")
        .accessibilityLabel("类型筛选：\(typeSummary)")
    }

    private var typeSummary: String {
        if !typeFilterIsCustom { return "类型" }
        var names: [String] = []
        if selectedTypes.contains(.highlight) { names.append("高亮") }
        if selectedTypes.contains(.underline) { names.append("下划线") }
        if selectedTypes.contains(.wave) { names.append("波浪线") }
        if showBookmarks { names.append("书签") }
        if names.isEmpty { return "无类型" }
        return names.count <= 2 ? names.joined(separator: "、") : "类型 · \(names.count)"
    }

    private func typeBinding(_ type: BookNoteType) -> Binding<Bool> {
        Binding(
            get: { selectedTypes.contains(type) },
            set: { on in
                if on { selectedTypes.insert(type) } else { selectedTypes.remove(type) }
            }
        )
    }

    private var colorFilterButton: some View {
        let active = !selectedColorHexes.isEmpty
        return Button {
            showColorPopover.toggle()
        } label: {
            HStack(spacing: 6) {
                if active {
                    HStack(spacing: -4) {
                        ForEach(Array(selectedColorHexes.sorted().prefix(3)), id: \.self) { hex in
                            Circle()
                                .fill(eInk ? Color.primary.opacity(0.6) : Color(laPlaceHex: hex))
                                .frame(width: 12, height: 12)
                                .overlay(Circle().strokeBorder(ambient.surface(.canvas), lineWidth: 1.5))
                        }
                    }
                } else {
                    Image(systemName: "paintpalette")
                }
                Text(active ? "\(selectedColorHexes.count) 种颜色" : "颜色")
                Image(systemName: "chevron.down")
                    .font(.system(size: 11, weight: .medium))
                    .opacity(0.6)
            }
        }
        .buttonStyle(ANChipStyle(isActive: active))
        .help("按高亮颜色筛选")
        .accessibilityLabel("颜色筛选")
        .popover(isPresented: $showColorPopover, arrowEdge: .bottom) {
            colorPopover
                .dsAppearance(eInk: eInk, oled: oledDark, accent: appState.accentColor)
        }
    }

    private var colorPopover: some View {
        VStack(alignment: .leading, spacing: Theme.Space.m) {
            HStack {
                Text("高亮颜色")
                    .font(Theme.Typography.headline)
                Spacer()
                if !selectedColorHexes.isEmpty {
                    Button("全部颜色") { selectedColorHexes.removeAll() }
                        .buttonStyle(.plain)
                        .font(Theme.Typography.captionEmphasis)
                        .foregroundStyle(ambient.accent)
                }
            }
            HStack(spacing: Theme.Space.m) {
                ForEach(Array(BookNote.defaultColors.enumerated()), id: \.element) { index, hex in
                    let upper = hex.uppercased()
                    let isSelected = selectedColorHexes.contains(upper)
                    let swatchColor = eInk ? Color.primary.opacity(0.55) : Color(laPlaceHex: upper)
                    let checkColor = checkmarkColor(forHex: upper)
                    Button {
                        if isSelected { selectedColorHexes.remove(upper) } else { selectedColorHexes.insert(upper) }
                    } label: {
                        VStack(spacing: 6) {
                            Circle()
                                .fill(swatchColor)
                                .frame(width: 28, height: 28)
                                .overlay(Circle().strokeBorder(ambient.hairline, lineWidth: 0.5))
                                .overlay {
                                    if isSelected {
                                        Image(systemName: "checkmark")
                                            .font(.system(size: 11, weight: .bold))
                                            .foregroundStyle(checkColor)
                                    }
                                }
                                .overlay(
                                    Circle()
                                        .strokeBorder(ambient.accent.opacity(isSelected ? 0.9 : 0), lineWidth: 2)
                                        .padding(-4)
                                )
                            Text(Self.colorName(at: index))
                                .font(Theme.Typography.micro)
                                .foregroundStyle(isSelected ? Color.primary : Color.secondary)
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("\(Self.colorName(at: index))\(isSelected ? "，已选中" : "")")
                }
            }
        }
        .padding(Theme.Space.l)
    }

    private func checkmarkColor(forHex hex: String) -> Color {
        if ambient.eInk { return ambient.surface(.canvas) }
        let ns = NSColor(Color(laPlaceHex: hex)).usingColorSpace(.sRGB)
        let r = ns?.redComponent ?? 0.5
        let g = ns?.greenComponent ?? 0.5
        let b = ns?.blueComponent ?? 0.5
        let luminance = 0.299 * r + 0.587 * g + 0.114 * b
        if luminance > 0.62 {
            return ambient.isDark ? ambient.surface(.canvas) : Color.primary
        } else {
            return ambient.isDark ? Color.primary : ambient.surface(.raised)
        }
    }

    private static func colorName(at index: Int) -> String {
        let names = ["黄色", "绿色", "蓝色", "红色", "紫色"]
        return index < names.count ? names[index] : "颜色"
    }

    private var sortMenu: some View {
        Menu {
            Picker("排序方式", selection: Binding(
                get: { appState.reading.notesSortField },
                set: { appState.reading.notesSortField = $0 }
            )) {
                Text("创建时间").tag(NotesSortField.createTime)
                Text("更新时间").tag(NotesSortField.updateTime)
                Text("书中位置").tag(NotesSortField.location)
            }
            .pickerStyle(.inline)

            Picker("顺序", selection: Binding(
                get: { appState.reading.notesSortAscending },
                set: { appState.reading.notesSortAscending = $0 }
            )) {
                Label("升序", systemImage: "arrow.up").tag(true)
                Label("降序", systemImage: "arrow.down").tag(false)
            }
            .pickerStyle(.inline)
        } label: {
            filterChipLabel(
                icon: appState.reading.notesSortAscending ? "arrow.up" : "arrow.down",
                text: appState.reading.notesSortField.displayName,
                active: false
            )
        }
        .menuStyle(.button)
        .buttonStyle(ANChipStyle())
        .menuIndicator(.hidden)
        .fixedSize()
        .help("排序方式")
        .accessibilityLabel("排序：\(appState.reading.notesSortField.displayName)，\(appState.reading.notesSortAscending ? "升序" : "降序")")
    }

    private func filterChipLabel(icon: String, text: String, active: Bool) -> some View {
        HStack(spacing: 6) {
            Image(systemName: icon)
            Text(text).lineLimit(1)
            Image(systemName: "chevron.down")
                .font(.system(size: 11, weight: .medium))
                .opacity(0.6)
        }
    }

    // MARK: - Floating batch bar

    private func batchBar(for book: Book) -> some View {
        HStack(spacing: Theme.Space.xs + 2) {
            HStack(spacing: 5) {
                Image(systemName: "checkmark.circle.fill")
                    .font(.system(size: 13, weight: .medium))
                    .foregroundStyle(ambient.accent)
                Text("已选 \(selectedNoteIds.count) 条")
                    .font(Theme.Typography.numeric(13, weight: .semibold))
                    .contentTransition(.numericText())
            }
            .padding(.leading, Theme.Space.s)

            Rectangle().fill(ambient.hairline).frame(width: ambient.hairlineWidth, height: 18)

            Button(selectedNoteIds.count == displayedNotes.count ? "全不选" : "全选") {
                if selectedNoteIds.count == displayedNotes.count {
                    selectedNoteIds.removeAll()
                } else {
                    selectedNoteIds = Set(displayedNotes.map(\.id))
                }
            }
            .buttonStyle(ANChipStyle())

            Button {
                let chosen = displayedNotes.filter { selectedNoteIds.contains($0.id) }
                exportSheetContext = ExportContext(book: book, notes: chosen)
            } label: {
                Label("导出", systemImage: "square.and.arrow.up")
            }
            .buttonStyle(ANChipStyle())
            .disabled(selectedNoteIds.isEmpty)
            .help("导出所选笔记")

            Button(role: .destructive) {
                showDeleteBatchConfirm = true
            } label: {
                Label("删除", systemImage: "trash")
            }
            .buttonStyle(ANChipStyle(tint: Theme.danger, isActive: !selectedNoteIds.isEmpty))
            .disabled(selectedNoteIds.isEmpty)
            .help("删除所选笔记")

            Button("完成") {
                isMultiSelectMode = false
                selectedNoteIds.removeAll()
            }
            .buttonStyle(.dsPrimary(compact: true))
            .keyboardShortcut(.defaultAction)
        }
        .padding(.horizontal, Theme.Space.s)
        .padding(.vertical, Theme.Space.s)
        .dsGlassCapsule()
    }

    // MARK: - Actions

    private func openBook(_ book: Book, location: BookLocation?) {
        if let onOpenBook {
            onOpenBook(book, location)
        } else {
            appState.openBook(book.id, location: location)
        }
    }

    private func selectInitialBookIfNeeded() {
        if let currentId = selectedBookId, appState.books.contains(where: { $0.id == currentId }) {
            return
        }
        selectedBookId = filteredBooks.first?.id ?? appState.books.first?.id
    }

    private func resetFilters() {
        selectedTypes = Self.defaultTypes
        showBookmarks = false
        selectedColorHexes.removeAll()
        noteSearchQuery = ""
    }

    private func toggleSelection(_ note: BookNote) {
        if selectedNoteIds.contains(note.id) {
            selectedNoteIds.remove(note.id)
        } else {
            selectedNoteIds.insert(note.id)
        }
    }

    private func openExport(book: Book, format: NotesExportFormat) {
        exportSheetContext = ExportContext(book: book, notes: displayedNotes, format: format)
    }

    private func quickCopyAll(book: Book) {
        do {
            let output = try appState.notesExportImportService.exportNotes(
                book: book,
                notes: displayedNotes,
                format: .copy,
                mergeChapters: appState.reading.notesExportMergeChapters
            )
            NSPasteboard.general.clearContents()
            NSPasteboard.general.setString(output.text, forType: .string)
            appState.showToast("已复制 \(displayedNotes.count) 条笔记到剪贴板", kind: .success)
        } catch {
            appState.showToast(error.localizedDescription, kind: .error)
        }
    }

    private func reloadSelectedBookNotes() async {
        guard let bookId = selectedBookId else {
            notesForSelectedBook = []
            return
        }
        notesForSelectedBook = (try? await appState.noteRepo.fetchNotes(
            bookId: bookId,
            sortBy: appState.reading.notesSortField,
            ascending: appState.reading.notesSortAscending
        )) ?? []
    }

    private func saveEditedReaderNote(_ note: BookNote) async {
        var updated = note
        let trimmed = editingReaderNoteText.trimmingCharacters(in: .whitespacesAndNewlines)
        updated.readerNote = trimmed.isEmpty ? nil : trimmed
        updated.updateTime = Date()
        do {
            try await appState.noteRepo.update(updated)
            editingNoteId = nil
            await reloadSelectedBookNotes()
            appState.showToast("已更新批注", kind: .success)
        } catch {
            appState.showToast(error.localizedDescription, kind: .error)
        }
    }

    private func deleteSingleNote(_ note: BookNote) async {
        do {
            try await appState.noteRepo.delete(id: note.id)
            await reloadSelectedBookNotes()
            await appState.refreshNoteCountsAndReadingTimes()
        } catch {
            appState.showToast(error.localizedDescription, kind: .error)
        }
    }

    private func deleteSelectedNotes() async {
        let ids = Array(selectedNoteIds)
        do {
            try await appState.noteRepo.deleteBatch(ids: ids)
            selectedNoteIds.removeAll()
            isMultiSelectMode = false
            await reloadSelectedBookNotes()
            await appState.refreshNoteCountsAndReadingTimes()
            appState.showToast("已删除 \(ids.count) 条笔记", kind: .success)
        } catch {
            appState.showToast(error.localizedDescription, kind: .error)
        }
    }

    private func triggerImportNotesJSON(for book: Book) {
        let panel = NSOpenPanel()
        panel.allowedContentTypes = [.json]
        panel.allowsMultipleSelection = false
        panel.canChooseDirectories = false
        panel.message = "选择要导入的笔记 JSON 文件"
        guard panel.runModal() == .OK, let url = panel.url else { return }

        Task {
            do {
                let data = try Data(contentsOf: url)
                let inspection = try appState.notesExportImportService.inspectNotesJSON(data: data, targetBook: book)
                switch inspection.matchKind {
                case .exactMd5:
                    let summary = try await appState.notesExportImportService.importNotesJSON(
                        data: data,
                        targetBook: book,
                        noteRepository: appState.noteRepo
                    )
                    await reloadSelectedBookNotes()
                    await appState.refreshNoteCountsAndReadingTimes()
                    appState.showToast(
                        "MD5 精准匹配！已导入 \(summary.importedCount) 条笔记（更新 \(summary.updatedCount)）",
                        kind: .success
                    )
                case .fuzzyTitleAuthor, .none:
                    pendingImportConfirmation = PendingNotesImportConfirmation(
                        data: data,
                        inspection: inspection,
                        targetBook: book
                    )
                }
            } catch {
                appState.showToast(error.localizedDescription, kind: .error)
            }
        }
    }
}

// MARK: - Search field

private struct NotesSearchField: View {
    let placeholder: String
    @Binding var text: String
    @FocusState private var focused: Bool
    @DSAmbient private var ambient

    var body: some View {
        HStack(spacing: Theme.Space.s) {
            Image(systemName: "magnifyingglass")
                .font(.system(size: 12, weight: .medium))
                .foregroundStyle(.tertiary)
            TextField(placeholder, text: $text)
                .textFieldStyle(.plain)
                .font(Theme.Typography.callout)
                .focused($focused)
            if !text.isEmpty {
                Button {
                    text = ""
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .font(.system(size: 13))
                        .foregroundStyle(.tertiary)
                }
                .buttonStyle(.plain)
                .help("清除")
                .accessibilityLabel("清除搜索")
            }
        }
        .padding(.horizontal, Theme.Space.m)
        .frame(height: 34)
        .background(
            RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                .fill(ambient.eInk ? Color.clear : ambient.surface(.inset))
        )
        .overlay {
            RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                .strokeBorder(
                    focused ? ambient.accent.opacity(0.7) : (ambient.eInk ? Color.primary.opacity(0.6) : ambient.hairline),
                    lineWidth: focused ? 1.5 : ambient.hairlineWidth
                )
        }
        .animation(ambient.animation(Theme.Motion.hover), value: focused)
        .contentShape(Rectangle())
        .onTapGesture { focused = true }
    }
}

// MARK: - Book row

private struct NotesBookRow: View {
    let book: Book
    let noteCount: Int
    let readSeconds: Int
    let coverURL: URL?
    let coverCacheBuster: Int
    let isSelected: Bool
    let onSelect: () -> Void

    @State private var hovering = false
    @DSAmbient private var ambient

    var body: some View {
        Button(action: onSelect) {
            HStack(spacing: Theme.Space.m) {
                BookCoverView(
                    title: book.title,
                    author: book.author,
                    coverURL: coverURL,
                    showTitleOnDefault: true,
                    showAuthorOnDefault: false,
                    eInkMode: ambient.eInk,
                    cornerRadius: 5,
                    cacheBuster: coverCacheBuster
                )
                .frame(width: 42, height: 58)
                .dsShadow(Theme.Shadow.cover)

                VStack(alignment: .leading, spacing: 4) {
                    Text(book.title)
                        .font(Theme.Typography.serif(13, weight: .semibold))
                        .foregroundStyle(.primary)
                        .lineLimit(2)
                        .multilineTextAlignment(.leading)
                    if !book.author.isEmpty {
                        Text(book.author)
                            .font(Theme.Typography.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                    HStack(spacing: Theme.Space.s) {
                        HStack(spacing: 3) {
                            Image(systemName: "highlighter")
                                .font(.system(size: 11, weight: .medium))
                            Text("\(noteCount)")
                                .monospacedDigit()
                        }
                        if readSeconds > 0 {
                            HStack(spacing: 3) {
                                Image(systemName: "clock")
                                    .font(.system(size: 11, weight: .medium))
                                Text(UIFormatters.formatDuration(readSeconds))
                                    .lineLimit(1)
                            }
                        }
                    }
                    .font(Theme.Typography.micro)
                    .foregroundStyle(isSelected ? ambient.accent : Color.secondary)
                }
                Spacer(minLength: 0)
            }
            .padding(Theme.Space.s + 2)
            .background(
                RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                    .fill(
                        ambient.eInk
                            ? Color.clear
                            : (isSelected ? ambient.accentSelectionFill : (hovering ? Theme.Surface.hover : Color.clear))
                    )
            )
            .overlay {
                if ambient.eInk {
                    RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                        .strokeBorder(Color.primary, lineWidth: isSelected ? 2 : (hovering ? 1 : 0))
                }
            }
            .contentShape(RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous))
        }
        .buttonStyle(.plain)
        .onHover { hovering = $0 }
        .animation(ambient.animation(Theme.Motion.hover), value: hovering)
        .accessibilityLabel("\(book.title)，\(noteCount) 条笔记")
        .accessibilityAddTraits(isSelected ? [.isSelected, .isButton] : .isButton)
    }
}

// MARK: - Note card

private struct NoteCard: View {
    let note: BookNote
    let isMultiSelectMode: Bool
    let isSelected: Bool
    let isEditing: Bool
    @Binding var editingText: String
    let onToggleSelect: () -> Void
    let onOpen: () -> Void
    let onStartEdit: () -> Void
    let onCancelEdit: () -> Void
    let onSaveEdit: () -> Void
    let onShare: () -> Void
    let onCopy: () -> Void
    let onDelete: () -> Void

    @State private var hovering = false
    @DSAmbient private var ambient

    private var barColor: Color {
        if ambient.eInk { return .primary }
        return note.type == .bookmark ? ambient.accent : Color(laPlaceHex: note.colorHex)
    }

    private var typeIcon: String {
        switch note.type {
        case .highlight: return "highlighter"
        case .underline: return "underline"
        case .wave: return "water.waves"
        case .bookmark: return "bookmark"
        }
    }

    private var readerNoteText: String? {
        guard let text = note.readerNote?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty else { return nil }
        return text
    }

    var body: some View {
        HStack(alignment: .top, spacing: Theme.Space.m) {
            if isMultiSelectMode {
                Button(action: onToggleSelect) {
                    Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                        .font(.system(size: 18, weight: .medium))
                        .foregroundStyle(isSelected ? ambient.accent : Color.secondary)
                        .contentTransition(.symbolEffect(.replace))
                        .frame(width: 28, height: 28)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(isSelected ? "取消选择" : "选择此笔记")
                .padding(.top, 2)
                .transition(.opacity.combined(with: .move(edge: .leading)))
            }

            Capsule(style: .continuous)
                .fill(barColor)
                .frame(width: 4)
                .opacity(note.type == .bookmark ? 0.8 : 1)

            VStack(alignment: .leading, spacing: Theme.Space.m) {
                // Metadata
                HStack(spacing: 6) {
                    Image(systemName: typeIcon)
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(ambient.eInk ? Color.primary : barColor)
                    if !note.chapter.isEmpty {
                        Text(note.chapter)
                            .font(Theme.Typography.captionEmphasis)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                    Spacer(minLength: Theme.Space.s)
                    Text(UIFormatters.formatDate(note.updateTime, includeTime: true))
                        .font(Theme.Typography.caption.monospacedDigit())
                        .foregroundStyle(.tertiary)
                        .lineLimit(1)
                }

                // Quote — click jumps directly to Reader at exact location
                quoteText
                    .contentShape(Rectangle())
                    .onTapGesture {
                        if isMultiSelectMode { onToggleSelect() } else { onOpen() }
                    }

                // Reader-note callout / inline editor
                if isEditing {
                    editor
                } else if let readerNote = readerNoteText {
                    HStack(alignment: .top, spacing: Theme.Space.s) {
                        Image(systemName: "text.bubble")
                            .font(.system(size: 12, weight: .medium))
                            .foregroundStyle(ambient.eInk ? Color.primary : barColor)
                            .padding(.top, 2)
                        Text(readerNote)
                            .font(Theme.Typography.callout)
                            .foregroundStyle(.primary.opacity(0.85))
                            .lineSpacing(3)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .textSelection(.enabled)
                    }
                    .padding(Theme.Space.m)
                    .background(
                        RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                            .fill(ambient.eInk ? Color.clear : barColor.opacity(ambient.isDark ? 0.14 : 0.12))
                    )
                    .overlay {
                        if ambient.eInk {
                            RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                                .strokeBorder(Color.primary.opacity(0.6), lineWidth: 1)
                        }
                    }
                }

                actionRow
            }
        }
        .padding(Theme.Space.l)
        .dsSurface(.raised, radius: Theme.Radius.card)
        .dsShadow(hovering && !isMultiSelectMode ? Theme.Shadow.raised : Theme.Shadow.hairline)
        .overlay {
            RoundedRectangle(cornerRadius: Theme.Radius.card, style: .continuous)
                .strokeBorder(ambient.accent, lineWidth: isSelected ? 2 : 0)
        }
        .onHover { hovering = $0 }
        .animation(ambient.animation(Theme.Motion.hover), value: hovering)
        .contextMenu {
            Button { onOpen() } label: { Label("跳转阅读", systemImage: "arrow.up.right.square") }
            Button { onStartEdit() } label: { Label("编辑想法", systemImage: "pencil") }
            Button { onShare() } label: { Label("分享卡片", systemImage: "photo.artframe") }
            Button { onCopy() } label: { Label("复制摘录", systemImage: "doc.on.doc") }
            Divider()
            Button(role: .destructive) { onDelete() } label: { Label("删除笔记", systemImage: "trash") }
        }
        .accessibilityElement(children: .contain)
    }

    @ViewBuilder
    private var quoteText: some View {
        let base = Text(note.content)
            .font(Theme.Typography.serif(note.content.count > 140 ? 14 : 15, weight: .regular))
            .lineSpacing(6)
            .foregroundStyle(.primary)
        Group {
            switch note.type {
            case .underline:
                base.underline(true, color: ambient.eInk ? .primary : barColor)
            case .wave:
                base.underline(true, pattern: .dot, color: ambient.eInk ? .primary : barColor)
            default:
                base
            }
        }
        .textSelection(.enabled)
        .frame(maxWidth: .infinity, alignment: .leading)
        .fixedSize(horizontal: false, vertical: true)
    }

    private var editor: some View {
        VStack(alignment: .trailing, spacing: Theme.Space.s) {
            TextEditor(text: $editingText)
                .font(Theme.Typography.callout)
                .scrollContentBackground(.hidden)
                .frame(minHeight: 72, maxHeight: 150)
                .padding(Theme.Space.s)
                .background(
                    RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                        .fill(ambient.eInk ? Color.clear : ambient.surface(.inset))
                )
                .overlay(
                    RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                        .strokeBorder(ambient.accent.opacity(0.7), lineWidth: 1.5)
                )

            HStack(spacing: Theme.Space.s) {
                Button("取消", action: onCancelEdit)
                    .buttonStyle(.dsSecondary(compact: true))
                    .keyboardShortcut(.cancelAction)
                Button("保存批注", action: onSaveEdit)
                    .buttonStyle(.dsPrimary(compact: true))
            }
        }
    }

    private var actionRow: some View {
        let showActions = (hovering || isEditing) && !isMultiSelectMode
        return ZStack(alignment: .leading) {
            HStack(spacing: 5) {
                Image(systemName: typeIcon)
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(ambient.eInk ? Color.primary : barColor)
                Text(note.type.displayName)
                    .font(Theme.Typography.micro)
                    .foregroundStyle(.tertiary)
                Spacer(minLength: 0)
            }
            .frame(height: 28)
            .opacity(showActions ? 0 : 1)

            HStack(spacing: 2) {
                Button(action: onOpen) {
                    HStack(spacing: 5) {
                        Image(systemName: "arrow.up.right.square")
                        Text("跳转阅读").font(Theme.Typography.captionEmphasis)
                    }
                }
                .buttonStyle(ANActionButtonStyle(tint: .secondary, fixedSquare: false))
                .help("在阅读器中打开此处")

                Button(action: onStartEdit) {
                    Image(systemName: "pencil")
                }
                .buttonStyle(ANActionButtonStyle())
                .help("编辑想法")
                .accessibilityLabel("编辑想法")

                Button(action: onShare) {
                    Image(systemName: "photo.artframe")
                }
                .buttonStyle(ANActionButtonStyle())
                .help("生成分享卡片")
                .accessibilityLabel("分享卡片")

                Button(action: onCopy) {
                    Image(systemName: "doc.on.doc")
                }
                .buttonStyle(ANActionButtonStyle())
                .help("复制摘录")
                .accessibilityLabel("复制摘录")

                Spacer(minLength: 0)

                Button(role: .destructive, action: onDelete) {
                    Image(systemName: "trash")
                }
                .buttonStyle(ANActionButtonStyle(tint: Theme.danger))
                .help("删除笔记")
                .accessibilityLabel("删除笔记")
            }
            .padding(.leading, -Theme.Space.s)
            .opacity(showActions ? 1 : 0)
            .allowsHitTesting(showActions)
        }
        .padding(.top, -Theme.Space.xs)
        .animation(ambient.animation(Theme.Motion.hover), value: showActions)
    }
}

// MARK: - Empty state

private struct NotesEmptyState: View {
    let icon: String
    let title: String
    let message: String
    var actionTitle: String? = nil
    var action: (() -> Void)? = nil

    @DSAmbient private var ambient

    var body: some View {
        VStack(spacing: Theme.Space.m) {
            Image(systemName: icon)
                .font(.system(size: 26, weight: .medium))
                .symbolRenderingMode(.hierarchical)
                .foregroundStyle(ambient.eInk ? AnyShapeStyle(Color.primary) : AnyShapeStyle(ambient.accentGradient))
                .frame(width: 64, height: 64)
                .background(Circle().fill(ambient.eInk ? AnyShapeStyle(Color.clear) : AnyShapeStyle(ambient.accentWash)))
                .overlay(Circle().strokeBorder(ambient.eInk ? Color.primary : ambient.accent.opacity(0.16), lineWidth: ambient.eInk ? 1.5 : 0.5))
                .padding(.bottom, Theme.Space.xs)
            Text(title)
                .font(Theme.Typography.headline)
            if !message.isEmpty {
                Text(message)
                    .font(Theme.Typography.callout)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .lineSpacing(3)
                    .frame(maxWidth: 320)
            }
            if let actionTitle, let action {
                Button(actionTitle, action: action)
                    .buttonStyle(.dsPrimary)
                    .padding(.top, Theme.Space.s)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .padding(Theme.Space.xxl)
    }
}
