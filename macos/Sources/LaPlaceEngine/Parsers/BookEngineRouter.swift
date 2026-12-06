import Foundation
import LaPlaceCore

// MARK: - Unified Native Book Engine Router

/// Unified facade routing all 7 native e-book formats (EPUB, PDF, TXT, FB2/FB2.ZIP, MOBI, AZW3, CBZ)
/// plus full-text search, chapter text retrieval, comic page extraction, and TXT→EPUB export.
public struct BookEngineRouter: Sendable {
    public static let shared = BookEngineRouter()

    public init() {}

    // MARK: - Open & Parse Full Book

    public func openBook(
        at url: URL,
        chapterSplitRule: ChapterSplitRule? = nil
    ) async throws -> ParsedBook {
        try await Task.detached(priority: .userInitiated) {
            try Self.openBookSync(at: url, chapterSplitRule: chapterSplitRule)
        }.value
    }

    public static func openBookSync(
        at url: URL,
        chapterSplitRule: ChapterSplitRule? = nil
    ) throws -> ParsedBook {
        guard FileManager.default.fileExists(atPath: url.path) else {
            throw BookEngineError.fileNotFound(url.path)
        }
        let format = try resolveFormat(for: url)
        switch format {
        case .epub:
            return try EPUBParser.open(at: url)
        case .pdf:
            return try PDFBookParser.open(at: url)
        case .txt:
            return try TXTParser.open(at: url, chapterSplitRule: chapterSplitRule)
        case .fb2:
            return try FB2Parser.open(at: url)
        case .mobi, .azw3:
            return try MOBIParser.open(at: url)
        case .cbz:
            return try CBZParser.open(at: url)
        }
    }

    // MARK: - Fast Metadata Extraction

    public func extractMetadata(at url: URL) async throws -> BookMetadata {
        try await Task.detached(priority: .userInitiated) {
            try Self.extractMetadataSync(at: url)
        }.value
    }

    public static func extractMetadataSync(at url: URL) throws -> BookMetadata {
        guard FileManager.default.fileExists(atPath: url.path) else {
            throw BookEngineError.fileNotFound(url.path)
        }
        let format = try resolveFormat(for: url)
        switch format {
        case .epub:
            return try EPUBParser.extractMetadata(at: url)
        case .pdf:
            return try PDFBookParser.extractMetadata(at: url)
        case .txt:
            return try TXTParser.extractMetadata(at: url)
        case .fb2:
            return try FB2Parser.extractMetadata(at: url)
        case .mobi, .azw3:
            return try MOBIParser.extractMetadata(at: url)
        case .cbz:
            return try CBZParser.extractMetadata(at: url)
        }
    }

    // MARK: - Native Full-Text Book Search

    public func searchBook(
        _ book: ParsedBook,
        query: String,
        maxResults: Int = 100
    ) -> [BookSearchHit] {
        Self.search(book, query: query, maxResults: maxResults)
    }

    public static func search(
        _ book: ParsedBook,
        query: String,
        maxResults: Int = 100
    ) -> [BookSearchHit] {
        let needle = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !needle.isEmpty, maxResults > 0 else { return [] }

        var hits: [BookSearchHit] = []
        let contextRadius = 48

        for chapter in book.chapters {
            guard !chapter.plainText.isEmpty else { continue }
            let nsText = chapter.plainText as NSString
            let totalLength = nsText.length
            var searchStart = 0

            while searchStart < totalLength && hits.count < maxResults {
                let searchRange = NSRange(location: searchStart, length: totalLength - searchStart)
                let found = nsText.range(
                    of: needle,
                    options: [.caseInsensitive, .diacriticInsensitive],
                    range: searchRange
                )
                guard found.location != NSNotFound, found.length > 0 else { break }

                let snippetStart = max(0, found.location - contextRadius)
                let snippetEnd = min(totalLength, NSMaxRange(found) + contextRadius)
                let rawSnippet = nsText.substring(with: NSRange(location: snippetStart, length: snippetEnd - snippetStart))

                let prefix = snippetStart > 0 ? "…" : ""
                let suffix = snippetEnd < totalLength ? "…" : ""
                let cleanSnippet = (prefix + rawSnippet + suffix)
                    .replacingOccurrences(of: "\n", with: " ")
                    .replacingOccurrences(of: "\r", with: " ")

                let matchLocInSnippet = prefix.utf16.count + (found.location - snippetStart)
                let matchRangeInSnippet = NSRange(
                    location: matchLocInSnippet,
                    length: min(found.length, max(0, cleanSnippet.utf16.count - matchLocInSnippet))
                )

                hits.append(BookSearchHit(
                    chapterIndex: chapter.index,
                    chapterTitle: chapter.title,
                    chapterHref: chapter.href,
                    characterOffset: found.location,
                    matchLength: found.length,
                    snippet: cleanSnippet,
                    matchRangeInSnippet: matchRangeInSnippet,
                    pageIndex: chapter.pageIndex
                ))

                searchStart = NSMaxRange(found)
            }

            if hits.count >= maxResults { break }
        }

        return hits
    }

    // MARK: - Chapter Text Access (AI & TTS Support)

    public func getChapterText(
        _ book: ParsedBook,
        chapterIndex: Int,
        maxChars: Int? = nil
    ) -> String {
        Self.chapterText(book, chapterIndex: chapterIndex, maxChars: maxChars)
    }

    public static func chapterText(
        _ book: ParsedBook,
        chapterIndex: Int,
        maxChars: Int? = nil
    ) -> String {
        guard let chapter = book.chapter(at: chapterIndex) else { return "" }
        return truncateIfNeeded(chapter.plainText, maxChars: maxChars)
    }

    public func getChapterTextByHref(
        _ book: ParsedBook,
        href: String,
        maxChars: Int? = nil
    ) -> String? {
        guard let chapter = book.chapter(forHref: href) else { return nil }
        return Self.truncateIfNeeded(chapter.plainText, maxChars: maxChars)
    }

    // MARK: - Comic Image Extraction & TXT → EPUB Export

    public func extractComicImage(at archiveURL: URL, entryPath: String) throws -> Data {
        try CBZParser.extractImage(at: archiveURL, entryPath: entryPath)
    }

    public func exportTXTAsEPUB(
        from txtURL: URL,
        to epubURL: URL,
        chapterSplitRule: ChapterSplitRule? = nil
    ) async throws {
        try await Task.detached(priority: .userInitiated) {
            try EPUBExporter.exportTXT(from: txtURL, to: epubURL, chapterSplitRule: chapterSplitRule)
        }.value
    }

    // MARK: - Format Detection (Extension + Magic Bytes Fallback)

    public static func resolveFormat(for url: URL) throws -> BookFormat {
        if let byExtension = BookFormat.from(url: url) {
            return byExtension
        }

        // Magic byte fallback for files without standard extensions
        if let handle = try? FileHandle(forReadingFrom: url),
           let header = try? handle.read(upToCount: 512) {
            try? handle.close()

            if header.starts(with: Data("%PDF-".utf8)) {
                return .pdf
            }
            if header.count >= 68 {
                let pdbType = header.subdata(in: 60..<68)
                if pdbType == Data("BOOKMOBI".utf8) || pdbType == Data("TEXtREAd".utf8) {
                    return .mobi
                }
            }
            if header.starts(with: [0x50, 0x4B, 0x03, 0x04]) {
                if let archive = try? ZIPArchive(url: url) {
                    if archive.contains("META-INF/container.xml") || archive.contains("mimetype") {
                        return .epub
                    }
                    if archive.entries.contains(where: { $0.path.lowercased().hasSuffix(".fb2") }) {
                        return .fb2
                    }
                    return .cbz
                }
            }
            if let textPrefix = String(data: header, encoding: .utf8),
               textPrefix.contains("<FictionBook") {
                return .fb2
            }
        }

        throw BookEngineError.unsupportedFormat(url.pathExtension.isEmpty ? url.lastPathComponent : url.pathExtension)
    }

    private static func truncateIfNeeded(_ text: String, maxChars: Int?) -> String {
        guard let limit = maxChars, limit > 0, text.count > limit else {
            return text
        }
        return String(text.prefix(limit))
    }
}
