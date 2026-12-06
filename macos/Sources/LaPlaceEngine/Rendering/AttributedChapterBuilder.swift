import AppKit
import CoreText
import Foundation
import LaPlaceCore

// MARK: - Custom Attributed String Keys

public extension NSAttributedString.Key {
    static let laplaceNoteId = NSAttributedString.Key("com.laplacereader.noteId")
    static let laplaceNoteType = NSAttributedString.Key("com.laplacereader.noteType")
    static let laplaceNoteColorHex = NSAttributedString.Key("com.laplacereader.noteColorHex")
    static let laplaceImageIndex = NSAttributedString.Key("com.laplacereader.imageIndex")
    static let laplaceImageAlt = NSAttributedString.Key("com.laplacereader.imageAlt")
    static let laplaceImageCaption = NSAttributedString.Key("com.laplacereader.imageCaption")
    static let laplaceFootnoteId = NSAttributedString.Key("com.laplacereader.footnoteId")
    static let laplaceFootnoteText = NSAttributedString.Key("com.laplacereader.footnoteText")
    static let laplaceBlockIndex = NSAttributedString.Key("com.laplacereader.blockIndex")
    static let laplaceIsTranslation = NSAttributedString.Key("com.laplacereader.isTranslation")
    static let laplaceRubyText = NSAttributedString.Key("com.laplacereader.rubyText")

    /// Block-level decoration painted by the reader's layout manager: "quote", "code", "table", "table-header", "bar".
    static let laplaceBlockDecoration = NSAttributedString.Key("com.laplacereader.blockDecoration")
    /// `NSColor` fill of the decoration card.
    static let laplaceDecorationFill = NSAttributedString.Key("com.laplacereader.decorationFill")
    /// `NSColor` accent (quote bar, code label, table hairlines).
    static let laplaceDecorationAccent = NSAttributedString.Key("com.laplacereader.decorationAccent")
    /// Short caption drawn in the card header (e.g. code language).
    static let laplaceDecorationLabel = NSAttributedString.Key("com.laplacereader.decorationLabel")

    // MARK: - CSS Block Box & Internal Navigation Keys

    /// CSS-derived block background fill color hex (`String`, theme & contrast adapted, e.g. `"#9FA99F"`).
    static let laplaceBlockBackgroundHex = NSAttributedString.Key("com.laplacereader.blockBackgroundHex")
    /// CSS-derived left border color hex (`String`, theme & contrast adapted).
    static let laplaceBlockBorderLeftHex = NSAttributedString.Key("com.laplacereader.blockBorderLeftHex")
    /// CSS-derived left border width in points (`CGFloat`).
    static let laplaceBlockBorderLeftWidth = NSAttributedString.Key("com.laplacereader.blockBorderLeftWidth")
    /// CSS-derived right border color hex (`String`, theme & contrast adapted).
    static let laplaceBlockBorderRightHex = NSAttributedString.Key("com.laplacereader.blockBorderRightHex")
    /// CSS-derived right border width in points (`CGFloat`).
    static let laplaceBlockBorderRightWidth = NSAttributedString.Key("com.laplacereader.blockBorderRightWidth")
    /// CSS-derived top border color hex (`String`, theme & contrast adapted).
    static let laplaceBlockBorderTopHex = NSAttributedString.Key("com.laplacereader.blockBorderTopHex")
    /// CSS-derived top border width in points (`CGFloat`).
    static let laplaceBlockBorderTopWidth = NSAttributedString.Key("com.laplacereader.blockBorderTopWidth")
    /// CSS-derived bottom border color hex (`String`, theme & contrast adapted).
    static let laplaceBlockBorderBottomHex = NSAttributedString.Key("com.laplacereader.blockBorderBottomHex")
    /// CSS-derived bottom border width in points (`CGFloat`).
    static let laplaceBlockBorderBottomWidth = NSAttributedString.Key("com.laplacereader.blockBorderBottomWidth")
    /// CSS-derived uniform 4-sided border color hex (`String`, theme & contrast adapted).
    static let laplaceBlockBorderHex = NSAttributedString.Key("com.laplacereader.blockBorderHex")
    /// CSS-derived uniform 4-sided border width in points (`CGFloat`).
    static let laplaceBlockBorderWidth = NSAttributedString.Key("com.laplacereader.blockBorderWidth")
    /// CSS-derived block padding (`NSEdgeInsets` in points: top/left/bottom/right).
    static let laplaceBlockPadding = NSAttributedString.Key("com.laplacereader.blockPadding")
    /// Internal EPUB/book hyperlink target (`String`) — handled natively without forced AppKit `.link` blue underlines.
    static let laplaceInternalHref = NSAttributedString.Key("com.laplacereader.internalHref")
    /// HTML element `id` anchor (`String`) attached to the block/run for `#anchor` navigation.
    static let laplaceAnchorId = NSAttributedString.Key("com.laplacereader.anchorId")
}

// MARK: - Render Result Models

public struct InlineImageItem: Identifiable, Hashable, Sendable {
    public let id: Int
    public let index: Int
    public let data: Data
    public let alt: String
    public let caption: String?
    public let range: NSRange

    public init(index: Int, data: Data, alt: String, caption: String?, range: NSRange) {
        self.id = index
        self.index = index
        self.data = data
        self.alt = alt
        self.caption = caption
        self.range = range
    }
}

public struct ChapterRenderResult: @unchecked Sendable {
    public let attributedString: NSAttributedString
    public let blockRanges: [Int: NSRange]
    public let inlineImages: [InlineImageItem]
    public let footnotes: [String: String]
    public let noteRanges: [Int64: NSRange]
    public let anchorRanges: [String: NSRange]

    public init(
        attributedString: NSAttributedString,
        blockRanges: [Int: NSRange],
        inlineImages: [InlineImageItem],
        footnotes: [String: String],
        noteRanges: [Int64: NSRange],
        anchorRanges: [String: NSRange] = [:]
    ) {
        self.attributedString = attributedString
        self.blockRanges = blockRanges
        self.inlineImages = inlineImages
        self.footnotes = footnotes
        self.noteRanges = noteRanges
        self.anchorRanges = anchorRanges
    }
}

// MARK: - Native Rich Typography & Chapter AttributedString Builder

/// Converts structured `[ContentBlock]` + `BookStyle` + `ReadTheme` + `[BookNote]` + optional bilingual
/// translations into a native macOS `NSAttributedString` for TextKit / `NSTextView` rendering.
///
/// Visual language ("LaPlace Ink" typography):
/// - default body face is a serif pairing (New York for Latin, Songti SC / Kaiti SC for CJK) unless the
///   reader picked an explicit font family;
/// - refined heading hierarchy (size / weight / tracking / spacing);
/// - blockquotes, code blocks, tables and bilingual translations are tagged with
///   `laplaceBlockDecoration` so the reader's custom layout manager can paint rounded cards & accent bars;
/// - inline images are pre-clipped to rounded corners with a hairline edge.
public enum AttributedChapterBuilder {

    public static func build(
        chapter: BookChapter,
        style: BookStyle = BookStyle(),
        theme: ReadTheme = .paperLight,
        notes: [BookNote] = [],
        bilingualTranslations: [Int: String] = [:],
        translationMode: TranslationDisplayMode = .off,
        maxImageWidth: CGFloat = 680
    ) -> ChapterRenderResult {
        build(
            blocks: chapter.blocks,
            chapterIndex: chapter.index,
            footnotes: chapter.footnotes,
            blockStyles: chapter.blockStyles,
            anchorBlockIndices: chapter.anchorBlockIndices,
            style: style,
            theme: theme,
            notes: notes,
            bilingualTranslations: bilingualTranslations,
            translationMode: translationMode,
            maxImageWidth: maxImageWidth
        )
    }

    public static func build(
        blocks: [ContentBlock],
        chapterIndex: Int = 0,
        footnotes chapterFootnotes: [String: String] = [:],
        blockStyles: [Int: BlockVisualStyle] = [:],
        anchorBlockIndices: [String: Int] = [:],
        style: BookStyle = BookStyle(),
        theme: ReadTheme = .paperLight,
        notes: [BookNote] = [],
        bilingualTranslations: [Int: String] = [:],
        translationMode: TranslationDisplayMode = .off,
        maxImageWidth: CGFloat = 680
    ) -> ChapterRenderResult {
        let output = NSMutableAttributedString()
        var blockRanges: [Int: NSRange] = [:]
        var inlineImages: [InlineImageItem] = []
        var footnotes = chapterFootnotes
        var anchorRanges: [String: NSRange] = [:]

        let fontSize = CGFloat(max(10.0, min(64.0, style.fontSize)))
        let isCJK = detectCJK(in: blocks)
        let faces = Typography(family: style.fontFamily, weight: style.fontWeight, isCJK: isCJK)
        let baseFont = faces.font(size: fontSize)
        let boldFont = faces.font(size: fontSize, bold: true)
        let italicFont = faces.font(size: fontSize, italic: true)
        let boldItalicFont = faces.font(size: fontSize, bold: true, italic: true)
        let inlineCodeFont = NSFont.monospacedSystemFont(ofSize: max(11, fontSize * 0.86), weight: .regular)

        let textColor = CodeSyntaxHighlighter.nsColor(hex: theme.textColorHex)
            ?? (theme.isDark ? NSColor.white : NSColor.labelColor)
        let accentColor = CodeSyntaxHighlighter.nsColor(hex: theme.accentColorHex)
            ?? NSColor.controlAccentColor
        let backgroundColor = CodeSyntaxHighlighter.nsColor(hex: theme.backgroundColorHex)
            ?? (theme.isDark ? NSColor.black : NSColor.white)
        let isMonochromeTheme = theme.backgroundColorHex.uppercased() == "#FFFFFF" && theme.textColorHex.uppercased() == "#000000" && theme.accentColorHex.uppercased() == "#000000"
        let mutedColor = textColor.withAlphaComponent(0.68)
        let codeBackground = textColor.withAlphaComponent(theme.isDark ? 0.10 : 0.065)

        let codePalette = CodeSyntaxHighlighter.palette(for: style.codeHighlightTheme, isDark: theme.isDark)
        // "跟随主题": harmonise the code card with the reading paper instead of using a cool grey slab.
        let codeBlockBg: NSColor = {
            if style.codeHighlightTheme == .auto {
                return blend(textColor, over: backgroundColor, amount: theme.isDark ? 0.075 : 0.055)
            }
            return CodeSyntaxHighlighter.nsColor(hex: codePalette.backgroundHex) ?? codeBackground
        }()

        let alignment = nsTextAlignment(from: style.textAlignment)
        let lineHeightMultiple = CGFloat(max(1.0, min(3.0, style.lineHeight)))
        let paragraphSpacing = CGFloat(max(0.0, style.paragraphSpacing))
        // Gentle optical tracking for non-justified CJK text unless the reader chose explicit letter spacing.
        // For justified CJK text, omit automatic kern so TextKit distributes inter-character space flush to the right edge.
        let userKern = CGFloat(style.letterSpacing)
        let firstLineIndent = CGFloat(max(0.0, style.indent)) * fontSize

        func convertText(_ raw: String) -> String {
            ChineseTextConverter.convert(raw, mode: style.chineseConversion)
        }

        func applyBodyParagraphTraits(_ p: NSMutableParagraphStyle) {
            p.lineBreakStrategy = [.standard, .pushOut]
            if !isCJK && p.alignment == .justified {
                p.hyphenationFactor = 0.85
            }
        }

        func resolvedKern(for pStyle: NSParagraphStyle, blockStyle: BlockVisualStyle?) -> CGFloat {
            if userKern != 0 {
                return userKern
            }
            if style.useBookStyles, let cssLetterSpacing = blockStyle?.letterSpacingEm, abs(cssLetterSpacing) > 0.001 {
                return CGFloat(cssLetterSpacing) * fontSize
            }
            return (isCJK && pStyle.alignment != .justified) ? fontSize * 0.025 : 0
        }

        // Pre-index any `.footnote` blocks into the lookup dictionary
        for block in blocks {
            if case .footnote(let id, let text) = block, footnotes[id] == nil {
                footnotes[id] = text
            }
        }

        var previousWasHeading = false

        for (blockIdx, block) in blocks.enumerated() {
            if output.length > 0 {
                var sepAttrs: [NSAttributedString.Key: Any] = [.foregroundColor: textColor]
                if let lastFont = output.attribute(.font, at: output.length - 1, effectiveRange: nil) as? NSFont {
                    sepAttrs[.font] = lastFont
                } else {
                    sepAttrs[.font] = baseFont
                }
                if let lastParaStyle = output.attribute(.paragraphStyle, at: output.length - 1, effectiveRange: nil) as? NSParagraphStyle {
                    sepAttrs[.paragraphStyle] = lastParaStyle
                }
                output.append(NSAttributedString(string: "\n", attributes: sepAttrs))
            }
            let blockStart = output.length
            let blockStyle = blockStyles[blockIdx]
            let boxMetrics = resolveBoxMetrics(
                blockStyle: blockStyle,
                fontSize: fontSize,
                useBookStyles: style.useBookStyles,
                isDark: theme.isDark,
                isMonochrome: isMonochromeTheme,
                themeBg: backgroundColor,
                textColor: textColor
            )
            let effectiveBg = boxMetrics?.adaptedBackgroundColor ?? backgroundColor

            let translation = bilingualTranslations[blockIdx]?.trimmingCharacters(in: .whitespacesAndNewlines)
            let hasTranslation = !(translation?.isEmpty ?? true)
            let renderOriginal = (translationMode != .translationOnly) || !hasTranslation || !block.isTranslatable
            let renderTranslated = hasTranslation && (translationMode == .bilingual || translationMode == .translationOnly) && block.isTranslatable

            var thisIsHeading = false

            if renderOriginal {
                switch block {
                case .heading(let level, let rawText):
                    thisIsHeading = true
                    let text = convertText(rawText)
                    let spec = headingSpec(level: level, baseScale: style.headingScale)
                    var headingSize = fontSize * spec.scale
                    if style.useBookStyles, let scale = blockStyle?.fontSizeScale {
                        headingSize = max(fontSize * 0.95, min(fontSize * 2.5, fontSize * CGFloat(scale)))
                    }
                    let headingWeight = (style.useBookStyles ? blockStyle?.fontWeight : nil) ?? spec.weight

                    let pStyle = NSMutableParagraphStyle()
                    if let align = blockStyle?.textAlign, style.useBookStyles || align == .center || align == .right {
                        pStyle.alignment = nsTextAlignment(from: align)
                    } else {
                        pStyle.alignment = level == 1 ? .natural : (alignment == .justified ? .natural : alignment)
                    }
                    pStyle.lineHeightMultiple = (style.useBookStyles ? blockStyle?.lineHeight.map { CGFloat($0) } : nil) ?? spec.lineHeight
                    pStyle.paragraphSpacingBefore = blockIdx == 0 ? 8 : max(spec.before, fontSize * spec.beforeEm)
                    let headingBottomBreathing = max(spec.after, fontSize * 0.75)
                    pStyle.paragraphSpacing = max(headingBottomBreathing, paragraphSpacing * 0.8)
                    pStyle.firstLineHeadIndent = 0
                    pStyle.lineBreakStrategy = .standard

                    if let box = boxMetrics {
                        applyBoxGeometry(box, to: pStyle, keepFirstLineIndent: false, extraBottomGap: headingBottomBreathing)
                    } else if style.useBookStyles {
                        applyCSSMargins(blockStyle, fontSize: fontSize, to: pStyle, isBodyParagraph: false, preserveBottomFloor: true)
                    }

                    var resolvedHeadingColor = spec.muted ? mutedColor : textColor
                    if style.useBookStyles, let hex = blockStyle?.colorHex,
                       let rawColor = CodeSyntaxHighlighter.nsColor(hex: hex) {
                        resolvedHeadingColor = adaptForegroundColor(
                            rawColor,
                            against: effectiveBg,
                            fallback: resolvedHeadingColor,
                            isDark: theme.isDark,
                            isMonochrome: isMonochromeTheme
                        )
                    }

                    var attrs: [NSAttributedString.Key: Any] = [
                        .foregroundColor: resolvedHeadingColor,
                        .paragraphStyle: pStyle,
                        .laplaceBlockIndex: blockIdx
                    ]
                    if let eid = blockStyle?.elementId, !eid.isEmpty {
                        attrs[.laplaceAnchorId] = eid
                    }
                    // Large Latin display type is tightened; CJK headings breathe a little.
                    let cssLetterKern: CGFloat? = style.useBookStyles ? blockStyle?.letterSpacingEm.map { CGFloat($0) * headingSize } : nil
                    let headingKern: CGFloat = cssLetterKern ?? (isCJK
                        ? headingSize * spec.cjkTracking
                        : (spec.latinTracking * headingSize) + userKern)
                    if headingKern != 0 { attrs[.kern] = headingKern }
                    if let box = boxMetrics {
                        addBoxAttributes(box, to: &attrs)
                    }
                    output.append(faces.attributed(
                        text,
                        size: headingSize,
                        weight: headingWeight,
                        italic: style.useBookStyles && (blockStyle?.isItalic == true),
                        attributes: attrs
                    ))

                case .paragraph(let runs):
                    let pStyle = NSMutableParagraphStyle()
                    let isLinkItem = blockStyle?.isLinkListItem == true
                    if isLinkItem {
                        if let align = blockStyle?.textAlign, align == .center || align == .right {
                            pStyle.alignment = nsTextAlignment(from: align)
                        } else {
                            pStyle.alignment = .natural
                        }
                    } else if style.textAlignment == .auto {
                        if let align = blockStyle?.textAlign, style.useBookStyles || align == .center || align == .right {
                            pStyle.alignment = nsTextAlignment(from: align)
                        } else {
                            pStyle.alignment = alignment
                        }
                    } else {
                        // Explicit user alignment (.left / .justify / .center / .right) ALWAYS wins on body prose.
                        pStyle.alignment = alignment
                    }

                    // Directly apply user's `style.lineHeight` on normal body prose so dragging the slider
                    // anywhere in 1.1...2.6 responds immediately even when EPUB CSS sets `p { line-height: ... }`.
                    // Still honor CSS `line-height` on TOC/link items and custom CSS boxes.
                    if isLinkItem {
                        let linkFloor = max(1.3, min(lineHeightMultiple, 1.55))
                        if style.useBookStyles, let cssLH = blockStyle?.lineHeight {
                            pStyle.lineHeightMultiple = max(1.3, min(1.55, CGFloat(cssLH)))
                        } else {
                            pStyle.lineHeightMultiple = linkFloor
                        }
                    } else if boxMetrics != nil, style.useBookStyles, let cssLH = blockStyle?.lineHeight {
                        pStyle.lineHeightMultiple = max(1.1, min(2.4, CGFloat(cssLH)))
                    } else {
                        pStyle.lineHeightMultiple = lineHeightMultiple
                    }
                    pStyle.paragraphSpacing = isLinkItem
                        ? max(5, min(paragraphSpacing, 9))
                        : paragraphSpacing

                    // Structural first-line indent:
                    // - NEVER indent TOC/link-list items or centered/right-aligned paragraphs.
                    // - Preserve genuine CSS `text-indent: 0` (without stripped leading U+3000) when `useBookStyles == true`.
                    // - On normal body prose, ALWAYS honor user `style.indent` (0...4em) so EPUB `p { text-indent: 2em; }`
                    //   never locks out setting indent to 0 or custom values.
                    let resolvedIndent: CGFloat
                    if isLinkItem || pStyle.alignment == .center || pStyle.alignment == .right {
                        resolvedIndent = 0
                    } else if style.useBookStyles, let cssIndent = blockStyle?.textIndentEm, cssIndent <= 0.01 {
                        resolvedIndent = 0
                    } else if boxMetrics != nil, style.useBookStyles, let cssIndent = blockStyle?.textIndentEm {
                        resolvedIndent = CGFloat(max(0, min(6.0, cssIndent))) * fontSize
                    } else {
                        resolvedIndent = (previousWasHeading && !isCJK) ? 0 : firstLineIndent
                    }
                    pStyle.firstLineHeadIndent = resolvedIndent
                    applyBodyParagraphTraits(pStyle)

                    if let box = boxMetrics {
                        applyBoxGeometry(box, to: pStyle, keepFirstLineIndent: resolvedIndent > 0)
                    } else if style.useBookStyles {
                        applyCSSMargins(blockStyle, fontSize: fontSize, to: pStyle, isBodyParagraph: !isLinkItem)
                    }

                    let effectiveKern = resolvedKern(for: pStyle, blockStyle: blockStyle)
                    let built = buildRunsAttributedString(
                        runs: runs,
                        blockIndex: blockIdx,
                        blockStyle: blockStyle,
                        faces: faces,
                        baseFont: baseFont,
                        boldFont: boldFont,
                        italicFont: italicFont,
                        boldItalicFont: boldItalicFont,
                        codeFont: inlineCodeFont,
                        textColor: textColor,
                        accentColor: accentColor,
                        backgroundColor: effectiveBg,
                        codeBackground: codeBackground,
                        paragraphStyle: pStyle,
                        kern: effectiveKern,
                        useBookStyles: style.useBookStyles,
                        isDark: theme.isDark,
                        isMonochrome: isMonochromeTheme,
                        footnotes: footnotes,
                        convert: convertText
                    )
                    if built.length > 0 {
                        let fullRange = NSRange(location: 0, length: built.length)
                        if let box = boxMetrics {
                            var boxAttrs: [NSAttributedString.Key: Any] = [:]
                            addBoxAttributes(box, to: &boxAttrs)
                            built.addAttributes(boxAttrs, range: fullRange)
                        }
                        if let eid = blockStyle?.elementId, !eid.isEmpty {
                            built.addAttribute(.laplaceAnchorId, value: eid, range: fullRange)
                        }
                    }
                    output.append(built)

                case .blockquote(let runs):
                    let pStyle = NSMutableParagraphStyle()
                    if style.textAlignment == .auto, let align = blockStyle?.textAlign, style.useBookStyles || align == .center || align == .right {
                        pStyle.alignment = nsTextAlignment(from: align)
                    } else {
                        pStyle.alignment = alignment == .justified ? .natural : alignment
                    }
                    if boxMetrics != nil, style.useBookStyles, let cssLH = blockStyle?.lineHeight {
                        pStyle.lineHeightMultiple = max(1.1, min(2.4, CGFloat(cssLH)))
                    } else {
                        pStyle.lineHeightMultiple = lineHeightMultiple
                    }
                    pStyle.paragraphSpacingBefore = 10
                    pStyle.paragraphSpacing = paragraphSpacing + 8
                    pStyle.headIndent = 26
                    pStyle.firstLineHeadIndent = 26
                    pStyle.tailIndent = -22
                    applyBodyParagraphTraits(pStyle)

                    // Quotes are set in a second voice: 楷体 for CJK, italic serif for Latin.
                    let quoteFont = faces.font(size: fontSize, italic: true)
                    let quoteBold = faces.font(size: fontSize, bold: true, italic: true)
                    let built = buildRunsAttributedString(
                        runs: runs,
                        blockIndex: blockIdx,
                        blockStyle: blockStyle,
                        faces: faces,
                        baseFont: quoteFont,
                        boldFont: quoteBold,
                        italicFont: quoteFont,
                        boldItalicFont: quoteBold,
                        codeFont: inlineCodeFont,
                        textColor: textColor.withAlphaComponent(0.82),
                        accentColor: accentColor,
                        backgroundColor: effectiveBg,
                        codeBackground: codeBackground,
                        paragraphStyle: pStyle,
                        kern: resolvedKern(for: pStyle, blockStyle: blockStyle),
                        useBookStyles: style.useBookStyles,
                        isDark: theme.isDark,
                        isMonochrome: isMonochromeTheme,
                        footnotes: footnotes,
                        convert: convertText,
                        quoteVoice: true
                    )
                    if built.length > 0 {
                        let fullRange = NSRange(location: 0, length: built.length)
                        var quoteAttrs: [NSAttributedString.Key: Any] = [
                            .laplaceBlockDecoration: "quote",
                            .laplaceDecorationFill: boxMetrics?.adaptedBackgroundColor ?? accentColor.withAlphaComponent(theme.isDark ? 0.12 : 0.075),
                            .laplaceDecorationAccent: (boxMetrics?.borderLeftHex.flatMap(CodeSyntaxHighlighter.nsColor(hex:))) ?? accentColor.withAlphaComponent(0.85)
                        ]
                        if let box = boxMetrics {
                            addBoxAttributes(box, to: &quoteAttrs)
                        }
                        if let eid = blockStyle?.elementId, !eid.isEmpty {
                            quoteAttrs[.laplaceAnchorId] = eid
                        }
                        built.addAttributes(quoteAttrs, range: fullRange)
                    }
                    output.append(built)

                case .codeBlock(let language, let code):
                    let codeFontSize = max(11.5, fontSize * 0.82)
                    let highlighted = NSMutableAttributedString(
                        attributedString: CodeSyntaxHighlighter.highlight(
                            code,
                            language: language,
                            palette: codePalette,
                            fontSize: codeFontSize
                        )
                    )
                    let fullRange = NSRange(location: 0, length: highlighted.length)
                    let headerHeight: CGFloat = 30
                    let labelText = codeLanguageLabel(language)
                    // Per-line paragraph styles so only the first/last line carry block spacing.
                    let ns = highlighted.string as NSString
                    var cursor = 0
                    while cursor < ns.length {
                        let paraRange = ns.paragraphRange(for: NSRange(location: cursor, length: 0))
                        let isFirst = paraRange.location == 0
                        let isLast = NSMaxRange(paraRange) >= ns.length
                        let p = NSMutableParagraphStyle()
                        p.alignment = .left
                        p.lineSpacing = max(3, codeFontSize * 0.34)
                        p.headIndent = 18
                        p.firstLineHeadIndent = 18
                        p.tailIndent = -18
                        p.lineBreakMode = .byCharWrapping
                        p.tabStops = (1...12).map { NSTextTab(textAlignment: .left, location: 18 + CGFloat($0) * codeFontSize * 2.4) }
                        p.defaultTabInterval = codeFontSize * 2.4
                        p.paragraphSpacingBefore = isFirst ? headerHeight + 14 : 0
                        p.paragraphSpacing = isLast ? max(28, paragraphSpacing + 18) : 0
                        highlighted.addAttribute(.paragraphStyle, value: p, range: paraRange)
                        cursor = NSMaxRange(paraRange)
                    }
                    highlighted.addAttributes([
                        .laplaceBlockDecoration: "code",
                        .laplaceDecorationFill: codeBlockBg,
                        .laplaceDecorationAccent: mutedColor,
                        .laplaceDecorationLabel: labelText,
                        .laplaceBlockIndex: blockIdx
                    ], range: fullRange)
                    if let eid = blockStyle?.elementId, !eid.isEmpty, fullRange.length > 0 {
                        highlighted.addAttribute(.laplaceAnchorId, value: eid, range: fullRange)
                    }
                    output.append(highlighted)

                case .image(let data, let alt, let caption):
                    let imageIdx = inlineImages.count
                    let imgStart = output.length

                    if let nsImage = NSImage(data: data), nsImage.size.width > 0 && nsImage.size.height > 0 {
                        let fittedSize = scaledImageSize(
                            original: nsImage.size,
                            maxWidth: max(120, maxImageWidth),
                            maxHeight: max(180, maxImageWidth * 1.35)
                        )
                        let attachment = NSTextAttachment()
                        attachment.image = roundedImage(
                            nsImage,
                            size: fittedSize,
                            radius: fittedSize.width < 160 ? 6 : 10,
                            edge: textColor.withAlphaComponent(theme.isDark ? 0.16 : 0.12)
                        )
                        attachment.bounds = CGRect(origin: .zero, size: fittedSize)

                        let hasCaption = !(caption?.isEmpty ?? true)
                        let pStyle = NSMutableParagraphStyle()
                        pStyle.alignment = .center
                        pStyle.paragraphSpacingBefore = 14
                        pStyle.paragraphSpacing = hasCaption ? 6 : max(18, paragraphSpacing + 6)

                        let attachStr = NSMutableAttributedString(attachment: attachment)
                        var attrs: [NSAttributedString.Key: Any] = [
                            .paragraphStyle: pStyle,
                            .laplaceImageIndex: imageIdx,
                            .laplaceImageAlt: alt,
                            .laplaceBlockIndex: blockIdx
                        ]
                        if let caption, !caption.isEmpty {
                            attrs[.laplaceImageCaption] = caption
                        }
                        if let eid = blockStyle?.elementId, !eid.isEmpty {
                            attrs[.laplaceAnchorId] = eid
                        }
                        attachStr.addAttributes(attrs, range: NSRange(location: 0, length: attachStr.length))
                        output.append(attachStr)

                        let imgRange = NSRange(location: imgStart, length: attachStr.length)
                        inlineImages.append(InlineImageItem(
                            index: imageIdx,
                            data: data,
                            alt: alt,
                            caption: caption,
                            range: imgRange
                        ))
                    } else if !alt.isEmpty {
                        let pStyle = NSMutableParagraphStyle()
                        pStyle.alignment = .center
                        pStyle.paragraphSpacing = paragraphSpacing
                        output.append(NSAttributedString(string: "[\(convertText(alt))]", attributes: [
                            .font: italicFont,
                            .foregroundColor: mutedColor,
                            .paragraphStyle: pStyle,
                            .laplaceBlockIndex: blockIdx
                        ]))
                    }

                    if let caption, !caption.isEmpty {
                        let capStyle = NSMutableParagraphStyle()
                        capStyle.alignment = .center
                        capStyle.lineHeightMultiple = 1.35
                        capStyle.paragraphSpacing = max(18, paragraphSpacing + 6)
                        capStyle.headIndent = 24
                        capStyle.firstLineHeadIndent = 24
                        capStyle.tailIndent = -24
                        output.append(faces.attributed(
                            "\n" + convertText(caption),
                            size: max(12, fontSize * 0.8),
                            italic: true,
                            attributes: [
                                .foregroundColor: mutedColor,
                                .kern: isCJK ? 0.6 : 0.1,
                                .paragraphStyle: capStyle,
                                .laplaceBlockIndex: blockIdx
                            ]
                        ))
                    }

                case .listItem(let ordered, let index, let runs):
                    let suppressMarker = blockStyle?.suppressListMarker == true
                    let nestingIndent = CGFloat(max(0, min(6, blockStyle?.listNestingLevel ?? 0))) * max(18, fontSize * 1.15)
                    let pStyle = NSMutableParagraphStyle()
                    if style.textAlignment == .auto, let align = blockStyle?.textAlign, style.useBookStyles || align == .center || align == .right {
                        pStyle.alignment = nsTextAlignment(from: align)
                    } else {
                        pStyle.alignment = alignment == .justified ? .natural : alignment
                    }
                    if boxMetrics != nil, style.useBookStyles, let cssLH = blockStyle?.lineHeight {
                        pStyle.lineHeightMultiple = max(1.1, min(2.4, CGFloat(cssLH)))
                    } else {
                        pStyle.lineHeightMultiple = lineHeightMultiple
                    }
                    pStyle.paragraphSpacing = max(4, paragraphSpacing * 0.5)

                    if suppressMarker {
                        pStyle.firstLineHeadIndent = nestingIndent
                        pStyle.headIndent = nestingIndent
                    } else {
                        let markerWidth: CGFloat = ordered ? max(30, fontSize * 1.7) : 26
                        let baseLeft = 6 + nestingIndent
                        pStyle.firstLineHeadIndent = baseLeft
                        pStyle.headIndent = baseLeft + markerWidth
                        pStyle.tabStops = [NSTextTab(textAlignment: .left, location: baseLeft + markerWidth)]
                        pStyle.defaultTabInterval = baseLeft + markerWidth
                    }
                    applyBodyParagraphTraits(pStyle)

                    if let box = boxMetrics {
                        applyBoxGeometry(box, to: pStyle, keepFirstLineIndent: !suppressMarker)
                    } else if style.useBookStyles {
                        applyCSSMargins(blockStyle, fontSize: fontSize, to: pStyle)
                    }

                    let itemCombined = NSMutableAttributedString()
                    if !suppressMarker {
                        let marker = ordered ? "\(index).\t" : "•\t"
                        let markerFont = ordered
                            ? faces.font(size: fontSize * 0.94, bold: true)
                            : faces.font(size: fontSize * 1.05, bold: true)
                        let prefixAttr = NSAttributedString(string: marker, attributes: [
                            .font: markerFont,
                            .foregroundColor: accentColor.withAlphaComponent(0.9),
                            .paragraphStyle: pStyle,
                            .laplaceBlockIndex: blockIdx
                        ])
                        itemCombined.append(prefixAttr)
                    }

                    let built = buildRunsAttributedString(
                        runs: runs,
                        blockIndex: blockIdx,
                        blockStyle: blockStyle,
                        faces: faces,
                        baseFont: baseFont,
                        boldFont: boldFont,
                        italicFont: italicFont,
                        boldItalicFont: boldItalicFont,
                        codeFont: inlineCodeFont,
                        textColor: textColor,
                        accentColor: accentColor,
                        backgroundColor: effectiveBg,
                        codeBackground: codeBackground,
                        paragraphStyle: pStyle,
                        kern: resolvedKern(for: pStyle, blockStyle: blockStyle),
                        useBookStyles: style.useBookStyles,
                        isDark: theme.isDark,
                        isMonochrome: isMonochromeTheme,
                        footnotes: footnotes,
                        convert: convertText
                    )
                    itemCombined.append(built)

                    if itemCombined.length > 0 {
                        let fullRange = NSRange(location: 0, length: itemCombined.length)
                        if let box = boxMetrics {
                            var boxAttrs: [NSAttributedString.Key: Any] = [:]
                            addBoxAttributes(box, to: &boxAttrs)
                            itemCombined.addAttributes(boxAttrs, range: fullRange)
                        }
                        if let eid = blockStyle?.elementId, !eid.isEmpty {
                            itemCombined.addAttribute(.laplaceAnchorId, value: eid, range: fullRange)
                        }
                    }
                    output.append(itemCombined)

                case .horizontalRule:
                    let pStyle = NSMutableParagraphStyle()
                    pStyle.alignment = .center
                    pStyle.paragraphSpacingBefore = 16
                    pStyle.paragraphSpacing = max(20, paragraphSpacing + 8)
                    // A quiet three-dot section break instead of a heavy rule.
                    output.append(NSAttributedString(string: "•   •   •", attributes: [
                        .font: NSFont.systemFont(ofSize: max(11, fontSize * 0.6), weight: .regular),
                        .foregroundColor: mutedColor.withAlphaComponent(0.5),
                        .paragraphStyle: pStyle,
                        .laplaceBlockIndex: blockIdx
                    ]))

                case .table(let headers, let rows):
                    let tableSize = max(12, fontSize * 0.82)
                    let tableFont = faces.font(size: tableSize)
                    let headerFont = faces.font(size: tableSize, bold: true)
                    let cellPad: CGFloat = 28
                    let leftPad: CGFloat = 16

                    // Column geometry from measured cell widths (tab stops).
                    var allRows: [[String]] = []
                    if !headers.isEmpty { allRows.append(headers.map { convertText($0) }) }
                    allRows.append(contentsOf: rows.map { $0.map { convertText($0) } })
                    let columnCount = allRows.map(\.count).max() ?? 0
                    var widths = [CGFloat](repeating: 0, count: columnCount)
                    for (rIdx, row) in allRows.enumerated() {
                        let f = (rIdx == 0 && !headers.isEmpty) ? headerFont : tableFont
                        for (cIdx, cell) in row.enumerated() {
                            let measured = faces.attributed(cell, size: tableSize, bold: rIdx == 0 && !headers.isEmpty, attributes: [:])
                            _ = f
                            let w = measured.size().width
                            widths[cIdx] = max(widths[cIdx], ceil(w))
                        }
                    }
                    var stops: [NSTextTab] = []
                    var runningX = leftPad
                    for c in 0..<columnCount {
                        runningX += widths[c] + cellPad
                        if c < columnCount - 1 {
                            stops.append(NSTextTab(textAlignment: .left, location: runningX))
                        }
                    }

                    let tableStr = NSMutableAttributedString()
                    for (rIdx, row) in allRows.enumerated() {
                        let isHeader = rIdx == 0 && !headers.isEmpty
                        let isFirst = rIdx == 0
                        let isLast = rIdx == allRows.count - 1
                        let p = NSMutableParagraphStyle()
                        p.alignment = .left
                        p.lineSpacing = 4
                        p.lineHeightMultiple = 1.35
                        p.firstLineHeadIndent = leftPad
                        p.headIndent = leftPad
                        p.tailIndent = -14
                        p.tabStops = stops
                        p.defaultTabInterval = 60
                        p.paragraphSpacingBefore = isFirst ? 16 : 6
                        p.paragraphSpacing = isLast ? max(22, paragraphSpacing + 10) : 6
                        let line = row.joined(separator: "\t") + (isLast ? "" : "\n")
                        tableStr.append(faces.attributed(line, size: tableSize, bold: isHeader, attributes: [
                            .foregroundColor: isHeader ? textColor : textColor.withAlphaComponent(0.92),
                            .paragraphStyle: p,
                            .laplaceBlockIndex: blockIdx
                        ]))
                    }
                    tableStr.addAttributes([
                        .laplaceBlockDecoration: headers.isEmpty ? "table" : "table-header",
                        .laplaceDecorationFill: codeBackground.withAlphaComponent(theme.isDark ? 0.07 : 0.045),
                        .laplaceDecorationAccent: textColor.withAlphaComponent(0.3)
                    ], range: NSRange(location: 0, length: tableStr.length))
                    output.append(tableStr)

                case .footnote(let id, let rawText):
                    let pStyle = NSMutableParagraphStyle()
                    pStyle.alignment = .left
                    pStyle.lineHeightMultiple = max(1.3, lineHeightMultiple * 0.92)
                    pStyle.headIndent = 22
                    pStyle.firstLineHeadIndent = 0
                    pStyle.paragraphSpacing = max(6, paragraphSpacing * 0.6)

                    let text = "[\(id)] \(convertText(rawText))"
                    output.append(faces.attributed(text, size: max(12, fontSize * 0.84), attributes: [
                        .foregroundColor: mutedColor,
                        .paragraphStyle: pStyle,
                        .laplaceFootnoteId: id,
                        .laplaceFootnoteText: rawText,
                        .laplaceAnchorId: id,
                        .laplaceBlockIndex: blockIdx
                    ]))
                }
            }

            // Append bilingual / translated paragraph when active
            if renderTranslated, let translated = translation {
                if renderOriginal && output.length > 0 {
                    var sepAttrs: [NSAttributedString.Key: Any] = [
                        .font: (output.attribute(.font, at: output.length - 1, effectiveRange: nil) as? NSFont) ?? baseFont,
                        .foregroundColor: textColor
                    ]
                    if let lastParaStyle = output.attribute(.paragraphStyle, at: output.length - 1, effectiveRange: nil) as? NSParagraphStyle {
                        sepAttrs[.paragraphStyle] = lastParaStyle
                    }
                    output.append(NSAttributedString(string: "\n", attributes: sepAttrs))
                }
                let isBilingual = translationMode == .bilingual
                let transStyle = NSMutableParagraphStyle()
                transStyle.alignment = alignment == .justified ? .natural : alignment
                transStyle.lineHeightMultiple = lineHeightMultiple
                transStyle.paragraphSpacing = paragraphSpacing
                transStyle.firstLineHeadIndent = isBilingual ? 0 : firstLineIndent
                transStyle.lineBreakStrategy = .standard
                if isBilingual {
                    transStyle.headIndent = 16
                    transStyle.firstLineHeadIndent = 16
                    transStyle.paragraphSpacingBefore = 2
                }
                let transSize = isBilingual ? max(12, fontSize * 0.93) : fontSize
                let transColor = isBilingual ? mutedColor : textColor
                var transAttrs: [NSAttributedString.Key: Any] = [
                    .foregroundColor: transColor,
                    .paragraphStyle: transStyle,
                    .laplaceBlockIndex: blockIdx,
                    .laplaceIsTranslation: true
                ]
                if isBilingual {
                    transAttrs[.laplaceBlockDecoration] = "bar"
                    transAttrs[.laplaceDecorationAccent] = accentColor.withAlphaComponent(0.55)
                }
                output.append(faces.attributed(convertText(translated), size: transSize, attributes: transAttrs))
            }

            previousWasHeading = thisIsHeading

            let blockEnd = output.length
            let bRange = NSRange(location: blockStart, length: max(0, blockEnd - blockStart))
            blockRanges[blockIdx] = bRange
            if let eid = blockStyle?.elementId, !eid.isEmpty, anchorRanges[eid] == nil {
                anchorRanges[eid] = bRange
            }
        }

        // Index chapter-level anchorBlockIndices into anchorRanges
        for (aid, bIdx) in anchorBlockIndices where anchorRanges[aid] == nil {
            if let r = blockRanges[bIdx] {
                anchorRanges[aid] = r
            }
        }
        // Index any run-level .laplaceAnchorId ranges
        if output.length > 0 {
            output.enumerateAttribute(.laplaceAnchorId, in: NSRange(location: 0, length: output.length)) { val, range, _ in
                if let aid = val as? String, !aid.isEmpty, anchorRanges[aid] == nil {
                    anchorRanges[aid] = range
                }
            }
        }

        // Apply book highlights, underlines, and wavy underlines
        let noteRanges = applyNotes(
            notes,
            to: output,
            chapterIndex: chapterIndex,
            theme: theme,
            chineseConversion: style.chineseConversion
        )

        return ChapterRenderResult(
            attributedString: output,
            blockRanges: blockRanges,
            inlineImages: inlineImages,
            footnotes: footnotes,
            noteRanges: noteRanges,
            anchorRanges: anchorRanges
        )
    }

    // MARK: - CSS Box Metrics & Decoration Attributes

    private struct ResolvedBoxMetrics {
        let backgroundHex: String?
        let adaptedBackgroundColor: NSColor?
        let borderLeftHex: String?
        let borderLeftWidth: CGFloat?
        let borderRightHex: String?
        let borderRightWidth: CGFloat?
        let borderTopHex: String?
        let borderTopWidth: CGFloat?
        let borderBottomHex: String?
        let borderBottomWidth: CGFloat?
        let uniformBorderHex: String?
        let uniformBorderWidth: CGFloat?
        let padding: NSEdgeInsets
        let marginTop: CGFloat
        let marginBottom: CGFloat
        let marginLeft: CGFloat
        let marginRight: CGFloat
    }

    private static func resolveBoxMetrics(
        blockStyle: BlockVisualStyle?,
        fontSize: CGFloat,
        useBookStyles: Bool,
        isDark: Bool,
        isMonochrome: Bool,
        themeBg: NSColor,
        textColor: NSColor
    ) -> ResolvedBoxMetrics? {
        guard useBookStyles, let bs = blockStyle, bs.hasBoxDecoration else { return nil }

        let hasAnyBorder = (bs.borderLeftWidth ?? 0) > 0
            || (bs.borderRightWidth ?? 0) > 0
            || (bs.borderTopWidth ?? 0) > 0
            || (bs.borderBottomWidth ?? 0) > 0
            || (bs.borderWidth ?? 0) > 0

        // Background color (skip pure-white page wrapper fills when there are no borders)
        var bgHex: String?
        var bgColor: NSColor?
        if let rawBgHex = bs.backgroundColorHex,
           let rawBg = CodeSyntaxHighlighter.nsColor(hex: rawBgHex) {
            let isPureWhite = isNearPureWhite(rawBg)
            if !isPureWhite || hasAnyBorder {
                let adapted = adaptBackgroundColor(rawBg, over: themeBg, isDark: isDark, isMonochrome: isMonochrome)
                bgColor = adapted
                bgHex = hexString(from: adapted)
            }
        }

        func resolveBorder(_ hex: String?, _ width: Double?, maxW: CGFloat) -> (String?, CGFloat?) {
            guard let w = width, w > 0 else { return (nil, nil) }
            let clamped = CGFloat(min(Double(maxW), max(0.75, w)))
            let baseColor = hex.flatMap(CodeSyntaxHighlighter.nsColor(hex:)) ?? textColor.withAlphaComponent(0.45)
            let adapted = adaptBorderColor(baseColor, over: themeBg, isDark: isDark, isMonochrome: isMonochrome)
            return (hexString(from: adapted), clamped)
        }

        let (leftHex, leftW) = resolveBorder(bs.borderLeftColorHex ?? bs.borderColorHex, bs.borderLeftWidth ?? bs.borderWidth, maxW: 18)
        let (rightHex, rightW) = resolveBorder(bs.borderRightColorHex ?? bs.borderColorHex, bs.borderRightWidth ?? bs.borderWidth, maxW: 6)
        let (topHex, topW) = resolveBorder(bs.borderTopColorHex ?? bs.borderColorHex, bs.borderTopWidth ?? bs.borderWidth, maxW: 8)
        let (bottomHex, bottomW) = resolveBorder(bs.borderBottomColorHex ?? bs.borderColorHex, bs.borderBottomWidth ?? bs.borderWidth, maxW: 8)
        let (uniHex, uniW) = resolveBorder(bs.borderColorHex, bs.borderWidth, maxW: 8)

        guard bgHex != nil || leftW != nil || rightW != nil || topW != nil || bottomW != nil || uniW != nil else {
            return nil
        }

        var padTop = CGFloat(max(0, min(3.5, bs.paddingTop ?? 0))) * fontSize
        var padBottom = CGFloat(max(0, min(3.5, bs.paddingBottom ?? 0))) * fontSize
        var padLeft = CGFloat(max(0, min(3.0, bs.paddingLeft ?? 0))) * fontSize
        var padRight = CGFloat(max(0, min(3.0, bs.paddingRight ?? 0))) * fontSize

        // Cap excessive CSS box padding proportionally (e.g. EasyPub `padding: 45px 5px 5px 5px`)
        // so shaded heading banners stay crisp and balanced in 2-column spreads.
        padTop = min(padTop, fontSize * 1.0)
        padBottom = min(padBottom, fontSize * 0.9)
        padLeft = min(padLeft, fontSize * 1.6)
        padRight = min(padRight, fontSize * 1.6)

        // Ensure breathing room so glyphs never collide with borders or shaded card edges
        if bgHex != nil {
            padTop = max(padTop, 10)
            padBottom = max(padBottom, 10)
            if padTop > padBottom * 1.4 {
                padBottom = max(padBottom, min(fontSize * 0.9, padTop * 0.75))
            }
            padLeft = max(padLeft, 12)
            padRight = max(padRight, 12)
        }
        if let lw = leftW, lw > 0 {
            padLeft = max(padLeft, 12)
            padTop = max(padTop, 3)
            padBottom = max(padBottom, 3)
        }
        if let rw = rightW, rw > 0 {
            padRight = max(padRight, 12)
        }

        let mTop = CGFloat(max(0, min(3.0, bs.marginTop ?? 0))) * fontSize
        let mBottom = CGFloat(max(0, min(3.0, bs.marginBottom ?? 0))) * fontSize
        let mLeft = CGFloat(max(0, min(4.0, bs.marginLeft ?? 0))) * fontSize
        let mRight = CGFloat(max(0, min(4.0, bs.marginRight ?? 0))) * fontSize

        return ResolvedBoxMetrics(
            backgroundHex: bgHex,
            adaptedBackgroundColor: bgColor,
            borderLeftHex: leftHex,
            borderLeftWidth: leftW,
            borderRightHex: rightHex,
            borderRightWidth: rightW,
            borderTopHex: topHex,
            borderTopWidth: topW,
            borderBottomHex: bottomHex,
            borderBottomWidth: bottomW,
            uniformBorderHex: uniHex,
            uniformBorderWidth: uniW,
            padding: NSEdgeInsets(top: padTop, left: padLeft, bottom: padBottom, right: padRight),
            marginTop: mTop,
            marginBottom: mBottom,
            marginLeft: mLeft,
            marginRight: mRight
        )
    }

    private static func applyBoxGeometry(
        _ box: ResolvedBoxMetrics,
        to pStyle: NSMutableParagraphStyle,
        keepFirstLineIndent: Bool,
        extraBottomGap: CGFloat = 4
    ) {
        let leftInset = box.marginLeft + (box.borderLeftWidth ?? 0) + box.padding.left
        let rightInset = box.marginRight + (box.borderRightWidth ?? 0) + box.padding.right

        let existingIndent = keepFirstLineIndent ? max(0, pStyle.firstLineHeadIndent - pStyle.headIndent) : 0
        pStyle.headIndent = max(pStyle.headIndent, leftInset)
        pStyle.firstLineHeadIndent = pStyle.headIndent + existingIndent
        if rightInset > 0 {
            pStyle.tailIndent = -rightInset
        }
        pStyle.paragraphSpacingBefore = max(pStyle.paragraphSpacingBefore, box.padding.top + max(4, box.marginTop))
        pStyle.paragraphSpacing = max(pStyle.paragraphSpacing, box.padding.bottom + max(extraBottomGap, box.marginBottom))
    }

    private static func applyCSSMargins(
        _ blockStyle: BlockVisualStyle?,
        fontSize: CGFloat,
        to pStyle: NSMutableParagraphStyle,
        isBodyParagraph: Bool = false,
        preserveBottomFloor: Bool = false
    ) {
        guard let bs = blockStyle else { return }
        if isBodyParagraph {
            // Normal body paragraphs: let user's `style.paragraphSpacing` control spacing cleanly (including 0pt).
            // Only honor substantial structural CSS vertical breaks (>= 1.6em, e.g. scene breaks/epigraphs),
            // so standard EPUB `p { margin: 1em 0; }` never locks out dragging `段落间距` down to 0pt.
            if let mt = bs.marginTop, mt >= 1.6 {
                pStyle.paragraphSpacingBefore = max(pStyle.paragraphSpacingBefore, CGFloat(min(3.0, mt)) * fontSize)
            }
            if let mb = bs.marginBottom, mb >= 1.6 {
                pStyle.paragraphSpacing = max(pStyle.paragraphSpacing, CGFloat(min(3.0, mb)) * fontSize)
            }
        } else {
            if let mt = bs.marginTop, mt > 0 {
                pStyle.paragraphSpacingBefore = max(pStyle.paragraphSpacingBefore, CGFloat(min(3.5, mt)) * fontSize)
            }
            if let mb = bs.marginBottom, mb >= 0 {
                if preserveBottomFloor {
                    if mb > 0 {
                        pStyle.paragraphSpacing = max(pStyle.paragraphSpacing, CGFloat(min(3.5, mb)) * fontSize)
                    }
                } else {
                    pStyle.paragraphSpacing = max(CGFloat(min(3.5, mb)) * fontSize, min(pStyle.paragraphSpacing, 4))
                }
            }
        }
        if let ml = bs.marginLeft, ml > 0 {
            let extra = CGFloat(min(5.0, ml)) * fontSize
            let indentDiff = max(0, pStyle.firstLineHeadIndent - pStyle.headIndent)
            pStyle.headIndent += extra
            pStyle.firstLineHeadIndent = pStyle.headIndent + indentDiff
        }
        if let mr = bs.marginRight, mr > 0 {
            pStyle.tailIndent = -(CGFloat(min(5.0, mr)) * fontSize)
        }
    }

    private static func addBoxAttributes(_ box: ResolvedBoxMetrics, to attrs: inout [NSAttributedString.Key: Any]) {
        if let bg = box.backgroundHex {
            attrs[.laplaceBlockBackgroundHex] = bg
        }
        if let hex = box.borderLeftHex, let w = box.borderLeftWidth {
            attrs[.laplaceBlockBorderLeftHex] = hex
            attrs[.laplaceBlockBorderLeftWidth] = w
        }
        if let hex = box.borderRightHex, let w = box.borderRightWidth {
            attrs[.laplaceBlockBorderRightHex] = hex
            attrs[.laplaceBlockBorderRightWidth] = w
        }
        if let hex = box.borderTopHex, let w = box.borderTopWidth {
            attrs[.laplaceBlockBorderTopHex] = hex
            attrs[.laplaceBlockBorderTopWidth] = w
        }
        if let hex = box.borderBottomHex, let w = box.borderBottomWidth {
            attrs[.laplaceBlockBorderBottomHex] = hex
            attrs[.laplaceBlockBorderBottomWidth] = w
        }
        if let hex = box.uniformBorderHex, let w = box.uniformBorderWidth {
            attrs[.laplaceBlockBorderHex] = hex
            attrs[.laplaceBlockBorderWidth] = w
        }
        attrs[.laplaceBlockPadding] = box.padding
    }

    // MARK: - Inline Runs Builder

    private static func buildRunsAttributedString(
        runs: [TextRun],
        blockIndex: Int,
        blockStyle: BlockVisualStyle? = nil,
        faces: Typography,
        baseFont: NSFont,
        boldFont: NSFont,
        italicFont: NSFont,
        boldItalicFont: NSFont,
        codeFont: NSFont,
        textColor: NSColor,
        accentColor: NSColor,
        backgroundColor: NSColor,
        codeBackground: NSColor,
        paragraphStyle: NSParagraphStyle,
        kern: CGFloat,
        useBookStyles: Bool,
        isDark: Bool = false,
        isMonochrome: Bool = false,
        footnotes: [String: String],
        convert: (String) -> String,
        quoteVoice: Bool = false
    ) -> NSMutableAttributedString {
        let result = NSMutableAttributedString()
        let isLinkListItem = blockStyle?.isLinkListItem == true

        for run in runs {
            let displayText = convert(run.text)
            guard !displayText.isEmpty else { continue }

            let effectiveScale: CGFloat
            if useBookStyles, let s = run.fontSizeScale ?? blockStyle?.fontSizeScale, abs(s - 1.0) > 0.03 {
                effectiveScale = CGFloat(max(0.65, min(2.4, s)))
            } else {
                effectiveScale = 1.0
            }
            let runPointSize = max(10, min(48, baseFont.pointSize * effectiveScale))
            let runBold = run.isBold || (useBookStyles && ((run.fontWeight ?? blockStyle?.fontWeight ?? 400) >= 600))
            let runItalic = run.isItalic || quoteVoice || (useBookStyles && (blockStyle?.isItalic == true))

            let chosenFont: NSFont
            if run.isCode {
                chosenFont = effectiveScale == 1.0
                    ? codeFont
                    : NSFont.monospacedSystemFont(ofSize: max(10, runPointSize * 0.86), weight: .regular)
            } else if effectiveScale != 1.0 {
                chosenFont = faces.font(size: runPointSize, weight: run.fontWeight ?? blockStyle?.fontWeight, bold: runBold, italic: runItalic)
            } else if runBold && runItalic {
                chosenFont = boldItalicFont
            } else if runBold {
                chosenFont = boldFont
            } else if runItalic {
                chosenFont = italicFont
            } else {
                chosenFont = baseFont
            }

            var resolvedColor = textColor
            var hasCSSColor = false
            if useBookStyles, let hex = run.colorHex ?? blockStyle?.colorHex,
               let customColor = CodeSyntaxHighlighter.nsColor(hex: hex) {
                resolvedColor = adaptForegroundColor(
                    customColor,
                    against: backgroundColor,
                    fallback: textColor,
                    isDark: isDark,
                    isMonochrome: isMonochrome
                )
                hasCSSColor = true
            }

            var attrs: [NSAttributedString.Key: Any] = [
                .font: chosenFont,
                .foregroundColor: resolvedColor,
                .paragraphStyle: paragraphStyle,
                .laplaceBlockIndex: blockIndex
            ]

            if kern != 0 && !run.isCode {
                attrs[.kern] = kern
            }
            if run.isCode {
                attrs[.backgroundColor] = codeBackground
            } else if useBookStyles, let inlineBgHex = run.backgroundColorHex,
                      let rawInlineBg = CodeSyntaxHighlighter.nsColor(hex: inlineBgHex),
                      !isNearPureWhite(rawInlineBg) {
                let adaptedInlineBg = adaptBackgroundColor(rawInlineBg, over: backgroundColor, isDark: isDark, isMonochrome: isMonochrome)
                attrs[.backgroundColor] = adaptedInlineBg
            }
            if run.isUnderline && run.textDecorationNone != true {
                attrs[.underlineStyle] = NSUnderlineStyle.single.rawValue
            }
            if run.isStrikethrough {
                attrs[.strikethroughStyle] = NSUnderlineStyle.single.rawValue
            }
            if let eid = run.elementId, !eid.isEmpty {
                attrs[.laplaceAnchorId] = eid
            }

            // Hyperlinks: NEVER let AppKit `.link` clobber EPUB CSS colors or force harsh blue underlines on internal links!
            if let href = run.linkHref, !href.isEmpty {
                let lower = href.lowercased()
                let isExternal = lower.hasPrefix("http://") || lower.hasPrefix("https://") || lower.hasPrefix("mailto:")
                let suppressUnderline = (run.textDecorationNone == true) || (blockStyle?.textDecorationNone == true) || isLinkListItem

                attrs[.laplaceInternalHref] = href

                if !hasCSSColor {
                    if isLinkListItem {
                        // Subtle, literary ink tint for unstyled TOC items (never harsh browser blue)
                        attrs[.foregroundColor] = isMonochrome
                            ? textColor
                            : blend(accentColor, over: textColor, amount: 0.22)
                    } else {
                        attrs[.foregroundColor] = isMonochrome
                            ? textColor
                            : blend(accentColor, over: textColor, amount: 0.72)
                    }
                }

                if suppressUnderline && !run.isUnderline {
                    attrs.removeValue(forKey: .underlineStyle)
                    attrs.removeValue(forKey: .underlineColor)
                } else if !suppressUnderline {
                    attrs[.underlineStyle] = NSUnderlineStyle.single.rawValue
                    attrs[.underlineColor] = (attrs[.foregroundColor] as? NSColor ?? accentColor).withAlphaComponent(0.40)
                }

                // Only attach AppKit `.link` for external web/mail URLs so internal EPUB links stay 100% faithfully styled!
                if isExternal {
                    if let url = URL(string: href) {
                        attrs[.link] = url
                    } else {
                        attrs[.link] = href
                    }
                }
            }

            // Footnote superscript marker: small, semibold, accent coloured, raised.
            if let fnRef = run.footnoteRef, !fnRef.isEmpty {
                let fnFont = NSFont.systemFont(ofSize: max(10, baseFont.pointSize * 0.64), weight: .semibold)
                attrs[.font] = fnFont
                attrs[.baselineOffset] = baseFont.pointSize * 0.40
                attrs[.foregroundColor] = isMonochrome ? textColor : accentColor
                attrs[.kern] = 0.4
                attrs.removeValue(forKey: .underlineStyle)
                attrs.removeValue(forKey: .underlineColor)
                attrs[.laplaceFootnoteId] = fnRef
                if let fnText = footnotes[fnRef] {
                    attrs[.laplaceFootnoteText] = fnText
                }
            }

            // CJK Ruby annotation via CoreText CTRubyAnnotation
            if let rubyText = run.rubyText, !rubyText.isEmpty {
                let convertedRuby = convert(rubyText)
                attrs[.laplaceRubyText] = convertedRuby
                var textArray: [Unmanaged<CFString>?] = [
                    Unmanaged.passUnretained(convertedRuby as CFString),
                    nil,
                    nil,
                    nil
                ]
                let rubyAnnotation = CTRubyAnnotationCreate(
                    .auto,
                    .auto,
                    0.5,
                    &textArray
                )
                attrs[NSAttributedString.Key(kCTRubyAnnotationAttributeName as String)] = rubyAnnotation
            }

            let isPlainTextRun = !run.isCode && run.footnoteRef == nil && (run.rubyText ?? "").isEmpty
            if faces.usesAutomaticFace && isPlainTextRun {
                attrs[.font] = nil
                result.append(faces.attributed(
                    displayText,
                    size: runPointSize,
                    weight: run.fontWeight ?? blockStyle?.fontWeight,
                    bold: runBold,
                    italic: runItalic,
                    attributes: attrs
                ))
            } else {
                if faces.usesAutomaticFace && !run.isCode && run.footnoteRef == nil {
                    attrs[.font] = faces.cjkFont(size: runPointSize, weight: run.fontWeight ?? blockStyle?.fontWeight, bold: runBold, italic: runItalic)
                }
                result.append(NSAttributedString(string: displayText, attributes: attrs))
            }
        }

        return result
    }

    // MARK: - Typography (font pairing)

    enum ScriptKind { case latin, cjk }

    /// Resolves the reader's typefaces. When the reader hasn't picked a font (`"System"`), body text is set in a
    /// serif pairing: New York for Latin glyphs and Songti SC (宋体) for CJK glyphs; emphasis & quotes use 楷体
    /// (CJK has no true italics). Fonts are assigned per script segment (not via cascade lists) so the
    /// result is deterministic in TextKit.
    final class Typography {
        let family: String
        let weight: Int
        let isCJK: Bool
        private var cache: [String: NSFont] = [:]

        init(family: String, weight: Int, isCJK: Bool) {
            self.family = family
            self.weight = weight
            self.isCJK = isCJK
        }

        var usesAutomaticFace: Bool {
            let trimmed = family.trimmingCharacters(in: .whitespacesAndNewlines)
            return trimmed.isEmpty || trimmed == "System"
        }

        /// Primary (Latin) face.
        func font(size: CGFloat, weight overrideWeight: Int? = nil, bold: Bool = false, italic: Bool = false) -> NSFont {
            var w = overrideWeight ?? weight
            if bold { w = max(w + 200, 650) }
            let key = "L|\(size)|\(w)|\(italic)"
            if let hit = cache[key] { return hit }
            let resolved: NSFont
            if usesAutomaticFace {
                resolved = AttributedChapterBuilder.newYork(size: size, weight: w, italic: italic)
            } else {
                var f = AttributedChapterBuilder.resolveFont(family: family, size: size, weight: w)
                if italic { f = AttributedChapterBuilder.makeItalicFont(from: f) }
                resolved = f
            }
            cache[key] = resolved
            return resolved
        }

        /// CJK face used in automatic mode.
        func cjkFont(size: CGFloat, weight overrideWeight: Int? = nil, bold: Bool = false, italic: Bool = false) -> NSFont {
            var w = overrideWeight ?? weight
            if bold { w = max(w + 200, 650) }
            let key = "C|\(size)|\(w)|\(italic)"
            if let hit = cache[key] { return hit }
            let resolved = AttributedChapterBuilder.cjkSerif(size: italic ? size * 1.05 : size, bold: w >= 600, kai: italic)
            cache[key] = resolved
            return resolved
        }

        /// Builds an attributed string for `text`, assigning a font per script segment in automatic mode.
        func attributed(
            _ text: String,
            size: CGFloat,
            weight overrideWeight: Int? = nil,
            bold: Bool = false,
            italic: Bool = false,
            attributes: [NSAttributedString.Key: Any]
        ) -> NSAttributedString {
            guard usesAutomaticFace else {
                var attrs = attributes
                attrs[.font] = font(size: size, weight: overrideWeight, bold: bold, italic: italic)
                return NSAttributedString(string: text, attributes: attrs)
            }
            let result = NSMutableAttributedString()
            for (segment, script) in AttributedChapterBuilder.scriptSegments(of: text) {
                var attrs = attributes
                attrs[.font] = script == .cjk
                    ? cjkFont(size: size, weight: overrideWeight, bold: bold, italic: italic)
                    : font(size: size, weight: overrideWeight, bold: bold, italic: italic)
                result.append(NSAttributedString(string: segment, attributes: attrs))
            }
            return result
        }
    }

    fileprivate static func newYork(size: CGFloat, weight: Int, italic: Bool) -> NSFont {
        let system = NSFont.systemFont(ofSize: size, weight: mapFontWeight(weight))
        var descriptor = system.fontDescriptor.withDesign(.serif) ?? system.fontDescriptor
        if italic {
            descriptor = descriptor.withSymbolicTraits(descriptor.symbolicTraits.union(.italic))
        }
        return NSFont(descriptor: descriptor, size: size) ?? system
    }

    fileprivate static func cjkSerif(size: CGFloat, bold: Bool, kai: Bool) -> NSFont {
        var descriptor = NSFontDescriptor(fontAttributes: [.family: kai ? "Kaiti SC" : "Songti SC"])
        if bold { descriptor = descriptor.withSymbolicTraits(.bold) }
        return NSFont(descriptor: descriptor, size: size)
            ?? NSFont.systemFont(ofSize: size, weight: bold ? .semibold : .regular)
    }

    private static func scriptOf(_ scalar: Unicode.Scalar) -> ScriptKind? {
        switch scalar.value {
        case 0x4E00...0x9FFF, 0x3400...0x4DBF, 0x20000...0x2FFFF, 0xF900...0xFAFF,
             0x3000...0x303F, 0x3040...0x30FF, 0x31F0...0x31FF, 0xAC00...0xD7AF,
             0xFF00...0xFFEF, 0xFE30...0xFE4F, 0x2E80...0x2FDF:
            return .cjk
        case 0x0030...0x0039, 0x0041...0x005A, 0x0061...0x007A, 0x00C0...0x024F, 0x0370...0x04FF:
            return .latin
        default:
            return nil
        }
    }

    /// Splits text into contiguous same-script segments; neutral characters join the preceding segment.
    fileprivate static func scriptSegments(of text: String) -> [(String, ScriptKind)] {
        guard !text.isEmpty else { return [] }
        var segments: [(String, ScriptKind)] = []
        var current = ""
        var currentScript: ScriptKind?
        var pendingNeutral = ""
        for scalar in text.unicodeScalars {
            if let kind = scriptOf(scalar) {
                if currentScript == nil {
                    currentScript = kind
                    current = pendingNeutral + String(scalar)
                    pendingNeutral = ""
                } else if currentScript == kind {
                    current += pendingNeutral + String(scalar)
                    pendingNeutral = ""
                } else {
                    // Script switch: neutral run stays with the previous script unless it is opening punctuation.
                    segments.append((current + pendingNeutral, currentScript!))
                    pendingNeutral = ""
                    current = String(scalar)
                    currentScript = kind
                }
            } else {
                pendingNeutral.unicodeScalars.append(scalar)
            }
        }
        if currentScript == nil {
            segments.append((pendingNeutral, .latin))
        } else {
            segments.append((current + pendingNeutral, currentScript!))
        }
        return segments
    }

    /// True when the sample of blocks is predominantly CJK text.
    private static func detectCJK(in blocks: [ContentBlock]) -> Bool {
        var cjk = 0
        var letters = 0
        var sampled = 0
        outer: for block in blocks {
            let text: String
            switch block {
            case .paragraph(let runs), .blockquote(let runs), .listItem(_, _, let runs):
                text = runs.map(\.text).joined()
            case .heading(_, let t):
                text = t
            default:
                continue
            }
            for scalar in text.unicodeScalars {
                let v = scalar.value
                if (0x4E00...0x9FFF).contains(v) || (0x3400...0x4DBF).contains(v)
                    || (0x3040...0x30FF).contains(v) || (0xAC00...0xD7AF).contains(v)
                {
                    cjk += 1
                    letters += 1
                } else if scalar.properties.isAlphabetic {
                    letters += 1
                }
                sampled += 1
                if sampled > 1_200 { break outer }
            }
        }
        guard letters > 0 else { return false }
        return Double(cjk) / Double(letters) > 0.22
    }

    private struct HeadingSpec {
        let scale: CGFloat
        let weight: Int
        let lineHeight: CGFloat
        let before: CGFloat
        let beforeEm: CGFloat
        let after: CGFloat
        let latinTracking: CGFloat
        let cjkTracking: CGFloat
        let muted: Bool
    }

    private static func headingSpec(level: Int, baseScale: Double) -> HeadingSpec {
        let base = CGFloat(max(1.1, min(2.2, baseScale)))
        switch level {
        case 1:
            return HeadingSpec(scale: base * 1.22, weight: 700, lineHeight: 1.22, before: 30, beforeEm: 1.6,
                               after: 20, latinTracking: -0.012, cjkTracking: 0.05, muted: false)
        case 2:
            return HeadingSpec(scale: base * 1.0, weight: 700, lineHeight: 1.28, before: 28, beforeEm: 1.4,
                               after: 12, latinTracking: -0.008, cjkTracking: 0.04, muted: false)
        case 3:
            return HeadingSpec(scale: max(1.14, base * 0.88), weight: 600, lineHeight: 1.32, before: 22, beforeEm: 1.1,
                               after: 8, latinTracking: -0.004, cjkTracking: 0.03, muted: false)
        case 4:
            return HeadingSpec(scale: max(1.08, base * 0.8), weight: 600, lineHeight: 1.36, before: 18, beforeEm: 0.9,
                               after: 6, latinTracking: 0, cjkTracking: 0.02, muted: false)
        default:
            return HeadingSpec(scale: 1.02, weight: 600, lineHeight: 1.4, before: 16, beforeEm: 0.8,
                               after: 4, latinTracking: 0.02, cjkTracking: 0.04, muted: true)
        }
    }

    private static func codeLanguageLabel(_ language: String?) -> String {
        let raw = (language ?? "")
            .replacingOccurrences(of: "language-", with: "")
            .replacingOccurrences(of: "lang-", with: "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard !raw.isEmpty else { return "代码" }
        let first = raw.split(separator: " ").first.map(String.init) ?? raw
        return first.uppercased()
    }

    // MARK: - Colour helpers

    private static func blend(_ top: NSColor, over bottom: NSColor, amount: CGFloat) -> NSColor {
        let t = top.usingColorSpace(.sRGB) ?? top
        let b = bottom.usingColorSpace(.sRGB) ?? bottom
        let a = max(0, min(1, amount))
        return NSColor(
            srgbRed: t.redComponent * a + b.redComponent * (1 - a),
            green: t.greenComponent * a + b.greenComponent * (1 - a),
            blue: t.blueComponent * a + b.blueComponent * (1 - a),
            alpha: 1
        )
    }

    private static func relativeLuminance(_ color: NSColor) -> CGFloat {
        let c = color.usingColorSpace(.sRGB) ?? color
        func lin(_ v: CGFloat) -> CGFloat { v <= 0.03928 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4) }
        return 0.2126 * lin(c.redComponent) + 0.7152 * lin(c.greenComponent) + 0.0722 * lin(c.blueComponent)
    }

    private static func contrastRatio(_ a: NSColor, _ b: NSColor) -> CGFloat {
        let la = relativeLuminance(a)
        let lb = relativeLuminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private static func isNearPureWhite(_ color: NSColor) -> Bool {
        let c = color.usingColorSpace(.sRGB) ?? color
        return c.alphaComponent >= 0.95 && c.redComponent >= 0.97 && c.greenComponent >= 0.97 && c.blueComponent >= 0.97
    }

    private static func hexString(from color: NSColor) -> String {
        let c = color.usingColorSpace(.sRGB) ?? color
        let r = max(0, min(255, Int(round(c.redComponent * 255.0))))
        let g = max(0, min(255, Int(round(c.greenComponent * 255.0))))
        let b = max(0, min(255, Int(round(c.blueComponent * 255.0))))
        let a = max(0, min(255, Int(round(c.alphaComponent * 255.0))))
        if a < 254 {
            return String(format: "#%02X%02X%02X%02X", r, g, b, a)
        }
        return String(format: "#%02X%02X%02X", r, g, b)
    }

    /// Adapts an EPUB CSS foreground color so it stays faithful on light themes while preserving its hue
    /// and achieving WCAG-readable contrast (`>= 4.5`) in Dark / OLED / E-Ink themes.
    private static func adaptForegroundColor(
        _ raw: NSColor,
        against bg: NSColor,
        fallback: NSColor,
        isDark: Bool,
        isMonochrome: Bool
    ) -> NSColor {
        if isMonochrome { return fallback }
        if contrastRatio(raw, bg) >= 4.0 { return raw }

        let srgb = raw.usingColorSpace(.sRGB) ?? raw
        var h: CGFloat = 0, s: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 1
        srgb.getHue(&h, saturation: &s, brightness: &b, alpha: &a)

        let bgLum = relativeLuminance(bg)
        let needLighter = bgLum < 0.35

        // Adjust brightness (and soften saturation slightly if needed) until contrast >= 4.6
        for step in 1...12 {
            let t = CGFloat(step) / 12.0
            let candidateB = needLighter ? (b + (0.96 - b) * t) : (b * (1.0 - t * 0.85))
            let candidateS = needLighter ? min(s, 0.72 * (1.0 - t * 0.35)) : s
            let candidate = NSColor(hue: h, saturation: max(0, candidateS), brightness: max(0.05, min(0.98, candidateB)), alpha: a)
            if contrastRatio(candidate, bg) >= 4.6 {
                return candidate
            }
        }
        return fallback
    }

    /// Adapts an EPUB CSS box background fill for Dark/OLED/E-Ink themes while keeping Light themes faithful.
    private static func adaptBackgroundColor(
        _ raw: NSColor,
        over themeBg: NSColor,
        isDark: Bool,
        isMonochrome: Bool
    ) -> NSColor {
        if isMonochrome {
            return NSColor(srgbRed: 0.94, green: 0.94, blue: 0.94, alpha: 1.0)
        }
        if !isDark { return raw }
        let lum = relativeLuminance(raw)
        if lum <= 0.22 { return raw }
        let srgb = raw.usingColorSpace(.sRGB) ?? raw
        var h: CGFloat = 0, s: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 1
        srgb.getHue(&h, saturation: &s, brightness: &b, alpha: &a)
        let darkSurface = NSColor(
            hue: h,
            saturation: min(s, 0.42),
            brightness: max(0.16, min(0.28, b * 0.32)),
            alpha: a
        )
        return blend(darkSurface, over: themeBg, amount: 0.85)
    }

    /// Ensures EPUB CSS left accent bars / box borders stay visible against dark/OLED backgrounds.
    private static func adaptBorderColor(
        _ raw: NSColor,
        over themeBg: NSColor,
        isDark: Bool,
        isMonochrome: Bool
    ) -> NSColor {
        if isMonochrome {
            return NSColor(srgbRed: 0.32, green: 0.32, blue: 0.32, alpha: 1.0)
        }
        if contrastRatio(raw, themeBg) >= 1.75 { return raw }
        let srgb = raw.usingColorSpace(.sRGB) ?? raw
        var h: CGFloat = 0, s: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 1
        srgb.getHue(&h, saturation: &s, brightness: &b, alpha: &a)
        let targetB: CGFloat = isDark ? max(0.45, min(0.75, b + 0.38)) : min(0.55, max(0.22, b - 0.32))
        return NSColor(hue: h, saturation: min(s, 0.5), brightness: targetB, alpha: a)
    }

    // MARK: - Images

    /// Clips the image to rounded corners with a hairline edge. Drawn lazily so it stays crisp on Retina.
    private static func roundedImage(_ source: NSImage, size: CGSize, radius: CGFloat, edge: NSColor) -> NSImage {
        let image = NSImage(size: size, flipped: false) { rect in
            let path = NSBezierPath(roundedRect: rect.insetBy(dx: 0.25, dy: 0.25), xRadius: radius, yRadius: radius)
            NSGraphicsContext.saveGraphicsState()
            path.addClip()
            source.draw(in: rect, from: .zero, operation: .sourceOver, fraction: 1.0)
            NSGraphicsContext.restoreGraphicsState()
            edge.setStroke()
            path.lineWidth = 0.5
            path.stroke()
            return true
        }
        return image
    }

    // MARK: - Notes / Highlights / Underlines Application

    private static func applyNotes(
        _ notes: [BookNote],
        to attributed: NSMutableAttributedString,
        chapterIndex: Int,
        theme: ReadTheme,
        chineseConversion: ChineseConversionMode
    ) -> [Int64: NSRange] {
        guard !notes.isEmpty, attributed.length > 0 else { return [:] }
        var resolvedRanges: [Int64: NSRange] = [:]
        let fullString = attributed.string as NSString
        let totalLength = fullString.length

        for note in notes {
            guard note.type != .bookmark else { continue }
            let loc = BookLocation.decode(from: note.location)

            // Filter notes belonging to a different chapter when location explicitly encodes chapterIndex
            if let loc, loc.cfiFallback == nil, loc.chapterIndex != chapterIndex {
                continue
            }

            let targetRange = locateNoteRange(
                note: note,
                location: loc,
                in: fullString,
                totalLength: totalLength,
                chineseConversion: chineseConversion
            )
            guard let range = targetRange, range.length > 0, range.location + range.length <= totalLength else {
                continue
            }

            let color = CodeSyntaxHighlighter.nsColor(hex: note.colorHex)
                ?? NSColor.systemYellow

            var noteAttrs: [NSAttributedString.Key: Any] = [
                .laplaceNoteId: note.id,
                .laplaceNoteType: note.type.rawValue,
                .laplaceNoteColorHex: note.colorHex
            ]

            switch note.type {
            case .highlight:
                noteAttrs[.backgroundColor] = color.withAlphaComponent(theme.isDark ? 0.30 : 0.34)
            case .underline:
                noteAttrs[.underlineStyle] = NSUnderlineStyle.single.rawValue
                noteAttrs[.underlineColor] = color
            case .wave:
                // Pattern dot + thick underline gives clean native squiggle styling AND `.laplaceNoteType = "wave"` allows custom wave drawing
                noteAttrs[.underlineStyle] = NSUnderlineStyle.patternDot.rawValue | NSUnderlineStyle.thick.rawValue
                noteAttrs[.underlineColor] = color
            case .bookmark:
                break
            }

            attributed.addAttributes(noteAttrs, range: range)
            resolvedRanges[note.id] = range
        }

        return resolvedRanges
    }

    private static func locateNoteRange(
        note: BookNote,
        location: BookLocation?,
        in fullString: NSString,
        totalLength: Int,
        chineseConversion: ChineseConversionMode
    ) -> NSRange? {
        let convertedNeedle = ChineseTextConverter.convert(note.content, mode: chineseConversion)
            .trimmingCharacters(in: .whitespacesAndNewlines)

        // 1. Check exact character offset span if present
        if let loc = location, loc.cfiFallback == nil {
            if let end = loc.endCharacterOffset, end > loc.characterOffset, end <= totalLength {
                let candidate = NSRange(location: loc.characterOffset, length: end - loc.characterOffset)
                if convertedNeedle.isEmpty {
                    return candidate
                }
                let slice = fullString.substring(with: candidate)
                if slice == convertedNeedle || slice == note.content {
                    return candidate
                }
            }
            // Search in a window around the recorded character offset first
            if !convertedNeedle.isEmpty {
                let windowStart = max(0, loc.characterOffset - 200)
                let windowEnd = min(totalLength, loc.characterOffset + convertedNeedle.utf16.count + 400)
                if windowEnd > windowStart {
                    let found = fullString.range(
                        of: convertedNeedle,
                        options: [.caseInsensitive],
                        range: NSRange(location: windowStart, length: windowEnd - windowStart)
                    )
                    if found.location != NSNotFound {
                        return found
                    }
                }
            }
        }

        // 2. Fallback: search entire chapter string for note content
        if !convertedNeedle.isEmpty {
            let found = fullString.range(of: convertedNeedle, options: [.caseInsensitive])
            if found.location != NSNotFound {
                return found
            }
        }
        if !note.content.isEmpty && note.content != convertedNeedle {
            let found = fullString.range(of: note.content, options: [.caseInsensitive])
            if found.location != NSNotFound {
                return found
            }
        }

        // 3. Final fallback: trust offset span even if text shifted slightly
        if let loc = location, loc.cfiFallback == nil, let end = loc.endCharacterOffset,
           loc.characterOffset >= 0, end > loc.characterOffset, end <= totalLength {
            return NSRange(location: loc.characterOffset, length: end - loc.characterOffset)
        }
        return nil
    }

    // MARK: - Font & Geometry Helpers

    public static func resolveFont(family: String, size: CGFloat, weight: Int) -> NSFont {
        let nsWeight = mapFontWeight(weight)
        let trimmed = family.trimmingCharacters(in: .whitespacesAndNewlines)

        if trimmed.isEmpty || trimmed.lowercased() == "system" || trimmed.lowercased() == "sf pro" {
            return NSFont.systemFont(ofSize: size, weight: nsWeight)
        }
        if trimmed.lowercased() == "serif" || trimmed.lowercased() == "new york" {
            if let descriptor = NSFont.systemFont(ofSize: size, weight: nsWeight).fontDescriptor.withDesign(.serif),
               let serifFont = NSFont(descriptor: descriptor, size: size) {
                return serifFont
            }
        }
        if trimmed.lowercased() == "monospace" || trimmed.lowercased() == "mono" {
            return NSFont.monospacedSystemFont(ofSize: size, weight: nsWeight)
        }
        if let exact = NSFont(name: trimmed, size: size) {
            return weight >= 600 ? makeBoldFont(from: exact) : exact
        }
        let descriptor = NSFontDescriptor(fontAttributes: [.family: trimmed])
        if let familyFont = NSFont(descriptor: descriptor, size: size) {
            return weight >= 600 ? makeBoldFont(from: familyFont) : familyFont
        }
        return NSFont.systemFont(ofSize: size, weight: nsWeight)
    }

    private static func mapFontWeight(_ weight: Int) -> NSFont.Weight {
        switch weight {
        case ..<200: return .ultraLight
        case 200..<300: return .thin
        case 300..<350: return .light
        case 350..<450: return .regular
        case 450..<550: return .medium
        case 550..<650: return .semibold
        case 650..<750: return .bold
        case 750..<850: return .heavy
        default: return .black
        }
    }

    private static func makeBoldFont(from font: NSFont) -> NSFont {
        let converted = NSFontManager.shared.convert(font, toHaveTrait: .boldFontMask)
        return converted
    }

    private static func makeItalicFont(from font: NSFont) -> NSFont {
        let converted = NSFontManager.shared.convert(font, toHaveTrait: .italicFontMask)
        return converted
    }

    private static func nsTextAlignment(from option: TextAlignmentOption) -> NSTextAlignment {
        switch option {
        case .auto, .justify: return .justified
        case .left: return .left
        case .center: return .center
        case .right: return .right
        }
    }

    private static func nsTextAlignment(from align: BlockTextAlignment) -> NSTextAlignment {
        switch align {
        case .left: return .left
        case .center: return .center
        case .right: return .right
        case .justify: return .justified
        }
    }

    private static func scaledImageSize(original: CGSize, maxWidth: CGFloat, maxHeight: CGFloat) -> CGSize {
        let widthRatio = maxWidth / original.width
        let heightRatio = maxHeight / original.height
        let scale = min(1.0, min(widthRatio, heightRatio))
        return CGSize(
            width: max(24, floor(original.width * scale)),
            height: max(24, floor(original.height * scale))
        )
    }
}
