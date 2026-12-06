import AppKit
import LaPlaceUI
import SwiftUI
import UniformTypeIdentifiers

// MARK: - Display Model & Resilient Parser

public struct MindmapDisplayNode: Identifiable, Hashable, Sendable {
    public let id: String
    public let label: String
    public let children: [MindmapDisplayNode]

    public init(id: String = UUID().uuidString, label: String, children: [MindmapDisplayNode] = []) {
        self.id = id
        self.label = label
        self.children = children
    }

    public var totalNodeCount: Int {
        1 + children.reduce(0) { $0 + $1.totalNodeCount }
    }

    /// Parses JSON produced by `mindmap_draw` tool output or raw indented outlines.
    public static func parse(fromJSON jsonString: String, fallbackTitle: String = "思维导图") -> MindmapDisplayNode? {
        guard let data = jsonString.data(using: .utf8),
              let raw = try? JSONSerialization.jsonObject(with: data)
        else {
            return parseIndentedOutline(jsonString, fallbackTitle: fallbackTitle)
        }

        if let dict = raw as? [String: Any] {
            // Check nested envelope: {"root": {...}}, {"mindmap": {...}}, {"data": {...}}, {"tree": {...}}
            for key in ["root", "mindmap", "tree", "data", "result"] {
                if let nested = dict[key] as? [String: Any],
                   let parsed = parseNodeDict(nested, fallbackTitle: dict["title"] as? String ?? fallbackTitle)
                {
                    return parsed
                }
            }
            // Check outline string field
            for key in ["hierarchicalList", "hierarchical_list", "outline", "markdown"] {
                if let outline = dict[key] as? String, !outline.isEmpty,
                   let parsed = parseIndentedOutline(outline, fallbackTitle: dict["title"] as? String ?? fallbackTitle)
                {
                    return parsed
                }
            }
            // Direct node object
            if let parsed = parseNodeDict(dict, fallbackTitle: fallbackTitle) {
                return parsed
            }
        } else if let array = raw as? [[String: Any]] {
            let children = array.enumerated().compactMap { idx, item in
                parseNodeDict(item, fallbackTitle: "条目 \(idx + 1)")
            }
            if !children.isEmpty {
                return MindmapDisplayNode(id: "root", label: fallbackTitle, children: children)
            }
        }

        return nil
    }

    private static func parseNodeDict(_ dict: [String: Any], fallbackTitle: String) -> MindmapDisplayNode? {
        let label = (dict["label"] as? String)
            ?? (dict["title"] as? String)
            ?? (dict["name"] as? String)
            ?? (dict["text"] as? String)
            ?? fallbackTitle
        let id = (dict["id"] as? String) ?? UUID().uuidString

        let rawChildren = (dict["children"] as? [[String: Any]])
            ?? (dict["nodes"] as? [[String: Any]])
            ?? (dict["branches"] as? [[String: Any]])
            ?? []

        let parsedChildren = rawChildren.enumerated().compactMap { idx, child in
            parseNodeDict(child, fallbackTitle: "节点 \(idx + 1)")
        }

        if dict["label"] == nil && dict["title"] == nil && dict["name"] == nil && dict["text"] == nil && parsedChildren.isEmpty {
            return nil
        }

        return MindmapDisplayNode(id: id, label: label, children: parsedChildren)
    }

    private static func parseIndentedOutline(_ outline: String, fallbackTitle: String) -> MindmapDisplayNode? {
        let lines = outline.components(separatedBy: .newlines).filter {
            !$0.trimmingCharacters(in: .whitespaces).isEmpty
        }
        guard !lines.isEmpty else { return nil }

        struct BuilderNode {
            var id: String
            var label: String
            var indent: Int
            var children: [BuilderNode] = []

            func freeze() -> MindmapDisplayNode {
                MindmapDisplayNode(id: id, label: label, children: children.map { $0.freeze() })
            }
        }

        var stack: [BuilderNode] = []
        var roots: [BuilderNode] = []

        for (index, rawLine) in lines.enumerated() {
            let leadingSpaces = rawLine.prefix { $0 == " " || $0 == "\t" }
            let indent = leadingSpaces.reduce(0) { $0 + ($1 == "\t" ? 2 : 1) }
            var text = rawLine.trimmingCharacters(in: .whitespaces)
            for prefix in ["- ", "* ", "+ ", "• "] {
                if text.hasPrefix(prefix) {
                    text = String(text.dropFirst(prefix.count))
                    break
                }
            }
            text = text.trimmingCharacters(in: .whitespaces)
            if text.isEmpty { continue }

            let node = BuilderNode(id: "line-\(index)", label: text, indent: indent)
            while let last = stack.last, last.indent >= indent {
                let completed = stack.removeLast()
                if stack.isEmpty {
                    roots.append(completed)
                } else {
                    stack[stack.count - 1].children.append(completed)
                }
            }
            stack.append(node)
        }

        while let completed = stack.popLast() {
            if stack.isEmpty {
                roots.append(completed)
            } else {
                stack[stack.count - 1].children.append(completed)
            }
        }

        if roots.count == 1 {
            return roots[0].freeze()
        } else if !roots.isEmpty {
            return MindmapDisplayNode(id: "root", label: fallbackTitle, children: roots.map { $0.freeze() })
        }
        return nil
    }
}


// MARK: - Layout Engine

private struct PositionedMindmapNode: Identifiable {
    let id: String
    let label: String
    let depth: Int
    /// Index of the top-level branch this node belongs to (-1 for the root).
    let branch: Int
    let rect: CGRect
    var parentPoint: CGPoint?
}

private struct MindmapLayout {
    let nodes: [PositionedMindmapNode]
    let bounds: CGRect

    static let horizontalGap: CGFloat = 56
    static let verticalGap: CGFloat = 14
    static let nodeHeight: CGFloat = 36
    static let padding: CGFloat = 32

    static func font(for depth: Int) -> NSFont {
        let size: CGFloat = depth == 0 ? 14 : (depth == 1 ? 13 : 12)
        return NSFont.systemFont(ofSize: size, weight: depth == 0 ? .semibold : (depth == 1 ? .medium : .regular))
    }

    static func compute(root: MindmapDisplayNode) -> MindmapLayout {
        var positioned: [PositionedMindmapNode] = []
        var cursorY: CGFloat = padding

        func measureWidth(for label: String, depth: Int) -> CGFloat {
            let measured = (label as NSString).size(withAttributes: [.font: font(for: depth)]).width
            return min(max(measured + 28, 80), 280)
        }

        @discardableResult
        func layout(_ node: MindmapDisplayNode, depth: Int, branch: Int, x: CGFloat, parentAnchor: CGPoint?) -> CGPoint {
            let width = measureWidth(for: node.label, depth: depth)
            let childX = x + width + horizontalGap

            if node.children.isEmpty {
                let y = cursorY
                cursorY += nodeHeight + verticalGap
                let rect = CGRect(x: x, y: y, width: width, height: nodeHeight)
                positioned.append(
                    PositionedMindmapNode(
                        id: node.id,
                        label: node.label,
                        depth: depth,
                        branch: branch,
                        rect: rect,
                        parentPoint: parentAnchor
                    )
                )
                return CGPoint(x: rect.midX, y: rect.midY)
            }

            let startIndex = positioned.count
            var childCentersY: [CGFloat] = []
            // Temporarily pass nil parentAnchor; we patch parent points once we know this node's Y center
            for (index, child) in node.children.enumerated() {
                let childBranch = depth == 0 ? index : branch
                let center = layout(child, depth: depth + 1, branch: childBranch, x: childX, parentAnchor: nil)
                childCentersY.append(center.y)
            }

            let centerY = ((childCentersY.first ?? cursorY) + (childCentersY.last ?? cursorY)) / 2.0
            let rect = CGRect(x: x, y: centerY - nodeHeight / 2.0, width: width, height: nodeHeight)
            let myRightAnchor = CGPoint(x: rect.maxX, y: rect.midY)

            // Attach direct children to myRightAnchor
            let directChildIds = Set(node.children.map(\.id))
            for idx in startIndex..<positioned.count where directChildIds.contains(positioned[idx].id) {
                positioned[idx].parentPoint = myRightAnchor
            }

            positioned.insert(
                PositionedMindmapNode(
                    id: node.id,
                    label: node.label,
                    depth: depth,
                    branch: branch,
                    rect: rect,
                    parentPoint: parentAnchor
                ),
                at: startIndex
            )
            return CGPoint(x: rect.midX, y: rect.midY)
        }

        _ = layout(root, depth: 0, branch: -1, x: padding, parentAnchor: nil)

        let maxX = positioned.map(\.rect.maxX).max() ?? 300
        let maxY = positioned.map(\.rect.maxY).max() ?? 200
        return MindmapLayout(
            nodes: positioned,
            bounds: CGRect(x: 0, y: 0, width: maxX + padding, height: maxY + padding)
        )
    }
}

// MARK: - Hover-Scoped Mouse Wheel Zoom Modifier

private struct ScrollWheelZoomModifier: ViewModifier {
    let isEnabled: Bool
    let onScrollZoom: (CGFloat) -> Void

    @State private var isHovering: Bool = false
    @State private var monitor: Any?

    func body(content: Content) -> some View {
        content
            .onHover { hovering in
                isHovering = hovering
            }
            .onAppear {
                monitor = NSEvent.addLocalMonitorForEvents(matching: .scrollWheel) { event in
                    guard isEnabled && isHovering else { return event }
                    if event.modifierFlags.contains(.command) || event.modifierFlags.contains(.option) {
                        let delta = event.scrollingDeltaY
                        if abs(delta) > 0.1 {
                            let factor: CGFloat = delta > 0 ? 1.07 : 0.93
                            DispatchQueue.main.async {
                                onScrollZoom(factor)
                            }
                            return nil
                        }
                    }
                    return event
                }
            }
            .onDisappear {
                if let monitor {
                    NSEvent.removeMonitor(monitor)
                    self.monitor = nil
                }
            }
    }
}

// MARK: - Renderable Static Mindmap Canvas (reused for live view & 3x PNG export)

private struct MindmapDrawingCanvas: View {
    let layout: MindmapLayout
    let ambient: DSAmbientValues

    /// Branch accent: dynamic accent first, followed by harmonious non-clashing DS semantic hues.
    private func branchColor(_ branch: Int) -> Color {
        guard branch >= 0 else { return ambient.accent }
        let palette: [Color] = [
            ambient.accent,
            Theme.info,
            Theme.success,
            Theme.warning,
            Theme.danger,
            Theme.Highlight.green.color
        ]
        return palette[branch % palette.count]
    }

    private var onAccentText: Color {
        Color(nsColor: .alternateSelectedControlTextColor)
    }

    var body: some View {
        Canvas { context, _ in
            // 1. Soft curved branches first
            for node in layout.nodes {
                guard let start = node.parentPoint else { continue }
                let end = CGPoint(x: node.rect.minX, y: node.rect.midY)
                let midX = (start.x + end.x) / 2.0
                var path = Path()
                path.move(to: start)
                path.addCurve(
                    to: end,
                    control1: CGPoint(x: midX, y: start.y),
                    control2: CGPoint(x: midX, y: end.y)
                )
                let color: Color = ambient.eInk
                    ? Color.primary.opacity(0.7)
                    : branchColor(node.branch).opacity(node.depth <= 1 ? 0.75 : 0.5)
                context.stroke(
                    path,
                    with: .color(color),
                    style: StrokeStyle(lineWidth: max(1.2, 2.6 - CGFloat(node.depth) * 0.45), lineCap: .round)
                )
            }

            // 2. Nodes & labels
            for node in layout.nodes {
                let radius: CGFloat = node.depth == 0 ? 14 : 11
                let rounded = Path(roundedRect: node.rect, cornerRadius: radius, style: .continuous)
                let accent = branchColor(node.branch)
                var textColor: Color

                if ambient.eInk {
                    if node.depth == 0 {
                        context.fill(rounded, with: .color(.primary))
                        textColor = ambient.surface(.canvas)
                    } else {
                        context.fill(rounded, with: .color(ambient.surface(.canvas)))
                        context.stroke(
                            rounded,
                            with: .color(Color.primary.opacity(node.depth == 1 ? 1 : 0.6)),
                            lineWidth: node.depth == 1 ? 1.5 : 1
                        )
                        textColor = .primary
                    }
                } else if node.depth == 0 {
                    let pair = ambient.accentPair
                    context.fill(
                        rounded,
                        with: .linearGradient(
                            Gradient(colors: [pair.0, pair.1]),
                            startPoint: CGPoint(x: node.rect.minX, y: node.rect.minY),
                            endPoint: CGPoint(x: node.rect.maxX, y: node.rect.maxY)
                        )
                    )
                    textColor = onAccentText
                } else if node.depth == 1 {
                    context.fill(rounded, with: .color(accent.opacity(ambient.isDark ? 0.30 : 0.16)))
                    context.stroke(rounded, with: .color(accent.opacity(0.55)), lineWidth: 1)
                    textColor = Color.primary.opacity(0.92)
                } else {
                    context.fill(rounded, with: .color(ambient.surface(.raised)))
                    context.stroke(rounded, with: .color(accent.opacity(0.32)), lineWidth: 0.75)
                    textColor = Color.primary.opacity(0.84)
                }

                let fontSize: CGFloat = node.depth == 0 ? 14 : (node.depth == 1 ? 13 : 12)
                let weight: Font.Weight = node.depth == 0 ? .semibold : (node.depth == 1 ? .medium : .regular)
                let text = Text(node.label)
                    .font(.system(size: fontSize, weight: weight))
                    .foregroundStyle(textColor)
                let resolved = context.resolve(text)
                context.draw(resolved, at: CGPoint(x: node.rect.midX, y: node.rect.midY), anchor: .center)
            }
        }
        .frame(width: layout.bounds.width, height: layout.bounds.height)
    }
}

/// Subtle dotted grid used as the canvas backdrop.
private struct MindmapDotGrid: View {
    let eInk: Bool

    var body: some View {
        Canvas { context, size in
            guard !eInk else { return }
            let step: CGFloat = 20
            let dot = Path(ellipseIn: CGRect(x: -0.9, y: -0.9, width: 1.8, height: 1.8))
            var y: CGFloat = step / 2
            while y < size.height {
                var x: CGFloat = step / 2
                while x < size.width {
                    context.fill(dot.offsetBy(dx: x, dy: y), with: .color(Color.primary.opacity(0.11)))
                    x += step
                }
                y += step
            }
        }
        .allowsHitTesting(false)
    }
}

// MARK: - Interactive Mindmap Canvas Card

public struct MindmapCanvasView: View {
    public let root: MindmapDisplayNode
    public let title: String

    @DSAmbient private var ambient

    @State private var zoom: CGFloat = 1.0
    @State private var lastZoom: CGFloat = 1.0
    @State private var pan: CGSize = .zero
    @State private var lastPan: CGSize = .zero
    @State private var isExpandedSheet: Bool = false
    @State private var exportStatus: String?

    public init(root: MindmapDisplayNode, title: String = "思维导图") {
        self.root = root
        self.title = title
    }

    private var layout: MindmapLayout {
        MindmapLayout.compute(root: root)
    }

    public var body: some View {
        VStack(spacing: 0) {
            headerToolbar(isSheet: false)
            interactiveViewport
                .frame(height: 320)
        }
        .dsSurface(.raised, radius: Theme.Radius.card)
        .clipShape(RoundedRectangle(cornerRadius: Theme.Radius.card, style: .continuous))
        .dsShadow(Theme.Shadow.card)
        .sheet(isPresented: $isExpandedSheet) {
            VStack(spacing: 0) {
                headerToolbar(isSheet: true)
                interactiveViewport
            }
            .frame(minWidth: 900, minHeight: 620)
            .dsCanvasBackground()
            .dsAppearance(eInk: ambient.eInk, oled: ambient.oled, accent: ambient.rawAccent)
        }
    }

    private func headerToolbar(isSheet: Bool) -> some View {
        HStack(spacing: Theme.Space.m) {
            Image(systemName: "point.3.connected.trianglepath.dotted")
                .font(.system(size: 14, weight: .medium))
                .foregroundStyle(ambient.eInk ? AnyShapeStyle(Color.primary) : AnyShapeStyle(ambient.accentGradient))
                .frame(width: 30, height: 30)
                .background(
                    RoundedRectangle(cornerRadius: Theme.Radius.chip, style: .continuous)
                        .fill(ambient.eInk ? AnyShapeStyle(Color.clear) : AnyShapeStyle(ambient.accentWash))
                )
                .overlay {
                    if ambient.eInk { RoundedRectangle(cornerRadius: Theme.Radius.chip, style: .continuous).strokeBorder(Color.primary, lineWidth: 1) }
                }
            VStack(alignment: .leading, spacing: 1) {
                Text(title)
                    .font(Theme.Typography.headline)
                    .lineLimit(1)
                Text("\(root.totalNodeCount) 个节点")
                    .font(Theme.Typography.caption.monospacedDigit())
                    .foregroundStyle(.secondary)
            }
            Spacer(minLength: Theme.Space.s)
            if isSheet {
                Button("完成") { isExpandedSheet = false }
                    .buttonStyle(.dsPrimary(compact: true))
                    .keyboardShortcut(.cancelAction)
            } else {
                Button {
                    isExpandedSheet = true
                } label: {
                    Image(systemName: "arrow.up.left.and.arrow.down.right")
                }
                .buttonStyle(ANActionButtonStyle())
                .help("展开思维导图")
                .accessibilityLabel("展开思维导图")
            }
        }
        .padding(.horizontal, Theme.Space.l)
        .padding(.vertical, Theme.Space.m)
    }

    private var controlCapsule: some View {
        HStack(spacing: 2) {
            Button {
                adjustZoom(zoom * 0.85)
            } label: {
                Image(systemName: "minus")
            }
            .buttonStyle(ANActionButtonStyle(tint: .primary))
            .help("缩小")
            .accessibilityLabel("缩小")

            Button {
                resetViewport()
            } label: {
                Text("\(Int(zoom * 100))%")
                    .font(Theme.Typography.numeric(12, weight: .medium))
                    .contentTransition(.numericText())
                    .frame(minWidth: 44)
                    .frame(height: 28)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .help("重置缩放")
            .accessibilityLabel("重置缩放，当前 \(Int(zoom * 100))%")

            Button {
                adjustZoom(zoom * 1.18)
            } label: {
                Image(systemName: "plus")
            }
            .buttonStyle(ANActionButtonStyle(tint: .primary))
            .help("放大")
            .accessibilityLabel("放大")

            Rectangle()
                .fill(ambient.hairline)
                .frame(width: ambient.hairlineWidth, height: 16)
                .padding(.horizontal, 4)

            Button {
                exportPNG()
            } label: {
                Image(systemName: "square.and.arrow.down")
            }
            .buttonStyle(ANActionButtonStyle(tint: .primary))
            .help("导出 PNG")
            .accessibilityLabel("导出 PNG")
        }
        .padding(.horizontal, 6)
        .padding(.vertical, 4)
        .dsGlassCapsule()
    }

    private var interactiveViewport: some View {
        GeometryReader { geo in
            let fitScale = min(
                1.0,
                min(
                    max(0.25, (geo.size.width - 16) / max(1, layout.bounds.width)),
                    max(0.25, (geo.size.height - 16) / max(1, layout.bounds.height))
                )
            )
            ZStack {
                ambient.surface(.inset).opacity(ambient.eInk ? 0 : 0.55)
                MindmapDotGrid(eInk: ambient.eInk)

                MindmapDrawingCanvas(layout: layout, ambient: ambient)
                    .scaleEffect(fitScale * zoom)
                    .offset(pan)
                    .frame(width: geo.size.width, height: geo.size.height)
            }
            .contentShape(Rectangle())
            .modifier(ScrollWheelZoomModifier(isEnabled: true) { factor in
                adjustZoom(zoom * factor)
            })
            .gesture(
                MagnifyGesture()
                    .onChanged { value in
                        zoom = min(max(lastZoom * value.magnification, 0.35), 4.0)
                    }
                    .onEnded { _ in
                        lastZoom = zoom
                    }
            )
            .simultaneousGesture(
                DragGesture()
                    .onChanged { value in
                        pan = CGSize(
                            width: lastPan.width + value.translation.width,
                            height: lastPan.height + value.translation.height
                        )
                    }
                    .onEnded { _ in
                        lastPan = pan
                    }
            )
            .clipped()
            .overlay(alignment: .bottomTrailing) {
                controlCapsule
                    .padding(Theme.Space.m)
            }
            .overlay(alignment: .top) {
                if let exportStatus {
                    ToastCapsule(
                        exportStatus,
                        kind: exportStatus.contains("失败") ? .error : .success
                    )
                    .padding(.top, Theme.Space.m)
                    .transition(.move(edge: .top).combined(with: .opacity))
                }
            }
            .animation(ambient.animation(Theme.Motion.snappy), value: exportStatus)
            .accessibilityElement(children: .contain)
            .accessibilityLabel("思维导图：\(title)，共 \(root.totalNodeCount) 个节点")
        }
    }

    private func adjustZoom(_ newValue: CGFloat) {
        let clamped = min(max(newValue, 0.35), 4.0)
        withAnimation(ambient.animation(.easeOut(duration: 0.14))) {
            zoom = clamped
            lastZoom = clamped
        }
    }

    private func resetViewport() {
        withAnimation(ambient.animation(.easeOut(duration: 0.18))) {
            zoom = 1.0
            lastZoom = 1.0
            pan = .zero
            lastPan = .zero
        }
    }

    private func flashStatus(_ text: String) {
        exportStatus = text
        Task { @MainActor in
            try? await Task.sleep(for: .seconds(2.4))
            if exportStatus == text { exportStatus = nil }
        }
    }

    @MainActor
    private func exportPNG() {
        let exportContent = MindmapDrawingCanvas(layout: layout, ambient: ambient)
            .padding(24)
            .background(ambient.surface(.raised))
            .environment(\.colorScheme, ambient.colorScheme)

        let renderer = ImageRenderer(content: exportContent)
        renderer.scale = 3.0
        guard let image = renderer.nsImage,
              let tiff = image.tiffRepresentation,
              let rep = NSBitmapImageRep(data: tiff),
              let pngData = rep.representation(using: .png, properties: [:])
        else {
            flashStatus("导出失败")
            return
        }

        let panel = NSSavePanel()
        panel.title = "导出思维导图 PNG"
        panel.allowedContentTypes = [.png]
        panel.nameFieldStringValue = "\(title.replacingOccurrences(of: "/", with: "-")).png"
        if panel.runModal() == .OK, let url = panel.url {
            do {
                try pngData.write(to: url, options: .atomic)
                flashStatus("已导出 PNG")
            } catch {
                flashStatus("保存失败")
            }
        }
    }
}
