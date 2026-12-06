import LaPlaceCore
import LaPlaceUI
import SwiftUI

/// Translucent glass folder tile with a mini cover mosaic (2×2 grid or fanned stack).
/// Supports dropping a dragged book directly onto the folder to move it inside.
public struct FolderCardView: View {
    public let group: BookGroup
    public let previewBooks: [Book]
    public let totalBookCount: Int
    public let subfolderCount: Int
    public let folderStyle: BookshelfFolderStyle
    public let storage: AppStoragePaths
    public let coverCacheBuster: Int
    public let eInkMode: Bool
    public let oledDark: Bool
    public let onOpen: () -> Void
    public let onRename: () -> Void
    public let onCreateSubfolder: () -> Void
    public let onDissolve: () -> Void
    public let onDropBookId: (Int64) -> Void

    @State private var isDropTargeted: Bool = false
    @State private var hovering: Bool = false
    @DSAmbient private var ambient

    public init(
        group: BookGroup,
        previewBooks: [Book],
        totalBookCount: Int,
        subfolderCount: Int,
        folderStyle: BookshelfFolderStyle,
        storage: AppStoragePaths,
        coverCacheBuster: Int,
        eInkMode: Bool,
        oledDark: Bool,
        onOpen: @escaping () -> Void,
        onRename: @escaping () -> Void,
        onCreateSubfolder: @escaping () -> Void,
        onDissolve: @escaping () -> Void,
        onDropBookId: @escaping (Int64) -> Void
    ) {
        self.group = group
        self.previewBooks = previewBooks
        self.totalBookCount = totalBookCount
        self.subfolderCount = subfolderCount
        self.folderStyle = folderStyle
        self.storage = storage
        self.coverCacheBuster = coverCacheBuster
        self.eInkMode = eInkMode
        self.oledDark = oledDark
        self.onOpen = onOpen
        self.onRename = onRename
        self.onCreateSubfolder = onCreateSubfolder
        self.onDissolve = onDissolve
        self.onDropBookId = onDropBookId
    }

    private var tileShape: RoundedRectangle {
        RoundedRectangle(cornerRadius: Theme.Radius.card, style: .continuous)
    }

    public var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.s + 2) {
            ZStack {
                if previewBooks.isEmpty {
                    VStack(spacing: Theme.Space.s) {
                        Image(systemName: "folder.fill")
                            .font(.system(size: 36, weight: .regular))
                            .symbolRenderingMode(.hierarchical)
                            .foregroundStyle(ambient.accent)
                        Text("空分组")
                            .font(Theme.Typography.micro)
                            .foregroundStyle(.secondary)
                    }
                } else if folderStyle == .grid2x2 {
                    grid2x2Preview
                } else {
                    stackedPreview
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .aspectRatio(2.0 / 3.0, contentMode: .fit)
            .background {
                if ambient.flatChrome {
                    tileShape.fill(ambient.surface(.raised))
                } else {
                    tileShape
                        .fill(isDropTargeted ? ambient.tintFill(ambient.accent, 0.22) : ambient.tintFill(ambient.accent, 0.05))
                }
            }
            .dsGlass(in: tileShape, tint: isDropTargeted ? ambient.accent : nil)
            .overlay(
                tileShape.strokeBorder(
                    isDropTargeted ? ambient.accent : ambient.hairline,
                    lineWidth: isDropTargeted ? 2.5 : ambient.hairlineWidth
                )
            )
            .scaleEffect(isDropTargeted && !ambient.still ? 1.04 : 1)
            .hoverLift(scale: 1.03, shadow: true)
            .contentShape(tileShape)
            .onTapGesture(perform: onOpen)
            .dropDestination(for: String.self) { items, _ in
                var handled = false
                for payload in items {
                    if payload.hasPrefix("book:"), let bookId = Int64(payload.dropFirst(5)) {
                        onDropBookId(bookId)
                        handled = true
                    }
                }
                return handled
            } isTargeted: { targeted in
                isDropTargeted = targeted
            }
            .dsAnimation(Theme.Motion.snappy, value: isDropTargeted)

            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 5) {
                    Image(systemName: "folder.fill")
                        .font(.system(size: 11, weight: .medium))
                        .symbolRenderingMode(.hierarchical)
                        .foregroundStyle(ambient.accent)
                    Text(group.name)
                        .font(Theme.Typography.serif(13, weight: .semibold))
                        .lineLimit(1)
                }
                Text(subtitleText)
                    .font(Theme.Typography.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
        }
        .contentShape(Rectangle())
        .onHover { hovering = $0 }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("分组：\(group.name)，\(subtitleText)")
        .accessibilityAddTraits(.isButton)
        .accessibilityAction(named: "打开分组", onOpen)
        .contextMenu {
            Button {
                onOpen()
            } label: {
                Label("打开分组", systemImage: "folder")
            }

            Button {
                onRename()
            } label: {
                Label("重命名", systemImage: "pencil")
            }

            Button {
                onCreateSubfolder()
            } label: {
                Label("在此新建子分组", systemImage: "folder.badge.plus")
            }

            Divider()

            Button(role: .destructive) {
                onDissolve()
            } label: {
                Label("解散分组（保留书籍）", systemImage: "folder.badge.minus")
            }
        }
    }

    private var subtitleText: String {
        if subfolderCount > 0 {
            return "\(totalBookCount) 本书 · \(subfolderCount) 个子分组"
        }
        return "\(totalBookCount) 本书"
    }

    private func miniCover(_ book: Book, radius: CGFloat, showTitle: Bool) -> some View {
        BookCoverView(
            title: book.title,
            author: book.author,
            coverURL: book.resolvedCoverURL(storage: storage),
            showTitleOnDefault: showTitle,
            showAuthorOnDefault: false,
            eInkMode: eInkMode,
            cornerRadius: radius,
            cacheBuster: coverCacheBuster
        )
    }

    private var grid2x2Preview: some View {
        let items = Array(previewBooks.prefix(4))
        return LazyVGrid(
            columns: [GridItem(.flexible(), spacing: 8), GridItem(.flexible(), spacing: 8)],
            spacing: 8
        ) {
            ForEach(0..<4, id: \.self) { idx in
                if idx < items.count {
                    miniCover(items[idx], radius: 4, showTitle: true)
                } else {
                    RoundedRectangle(cornerRadius: 4, style: .continuous)
                        .fill(Color.primary.opacity(0.06))
                        .aspectRatio(2.0 / 3.0, contentMode: .fit)
                }
            }
        }
        .padding(Theme.Space.m)
    }

    private var stackedPreview: some View {
        let items = Array(previewBooks.prefix(3))
        return GeometryReader { geo in
            let w = geo.size.width * 0.62
            ZStack {
                ForEach(Array(items.enumerated().reversed()), id: \.element.id) { idx, book in
                    let angle: Double = idx == 0 ? 0 : (idx == 1 ? -7 : 7)
                    let xOffset: CGFloat = idx == 0 ? 0 : (idx == 1 ? -geo.size.width * 0.11 : geo.size.width * 0.11)
                    let yOffset: CGFloat = CGFloat(idx) * 3
                    miniCover(book, radius: 5, showTitle: idx == 0)
                        .frame(width: w)
                        .rotationEffect(.degrees(angle))
                        .offset(x: xOffset, y: yOffset)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .padding(Theme.Space.s)
    }
}

/// List-mode folder row.
struct FolderListRow: View {
    let group: BookGroup
    let bookCount: Int
    let subfolderCount: Int
    let onOpen: () -> Void
    let onRename: () -> Void
    let onCreateSubfolder: () -> Void
    let onDissolve: () -> Void
    let onDropBookId: (Int64) -> Void

    @State private var hovering = false
    @State private var isDropTargeted = false
    @DSAmbient private var ambient

    var body: some View {
        HStack(spacing: Theme.Space.m) {
            IconTile("folder.fill", tint: ambient.accent, size: 40)

            VStack(alignment: .leading, spacing: 2) {
                Text(group.name)
                    .font(Theme.Typography.serif(14, weight: .semibold))
                    .lineLimit(1)
                Text(subfolderCount > 0 ? "\(bookCount) 本书 · \(subfolderCount) 个子分组" : "\(bookCount) 本书")
                    .font(Theme.Typography.caption)
                    .foregroundStyle(.secondary)
            }
            Spacer()
            Image(systemName: "chevron.right")
                .font(.system(size: 12, weight: .semibold))
                .foregroundStyle(.tertiary)
        }
        .padding(.horizontal, Theme.Space.m)
        .padding(.vertical, Theme.Space.s)
        .background(
            RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                .fill(isDropTargeted ? ambient.tintFill(ambient.accent, 0.2) : (hovering ? Theme.Surface.hover : Color.clear))
        )
        .overlay(
            RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                .strokeBorder(isDropTargeted ? ambient.accent : Color.clear, lineWidth: 2)
        )
        .contentShape(RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous))
        .onHover { hovering = $0 }
        .dsAnimation(Theme.Motion.hover, value: hovering)
        .onTapGesture(perform: onOpen)
        .dropDestination(for: String.self) { items, _ in
            var handled = false
            for payload in items where payload.hasPrefix("book:") {
                if let bookId = Int64(payload.dropFirst(5)) {
                    onDropBookId(bookId)
                    handled = true
                }
            }
            return handled
        } isTargeted: { isDropTargeted = $0 }
        .contextMenu {
            Button { onOpen() } label: { Label("打开分组", systemImage: "folder") }
            Button { onRename() } label: { Label("重命名", systemImage: "pencil") }
            Button { onCreateSubfolder() } label: { Label("在此新建子分组", systemImage: "folder.badge.plus") }
            Divider()
            Button(role: .destructive) { onDissolve() } label: { Label("解散分组（保留书籍）", systemImage: "folder.badge.minus") }
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("分组：\(group.name)，\(bookCount) 本书")
        .accessibilityAddTraits(.isButton)
    }
}
