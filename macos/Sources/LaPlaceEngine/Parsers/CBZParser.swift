import Foundation
import LaPlaceCore

// MARK: - Native CBZ Comic Archive Parser

/// Pure-Swift CBZ (ZIP comic book) archive parser with natural filename sorting,
/// optional `ComicInfo.xml` metadata extraction, and lazy page image extraction.
public enum CBZParser {
    private static let supportedImageExtensions: Set<String> = [
        "jpg", "jpeg", "jfif", "png", "webp", "gif", "bmp", "heic", "avif", "jp2", "tif", "tiff"
    ]

    // MARK: - Fast Metadata Extraction

    public static func extractMetadata(at url: URL) throws -> BookMetadata {
        let archive = try ZIPArchive(url: url)
        let imageEntries = sortedImageEntries(in: archive)
        let coverData = imageEntries.first.flatMap { try? archive.extract($0, verifyCRC: false) }
        let comicInfo = parseComicInfo(in: archive)
        let fallbackTitle = url.deletingPathExtension().lastPathComponent

        return BookMetadata(
            title: comicInfo.title.isEmpty ? fallbackTitle : comicInfo.title,
            author: comicInfo.author,
            description: comicInfo.summary,
            language: comicInfo.language,
            format: .cbz,
            coverImageData: coverData
        )
    }

    // MARK: - Full CBZ Parse

    public static func open(at url: URL) throws -> ParsedBook {
        let archive = try ZIPArchive(url: url)
        let imageEntries = sortedImageEntries(in: archive)

        guard !imageEntries.isEmpty else {
            throw BookEngineError.corruptFile("CBZ 压缩包内未包含受支持的图片")
        }

        let coverData = try? archive.extract(imageEntries[0], verifyCRC: false)
        let comicInfo = parseComicInfo(in: archive)
        let fallbackTitle = url.deletingPathExtension().lastPathComponent

        let metadata = BookMetadata(
            title: comicInfo.title.isEmpty ? fallbackTitle : comicInfo.title,
            author: comicInfo.author,
            description: comicInfo.summary,
            language: comicInfo.language,
            format: .cbz,
            coverImageData: coverData
        )

        var chapters: [BookChapter] = []
        var toc: [BookTOCItem] = []
        chapters.reserveCapacity(imageEntries.count)

        // Track folder boundaries for cleaner multi-chapter comic TOCs
        var seenFolders: Set<String> = []
        var folderTOC: [BookTOCItem] = []

        for (index, entry) in imageEntries.enumerated() {
            let fileName = URL(fileURLWithPath: entry.path).deletingPathExtension().lastPathComponent
            let title = "第 \(index + 1) 页"
            let chapter = BookChapter(
                id: "cbz-page-\(index)",
                index: index,
                title: title,
                href: entry.path,
                plainText: fileName,
                blocks: [],
                pageIndex: index
            )
            chapters.append(chapter)

            let folder = EPUBParser.directoryPrefix(of: entry.path)
            if !folder.isEmpty && !seenFolders.contains(folder) {
                seenFolders.insert(folder)
                let folderName = URL(fileURLWithPath: folder).lastPathComponent
                folderTOC.append(BookTOCItem(
                    id: "cbz-folder-\(folderTOC.count)",
                    title: folderName,
                    href: entry.path,
                    chapterIndex: index,
                    pageIndex: index,
                    level: 0
                ))
            }
        }

        if folderTOC.count >= 2 {
            toc = folderTOC
        } else {
            let step = imageEntries.count > 60 ? max(1, imageEntries.count / 30) : 1
            var idx = 0
            while idx < imageEntries.count {
                toc.append(BookTOCItem(
                    id: "cbz-toc-\(idx)",
                    title: "第 \(idx + 1) 页",
                    href: imageEntries[idx].path,
                    chapterIndex: idx,
                    pageIndex: idx,
                    level: 0
                ))
                idx += step
            }
        }

        var resources: [String: Data] = [:]
        if let cover = coverData {
            resources[imageEntries[0].path] = cover
        }

        return ParsedBook(
            sourceURL: url,
            metadata: metadata,
            toc: toc,
            chapters: chapters,
            comicImageEntries: imageEntries.map(\.path),
            resources: resources
        )
    }

    /// Extract a specific comic page image on demand from the CBZ archive.
    public static func extractImage(at archiveURL: URL, entryPath: String) throws -> Data {
        let archive = try ZIPArchive(url: archiveURL)
        return try archive.extract(entryPath, verifyCRC: false)
    }

    // MARK: - Helpers

    private static func sortedImageEntries(in archive: ZIPArchive) -> [ZIPEntry] {
        archive.entries
            .filter { entry in
                guard !entry.isDirectory else { return false }
                let norm = ZIPArchive.normalizePath(entry.path)
                let components = norm.split(separator: "/")
                guard !components.isEmpty else { return false }
                for comp in components {
                    let s = String(comp)
                    if s.hasPrefix(".") || s.lowercased() == "__macosx" {
                        return false
                    }
                }
                let ext = URL(fileURLWithPath: norm.lowercased()).pathExtension
                return supportedImageExtensions.contains(ext)
            }
            .sorted { lhs, rhs in
                lhs.path.localizedStandardCompare(rhs.path) == .orderedAscending
            }
    }

    private struct ComicInfo {
        var title = ""
        var author = ""
        var summary = ""
        var language: String?
    }

    private static func parseComicInfo(in archive: ZIPArchive) -> ComicInfo {
        guard let entry = archive.entries.first(where: {
            URL(fileURLWithPath: $0.path).lastPathComponent.lowercased() == "comicinfo.xml"
        }), let data = try? archive.extract(entry, verifyCRC: false) else {
            return ComicInfo()
        }
        let delegate = ComicInfoXMLDelegate()
        let parser = XMLParser(data: data)
        parser.shouldResolveExternalEntities = false
        parser.delegate = delegate
        parser.parse()
        return delegate.info
    }

    private final class ComicInfoXMLDelegate: NSObject, XMLParserDelegate {
        var info = ComicInfo()
        private var buffer = ""
        private var series = ""

        func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName qName: String?, attributes attributeDict: [String: String] = [:]) {
            buffer = ""
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) {
            buffer.append(string)
        }

        func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) {
            let trimmed = buffer.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { return }
            switch elementName.lowercased() {
            case "title": info.title = trimmed
            case "series": series = trimmed
            case "writer", "author":
                if info.author.isEmpty { info.author = trimmed }
            case "summary": info.summary = trimmed
            case "languageiso": info.language = trimmed
            case "comicinfo":
                if info.title.isEmpty && !series.isEmpty { info.title = series }
            default: break
            }
        }
    }
}
