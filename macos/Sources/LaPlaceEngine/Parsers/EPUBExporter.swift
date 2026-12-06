import Foundation
import LaPlaceCore

// MARK: - Native Pure-Swift EPUB 3 Exporter

/// Exports any `ParsedBook` or `.txt` file into a valid EPUB 3 archive using `ZIPWriter`.
/// Guarantees an uncompressed `.stored` `mimetype` first entry with zero extra fields per EPUB OCF spec.
public enum EPUBExporter {

    /// Convert a TXT file directly to an EPUB 3 archive using optional `ChapterSplitRule`.
    public static func exportTXT(
        from txtURL: URL,
        to destinationURL: URL,
        chapterSplitRule: ChapterSplitRule? = nil
    ) throws {
        let parsed = try TXTParser.open(at: txtURL, chapterSplitRule: chapterSplitRule)
        try export(book: parsed, to: destinationURL)
    }

    /// Export a `ParsedBook` into a valid EPUB 3 archive on disk.
    public static func export(book: ParsedBook, to destinationURL: URL) throws {
        let data = try buildEPUBData(from: book)
        try FileManager.default.createDirectory(
            at: destinationURL.deletingLastPathComponent(),
            withIntermediateDirectories: true
        )
        try data.write(to: destinationURL, options: .atomic)
    }

    /// Build a valid EPUB 3 binary archive in memory.
    public static func buildEPUBData(from book: ParsedBook) throws -> Data {
        var writer = ZIPWriter()

        // 1. EPUB OCF requirement: `mimetype` MUST be the very first entry, uncompressed (STORED), no extra field
        try writer.addEntry(
            path: "mimetype",
            data: Data("application/epub+zip".utf8),
            compression: .stored
        )

        // 2. META-INF/container.xml
        let containerXML = """
        <?xml version="1.0" encoding="UTF-8"?>
        <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
          <rootfiles>
            <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
          </rootfiles>
        </container>
        """
        try writer.addEntry(path: "META-INF/container.xml", data: Data(containerXML.utf8), compression: .deflated)

        // 3. Default clean stylesheet
        let css = """
        body { font-family: serif; line-height: 1.7; margin: 1.2em; }
        h1, h2, h3 { line-height: 1.3; margin-top: 1.2em; }
        p { text-indent: 2em; margin: 0.6em 0; }
        blockquote { margin: 1em 1.5em; padding-left: 1em; border-left: 3px solid #999; font-style: italic; }
        pre { font-family: monospace; white-space: pre-wrap; padding: 0.8em; background: #f4f4f4; }
        """
        try writer.addEntry(path: "OEBPS/style.css", data: Data(css.utf8), compression: .deflated)

        // 4. Optional cover image
        var coverManifestItem = ""
        var coverMeta = ""
        if let coverData = book.coverImageData, !coverData.isEmpty {
            let isPNG = coverData.starts(with: [0x89, 0x50, 0x4E, 0x47])
            let coverExt = isPNG ? "png" : "jpg"
            let coverMime = isPNG ? "image/png" : "image/jpeg"
            let coverFile = "cover.\(coverExt)"
            try writer.addEntry(path: "OEBPS/\(coverFile)", data: coverData, compression: .deflated)
            coverManifestItem = "    <item id=\"cover-image\" href=\"\(coverFile)\" media-type=\"\(coverMime)\" properties=\"cover-image\"/>\n"
            coverMeta = "    <meta name=\"cover\" content=\"cover-image\"/>\n"
        }

        // 5. Chapter XHTML files
        var manifestItems: [String] = []
        var spineItems: [String] = []
        var navListItems: [String] = []
        var ncxNavPoints: [String] = []

        let chaptersToWrite = book.chapters.isEmpty
            ? [BookChapter(index: 0, title: book.title, href: "chapter_0001.xhtml", blocks: [.paragraph(runs: [TextRun(text: "")])])]
            : book.chapters

        for (idx, chapter) in chaptersToWrite.enumerated() {
            let fileNum = String(format: "%04d", idx + 1)
            let itemId = "ch\(fileNum)"
            let fileName = "chapter_\(fileNum).xhtml"
            let xhtml = renderChapterXHTML(chapter: chapter, language: book.language ?? "zh-CN")
            try writer.addEntry(path: "OEBPS/\(fileName)", data: Data(xhtml.utf8), compression: .deflated)

            manifestItems.append("    <item id=\"\(itemId)\" href=\"\(fileName)\" media-type=\"application/xhtml+xml\"/>")
            spineItems.append("    <itemref idref=\"\(itemId)\"/>")
            navListItems.append("      <li><a href=\"\(fileName)\">\(xmlEscape(chapter.title))</a></li>")
            ncxNavPoints.append("""
                <navPoint id="navPoint-\(idx + 1)" playOrder="\(idx + 1)">
                  <navLabel><text>\(xmlEscape(chapter.title))</text></navLabel>
                  <content src="\(fileName)"/>
                </navPoint>
            """)
        }

        // 6. EPUB 3 nav.xhtml
        let navXHTML = """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE html>
        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
        <head>
          <meta charset="utf-8"/>
          <title>\(xmlEscape(book.title))</title>
        </head>
        <body>
          <nav epub:type="toc" id="toc">
            <h1>目录</h1>
            <ol>
        \(navListItems.joined(separator: "\n"))
            </ol>
          </nav>
        </body>
        </html>
        """
        try writer.addEntry(path: "OEBPS/nav.xhtml", data: Data(navXHTML.utf8), compression: .deflated)

        // 7. EPUB 2 compatibility toc.ncx
        let bookUUID = "urn:uuid:\(UUID().uuidString.lowercased())"
        let ncxXML = """
        <?xml version="1.0" encoding="UTF-8"?>
        <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
          <head>
            <meta name="dtb:uid" content="\(bookUUID)"/>
            <meta name="dtb:depth" content="1"/>
          </head>
          <docTitle><text>\(xmlEscape(book.title))</text></docTitle>
          <navMap>
        \(ncxNavPoints.joined(separator: "\n"))
          </navMap>
        </ncx>
        """
        try writer.addEntry(path: "OEBPS/toc.ncx", data: Data(ncxXML.utf8), compression: .deflated)

        // 8. OEBPS/content.opf
        let isoDate = ISO8601DateFormatter().string(from: Date())
        let lang = xmlEscape(book.language ?? "zh-CN")
        let opfXML = """
        <?xml version="1.0" encoding="UTF-8"?>
        <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="BookId">
          <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
            <dc:identifier id="BookId">\(bookUUID)</dc:identifier>
            <dc:title>\(xmlEscape(book.title))</dc:title>
            <dc:creator>\(xmlEscape(book.author.isEmpty ? "未知作者" : book.author))</dc:creator>
            <dc:language>\(lang)</dc:language>
            <dc:description>\(xmlEscape(book.bookDescription))</dc:description>
            <meta property="dcterms:modified">\(isoDate)</meta>
        \(coverMeta)  </metadata>
          <manifest>
            <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
            <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
            <item id="css" href="style.css" media-type="text/css"/>
        \(coverManifestItem)\(manifestItems.joined(separator: "\n"))
          </manifest>
          <spine toc="ncx">
        \(spineItems.joined(separator: "\n"))
          </spine>
        </package>
        """
        try writer.addEntry(path: "OEBPS/content.opf", data: Data(opfXML.utf8), compression: .deflated)

        return writer.finalizeData()
    }

    // MARK: - XHTML Rendering

    private static func renderChapterXHTML(chapter: BookChapter, language: String) -> String {
        var bodyParts: [String] = []
        for block in chapter.blocks {
            switch block {
            case .heading(let level, let text):
                let clamped = max(1, min(6, level))
                bodyParts.append("  <h\(clamped)>\(xmlEscape(text))</h\(clamped)>")
            case .paragraph(let runs):
                bodyParts.append("  <p>\(renderRuns(runs))</p>")
            case .blockquote(let runs):
                bodyParts.append("  <blockquote><p>\(renderRuns(runs))</p></blockquote>")
            case .codeBlock(let lang, let code):
                let cls = lang.map { " class=\"language-\(xmlEscape($0))\"" } ?? ""
                bodyParts.append("  <pre><code\(cls)>\(xmlEscape(code))</code></pre>")
            case .image(_, let alt, let caption):
                if let cap = caption, !cap.isEmpty {
                    bodyParts.append("  <p><em>\(xmlEscape(cap))</em></p>")
                } else if !alt.isEmpty {
                    bodyParts.append("  <p><em>[\(xmlEscape(alt))]</em></p>")
                }
            case .listItem(_, _, let runs):
                bodyParts.append("  <p>• \(renderRuns(runs))</p>")
            case .horizontalRule:
                bodyParts.append("  <hr/>")
            case .table(let headers, let rows):
                var t = "  <table>"
                if !headers.isEmpty {
                    t += "<tr>" + headers.map { "<th>\(xmlEscape($0))</th>" }.joined() + "</tr>"
                }
                for row in rows {
                    t += "<tr>" + row.map { "<td>\(xmlEscape($0))</td>" }.joined() + "</tr>"
                }
                t += "</table>"
                bodyParts.append(t)
            case .footnote(let id, let text):
                bodyParts.append("  <aside epub:type=\"footnote\" id=\"\(xmlEscape(id))\">\(xmlEscape(text))</aside>")
            }
        }

        return """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE html>
        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="\(xmlEscape(language))">
        <head>
          <meta charset="utf-8"/>
          <title>\(xmlEscape(chapter.title))</title>
          <link rel="stylesheet" type="text/css" href="style.css"/>
        </head>
        <body>
        \(bodyParts.joined(separator: "\n"))
        </body>
        </html>
        """
    }

    private static func renderRuns(_ runs: [TextRun]) -> String {
        runs.map { run in
            var html = xmlEscape(run.text).replacingOccurrences(of: "\n", with: "<br/>")
            if run.isCode { html = "<code>\(html)</code>" }
            if run.isBold { html = "<strong>\(html)</strong>" }
            if run.isItalic { html = "<em>\(html)</em>" }
            if run.isUnderline { html = "<u>\(html)</u>" }
            if run.isStrikethrough { html = "<s>\(html)</s>" }
            if let href = run.linkHref, !href.isEmpty {
                html = "<a href=\"\(xmlEscape(href))\">\(html)</a>"
            }
            return html
        }.joined()
    }

    private static func xmlEscape(_ text: String) -> String {
        var out = ""
        out.reserveCapacity(text.count)
        for ch in text {
            switch ch {
            case "&": out.append("&amp;")
            case "<": out.append("&lt;")
            case ">": out.append("&gt;")
            case "\"": out.append("&quot;")
            case "'": out.append("&apos;")
            default: out.append(ch)
            }
        }
        return out
    }
}
