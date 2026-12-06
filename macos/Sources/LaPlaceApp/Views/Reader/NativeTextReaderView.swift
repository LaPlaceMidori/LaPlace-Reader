import AppKit
import LaPlaceCore
import LaPlaceEngine
import LaPlaceUI
import SwiftUI

// MARK: - Footnote Popover Payload

public struct FootnotePopoverItem: Identifiable, Equatable, Sendable {
    public let id: String
    public let footnoteId: String
    public let text: String

    public init(footnoteId: String, text: String) {
        self.id = "\(footnoteId)-\(UUID().uuidString)"
        self.footnoteId = footnoteId
        self.text = text
    }
}

// MARK: - Reader Layout Manager

/// TextKit 1 layout manager that gives the reading page its designed finish:
/// - block decorations (blockquote card + accent bar, code card with language label, table card, bilingual bar)
/// - highlights as soft rounded "marker" fills that hug the glyphs
/// - underline / wavy notes drawn as rounded strokes in the note colour
///
/// It never changes glyph layout, so pagination (which uses a plain `NSLayoutManager`) stays identical.
final class ReaderLayoutManager: NSLayoutManager {
    /// E-Ink: no fills, only hairline outlines.
    var isMonochrome = false
    /// Vertical CJK layout doesn't get horizontal card decorations.
    var isVertical = false
    var hairlineColor: NSColor = .separatorColor

    // MARK: Block decorations & CSS block boxes

    override func drawBackground(forGlyphRange glyphsToShow: NSRange, at origin: NSPoint) {
        if !isVertical {
            drawCSSBlockBoxes(forGlyphRange: glyphsToShow, origin: origin)
            drawBlockDecorations(forGlyphRange: glyphsToShow, origin: origin)
        }
        super.drawBackground(forGlyphRange: glyphsToShow, at: origin)
    }

    /// Draws native CoreGraphics backgrounds and per-side / uniform borders for EPUB CSS-styled blocks
    /// (e.g. shaded heading boxes, TOC left accent bars, bordered callouts). Iterates per `laplaceBlockIndex`
    /// so consecutive styled items (like TOC rows) render as discrete boxes with crisp spacing.
    private func drawCSSBlockBoxes(forGlyphRange glyphsToShow: NSRange, origin: NSPoint) {
        guard let storage = textStorage, storage.length > 0,
              let container = textContainers.first
        else { return }

        let charRange = characterRange(forGlyphRange: glyphsToShow, actualGlyphRange: nil)
        let full = NSRange(location: 0, length: storage.length)
        var location = charRange.location
        let end = min(storage.length, NSMaxRange(charRange))

        while location < end {
            var effective = NSRange(location: 0, length: 0)
            let blockIdx = storage.attribute(.laplaceBlockIndex, at: location, longestEffectiveRange: &effective, in: full) as? Int
            defer { location = max(location + 1, NSMaxRange(effective)) }
            guard blockIdx != nil, effective.length > 0 else { continue }

            let attrs = storage.attributes(at: effective.location, effectiveRange: nil)
            // Skip blocks already painted by semantic decorations (quote/code/table/bar).
            if attrs[.laplaceBlockDecoration] != nil { continue }

            let bgHex = attrs[.laplaceBlockBackgroundHex] as? String
            let leftHex = attrs[.laplaceBlockBorderLeftHex] as? String
            let leftW = (attrs[.laplaceBlockBorderLeftWidth] as? CGFloat) ?? 0
            let rightHex = attrs[.laplaceBlockBorderRightHex] as? String
            let rightW = (attrs[.laplaceBlockBorderRightWidth] as? CGFloat) ?? 0
            let topHex = attrs[.laplaceBlockBorderTopHex] as? String
            let topW = (attrs[.laplaceBlockBorderTopWidth] as? CGFloat) ?? 0
            let bottomHex = attrs[.laplaceBlockBorderBottomHex] as? String
            let bottomW = (attrs[.laplaceBlockBorderBottomWidth] as? CGFloat) ?? 0
            let uniHex = attrs[.laplaceBlockBorderHex] as? String
            let uniW = (attrs[.laplaceBlockBorderWidth] as? CGFloat) ?? 0

            let hasAnyBox = (bgHex != nil) || leftW > 0 || rightW > 0 || topW > 0 || bottomW > 0 || uniW > 0
            guard hasAnyBox else { continue }

            let visibleContainerGlyphs = self.glyphRange(for: container)
            let rawGlyphRange = self.glyphRange(forCharacterRange: effective, actualCharacterRange: nil)
            let glyphRange = NSIntersectionRange(rawGlyphRange, visibleContainerGlyphs)
            guard glyphRange.length > 0 else { continue }

            var lineEntries: [(line: CGRect, used: CGRect, glyphRange: NSRange)] = []
            enumerateLineFragments(forGlyphRange: glyphRange) { rect, usedRect, textContainer, lineGlyphRange, _ in
                guard textContainer === container else { return }
                lineEntries.append((rect, usedRect, lineGlyphRange))
            }
            guard let firstEntry = lineEntries.first, let lastEntry = lineEntries.last else { continue }
            let first = firstEntry.line
            let last = lastEntry.line

            let pad = (attrs[.laplaceBlockPadding] as? NSEdgeInsets)
                ?? NSEdgeInsets(top: 0, left: 0, bottom: 0, right: 0)
            let pStyle = attrs[.paragraphStyle] as? NSParagraphStyle

            let contentWidth = min(container.size.width, 4_000)
            let effLeftW = leftW > 0 ? leftW : uniW
            let effRightW = rightW > 0 ? rightW : uniW
            let headIndent = pStyle?.headIndent ?? 0
            let tailIndent = pStyle?.tailIndent ?? 0
            let boxLeft = max(0, headIndent - pad.left - effLeftW)
            let marginRight = tailIndent < 0 ? max(0, -tailIndent - pad.right - effRightW) : 0
            let boxWidth = max(24, contentWidth - boxLeft - marginRight)

            // Compute optical glyph ink bounds from actual line baselines so heading boxes
            // sit visually centered vertically even on block 0 where TextKit ignores paragraphSpacingBefore.
            let firstFont = attrs[.font] as? NSFont
            let firstPt = firstFont?.pointSize ?? 18
            let firstBaselineY = first.minY + (firstEntry.glyphRange.length > 0
                ? self.location(forGlyphAt: firstEntry.glyphRange.location).y
                : (firstFont?.ascender ?? firstPt * 0.85))
            let lastCharIdx = lastEntry.glyphRange.length > 0
                ? min(storage.length - 1, characterIndexForGlyph(at: lastEntry.glyphRange.location))
                : effective.location
            let lastFont = (storage.attribute(.font, at: lastCharIdx, effectiveRange: nil) as? NSFont) ?? firstFont
            let lastPt = lastFont?.pointSize ?? firstPt
            let lastBaselineY = last.minY + (lastEntry.glyphRange.length > 0
                ? self.location(forGlyphAt: lastEntry.glyphRange.location).y
                : (lastFont?.ascender ?? lastPt * 0.85))

            let visualAscent = min(firstFont?.ascender ?? firstPt * 0.85, max(firstFont?.capHeight ?? firstPt * 0.72, firstPt * 0.80))
            let visualDescent = min(abs(lastFont?.descender ?? lastPt * 0.22), lastPt * 0.22)

            let inkTop = firstBaselineY - visualAscent
            let inkBottom = max(inkTop + 4, lastBaselineY + visualDescent)

            let minAllowedTop: CGFloat = (first.minY == 0 && origin.y > 8)
                ? max(-origin.y + 8, -min(12, pad.top * 0.6))
                : first.minY
            let boxTop = max(minAllowedTop, inkTop - pad.top)
            let boxBottom = min(last.maxY - 1, inkBottom + pad.bottom)
            let boxRect = CGRect(
                x: origin.x + boxLeft,
                y: origin.y + boxTop,
                width: boxWidth,
                height: max(12, boxBottom - boxTop)
            )

            let isAsymmetricBar = (leftW > 0 && topW == 0 && bottomW == 0)
            let cornerRadius: CGFloat = isAsymmetricBar ? 0 : (bgHex != nil || uniW > 0 ? 4 : 0)

            // 1. Background fill (omitted in E-Ink monochrome unless pure outline)
            if let bgHex, !isMonochrome, let bgColor = CodeSyntaxHighlighter.nsColor(hex: bgHex) {
                bgColor.setFill()
                if cornerRadius > 0 {
                    NSBezierPath(roundedRect: boxRect, xRadius: cornerRadius, yRadius: cornerRadius).fill()
                } else {
                    boxRect.fill()
                }
            } else if bgHex != nil, isMonochrome, uniW == 0, leftW == 0 {
                // In E-Ink mode, give borderless shaded boxes a clean hairline outline.
                hairlineColor.setStroke()
                let outline = NSBezierPath(roundedRect: boxRect.insetBy(dx: 0.5, dy: 0.5), xRadius: 2, yRadius: 2)
                outline.lineWidth = 0.75
                outline.stroke()
            }

            // 2. Uniform 4-sided border (when no explicit per-side overrides differ)
            let hasUniformOnly = uniW > 0
                && (leftW == 0 || leftW == uniW)
                && (rightW == 0 || rightW == uniW)
                && (topW == 0 || topW == uniW)
                && (bottomW == 0 || bottomW == uniW)
                && (leftHex == nil || leftHex == uniHex)
                && (rightHex == nil || rightHex == uniHex)
                && (topHex == nil || topHex == uniHex)
                && (bottomHex == nil || bottomHex == uniHex)

            if hasUniformOnly {
                let borderColor = isMonochrome
                    ? hairlineColor
                    : (uniHex.flatMap(CodeSyntaxHighlighter.nsColor(hex:)) ?? hairlineColor)
                borderColor.setStroke()
                let inset = uniW / 2
                let path = NSBezierPath(
                    roundedRect: boxRect.insetBy(dx: inset, dy: inset),
                    xRadius: cornerRadius,
                    yRadius: cornerRadius
                )
                path.lineWidth = uniW
                path.stroke()
            } else {
                // 3. Individual borders (left accent bar, right rule, top/bottom rules)
                if leftW > 0 {
                    let color = isMonochrome
                        ? NSColor.black.withAlphaComponent(0.75)
                        : (leftHex.flatMap(CodeSyntaxHighlighter.nsColor(hex:)) ?? hairlineColor)
                    color.setFill()
                    let barRect = CGRect(x: boxRect.minX, y: boxRect.minY, width: leftW, height: boxRect.height)
                    if leftW <= 4 && bgHex == nil && rightW == 0 && topW == 0 && bottomW == 0 {
                        NSBezierPath(roundedRect: barRect, xRadius: leftW / 2, yRadius: leftW / 2).fill()
                    } else {
                        barRect.fill()
                    }
                }
                if rightW > 0 {
                    let color = isMonochrome
                        ? hairlineColor
                        : (rightHex.flatMap(CodeSyntaxHighlighter.nsColor(hex:)) ?? hairlineColor)
                    color.setFill()
                    if rightW >= 4 && leftW >= 10 && topW == 0 && bottomW == 0 {
                        let stripeW = max(1.25, floor(rightW * 0.30 * 2) / 2)
                        CGRect(x: boxRect.maxX - rightW, y: boxRect.minY, width: stripeW, height: boxRect.height).fill()
                        CGRect(x: boxRect.maxX - stripeW, y: boxRect.minY, width: stripeW, height: boxRect.height).fill()
                    } else {
                        CGRect(x: boxRect.maxX - rightW, y: boxRect.minY, width: rightW, height: boxRect.height).fill()
                    }
                }
                if topW > 0 {
                    let color = isMonochrome
                        ? hairlineColor
                        : (topHex.flatMap(CodeSyntaxHighlighter.nsColor(hex:)) ?? hairlineColor)
                    color.setFill()
                    CGRect(x: boxRect.minX, y: boxRect.minY, width: boxRect.width, height: topW).fill()
                }
                if bottomW > 0 {
                    let color = isMonochrome
                        ? hairlineColor
                        : (bottomHex.flatMap(CodeSyntaxHighlighter.nsColor(hex:)) ?? hairlineColor)
                    color.setFill()
                    CGRect(x: boxRect.minX, y: boxRect.maxY - bottomW, width: boxRect.width, height: bottomW).fill()
                }
            }
        }
    }

    private func drawBlockDecorations(forGlyphRange glyphsToShow: NSRange, origin: NSPoint) {
        guard let storage = textStorage, storage.length > 0,
              let container = textContainers.first
        else { return }

        let charRange = characterRange(forGlyphRange: glyphsToShow, actualGlyphRange: nil)
        let full = NSRange(location: 0, length: storage.length)
        var location = charRange.location
        let end = min(storage.length, NSMaxRange(charRange))

        while location < end {
            var effective = NSRange(location: 0, length: 0)
            let kind = storage.attribute(.laplaceBlockDecoration, at: location, longestEffectiveRange: &effective, in: full) as? String
            defer { location = max(location + 1, NSMaxRange(effective)) }
            guard let kind else { continue }

            let visibleContainerGlyphs = self.glyphRange(for: container)
            let rawGlyphRange = self.glyphRange(forCharacterRange: effective, actualCharacterRange: nil)
            let glyphRange = NSIntersectionRange(rawGlyphRange, visibleContainerGlyphs)
            guard glyphRange.length > 0 else { continue }

            var linePairs: [(line: CGRect, used: CGRect)] = []
            enumerateLineFragments(forGlyphRange: glyphRange) { rect, usedRect, textContainer, _, _ in
                guard textContainer === container else { return }
                linePairs.append((rect, usedRect))
            }
            guard let firstPair = linePairs.first, let lastPair = linePairs.last else { continue }
            let lineRects = linePairs.map(\.used)
            let firstUsed = firstPair.used
            let lastUsed = lastPair.used

            let fill = storage.attribute(.laplaceDecorationFill, at: effective.location, effectiveRange: nil) as? NSColor
            let accent = storage.attribute(.laplaceDecorationAccent, at: effective.location, effectiveRange: nil) as? NSColor
            let label = storage.attribute(.laplaceDecorationLabel, at: effective.location, effectiveRange: nil) as? String

            let width = min(container.size.width, 4_000)
            let firstFont = storage.attribute(.font, at: effective.location, effectiveRange: nil) as? NSFont
            let naturalLineHeight = (firstFont?.ascender ?? 14) - (firstFont?.descender ?? -4) + (firstFont?.leading ?? 0)
            let opticalTopShift = max(0, firstUsed.height - naturalLineHeight) * 0.48
            let top = firstUsed.minY
            let textTop = top + opticalTopShift
            let bottom = max(textTop + 4, lastUsed.maxY)

            switch kind {
            case "quote":
                let rect = CGRect(x: origin.x, y: origin.y + textTop - 10, width: width, height: (bottom - textTop) + 20)
                drawCard(rect, radius: 10, fill: fill, stroke: nil)
                let bar = CGRect(x: rect.minX + 1, y: rect.minY + 8, width: 3, height: max(6, rect.height - 16))
                (accent ?? hairlineColor).setFill()
                NSBezierPath(roundedRect: bar, xRadius: 1.5, yRadius: 1.5).fill()

            case "bar":
                let bar = CGRect(x: origin.x + 1, y: origin.y + textTop + 2, width: 2.5, height: max(6, bottom - textTop - 4))
                (accent ?? hairlineColor).setFill()
                NSBezierPath(roundedRect: bar, xRadius: 1.25, yRadius: 1.25).fill()

            case "code":
                let headerHeight: CGFloat = 30
                let rect = CGRect(x: origin.x, y: origin.y + top - headerHeight, width: width, height: max(headerHeight + 24, bottom - top + headerHeight + 14))
                drawCard(rect, radius: 12, fill: fill, stroke: hairlineColor)
                // Header: language label + hairline
                let headerRect = CGRect(x: rect.minX, y: rect.minY, width: rect.width, height: headerHeight)
                let hairline = CGRect(x: rect.minX + 14, y: headerRect.maxY - 0.5, width: rect.width - 28, height: 0.5)
                hairlineColor.setFill()
                hairline.fill()
                if let label, !label.isEmpty {
                    let attrs: [NSAttributedString.Key: Any] = [
                        .font: NSFont.monospacedSystemFont(ofSize: 11, weight: .medium),
                        .foregroundColor: (accent ?? NSColor.secondaryLabelColor).withAlphaComponent(0.85),
                        .kern: 0.9
                    ]
                    let str = NSAttributedString(string: label, attributes: attrs)
                    let size = str.size()
                    str.draw(at: NSPoint(x: rect.minX + 18, y: headerRect.midY - size.height / 2))
                }
                // Three quiet dots on the right, like a window chrome hint.
                let dotColor = (accent ?? NSColor.secondaryLabelColor).withAlphaComponent(0.28)
                dotColor.setFill()
                for i in 0..<3 {
                    let dot = CGRect(x: rect.maxX - 22 - CGFloat(i) * 12, y: headerRect.midY - 3, width: 6, height: 6)
                    NSBezierPath(ovalIn: dot).fill()
                }

            case "table", "table-header":
                let rect = CGRect(x: origin.x, y: origin.y + top - 12, width: width, height: max(28, bottom - top + 20))
                drawCard(rect, radius: 12, fill: fill, stroke: hairlineColor)
                // Row separators
                (accent ?? hairlineColor).withAlphaComponent(0.35).setFill()
                for (idx, line) in lineRects.enumerated() where idx < lineRects.count - 1 {
                    if kind == "table" && idx > 0 && !isMonochrome { continue }
                    let y = origin.y + line.maxY + 3
                    CGRect(x: rect.minX + 14, y: y, width: rect.width - 28, height: kind == "table-header" && idx == 0 ? 1 : 0.5).fill()
                }

            default:
                break
            }
        }
    }

    private func drawCard(_ rect: CGRect, radius: CGFloat, fill: NSColor?, stroke: NSColor?) {
        let path = NSBezierPath(roundedRect: rect.insetBy(dx: 0.25, dy: 0.25), xRadius: radius, yRadius: radius)
        if isMonochrome {
            hairlineColor.setStroke()
            path.lineWidth = 0.75
            path.stroke()
            return
        }
        if let fill {
            fill.setFill()
            path.fill()
        }
        if let stroke {
            stroke.setStroke()
            path.lineWidth = 0.5
            path.stroke()
        }
    }

    // MARK: Highlights (soft, rounded, glyph-hugging)

    override func fillBackgroundRectArray(
        _ rectArray: UnsafePointer<NSRect>,
        count rectCount: Int,
        forCharacterRange charRange: NSRange,
        color: NSColor
    ) {
        guard rectCount > 0, let storage = textStorage, charRange.location < storage.length else {
            super.fillBackgroundRectArray(rectArray, count: rectCount, forCharacterRange: charRange, color: color)
            return
        }
        let font = storage.attribute(.font, at: charRange.location, effectiveRange: nil) as? NSFont
        let pointSize = font?.pointSize ?? 16
        let isInlineCode = (font?.isFixedPitch ?? false)
        let radius: CGFloat = isInlineCode ? 4 : min(5, pointSize * 0.28)

        color.setFill()
        for index in 0..<rectCount {
            var rect = rectArray[index]
            guard rect.width > 0, rect.height > 0 else { continue }

            // Hug the glyphs: bottom aligned (leading is added above the text for lineHeightMultiple).
            let desired = pointSize * (isInlineCode ? 1.34 : 1.5)
            if rect.height > desired {
                let delta = rect.height - desired
                rect.origin.y += delta * 0.88
                rect.size.height = desired
            }
            // Slightly extend the ends for a marker feel, but keep neighbours from overlapping.
            rect = rect.insetBy(dx: -1.5, dy: 0)
            NSBezierPath(roundedRect: rect, xRadius: radius, yRadius: radius).fill()
        }
    }

    // MARK: Underlines & waves for notes

    override func drawUnderline(
        forGlyphRange glyphRange: NSRange,
        underlineType underlineVal: NSUnderlineStyle,
        baselineOffset: CGFloat,
        lineFragmentRect lineRect: CGRect,
        lineFragmentGlyphRange lineGlyphRange: NSRange,
        containerOrigin: CGPoint
    ) {
        guard let storage = textStorage, glyphRange.length > 0 else {
            super.drawUnderline(forGlyphRange: glyphRange, underlineType: underlineVal, baselineOffset: baselineOffset,
                                lineFragmentRect: lineRect, lineFragmentGlyphRange: lineGlyphRange, containerOrigin: containerOrigin)
            return
        }
        let charIndex = characterIndexForGlyph(at: glyphRange.location)
        guard charIndex < storage.length,
              storage.attribute(.laplaceNoteId, at: charIndex, effectiveRange: nil) != nil
        else {
            super.drawUnderline(forGlyphRange: glyphRange, underlineType: underlineVal, baselineOffset: baselineOffset,
                                lineFragmentRect: lineRect, lineFragmentGlyphRange: lineGlyphRange, containerOrigin: containerOrigin)
            return
        }

        let color = (storage.attribute(.underlineColor, at: charIndex, effectiveRange: nil) as? NSColor) ?? NSColor.systemYellow
        let isWave = underlineVal.contains(.patternDot)
        let font = storage.attribute(.font, at: charIndex, effectiveRange: nil) as? NSFont
        let descender = abs(font?.descender ?? 4)

        let glyphLocation = location(forGlyphAt: glyphRange.location)
        let baselineY = containerOrigin.y + lineRect.minY + glyphLocation.y + baselineOffset

        guard let container = textContainer(forGlyphAt: glyphRange.location, effectiveRange: nil) else { return }
        let bounds = boundingRect(forGlyphRange: glyphRange, in: container)
        let minX = containerOrigin.x + bounds.minX + 0.5
        let maxX = containerOrigin.x + bounds.maxX - 0.5
        guard maxX > minX else { return }

        let y = baselineY + min(descender * 0.55, 4) + 1.5

        if isWave {
            let amplitude: CGFloat = 1.6
            let wavelength: CGFloat = 7
            let path = NSBezierPath()
            path.lineCapStyle = .round
            path.lineJoinStyle = .round
            path.lineWidth = 1.5
            var x = minX
            path.move(to: NSPoint(x: x, y: y))
            while x < maxX {
                let nextX = min(maxX, x + wavelength / 2)
                let direction: CGFloat = (Int(((x - minX) / (wavelength / 2)).rounded()) % 2 == 0) ? 1 : -1
                let mid = (x + nextX) / 2
                path.curve(
                    to: NSPoint(x: nextX, y: y),
                    controlPoint1: NSPoint(x: mid - (nextX - x) * 0.18, y: y + amplitude * 1.35 * direction),
                    controlPoint2: NSPoint(x: mid + (nextX - x) * 0.18, y: y + amplitude * 1.35 * direction)
                )
                x = nextX
            }
            color.withAlphaComponent(0.95).setStroke()
            path.stroke()
        } else {
            let rect = CGRect(x: minX, y: y - 0.5, width: maxX - minX, height: 2)
            color.withAlphaComponent(0.92).setFill()
            NSBezierPath(roundedRect: rect, xRadius: 1, yRadius: 1).fill()
        }
    }
}

// MARK: - Custom Interactive AppKit NSTextView

final class ReaderNSTextView: NSTextView {
    var chapterIndex: Int = 0
    var chapterTitle: String = ""
    var characterBaseOffset: Int = 0
    var visibleCharacterLimit: Int? = nil
    var isPaginated: Bool = false
    var stageColumnOffsetX: CGFloat = 0
    var stageWidth: CGFloat = 0
    var activeTTSLocalRange: NSRange?
    var inlineImages: [InlineImageItem] = []
    var footnotes: [String: String] = [:]

    var onSelectionFinished: ((ReaderTextSelection?) -> Void)?
    var onNoteClicked: ((Int64, CGRect) -> Void)?
    var onImageClicked: ((InlineImageItem) -> Void)?
    var onFootnoteClicked: ((String, String, CGRect) -> Void)?
    var onLinkClicked: ((String) -> Void)?
    var onTTSSentenceClicked: (() -> Void)?
    var onPageNavigate: ((Int) -> Void)? // -1 prev, +1 next
    var onCanvasClick: ((CGFloat) -> Void)? // normalized X across reader stage [0, 1]

    private var mouseDownLocation: NSPoint = .zero
    private var hadSelectionBeforeMouseDown: Bool = false
    private var lastClickCount: Int = 1
    private var handledLinkInSuper: Bool = false
    private var handledClickInMouseDown: Bool = false
    private var hoverTrackingArea: NSTrackingArea?

    override func updateTrackingAreas() {
        super.updateTrackingAreas()
        if let hoverTrackingArea {
            removeTrackingArea(hoverTrackingArea)
        }
        let area = NSTrackingArea(
            rect: bounds,
            options: [.mouseMoved, .activeInKeyWindow, .inVisibleRect],
            owner: self,
            userInfo: nil
        )
        addTrackingArea(area)
        hoverTrackingArea = area
    }

    override func mouseDown(with event: NSEvent) {
        mouseDownLocation = convert(event.locationInWindow, from: nil)
        hadSelectionBeforeMouseDown = (selectedRange().length > 0)
        lastClickCount = event.clickCount
        handledLinkInSuper = false
        handledClickInMouseDown = false
        super.mouseDown(with: event)

        // AppKit NSTextView runs a modal selection tracking loop inside super.mouseDown(with:)
        // that consumes .leftMouseUp, so mouseUp(with:) is rarely called. Complete click and
        // selection handling immediately after super.mouseDown returns.
        let endEvent = NSApp.currentEvent ?? event
        let endWindowPoint: NSPoint
        if endEvent.window === window {
            endWindowPoint = endEvent.locationInWindow
        } else if let window {
            endWindowPoint = window.mouseLocationOutsideOfEventStream
        } else {
            endWindowPoint = event.locationInWindow
        }
        handledClickInMouseDown = true
        handlePointerInteractionCompletion(at: convert(endWindowPoint, from: nil))
    }

    override func clicked(onLink link: Any, at charIndex: Int) {
        handledLinkInSuper = true
        onSelectionFinished?(nil)
        if let url = link as? URL {
            onLinkClicked?(url.absoluteString)
        } else if let str = link as? String {
            onLinkClicked?(str)
        }
    }

    override func selectionRange(forProposedRange proposedCharRange: NSRange, granularity: NSSelectionGranularity) -> NSRange {
        let result = super.selectionRange(forProposedRange: proposedCharRange, granularity: granularity)
        guard let limit = visibleCharacterLimit else { return result }
        let clampedStart = min(result.location, limit)
        let clampedEnd = min(NSMaxRange(result), limit)
        return NSRange(location: clampedStart, length: max(0, clampedEnd - clampedStart))
    }

    override func selectAll(_ sender: Any?) {
        guard let limit = visibleCharacterLimit, let storage = textStorage else {
            super.selectAll(sender)
            return
        }
        setSelectedRange(NSRange(location: 0, length: min(limit, storage.length)))
    }

    override func mouseMoved(with event: NSEvent) {
        let point = convert(event.locationInWindow, from: nil)
        if isInteractiveCharacter(at: point) {
            NSCursor.pointingHand.set()
            return
        }
        super.mouseMoved(with: event)
    }

    override func mouseUp(with event: NSEvent) {
        super.mouseUp(with: event)
        if handledClickInMouseDown {
            handledClickInMouseDown = false
            return
        }
        let upPoint = convert(event.locationInWindow, from: nil)
        handlePointerInteractionCompletion(at: upPoint)
    }

    private func handlePointerInteractionCompletion(at upPoint: NSPoint) {
        if handledLinkInSuper {
            handledLinkInSuper = false
            return
        }

        let moved = hypot(upPoint.x - mouseDownLocation.x, upPoint.y - mouseDownLocation.y)
        let selected = selectedRange()

        // 1. User dragged to select a range of text
        if selected.length > 0 {
            emitCurrentSelection(range: selected)
            return
        }

        // 2. User clicked without dragging: inspect attributed string at clicked character
        if moved < 5.0 {
            if let storage = textStorage, storage.length > 0 {
                if let charIdx = interactiveCharacterIndex(at: upPoint, in: storage) {
                    let attrs = storage.attributes(at: charIdx, effectiveRange: nil)

                    // Inline image click -> open native ImageLightboxView
                    if let imgIndex = attrs[.laplaceImageIndex] as? Int,
                       let imageItem = inlineImages.first(where: { $0.index == imgIndex })
                    {
                        onSelectionFinished?(nil)
                        onImageClicked?(imageItem)
                        return
                    }

                    // Footnote click -> open native footnote popover
                    if let fnId = attrs[.laplaceFootnoteId] as? String {
                        let fnText = (attrs[.laplaceFootnoteText] as? String)
                            ?? footnotes[fnId]
                            ?? "脚注 [\(fnId)]"
                        let rect = screenRect(forCharacterRange: NSRange(location: charIdx, length: 1))
                        onSelectionFinished?(nil)
                        onFootnoteClicked?(fnId, fnText, rect)
                        return
                    }

                    // Existing highlight/underline/wave note click -> open edit popover
                    if let noteId = attrs[.laplaceNoteId] as? Int64 {
                        let rect = screenRect(forCharacterRange: NSRange(location: charIdx, length: 1))
                        onSelectionFinished?(nil)
                        onNoteClicked?(noteId, rect)
                        return
                    }

                    // Active TTS sentence click -> toggle pause/resume (solves Anx #794 natively)
                    if let ttsRange = activeTTSLocalRange, NSLocationInRange(charIdx, ttsRange) {
                        onSelectionFinished?(nil)
                        onTTSSentenceClicked?()
                        return
                    }

                    // Internal EPUB/book hyperlink click (no forced macOS blue link styling)
                    if let internalHref = attrs[.laplaceInternalHref] as? String, !internalHref.isEmpty {
                        onSelectionFinished?(nil)
                        onLinkClicked?(internalHref)
                        return
                    }

                    // External hyperlink click
                    if let link = attrs[.link] {
                        if let url = link as? URL {
                            onLinkClicked?(url.absoluteString)
                            return
                        } else if let str = link as? String {
                            onLinkClicked?(str)
                            return
                        }
                    }
                }
            }

            if hadSelectionBeforeMouseDown {
                hadSelectionBeforeMouseDown = false
                onSelectionFinished?(nil)
                return
            }

            if lastClickCount == 1, let onCanvasClick {
                let normalizedX: CGFloat
                if stageWidth > 1 {
                    let localX = enclosingScrollView?.convert(upPoint, from: self).x ?? upPoint.x
                    normalizedX = min(1.0, max(0.0, (stageColumnOffsetX + localX) / stageWidth))
                } else {
                    let winX = convert(upPoint, to: nil).x
                    let winW = max(1.0, window?.contentView?.bounds.width ?? bounds.width)
                    normalizedX = min(1.0, max(0.0, winX / winW))
                }
                onCanvasClick(normalizedX)
            } else {
                onSelectionFinished?(nil)
            }
        }
    }

    /// Resolves the character index hit by `point`, handling both direct glyph hits (including 1-char links)
    /// and full-width block-link rows (e.g. CSS `a { display: block }` EPUB TOC items).
    private func interactiveCharacterIndex(at point: NSPoint, in storage: NSTextStorage) -> Int? {
        guard let lm = layoutManager, let tc = textContainer, lm.numberOfGlyphs > 0 else {
            let idx = characterIndexForInsertion(at: point)
            let maxLen = min(storage.length, visibleCharacterLimit ?? storage.length)
            return (idx >= 0 && idx < maxLen) ? idx : nil
        }

        let maxVisibleLength = min(storage.length, visibleCharacterLimit ?? storage.length)
        let tcPoint = NSPoint(x: point.x - textContainerOrigin.x, y: point.y - textContainerOrigin.y)
        var fraction: CGFloat = 0
        let glyphIdx = lm.glyphIndex(for: tcPoint, in: tc, fractionOfDistanceThroughGlyph: &fraction)
        guard glyphIdx < lm.numberOfGlyphs else { return nil }

        var lineGlyphRange = NSRange(location: 0, length: 0)
        let lineRect = lm.lineFragmentRect(forGlyphAt: glyphIdx, effectiveRange: &lineGlyphRange)
        let usedRect = lm.lineFragmentUsedRect(forGlyphAt: glyphIdx, effectiveRange: nil)

        // Direct glyph hit inside the line's used glyph bounds (with small horizontal tolerance for 1-char links)
        if usedRect.insetBy(dx: -6, dy: -2).contains(tcPoint) {
            var charIdx = lm.characterIndexForGlyph(at: glyphIdx)
            if charIdx >= maxVisibleLength { return nil }
            // Avoid landing on trailing newline when clicking near the end of a short link like "序"
            let ns = storage.string as NSString
            if charIdx > 0, ns.character(at: charIdx) == 10 {
                let prev = charIdx - 1
                if prev >= 0, lm.lineFragmentRect(forGlyphAt: lm.glyphIndexForCharacter(at: prev), effectiveRange: nil) == lineRect {
                    charIdx = prev
                }
            }
            return charIdx
        }

        // Full-row hit for block-level internal links (e.g. EPUB TOC rows spanning the column width)
        if lineRect.contains(tcPoint), lineGlyphRange.length > 0 {
            let lineCharRange = lm.characterRange(forGlyphRange: lineGlyphRange, actualGlyphRange: nil)
            if lineCharRange.location >= 0, lineCharRange.location < maxVisibleLength,
               storage.attribute(.laplaceInternalHref, at: lineCharRange.location, effectiveRange: nil) != nil
            {
                return lineCharRange.location
            }
        }

        return nil
    }

    private func isInteractiveCharacter(at point: NSPoint) -> Bool {
        guard let storage = textStorage, storage.length > 0,
              let charIdx = interactiveCharacterIndex(at: point, in: storage)
        else { return false }

        let attrs = storage.attributes(at: charIdx, effectiveRange: nil)
        return attrs[.laplaceInternalHref] != nil
            || attrs[.link] != nil
            || attrs[.laplaceFootnoteId] != nil
            || attrs[.laplaceImageIndex] != nil
            || attrs[.laplaceNoteId] != nil
    }

    override func keyDown(with event: NSEvent) {
        // Esc clears active text selection first; otherwise forward so ReaderWindowView dismisses footnote/chrome
        if event.keyCode == 53 {
            if selectedRange().length > 0 {
                setSelectedRange(NSRange(location: 0, length: 0))
                onSelectionFinished?(nil)
                return
            }
            super.keyDown(with: event)
            return
        }

        // If text is currently selected, arrow keys clear selection first (Anx #966)
        if selectedRange().length > 0 && [123, 124, 125, 126].contains(event.keyCode) {
            setSelectedRange(NSRange(location: selectedRange().location, length: 0))
            onSelectionFinished?(nil)
            return
        }

        let isVertical = layoutOrientation == .vertical
        switch event.keyCode {
        case 123: // Left arrow
            onPageNavigate?(isVertical ? 1 : -1)
        case 124: // Right arrow
            onPageNavigate?(isVertical ? -1 : 1)
        case 126: // Up arrow
            if isPaginated {
                onPageNavigate?(-1)
            } else {
                super.keyDown(with: event)
            }
        case 125: // Down arrow
            if isPaginated {
                onPageNavigate?(1)
            } else {
                super.keyDown(with: event)
            }
        case 49: // Space
            if event.modifierFlags.contains(.shift) {
                onPageNavigate?(-1)
            } else {
                onPageNavigate?(1)
            }
        case 116: // Page Up
            onPageNavigate?(-1)
        case 121: // Page Down
            onPageNavigate?(1)
        default:
            super.keyDown(with: event)
        }
    }

    private func emitCurrentSelection(range rawRange: NSRange) {
        guard let storage = textStorage,
              rawRange.location != NSNotFound
        else {
            onSelectionFinished?(nil)
            return
        }

        let maxVisibleLength = min(storage.length, visibleCharacterLimit ?? storage.length)
        let clampedStart = min(rawRange.location, maxVisibleLength)
        let clampedEnd = min(NSMaxRange(rawRange), maxVisibleLength)
        let range = NSRange(location: clampedStart, length: max(0, clampedEnd - clampedStart))
        guard range.length > 0 else {
            onSelectionFinished?(nil)
            return
        }

        let fullNS = storage.string as NSString
        let selectedText = fullNS.substring(with: range).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !selectedText.isEmpty else {
            onSelectionFinished?(nil)
            return
        }

        let ctxStart = max(0, range.location - 90)
        let ctxEnd = min(fullNS.length, NSMaxRange(range) + 90)
        let contextText = fullNS.substring(with: NSRange(location: ctxStart, length: max(0, ctxEnd - ctxStart)))

        let absStart = characterBaseOffset + range.location
        let absEnd = absStart + range.length
        let location = BookLocation(
            chapterIndex: chapterIndex,
            characterOffset: absStart,
            endCharacterOffset: absEnd
        )

        let screenRect = screenRect(forCharacterRange: range)
        onSelectionFinished?(
            ReaderTextSelection(
                text: selectedText,
                contextText: contextText,
                location: location,
                chapterTitle: chapterTitle,
                screenRect: screenRect
            )
        )
    }

    func screenRect(forCharacterRange range: NSRange) -> CGRect {
        guard let lm = layoutManager, let tc = textContainer else {
            return window?.convertToScreen(convert(bounds, to: nil)) ?? bounds
        }
        let maxLen = min(textStorage?.length ?? 0, visibleCharacterLimit ?? (textStorage?.length ?? 0))
        let clampedStart = min(range.location, maxLen)
        let clampedEnd = min(NSMaxRange(range), maxLen)
        let safeRange = NSRange(location: clampedStart, length: max(0, clampedEnd - clampedStart))
        let glyphRange = lm.glyphRange(forCharacterRange: safeRange, actualCharacterRange: nil)
        var rect = lm.boundingRect(forGlyphRange: glyphRange, in: tc)
        rect.origin.x += textContainerOrigin.x
        rect.origin.y += textContainerOrigin.y
        let windowRect = convert(rect, to: nil)
        return window?.convertToScreen(windowRect) ?? windowRect
    }
}

// MARK: - Self-Sizing Scroll View for Scroll & Fixed-Page Columns

/// Keeps the embedded `ReaderNSTextView` frame and `NSTextContainer` size strictly synced with
/// `contentView.bounds` across window resizes, paginated fixed-frame spreads, and vertical CJK layouts.
private final class ReaderTextScrollView: NSScrollView {
    var isScrollableMode: Bool = true
    var isVerticalCJKMode: Bool = false
    var horizontalInsetValue: CGFloat = 0
    var verticalInsetValue: CGFloat = 0
    var exactColumnSize: CGSize? = nil
    var hasOverflowTail: Bool = false
    private var overflowContainer: NSTextContainer?

    override func layout() {
        super.layout()
        syncDocumentViewGeometry()
    }

    private func removeOverflowContainers(from layoutManager: NSLayoutManager?) {
        guard let lm = layoutManager else { return }
        while lm.textContainers.count > 1 {
            lm.removeTextContainer(at: lm.textContainers.count - 1)
        }
        overflowContainer = nil
    }

    func syncDocumentViewGeometry() {
        guard let textView = documentView as? ReaderNSTextView else { return }
        let clipSize = contentView.bounds.size
        guard clipSize.width > 1, clipSize.height > 1 else { return }

        let inset = NSSize(width: horizontalInsetValue, height: verticalInsetValue)
        let insetChanged = textView.textContainerInset != inset
        if insetChanged {
            textView.textContainerInset = inset
        }

        if isVerticalCJKMode {
            removeOverflowContainers(from: textView.layoutManager)
            textView.isHorizontallyResizable = isScrollableMode
            textView.isVerticallyResizable = false
            textView.minSize = NSSize(width: clipSize.width, height: clipSize.height)
            textView.maxSize = NSSize(
                width: isScrollableMode ? CGFloat.greatestFiniteMagnitude : clipSize.width,
                height: clipSize.height
            )
            textView.textContainer?.widthTracksTextView = false
            textView.textContainer?.heightTracksTextView = true
            let containerW = isScrollableMode
                ? CGFloat.greatestFiniteMagnitude
                : max(40, clipSize.width - horizontalInsetValue * 2)
            let containerH = max(40, clipSize.height - verticalInsetValue * 2)
            let targetContainer = NSSize(width: containerW, height: containerH)
            if textView.textContainer?.containerSize != targetContainer {
                textView.textContainer?.containerSize = targetContainer
            }

            if !isScrollableMode {
                if textView.frame.size != clipSize {
                    textView.frame = NSRect(origin: .zero, size: clipSize)
                }
            } else if abs(textView.frame.height - clipSize.height) > 0.5 || textView.frame.width < clipSize.width {
                textView.frame = NSRect(
                    origin: .zero,
                    size: NSSize(width: max(textView.frame.width, clipSize.width), height: clipSize.height)
                )
                textView.sizeToFit()
            }
        } else if isScrollableMode {
            removeOverflowContainers(from: textView.layoutManager)
            textView.isVerticallyResizable = true
            textView.isHorizontallyResizable = false
            textView.minSize = NSSize(width: clipSize.width, height: clipSize.height)
            textView.maxSize = NSSize(width: clipSize.width, height: CGFloat.greatestFiniteMagnitude)
            textView.textContainer?.widthTracksTextView = true
            textView.textContainer?.heightTracksTextView = false
            let containerW = max(140, clipSize.width - horizontalInsetValue * 2)
            let targetContainer = NSSize(width: containerW, height: CGFloat.greatestFiniteMagnitude)
            let widthChanged = abs(textView.frame.width - clipSize.width) > 0.5
            let containerChanged = abs((textView.textContainer?.containerSize.width ?? 0) - containerW) > 0.5
            if containerChanged {
                textView.textContainer?.containerSize = targetContainer
            }
            if widthChanged || containerChanged || insetChanged || textView.frame.height < clipSize.height {
                textView.frame = NSRect(
                    origin: .zero,
                    size: NSSize(width: clipSize.width, height: max(textView.frame.height, clipSize.height))
                )
                if let lm = textView.layoutManager, let tc = textView.textContainer {
                    lm.ensureLayout(for: tc)
                    let used = lm.usedRect(for: tc)
                    let neededH = max(clipSize.height, ceil(used.height + verticalInsetValue * 2))
                    if abs(textView.frame.height - neededH) > 1 {
                        textView.frame.size.height = neededH
                    }
                }
            }
        } else {
            // Paginated fixed-column slice: frame fills clipSize and primary textContainer matches
            // BookPaginationEngine's exact columnSize; an optional off-screen overflow sink lets
            // mid-paragraph last lines keep native flush justification & CJK push-out line breaking.
            textView.isVerticallyResizable = false
            textView.isHorizontallyResizable = false
            textView.minSize = clipSize
            textView.maxSize = clipSize
            textView.textContainer?.widthTracksTextView = false
            textView.textContainer?.heightTracksTextView = false
            let availW = max(40, floor(clipSize.width - horizontalInsetValue * 2))
            let availH = max(40, floor(clipSize.height - verticalInsetValue * 2))
            let containerW = exactColumnSize.map { min($0.width, availW) } ?? availW
            let containerH = exactColumnSize.map { min($0.height, availH) } ?? availH
            let targetContainer = NSSize(width: containerW, height: containerH)
            if textView.textContainer?.containerSize != targetContainer {
                textView.textContainer?.containerSize = targetContainer
            }
            if textView.frame.size != clipSize {
                textView.frame = NSRect(origin: .zero, size: clipSize)
            }
            if let lm = textView.layoutManager {
                if hasOverflowTail {
                    let sinkSize = NSSize(width: containerW, height: 100_000)
                    if let existing = overflowContainer, lm.textContainers.count > 1, lm.textContainers[1] === existing {
                        if existing.containerSize != sinkSize {
                            existing.containerSize = sinkSize
                        }
                    } else {
                        removeOverflowContainers(from: lm)
                        let sink = NSTextContainer(size: sinkSize)
                        sink.lineFragmentPadding = 0
                        lm.addTextContainer(sink)
                        overflowContainer = sink
                    }
                } else {
                    removeOverflowContainers(from: lm)
                }
                if let tc = textView.textContainer {
                    lm.ensureLayout(for: tc)
                }
            }
        }
    }
}

// MARK: - Single TextView Column Bridge (Scrollable OR Fixed Page Slice)

private struct AppKitTextColumnRepresentable: NSViewRepresentable {
    let attributedString: NSAttributedString
    let chapterIndex: Int
    let chapterTitle: String
    let characterBaseOffset: Int
    let visibleCharacterLimit: Int?
    let exactColumnSize: CGSize?
    let inlineImages: [InlineImageItem]
    let footnotes: [String: String]
    let isScrollable: Bool
    let isVerticalCJK: Bool
    let horizontalInset: CGFloat
    let verticalInset: CGFloat
    let stageColumnOffsetX: CGFloat
    let stageWidth: CGFloat
    let scrollToCharacterOffset: Int?
    let scrollToken: Int
    let clearSelectionToken: Int
    let ttsHighlightRange: NSRange?
    let searchHighlightRange: NSRange?
    let accentColor: NSColor
    let inkColor: NSColor
    let isDarkPaper: Bool
    let eInkMode: Bool

    let onSelectionChanged: (ReaderTextSelection?) -> Void
    let onNoteClicked: (Int64, CGRect) -> Void
    let onImageClicked: (InlineImageItem) -> Void
    let onFootnoteClicked: (String, String, CGRect) -> Void
    let onLinkClicked: (String) -> Void
    let onTTSSentenceClicked: () -> Void
    let onScrollProgress: ((Int, Double) -> Void)?
    let onPageNavigate: (Int) -> Void
    let onCanvasClick: ((CGFloat) -> Void)?

    /// Soft selection tint (accent @ 26%), never the stock saturated blue.
    private var selectionAttributes: [NSAttributedString.Key: Any] {
        [.backgroundColor: (eInkMode ? NSColor.black : accentColor).withAlphaComponent(eInkMode ? 0.18 : 0.26)]
    }

    private func applyDecorationStyle(to layoutManager: ReaderLayoutManager) {
        let hairline = inkColor.withAlphaComponent(eInkMode ? 0.55 : (isDarkPaper ? 0.14 : 0.10))
        if layoutManager.isMonochrome != eInkMode
            || layoutManager.isVertical != isVerticalCJK
            || layoutManager.hairlineColor != hairline
        {
            layoutManager.isMonochrome = eInkMode
            layoutManager.isVertical = isVerticalCJK
            layoutManager.hairlineColor = hairline
        }
    }

    func makeNSView(context: Context) -> ReaderTextScrollView {
        let scrollView = ReaderTextScrollView()
        scrollView.drawsBackground = false
        scrollView.borderType = .noBorder
        scrollView.hasVerticalScroller = isScrollable && !isVerticalCJK
        scrollView.hasHorizontalScroller = isScrollable && isVerticalCJK
        scrollView.autohidesScrollers = true
        scrollView.scrollerStyle = .overlay
        scrollView.scrollerKnobStyle = isDarkPaper ? .light : .dark
        scrollView.isScrollableMode = isScrollable
        scrollView.isVerticalCJKMode = isVerticalCJK
        scrollView.horizontalInsetValue = horizontalInset
        scrollView.verticalInsetValue = verticalInset
        scrollView.exactColumnSize = exactColumnSize
        scrollView.hasOverflowTail = (visibleCharacterLimit != nil)

        // Explicit TextKit 1 stack so the designed layout manager (rounded highlights, cards) is used.
        let storage = NSTextStorage()
        let layoutManager = ReaderLayoutManager()
        layoutManager.usesFontLeading = true
        storage.addLayoutManager(layoutManager)
        let container = NSTextContainer(size: NSSize(width: 400, height: CGFloat.greatestFiniteMagnitude))
        container.lineFragmentPadding = 0
        layoutManager.addTextContainer(container)
        applyDecorationStyle(to: layoutManager)

        let textView = ReaderNSTextView(frame: NSRect(x: 0, y: 0, width: 400, height: 400), textContainer: container)
        textView.selectedTextAttributes = selectionAttributes
        textView.drawsBackground = false
        textView.isEditable = false
        textView.isSelectable = true
        textView.isRichText = true
        textView.importsGraphics = false
        textView.allowsUndo = false
        textView.usesFindBar = false
        textView.isAutomaticLinkDetectionEnabled = false
        textView.textContainerInset = NSSize(width: horizontalInset, height: verticalInset)
        // Preserve per-run link colour & underline styling from AttributedChapterBuilder instead of forcing blue.
        textView.linkTextAttributes = [
            .cursor: NSCursor.pointingHand,
        ]
        textView.chapterIndex = chapterIndex
        textView.chapterTitle = chapterTitle
        textView.characterBaseOffset = characterBaseOffset
        textView.isPaginated = !isScrollable
        textView.stageColumnOffsetX = stageColumnOffsetX
        textView.stageWidth = stageWidth
        textView.inlineImages = inlineImages
        textView.footnotes = footnotes
        textView.onSelectionFinished = onSelectionChanged
        textView.onNoteClicked = onNoteClicked
        textView.onImageClicked = onImageClicked
        textView.onFootnoteClicked = onFootnoteClicked
        textView.onLinkClicked = onLinkClicked
        textView.onTTSSentenceClicked = onTTSSentenceClicked
        textView.onPageNavigate = onPageNavigate
        textView.onCanvasClick = onCanvasClick

        scrollView.documentView = textView
        scrollView.syncDocumentViewGeometry()
        context.coordinator.attach(scrollView: scrollView, textView: textView)
        updateContent(textView: textView, scrollView: scrollView, coordinator: context.coordinator, forceReload: true)
        return scrollView
    }

    func updateNSView(_ scrollView: ReaderTextScrollView, context: Context) {
        guard let textView = scrollView.documentView as? ReaderNSTextView else { return }

        scrollView.hasVerticalScroller = isScrollable && !isVerticalCJK
        scrollView.hasHorizontalScroller = isScrollable && isVerticalCJK
        scrollView.scrollerKnobStyle = isDarkPaper ? .light : .dark
        scrollView.isScrollableMode = isScrollable
        scrollView.isVerticalCJKMode = isVerticalCJK
        scrollView.horizontalInsetValue = horizontalInset
        scrollView.verticalInsetValue = verticalInset
        scrollView.exactColumnSize = exactColumnSize
        scrollView.hasOverflowTail = (visibleCharacterLimit != nil)
        textView.selectedTextAttributes = selectionAttributes
        textView.visibleCharacterLimit = visibleCharacterLimit
        if let manager = textView.layoutManager as? ReaderLayoutManager {
            let before = (manager.isMonochrome, manager.isVertical, manager.hairlineColor)
            applyDecorationStyle(to: manager)
            if before.0 != manager.isMonochrome || before.1 != manager.isVertical || before.2 != manager.hairlineColor {
                textView.needsDisplay = true
            }
        }
        scrollView.syncDocumentViewGeometry()

        textView.chapterIndex = chapterIndex
        textView.chapterTitle = chapterTitle
        textView.characterBaseOffset = characterBaseOffset
        textView.isPaginated = !isScrollable
        textView.stageColumnOffsetX = stageColumnOffsetX
        textView.stageWidth = stageWidth
        textView.inlineImages = inlineImages
        textView.footnotes = footnotes
        textView.onSelectionFinished = onSelectionChanged
        textView.onNoteClicked = onNoteClicked
        textView.onImageClicked = onImageClicked
        textView.onFootnoteClicked = onFootnoteClicked
        textView.onLinkClicked = onLinkClicked
        textView.onTTSSentenceClicked = onTTSSentenceClicked
        textView.onPageNavigate = onPageNavigate
        textView.onCanvasClick = onCanvasClick
        context.coordinator.onScrollProgress = onScrollProgress

        let desiredOrientation: NSLayoutManager.TextLayoutOrientation = isVerticalCJK ? .vertical : .horizontal
        if textView.layoutOrientation != desiredOrientation {
            textView.setLayoutOrientation(desiredOrientation)
        }

        updateContent(textView: textView, scrollView: scrollView, coordinator: context.coordinator, forceReload: false)

        if context.coordinator.lastClearSelectionToken != clearSelectionToken {
            context.coordinator.lastClearSelectionToken = clearSelectionToken
            textView.setSelectedRange(NSRange(location: 0, length: 0))
        }

        if isScrollable, context.coordinator.lastScrollToken != scrollToken {
            context.coordinator.lastScrollToken = scrollToken
            if let offset = scrollToCharacterOffset {
                context.coordinator.scrollTo(characterOffset: offset)
            }
        }
    }

    private func updateContent(
        textView: ReaderNSTextView,
        scrollView: ReaderTextScrollView,
        coordinator: Coordinator,
        forceReload: Bool
    ) {
        var hasher = Hasher()
        hasher.combine(chapterIndex)
        hasher.combine(characterBaseOffset)
        hasher.combine(visibleCharacterLimit ?? -1)
        hasher.combine(attributedString.length)
        hasher.combine(attributedString.string.prefix(200))
        hasher.combine(attributedString.string.suffix(200))
        hasher.combine(ttsHighlightRange?.location ?? -1)
        hasher.combine(ttsHighlightRange?.length ?? -1)
        hasher.combine(searchHighlightRange?.location ?? -1)
        hasher.combine(searchHighlightRange?.length ?? -1)
        // Include note/style/CSS box/accent sensitivity via attribute hash sample
        hasher.combine(isDarkPaper)
        hasher.combine(eInkMode)
        hasher.combine(accentColor.description)
        if attributedString.length > 0 {
            let sampleRange = NSRange(location: 0, length: min(attributedString.length, 320))
            attributedString.enumerateAttributes(in: sampleRange) { attrs, _, _ in
                if let font = attrs[.font] as? NSFont {
                    hasher.combine(font.fontName)
                    hasher.combine(font.pointSize)
                }
                if let fg = attrs[.foregroundColor] as? NSColor {
                    hasher.combine(fg.description)
                }
                if let pStyle = attrs[.paragraphStyle] as? NSParagraphStyle {
                    hasher.combine(pStyle.firstLineHeadIndent)
                    hasher.combine(pStyle.headIndent)
                    hasher.combine(pStyle.lineHeightMultiple)
                    hasher.combine(pStyle.paragraphSpacing)
                    hasher.combine(pStyle.paragraphSpacingBefore)
                    hasher.combine(pStyle.alignment.rawValue)
                    hasher.combine(pStyle.lineBreakStrategy.rawValue)
                }
                if let kernVal = attrs[.kern] as? CGFloat {
                    hasher.combine(kernVal)
                }
                if let bgHex = attrs[.laplaceBlockBackgroundHex] as? String {
                    hasher.combine(bgHex)
                }
                if let blHex = attrs[.laplaceBlockBorderLeftHex] as? String {
                    hasher.combine(blHex)
                }
            }
        }
        // Always include note range count so adding/removing notes refreshes immediately
        var noteCount = 0
        attributedString.enumerateAttribute(.laplaceNoteId, in: NSRange(location: 0, length: attributedString.length)) { val, range, _ in
            if let id = val as? Int64 {
                noteCount += 1
                hasher.combine(id)
                hasher.combine(range.location)
                hasher.combine(range.length)
            }
        }
        hasher.combine(noteCount)
        let signature = hasher.finalize()

        guard forceReload || signature != coordinator.lastContentSignature else { return }
        coordinator.lastContentSignature = signature

        let mutable = NSMutableAttributedString(attributedString: attributedString)
        let highlightLimit = min(mutable.length, visibleCharacterLimit ?? mutable.length)

        // Apply active TTS sentence highlight if overlapping this slice
        if let ttsRange = ttsHighlightRange {
            let localStart = max(0, ttsRange.location - characterBaseOffset)
            let localEnd = min(highlightLimit, NSMaxRange(ttsRange) - characterBaseOffset)
            if localEnd > localStart {
                let localRange = NSRange(location: localStart, length: localEnd - localStart)
                textView.activeTTSLocalRange = localRange
                mutable.addAttribute(
                    .backgroundColor,
                    value: accentColor.withAlphaComponent(isDarkPaper ? 0.26 : 0.20),
                    range: localRange
                )
            } else {
                textView.activeTTSLocalRange = nil
            }
        } else {
            textView.activeTTSLocalRange = nil
        }

        // Apply active in-book search match highlight if overlapping this slice
        if let searchRange = searchHighlightRange {
            let localStart = max(0, searchRange.location - characterBaseOffset)
            let localEnd = min(highlightLimit, NSMaxRange(searchRange) - characterBaseOffset)
            if localEnd > localStart {
                mutable.addAttribute(
                    .backgroundColor,
                    value: NSColor(srgbRed: 1.0, green: 0.62, blue: 0.18, alpha: isDarkPaper ? 0.46 : 0.40),
                    range: NSRange(location: localStart, length: localEnd - localStart)
                )
            }
        }

        let savedOrigin = scrollView.contentView.bounds.origin
        textView.textStorage?.setAttributedString(mutable)
        scrollView.syncDocumentViewGeometry()
        if !forceReload && isScrollable {
            scrollView.contentView.scroll(to: savedOrigin)
            scrollView.reflectScrolledClipView(scrollView.contentView)
        }
        textView.needsDisplay = true
    }

    func makeCoordinator() -> Coordinator {
        Coordinator(onScrollProgress: onScrollProgress)
    }

    @MainActor
    final class Coordinator: NSObject {
        var lastContentSignature: Int = 0
        var lastScrollToken: Int = -1
        var lastClearSelectionToken: Int = 0
        var onScrollProgress: ((Int, Double) -> Void)?

        private weak var scrollView: NSScrollView?
        private weak var textView: ReaderNSTextView?
        private var boundsObserver: NSObjectProtocol?
        private var debounceTask: Task<Void, Never>?

        init(onScrollProgress: ((Int, Double) -> Void)?) {
            self.onScrollProgress = onScrollProgress
        }

        deinit {
            if let boundsObserver {
                NotificationCenter.default.removeObserver(boundsObserver)
            }
            debounceTask?.cancel()
        }

        func attach(scrollView: NSScrollView, textView: ReaderNSTextView) {
            self.scrollView = scrollView
            self.textView = textView

            scrollView.contentView.postsBoundsChangedNotifications = true
            boundsObserver = NotificationCenter.default.addObserver(
                forName: NSView.boundsDidChangeNotification,
                object: scrollView.contentView,
                queue: .main
            ) { [weak self] _ in
                Task { @MainActor in
                    self?.scheduleScrollProgressReport()
                }
            }
        }

        func scrollTo(characterOffset: Int) {
            guard let textView, let lm = textView.layoutManager, let tc = textView.textContainer,
                  let storage = textView.textStorage, storage.length > 0
            else { return }

            let clamped = max(0, min(characterOffset, storage.length - 1))
            let glyphIndex = lm.glyphIndexForCharacter(at: clamped)
            let lineRect = lm.lineFragmentRect(forGlyphAt: glyphIndex, effectiveRange: nil)
            if textView.layoutOrientation == .vertical {
                let targetX = max(0, lineRect.minX + textView.textContainerOrigin.x - 24)
                textView.scroll(NSPoint(x: targetX, y: 0))
            } else {
                let targetY = max(0, lineRect.minY + textView.textContainerOrigin.y - 24)
                textView.scroll(NSPoint(x: 0, y: targetY))
            }
            _ = tc
        }

        private func scheduleScrollProgressReport() {
            debounceTask?.cancel()
            debounceTask = Task { @MainActor [weak self] in
                try? await Task.sleep(for: .milliseconds(160))
                guard !Task.isCancelled, let self,
                      let scrollView = self.scrollView,
                      let textView = self.textView,
                      let storage = textView.textStorage,
                      storage.length > 0
                else { return }

                let visibleRect = scrollView.contentView.bounds
                let docBounds = textView.bounds
                let progress: Double
                let probePoint: NSPoint
                if textView.layoutOrientation == .vertical {
                    let maxScroll = max(1.0, docBounds.width - visibleRect.width)
                    progress = min(1.0, max(0.0, Double(visibleRect.origin.x / maxScroll)))
                    probePoint = NSPoint(
                        x: max(0, visibleRect.origin.x + 8),
                        y: textView.textContainerInset.height + 8
                    )
                } else {
                    let maxScroll = max(1.0, docBounds.height - visibleRect.height)
                    progress = min(1.0, max(0.0, Double(visibleRect.origin.y / maxScroll)))
                    probePoint = NSPoint(
                        x: textView.textContainerInset.width + 8,
                        y: max(0, visibleRect.origin.y + 8)
                    )
                }
                let charOffset = textView.characterIndexForInsertion(at: probePoint)
                self.onScrollProgress?(max(0, min(charOffset, storage.length)), progress)
            }
        }
    }
}

// MARK: - Subtle Center Hairline for Two-Up Spreads

/// Whisper-quiet vertical center hairline drawn between two spread columns over the unified paper canvas.
private struct SpreadPaperBackdrop: View {
    let ink: Color
    let isDark: Bool
    let eInk: Bool
    let marginY: CGFloat

    @Environment(\.displayScale) private var displayScale

    var body: some View {
        GeometryReader { geo in
            let scale = max(displayScale, 1)
            let insetY = marginY + 8
            let dividerHeight = max(24, geo.size.height - insetY * 2)
            let hairlineWidth = max(1.0 / scale, eInk ? 1.0 : 0.75)
            let dividerColor = eInk
                ? Color.primary.opacity(0.30)
                : ink.opacity(isDark ? 0.14 : 0.11)
            let centerX = floor(geo.size.width / 2) + hairlineWidth / 2

            Rectangle()
                .fill(
                    LinearGradient(
                        stops: [
                            .init(color: .clear, location: 0),
                            .init(color: dividerColor, location: 0.08),
                            .init(color: dividerColor, location: 0.92),
                            .init(color: .clear, location: 1)
                        ],
                        startPoint: .top,
                        endPoint: .bottom
                    )
                )
                .frame(width: hairlineWidth, height: dividerHeight)
                .position(x: centerX, y: geo.size.height / 2)
        }
        .allowsHitTesting(false)
    }
}

// MARK: - Full-Bleed Background Texture & Image Layer

struct ReaderBackgroundLayer: View {
    let theme: ReadTheme
    let style: BookStyle
    let eInkMode: Bool
    var basePaperColor: Color? = nil

    private var resolvedPaperColor: Color {
        if let basePaperColor { return basePaperColor }
        return eInkMode ? .white : Color(laPlaceHex: theme.backgroundColorHex)
    }

    var body: some View {
        ZStack {
            resolvedPaperColor

            if !eInkMode && !style.bgimgPath.isEmpty {
                let blur = max(0, style.bgimgBlur)
                Group {
                    if blur > 0.01 {
                        backgroundImageView
                            .blur(radius: blur)
                            .padding(-blur * 2) // Prevents white blur edge bleed
                    } else {
                        backgroundImageView
                    }
                }
                .opacity(style.bgimgOpacity)
                .clipped()
            }
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
    }

    @ViewBuilder
    private var backgroundImageView: some View {
        if style.bgimgPath.hasPrefix("builtin:") {
            switch style.bgimgPath {
            case "builtin:warm_paper":
                LinearGradient(
                    colors: [Color(laPlaceHex: "#FBF6EC"), Color(laPlaceHex: "#F0E5D1")],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
            case "builtin:linen_weave":
                ZStack {
                    (theme.isDark
                        ? Color(laPlaceHex: "#2A251F").opacity(0.35)
                        : Color(laPlaceHex: "#F4EEE3").opacity(0.55))

                    Canvas { ctx, size in
                        let primaryColor = theme.isDark
                            ? Color(laPlaceHex: "#E8DCC8").opacity(0.14)
                            : Color(laPlaceHex: "#7A5B3E").opacity(0.20)
                        let secondaryColor = theme.isDark
                            ? Color(laPlaceHex: "#E8DCC8").opacity(0.05)
                            : Color(laPlaceHex: "#9C7C5B").opacity(0.08)
                        let warpColor = theme.isDark
                            ? Color(laPlaceHex: "#E8DCC8").opacity(0.04)
                            : Color(laPlaceHex: "#7A5B3E").opacity(0.05)

                        var primaryPath = Path()
                        var secondaryPath = Path()
                        var y: CGFloat = 2.5
                        while y < size.height {
                            let alignedY = floor(y) + 0.5
                            primaryPath.move(to: CGPoint(x: 0, y: alignedY))
                            primaryPath.addLine(to: CGPoint(x: size.width, y: alignedY))

                            let midY = alignedY + 2.5
                            if midY < size.height {
                                secondaryPath.move(to: CGPoint(x: 0, y: midY))
                                secondaryPath.addLine(to: CGPoint(x: size.width, y: midY))
                            }
                            y += 5.0
                        }

                        var warpPath = Path()
                        var x: CGFloat = 4.5
                        while x < size.width {
                            let alignedX = floor(x) + 0.5
                            warpPath.move(to: CGPoint(x: alignedX, y: 0))
                            warpPath.addLine(to: CGPoint(x: alignedX, y: size.height))
                            x += 8.0
                        }

                        ctx.stroke(warpPath, with: .color(warpColor), lineWidth: 0.5)
                        ctx.stroke(secondaryPath, with: .color(secondaryColor), lineWidth: 0.5)
                        ctx.stroke(primaryPath, with: .color(primaryColor), lineWidth: 1.0)
                    }
                }
            case "builtin:parchment":
                RadialGradient(
                    colors: [Color(laPlaceHex: "#F6ECD5"), Color(laPlaceHex: "#E3D1AE")],
                    center: .center,
                    startRadius: 80,
                    endRadius: 800
                )
            case "builtin:sage_mist":
                LinearGradient(
                    colors: [Color(laPlaceHex: "#EAF3EC"), Color(laPlaceHex: "#D6E8DC")],
                    startPoint: .top,
                    endPoint: .bottom
                )
            case "builtin:night_grain":
                LinearGradient(
                    colors: [Color(laPlaceHex: "#1A1D24"), Color(laPlaceHex: "#101218")],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
            default:
                EmptyView()
            }
        } else if let nsImage = NSImage(contentsOfFile: style.bgimgPath) {
            GeometryReader { geo in
                if style.bgimgFit == .stretch {
                    Image(nsImage: nsImage)
                        .resizable()
                        .frame(width: geo.size.width, height: geo.size.height)
                } else {
                    Image(nsImage: nsImage)
                        .resizable()
                        .scaledToFill()
                        .frame(width: geo.size.width, height: geo.size.height)
                        .clipped()
                }
            }
        }
    }
}

// MARK: - Unified NativeTextReaderView (Scroll + 1/2-Column Paginated + Vertical CJK)

public struct NativeTextReaderView: View {
    public let chapter: BookChapter
    public let renderResult: ChapterRenderResult
    public let style: BookStyle
    public let theme: ReadTheme
    public let eInkMode: Bool
    public let rendersBackground: Bool
    public let currentPageIndex: Int
    public let scrollToCharacterOffset: Int?
    public let scrollToken: Int
    public let clearSelectionToken: Int
    public let ttsHighlightRange: NSRange?
    public let searchHighlightRange: NSRange?

    public let onPaginationUpdated: (ChapterPaginationResult) -> Void
    public let onScrollProgress: (Int, Double) -> Void
    public let onSelectionChanged: (ReaderTextSelection?) -> Void
    public let onNoteClicked: (Int64, CGRect) -> Void
    public let onImageClicked: (InlineImageItem) -> Void
    public let onFootnoteClicked: (String, String, CGRect) -> Void
    public let onLinkClicked: (String) -> Void
    public let onTTSSentenceClicked: () -> Void
    public let onPageNavigate: (Int) -> Void
    public let onCanvasClick: ((CGFloat) -> Void)?

    @State private var pagination: ChapterPaginationResult?
    @State private var pageTurns = PageTurnTracker()
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dsAppearance) private var dsAppearance
    @DSAmbient private var ambient

    public init(
        chapter: BookChapter,
        renderResult: ChapterRenderResult,
        style: BookStyle,
        theme: ReadTheme,
        eInkMode: Bool = false,
        rendersBackground: Bool = false,
        currentPageIndex: Int,
        scrollToCharacterOffset: Int?,
        scrollToken: Int,
        clearSelectionToken: Int,
        ttsHighlightRange: NSRange? = nil,
        searchHighlightRange: NSRange? = nil,
        onPaginationUpdated: @escaping (ChapterPaginationResult) -> Void,
        onScrollProgress: @escaping (Int, Double) -> Void,
        onSelectionChanged: @escaping (ReaderTextSelection?) -> Void,
        onNoteClicked: @escaping (Int64, CGRect) -> Void,
        onImageClicked: @escaping (InlineImageItem) -> Void,
        onFootnoteClicked: @escaping (String, String, CGRect) -> Void,
        onLinkClicked: @escaping (String) -> Void,
        onTTSSentenceClicked: @escaping () -> Void = {},
        onPageNavigate: @escaping (Int) -> Void,
        onCanvasClick: ((CGFloat) -> Void)? = nil
    ) {
        self.chapter = chapter
        self.renderResult = renderResult
        self.style = style
        self.theme = theme
        self.eInkMode = eInkMode
        self.rendersBackground = rendersBackground
        self.currentPageIndex = currentPageIndex
        self.scrollToCharacterOffset = scrollToCharacterOffset
        self.scrollToken = scrollToken
        self.clearSelectionToken = clearSelectionToken
        self.ttsHighlightRange = ttsHighlightRange
        self.searchHighlightRange = searchHighlightRange
        self.onPaginationUpdated = onPaginationUpdated
        self.onScrollProgress = onScrollProgress
        self.onSelectionChanged = onSelectionChanged
        self.onNoteClicked = onNoteClicked
        self.onImageClicked = onImageClicked
        self.onFootnoteClicked = onFootnoteClicked
        self.onLinkClicked = onLinkClicked
        self.onTTSSentenceClicked = onTTSSentenceClicked
        self.onPageNavigate = onPageNavigate
        self.onCanvasClick = onCanvasClick
    }

    private var effectiveEInk: Bool {
        eInkMode || dsAppearance.eInk
    }

    private var isVerticalCJK: Bool {
        style.writingMode == .verticalRL
    }

    private var accentNSColor: NSColor {
        if effectiveEInk { return .labelColor }
        let isNeutralPreset = theme.id == ReadTheme.paperLight.id
            || theme.id == ReadTheme.charcoalDark.id
            || theme.id == ReadTheme.oledBlack.id
        let cleanHex = theme.accentColorHex
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "#", with: "")
            .uppercased()
        let stockDefaults: Set<String> = [
            "",
            ReadTheme.paperLight.accentColorHex.uppercased(),
            ReadTheme.charcoalDark.accentColorHex.uppercased(),
            ReadTheme.oledBlack.accentColorHex.uppercased(),
            "0A84FF",
            "007AFF"
        ]
        if isNeutralPreset && stockDefaults.contains(cleanHex) {
            return NSColor(ambient.accent)
        }
        return CodeSyntaxHighlighter.nsColor(hex: theme.accentColorHex) ?? NSColor(ambient.accent)
    }

    private var inkNSColor: NSColor {
        if effectiveEInk { return .black }
        return CodeSyntaxHighlighter.nsColor(hex: theme.textColorHex) ?? (theme.isDark ? .white : .black)
    }

    private var animatesPageTurns: Bool {
        !(effectiveEInk || reduceMotion || style.pageTurnStyle == .none)
    }

    // MARK: Page Geometry (Direct User-Controlled Responsive Margins)

    private enum Geometry {
        static var spreadGutter: CGFloat { BookPaginationEngine.defaultColumnGap }
    }

    /// Direct horizontal margin for single-column and scroll views (matches user's marginHorizontal slider 1:1).
    private func directHorizontalMargin(forWidth width: CGFloat) -> CGFloat {
        let maxMargin = max(12.0, Double(width) * 0.36)
        return floor(CGFloat(max(12.0, min(maxMargin, style.marginHorizontal))))
    }

    /// Direct vertical margin for paginated and scroll views (matches user's marginVertical slider 1:1
    /// while staying aligned with BookPaginationEngine's 8pt minimum).
    private func directVerticalMargin(forHeight height: CGFloat) -> CGFloat {
        let maxMargin = max(8.0, Double(height) * 0.30)
        return floor(CGFloat(max(8.0, min(maxMargin, style.marginVertical))))
    }

    /// Effective paginated geometry for a viewport: column count, outer margins, column gap, and a
    /// style the pagination engine lays out with identical dimensions to the rendered columns.
    private func spreadGeometry(for size: CGSize) -> (columns: Int, marginH: CGFloat, marginV: CGFloat, columnGap: CGFloat, style: BookStyle) {
        let columns = BookPaginationEngine.effectiveColumnCount(viewportWidth: size.width, style: style)
        let columnGap = Geometry.spreadGutter
        let marginV = directVerticalMargin(forHeight: size.height)
        let marginH: CGFloat
        if columns == 1 {
            marginH = directHorizontalMargin(forWidth: size.width)
        } else {
            let maxMarginH = max(12, floor((size.width - columnGap - 360) / 2))
            marginH = floor(min(maxMarginH, CGFloat(max(12.0, style.marginHorizontal))))
        }
        var effective = style
        effective.marginHorizontal = Double(marginH)
        effective.marginVertical = Double(marginV)
        return (columns, marginH, marginV, columnGap, effective)
    }

    public var body: some View {
        ZStack {
            if rendersBackground {
                ReaderBackgroundLayer(theme: theme, style: style, eInkMode: effectiveEInk)
            }

            GeometryReader { geo in
                if style.pageTurnStyle == .scroll || isVerticalCJK {
                    // Continuous Scroll (or Vertical CJK horizontal-scroll column view)
                    AppKitTextColumnRepresentable(
                        attributedString: renderResult.attributedString,
                        chapterIndex: chapter.index,
                        chapterTitle: chapter.title,
                        characterBaseOffset: 0,
                        visibleCharacterLimit: nil,
                        exactColumnSize: nil,
                        inlineImages: renderResult.inlineImages,
                        footnotes: renderResult.footnotes,
                        isScrollable: true,
                        isVerticalCJK: isVerticalCJK,
                        horizontalInset: directHorizontalMargin(forWidth: geo.size.width),
                        verticalInset: directVerticalMargin(forHeight: geo.size.height),
                        stageColumnOffsetX: 0,
                        stageWidth: geo.size.width,
                        scrollToCharacterOffset: scrollToCharacterOffset,
                        scrollToken: scrollToken,
                        clearSelectionToken: clearSelectionToken,
                        ttsHighlightRange: ttsHighlightRange,
                        searchHighlightRange: searchHighlightRange,
                        accentColor: accentNSColor,
                        inkColor: inkNSColor,
                        isDarkPaper: theme.isDark,
                        eInkMode: effectiveEInk,
                        onSelectionChanged: onSelectionChanged,
                        onNoteClicked: onNoteClicked,
                        onImageClicked: onImageClicked,
                        onFootnoteClicked: onFootnoteClicked,
                        onLinkClicked: onLinkClicked,
                        onTTSSentenceClicked: onTTSSentenceClicked,
                        onScrollProgress: onScrollProgress,
                        onPageNavigate: onPageNavigate,
                        onCanvasClick: onCanvasClick
                    )
                    .saturation(effectiveEInk ? 0.0 : 1.0)
                } else {
                    // Paginated Single or 2-Column Spread
                    paginatedSpreadView(in: geo.size)
                        .saturation(effectiveEInk ? 0.0 : 1.0)
                        .onAppear {
                            recomputePagination(viewportSize: geo.size)
                        }
                        .onChange(of: geo.size) { _, newSize in
                            recomputePagination(viewportSize: newSize)
                        }
                        .onChange(of: paginationInputKey) { _, _ in
                            recomputePagination(viewportSize: geo.size)
                        }
                }
            }
        }
    }

    private var paginationInputKey: String {
        "\(chapter.index)-\(renderResult.attributedString.length)-\(renderResult.blockRanges.count)-\(style.fontSize)-\(style.lineHeight)-\(style.fontFamily)-\(style.fontWeight)-\(style.headingScale)-\(style.indent)-\(style.textAlignment.rawValue)-\(style.useBookStyles)-\(style.marginHorizontal)-\(style.marginVertical)-\(style.columnMode.rawValue)-\(style.columnThreshold)-\(style.paragraphSpacing)-\(style.letterSpacing)-\(style.chineseConversion.rawValue)"
    }

    @ViewBuilder
    private func paginatedSpreadView(in size: CGSize) -> some View {
        if let pagination, !pagination.pages.isEmpty {
            let geometry = spreadGeometry(for: size)
            let cols = pagination.columnsPerSpread
            let safeFirstIndex = max(0, min(currentPageIndex, pagination.pages.count - 1))
            let direction = pageTurns.direction(forIndex: safeFirstIndex)
            let leftSlice = pagination.pages[safeFirstIndex]
            let rightSlice: PageSlice? = (cols == 2 && safeFirstIndex + 1 < pagination.pages.count)
                ? pagination.pages[safeFirstIndex + 1]
                : nil

            ZStack(alignment: .topLeading) {
                // Full-width tap layer catches clicks in outer margins, center gutter, and empty trailing column
                Color.clear
                    .contentShape(Rectangle())
                    .onTapGesture(coordinateSpace: .local) { location in
                        let ratio = min(1.0, max(0.0, location.x / max(1.0, size.width)))
                        onCanvasClick?(ratio)
                    }

                if cols == 2 {
                    SpreadPaperBackdrop(
                        ink: Color(nsColor: inkNSColor),
                        isDark: theme.isDark,
                        eInk: effectiveEInk,
                        marginY: geometry.marginV
                    )
                }

                HStack(alignment: .top, spacing: 0) {
                    pageSliceView(
                        slice: leftSlice,
                        verticalInset: geometry.marginV,
                        exactColumnSize: pagination.columnSize,
                        stageColumnOffsetX: geometry.marginH,
                        stageWidth: size.width
                    )
                    .frame(maxWidth: .infinity, maxHeight: .infinity)

                    if cols == 2 {
                        Color.clear
                            .frame(width: geometry.columnGap)
                            .allowsHitTesting(false)

                        if let rightSlice {
                            pageSliceView(
                                slice: rightSlice,
                                verticalInset: geometry.marginV,
                                exactColumnSize: pagination.columnSize,
                                stageColumnOffsetX: geometry.marginH + pagination.columnSize.width + geometry.columnGap,
                                stageWidth: size.width
                            )
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                        } else {
                            Color.clear
                                .frame(maxWidth: .infinity, maxHeight: .infinity)
                                .allowsHitTesting(false)
                        }
                    }
                }
                .padding(.horizontal, geometry.marginH)
                .id("\(chapter.index)-\(safeFirstIndex)")
                .transition(
                    animatesPageTurns
                        ? .asymmetric(
                            insertion: .opacity.combined(with: .offset(x: CGFloat(direction) * 22)),
                            removal: .opacity
                        )
                        : .identity
                )
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .animation(animatesPageTurns ? .smooth(duration: 0.30) : nil, value: safeFirstIndex)
        } else {
            ProgressView()
                .controlSize(.small)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    private func pageSliceView(
        slice: PageSlice,
        verticalInset: CGFloat,
        exactColumnSize: CGSize,
        stageColumnOffsetX: CGFloat,
        stageWidth: CGFloat
    ) -> some View {
        let fullAttr = renderResult.attributedString
        let fullNS = fullAttr.string as NSString
        let clampedLoc = max(0, min(slice.characterRange.location, fullAttr.length))
        let clampedLen = max(0, min(slice.characterRange.length, fullAttr.length - clampedLoc))

        // Fix B (Leading Orphan Newline): strip leading \n / \r so a column never starts with a blank line.
        var effectiveLoc = clampedLoc
        var effectiveLen = clampedLen
        while effectiveLen > 0 {
            let ch = fullNS.character(at: effectiveLoc)
            if ch == 10 || ch == 13 {
                effectiveLoc += 1
                effectiveLen -= 1
            } else {
                break
            }
        }

        let sliceEnd = effectiveLoc + effectiveLen
        let prevChar: unichar? = effectiveLoc > 0 ? fullNS.character(at: effectiveLoc - 1) : nil
        let startsMidParagraph = (prevChar != nil && prevChar != 10 && prevChar != 13)

        let lastChar: unichar? = effectiveLen > 0 ? fullNS.character(at: sliceEnd - 1) : nil
        let endsMidParagraph = (sliceEnd < fullNS.length && lastChar != nil && lastChar != 10 && lastChar != 13)

        // Fix C (Mid-Paragraph Last Line Justification): when the slice ends mid-paragraph, append the
        // remainder of the split paragraph (capped at 240 chars) for the off-screen overflow sink container
        // so TextKit lays out and justifies the last visible line identically to BookPaginationEngine.
        let totalEnd: Int
        if endsMidParagraph {
            let paraRange = fullNS.paragraphRange(for: NSRange(location: sliceEnd - 1, length: 0))
            totalEnd = min(fullNS.length, min(NSMaxRange(paraRange), sliceEnd + 240))
        } else {
            totalEnd = sliceEnd
        }

        let sliceAttr: NSAttributedString
        if effectiveLen > 0 {
            let rawRange = NSRange(location: effectiveLoc, length: totalEnd - effectiveLoc)
            let mutable = NSMutableAttributedString(attributedString: fullAttr.attributedSubstring(from: rawRange))

            // Fix A (False Continuation Indent): if this slice starts mid-paragraph, strip first-line
            // indent & top paragraph spacing from its opening continuation fragment.
            if startsMidParagraph && mutable.length > 0 {
                let firstParaRange = (mutable.string as NSString).paragraphRange(for: NSRange(location: 0, length: 0))
                mutable.enumerateAttribute(.paragraphStyle, in: firstParaRange) { value, range, _ in
                    if let existing = value as? NSParagraphStyle,
                       let adjusted = existing.mutableCopy() as? NSMutableParagraphStyle
                    {
                        adjusted.firstLineHeadIndent = existing.headIndent
                        adjusted.paragraphSpacingBefore = 0
                        mutable.addAttribute(.paragraphStyle, value: adjusted, range: range)
                    }
                }
            }
            sliceAttr = mutable
        } else {
            sliceAttr = NSAttributedString(string: "")
        }

        return AppKitTextColumnRepresentable(
            attributedString: sliceAttr,
            chapterIndex: chapter.index,
            chapterTitle: chapter.title,
            characterBaseOffset: effectiveLoc,
            visibleCharacterLimit: endsMidParagraph ? effectiveLen : nil,
            exactColumnSize: exactColumnSize,
            inlineImages: renderResult.inlineImages,
            footnotes: renderResult.footnotes,
            isScrollable: false,
            isVerticalCJK: false,
            horizontalInset: 0,
            verticalInset: verticalInset,
            stageColumnOffsetX: stageColumnOffsetX,
            stageWidth: stageWidth,
            scrollToCharacterOffset: nil,
            scrollToken: 0,
            clearSelectionToken: clearSelectionToken,
            ttsHighlightRange: ttsHighlightRange,
            searchHighlightRange: searchHighlightRange,
            accentColor: accentNSColor,
            inkColor: inkNSColor,
            isDarkPaper: theme.isDark,
            eInkMode: effectiveEInk,
            onSelectionChanged: onSelectionChanged,
            onNoteClicked: onNoteClicked,
            onImageClicked: onImageClicked,
            onFootnoteClicked: onFootnoteClicked,
            onLinkClicked: onLinkClicked,
            onTTSSentenceClicked: onTTSSentenceClicked,
            onScrollProgress: nil,
            onPageNavigate: onPageNavigate,
            onCanvasClick: onCanvasClick
        )
    }

    private func recomputePagination(viewportSize: CGSize) {
        guard viewportSize.width > 80, viewportSize.height > 80 else { return }
        let geometry = spreadGeometry(for: viewportSize)
        let result = BookPaginationEngine.paginate(
            attributedString: renderResult.attributedString,
            chapterIndex: chapter.index,
            viewportSize: viewportSize,
            style: geometry.style,
            columnGap: geometry.columnGap
        )
        pagination = result
        onPaginationUpdated(result)
    }
}

/// Remembers the previous page index so the incoming page can drift in from the side the reader is turning to.
@MainActor
private final class PageTurnTracker {
    private var lastIndex = 0
    private var lastDirection = 1

    func direction(forIndex index: Int) -> Int {
        if index != lastIndex {
            lastDirection = index > lastIndex ? 1 : -1
            lastIndex = index
        }
        return lastDirection
    }
}
