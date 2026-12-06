import AppKit
import Foundation
import LaPlaceCore
import PDFKit

// MARK: - Native Apple PDFKit Book Parser

/// 100% native macOS PDF parser using Apple `PDFKit` (`PDFDocument`).
/// Extracts metadata, hierarchical PDF outline TOC, cover PNG thumbnail, per-page text, and page geometry.
public enum PDFBookParser {

    // MARK: - Fast Metadata Extraction

    public static func extractMetadata(at url: URL) throws -> BookMetadata {
        guard FileManager.default.fileExists(atPath: url.path) else {
            throw BookEngineError.fileNotFound(url.path)
        }
        guard let document = PDFDocument(url: url) else {
            throw BookEngineError.corruptFile("无法打开 PDF 文档：\(url.lastPathComponent)")
        }
        if document.isLocked && !document.unlock(withPassword: "") {
            throw BookEngineError.drmProtected("该 PDF 文档已加密，需要密码才能打开")
        }
        guard document.pageCount > 0 else {
            throw BookEngineError.corruptFile("该 PDF 文档不包含任何页面")
        }
        return readMetadata(from: document, url: url)
    }

    // MARK: - Full PDF Parse

    public static func open(at url: URL) throws -> ParsedBook {
        guard FileManager.default.fileExists(atPath: url.path) else {
            throw BookEngineError.fileNotFound(url.path)
        }
        guard let document = PDFDocument(url: url) else {
            throw BookEngineError.corruptFile("无法打开 PDF 文档：\(url.lastPathComponent)")
        }
        if document.isLocked && !document.unlock(withPassword: "") {
            throw BookEngineError.drmProtected("该 PDF 文档已加密，需要密码才能打开")
        }
        guard document.pageCount > 0 else {
            throw BookEngineError.corruptFile("该 PDF 文档不包含任何页面")
        }

        let metadata = readMetadata(from: document, url: url)

        // Extract hierarchical outline -> BookTOCItem
        var outlineCounter = 0
        var toc: [BookTOCItem] = []
        if let root = document.outlineRoot {
            toc = extractOutlineChildren(of: root, document: document, level: 0, counter: &outlineCounter)
        }

        var pageTitleByIndex: [Int: String] = [:]
        for item in toc.flatMap({ $0.flattened() }) {
            if let pageIdx = item.pageIndex, pageTitleByIndex[pageIdx] == nil, !item.title.isEmpty {
                pageTitleByIndex[pageIdx] = item.title
            }
        }

        // Extract per-page text and dimensions
        let pageCount = document.pageCount
        var chapters: [BookChapter] = []
        var pageSizes: [CGSize] = []
        chapters.reserveCapacity(pageCount)
        pageSizes.reserveCapacity(pageCount)

        for idx in 0..<pageCount {
            guard let page = document.page(at: idx) else {
                pageSizes.append(CGSize(width: 612, height: 792))
                continue
            }
            pageSizes.append(effectivePageSize(for: page))

            let rawText = (page.string ?? "")
                .replacingOccurrences(of: "\r\n", with: "\n")
                .replacingOccurrences(of: "\r", with: "\n")

            let paragraphs = rawText
                .components(separatedBy: "\n")
                .map { $0.trimmingCharacters(in: .whitespaces) }
                .filter { !$0.isEmpty }

            let blocks: [ContentBlock] = paragraphs.map { line in
                .paragraph(runs: [TextRun(text: line)])
            }

            let chapterTitle = pageTitleByIndex[idx] ?? "第 \(idx + 1) 页"
            let chapter = BookChapter(
                id: "pdf-page-\(idx)",
                index: idx,
                title: chapterTitle,
                href: "page:\(idx)",
                plainText: rawText,
                blocks: blocks,
                pageIndex: idx
            )
            chapters.append(chapter)
        }

        // Fallback TOC if PDF has no embedded outline
        if toc.isEmpty && pageCount > 0 {
            let step = pageCount > 50 ? max(1, pageCount / 25) : 1
            var idx = 0
            while idx < pageCount {
                toc.append(BookTOCItem(
                    id: "pdf-toc-\(idx)",
                    title: "第 \(idx + 1) 页",
                    href: "page:\(idx)",
                    chapterIndex: idx,
                    pageIndex: idx,
                    level: 0
                ))
                idx += step
            }
        }

        return ParsedBook(
            sourceURL: url,
            metadata: metadata,
            toc: toc,
            chapters: chapters,
            pdfURL: url,
            pdfPageSizes: pageSizes
        )
    }

    // MARK: - Helpers

    private static func readMetadata(from document: PDFDocument, url: URL) -> BookMetadata {
        let attrs = document.documentAttributes ?? [:]
        let rawTitle = (attrs[PDFDocumentAttribute.titleAttribute] as? String)?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let rawAuthor = (attrs[PDFDocumentAttribute.authorAttribute] as? String)?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let rawSubject = (attrs[PDFDocumentAttribute.subjectAttribute] as? String)?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""

        let fallbackTitle = url.deletingPathExtension().lastPathComponent
        let coverPNG = renderCoverThumbnailPNG(from: document)

        return BookMetadata(
            title: rawTitle.isEmpty ? fallbackTitle : rawTitle,
            author: rawAuthor,
            description: rawSubject,
            language: nil,
            format: .pdf,
            coverImageData: coverPNG
        )
    }

    private static func effectivePageSize(for page: PDFPage) -> CGSize {
        let crop = page.bounds(for: .cropBox)
        let box = (crop.width > 1 && crop.height > 1) ? crop : page.bounds(for: .mediaBox)
        let rot = ((page.rotation % 360) + 360) % 360
        if rot == 90 || rot == 270 {
            return CGSize(width: box.height, height: box.width)
        }
        return box.size
    }

    private static func renderCoverThumbnailPNG(from document: PDFDocument, maxDimension: CGFloat = 640) -> Data? {
        guard let firstPage = document.page(at: 0) else { return nil }
        let crop = firstPage.bounds(for: .cropBox)
        let boxType: PDFDisplayBox = (crop.width > 1 && crop.height > 1) ? .cropBox : .mediaBox
        let size = effectivePageSize(for: firstPage)
        guard size.width > 0 && size.height > 0 else { return nil }

        let aspect = size.width / size.height
        let targetSize: CGSize
        if aspect >= 1.0 {
            targetSize = CGSize(width: maxDimension, height: max(1, round(maxDimension / aspect)))
        } else {
            targetSize = CGSize(width: max(1, round(maxDimension * aspect)), height: maxDimension)
        }

        let image = firstPage.thumbnail(of: targetSize, for: boxType)
        guard let tiff = image.tiffRepresentation,
              let rep = NSBitmapImageRep(data: tiff) else {
            return nil
        }
        return rep.representation(using: .png, properties: [:])
    }

    private static func extractOutlineChildren(
        of parent: PDFOutline,
        document: PDFDocument,
        level: Int,
        counter: inout Int
    ) -> [BookTOCItem] {
        var items: [BookTOCItem] = []
        let count = parent.numberOfChildren
        items.reserveCapacity(count)

        for i in 0..<count {
            guard let child = parent.child(at: i) else { continue }
            counter += 1
            let title = (child.label ?? "").trimmingCharacters(in: .whitespacesAndNewlines)

            var pageIndex: Int?
            if let page = child.destination?.page {
                let idx = document.index(for: page)
                if idx != NSNotFound { pageIndex = idx }
            } else if let gotoAction = child.action as? PDFActionGoTo,
                      let page = gotoAction.destination.page {
                let idx = document.index(for: page)
                if idx != NSNotFound { pageIndex = idx }
            }

            let nested = extractOutlineChildren(of: child, document: document, level: level + 1, counter: &counter)
            let resolvedPage = pageIndex ?? nested.first?.pageIndex ?? 0

            if !title.isEmpty || !nested.isEmpty {
                items.append(BookTOCItem(
                    id: "pdf-outline-\(counter)",
                    title: title.isEmpty ? "第 \(resolvedPage + 1) 页" : title,
                    href: "page:\(resolvedPage)",
                    chapterIndex: resolvedPage,
                    pageIndex: resolvedPage,
                    level: level,
                    children: nested
                ))
            }
        }
        return items
    }
}
