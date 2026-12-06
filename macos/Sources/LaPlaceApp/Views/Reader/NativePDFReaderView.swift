import AppKit
import LaPlaceCore
import LaPlaceEngine
import PDFKit
import LaPlaceUI
import SwiftUI

// MARK: - PDF Layout & Zoom Modes

public enum PDFReaderDisplayMode: String, CaseIterable, Identifiable, Sendable {
    case singlePage
    case singlePageContinuous
    case twoUp
    case twoUpContinuous

    public var id: String { rawValue }

    public var title: String {
        switch self {
        case .singlePage: return "单页翻页"
        case .singlePageContinuous: return "单页滚动"
        case .twoUp: return "双页对开"
        case .twoUpContinuous: return "双页滚动"
        }
    }

    public var icon: String {
        switch self {
        case .singlePage: return "doc"
        case .singlePageContinuous: return "doc.text"
        case .twoUp: return "book.pages"
        case .twoUpContinuous: return "rectangle.split.2x1"
        }
    }

    public var pdfDisplayMode: PDFDisplayMode {
        switch self {
        case .singlePage: return .singlePage
        case .singlePageContinuous: return .singlePageContinuous
        case .twoUp: return .twoUp
        case .twoUpContinuous: return .twoUpContinuous
        }
    }
}

public enum PDFZoomCommand: Equatable, Sendable {
    case zoomIn
    case zoomOut
    case fitWidth
    case fitPage
    case actualSize
    case scale(CGFloat)
}

public struct ReaderTextSelection: Equatable, Sendable {
    public let text: String
    public let contextText: String
    public let location: BookLocation
    public let chapterTitle: String
    public let screenRect: CGRect
    public let existingNote: BookNote?

    public init(
        text: String,
        contextText: String,
        location: BookLocation,
        chapterTitle: String,
        screenRect: CGRect,
        existingNote: BookNote? = nil
    ) {
        self.text = text
        self.contextText = contextText
        self.location = location
        self.chapterTitle = chapterTitle
        self.screenRect = screenRect
        self.existingNote = existingNote
    }
}

// MARK: - Custom PDFView with Selection & Keyboard Forwarding

final class InteractivePDFView: PDFView {
    var onSelectionFinished: ((ReaderTextSelection?) -> Void)?
    var onAnnotationClicked: ((BookNote, CGRect) -> Void)?
    var noteLookupByKey: [String: BookNote] = [:]

    override func mouseUp(with event: NSEvent) {
        super.mouseUp(with: event)

        // Check if user clicked an existing highlight annotation
        let viewPoint = convert(event.locationInWindow, from: nil)
        if let page = page(for: viewPoint, nearest: false) {
            let pagePoint = convert(viewPoint, to: page)
            if let ann = page.annotation(at: pagePoint),
               let key = ann.userName,
               let note = noteLookupByKey[key]
            {
                let viewRect = convert(ann.bounds, from: page)
                let windowRect = convert(viewRect, to: nil)
                let screenRect = window?.convertToScreen(windowRect) ?? viewRect
                if currentSelection?.string?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true {
                    onAnnotationClicked?(note, screenRect)
                    return
                }
            }
        }

        reportCurrentSelection()
    }

    func reportCurrentSelection() {
        guard let selection = currentSelection,
              let rawText = selection.string?.trimmingCharacters(in: .whitespacesAndNewlines),
              !rawText.isEmpty,
              let firstPage = selection.pages.first,
              let doc = document
        else {
            onSelectionFinished?(nil)
            return
        }

        let pageIndex = doc.index(for: firstPage)
        let boundsOnPage = selection.bounds(for: firstPage)
        let viewRect = convert(boundsOnPage, from: firstPage)
        let windowRect = convert(viewRect, to: nil)
        let screenRect = window?.convertToScreen(windowRect) ?? viewRect

        let pageText = firstPage.string ?? ""
        let range = (pageText as NSString).range(of: rawText)
        let charOffset = range.location == NSNotFound ? 0 : range.location
        let endOffset = range.location == NSNotFound ? rawText.utf16.count : range.location + range.length
        let context = extractContext(from: pageText, around: range)

        let location = BookLocation(
            chapterIndex: pageIndex,
            characterOffset: charOffset,
            endCharacterOffset: endOffset,
            pageIndex: pageIndex
        )

        onSelectionFinished?(
            ReaderTextSelection(
                text: rawText,
                contextText: context,
                location: location,
                chapterTitle: "第 \(pageIndex + 1) 页",
                screenRect: screenRect
            )
        )
    }

    private func extractContext(from text: String, around range: NSRange) -> String {
        guard range.location != NSNotFound else { return String(text.prefix(240)) }
        let ns = text as NSString
        let start = max(0, range.location - 90)
        let end = min(ns.length, range.location + range.length + 90)
        return ns.substring(with: NSRange(location: start, length: max(0, end - start)))
    }
}

// MARK: - HUD model (zoom percentage & page pill)

@MainActor
@Observable
private final class PDFReaderHUDModel {
    var scale: CGFloat = 1.0
    var showZoom = false
    var page = 0
    var total = 0
    var showPage = false
    var still = false

    /// Ignore the burst of notifications that accompanies opening a document.
    private var suppressUntil = Date().addingTimeInterval(1.2)
    private var zoomTask: Task<Void, Never>?
    private var pageTask: Task<Void, Never>?

    func resetForNewDocument() {
        suppressUntil = Date().addingTimeInterval(1.2)
        zoomTask?.cancel()
        pageTask?.cancel()
        showZoom = false
        showPage = false
    }

    func scaleChanged(_ newScale: CGFloat, show: Bool) {
        scale = newScale
        guard show, Date() >= suppressUntil else { return }
        present(\.showZoom, task: &zoomTask, seconds: 1.3)
    }

    func pageChanged(_ index: Int, total newTotal: Int) {
        let changed = index != page || newTotal != total
        page = index
        total = newTotal
        guard changed, newTotal > 1, Date() >= suppressUntil else { return }
        present(\.showPage, task: &pageTask, seconds: 1.5)
    }

    private func present(
        _ keyPath: ReferenceWritableKeyPath<PDFReaderHUDModel, Bool>,
        task: inout Task<Void, Never>?,
        seconds: Double
    ) {
        task?.cancel()
        if !self[keyPath: keyPath] {
            setVisible(keyPath, true)
        }
        task = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(seconds))
            guard !Task.isCancelled else { return }
            self?.setVisible(keyPath, false)
        }
    }

    private func setVisible(_ keyPath: ReferenceWritableKeyPath<PDFReaderHUDModel, Bool>, _ value: Bool) {
        if still {
            self[keyPath: keyPath] = value
        } else {
            withAnimation(.smooth(duration: value ? 0.22 : 0.4)) {
                self[keyPath: keyPath] = value
            }
        }
    }
}

// MARK: - NativePDFReaderView

public struct NativePDFReaderView: View {
    public let pdfURL: URL
    public let displayMode: PDFReaderDisplayMode
    public let backgroundColor: NSColor
    public let eInkMode: Bool
    public let notes: [BookNote]
    public let targetPageIndex: Int?
    public let navigationToken: Int
    public let zoomCommand: PDFZoomCommand?
    public let zoomCommandToken: Int
    public let searchHighlightText: String?

    public let onPageChanged: (Int, Int) -> Void
    public let onScaleChanged: (CGFloat) -> Void
    public let onSelectionChanged: (ReaderTextSelection?) -> Void
    public let onAnnotationClicked: (BookNote, CGRect) -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dsAppearance) private var dsAppearance
    @State private var hud = PDFReaderHUDModel()

    public init(
        pdfURL: URL,
        displayMode: PDFReaderDisplayMode,
        backgroundColor: NSColor,
        eInkMode: Bool = false,
        notes: [BookNote],
        targetPageIndex: Int?,
        navigationToken: Int,
        zoomCommand: PDFZoomCommand?,
        zoomCommandToken: Int,
        searchHighlightText: String? = nil,
        onPageChanged: @escaping (Int, Int) -> Void,
        onScaleChanged: @escaping (CGFloat) -> Void,
        onSelectionChanged: @escaping (ReaderTextSelection?) -> Void,
        onAnnotationClicked: @escaping (BookNote, CGRect) -> Void
    ) {
        self.pdfURL = pdfURL
        self.displayMode = displayMode
        self.backgroundColor = backgroundColor
        self.eInkMode = eInkMode
        self.notes = notes
        self.targetPageIndex = targetPageIndex
        self.navigationToken = navigationToken
        self.zoomCommand = zoomCommand
        self.zoomCommandToken = zoomCommandToken
        self.searchHighlightText = searchHighlightText
        self.onPageChanged = onPageChanged
        self.onScaleChanged = onScaleChanged
        self.onSelectionChanged = onSelectionChanged
        self.onAnnotationClicked = onAnnotationClicked
    }

    private var flat: Bool { eInkMode || dsAppearance.eInk }
    private var still: Bool { flat || reduceMotion }

    public var body: some View {
        let model = hud
        ZStack {
            PDFKitRepresentable(
                pdfURL: pdfURL,
                displayMode: displayMode,
                backgroundColor: backgroundColor,
                eInkMode: flat,
                notes: notes,
                targetPageIndex: targetPageIndex,
                navigationToken: navigationToken,
                zoomCommand: zoomCommand,
                zoomCommandToken: zoomCommandToken,
                searchHighlightText: searchHighlightText,
                onPageChanged: { page, total in
                    onPageChanged(page, total)
                    Task { @MainActor in model.pageChanged(page, total: total) }
                },
                onScaleChanged: { factor, show in
                    onScaleChanged(factor)
                    Task { @MainActor in model.scaleChanged(factor, show: show) }
                },
                onSelectionChanged: onSelectionChanged,
                onAnnotationClicked: onAnnotationClicked
            )

            hudOverlay
        }
        .environment(\.dsAppearance, DSAppearance(eInk: flat, oled: dsAppearance.oled, accent: dsAppearance.accent))
        .onChange(of: still, initial: true) { _, newValue in
            model.still = newValue
        }
        .onChange(of: pdfURL) { _, _ in
            model.resetForNewDocument()
        }
    }

    private var hudOverlay: some View {
        GlassEffectContainer(spacing: Theme.Space.s) {
            HStack(spacing: Theme.Space.s) {
                if hud.showZoom {
                    zoomHUD
                        .transition(still ? .identity : .scale(scale: 0.92).combined(with: .opacity))
                }
                if hud.showPage {
                    pagePill
                        .transition(still ? .identity : .scale(scale: 0.92).combined(with: .opacity))
                }
            }
        }
        .padding(.top, Theme.Space.m)
        .padding(.trailing, Theme.Space.l)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
        .allowsHitTesting(false)
    }

    private var zoomHUD: some View {
        let percent = Int((hud.scale * 100).rounded())
        return HStack(spacing: 6) {
            Image(systemName: "plus.magnifyingglass")
                .font(.system(size: 12, weight: .medium))
                .symbolRenderingMode(.hierarchical)
                .foregroundStyle(.secondary)
            Text("\(percent)%")
                .font(Theme.Typography.numeric(14))
                .contentTransition(.numericText(value: Double(percent)))
                .animation(still ? nil : .smooth(duration: 0.25), value: percent)
        }
        .foregroundStyle(.primary)
        .padding(.horizontal, Theme.Space.l)
        .frame(height: 34)
        .dsGlassCapsule()
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("缩放 \(percent)%")
    }

    private var pagePill: some View {
        HStack(spacing: 4) {
            Text("\(hud.page + 1)")
                .contentTransition(.numericText(value: Double(hud.page)))
                .animation(still ? nil : .smooth(duration: 0.25), value: hud.page)
            Text("/")
                .foregroundStyle(.tertiary)
            Text("\(hud.total)")
                .foregroundStyle(.secondary)
        }
        .font(Theme.Typography.numeric(13, weight: .medium))
        .foregroundStyle(.primary)
        .padding(.horizontal, Theme.Space.m)
        .frame(height: 28)
        .dsGlassCapsule()
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("第 \(hud.page + 1) 页，共 \(hud.total) 页")
    }
}

// MARK: - PDFKit bridge

private struct PDFKitRepresentable: NSViewRepresentable {
    let pdfURL: URL
    let displayMode: PDFReaderDisplayMode
    let backgroundColor: NSColor
    let eInkMode: Bool
    let notes: [BookNote]
    let targetPageIndex: Int?
    let navigationToken: Int
    let zoomCommand: PDFZoomCommand?
    let zoomCommandToken: Int
    let searchHighlightText: String?

    let onPageChanged: (Int, Int) -> Void
    /// (scale factor, whether the change is worth surfacing in the HUD)
    let onScaleChanged: (CGFloat, Bool) -> Void
    let onSelectionChanged: (ReaderTextSelection?) -> Void
    let onAnnotationClicked: (BookNote, CGRect) -> Void

    // MARK: Appearance helpers

    /// Soft neutral canvas derived from the theme background: light themes step toward a quiet
    /// grey so white pages lift off; dark themes deepen. E-Ink stays pure white.
    static func canvasColor(from background: NSColor, eInk: Bool) -> NSColor {
        if eInk { return .white }
        guard let c = background.usingColorSpace(.sRGB) else { return background }
        let lum = 0.2126 * c.redComponent + 0.7152 * c.greenComponent + 0.0722 * c.blueComponent
        if lum > 0.5 {
            return c.blended(withFraction: 0.13, of: NSColor(white: 0.5, alpha: 1)) ?? c
        }
        return c.blended(withFraction: 0.30, of: .black) ?? c
    }

    static let searchHighlightColor = NSColor(srgbRed: 1.0, green: 0.78, blue: 0.22, alpha: 0.42)
    static let searchHighlightColorEInk = NSColor(white: 0.0, alpha: 0.22)

    private func configureAppearance(_ pdfView: InteractivePDFView) {
        pdfView.backgroundColor = Self.canvasColor(from: backgroundColor, eInk: eInkMode)
        if eInkMode {
            pdfView.pageShadowsEnabled = false
            pdfView.pageBreakMargins = NSEdgeInsets(top: 6, left: 6, bottom: 6, right: 6)
        } else {
            pdfView.pageShadowsEnabled = true
            pdfView.pageBreakMargins = NSEdgeInsets(top: 14, left: 16, bottom: 14, right: 16)
        }
    }

    // MARK: NSViewRepresentable

    func makeNSView(context: Context) -> PDFView {
        let pdfView = InteractivePDFView()
        pdfView.autoScales = true
        pdfView.minScaleFactor = 0.25
        pdfView.maxScaleFactor = 5.0
        pdfView.displayDirection = .vertical
        pdfView.displaysPageBreaks = true
        pdfView.displaysAsBook = (displayMode == .twoUp || displayMode == .twoUpContinuous)
        pdfView.displayMode = displayMode.pdfDisplayMode
        pdfView.interpolationQuality = .high
        pdfView.focusRingType = .none
        configureAppearance(pdfView)
        context.coordinator.lastEInk = eInkMode

        pdfView.onSelectionFinished = onSelectionChanged
        pdfView.onAnnotationClicked = onAnnotationClicked

        context.coordinator.attach(pdfView: pdfView)
        context.coordinator.eInk = eInkMode
        context.coordinator.loadDocument(from: pdfURL, initialPage: targetPageIndex, notes: notes)
        return pdfView
    }

    func updateNSView(_ nsView: PDFView, context: Context) {
        guard let pdfView = nsView as? InteractivePDFView else { return }

        let coordinator = context.coordinator
        coordinator.onPageChanged = onPageChanged
        coordinator.onScaleChanged = onScaleChanged
        coordinator.eInk = eInkMode

        pdfView.onSelectionFinished = onSelectionChanged
        pdfView.onAnnotationClicked = onAnnotationClicked
        configureAppearance(pdfView)

        if coordinator.loadedURL != pdfURL {
            coordinator.loadDocument(from: pdfURL, initialPage: targetPageIndex, notes: notes)
        }

        if pdfView.displayMode != displayMode.pdfDisplayMode {
            pdfView.displayMode = displayMode.pdfDisplayMode
            pdfView.displaysAsBook = (displayMode == .twoUp || displayMode == .twoUpContinuous)
        }

        if coordinator.lastNavigationToken != navigationToken {
            coordinator.lastNavigationToken = navigationToken
            if let pageIdx = targetPageIndex, let doc = pdfView.document,
               pageIdx >= 0, pageIdx < doc.pageCount,
               let page = doc.page(at: pageIdx)
            {
                pdfView.go(to: page)
            }
        }

        if coordinator.lastZoomToken != zoomCommandToken, let cmd = zoomCommand {
            coordinator.lastZoomToken = zoomCommandToken
            coordinator.applyZoom(cmd, on: pdfView)
        }

        coordinator.syncNoteAnnotations(notes, on: pdfView)

        if coordinator.lastSearchText != searchHighlightText || coordinator.lastEInk != eInkMode {
            coordinator.lastSearchText = searchHighlightText
            coordinator.lastEInk = eInkMode
            if let query = searchHighlightText, !query.isEmpty, let doc = pdfView.document {
                let matches = doc.findString(query, withOptions: [.caseInsensitive])
                let tint = eInkMode ? Self.searchHighlightColorEInk : Self.searchHighlightColor
                for match in matches { match.color = tint }
                pdfView.highlightedSelections = matches
            } else {
                pdfView.highlightedSelections = nil
            }
        }
    }

    func makeCoordinator() -> Coordinator {
        Coordinator(
            onPageChanged: onPageChanged,
            onScaleChanged: onScaleChanged
        )
    }

    @MainActor
    final class Coordinator: NSObject {
        var loadedURL: URL?
        var lastNavigationToken: Int = -1
        var lastZoomToken: Int = -1
        var lastNotesSignature: Int = 0
        var lastSearchText: String?
        var lastEInk: Bool = false
        var eInk: Bool = false

        var onPageChanged: (Int, Int) -> Void
        var onScaleChanged: (CGFloat, Bool) -> Void

        private weak var pdfView: InteractivePDFView?
        private var observers: [NSObjectProtocol] = []

        private let annotationPrefix = "laplace-note-"

        init(
            onPageChanged: @escaping (Int, Int) -> Void,
            onScaleChanged: @escaping (CGFloat, Bool) -> Void
        ) {
            self.onPageChanged = onPageChanged
            self.onScaleChanged = onScaleChanged
        }

        deinit {
            for observer in observers {
                NotificationCenter.default.removeObserver(observer)
            }
        }

        func attach(pdfView: InteractivePDFView) {
            self.pdfView = pdfView
            let center = NotificationCenter.default

            observers.append(
                center.addObserver(
                    forName: .PDFViewPageChanged,
                    object: pdfView,
                    queue: .main
                ) { [weak self] _ in
                    Task { @MainActor in
                        self?.emitPageChange()
                    }
                }
            )

            observers.append(
                center.addObserver(
                    forName: .PDFViewScaleChanged,
                    object: pdfView,
                    queue: .main
                ) { [weak self] _ in
                    Task { @MainActor in
                        guard let self, let pv = self.pdfView else { return }
                        // Auto-fit adjustments (e.g. window resizing) shouldn't flash the HUD.
                        self.onScaleChanged(pv.scaleFactor, !pv.autoScales)
                    }
                }
            )
        }

        func loadDocument(from url: URL, initialPage: Int?, notes: [BookNote]) {
            loadedURL = url
            guard let pdfView, let doc = PDFDocument(url: url) else { return }
            pdfView.document = doc
            if let pageIdx = initialPage, pageIdx >= 0, pageIdx < doc.pageCount,
               let page = doc.page(at: pageIdx)
            {
                pdfView.go(to: page)
            }
            lastNotesSignature = 0
            syncNoteAnnotations(notes, on: pdfView)
            emitPageChange()
            onScaleChanged(pdfView.scaleFactor, false)
        }

        func applyZoom(_ command: PDFZoomCommand, on pdfView: PDFView) {
            switch command {
            case .zoomIn:
                pdfView.autoScales = false
                pdfView.scaleFactor = min(5.0, pdfView.scaleFactor * 1.2)
            case .zoomOut:
                pdfView.autoScales = false
                pdfView.scaleFactor = max(0.25, pdfView.scaleFactor / 1.2)
            case .actualSize:
                pdfView.autoScales = false
                pdfView.scaleFactor = 1.0
            case .fitPage:
                pdfView.autoScales = true
            case .fitWidth:
                pdfView.autoScales = false
                if let page = pdfView.currentPage {
                    let pageWidth = page.bounds(for: .mediaBox).width
                    let viewWidth = max(200, pdfView.bounds.width - 36)
                    if pageWidth > 0 {
                        let multiplier: CGFloat = (pdfView.displayMode == .twoUp || pdfView.displayMode == .twoUpContinuous) ? 2.0 : 1.0
                        pdfView.scaleFactor = min(5.0, max(0.25, viewWidth / (pageWidth * multiplier)))
                    }
                }
            case .scale(let factor):
                pdfView.autoScales = false
                pdfView.scaleFactor = min(5.0, max(0.25, factor))
            }
            onScaleChanged(pdfView.scaleFactor, true)
        }

        func syncNoteAnnotations(_ notes: [BookNote], on pdfView: InteractivePDFView) {
            var hasher = Hasher()
            hasher.combine(eInk)
            for n in notes where n.type != .bookmark {
                hasher.combine(n.id)
                hasher.combine(n.location)
                hasher.combine(n.type)
                hasher.combine(n.colorHex)
                hasher.combine(n.content)
            }
            let sig = hasher.finalize()
            guard sig != lastNotesSignature else { return }
            lastNotesSignature = sig

            guard let doc = pdfView.document else { return }

            // Remove existing LaPlace-managed PDFAnnotations first
            for pageIdx in 0..<doc.pageCount {
                guard let page = doc.page(at: pageIdx) else { continue }
                for ann in page.annotations where (ann.userName ?? "").hasPrefix(annotationPrefix) {
                    page.removeAnnotation(ann)
                }
            }

            var lookup: [String: BookNote] = [:]

            for note in notes where note.type != .bookmark {
                guard let loc = BookLocation.decode(from: note.location) else { continue }
                let pageIndex = loc.pageIndex ?? loc.chapterIndex
                guard pageIndex >= 0, pageIndex < doc.pageCount,
                      let page = doc.page(at: pageIndex) else { continue }

                let trimmedContent = note.content.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !trimmedContent.isEmpty else { continue }

                // Locate exact selection on the PDF page
                let selection: PDFSelection? = {
                    if let pageString = page.string {
                        let ns = pageString as NSString
                        let start = max(0, min(loc.characterOffset, ns.length))
                        let len = max(1, min((loc.endCharacterOffset ?? (start + trimmedContent.utf16.count)) - start, ns.length - start))
                        if len > 0, let sel = page.selection(for: NSRange(location: start, length: len)),
                           sel.string?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false
                        {
                            return sel
                        }
                    }
                    return doc.findString(trimmedContent, withOptions: [.caseInsensitive]).first {
                        $0.pages.contains(page)
                    }
                }()

                guard let selection else { continue }
                let key = "\(annotationPrefix)\(note.id)"
                lookup[key] = note

                let subtype: PDFAnnotationSubtype = (note.type == .underline || note.type == .wave) ? .underline : .highlight
                let color = annotationColor(hex: note.colorHex, isHighlight: note.type == .highlight)

                for lineSelection in selection.selectionsByLine() {
                    let bounds = lineSelection.bounds(for: page).insetBy(dx: -1, dy: 0)
                    guard bounds.width > 0, bounds.height > 0 else { continue }
                    let ann = PDFAnnotation(bounds: bounds, forType: subtype, withProperties: nil)
                    ann.color = color
                    ann.userName = key
                    ann.contents = note.readerNote
                    page.addAnnotation(ann)
                }
            }

            pdfView.noteLookupByKey = lookup
        }

        /// Soft, translucent annotation colours (muted toward white so text stays crisp).
        private func annotationColor(hex: String, isHighlight: Bool) -> NSColor {
            if eInk {
                return isHighlight ? NSColor(white: 0.0, alpha: 0.16) : NSColor(white: 0.0, alpha: 0.9)
            }
            let base = nsColor(fromHex: hex)
            if isHighlight {
                let softened = base.blended(withFraction: 0.12, of: .white) ?? base
                return softened.withAlphaComponent(0.34)
            }
            return base.withAlphaComponent(0.85)
        }

        private func emitPageChange() {
            guard let pdfView, let doc = pdfView.document, let current = pdfView.currentPage else { return }
            let idx = doc.index(for: current)
            onPageChanged(idx, doc.pageCount)
        }

        private func nsColor(fromHex hex: String) -> NSColor {
            let cleaned = hex.trimmingCharacters(in: CharacterSet.alphanumerics.inverted)
            var value: UInt64 = 0
            Scanner(string: cleaned).scanHexInt64(&value)
            let r = CGFloat((value >> 16) & 0xFF) / 255.0
            let g = CGFloat((value >> 8) & 0xFF) / 255.0
            let b = CGFloat(value & 0xFF) / 255.0
            return NSColor(srgbRed: r, green: g, blue: b, alpha: 1.0)
        }
    }
}
