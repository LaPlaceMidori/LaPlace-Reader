import AppKit
import LaPlaceUI
import SwiftUI

public enum ComicSpreadMode: String, CaseIterable, Identifiable, Sendable {
    case singlePage
    case doublePage

    public var id: String { rawValue }

    public var title: String {
        switch self {
        case .singlePage: return "单页"
        case .doublePage: return "双页对开"
        }
    }

    public var icon: String {
        switch self {
        case .singlePage: return "doc"
        case .doublePage: return "book.pages"
        }
    }
}

// MARK: - Private model & tokens

/// One fully-loaded spread currently on screen.
private struct ComicDisplayedSpread {
    let page: Int
    let second: Int?
    let primary: NSImage?
    let secondary: NSImage?

    var id: Int { page * 10 + (second == nil ? 1 : 2) }
}

private enum ComicCanvas {
    static let top = Color(laPlaceRGB: 0x0F1013)
    static let bottom = Color(laPlaceRGB: 0x17181C)
}

/// Horizontal slide + fade used for page turns.
private struct ComicSlideFade: ViewModifier {
    let dx: CGFloat
    let opacity: Double
    func body(content: Content) -> some View {
        content.offset(x: dx).opacity(opacity)
    }
}

private extension AnyTransition {
    static func comicSlide(dx: CGFloat) -> AnyTransition {
        .modifier(
            active: ComicSlideFade(dx: dx, opacity: 0),
            identity: ComicSlideFade(dx: 0, opacity: 1)
        )
    }
}

/// Native SwiftUI/AppKit CBZ comic reader supporting single/double-page spread,
/// RTL manga mode, trackpad magnification & drag pan, and keyboard navigation.
public struct NativeComicReaderView: View {
    public let pageCount: Int
    @Binding public var currentPage: Int
    @Binding public var spreadMode: ComicSpreadMode
    @Binding public var isMangaRTL: Bool
    public let backgroundColor: Color
    public let eInkMode: Bool
    public let loadPageImage: @Sendable (Int) async -> NSImage?
    public let onInspectImage: ((NSImage, String) -> Void)?

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.dsAppearance) private var dsAppearance
    @DSAmbient private var ambient

    @State private var displayed: ComicDisplayedSpread?
    @State private var lastShownPage: Int = 0
    @State private var navDirection: Int = 1
    @State private var zoomScale: CGFloat = 1.0
    @State private var lastZoomScale: CGFloat = 1.0
    @State private var panOffset: CGSize = .zero
    @State private var lastPanOffset: CGSize = .zero
    @State private var imageCache: [Int: NSImage] = [:]

    @State private var controlsVisible: Bool = true
    @State private var hoveringControls: Bool = false
    @State private var hideTask: Task<Void, Never>?
    @State private var lastRevealStamp: Date = .distantPast
    @State private var directionToast: String?
    @State private var toastTask: Task<Void, Never>?
    @State private var didSetupDirection = false
    @Namespace private var spreadNamespace

    public init(
        pageCount: Int,
        currentPage: Binding<Int>,
        spreadMode: Binding<ComicSpreadMode>,
        isMangaRTL: Binding<Bool>,
        backgroundColor: Color = Color(nsColor: .underPageBackgroundColor),
        eInkMode: Bool = false,
        loadPageImage: @escaping @Sendable (Int) async -> NSImage?,
        onInspectImage: ((NSImage, String) -> Void)? = nil
    ) {
        self.pageCount = pageCount
        self._currentPage = currentPage
        self._spreadMode = spreadMode
        self._isMangaRTL = isMangaRTL
        self.backgroundColor = backgroundColor
        self.eInkMode = eInkMode
        self.loadPageImage = loadPageImage
        self.onInspectImage = onInspectImage
    }

    // MARK: Derived

    private var stepSize: Int {
        spreadMode == .doublePage ? 2 : 1
    }

    private var secondPageIndex: Int? {
        guard spreadMode == .doublePage else { return nil }
        let next = currentPage + 1
        return next < pageCount ? next : nil
    }

    private var flat: Bool { eInkMode || dsAppearance.eInk }
    private var still: Bool { flat || reduceMotion }
    private var opaqueChrome: Bool { flat || reduceTransparency }
    private var alwaysShowControls: Bool {
        flat || NSWorkspace.shared.isVoiceOverEnabled
    }
    private var controlsShown: Bool { controlsVisible || alwaysShowControls }

    private func animate(_ animation: Animation = .smooth(duration: 0.3), _ body: () -> Void) {
        if still {
            body()
        } else {
            withAnimation(animation, body)
        }
    }

    // MARK: Body

    public var body: some View {
        ZStack {
            canvas

            if pageCount == 0 {
                emptyState
            } else {
                GeometryReader { geo in
                    ZStack {
                        if let displayed {
                            spreadContent(displayed, in: geo.size)
                                .id(displayed.id)
                                .transition(
                                    still
                                        ? .identity
                                        : .asymmetric(
                                            insertion: .comicSlide(dx: CGFloat(navDirection * (isMangaRTL ? -1 : 1)) * 36),
                                            removal: .opacity
                                        )
                                )
                        } else {
                            skeletonSpread(in: geo.size)
                                .transition(still ? .identity : .opacity)
                        }
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .scaleEffect(zoomScale)
                    .offset(panOffset)
                    .gesture(
                        MagnifyGesture()
                            .onChanged { value in
                                zoomScale = min(max(lastZoomScale * value.magnification, 0.5), 4.0)
                            }
                            .onEnded { _ in
                                lastZoomScale = zoomScale
                                if zoomScale <= 1.0 {
                                    resetPan()
                                }
                            }
                    )
                    .simultaneousGesture(
                        DragGesture()
                            .onChanged { value in
                                guard zoomScale > 1.02 else { return }
                                panOffset = CGSize(
                                    width: lastPanOffset.width + value.translation.width,
                                    height: lastPanOffset.height + value.translation.height
                                )
                            }
                            .onEnded { _ in
                                lastPanOffset = panOffset
                            }
                    )
                    .onTapGesture(count: 2) {
                        if zoomScale > 1.05 {
                            resetZoom()
                        } else {
                            applyZoom(2.0)
                        }
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .clipped()
                }

                overlayChrome
            }
        }
        .environment(\.dsAppearance, DSAppearance(eInk: flat, oled: dsAppearance.oled, accent: dsAppearance.accent))
        .onContinuousHover { phase in
            if case .active = phase { revealControls() }
        }
        .focusable()
        .focusEffectDisabled()
        .onKeyPress(.rightArrow) {
            if isMangaRTL { goToPreviousSpread() } else { goToNextSpread() }
            return .handled
        }
        .onKeyPress(.leftArrow) {
            if isMangaRTL { goToNextSpread() } else { goToPreviousSpread() }
            return .handled
        }
        .onKeyPress(.space) {
            goToNextSpread()
            return .handled
        }
        .onKeyPress(.pageDown) {
            goToNextSpread()
            return .handled
        }
        .onKeyPress(.pageUp) {
            goToPreviousSpread()
            return .handled
        }
        .onKeyPress(.home) {
            jump(to: 0)
            return .handled
        }
        .onKeyPress(.end) {
            jump(to: max(0, pageCount - 1))
            return .handled
        }
        .task(id: "\(currentPage)-\(spreadMode.rawValue)") {
            await reloadVisiblePages()
        }
        .onChange(of: currentPage) { _, _ in
            if !alwaysShowControls { revealControls() }
        }
        .onChange(of: isMangaRTL) { _, newValue in
            guard didSetupDirection else { return }
            showDirectionToast(rtl: newValue)
            revealControls()
        }
        .onAppear {
            didSetupDirection = true
            scheduleHide()
        }
        .onDisappear {
            hideTask?.cancel()
            toastTask?.cancel()
        }
    }

    // MARK: Canvas

    @ViewBuilder
    private var canvas: some View {
        if flat {
            backgroundColor.ignoresSafeArea()
        } else {
            ZStack {
                LinearGradient(
                    colors: [ComicCanvas.top, ComicCanvas.bottom],
                    startPoint: .top,
                    endPoint: .bottom
                )
                RadialGradient(
                    colors: [Color.white.opacity(0.045), .clear],
                    center: .center,
                    startRadius: 20,
                    endRadius: 620
                )
            }
            .ignoresSafeArea()
        }
    }

    // MARK: Empty state

    private var emptyState: some View {
        VStack(spacing: Theme.Space.m) {
            ZStack {
                Circle()
                    .fill(flat ? Color.primary.opacity(0.06) : Color.white.opacity(0.06))
                    .frame(width: 72, height: 72)
                Image(systemName: "photo.stack")
                    .font(.system(size: 30, weight: .medium))
                    .symbolRenderingMode(.hierarchical)
                    .foregroundStyle(.secondary)
            }
            Text("暂无漫画页面")
                .font(Theme.Typography.title2)
                .foregroundStyle(.primary)
            Text("该压缩包中未包含可读取的图片文件。\n请确认 CBZ 内含 JPG、PNG 或 WebP 图片。")
                .font(Theme.Typography.callout)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .lineSpacing(3)
        }
        .padding(Theme.Space.xl)
        .environment(\.colorScheme, flat ? .light : .dark)
        .accessibilityElement(children: .combine)
    }

    // MARK: Pages

    private var pageInsets: EdgeInsets {
        // Leave room at the bottom when the controls never hide.
        EdgeInsets(top: 20, leading: 20, bottom: alwaysShowControls ? 76 : 28, trailing: 20)
    }

    private func pageSlot(for size: CGSize) -> CGSize {
        let width = size.width - pageInsets.leading - pageInsets.trailing
        let height = size.height - pageInsets.top - pageInsets.bottom
        let slotW = spreadMode == .doublePage ? (width - 2) / 2 : width
        return CGSize(width: max(80, slotW), height: max(80, height))
    }

    @ViewBuilder
    private func spreadContent(_ spread: ComicDisplayedSpread, in size: CGSize) -> some View {
        let slot = pageSlot(for: size)
        let ordered: [(index: Int, image: NSImage?)] = {
            if let second = spread.second {
                return isMangaRTL
                    ? [(second, spread.secondary), (spread.page, spread.primary)]
                    : [(spread.page, spread.primary), (second, spread.secondary)]
            }
            return [(spread.page, spread.primary)]
        }()
        let isSpread = ordered.count == 2

        HStack(spacing: isSpread ? 2 : 0) {
            ForEach(Array(ordered.enumerated()), id: \.element.index) { position, entry in
                comicPage(
                    entry.image,
                    index: entry.index,
                    slot: slot,
                    outerCorners: isSpread ? (position == 0 ? .leading : .trailing) : .both
                )
            }
        }
        .padding(pageInsets)
        .frame(width: size.width, height: size.height)
        .animation(nil, value: spreadMode)
    }

    private enum OuterCorners { case leading, trailing, both }

    private func pageShape(_ corners: OuterCorners) -> UnevenRoundedRectangle {
        if flat { return UnevenRoundedRectangle(cornerRadii: .init(), style: .continuous) }
        let r: CGFloat = 4
        switch corners {
        case .both:
            return UnevenRoundedRectangle(cornerRadii: .init(topLeading: r, bottomLeading: r, bottomTrailing: r, topTrailing: r), style: .continuous)
        case .leading:
            return UnevenRoundedRectangle(cornerRadii: .init(topLeading: r, bottomLeading: r, bottomTrailing: 0, topTrailing: 0), style: .continuous)
        case .trailing:
            return UnevenRoundedRectangle(cornerRadii: .init(topLeading: 0, bottomLeading: 0, bottomTrailing: r, topTrailing: r), style: .continuous)
        }
    }

    @ViewBuilder
    private func comicPage(_ image: NSImage?, index: Int, slot: CGSize, outerCorners: OuterCorners) -> some View {
        let shape = pageShape(outerCorners)
        if let image {
            Image(nsImage: image)
                .resizable()
                .aspectRatio(contentMode: .fit)
                .saturation(flat ? 0.0 : 1.0)
                .frame(maxWidth: slot.width, maxHeight: slot.height)
                .clipShape(shape)
                .overlay {
                    if flat {
                        shape.strokeBorder(Color.black.opacity(0.35), lineWidth: 1)
                    } else {
                        shape.strokeBorder(Color.white.opacity(0.08), lineWidth: 0.5)
                    }
                }
                .shadow(color: .black.opacity(flat ? 0 : 0.30), radius: 2, x: 0, y: 1)
                .shadow(color: .black.opacity(flat ? 0 : 0.42), radius: 22, x: 0, y: 10)
                .accessibilityLabel("第 \(index + 1) 页，共 \(pageCount) 页")
                .accessibilityAddTraits(.isImage)
                .contextMenu {
                    Button("查看原图") {
                        onInspectImage?(image, "第 \(index + 1) / \(pageCount) 页")
                    }
                    Button("复制页面图片") {
                        let pb = NSPasteboard.general
                        pb.clearContents()
                        pb.writeObjects([image])
                    }
                }
        } else {
            VStack(spacing: Theme.Space.s) {
                Image(systemName: "exclamationmark.triangle")
                    .font(.system(size: 22, weight: .medium))
                    .symbolRenderingMode(.hierarchical)
                Text("此页无法载入")
                    .font(Theme.Typography.caption)
            }
            .foregroundStyle(.secondary)
            .environment(\.colorScheme, flat ? .light : .dark)
            .frame(width: min(slot.width, 260), height: min(slot.height, 360))
            .background(shape.fill(flat ? Color.primary.opacity(0.05) : Color.white.opacity(0.05)))
            .overlay(shape.strokeBorder(Color.white.opacity(flat ? 0 : 0.08), lineWidth: 0.5))
        }
    }

    // MARK: Skeleton

    private func skeletonSpread(in size: CGSize) -> some View {
        let slot = pageSlot(for: size)
        let aspect: CGFloat = 2.0 / 3.0
        let h = min(slot.height, slot.width / aspect)
        let w = h * aspect
        let count = (spreadMode == .doublePage && currentPage + 1 < pageCount) ? 2 : 1
        return HStack(spacing: count == 2 ? 2 : 0) {
            ForEach(0..<count, id: \.self) { position in
                ComicSkeletonCard(
                    animated: !still,
                    flat: flat,
                    outerCorners: count == 2 ? (position == 0 ? .leading : .trailing) : .both
                )
                .frame(width: w, height: h)
            }
        }
        .padding(pageInsets)
        .frame(width: size.width, height: size.height)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("正在载入页面")
    }

    // MARK: Overlay chrome

    private var overlayChrome: some View {
        VStack(spacing: Theme.Space.s) {
            if let directionToast {
                directionToastChip(directionToast)
                    .transition(still ? .identity : .move(edge: .top).combined(with: .opacity))
                    .padding(.top, Theme.Space.l)
            }
            Spacer(minLength: 0)
            if controlsShown || hoveringControls {
                controlCapsule
                    .padding(.bottom, Theme.Space.l)
                    .padding(.horizontal, Theme.Space.l)
                    .transition(
                        still
                            ? .identity
                            : .move(edge: .bottom).combined(with: .opacity)
                    )
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private func directionToastChip(_ text: String) -> some View {
        HStack(spacing: 6) {
            Image(systemName: isMangaRTL ? "arrow.left" : "arrow.right")
                .font(.system(size: 12, weight: .medium))
            Text(text)
                .font(Theme.Typography.captionEmphasis)
        }
        .foregroundStyle(.primary)
        .padding(.horizontal, Theme.Space.m)
        .frame(height: 32)
        .dsGlassCapsule()
        .environment(\.colorScheme, flat ? .light : .dark)
        .allowsHitTesting(false)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(text)
    }

    private var controlCapsule: some View {
        ViewThatFits(in: .horizontal) {
            controlRow(compact: false)
            controlRow(compact: true)
        }
        .padding(.horizontal, Theme.Space.m)
        .padding(.vertical, 6)
        .dsGlassCapsule()
        .environment(\.colorScheme, flat ? .light : .dark)
        .onHover { inside in
            hoveringControls = inside
            if inside {
                hideTask?.cancel()
            } else {
                scheduleHide()
            }
        }
    }

    private func controlRow(compact: Bool) -> some View {
        HStack(spacing: Theme.Space.s) {
            iconButton(
                "chevron.left",
                label: isMangaRTL ? "下一页" : "上一页",
                help: isMangaRTL ? "下一页（从右至左阅读）" : "上一页",
                disabled: isMangaRTL ? currentPage + stepSize >= pageCount : currentPage <= 0
            ) {
                isMangaRTL ? goToNextSpread() : goToPreviousSpread()
            }

            if pageCount > 1 {
                ComicScrubber(
                    pageCount: pageCount,
                    page: Binding(
                        get: { currentPage },
                        set: { currentPage = max(0, min(pageCount - 1, $0)) }
                    ),
                    reversed: isMangaRTL,
                    animated: !still,
                    flat: flat
                )
                .frame(minWidth: compact ? 90 : 140, idealWidth: 240, maxWidth: 280)
                .frame(height: 28)
            }

            iconButton(
                "chevron.right",
                label: isMangaRTL ? "上一页" : "下一页",
                help: isMangaRTL ? "上一页（从右至左阅读）" : "下一页",
                disabled: isMangaRTL ? currentPage <= 0 : currentPage + stepSize >= pageCount
            ) {
                isMangaRTL ? goToPreviousSpread() : goToNextSpread()
            }

            Text(pageIndicatorText)
                .font(Theme.Typography.numeric(12, weight: .medium))
                .monospacedDigit()
                .contentTransition(.numericText())
                .foregroundStyle(.secondary)
                .lineLimit(1)
                .fixedSize()
                .frame(minWidth: 56, alignment: .center)
                .accessibilityLabel("页码")
                .accessibilityValue(pageIndicatorText)

            capsuleDivider

            spreadToggle

            directionChip(compact: compact)

            capsuleDivider

            zoomControls
        }
    }

    private var capsuleDivider: some View {
        Rectangle()
            .fill(Color.primary.opacity(0.14))
            .frame(width: 0.5, height: 16)
            .accessibilityHidden(true)
    }

    private func iconButton(
        _ symbol: String,
        label: String,
        help: String,
        disabled: Bool = false,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            Image(systemName: symbol)
        }
        .buttonStyle(.dsQuietIcon(size: 28))
        .disabled(disabled)
        .help(help)
        .accessibilityLabel(label)
    }

    private var spreadToggle: some View {
        HStack(spacing: 2) {
            ForEach(ComicSpreadMode.allCases) { mode in
                let selected = spreadMode == mode
                Button {
                    animate(Theme.Motion.snappy) { spreadMode = mode }
                } label: {
                    Image(systemName: mode.icon)
                        .font(.system(size: 13, weight: .medium))
                        .symbolRenderingMode(.hierarchical)
                        .foregroundStyle(selected ? Color.primary : Color.primary.opacity(0.55))
                        .frame(width: 30, height: 28)
                        .background {
                            if selected {
                                Capsule(style: .continuous)
                                    .fill(Color.primary.opacity(flat ? 0.14 : 0.16))
                                    .matchedGeometryEffect(id: "spreadSelection", in: spreadNamespace)
                            }
                        }
                        .contentShape(Capsule(style: .continuous))
                }
                .buttonStyle(.plain)
                .help("翻页版式：\(mode.title)")
                .accessibilityLabel("翻页版式：\(mode.title)")
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }
        .padding(2)
        .background(Capsule(style: .continuous).fill(Color.primary.opacity(0.06)))
    }

    private func directionChip(compact: Bool) -> some View {
        let title = isMangaRTL ? "从右至左" : "从左至右"
        return Button {
            animate(Theme.Motion.snappy) { isMangaRTL.toggle() }
        } label: {
            HStack(spacing: 4) {
                Image(systemName: isMangaRTL ? "arrow.left" : "arrow.right")
                    .font(.system(size: 11, weight: .medium))
                    .contentTransition(.symbolEffect(.replace))
                if !compact {
                    Text(title)
                        .font(Theme.Typography.captionEmphasis)
                        .contentTransition(.interpolate)
                        .fixedSize()
                }
            }
            .foregroundStyle(isMangaRTL && !flat ? ambient.accent : Color.primary.opacity(0.8))
            .padding(.horizontal, compact ? 8 : 10)
            .frame(minWidth: 28, minHeight: 28)
            .background(
                Capsule(style: .continuous)
                    .fill(isMangaRTL ? (flat ? Color.clear : ambient.accentSelectionFill) : Color.primary.opacity(0.06))
            )
            .overlay {
                if flat {
                    Capsule(style: .continuous).strokeBorder(Color.primary, lineWidth: isMangaRTL ? 1.5 : 0.5)
                }
            }
            .contentShape(Capsule(style: .continuous))
        }
        .buttonStyle(.plain)
        .help("阅读方向：\(title)（点按切换，日漫请选从右至左）")
        .accessibilityLabel("阅读方向")
        .accessibilityValue(title)
        .accessibilityHint("切换日漫从右至左阅读模式")
    }

    private var zoomControls: some View {
        HStack(spacing: 0) {
            iconButton("minus.magnifyingglass", label: "缩小", help: "缩小", disabled: zoomScale <= 0.5) {
                applyZoom(max(0.5, zoomScale - 0.25))
            }
            Button {
                resetZoom()
            } label: {
                Text("\(Int((zoomScale * 100).rounded()))%")
                    .font(Theme.Typography.numeric(12, weight: .medium))
                    .contentTransition(.numericText())
                    .foregroundStyle(.secondary)
                    .frame(minWidth: 44, minHeight: 28)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .help("还原缩放至适应窗口")
            .accessibilityLabel("还原缩放")
            .accessibilityValue("\(Int((zoomScale * 100).rounded()))%")
            iconButton("plus.magnifyingglass", label: "放大", help: "放大", disabled: zoomScale >= 4.0) {
                applyZoom(min(4.0, zoomScale + 0.25))
            }
        }
    }

    private var pageIndicatorText: String {
        guard pageCount > 0 else { return "0 / 0" }
        if let second = secondPageIndex {
            return "\(currentPage + 1)–\(second + 1) / \(pageCount)"
        }
        return "\(currentPage + 1) / \(pageCount)"
    }

    // MARK: Controls visibility

    private func revealControls() {
        guard !alwaysShowControls else { return }
        let wasHidden = !controlsVisible
        if wasHidden {
            animate(.smooth(duration: 0.25)) { controlsVisible = true }
        }
        // Throttle rescheduling for continuous mouse movement.
        let now = Date()
        guard now.timeIntervalSince(lastRevealStamp) > 0.25 || wasHidden else { return }
        lastRevealStamp = now
        scheduleHide()
    }

    private func scheduleHide() {
        hideTask?.cancel()
        guard !alwaysShowControls else { return }
        hideTask = Task { @MainActor in
            try? await Task.sleep(for: .seconds(2.5))
            guard !Task.isCancelled, !hoveringControls else { return }
            animate(.smooth(duration: 0.35)) { controlsVisible = false }
        }
    }

    private func showDirectionToast(rtl: Bool) {
        let text = rtl ? "阅读方向：从右至左" : "阅读方向：从左至右"
        toastTask?.cancel()
        animate(.smooth(duration: 0.3)) { directionToast = text }
        toastTask = Task { @MainActor in
            try? await Task.sleep(for: .seconds(1.8))
            guard !Task.isCancelled else { return }
            animate(.smooth(duration: 0.3)) { directionToast = nil }
        }
    }

    // MARK: Navigation

    private func goToNextSpread() {
        let target = min(max(0, pageCount - 1), currentPage + stepSize)
        guard target != currentPage else { return }
        resetZoom()
        currentPage = target
    }

    private func goToPreviousSpread() {
        let target = max(0, currentPage - stepSize)
        guard target != currentPage else { return }
        resetZoom()
        currentPage = target
    }

    private func jump(to target: Int) {
        guard target != currentPage, target >= 0, target < pageCount else { return }
        resetZoom()
        currentPage = target
    }

    private func applyZoom(_ value: CGFloat) {
        if still {
            zoomScale = value
            lastZoomScale = value
        } else {
            withAnimation(.smooth(duration: 0.22)) {
                zoomScale = value
                lastZoomScale = value
            }
        }
    }

    private func resetZoom() {
        applyZoom(1.0)
        resetPan()
    }

    private func resetPan() {
        panOffset = .zero
        lastPanOffset = .zero
    }

    // MARK: Loading

    @MainActor
    private func reloadVisiblePages() async {
        guard pageCount > 0 else {
            displayed = nil
            return
        }
        let clamped = max(0, min(pageCount - 1, currentPage))
        if clamped != currentPage {
            currentPage = clamped
            return
        }
        let second: Int? = {
            guard spreadMode == .doublePage else { return nil }
            return clamped + 1 < pageCount ? clamped + 1 : nil
        }()

        // Only reveal the skeleton if loading is noticeably slow.
        let needsLoad = imageCache[clamped] == nil || (second.map { imageCache[$0] == nil } ?? false)
        let skeletonTask: Task<Void, Never>? = needsLoad
            ? Task { @MainActor in
                try? await Task.sleep(for: .milliseconds(180))
                guard !Task.isCancelled else { return }
                animate(.smooth(duration: 0.2)) { displayed = nil }
            }
            : nil
        defer { skeletonTask?.cancel() }

        let primary = await cachedImage(at: clamped)
        let secondary: NSImage?
        if let second {
            secondary = await cachedImage(at: second)
        } else {
            secondary = nil
        }
        guard !Task.isCancelled else { return }
        skeletonTask?.cancel()

        let spread = ComicDisplayedSpread(page: clamped, second: second, primary: primary, secondary: secondary)
        let direction = clamped >= lastShownPage ? 1 : -1
        animate(.smooth(duration: 0.32)) {
            navDirection = direction
            displayed = spread
        }
        lastShownPage = clamped

        // Prefetch neighbouring spreads silently.
        prefetch(clamped + stepSize, around: clamped)
        prefetch(clamped - stepSize, around: clamped)
    }

    @MainActor
    private func prefetch(_ index: Int, around center: Int) {
        guard index >= 0, index < pageCount, imageCache[index] == nil else { return }
        let loader = loadPageImage
        Task(priority: .utility) { @MainActor in
            guard imageCache[index] == nil else { return }
            if let img = await loader(index) {
                trimCacheIfNeeded(keepingAround: center)
                imageCache[index] = img
            }
        }
    }

    @MainActor
    private func cachedImage(at index: Int) async -> NSImage? {
        if let cached = imageCache[index] {
            return cached
        }
        if let loaded = await loadPageImage(index) {
            trimCacheIfNeeded(keepingAround: index)
            imageCache[index] = loaded
            return loaded
        }
        return nil
    }

    @MainActor
    private func trimCacheIfNeeded(keepingAround center: Int) {
        guard imageCache.count > 12 else { return }
        let keysToRemove = imageCache.keys.filter { abs($0 - center) > 6 }
        for key in keysToRemove {
            imageCache.removeValue(forKey: key)
        }
    }
}

// MARK: - Skeleton card

private struct ComicSkeletonCard: View {
    let animated: Bool
    let flat: Bool
    let outerCorners: SkeletonCorners

    enum SkeletonCorners { case leading, trailing, both }

    @State private var phase: CGFloat = -0.6

    private var shape: UnevenRoundedRectangle {
        if flat { return UnevenRoundedRectangle(cornerRadii: .init(), style: .continuous) }
        let r: CGFloat = 4
        switch outerCorners {
        case .both:
            return UnevenRoundedRectangle(cornerRadii: .init(topLeading: r, bottomLeading: r, bottomTrailing: r, topTrailing: r), style: .continuous)
        case .leading:
            return UnevenRoundedRectangle(cornerRadii: .init(topLeading: r, bottomLeading: r), style: .continuous)
        case .trailing:
            return UnevenRoundedRectangle(cornerRadii: .init(bottomTrailing: r, topTrailing: r), style: .continuous)
        }
    }

    var body: some View {
        shape
            .fill(flat ? Color.black.opacity(0.06) : Color.white.opacity(0.06))
            .overlay {
                if animated {
                    GeometryReader { geo in
                        LinearGradient(
                            colors: [.clear, Color.white.opacity(0.10), .clear],
                            startPoint: .leading,
                            endPoint: .trailing
                        )
                        .frame(width: geo.size.width * 0.6)
                        .offset(x: geo.size.width * phase)
                    }
                    .clipShape(shape)
                    .allowsHitTesting(false)
                }
            }
            .overlay(shape.strokeBorder(flat ? Color.black.opacity(0.35) : Color.white.opacity(0.08), lineWidth: flat ? 1 : 0.5))
            .onAppear {
                guard animated else { return }
                withAnimation(.linear(duration: 1.4).repeatForever(autoreverses: false)) {
                    phase = 1.1
                }
            }
    }
}

// MARK: - Scrubber with page ticks

private struct ComicScrubber: View {
    let pageCount: Int
    @Binding var page: Int
    let reversed: Bool
    let animated: Bool
    let flat: Bool

    @DSAmbient private var ambient
    private let inset: CGFloat = 8

    var body: some View {
        GeometryReader { geo in
            let trackW = max(1, geo.size.width - inset * 2)
            let denom = CGFloat(max(1, pageCount - 1))
            let frac = CGFloat(page) / denom
            let visualFrac = reversed ? 1 - frac : frac
            let thumbX = inset + visualFrac * trackW
            let fillW = trackW * frac

            ZStack(alignment: .leading) {
                Capsule()
                    .fill(Color.primary.opacity(flat ? 0.25 : 0.16))
                    .frame(height: 4)
                    .padding(.horizontal, inset)

                Capsule()
                    .fill(flat ? AnyShapeStyle(Color.primary) : AnyShapeStyle(ambient.accentHorizontalGradient))
                    .frame(width: max(0, fillW), height: 4)
                    .offset(x: reversed ? thumbX : inset)

                tickCanvas(trackW: trackW)

                Circle()
                    .fill(flat ? Color.primary : Color.white)
                    .frame(width: 14, height: 14)
                    .shadow(color: .black.opacity(flat ? 0 : 0.35), radius: 3, y: 1)
                    .position(x: thumbX, y: geo.size.height / 2)
            }
            .frame(width: geo.size.width, height: geo.size.height)
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { value in
                        let raw = (value.location.x - inset) / trackW
                        let clamped = min(1, max(0, raw))
                        let f = reversed ? 1 - clamped : clamped
                        let idx = Int((f * denom).rounded())
                        if idx != page { page = idx }
                    }
            )
            .animation(animated ? .snappy(duration: 0.16) : nil, value: page)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("页码滑块")
        .accessibilityValue("第 \(page + 1) 页，共 \(pageCount) 页")
        .accessibilityAdjustableAction { direction in
            switch direction {
            case .increment: page = min(pageCount - 1, page + 1)
            case .decrement: page = max(0, page - 1)
            @unknown default: break
            }
        }
        .help("拖动以跳转页码")
    }

    private func tickCanvas(trackW: CGFloat) -> some View {
        Canvas { context, size in
            guard pageCount > 1 else { return }
            let maxTicks = 40
            let step = max(1, Int(ceil(Double(pageCount - 1) / Double(maxTicks))))
            var indices = Array(stride(from: 0, to: pageCount, by: step))
            if indices.last != pageCount - 1 { indices.append(pageCount - 1) }
            let denom = CGFloat(pageCount - 1)
            for idx in indices {
                let f = CGFloat(idx) / denom
                let x = inset + (reversed ? 1 - f : f) * trackW
                let rect = CGRect(x: x - 0.5, y: size.height / 2 - 4, width: 1, height: 8)
                context.fill(
                    Path(roundedRect: rect, cornerRadius: 0.5),
                    with: .color(Color.primary.opacity(flat ? 0.45 : 0.22))
                )
            }
        }
        .allowsHitTesting(false)
    }
}
