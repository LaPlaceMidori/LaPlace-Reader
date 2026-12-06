import AppKit
import LaPlaceCore
import LaPlaceEngine
import LaPlaceUI
import SwiftUI

// MARK: - Shared cover helper

/// Everything a shelf cover needs from app state, bundled to keep call sites short.
struct ShelfCoverStyle {
    var storage: AppStoragePaths
    var cacheBuster: Int
    var eInk: Bool
    var showTitle: Bool
    var showAuthor: Bool
}

struct ShelfCover: View {
    let book: Book
    let style: ShelfCoverStyle
    var radius: CGFloat = Theme.Radius.cover
    var showsFormatBadge: Bool = true

    var body: some View {
        BookCoverView(
            title: book.title,
            author: book.author,
            coverURL: book.resolvedCoverURL(storage: style.storage),
            formatBadge: showsFormatBadge ? book.format.displayName : nil,
            showTitleOnDefault: style.showTitle,
            showAuthorOnDefault: style.showAuthor,
            eInkMode: style.eInk,
            cornerRadius: radius,
            cacheBuster: style.cacheBuster
        )
    }
}

/// "第 3 章" / "第 12 页" label derived from a stored reading location.
func shelfLocationLabel(for book: Book) -> String? {
    guard let loc = BookLocation.decode(from: book.lastReadPosition) else { return nil }
    if book.format == .pdf || book.format == .cbz, let page = loc.pageIndex {
        return "第 \(page + 1) 页"
    }
    if book.format == .pdf || book.format == .cbz { return nil }
    return "第 \(loc.chapterIndex + 1) 章"
}

private func shelfAccessibilitySummary(_ book: Book) -> String {
    var parts = [book.title]
    if !book.author.isEmpty { parts.append(book.author) }
    parts.append("阅读进度 \(UIFormatters.formatPercentage(book.readingPercentage))")
    return parts.joined(separator: "，")
}

// MARK: - Hover ⋯ menu button (floating glass dot)

struct ShelfMoreMenuButton<MenuContent: View>: View {
    @ViewBuilder var content: () -> MenuContent

    var body: some View {
        Menu {
            content()
        } label: {
            Image(systemName: "ellipsis")
                .font(.system(size: 12, weight: .bold))
                .foregroundStyle(.primary)
                .frame(width: 28, height: 28)
                .dsGlass(in: Circle(), interactive: true)
                .contentShape(Circle())
        }
        .menuStyle(.borderlessButton)
        .menuIndicator(.hidden)
        .fixedSize()
        .help("更多操作")
        .accessibilityLabel("更多操作")
    }
}

// MARK: - Selection check

struct ShelfSelectionMark: View {
    let isSelected: Bool
    @DSAmbient private var ambient

    var body: some View {
        ZStack {
            Circle()
                .fill(
                    isSelected
                        ? AnyShapeStyle(ambient.accent)
                        : AnyShapeStyle(Color(nsColor: .shadowColor).opacity(0.32))
                )
                .frame(width: 24, height: 24)
            Circle()
                .strokeBorder(
                    Color(nsColor: .alternateSelectedControlTextColor).opacity(isSelected ? 0 : 0.92),
                    lineWidth: 1.5
                )
                .frame(width: 24, height: 24)
            if isSelected {
                Image(systemName: "checkmark")
                    .font(.system(size: 12, weight: .bold))
                    .foregroundStyle(ambient.eInk ? ambient.surface(.canvas) : Color(nsColor: .alternateSelectedControlTextColor))
            }
        }
        .dsShadow(Theme.Shadow.hairline)
        .accessibilityHidden(true)
    }
}

// MARK: - Sliding-capsule status filter control (no vertical divider lines)

struct ShelfStatusSegmentedControl: View {
    @Binding var selection: ReadingStatusFilter
    @Namespace private var pillNamespace
    @DSAmbient private var ambient

    var body: some View {
        HStack(spacing: 2) {
            ForEach(ReadingStatusFilter.allCases, id: \.self) { status in
                let active = selection == status
                Button {
                    withAnimation(ambient.animation(Theme.Motion.snappy)) {
                        selection = status
                    }
                } label: {
                    Text(status.displayName)
                        .font(active ? Theme.Typography.captionEmphasis : Theme.Typography.caption)
                        .foregroundStyle(active ? .primary : .secondary)
                        .padding(.horizontal, Theme.Space.m)
                        .frame(minHeight: 28)
                        .background {
                            if active {
                                Capsule(style: .continuous)
                                    .fill(ambient.surface(.raised))
                                    .overlay(
                                        Capsule(style: .continuous)
                                            .strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth)
                                    )
                                    .dsShadow(Theme.Shadow.hairline)
                                    .matchedGeometryEffect(id: "shelfStatusPill", in: pillNamespace)
                            }
                        }
                        .contentShape(Capsule(style: .continuous))
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(active ? .isSelected : [])
                .accessibilityLabel("筛选：\(status.displayName)")
            }
        }
        .padding(3)
        .background(
            Capsule(style: .continuous)
                .fill(ambient.surface(.inset))
        )
        .overlay(
            Capsule(style: .continuous)
                .strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth)
        )
    }
}

// MARK: - Grid / List view mode sliding capsule

struct ShelfViewModeControl: View {
    @Binding var selection: BookshelfViewMode
    @Namespace private var pillNamespace
    @DSAmbient private var ambient

    var body: some View {
        HStack(spacing: 2) {
            modeButton(.grid, title: "网格视图", systemImage: "square.grid.2x2")
            modeButton(.list, title: "列表视图", systemImage: "list.bullet")
        }
        .padding(3)
        .background(
            Capsule(style: .continuous)
                .fill(ambient.surface(.inset))
        )
        .overlay(
            Capsule(style: .continuous)
                .strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth)
        )
    }

    private func modeButton(_ mode: BookshelfViewMode, title: String, systemImage: String) -> some View {
        let active = selection == mode
        return Button {
            withAnimation(ambient.animation(Theme.Motion.snappy)) {
                selection = mode
            }
        } label: {
            Image(systemName: systemImage)
                .font(.system(size: 12.5, weight: .medium))
                .foregroundStyle(active ? ambient.accent : .secondary)
                .frame(width: 30, height: 26)
                .background {
                    if active {
                        Capsule(style: .continuous)
                            .fill(ambient.surface(.raised))
                            .overlay(
                                Capsule(style: .continuous)
                                    .strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth)
                            )
                            .dsShadow(Theme.Shadow.hairline)
                            .matchedGeometryEffect(id: "shelfViewModePill", in: pillNamespace)
                    }
                }
                .contentShape(Capsule(style: .continuous))
        }
        .buttonStyle(.plain)
        .help(title)
        .accessibilityLabel(title)
        .accessibilityAddTraits(active ? .isSelected : [])
    }
}

// MARK: - Grid card

struct ShelfBookCard<MenuContent: View>: View {
    let book: Book
    let style: ShelfCoverStyle
    let isMultiSelect: Bool
    let isSelected: Bool
    let syncStatus: BookSyncStatus
    let onTap: () -> Void
    @ViewBuilder var menu: () -> MenuContent

    @State private var hovering = false
    @DSAmbient private var ambient

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.s + 2) {
            ZStack(alignment: .topLeading) {
                ShelfCover(book: book, style: style)
                    .overlay {
                        if isSelected {
                            RoundedRectangle(cornerRadius: Theme.Radius.cover, style: .continuous)
                                .strokeBorder(ambient.accent, lineWidth: 3)
                        }
                    }

                if isMultiSelect {
                    ShelfSelectionMark(isSelected: isSelected)
                        .padding(8)
                } else {
                    BookSyncBadgeView(status: syncStatus, eInkMode: style.eInk)
                        .padding(8)
                }
            }
            .overlay(alignment: .topTrailing) {
                if hovering && !isMultiSelect {
                    ShelfMoreMenuButton(content: menu)
                        .padding(6)
                        .transition(.opacity.combined(with: .scale(scale: 0.9)))
                }
            }
            .hoverLift()
            .scaleEffect(isSelected && !ambient.still ? 0.97 : 1)
            .dsAnimation(Theme.Motion.snappy, value: isSelected)

            VStack(alignment: .leading, spacing: 3) {
                Text(book.title)
                    .font(Theme.Typography.serif(13, weight: .semibold))
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
                    .foregroundStyle(.primary)

                if !book.author.isEmpty {
                    Text(book.author)
                        .font(Theme.Typography.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }

                progressLine
                    .padding(.top, 2)
            }
        }
        .contentShape(Rectangle())
        .onHover { hovering = $0 }
        .dsAnimation(Theme.Motion.hover, value: hovering)
        .onTapGesture(perform: onTap)
        .draggable("book:\(book.id)")
        .accessibilityElement(children: .combine)
        .accessibilityLabel(shelfAccessibilitySummary(book))
        .accessibilityAddTraits(.isButton)
        .accessibilityAction(named: "打开阅读", onTap)
    }

    @ViewBuilder
    private var progressLine: some View {
        if book.isFinished {
            Label("已读完", systemImage: "checkmark.circle.fill")
                .font(Theme.Typography.micro)
                .foregroundStyle(ambient.tint(Theme.success))
                .symbolRenderingMode(.hierarchical)
        } else if book.isUnread {
            HStack(spacing: 6) {
                Text("未开始")
                    .font(Theme.Typography.micro)
                    .foregroundStyle(.tertiary)
                if book.rating > 0 {
                    RatingStarsView(rating: book.rating, starSize: 10, interactive: false, eInkMode: style.eInk)
                }
            }
        } else {
            HStack(spacing: 8) {
                ProgressCapsule(progress: book.readingPercentage, height: 4)
                Text(UIFormatters.formatPercentage(book.readingPercentage))
                    .font(Theme.Typography.numeric(11, weight: .medium))
                    .foregroundStyle(.secondary)
                    .fixedSize()
            }
        }
    }
}

// MARK: - Continue-reading hero card

struct ContinueReadingCard<MenuContent: View>: View {
    let book: Book
    let style: ShelfCoverStyle
    let onOpen: () -> Void
    @ViewBuilder var menu: () -> MenuContent

    @State private var hovering = false
    @DSAmbient private var ambient

    var body: some View {
        SoftCard(radius: Theme.Radius.hero, padding: Theme.Space.m + 2, shadow: Theme.Shadow.card, tint: nil) {
            HStack(alignment: .top, spacing: Theme.Space.m + 2) {
                ShelfCover(book: book, style: style, radius: Theme.Radius.cover, showsFormatBadge: false)
                    .frame(width: 86)

                VStack(alignment: .leading, spacing: 3) {
                    HStack(alignment: .center, spacing: Theme.Space.s) {
                        Text(lastReadText)
                            .font(Theme.Typography.micro)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                        Spacer(minLength: 0)
                        if hovering {
                            ShelfMoreMenuButton(content: menu)
                                .transition(.opacity.combined(with: .scale(scale: 0.9)))
                        }
                    }
                    .frame(minHeight: 22)

                    Text(book.title)
                        .font(Theme.Typography.serif(16, weight: .semibold))
                        .lineLimit(2)
                        .multilineTextAlignment(.leading)
                        .fixedSize(horizontal: false, vertical: true)

                    if !book.author.isEmpty {
                        Text(book.author)
                            .font(Theme.Typography.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }

                    Spacer(minLength: 2)

                    HStack(alignment: .center, spacing: Theme.Space.m) {
                        ProgressRing(progress: book.readingPercentage, size: 36, showsLabel: true)
                        if let loc = shelfLocationLabel(for: book) {
                            Text(loc)
                                .font(Theme.Typography.caption)
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                        Spacer(minLength: 0)
                        Button(action: onOpen) {
                            Label("继续", systemImage: "play.fill")
                        }
                        .buttonStyle(.dsPrimary(compact: true))
                        .help("继续阅读《\(book.title)》")
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .frame(height: 130)
        }
        .frame(width: 364)
        .hoverLift(scale: 1.015)
        .onHover { hovering = $0 }
        .dsAnimation(Theme.Motion.hover, value: hovering)
        .contentShape(RoundedRectangle(cornerRadius: Theme.Radius.hero, style: .continuous))
        .onTapGesture(perform: onOpen)
        .contextMenu { menu() }
        .draggable("book:\(book.id)")
        .accessibilityElement(children: .combine)
        .accessibilityLabel("继续阅读：" + shelfAccessibilitySummary(book))
        .accessibilityAddTraits(.isButton)
        .accessibilityAction(named: "继续阅读", onOpen)
    }

    private var lastReadText: String {
        if let d = book.lastReadTime { return "上次阅读 · \(RelativeTime.string(from: d))" }
        return "继续阅读"
    }
}

// MARK: - List row

struct ShelfListRow<MenuContent: View>: View {
    let book: Book
    let style: ShelfCoverStyle
    let tags: [BookTag]
    let readingSeconds: Int
    let isMultiSelect: Bool
    let isSelected: Bool
    let syncStatus: BookSyncStatus
    let wide: Bool
    let onTap: () -> Void
    let onDetail: () -> Void
    @ViewBuilder var menu: () -> MenuContent

    @State private var hovering = false
    @DSAmbient private var ambient

    static var tagsWidth: CGFloat { 200 }
    static var progressWidth: CGFloat { 128 }
    static var dateWidth: CGFloat { 84 }

    var body: some View {
        HStack(spacing: Theme.Space.m) {
            if isMultiSelect {
                Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                    .font(.system(size: 18, weight: .medium))
                    .foregroundStyle(isSelected ? AnyShapeStyle(ambient.accent) : AnyShapeStyle(.tertiary))
                    .frame(width: 22)
                    .accessibilityHidden(true)
            }

            ShelfCover(book: book, style: style, radius: 5, showsFormatBadge: false)
                .frame(width: 40)

            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    Text(book.title)
                        .font(Theme.Typography.serif(14, weight: .semibold))
                        .lineLimit(1)
                    TintedChip(book.format.displayName, compact: true)
                        .fixedSize()
                }
                HStack(spacing: 8) {
                    if !book.author.isEmpty {
                        Text(book.author)
                            .font(Theme.Typography.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                    if book.rating > 0 {
                        RatingStarsView(rating: book.rating, starSize: 10, eInkMode: style.eInk)
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            if wide {
                HStack(spacing: 4) {
                    ForEach(tags.prefix(3)) { tag in
                        TagChipView(name: tag.name, colorRGB: tag.colorRGB, eInkMode: style.eInk, compact: true)
                    }
                    if tags.count > 3 {
                        Text("+\(tags.count - 3)")
                            .font(Theme.Typography.micro)
                            .foregroundStyle(.secondary)
                    }
                }
                .frame(width: Self.tagsWidth, alignment: .leading)
                .clipped()
            }

            HStack(spacing: 8) {
                ProgressCapsule(progress: book.readingPercentage, height: 4)
                Text(UIFormatters.formatPercentage(book.readingPercentage))
                    .font(Theme.Typography.numeric(12, weight: .medium))
                    .foregroundStyle(.secondary)
                    .frame(width: 40, alignment: .trailing)
            }
            .frame(width: Self.progressWidth)

            if wide {
                Text(book.lastReadTime.map { RelativeTime.string(from: $0) } ?? "—")
                    .font(Theme.Typography.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .frame(width: Self.dateWidth, alignment: .trailing)
                    .help(readingSeconds > 0 ? "累计阅读 \(UIFormatters.formatDuration(readingSeconds))" : "尚无阅读时长")
            }

            BookSyncBadgeView(status: syncStatus, eInkMode: style.eInk)
                .frame(width: 28)

            Button(action: onDetail) {
                Image(systemName: "info.circle")
            }
            .buttonStyle(.dsQuietIcon)
            .opacity(hovering || isMultiSelect ? 1 : 0.0001)
            .help("书籍详情")
            .accessibilityLabel("书籍详情")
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
        .onHover { hovering = $0 }
        .dsAnimation(Theme.Motion.hover, value: hovering)
        .onTapGesture(perform: onTap)
        .draggable("book:\(book.id)")
        .contextMenu { menu() }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(shelfAccessibilitySummary(book))
        .accessibilityAddTraits(.isButton)
    }
}

/// Column captions above the list rows.
struct ShelfListHeader: View {
    let wide: Bool
    let isMultiSelect: Bool

    var body: some View {
        HStack(spacing: Theme.Space.m) {
            if isMultiSelect { Color.clear.frame(width: 22, height: 1) }
            Color.clear.frame(width: 40, height: 1)
            Text("书名").frame(maxWidth: .infinity, alignment: .leading)
            if wide {
                Text("标签").frame(width: ShelfListRow<EmptyView>.tagsWidth, alignment: .leading)
            }
            Text("进度").frame(width: ShelfListRow<EmptyView>.progressWidth, alignment: .leading)
            if wide {
                Text("最近阅读").frame(width: ShelfListRow<EmptyView>.dateWidth, alignment: .trailing)
            }
            Color.clear.frame(width: 28 + Theme.Space.m + 28, height: 1)
        }
        .font(Theme.Typography.micro)
        .foregroundStyle(.tertiary)
        .padding(.horizontal, Theme.Space.m)
    }
}

// MARK: - Empty states

/// Illustrated empty library that doubles as a drag-and-drop target.
struct ShelfEmptyLibraryView: View {
    let isDropTargeted: Bool
    let onImport: () -> Void
    var title: String = "暂无书籍"
    var message: String = "拖入或导入电子书"

    @DSAmbient private var ambient

    private let sampleTitles = ["故事集", "诗与远方", "旅行札记"]

    var body: some View {
        VStack(spacing: Theme.Space.xl) {
            ZStack {
                ForEach(Array(sampleTitles.enumerated()), id: \.offset) { idx, name in
                    let angle: Double = idx == 0 ? -9 : (idx == 1 ? 0 : 9)
                    let dx: CGFloat = idx == 0 ? -58 : (idx == 1 ? 0 : 58)
                    let dy: CGFloat = idx == 1 ? -8 : 6
                    GeneratedCoverView(title: name, author: "", formatBadge: nil, showTitle: true, showAuthor: false, cornerRadius: Theme.Radius.cover)
                        .frame(width: 92, height: 138)
                        .clipShape(RoundedRectangle(cornerRadius: Theme.Radius.cover, style: .continuous))
                        .dsShadow(Theme.Shadow.raised)
                        .rotationEffect(.degrees(angle))
                        .offset(x: dx, y: dy)
                        .opacity(ambient.eInk ? 0.55 : 0.9)
                        .zIndex(idx == 1 ? 1 : 0)
                }
            }
            .frame(height: 170)
            .scaleEffect(isDropTargeted && !ambient.still ? 1.06 : 1)
            .dsAnimation(Theme.Motion.snappy, value: isDropTargeted)
            .accessibilityHidden(true)

            VStack(spacing: Theme.Space.s) {
                Text(isDropTargeted ? "松开以导入" : title)
                    .dsTitle2()
                Text(message)
                    .font(Theme.Typography.body)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: 380)
            }

            Button(action: onImport) {
                Label("导入书籍", systemImage: "plus")
            }
            .buttonStyle(.dsPrimary)
            .keyboardShortcut("o", modifiers: [.command])
            .help("导入书籍 (⌘O)")

            VStack(spacing: Theme.Space.s) {
                Text("支持的格式")
                    .font(Theme.Typography.micro)
                    .foregroundStyle(.tertiary)
                HStack(spacing: Theme.Space.xs + 2) {
                    ForEach(["EPUB", "PDF", "TXT", "FB2", "MOBI", "AZW3", "CBZ"], id: \.self) { fmt in
                        TintedChip(fmt, compact: true)
                    }
                }
            }
        }
        .padding(Theme.Space.xxl)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background {
            RoundedRectangle(cornerRadius: Theme.Radius.hero, style: .continuous)
                .fill(isDropTargeted ? ambient.accentTintFill : ambient.surface(.raised).opacity(ambient.eInk ? 0 : 0.5))
        }
        .overlay {
            RoundedRectangle(cornerRadius: Theme.Radius.hero, style: .continuous)
                .strokeBorder(
                    isDropTargeted ? ambient.accent : ambient.hairline,
                    style: StrokeStyle(lineWidth: isDropTargeted ? 2.5 : 1, lineCap: .round, dash: [8, 7])
                )
        }
        .padding(Theme.Space.xl)
        .dsAnimation(Theme.Motion.snappy, value: isDropTargeted)
    }
}

// MARK: - Batch bar button style

struct BatchBarButtonStyle: ButtonStyle {
    var destructive = false
    @DSAmbient private var ambient

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(Theme.Typography.captionEmphasis)
            .foregroundStyle(destructive ? AnyShapeStyle(ambient.tint(Theme.danger)) : AnyShapeStyle(.primary))
            .padding(.horizontal, 10)
            .frame(minHeight: 30)
            .background(
                Capsule(style: .continuous)
                    .fill(configuration.isPressed ? Theme.Surface.pressed : Color.clear)
            )
            .contentShape(Capsule(style: .continuous))
    }
}
