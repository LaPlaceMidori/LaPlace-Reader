import AppKit
import Foundation
import LaPlaceCore

// MARK: - Pagination Models

public struct PageSlice: Identifiable, Hashable, Sendable {
    public let id: String
    public let chapterIndex: Int
    public let pageIndex: Int
    public let characterRange: NSRange
    public let glyphRange: NSRange

    public init(
        chapterIndex: Int,
        pageIndex: Int,
        characterRange: NSRange,
        glyphRange: NSRange
    ) {
        self.id = "\(chapterIndex)-\(pageIndex)"
        self.chapterIndex = chapterIndex
        self.pageIndex = pageIndex
        self.characterRange = characterRange
        self.glyphRange = glyphRange
    }
}

public struct ChapterPaginationResult: Hashable, Sendable {
    public let chapterIndex: Int
    public let pages: [PageSlice]
    public let columnsPerSpread: Int
    public let columnSize: CGSize

    public var totalPages: Int {
        pages.count
    }

    public var totalSpreads: Int {
        max(1, Int(ceil(Double(pages.count) / Double(max(1, columnsPerSpread)))))
    }

    public init(
        chapterIndex: Int,
        pages: [PageSlice],
        columnsPerSpread: Int,
        columnSize: CGSize
    ) {
        self.chapterIndex = chapterIndex
        self.pages = pages
        self.columnsPerSpread = max(1, columnsPerSpread)
        self.columnSize = columnSize
    }
}

// MARK: - Native TextKit Book Pagination Engine

/// Computes exact page character ranges for a chapter using native macOS TextKit
/// (`NSTextStorage` + `NSLayoutManager` + `NSTextContainer`), supporting both single-column
/// and two-column book spreads plus instant page-turn & reading progress calculation.
public enum BookPaginationEngine {
    public static let defaultColumnGap: CGFloat = 60.0
    private static let maxSafetyPages = 5_000

    /// Resolve effective column count (1 or 2) for a given viewport width and `BookStyle`.
    public static func effectiveColumnCount(viewportWidth: CGFloat, style: BookStyle) -> Int {
        switch style.columnMode {
        case .single:
            return 1
        case .double:
            return viewportWidth >= 420 ? 2 : 1
        case .auto:
            return viewportWidth >= CGFloat(style.columnThreshold) ? 2 : 1
        }
    }

    /// Compute the effective text column geometry inside a viewport.
    public static func columnSize(
        viewportSize: CGSize,
        style: BookStyle,
        columnGap: CGFloat = defaultColumnGap
    ) -> (columns: Int, size: CGSize) {
        let cols = effectiveColumnCount(viewportWidth: viewportSize.width, style: style)
        let marginH = CGFloat(max(8.0, style.marginHorizontal))
        let marginV = CGFloat(max(8.0, style.marginVertical))

        let usableWidth = max(160, viewportSize.width - marginH * 2)
        let usableHeight = max(160, viewportSize.height - marginV * 2)

        let colWidth: CGFloat
        if cols == 2 {
            colWidth = max(140, floor((usableWidth - columnGap) / 2.0))
        } else {
            colWidth = floor(usableWidth)
        }
        return (cols, CGSize(width: colWidth, height: floor(usableHeight)))
    }

    /// Paginate a chapter `NSAttributedString` into exact `PageSlice` ranges for the given viewport & `BookStyle`.
    public static func paginate(
        attributedString: NSAttributedString,
        chapterIndex: Int,
        viewportSize: CGSize,
        style: BookStyle = BookStyle(),
        columnGap: CGFloat = defaultColumnGap
    ) -> ChapterPaginationResult {
        let (cols, colSize) = columnSize(viewportSize: viewportSize, style: style, columnGap: columnGap)

        guard attributedString.length > 0 else {
            let emptySlice = PageSlice(
                chapterIndex: chapterIndex,
                pageIndex: 0,
                characterRange: NSRange(location: 0, length: 0),
                glyphRange: NSRange(location: 0, length: 0)
            )
            return ChapterPaginationResult(
                chapterIndex: chapterIndex,
                pages: [emptySlice],
                columnsPerSpread: cols,
                columnSize: colSize
            )
        }

        let textStorage = NSTextStorage(attributedString: attributedString)
        let layoutManager = NSLayoutManager()
        layoutManager.allowsNonContiguousLayout = false
        layoutManager.usesFontLeading = true
        textStorage.addLayoutManager(layoutManager)

        var pages: [PageSlice] = []
        var laidOutGlyphCount = 0
        let totalGlyphs = layoutManager.numberOfGlyphs

        while laidOutGlyphCount < totalGlyphs && pages.count < maxSafetyPages {
            let container = NSTextContainer(size: colSize)
            container.lineFragmentPadding = 0
            layoutManager.addTextContainer(container)

            let glyphRange = layoutManager.glyphRange(for: container)
            if glyphRange.length == 0 {
                // Prevent infinite loop if a single attachment/glyph exceeds column height
                let remaining = totalGlyphs - laidOutGlyphCount
                let fallbackGlyphRange = NSRange(location: laidOutGlyphCount, length: remaining)
                let fallbackCharRange = layoutManager.characterRange(forGlyphRange: fallbackGlyphRange, actualGlyphRange: nil)
                pages.append(PageSlice(
                    chapterIndex: chapterIndex,
                    pageIndex: pages.count,
                    characterRange: fallbackCharRange,
                    glyphRange: fallbackGlyphRange
                ))
                break
            }

            let charRange = layoutManager.characterRange(forGlyphRange: glyphRange, actualGlyphRange: nil)
            pages.append(PageSlice(
                chapterIndex: chapterIndex,
                pageIndex: pages.count,
                characterRange: charRange,
                glyphRange: glyphRange
            ))
            laidOutGlyphCount = NSMaxRange(glyphRange)
        }

        if pages.isEmpty {
            pages.append(PageSlice(
                chapterIndex: chapterIndex,
                pageIndex: 0,
                characterRange: NSRange(location: 0, length: attributedString.length),
                glyphRange: NSRange(location: 0, length: totalGlyphs)
            ))
        }

        return ChapterPaginationResult(
            chapterIndex: chapterIndex,
            pages: pages,
            columnsPerSpread: cols,
            columnSize: colSize
        )
    }

    // MARK: - Page & Progress Mapping

    /// Find the page index containing `characterOffset`.
    public static func pageIndex(forCharacterOffset offset: Int, in pagination: ChapterPaginationResult) -> Int {
        guard !pagination.pages.isEmpty else { return 0 }
        let clamped = max(0, offset)
        for page in pagination.pages {
            if clamped >= page.characterRange.location && clamped < NSMaxRange(page.characterRange) {
                return page.pageIndex
            }
        }
        if clamped >= NSMaxRange(pagination.pages.last!.characterRange) {
            return pagination.pages.count - 1
        }
        return 0
    }

    /// Return the starting character offset of `pageIndex`.
    public static func characterOffset(forPageIndex pageIndex: Int, in pagination: ChapterPaginationResult) -> Int {
        guard !pagination.pages.isEmpty else { return 0 }
        let clamped = max(0, min(pageIndex, pagination.pages.count - 1))
        return pagination.pages[clamped].characterRange.location
    }

    /// Compute overall book reading progress (0.0...1.0) from chapter index and character offset.
    public static func bookProgress(
        chapterIndex: Int,
        characterOffset: Int,
        chapterLengths: [Int]
    ) -> Double {
        guard !chapterLengths.isEmpty else { return 0.0 }
        let total = chapterLengths.reduce(0, +)
        guard total > 0 else {
            return Double(max(0, min(chapterIndex, chapterLengths.count - 1))) / Double(max(1, chapterLengths.count))
        }
        let clampedChapter = max(0, min(chapterIndex, chapterLengths.count - 1))
        let priorChars = chapterLengths.prefix(clampedChapter).reduce(0, +)
        let inChapter = max(0, min(characterOffset, chapterLengths[clampedChapter]))
        return min(1.0, max(0.0, Double(priorChars + inChapter) / Double(total)))
    }

    /// Restore a `BookLocation` from a book-wide progress fraction (0.0...1.0).
    public static func location(
        forBookProgress progress: Double,
        chapterLengths: [Int]
    ) -> BookLocation {
        guard !chapterLengths.isEmpty else {
            return BookLocation(chapterIndex: 0, characterOffset: 0)
        }
        let clampedProgress = min(1.0, max(0.0, progress))
        let total = chapterLengths.reduce(0, +)
        guard total > 0 else {
            let idx = min(chapterLengths.count - 1, Int(floor(clampedProgress * Double(chapterLengths.count))))
            return BookLocation(chapterIndex: idx, characterOffset: 0)
        }

        let targetChar = Int(round(clampedProgress * Double(total)))
        var running = 0
        for (idx, len) in chapterLengths.enumerated() {
            if running + len >= targetChar || idx == chapterLengths.count - 1 {
                let offset = max(0, min(len, targetChar - running))
                return BookLocation(chapterIndex: idx, characterOffset: offset)
            }
            running += len
        }
        return BookLocation(chapterIndex: chapterLengths.count - 1, characterOffset: 0)
    }
}
