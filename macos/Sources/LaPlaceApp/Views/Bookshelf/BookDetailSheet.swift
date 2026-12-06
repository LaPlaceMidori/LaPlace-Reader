import AppKit
import Charts
import LaPlaceCore
import LaPlaceEngine
import LaPlaceUI
import SwiftUI
import UniformTypeIdentifiers

/// Apple-Books-grade Book Detail & Metadata Editor sheet:
/// blurred-cover backdrop hero, large cover with shadow & cover picker, prominent 开始阅读,
/// 更多 menu, metadata grid, tag pills & creator, rating, metadata editing, and daily reading chart.
public struct BookDetailSheet: View {
    @Bindable var appState: AppState
    public let initialBook: Book
    public let onOpenBook: (Book, BookLocation?) -> Void

    @Environment(\.dismiss) private var dismiss
    @DSAmbient private var ambient

    @State private var title: String
    @State private var author: String
    @State private var descriptionText: String
    @State private var rating: Double
    @State private var groupId: Int64
    @State private var currentBook: Book

    @State private var backdropImage: NSImage? = nil
    @State private var hoveringCover: Bool = false
    @State private var bookTags: [BookTag] = []
    @State private var newTagName: String = ""
    @State private var newTagColor: Color = Color(laPlaceRGB: LaPlacePalette.tagRGBPresets[0])
    @State private var dailyRecords: [ReadingTime] = []
    @State private var showDeleteConfirm: Bool = false
    @State private var isBusy: Bool = false

    public init(
        appState: AppState,
        book: Book,
        onOpenBook: @escaping (Book, BookLocation?) -> Void
    ) {
        self.appState = appState
        self.initialBook = book
        self.onOpenBook = onOpenBook
        _currentBook = State(initialValue: book)
        _title = State(initialValue: book.title)
        _author = State(initialValue: book.author)
        _descriptionText = State(initialValue: book.description)
        _rating = State(initialValue: book.rating)
        _groupId = State(initialValue: book.groupId)
    }

    private var eInk: Bool { appState.appearance.eInkMode || ambient.eInk }

    private var hasUnsavedChanges: Bool {
        title.trimmingCharacters(in: .whitespacesAndNewlines) != currentBook.title
            || author.trimmingCharacters(in: .whitespacesAndNewlines) != currentBook.author
            || descriptionText.trimmingCharacters(in: .whitespacesAndNewlines) != currentBook.description
            || abs(rating - currentBook.rating) > 0.01
            || groupId != currentBook.groupId
    }

    private var activeGroups: [BookGroup] {
        appState.groups
            .filter { $0.id != 0 && !$0.isDeleted }
            .sorted { UIFormatters.pinyinSortKey($0.name) < UIFormatters.pinyinSortKey($1.name) }
    }

    private var syncStatus: BookSyncStatus {
        appState.bookSyncStatuses[currentBook.id] ?? .localOnly
    }

    private var coverTaskKey: String {
        "\(currentBook.resolvedCoverURL(storage: appState.storage)?.path ?? "none")#\(appState.coverCacheBuster)"
    }

    private var readActionTitle: String {
        currentBook.isReading ? "继续阅读" : "开始阅读"
    }

    public var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: Theme.Space.xl) {
                    heroHeader

                    VStack(alignment: .leading, spacing: Theme.Space.l) {
                        metadataGridCard
                        bookInfoEditorCard
                        tagsCard
                        dailyReadingCard
                    }
                    .padding(.horizontal, Theme.Space.xl)
                    .padding(.bottom, Theme.Space.xl)
                }
            }

            Rectangle()
                .fill(ambient.hairline)
                .frame(height: ambient.hairlineWidth)

            sheetFooter
                .padding(.horizontal, Theme.Space.xl)
                .padding(.vertical, Theme.Space.m + 2)
                .background(ambient.surface(.raised))
        }
        .background(ambient.surface(.canvas))
        .frame(width: 720, height: 680)
        .task {
            bookTags = (try? await appState.tagRepo.fetchTags(forBookId: currentBook.id)) ?? []
            dailyRecords = (try? await appState.readingTimeRepo.fetch(bookId: currentBook.id)) ?? []
        }
        .task(id: coverTaskKey) {
            if let url = currentBook.resolvedCoverURL(storage: appState.storage) {
                backdropImage = await CoverImageCache.shared.image(for: url, maxPixelSize: 280)
            } else {
                backdropImage = nil
            }
        }
        .confirmationDialog(
            "确认删除《\(currentBook.title)》？",
            isPresented: $showDeleteConfirm,
            titleVisibility: .visible
        ) {
            Button("删除书籍与本地文件", role: .destructive) {
                Task { await deleteBook() }
            }
            Button("取消", role: .cancel) {}
        }
    }

    // MARK: - Blurred Cover Backdrop Hero

    private var heroHeader: some View {
        ZStack(alignment: .bottomLeading) {
            heroBackdrop

            HStack(alignment: .bottom, spacing: Theme.Space.xl) {
                // Large cover with shadow + hover cover picker pill
                ZStack(alignment: .bottom) {
                    BookCoverView(
                        title: title.isEmpty ? currentBook.title : title,
                        author: author,
                        coverURL: currentBook.resolvedCoverURL(storage: appState.storage),
                        formatBadge: currentBook.format.displayName,
                        eInkMode: eInk,
                        cornerRadius: Theme.Radius.cover + 2,
                        cacheBuster: appState.coverCacheBuster
                    )
                    .frame(width: 144)
                    .dsShadow(Theme.Shadow.floating)

                    if hoveringCover {
                        Button {
                            chooseCustomCover()
                        } label: {
                            Label("更换封面", systemImage: "photo")
                                .font(Theme.Typography.micro)
                                .foregroundStyle(.primary)
                                .padding(.horizontal, 10)
                                .padding(.vertical, 5)
                                .dsGlassCapsule(interactive: true)
                        }
                        .buttonStyle(.plain)
                        .padding(.bottom, Theme.Space.s)
                        .transition(.opacity.combined(with: .scale(scale: 0.92)))
                        .help("选择自定义封面图片")
                    }
                }
                .onHover { hoveringCover = $0 }
                .dsAnimation(Theme.Motion.hover, value: hoveringCover)

                VStack(alignment: .leading, spacing: Theme.Space.s) {
                    HStack(spacing: Theme.Space.s) {
                        TintedChip(currentBook.format.displayName, compact: true)
                        if syncStatus != .localOnly {
                            syncStatusBadge
                        }
                        if let loc = shelfLocationLabel(for: currentBook), currentBook.isReading {
                            Text(loc)
                                .font(Theme.Typography.micro)
                                .foregroundStyle(.secondary)
                        }
                    }

                    Text(title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? currentBook.title : title)
                        .font(Theme.Typography.serif(24, weight: .bold))
                        .lineLimit(2)
                        .multilineTextAlignment(.leading)

                    if !author.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        Text(author)
                            .font(Theme.Typography.body)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }

                    // Interactive half-star rating
                    HStack(spacing: Theme.Space.s) {
                        RatingStarsView(
                            rating: rating,
                            starSize: 16,
                            interactive: true,
                            eInkMode: eInk,
                            onChange: { rating = $0 }
                        )
                        Text(rating > 0 ? String(format: "%.1f", rating) : "点击评分")
                            .font(Theme.Typography.numeric(12, weight: .medium))
                            .foregroundStyle(.secondary)
                    }
                    .padding(.top, 2)

                    // Reading progress bar
                    HStack(spacing: Theme.Space.m) {
                        ProgressCapsule(progress: currentBook.readingPercentage, height: 5)
                            .frame(maxWidth: 200)
                        Text(UIFormatters.formatPercentage(currentBook.readingPercentage))
                            .font(Theme.Typography.numeric(12, weight: .semibold))
                            .foregroundStyle(.secondary)
                    }
                    .padding(.top, Theme.Space.xs)

                    // Primary actions: 开始阅读 + 更多 menu
                    HStack(spacing: Theme.Space.s) {
                        Button {
                            dismiss()
                            onOpenBook(currentBook, BookLocation.decode(from: currentBook.lastReadPosition))
                        } label: {
                            Label(readActionTitle, systemImage: "book.pages.fill")
                        }
                        .buttonStyle(.dsPrimary)
                        .help("在阅读器中打开本书")

                        Button {
                            chooseCustomCover()
                        } label: {
                            Label("更换封面", systemImage: "photo")
                        }
                        .buttonStyle(.dsSecondary)
                        .help("更换自定义书籍封面")

                        Menu {
                            moreActionsMenuContent
                        } label: {
                            Label("更多", systemImage: "ellipsis")
                                .labelStyle(.iconOnly)
                                .font(.system(size: 14, weight: .semibold))
                                .frame(width: 34, height: 34)
                                .background(
                                    RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                                        .fill(ambient.accentTintFill)
                                )
                                .overlay {
                                    if ambient.eInk {
                                        RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                                            .strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth)
                                    }
                                }
                                .foregroundStyle(ambient.accent)
                                .contentShape(RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous))
                        }
                        .menuStyle(.borderlessButton)
                        .menuIndicator(.hidden)
                        .fixedSize()
                        .help("更多文件操作")
                        .accessibilityLabel("更多操作")
                    }
                    .padding(.top, Theme.Space.s)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.horizontal, Theme.Space.xl)
            .padding(.top, Theme.Space.xxl)
            .padding(.bottom, Theme.Space.xl)
        }
        .clipped()
    }

    @ViewBuilder
    private var heroBackdrop: some View {
        if ambient.eInk {
            ambient.surface(.raised)
                .overlay(alignment: .bottom) {
                    Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)
                }
        } else {
            ZStack {
                if let backdropImage {
                    Image(nsImage: backdropImage)
                        .resizable()
                        .aspectRatio(contentMode: .fill)
                        .blur(radius: 44, opaque: true)
                        .saturation(1.18)
                        .opacity(ambient.isDark ? 0.36 : 0.30)
                } else {
                    let colors = GeneratedCoverView.colors(for: currentBook.title)
                    LinearGradient(
                        colors: colors.map { $0.opacity(ambient.isDark ? 0.34 : 0.24) },
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing
                    )
                }

                // Soft vertical fade seamlessly into the sheet canvas
                LinearGradient(
                    stops: [
                        .init(color: ambient.surface(.canvas).opacity(0.08), location: 0.0),
                        .init(color: ambient.surface(.canvas).opacity(0.65), location: 0.65),
                        .init(color: ambient.surface(.canvas), location: 1.0)
                    ],
                    startPoint: .top,
                    endPoint: .bottom
                )
            }
            .allowsHitTesting(false)
        }
    }

    @ViewBuilder
    private var syncStatusBadge: some View {
        switch syncStatus {
        case .both: StatusBadge("已同步", status: .success)
        case .remoteOnly: StatusBadge("仅云端", status: .warning)
        case .downloading: StatusBadge("下载中", status: .info)
        case .uploading: StatusBadge("上传中", status: .info)
        case .nonExistent: StatusBadge("文件缺失", status: .error)
        case .localOnly: EmptyView()
        }
    }

    @ViewBuilder
    private var moreActionsMenuContent: some View {
        Button {
            replaceBookFile()
        } label: {
            Label("替换书籍文件…", systemImage: "arrow.triangle.2.circlepath.doc.on.clipboard")
        }

        Button {
            Task { await releaseLocalSpace() }
        } label: {
            Label("释放本地空间", systemImage: "icloud.and.arrow.up")
        }

        Button {
            revealInFinder()
        } label: {
            Label("在访达中显示", systemImage: "finder")
        }

        let localURL = currentBook.resolvedFileURL(storage: appState.storage)
        if FileManager.default.fileExists(atPath: localURL.path) {
            ShareLink(item: localURL) {
                Label("分享文件", systemImage: "square.and.arrow.up")
            }
        }

        Divider()

        Button(role: .destructive) {
            showDeleteConfirm = true
        } label: {
            Label("删除书籍", systemImage: "trash")
        }
    }

    // MARK: - Metadata Grid Card

    private var metadataGridCard: some View {
        let totalSecs = appState.readingSecondsByBook[currentBook.id] ?? 0
        let noteCount = appState.noteCountsByBook[currentBook.id] ?? 0

        return SoftCard(radius: Theme.Radius.card, padding: Theme.Space.l) {
            VStack(alignment: .leading, spacing: Theme.Space.m) {
                SectionHeader("书籍概览", systemImage: "doc.text.magnifyingglass")

                LazyVGrid(
                    columns: [GridItem(.flexible(), spacing: Theme.Space.m), GridItem(.flexible(), spacing: Theme.Space.m), GridItem(.flexible(), spacing: Theme.Space.m)],
                    spacing: Theme.Space.m
                ) {
                    statCell(label: "格式", value: currentBook.format.displayName)
                    statCell(label: "文件大小", value: UIFormatters.formatByteCount(currentBook.fileSize))
                    statCell(label: "累计阅读", value: totalSecs > 0 ? UIFormatters.formatDuration(totalSecs) : "尚无记录")
                    statCell(label: "笔记数量", value: "\(noteCount) 条")
                    statCell(label: "导入时间", value: UIFormatters.formatDate(currentBook.createTime, includeTime: false))
                    statCell(label: "最近阅读", value: currentBook.lastReadTime.map { RelativeTime.string(from: $0) } ?? "未读")
                }

                if let md5 = currentBook.fileMd5, !md5.isEmpty {
                    Rectangle()
                        .fill(ambient.hairline)
                        .frame(height: ambient.hairlineWidth)

                    HStack(spacing: Theme.Space.s) {
                        Text("MD5")
                            .font(Theme.Typography.micro)
                            .foregroundStyle(.secondary)
                        Text(md5)
                            .font(.system(size: 11, design: .monospaced))
                            .foregroundStyle(.secondary)
                            .textSelection(.enabled)
                            .lineLimit(1)
                            .truncationMode(.middle)
                        Spacer()
                        Button {
                            NSPasteboard.general.clearContents()
                            NSPasteboard.general.setString(md5, forType: .string)
                            appState.showToast("已复制 MD5", kind: .info)
                        } label: {
                            Image(systemName: "doc.on.doc")
                        }
                        .buttonStyle(.dsQuietIcon)
                        .help("复制 MD5 校验值")
                        .accessibilityLabel("复制 MD5 校验值")
                    }
                }
            }
        }
    }

    private func statCell(label: String, value: String) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(label)
                .font(Theme.Typography.micro)
                .foregroundStyle(.secondary)
            Text(value)
                .font(Theme.Typography.calloutEmphasis)
                .monospacedDigit()
                .lineLimit(1)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, Theme.Space.m)
        .padding(.vertical, Theme.Space.s + 2)
        .background(
            RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                .fill(ambient.surface(.inset))
        )
    }

    // MARK: - Editable Metadata Card

    private var bookInfoEditorCard: some View {
        SoftCard(radius: Theme.Radius.card, padding: Theme.Space.l) {
            VStack(alignment: .leading, spacing: Theme.Space.m) {
                SectionHeader("书籍信息", systemImage: "pencil.line")

                HStack(spacing: Theme.Space.m) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("书名")
                            .font(Theme.Typography.micro)
                            .foregroundStyle(.secondary)
                        TextField("输入书名", text: $title)
                            .textFieldStyle(.plain)
                            .font(Theme.Typography.callout)
                            .padding(.horizontal, Theme.Space.m)
                            .padding(.vertical, Theme.Space.s)
                            .dsSurface(.inset, radius: Theme.Radius.chip)
                    }

                    VStack(alignment: .leading, spacing: 4) {
                        Text("作者")
                            .font(Theme.Typography.micro)
                            .foregroundStyle(.secondary)
                        TextField("输入作者", text: $author)
                            .textFieldStyle(.plain)
                            .font(Theme.Typography.callout)
                            .padding(.horizontal, Theme.Space.m)
                            .padding(.vertical, Theme.Space.s)
                            .dsSurface(.inset, radius: Theme.Radius.chip)
                    }
                }

                HStack(spacing: Theme.Space.m) {
                    Text("所属分组")
                        .font(Theme.Typography.callout)
                        .foregroundStyle(.secondary)
                    Spacer()
                    Picker("所属分组", selection: $groupId) {
                        Text("书架根目录").tag(Int64(0))
                        ForEach(activeGroups) { grp in
                            Text(grp.name).tag(grp.id)
                        }
                    }
                    .labelsHidden()
                    .frame(width: 200)
                }

                VStack(alignment: .leading, spacing: 4) {
                    Text("简介")
                        .font(Theme.Typography.micro)
                        .foregroundStyle(.secondary)
                    TextEditor(text: $descriptionText)
                        .font(Theme.Typography.callout)
                        .scrollContentBackground(.hidden)
                        .frame(minHeight: 76, maxHeight: 110)
                        .padding(Theme.Space.s)
                        .dsSurface(.inset, radius: Theme.Radius.control)
                }
            }
        }
    }

    // MARK: - Tags Card

    private var tagsCard: some View {
        SoftCard(radius: Theme.Radius.card, padding: Theme.Space.l) {
            VStack(alignment: .leading, spacing: Theme.Space.m) {
                SectionHeader("标签", subtitle: bookTags.isEmpty ? "尚未添加标签" : "已添加 \(bookTags.count) 个", systemImage: "tag")

                if !bookTags.isEmpty {
                    FlowLayout(spacing: 8, rowSpacing: 8) {
                        ForEach(bookTags) { tag in
                            TagChipView(
                                name: tag.name,
                                colorRGB: tag.colorRGB,
                                isSelected: true,
                                eInkMode: eInk,
                                onRemove: {
                                    Task { await removeTag(tag) }
                                }
                            )
                        }
                    }
                }

                let availableTags = appState.tags.filter { t in !bookTags.contains(where: { $0.id == t.id }) }
                if !availableTags.isEmpty {
                    VStack(alignment: .leading, spacing: Theme.Space.xs + 2) {
                        Text("快速添加已有标签")
                            .font(Theme.Typography.micro)
                            .foregroundStyle(.tertiary)

                        FlowLayout(spacing: 6, rowSpacing: 6) {
                            ForEach(availableTags) { tag in
                                TintedChip(
                                    tag.name,
                                    systemImage: "plus",
                                    tint: Color(laPlaceRGB: tag.colorRGB),
                                    isSelected: false,
                                    compact: true
                                ) {
                                    Task { await attachTag(tag) }
                                }
                            }
                        }
                    }
                }

                Rectangle()
                    .fill(ambient.hairline)
                    .frame(height: ambient.hairlineWidth)

                HStack(spacing: Theme.Space.s) {
                    TextField("新建标签名…", text: $newTagName)
                        .textFieldStyle(.plain)
                        .font(Theme.Typography.callout)
                        .padding(.horizontal, Theme.Space.m)
                        .padding(.vertical, 6)
                        .dsSurface(.inset, radius: Theme.Radius.chip)
                        .frame(maxWidth: 210)
                        .onSubmit { Task { await createAndAttachTag() } }

                    HStack(spacing: 6) {
                        ForEach(LaPlacePalette.tagRGBPresets.prefix(6), id: \.self) { rgb in
                            let selected = newTagColor.laPlaceRGBInt == rgb
                            Button {
                                newTagColor = Color(laPlaceRGB: rgb)
                            } label: {
                                Circle()
                                    .fill(Color(laPlaceRGB: rgb))
                                    .frame(width: 16, height: 16)
                                    .overlay {
                                        if selected {
                                            Circle()
                                                .strokeBorder(ambient.surface(.raised), lineWidth: 2)
                                                .padding(2)
                                        }
                                    }
                            }
                            .buttonStyle(.plain)
                            .help("选择标签颜色")
                            .accessibilityLabel("选择预设标签颜色")
                        }
                    }

                    ColorPicker("自定义标签颜色", selection: $newTagColor, supportsOpacity: false)
                        .labelsHidden()

                    Spacer()

                    Button("添加标签") {
                        Task { await createAndAttachTag() }
                    }
                    .buttonStyle(.dsSecondary(compact: true))
                    .disabled(newTagName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }
    }

    // MARK: - Daily Reading Breakdown Card

    private var dailyReadingCard: some View {
        SoftCard(radius: Theme.Radius.card, padding: Theme.Space.l) {
            VStack(alignment: .leading, spacing: Theme.Space.m) {
                SectionHeader("每日阅读明细", subtitle: dailyRecords.isEmpty ? nil : "共 \(dailyRecords.count) 天", systemImage: "chart.bar")

                if dailyRecords.isEmpty {
                    Text("暂无阅读记录")
                        .font(Theme.Typography.callout)
                        .foregroundStyle(.secondary)
                        .padding(.vertical, Theme.Space.s)
                } else {
                    Chart(Array(dailyRecords.prefix(14).reversed())) { rec in
                        BarMark(
                            x: .value("日期", String(rec.dateString.suffix(5))),
                            y: .value("分钟", Double(rec.seconds) / 60.0)
                        )
                        .foregroundStyle(eInk ? AnyShapeStyle(Color.primary) : AnyShapeStyle(ambient.accentGradient))
                        .cornerRadius(5)
                    }
                    .chartYAxis {
                        AxisMarks(position: .leading) {
                            AxisGridLine(stroke: StrokeStyle(lineWidth: 0.5, dash: [3, 3]))
                                .foregroundStyle(ambient.hairline)
                            AxisValueLabel()
                                .font(Theme.Typography.micro)
                        }
                    }
                    .chartXAxis {
                        AxisMarks {
                            AxisValueLabel()
                                .font(Theme.Typography.micro)
                        }
                    }
                    .frame(height: 120)

                    VStack(spacing: 4) {
                        ForEach(dailyRecords.prefix(7)) { rec in
                            HStack {
                                Text(rec.dateString)
                                    .font(Theme.Typography.caption)
                                    .monospacedDigit()
                                    .foregroundStyle(.secondary)
                                Spacer()
                                Text(UIFormatters.formatDuration(rec.seconds))
                                    .font(Theme.Typography.captionEmphasis)
                                    .monospacedDigit()
                            }
                            .padding(.vertical, 3)
                        }
                    }
                }
            }
        }
    }

    // MARK: - Footer

    private var sheetFooter: some View {
        HStack(spacing: Theme.Space.m) {
            Button("取消") { dismiss() }
                .buttonStyle(.dsSecondary)
                .keyboardShortcut(.cancelAction)

            if hasUnsavedChanges {
                StatusBadge("有未保存更改", status: .info)
            }

            Spacer()

            Button {
                Task { await saveChanges() }
            } label: {
                if isBusy {
                    ProgressView().controlSize(.small)
                } else {
                    Text(hasUnsavedChanges ? "保存更改" : "完成")
                }
            }
            .buttonStyle(.dsPrimary)
            .keyboardShortcut(.defaultAction)
            .disabled(isBusy)
        }
    }

    // MARK: - Actions

    private func saveChanges() async {
        guard hasUnsavedChanges else {
            dismiss()
            return
        }
        isBusy = true
        defer { isBusy = false }
        var updated = currentBook
        updated.title = title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? currentBook.title : title.trimmingCharacters(in: .whitespacesAndNewlines)
        updated.author = author.trimmingCharacters(in: .whitespacesAndNewlines)
        updated.description = descriptionText.trimmingCharacters(in: .whitespacesAndNewlines)
        updated.rating = rating
        updated.groupId = groupId
        updated.updateTime = Date()
        do {
            try await appState.bookRepo.update(updated)
            currentBook = updated
            await appState.refreshBooks()
            appState.showToast("已保存书籍信息", kind: .success)
            dismiss()
        } catch {
            appState.showToast(error.localizedDescription, kind: .error)
        }
    }

    private func chooseCustomCover() {
        let panel = NSOpenPanel()
        panel.allowedContentTypes = [.png, .jpeg, .webP, .heic]
        panel.allowsMultipleSelection = false
        panel.message = "选择自定义书籍封面图片"
        guard panel.runModal() == .OK, let srcURL = panel.url else { return }

        Task {
            do {
                try appState.storage.ensureDirectoriesExist()
                let ext = srcURL.pathExtension.isEmpty ? "png" : srcURL.pathExtension.lowercased()
                let fileName = "cover_\(currentBook.id)_\(Int(Date().timeIntervalSince1970)).\(ext)"
                let dstURL = appState.storage.coversDirectory.appendingPathComponent(fileName)
                let data = try Data(contentsOf: srcURL)
                try data.write(to: dstURL, options: .atomic)

                var updated = currentBook
                updated.coverPath = "cover/\(fileName)"
                try await appState.bookRepo.update(updated)
                currentBook = updated
                await appState.bumpCoverCache(for: dstURL)
                await appState.refreshBooks()
                appState.showToast("封面已更新", kind: .success)
            } catch {
                appState.showToast(error.localizedDescription, kind: .error)
            }
        }
    }

    private func replaceBookFile() {
        let panel = NSOpenPanel()
        panel.allowsMultipleSelection = false
        panel.canChooseDirectories = false
        panel.message = "选择用于替换的电子书文件"
        guard panel.runModal() == .OK, let url = panel.url else { return }

        Task {
            isBusy = true
            defer { isBusy = false }
            do {
                let updated = try await appState.bookImportService.replaceBookFile(for: currentBook, with: url)
                currentBook = updated
                await appState.refreshBooks()
                appState.showToast("已替换书籍文件并重新计算 MD5", kind: .success)
            } catch {
                appState.showToast(error.localizedDescription, kind: .error)
            }
        }
    }

    private func releaseLocalSpace() async {
        do {
            try await appState.syncCoordinator.releaseLocalBook(
                currentBook,
                config: appState.syncPrefs.webDAV.enabled ? appState.syncPrefs.webDAV : nil,
                verifyCloudCopy: appState.syncPrefs.webDAV.enabled
            )
            await appState.refreshSyncStatuses(checkRemote: appState.syncPrefs.webDAV.enabled)
            appState.showToast("已释放本地书籍文件空间", kind: .success)
        } catch {
            appState.showToast(error.localizedDescription, kind: .error)
        }
    }

    private func revealInFinder() {
        let url = currentBook.resolvedFileURL(storage: appState.storage)
        if FileManager.default.fileExists(atPath: url.path) {
            NSWorkspace.shared.activateFileViewerSelecting([url])
        } else {
            appState.showToast("本地文件不存在（可能仅在云端）", kind: .warning)
        }
    }

    private func deleteBook() async {
        do {
            try await appState.bookRepo.softDelete(id: currentBook.id)
            let fileURL = currentBook.resolvedFileURL(storage: appState.storage)
            try? FileManager.default.removeItem(at: fileURL)
            if let coverURL = currentBook.resolvedCoverURL(storage: appState.storage) {
                try? FileManager.default.removeItem(at: coverURL)
            }
            await appState.refreshAll()
            appState.showToast("已删除书籍", kind: .info)
            dismiss()
        } catch {
            appState.showToast(error.localizedDescription, kind: .error)
        }
    }

    private func attachTag(_ tag: BookTag) async {
        try? await appState.tagRepo.addTag(tagId: tag.id, toBookId: currentBook.id)
        bookTags = (try? await appState.tagRepo.fetchTags(forBookId: currentBook.id)) ?? []
        await appState.refreshTags()
    }

    private func removeTag(_ tag: BookTag) async {
        try? await appState.tagRepo.removeTag(tagId: tag.id, fromBookId: currentBook.id)
        bookTags = (try? await appState.tagRepo.fetchTags(forBookId: currentBook.id)) ?? []
        await appState.refreshTags()
    }

    private func createAndAttachTag() async {
        let trimmed = newTagName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        if let tag = try? await appState.tagRepo.upsertTag(name: trimmed, colorRGB: newTagColor.laPlaceRGBInt) {
            try? await appState.tagRepo.addTag(tagId: tag.id, toBookId: currentBook.id)
            newTagName = ""
            bookTags = (try? await appState.tagRepo.fetchTags(forBookId: currentBook.id)) ?? []
            await appState.refreshTags()
        }
    }
}
