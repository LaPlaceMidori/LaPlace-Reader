import Foundation
import LaPlaceCore

// MARK: - Native Pure-Swift FictionBook 2 (FB2 & FB2.ZIP) Parser

/// 100% native FictionBook 2 parser supporting both `.fb2` and `.fb2.zip` archives via `XMLParser`.
/// Extracts `<title-info>`, `<coverpage>`, base64 `<binary>` images, nested `<section>` TOC & chapters,
/// `<epigraph>`, `<poem>/<stanza>/<v>`, `<cite>`, and `<body name="notes">` footnotes.
public enum FB2Parser {

    // MARK: - Public Entry Points

    public static func extractMetadata(at url: URL) throws -> BookMetadata {
        let parsed = try open(at: url)
        return parsed.metadata
    }

    public static func open(at url: URL) throws -> ParsedBook {
        guard FileManager.default.fileExists(atPath: url.path) else {
            throw BookEngineError.fileNotFound(url.path)
        }
        let rawXMLData = try loadFB2XMLData(from: url)
        let xmlData = normalizeFB2XMLDataToUTF8(rawXMLData)
        var delegate = FB2XMLDelegate()
        let parser = XMLParser(data: xmlData)
        parser.shouldProcessNamespaces = false
        parser.shouldResolveExternalEntities = false
        parser.delegate = delegate

        if !parser.parse() {
            // Retry once after escaping bare `&` / HTML named entities common in legacy FB2 files
            if let rawStr = String(data: xmlData, encoding: .utf8),
               let repaired = HTMLContentParser.sanitizeXHTMLForXMLParser(rawStr).data(using: .utf8) {
                let retryDelegate = FB2XMLDelegate()
                let retryParser = XMLParser(data: repaired)
                retryParser.shouldProcessNamespaces = false
                retryParser.shouldResolveExternalEntities = false
                retryParser.delegate = retryDelegate
                if retryParser.parse() {
                    delegate = retryDelegate
                } else {
                    throw BookEngineError.corruptFile("解析 FB2 XML 失败：\(parser.parserError?.localizedDescription ?? "语法错误")")
                }
            } else {
                throw BookEngineError.corruptFile("解析 FB2 XML 失败：\(parser.parserError?.localizedDescription ?? "语法错误")")
            }
        }

        let fallbackTitle = url.lastPathComponent
            .replacingOccurrences(of: ".fb2.zip", with: "", options: .caseInsensitive)
            .replacingOccurrences(of: ".fb2", with: "", options: .caseInsensitive)

        let title = delegate.bookTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        let author = delegate.authors.filter { !$0.isEmpty }.joined(separator: ", ")
        let description = delegate.annotationLines.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)

        // Resolve cover image from <coverpage><image l:href="#id"/>
        var coverData: Data?
        if let coverHref = delegate.coverImageHref {
            let key = cleanBinaryKey(coverHref)
            coverData = delegate.binaries[key] ?? delegate.binaries[coverHref]
        }
        if coverData == nil, let firstBinary = delegate.binaries.values.first {
            coverData = firstBinary
        }

        let metadata = BookMetadata(
            title: title.isEmpty ? fallbackTitle : title,
            author: author,
            description: description,
            language: delegate.language,
            format: .fb2,
            coverImageData: coverData
        )

        // Build chapters and hierarchical TOC from parsed FB2 sections
        var chapters: [BookChapter] = []
        var toc: [BookTOCItem] = []

        func convertSection(_ sec: FB2XMLDelegate.ParsedSection, level: Int) -> BookTOCItem? {
            var resolvedBlocks: [ContentBlock] = []
            var resolvedStyles: [Int: BlockVisualStyle] = [:]
            var resolvedAnchors: [String: Int] = [:]

            for item in sec.blocks {
                switch item {
                case .imagePlaceholder(let href, let anchorId):
                    let key = cleanBinaryKey(href)
                    if let data = delegate.binaries[key] ?? delegate.binaries[href], !data.isEmpty {
                        let idx = resolvedBlocks.count
                        resolvedBlocks.append(.image(data: data, alt: key, caption: nil))
                        if let anchorId, !anchorId.isEmpty {
                            resolvedAnchors[anchorId] = idx
                        }
                    }
                case .content(let contentBlock, let visualStyle, let anchorId):
                    let idx = resolvedBlocks.count
                    resolvedBlocks.append(contentBlock)
                    if let visualStyle, !visualStyle.isEmpty {
                        resolvedStyles[idx] = visualStyle
                    }
                    if let anchorId, !anchorId.isEmpty {
                        resolvedAnchors[anchorId] = idx
                    }
                }
            }

            let chapterIndex: Int
            if !resolvedBlocks.isEmpty || sec.children.isEmpty {
                chapterIndex = chapters.count
                let sectionTitle = sec.title.isEmpty ? "第 \(chapterIndex + 1) 节" : sec.title
                var finalBlocks = resolvedBlocks
                var finalStyles = resolvedStyles
                var finalAnchors = resolvedAnchors

                if !sec.title.isEmpty {
                    let alreadyStartsWithHeading: Bool
                    if case .heading = finalBlocks.first { alreadyStartsWithHeading = true } else { alreadyStartsWithHeading = false }
                    if !alreadyStartsWithHeading {
                        finalBlocks.insert(.heading(level: min(level + 1, 6), text: sectionTitle), at: 0)
                        // Shift style & anchor indices by +1
                        var shiftedStyles: [Int: BlockVisualStyle] = [:]
                        for (k, v) in finalStyles { shiftedStyles[k + 1] = v }
                        finalStyles = shiftedStyles
                        var shiftedAnchors: [String: Int] = [:]
                        for (k, v) in finalAnchors { shiftedAnchors[k] = v + 1 }
                        finalAnchors = shiftedAnchors
                    }
                }
                if !sec.id.isEmpty && finalAnchors[sec.id] == nil {
                    finalAnchors[sec.id] = 0
                }
                let chapter = BookChapter(
                    id: sec.id.isEmpty ? "fb2-sec-\(chapterIndex)" : sec.id,
                    index: chapterIndex,
                    title: sectionTitle,
                    href: "fb2:section:\(chapterIndex)",
                    blocks: finalBlocks,
                    footnotes: delegate.notesMap,
                    blockStyles: finalStyles,
                    anchorBlockIndices: finalAnchors
                )
                chapters.append(chapter)
            } else {
                chapterIndex = chapters.count
            }

            let childTOCs = sec.children.compactMap { convertSection($0, level: level + 1) }
            let tocTitle = sec.title.isEmpty ? (chapters.indices.contains(chapterIndex) ? chapters[chapterIndex].title : "章节") : sec.title

            return BookTOCItem(
                id: "fb2-toc-\(chapterIndex)-\(level)",
                title: tocTitle,
                href: "fb2:section:\(chapterIndex)",
                chapterIndex: min(chapterIndex, max(0, chapters.count - 1)),
                level: level,
                children: childTOCs
            )
        }

        for rootSec in delegate.rootSections {
            if let tocItem = convertSection(rootSec, level: 0) {
                toc.append(tocItem)
            }
        }

        // Fallback if body had paragraphs outside <section>
        if chapters.isEmpty && !delegate.orphanBlocks.isEmpty {
            var blocks: [ContentBlock] = []
            var styles: [Int: BlockVisualStyle] = [:]
            var anchors: [String: Int] = [:]
            for item in delegate.orphanBlocks {
                switch item {
                case .content(let b, let vs, let aid):
                    let idx = blocks.count
                    blocks.append(b)
                    if let vs, !vs.isEmpty { styles[idx] = vs }
                    if let aid, !aid.isEmpty { anchors[aid] = idx }
                case .imagePlaceholder(let href, let aid):
                    let key = cleanBinaryKey(href)
                    if let imgData = delegate.binaries[key] ?? delegate.binaries[href] {
                        let idx = blocks.count
                        blocks.append(.image(data: imgData, alt: key, caption: nil))
                        if let aid, !aid.isEmpty { anchors[aid] = idx }
                    }
                }
            }
            let ch = BookChapter(
                index: 0,
                title: metadata.title,
                href: "fb2:section:0",
                blocks: blocks,
                footnotes: delegate.notesMap,
                blockStyles: styles,
                anchorBlockIndices: anchors
            )
            chapters.append(ch)
            toc.append(BookTOCItem(id: "fb2-toc-0", title: metadata.title, href: ch.href, chapterIndex: 0, level: 0))
        }

        return ParsedBook(
            sourceURL: url,
            metadata: metadata,
            toc: toc,
            chapters: chapters,
            resources: delegate.binaries
        )
    }

    // MARK: - Helpers

    private static func loadFB2XMLData(from url: URL) throws -> Data {
        let lower = url.lastPathComponent.lowercased()
        let raw = try Data(contentsOf: url, options: [.mappedIfSafe])

        // Check ZIP magic `PK\x03\x04` OR `.zip` / `.fbz` extension
        let isZipMagic = raw.count >= 4 && raw[0] == 0x50 && raw[1] == 0x4B && raw[2] == 0x03 && raw[3] == 0x04
        if isZipMagic || lower.hasSuffix(".zip") || lower.hasSuffix(".fbz") {
            let archive = try ZIPArchive(data: raw)
            guard let fb2Entry = archive.entries.first(where: { !$0.isDirectory && $0.path.lowercased().hasSuffix(".fb2") })
                    ?? archive.entries.first(where: { !$0.isDirectory }) else {
                throw BookEngineError.corruptFile("压缩包内未找到 .fb2 文件")
            }
            return try archive.extract(fb2Entry, verifyCRC: false)
        }

        return raw
    }

    private static func cleanBinaryKey(_ href: String) -> String {
        href.hasPrefix("#") ? String(href.dropFirst()) : href
    }

    /// Transcodes non-UTF-8 FB2 XML payloads (e.g. `windows-1251`, `koi8-r`, `gb18030`, `gbk`, `iso-8859-1`,
    /// `utf-16`) cleanly into UTF-8 and rewrites the XML encoding header so `XMLParser` never fails or garbles text.
    internal static func normalizeFB2XMLDataToUTF8(_ raw: Data) -> Data {
        guard !raw.isEmpty else { return raw }

        // Handle UTF-8 BOM
        if raw.count >= 3 && raw[0] == 0xEF && raw[1] == 0xBB && raw[2] == 0xBF {
            return raw.dropFirst(3)
        }
        // Handle UTF-16 BOMs
        if raw.count >= 2 && ((raw[0] == 0xFF && raw[1] == 0xFE) || (raw[0] == 0xFE && raw[1] == 0xFF)) {
            let enc: String.Encoding = (raw[0] == 0xFF) ? .utf16LittleEndian : .utf16BigEndian
            if let decoded = String(data: raw.dropFirst(2), encoding: enc) {
                return rewriteXMLEncodingToUTF8(decoded).data(using: .utf8) ?? raw
            }
        }

        // Inspect ASCII prolog for `<?xml ... encoding="..." ?>`
        let prolog = String(data: raw.prefix(256), encoding: .isoLatin1) ?? ""
        if let regex = try? NSRegularExpression(pattern: #"encoding\s*=\s*['"]([^'"]+)['"]"#, options: [.caseInsensitive]),
           let match = regex.firstMatch(in: prolog, range: NSRange(prolog.startIndex..., in: prolog)),
           match.numberOfRanges >= 2 {
            let r = match.range(at: 1)
            if r.location != NSNotFound {
                let declared = (prolog as NSString).substring(with: r).trimmingCharacters(in: .whitespacesAndNewlines)
                let lower = declared.lowercased()
                if lower != "utf-8" && lower != "utf8" {
                    if let enc = HTMLContentParser.stringEncoding(forIANACharset: lower),
                       let decoded = String(data: raw, encoding: enc) {
                        return rewriteXMLEncodingToUTF8(decoded).data(using: .utf8) ?? raw
                    }
                }
            }
        }

        // Already valid UTF-8
        if String(data: raw, encoding: .utf8) != nil {
            return raw
        }

        // Fallback decoding for undeclared legacy Russian/Chinese FB2 files
        for fallbackEnc in [
            String.Encoding.windowsCP1251,
            HTMLContentParser.stringEncoding(forIANACharset: "gb18030") ?? .utf8,
            HTMLContentParser.stringEncoding(forIANACharset: "koi8-r") ?? .utf8,
            String.Encoding.windowsCP1252
        ] {
            if let decoded = String(data: raw, encoding: fallbackEnc) {
                return rewriteXMLEncodingToUTF8(decoded).data(using: .utf8) ?? raw
            }
        }
        return raw
    }

    private static func rewriteXMLEncodingToUTF8(_ xml: String) -> String {
        guard let regex = try? NSRegularExpression(
            pattern: #"(<\?xml[^>]*encoding\s*=\s*['"])[^'"]+(['"])"#,
            options: [.caseInsensitive]
        ) else { return xml }
        return regex.stringByReplacingMatches(
            in: xml,
            range: NSRange(xml.startIndex..., in: xml),
            withTemplate: "$1UTF-8$2"
        )
    }

    // MARK: - FB2 XML Delegate

    private final class FB2XMLDelegate: NSObject, XMLParserDelegate {
        enum SectionItem {
            case content(ContentBlock, BlockVisualStyle? = nil, anchorId: String? = nil)
            case imagePlaceholder(href: String, anchorId: String? = nil)
        }

        final class ParsedSection {
            var id: String = ""
            var title: String = ""
            var blocks: [SectionItem] = []
            var children: [ParsedSection] = []
        }

        // Metadata
        var bookTitle = ""
        var authors: [String] = []
        var annotationLines: [String] = []
        var language: String?
        var coverImageHref: String?
        var binaries: [String: Data] = [:]

        // Sections & notes
        var rootSections: [ParsedSection] = []
        var orphanBlocks: [SectionItem] = []
        var notesMap: [String: String] = [:]

        // State tracking
        private var inTitleInfo = false
        private var inAuthor = false
        private var inAnnotation = false
        private var inCoverpage = false
        private var authorFirst = ""
        private var authorMiddle = ""
        private var authorLast = ""
        private var authorNick = ""

        private var inBinary = false
        private var currentBinaryId = ""
        private var binaryBase64Buffer = ""

        private var inMainBody = false
        private var inNotesBody = false
        private var currentNoteId = ""
        private var currentNoteBuffer = ""

        private var sectionStack: [ParsedSection] = []
        private var inTitle = false
        private var titleLines: [String] = []
        private var inEpigraph = false
        private var inCite = false
        private var inPoem = false
        private var poemRuns: [TextRun] = []
        private var inVerse = false
        private var verseRuns: [TextRun] = []
        private var inSubtitle = false
        private var inTextAuthor = false
        private var lastWasEmptyLine = false

        // Table state
        private var inTable = false
        private var tableHeaders: [String] = []
        private var tableRows: [[String]] = []
        private var currentRow: [String] = []
        private var currentRowIsHeader = false
        private var inTableCell = false
        private var cellBuffer = ""

        // Inline text state
        private var inParagraph = false
        private var currentParagraphId: String?
        private var currentRuns: [TextRun] = []
        private var simpleBuffer = ""
        private var boldDepth = 0
        private var italicDepth = 0
        private var strikeDepth = 0
        private var codeDepth = 0
        private var activeLinkHref: String?
        private var activeFootnoteRef: String?

        func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName qName: String?, attributes attributeDict: [String: String] = [:]) {
            let tag = elementName.split(separator: ":").last.map(String.init)?.lowercased() ?? elementName.lowercased()

            func hrefAttr() -> String? {
                for (k, v) in attributeDict {
                    let lk = k.lowercased()
                    if lk == "href" || lk.hasSuffix(":href") { return v }
                }
                return nil
            }

            if tag != "empty-line" && inMainBody && !inNotesBody {
                lastWasEmptyLine = false
            }

            switch tag {
            case "title-info":
                inTitleInfo = true
            case "author":
                if inTitleInfo {
                    inAuthor = true
                    authorFirst = ""; authorMiddle = ""; authorLast = ""; authorNick = ""
                }
            case "annotation":
                if inTitleInfo { inAnnotation = true }
            case "coverpage":
                if inTitleInfo { inCoverpage = true }
            case "binary":
                inBinary = true
                currentBinaryId = attributeDict["id"] ?? ""
                binaryBase64Buffer = ""

            case "body":
                let name = (attributeDict["name"] ?? "").lowercased()
                if name == "notes" || name == "footnotes" || name == "comments" {
                    inNotesBody = true
                } else if !inMainBody {
                    inMainBody = true
                }

            case "section":
                if inNotesBody {
                    currentNoteId = attributeDict["id"] ?? ""
                    currentNoteBuffer = ""
                } else if inMainBody {
                    let sec = ParsedSection()
                    sec.id = attributeDict["id"] ?? ""
                    if let parent = sectionStack.last {
                        parent.children.append(sec)
                    } else {
                        rootSections.append(sec)
                    }
                    sectionStack.append(sec)
                }

            case "title":
                if inMainBody && !inPoem {
                    inTitle = true
                    titleLines = []
                } else if inPoem {
                    inTitle = true
                    titleLines = []
                }
            case "subtitle":
                if inMainBody {
                    inSubtitle = true
                    simpleBuffer = ""
                }
            case "epigraph":
                if inMainBody { inEpigraph = true }
            case "cite":
                if inMainBody { inCite = true }
            case "poem":
                if inMainBody {
                    inPoem = true
                    poemRuns = []
                }
            case "stanza":
                if inPoem && !poemRuns.isEmpty {
                    poemRuns.append(TextRun(text: "\n"))
                }
            case "v":
                if inPoem {
                    inVerse = true
                    verseRuns = []
                }
            case "text-author":
                if inMainBody {
                    inTextAuthor = true
                    simpleBuffer = ""
                }
            case "table":
                if inMainBody && !inNotesBody {
                    inTable = true
                    tableHeaders = []
                    tableRows = []
                }
            case "tr":
                if inTable {
                    currentRow = []
                    currentRowIsHeader = false
                }
            case "th":
                if inTable {
                    inTableCell = true
                    currentRowIsHeader = true
                    cellBuffer = ""
                }
            case "td":
                if inTable {
                    inTableCell = true
                    cellBuffer = ""
                }
            case "p":
                if inAnnotation || inNotesBody || inTitle {
                    simpleBuffer = ""
                } else if inMainBody && !inTableCell {
                    inParagraph = true
                    currentParagraphId = attributeDict["id"]
                    currentRuns = []
                }
            case "empty-line":
                if inMainBody && !inNotesBody && !lastWasEmptyLine {
                    lastWasEmptyLine = true
                    appendBlock(.content(.horizontalRule))
                }
            case "image":
                if let href = hrefAttr(), !href.isEmpty {
                    if inCoverpage {
                        coverImageHref = href
                    } else if inMainBody {
                        // If inline inside a paragraph that already has text, flush preceding text first
                        if inParagraph && !currentRuns.isEmpty {
                            let nonEmpty = currentRuns.filter { !$0.text.isEmpty }
                            if !nonEmpty.map(\.text).joined().trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                                appendBlock(.content(inEpigraph || inCite ? .blockquote(runs: nonEmpty) : .paragraph(runs: nonEmpty), nil, anchorId: currentParagraphId))
                            }
                            currentRuns = []
                            currentParagraphId = nil
                        }
                        appendBlock(.imagePlaceholder(href: href, anchorId: attributeDict["id"]))
                    }
                }
            case "strong":
                boldDepth += 1
            case "emphasis":
                italicDepth += 1
            case "strikethrough":
                strikeDepth += 1
            case "code":
                codeDepth += 1
            case "a":
                let href = hrefAttr()
                activeLinkHref = href
                let linkType = (attributeDict["type"] ?? "").lowercased()
                if linkType == "note" || (href?.hasPrefix("#") == true) {
                    activeFootnoteRef = href.map { $0.hasPrefix("#") ? String($0.dropFirst()) : $0 }
                }
            case "book-title", "first-name", "middle-name", "last-name", "nickname", "lang":
                simpleBuffer = ""
            default:
                break
            }
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) {
            if inBinary {
                binaryBase64Buffer.append(string)
                return
            }
            if inNotesBody {
                currentNoteBuffer.append(string)
                return
            }
            if inTableCell {
                cellBuffer.append(string)
                return
            }
            if inVerse {
                appendVerseRun(string)
                return
            }
            if inParagraph {
                appendRun(string)
                return
            }
            simpleBuffer.append(string)
        }

        func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) {
            let tag = elementName.split(separator: ":").last.map(String.init)?.lowercased() ?? elementName.lowercased()
            let trimmed = simpleBuffer.trimmingCharacters(in: .whitespacesAndNewlines)

            switch tag {
            case "book-title":
                if inTitleInfo && bookTitle.isEmpty { bookTitle = trimmed }
            case "first-name":
                if inAuthor { authorFirst = trimmed }
            case "middle-name":
                if inAuthor { authorMiddle = trimmed }
            case "last-name":
                if inAuthor { authorLast = trimmed }
            case "nickname":
                if inAuthor { authorNick = trimmed }
            case "lang":
                if inTitleInfo && language == nil && !trimmed.isEmpty { language = trimmed }
            case "author":
                if inAuthor {
                    let parts = [authorFirst, authorMiddle, authorLast].filter { !$0.isEmpty }
                    let full = parts.isEmpty ? authorNick : parts.joined(separator: " ")
                    if !full.isEmpty { authors.append(full) }
                    inAuthor = false
                }
            case "annotation":
                inAnnotation = false
            case "coverpage":
                inCoverpage = false
            case "title-info":
                inTitleInfo = false
            case "binary":
                if inBinary && !currentBinaryId.isEmpty {
                    if let decoded = Data(base64Encoded: binaryBase64Buffer, options: [.ignoreUnknownCharacters]) {
                        binaries[currentBinaryId] = decoded
                    }
                }
                inBinary = false
                currentBinaryId = ""
                binaryBase64Buffer = ""

            case "body":
                if inNotesBody { inNotesBody = false }
                else if inMainBody { inMainBody = false }

            case "section":
                if inNotesBody {
                    let noteText = currentNoteBuffer
                        .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
                        .trimmingCharacters(in: .whitespacesAndNewlines)
                    if !currentNoteId.isEmpty && !noteText.isEmpty {
                        notesMap[currentNoteId] = noteText
                    }
                    currentNoteId = ""
                    currentNoteBuffer = ""
                } else if !sectionStack.isEmpty {
                    sectionStack.removeLast()
                }

            case "title":
                if inTitle {
                    let combined = titleLines.filter { !$0.isEmpty }.joined(separator: " ")
                    if inPoem {
                        if !combined.isEmpty {
                            appendBlock(.content(
                                .heading(level: 3, text: combined),
                                BlockVisualStyle(textAlign: .center, textIndentEm: 0)
                            ))
                        }
                    } else if let current = sectionStack.last, current.title.isEmpty {
                        current.title = combined
                    }
                    inTitle = false
                    titleLines = []
                }

            case "subtitle":
                if inSubtitle {
                    if !trimmed.isEmpty {
                        appendBlock(.content(
                            .heading(level: 3, text: trimmed),
                            BlockVisualStyle(textAlign: .center, textIndentEm: 0)
                        ))
                    }
                    inSubtitle = false
                    simpleBuffer = ""
                }

            case "text-author":
                if inTextAuthor {
                    if !trimmed.isEmpty {
                        appendBlock(.content(
                            .paragraph(runs: [TextRun(text: "—— " + trimmed, isItalic: true)]),
                            BlockVisualStyle(textAlign: .right, isItalic: true, textIndentEm: 0)
                        ))
                    }
                    inTextAuthor = false
                    simpleBuffer = ""
                }

            case "epigraph":
                inEpigraph = false
            case "cite":
                inCite = false
            case "v":
                if inVerse {
                    let joined = verseRuns.map(\.text).joined().trimmingCharacters(in: .whitespacesAndNewlines)
                    if !joined.isEmpty {
                        if !poemRuns.isEmpty {
                            poemRuns.append(TextRun(text: "\n"))
                        }
                        poemRuns.append(contentsOf: verseRuns)
                    }
                    inVerse = false
                    verseRuns = []
                }
            case "poem":
                if inPoem {
                    let combined = poemRuns.map(\.text).joined().trimmingCharacters(in: .whitespacesAndNewlines)
                    if !combined.isEmpty {
                        appendBlock(.content(
                            .blockquote(runs: poemRuns),
                            BlockVisualStyle(isItalic: true, textIndentEm: 0)
                        ))
                    }
                    inPoem = false
                    poemRuns = []
                }

            case "th", "td":
                if inTableCell {
                    let cellText = cellBuffer
                        .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
                        .trimmingCharacters(in: .whitespacesAndNewlines)
                    currentRow.append(cellText)
                    inTableCell = false
                    cellBuffer = ""
                }
            case "tr":
                if inTable && !currentRow.isEmpty {
                    if currentRowIsHeader && tableHeaders.isEmpty {
                        tableHeaders = currentRow
                    } else {
                        tableRows.append(currentRow)
                    }
                    currentRow = []
                }
            case "table":
                if inTable && (!tableHeaders.isEmpty || !tableRows.isEmpty) {
                    appendBlock(.content(.table(headers: tableHeaders, rows: tableRows)))
                }
                inTable = false
                tableHeaders = []
                tableRows = []

            case "p":
                if inAnnotation {
                    if !trimmed.isEmpty { annotationLines.append(trimmed) }
                    simpleBuffer = ""
                } else if inTitle {
                    if !trimmed.isEmpty { titleLines.append(trimmed) }
                    simpleBuffer = ""
                } else if inNotesBody {
                    currentNoteBuffer.append(" ")
                } else if inParagraph {
                    let nonEmpty = currentRuns.filter { !$0.text.isEmpty }
                    let combined = nonEmpty.map(\.text).joined().trimmingCharacters(in: .whitespacesAndNewlines)
                    if !combined.isEmpty {
                        if inEpigraph || inCite {
                            appendBlock(.content(.blockquote(runs: nonEmpty), BlockVisualStyle(isItalic: inEpigraph ? true : nil, textIndentEm: 0), anchorId: currentParagraphId))
                        } else {
                            appendBlock(.content(.paragraph(runs: nonEmpty), nil, anchorId: currentParagraphId))
                        }
                    }
                    inParagraph = false
                    currentParagraphId = nil
                    currentRuns = []
                }

            case "strong": boldDepth = max(0, boldDepth - 1)
            case "emphasis": italicDepth = max(0, italicDepth - 1)
            case "strikethrough": strikeDepth = max(0, strikeDepth - 1)
            case "code": codeDepth = max(0, codeDepth - 1)
            case "a":
                activeLinkHref = nil
                activeFootnoteRef = nil
            default:
                break
            }
        }

        private func appendRun(_ text: String) {
            let normalized = text.replacingOccurrences(of: #"[\r\n\t]+"#, with: " ", options: .regularExpression)
            guard !normalized.isEmpty else { return }
            let run = TextRun(
                text: normalized,
                isBold: boldDepth > 0,
                isItalic: italicDepth > 0 || inEpigraph,
                isStrikethrough: strikeDepth > 0,
                isCode: codeDepth > 0,
                linkHref: activeLinkHref,
                footnoteRef: activeFootnoteRef
            )
            currentRuns.append(run)
        }

        private func appendVerseRun(_ text: String) {
            let normalized = text.replacingOccurrences(of: #"[\r\n\t]+"#, with: " ", options: .regularExpression)
            guard !normalized.isEmpty else { return }
            let run = TextRun(
                text: normalized,
                isBold: boldDepth > 0,
                isItalic: true,
                isStrikethrough: strikeDepth > 0,
                isCode: codeDepth > 0,
                linkHref: activeLinkHref,
                footnoteRef: activeFootnoteRef
            )
            verseRuns.append(run)
        }

        private func appendBlock(_ item: SectionItem) {
            if let current = sectionStack.last {
                current.blocks.append(item)
            } else {
                orphanBlocks.append(item)
            }
        }
    }
}
