import AppKit
import Foundation
import LaPlaceCore

// MARK: - Engine Errors

public enum BookEngineError: Error, LocalizedError, Sendable, Equatable {
    case fileNotFound(String)
    case unsupportedFormat(String)
    case corruptFile(String)
    case drmProtected(String)
    case encodingFailed(String)
    case exportFailed(String)

    public var errorDescription: String? {
        switch self {
        case .fileNotFound(let path):
            return "未找到书籍文件：\(path)"
        case .unsupportedFormat(let ext):
            return "不支持的书籍格式：\(ext)"
        case .corruptFile(let reason):
            return "无法解析书籍文件：\(reason)"
        case .drmProtected(let reason):
            return "该书籍受 DRM 保护，无法打开：\(reason)"
        case .encodingFailed(let reason):
            return "无法识别文本编码：\(reason)"
        case .exportFailed(let reason):
            return "导出书籍失败：\(reason)"
        }
    }
}

// MARK: - Unified Book Location Anchor

/// Unified, format-agnostic reading location anchor across EPUB, PDF, TXT, FB2, MOBI, AZW3, and CBZ.
public struct BookLocation: Codable, Hashable, Sendable {
    public var chapterIndex: Int
    public var characterOffset: Int
    public var endCharacterOffset: Int?
    public var pageIndex: Int?
    public var cfiFallback: String?

    public init(
        chapterIndex: Int = 0,
        characterOffset: Int = 0,
        endCharacterOffset: Int? = nil,
        pageIndex: Int? = nil,
        cfiFallback: String? = nil
    ) {
        self.chapterIndex = max(0, chapterIndex)
        self.characterOffset = max(0, characterOffset)
        self.endCharacterOffset = endCharacterOffset
        self.pageIndex = pageIndex
        self.cfiFallback = cfiFallback
    }

    public func encodedString() -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        guard let data = try? encoder.encode(self),
              let json = String(data: data, encoding: .utf8) else {
            return "{\"chapterIndex\":\(chapterIndex),\"characterOffset\":\(characterOffset)}"
        }
        return json
    }

    public static func decode(from raw: String) -> BookLocation? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }

        if trimmed.hasPrefix("{"), let data = trimmed.data(using: .utf8) {
            if let decoded = try? JSONDecoder().decode(BookLocation.self, from: data) {
                return decoded
            }
        }

        // Support compact "chapter:offset" or "chapter:start-end" syntax
        let parts = trimmed.split(separator: ":")
        if parts.count == 2, let ch = Int(parts[0]) {
            let offsetPart = parts[1].split(separator: "-")
            if offsetPart.count == 2, let s = Int(offsetPart[0]), let e = Int(offsetPart[1]) {
                return BookLocation(chapterIndex: ch, characterOffset: s, endCharacterOffset: e)
            }
            if let offset = Int(parts[1]) {
                return BookLocation(chapterIndex: ch, characterOffset: offset)
            }
        }

        // Support raw page index string
        if let page = Int(trimmed) {
            return BookLocation(chapterIndex: page, characterOffset: 0, pageIndex: page)
        }

        // Preserve legacy EPUB CFI or custom locator string
        return BookLocation(chapterIndex: 0, characterOffset: 0, pageIndex: nil, cfiFallback: trimmed)
    }
}

// MARK: - Block & Inline Visual Styles (Native CSS Projection)

public enum BlockTextAlignment: String, Codable, Hashable, Sendable {
    case left
    case center
    case right
    case justify
}

/// Optional CSS-derived visual & structural style attached to a `ContentBlock` by block index.
/// All fields are optional so legacy blocks and formats work seamlessly with zero overhead.
public struct BlockVisualStyle: Codable, Hashable, Sendable {
    public var textAlign: BlockTextAlignment?
    public var colorHex: String?
    public var backgroundColorHex: String?
    public var borderLeftColorHex: String?
    public var borderLeftWidth: Double?
    public var borderRightColorHex: String?
    public var borderRightWidth: Double?
    public var borderTopColorHex: String?
    public var borderTopWidth: Double?
    public var borderBottomColorHex: String?
    public var borderBottomWidth: Double?
    public var borderColorHex: String?
    public var borderWidth: Double?
    public var fontSizeScale: Double?
    public var fontWeight: Int?
    public var isItalic: Bool?
    public var textDecorationNone: Bool?
    public var textIndentEm: Double?
    public var marginTop: Double?
    public var marginBottom: Double?
    public var marginLeft: Double?
    public var marginRight: Double?
    public var paddingTop: Double?
    public var paddingBottom: Double?
    public var paddingLeft: Double?
    public var paddingRight: Double?
    public var lineHeight: Double?
    public var letterSpacingEm: Double?
    public var isLinkListItem: Bool?
    public var suppressListMarker: Bool?
    public var listNestingLevel: Int?
    public var pageBreakBefore: Bool?
    public var elementId: String?

    public init(
        textAlign: BlockTextAlignment? = nil,
        colorHex: String? = nil,
        backgroundColorHex: String? = nil,
        borderLeftColorHex: String? = nil,
        borderLeftWidth: Double? = nil,
        borderRightColorHex: String? = nil,
        borderRightWidth: Double? = nil,
        borderTopColorHex: String? = nil,
        borderTopWidth: Double? = nil,
        borderBottomColorHex: String? = nil,
        borderBottomWidth: Double? = nil,
        borderColorHex: String? = nil,
        borderWidth: Double? = nil,
        fontSizeScale: Double? = nil,
        fontWeight: Int? = nil,
        isItalic: Bool? = nil,
        textDecorationNone: Bool? = nil,
        textIndentEm: Double? = nil,
        marginTop: Double? = nil,
        marginBottom: Double? = nil,
        marginLeft: Double? = nil,
        marginRight: Double? = nil,
        paddingTop: Double? = nil,
        paddingBottom: Double? = nil,
        paddingLeft: Double? = nil,
        paddingRight: Double? = nil,
        lineHeight: Double? = nil,
        letterSpacingEm: Double? = nil,
        isLinkListItem: Bool? = nil,
        suppressListMarker: Bool? = nil,
        listNestingLevel: Int? = nil,
        pageBreakBefore: Bool? = nil,
        elementId: String? = nil
    ) {
        self.textAlign = textAlign
        self.colorHex = colorHex
        self.backgroundColorHex = backgroundColorHex
        self.borderLeftColorHex = borderLeftColorHex
        self.borderLeftWidth = borderLeftWidth
        self.borderRightColorHex = borderRightColorHex
        self.borderRightWidth = borderRightWidth
        self.borderTopColorHex = borderTopColorHex
        self.borderTopWidth = borderTopWidth
        self.borderBottomColorHex = borderBottomColorHex
        self.borderBottomWidth = borderBottomWidth
        self.borderColorHex = borderColorHex
        self.borderWidth = borderWidth
        self.fontSizeScale = fontSizeScale
        self.fontWeight = fontWeight
        self.isItalic = isItalic
        self.textDecorationNone = textDecorationNone
        self.textIndentEm = textIndentEm
        self.marginTop = marginTop
        self.marginBottom = marginBottom
        self.marginLeft = marginLeft
        self.marginRight = marginRight
        self.paddingTop = paddingTop
        self.paddingBottom = paddingBottom
        self.paddingLeft = paddingLeft
        self.paddingRight = paddingRight
        self.lineHeight = lineHeight
        self.letterSpacingEm = letterSpacingEm
        self.isLinkListItem = isLinkListItem
        self.suppressListMarker = suppressListMarker
        self.listNestingLevel = listNestingLevel
        self.pageBreakBefore = pageBreakBefore
        self.elementId = elementId
    }

    public var isEmpty: Bool {
        textAlign == nil && colorHex == nil && backgroundColorHex == nil
            && borderLeftWidth == nil && borderRightWidth == nil
            && borderTopWidth == nil && borderBottomWidth == nil && borderWidth == nil
            && fontSizeScale == nil && fontWeight == nil && isItalic == nil
            && textDecorationNone == nil && textIndentEm == nil
            && marginTop == nil && marginBottom == nil && marginLeft == nil && marginRight == nil
            && paddingTop == nil && paddingBottom == nil && paddingLeft == nil && paddingRight == nil
            && lineHeight == nil && letterSpacingEm == nil
            && isLinkListItem == nil && suppressListMarker == nil
            && listNestingLevel == nil && pageBreakBefore == nil && elementId == nil
    }

    public var hasBoxDecoration: Bool {
        backgroundColorHex != nil
            || (borderLeftWidth ?? 0) > 0
            || (borderRightWidth ?? 0) > 0
            || (borderTopWidth ?? 0) > 0
            || (borderBottomWidth ?? 0) > 0
            || (borderWidth ?? 0) > 0
    }
}

// MARK: - Structured Rich Document Blocks

public struct TextRun: Codable, Hashable, Sendable {
    public var text: String
    public var isBold: Bool
    public var isItalic: Bool
    public var isUnderline: Bool
    public var isStrikethrough: Bool
    public var isCode: Bool
    public var linkHref: String?
    public var rubyBase: String?
    public var rubyText: String?
    public var footnoteRef: String?
    public var colorHex: String?
    public var textDecorationNone: Bool?
    public var fontSizeScale: Double?
    public var fontWeight: Int?
    public var backgroundColorHex: String?
    public var elementId: String?

    public init(
        text: String,
        isBold: Bool = false,
        isItalic: Bool = false,
        isUnderline: Bool = false,
        isStrikethrough: Bool = false,
        isCode: Bool = false,
        linkHref: String? = nil,
        rubyBase: String? = nil,
        rubyText: String? = nil,
        footnoteRef: String? = nil,
        colorHex: String? = nil,
        textDecorationNone: Bool? = nil,
        fontSizeScale: Double? = nil,
        fontWeight: Int? = nil,
        backgroundColorHex: String? = nil,
        elementId: String? = nil
    ) {
        self.text = text
        self.isBold = isBold
        self.isItalic = isItalic
        self.isUnderline = isUnderline
        self.isStrikethrough = isStrikethrough
        self.isCode = isCode
        self.linkHref = linkHref
        self.rubyBase = rubyBase
        self.rubyText = rubyText
        self.footnoteRef = footnoteRef
        self.colorHex = colorHex
        self.textDecorationNone = textDecorationNone
        self.fontSizeScale = fontSizeScale
        self.fontWeight = fontWeight
        self.backgroundColorHex = backgroundColorHex
        self.elementId = elementId
    }
}

public enum ContentBlock: Codable, Hashable, Sendable {
    case heading(level: Int, text: String)
    case paragraph(runs: [TextRun])
    case blockquote(runs: [TextRun])
    case codeBlock(language: String?, code: String)
    case image(data: Data, alt: String, caption: String?)
    case listItem(ordered: Bool, index: Int, runs: [TextRun])
    case horizontalRule
    case table(headers: [String], rows: [[String]])
    case footnote(id: String, text: String)

    /// Extract readable plain text for search indexing, TTS narration, and AI context.
    public var plainText: String {
        switch self {
        case .heading(_, let text):
            return text
        case .paragraph(let runs), .blockquote(let runs), .listItem(_, _, let runs):
            return runs.map(\.text).joined()
        case .codeBlock(_, let code):
            return code
        case .image(_, let alt, let caption):
            return [caption, alt].compactMap { $0 }.first(where: { !$0.isEmpty }) ?? ""
        case .horizontalRule:
            return ""
        case .table(let headers, let rows):
            var lines: [String] = []
            if !headers.isEmpty {
                lines.append(headers.joined(separator: " | "))
            }
            for row in rows {
                lines.append(row.joined(separator: " | "))
            }
            return lines.joined(separator: "\n")
        case .footnote(let id, let text):
            return "[\(id)] \(text)"
        }
    }

    public var isTranslatable: Bool {
        switch self {
        case .heading, .paragraph, .blockquote, .listItem, .footnote:
            return !plainText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        case .codeBlock, .image, .horizontalRule, .table:
            return false
        }
    }
}

// MARK: - Sentence Item (TTS & Highlighting)

public struct BookSentence: Identifiable, Hashable, Sendable {
    public let id: String
    public let chapterIndex: Int
    public let sentenceIndex: Int
    public let text: String
    public let characterOffset: Int
    public let characterLength: Int

    public var characterRange: NSRange {
        NSRange(location: characterOffset, length: characterLength)
    }

    public init(
        chapterIndex: Int,
        sentenceIndex: Int,
        text: String,
        characterOffset: Int,
        characterLength: Int
    ) {
        self.id = "\(chapterIndex):\(sentenceIndex)"
        self.chapterIndex = chapterIndex
        self.sentenceIndex = sentenceIndex
        self.text = text
        self.characterOffset = characterOffset
        self.characterLength = characterLength
    }
}

// MARK: - Book Chapter & TOC Models

public struct BookChapter: Identifiable, Hashable, Sendable {
    public let id: String
    public let index: Int
    public let title: String
    public let href: String
    public let plainText: String
    public let blocks: [ContentBlock]
    public let footnotes: [String: String]
    public let pageIndex: Int?
    public let blockStyles: [Int: BlockVisualStyle]
    public let anchorBlockIndices: [String: Int]

    public var characterCount: Int {
        plainText.utf16.count
    }

    public var wordCount: Int {
        var count = 0
        plainText.enumerateSubstrings(in: plainText.startIndex..., options: [.byWords, .substringNotRequired]) { _, _, _, _ in
            count += 1
        }
        return count
    }

    public init(
        id: String? = nil,
        index: Int,
        title: String,
        href: String,
        plainText: String? = nil,
        blocks: [ContentBlock],
        footnotes: [String: String] = [:],
        pageIndex: Int? = nil,
        blockStyles: [Int: BlockVisualStyle] = [:],
        anchorBlockIndices: [String: Int] = [:]
    ) {
        self.id = id ?? "chapter-\(index)"
        self.index = index
        self.title = title
        self.href = href
        self.blocks = blocks
        if let provided = plainText {
            self.plainText = provided
        } else {
            self.plainText = blocks
                .map(\.plainText)
                .filter { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
                .joined(separator: "\n")
        }
        self.footnotes = footnotes
        self.pageIndex = pageIndex
        self.blockStyles = blockStyles
        self.anchorBlockIndices = anchorBlockIndices
    }

    /// Build styled `NSAttributedString` for this chapter using `AttributedChapterBuilder`.
    public func attributedString(
        style: BookStyle = BookStyle(),
        theme: ReadTheme = .paperLight,
        notes: [BookNote] = [],
        bilingualTranslations: [Int: String] = [:],
        translationMode: TranslationDisplayMode = .off,
        maxImageWidth: CGFloat = 680
    ) -> NSAttributedString {
        AttributedChapterBuilder.build(
            chapter: self,
            style: style,
            theme: theme,
            notes: notes,
            bilingualTranslations: bilingualTranslations,
            translationMode: translationMode,
            maxImageWidth: maxImageWidth
        ).attributedString
    }

    /// Split chapter text into speakable sentences with exact UTF-16 character offsets for native TTS.
    public func extractSentences() -> [BookSentence] {
        guard !plainText.isEmpty else { return [] }
        var sentences: [BookSentence] = []
        let nsText = plainText as NSString
        var sentenceIndex = 0

        nsText.enumerateSubstrings(
            in: NSRange(location: 0, length: nsText.length),
            options: [.bySentences]
        ) { substring, substringRange, _, _ in
            guard let raw = substring else { return }
            let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { return }
            sentences.append(BookSentence(
                chapterIndex: self.index,
                sentenceIndex: sentenceIndex,
                text: trimmed,
                characterOffset: substringRange.location,
                characterLength: substringRange.length
            ))
            sentenceIndex += 1
        }

        if sentences.isEmpty {
            let trimmed = plainText.trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmed.isEmpty {
                sentences.append(BookSentence(
                    chapterIndex: index,
                    sentenceIndex: 0,
                    text: trimmed,
                    characterOffset: 0,
                    characterLength: nsText.length
                ))
            }
        }
        return sentences
    }
}

public struct BookTOCItem: Identifiable, Hashable, Sendable {
    public let id: String
    public let title: String
    public let href: String
    public let chapterIndex: Int
    public let pageIndex: Int?
    public let level: Int
    public var children: [BookTOCItem]

    public init(
        id: String = UUID().uuidString,
        title: String,
        href: String = "",
        chapterIndex: Int,
        pageIndex: Int? = nil,
        level: Int = 0,
        children: [BookTOCItem] = []
    ) {
        self.id = id
        self.title = title
        self.href = href
        self.chapterIndex = chapterIndex
        self.pageIndex = pageIndex
        self.level = level
        self.children = children
    }

    public func flattened() -> [BookTOCItem] {
        var result: [BookTOCItem] = [self]
        for child in children {
            result.append(contentsOf: child.flattened())
        }
        return result
    }
}

// MARK: - Search Hit Model

public struct BookSearchHit: Identifiable, Hashable, Sendable {
    public let id: UUID
    public let chapterIndex: Int
    public let chapterTitle: String
    public let chapterHref: String
    public let characterOffset: Int
    public let matchLength: Int
    public let snippet: String
    public let matchRangeInSnippet: NSRange
    public let pageIndex: Int?

    public var location: BookLocation {
        BookLocation(
            chapterIndex: chapterIndex,
            characterOffset: characterOffset,
            endCharacterOffset: characterOffset + matchLength,
            pageIndex: pageIndex
        )
    }

    public init(
        id: UUID = UUID(),
        chapterIndex: Int,
        chapterTitle: String,
        chapterHref: String,
        characterOffset: Int,
        matchLength: Int,
        snippet: String,
        matchRangeInSnippet: NSRange,
        pageIndex: Int? = nil
    ) {
        self.id = id
        self.chapterIndex = chapterIndex
        self.chapterTitle = chapterTitle
        self.chapterHref = chapterHref
        self.characterOffset = characterOffset
        self.matchLength = matchLength
        self.snippet = snippet
        self.matchRangeInSnippet = matchRangeInSnippet
        self.pageIndex = pageIndex
    }
}

// MARK: - Unified Parsed Book Document

public struct ParsedBook: Sendable {
    public let sourceURL: URL
    public let metadata: BookMetadata
    public let toc: [BookTOCItem]
    public let chapters: [BookChapter]
    public let pdfURL: URL?
    public let pdfPageSizes: [CGSize]
    public let comicImageEntries: [String]
    public let resources: [String: Data]

    public var title: String { metadata.title }
    public var author: String { metadata.author }
    public var bookDescription: String { metadata.description }
    public var language: String? { metadata.language }
    public var coverImageData: Data? { metadata.coverImageData }
    public var format: BookFormat { metadata.format }

    public var chapterLengths: [Int] {
        chapters.map(\.characterCount)
    }

    public var totalCharacters: Int {
        chapters.reduce(0) { $0 + $1.characterCount }
    }

    public init(
        sourceURL: URL,
        metadata: BookMetadata,
        toc: [BookTOCItem],
        chapters: [BookChapter],
        pdfURL: URL? = nil,
        pdfPageSizes: [CGSize] = [],
        comicImageEntries: [String] = [],
        resources: [String: Data] = [:]
    ) {
        self.sourceURL = sourceURL
        self.metadata = metadata
        self.toc = toc
        self.chapters = chapters
        self.pdfURL = pdfURL
        self.pdfPageSizes = pdfPageSizes
        self.comicImageEntries = comicImageEntries
        self.resources = resources
    }

    public func chapter(at index: Int) -> BookChapter? {
        guard index >= 0 && index < chapters.count else { return nil }
        return chapters[index]
    }

    public func chapter(forHref href: String) -> BookChapter? {
        guard let idx = chapterIndex(forLinkHref: href, relativeTo: nil) else { return nil }
        return chapter(at: idx)
    }

    /// Resolve an internal EPUB / book hyperlink (relative path, percent-encoded CJK path, or `#anchor`)
    /// into its target chapter index. Returns `nil` for external URLs (`http://`, `https://`, `mailto:`).
    public func chapterIndex(forLinkHref href: String, relativeTo currentChapterHref: String? = nil) -> Int? {
        resolvedDestination(forLinkHref: href, relativeTo: currentChapterHref)?.chapterIndex
    }

    /// Resolve an internal hyperlink into `(chapterIndex, anchorId)` for accurate chapter + `#id` navigation.
    public func resolvedDestination(
        forLinkHref href: String,
        relativeTo currentChapterHref: String? = nil
    ) -> (chapterIndex: Int, anchorId: String?)? {
        let trimmed = href.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }

        let lower = trimmed.lowercased()
        if lower.hasPrefix("http://") || lower.hasPrefix("https://") || lower.hasPrefix("mailto:")
            || lower.hasPrefix("tel:") || lower.hasPrefix("javascript:") {
            return nil
        }

        // Split path and #fragment
        let parts = trimmed.split(separator: "#", maxSplits: 1, omittingEmptySubsequences: false)
        let rawPath = String(parts[0])
        let rawAnchor: String? = parts.count > 1 ? String(parts[1]) : nil
        let anchorId = rawAnchor.flatMap { raw -> String? in
            let dec = (raw.removingPercentEncoding ?? raw).trimmingCharacters(in: .whitespacesAndNewlines)
            return dec.isEmpty ? nil : dec
        }

        // Pure #anchor link within current chapter (or cross-chapter anchor lookup)
        if rawPath.isEmpty {
            if let anchorId {
                if let currentHref = currentChapterHref,
                   let currentIdx = matchChapterPath(currentHref),
                   chapters.indices.contains(currentIdx),
                   chapters[currentIdx].anchorBlockIndices[anchorId] != nil {
                    return (currentIdx, anchorId)
                }
                if let ownerIdx = chapters.firstIndex(where: { $0.anchorBlockIndices[anchorId] != nil }) {
                    return (ownerIdx, anchorId)
                }
                if let currentHref = currentChapterHref, let currentIdx = matchChapterPath(currentHref) {
                    return (currentIdx, anchorId)
                }
            }
            return nil
        }

        // Resolve relative path against currentChapterHref's directory when provided
        let decodedPath = rawPath.removingPercentEncoding ?? rawPath
        var candidates: [String] = []
        if let currentHref = currentChapterHref, !currentHref.isEmpty, !decodedPath.hasPrefix("/") {
            let baseDir = EPUBParser.directoryPrefix(of: currentHref.removingPercentEncoding ?? currentHref)
            let resolved = baseDir.isEmpty
                ? ZIPArchive.normalizePath(decodedPath)
                : ZIPArchive.normalizePath(baseDir + "/" + decodedPath)
            candidates.append(resolved)
        }
        candidates.append(ZIPArchive.normalizePath(decodedPath))
        if rawPath != decodedPath {
            candidates.append(ZIPArchive.normalizePath(rawPath))
        }

        for candidate in candidates {
            if let idx = matchChapterPath(candidate) {
                return (idx, anchorId)
            }
        }
        return nil
    }

    private func matchChapterPath(_ target: String) -> Int? {
        let stripped = target.split(separator: "#", maxSplits: 1).first.map(String.init) ?? target
        let decoded = stripped.removingPercentEncoding ?? stripped
        let normalized = ZIPArchive.normalizePath(decoded).lowercased()
        guard !normalized.isEmpty else { return nil }

        // 1. Exact raw match
        if let idx = chapters.firstIndex(where: { $0.href == target || $0.href == stripped }) {
            return idx
        }
        // 2. Normalized & percent-decoded path match (exact or directory-suffix match)
        if let idx = chapters.firstIndex(where: {
            let ch = ZIPArchive.normalizePath($0.href.removingPercentEncoding ?? $0.href).lowercased()
            return ch == normalized || ch.hasSuffix("/" + normalized) || normalized.hasSuffix("/" + ch)
        }) {
            return idx
        }
        // 3. Basename fallback (only when target has a file extension / non-empty component)
        let targetName = URL(fileURLWithPath: normalized).lastPathComponent
        if !targetName.isEmpty {
            if let idx = chapters.firstIndex(where: {
                let chNorm = ZIPArchive.normalizePath($0.href.removingPercentEncoding ?? $0.href).lowercased()
                return URL(fileURLWithPath: chNorm).lastPathComponent == targetName
            }) {
                return idx
            }
        }
        return nil
    }

    public func flattenedTOC() -> [BookTOCItem] {
        toc.flatMap { $0.flattened() }
    }

    /// Build a continuous TTS sentence queue starting from a given chapter and character offset.
    public func sentences(startingAtChapter chapterIndex: Int = 0, characterOffset: Int = 0) -> [BookSentence] {
        guard !chapters.isEmpty else { return [] }
        let startIdx = max(0, min(chapterIndex, chapters.count - 1))
        var result: [BookSentence] = []

        for idx in startIdx..<chapters.count {
            let chapterSentences = chapters[idx].extractSentences()
            if idx == startIdx && characterOffset > 0 {
                let filtered = chapterSentences.filter { $0.characterOffset + $0.characterLength > characterOffset }
                result.append(contentsOf: filtered.isEmpty ? chapterSentences : filtered)
            } else {
                result.append(contentsOf: chapterSentences)
            }
        }
        return result
    }
}
