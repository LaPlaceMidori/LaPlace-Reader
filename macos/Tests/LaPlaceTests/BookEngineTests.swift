import AppKit
import CoreGraphics
import Foundation
import PDFKit
import XCTest
@testable import LaPlaceCore
@testable import LaPlaceEngine

final class BookEngineTests: XCTestCase {
    private var tempDir: URL!
    private let router = BookEngineRouter.shared

    override func setUp() async throws {
        try await super.setUp()
        tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("LaPlaceEngineTests-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
    }

    override func tearDown() async throws {
        if let tempDir {
            try? FileManager.default.removeItem(at: tempDir)
        }
        try await super.tearDown()
    }

    // MARK: - Helpers

    /// Generates a real 16x16 solid PNG in memory via AppKit/CoreGraphics.
    private func makeTestPNG(red: CGFloat = 0.2, green: CGFloat = 0.5, blue: CGFloat = 0.8) -> Data {
        let rep = NSBitmapImageRep(
            bitmapDataPlanes: nil,
            pixelsWide: 16,
            pixelsHigh: 16,
            bitsPerSample: 8,
            samplesPerPixel: 4,
            hasAlpha: true,
            isPlanar: false,
            colorSpaceName: .deviceRGB,
            bytesPerRow: 0,
            bitsPerPixel: 0
        )!
        NSGraphicsContext.saveGraphicsState()
        NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: rep)
        NSColor(calibratedRed: red, green: green, blue: blue, alpha: 1.0).setFill()
        NSBezierPath(rect: NSRect(x: 0, y: 0, width: 16, height: 16)).fill()
        NSGraphicsContext.restoreGraphicsState()
        return rep.representation(using: .png, properties: [:])!
    }

    private func createSyntheticEPUB(at url: URL) throws {
        let coverPNG = makeTestPNG(red: 0.1, green: 0.4, blue: 0.7)

        let containerXML = """
        <?xml version="1.0" encoding="UTF-8"?>
        <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
          <rootfiles>
            <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
          </rootfiles>
        </container>
        """

        let contentOPF = """
        <?xml version="1.0" encoding="UTF-8"?>
        <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
          <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
            <dc:identifier id="uid">urn:uuid:laplace-test-epub-001</dc:identifier>
            <dc:title>LaPlace Native Architecture</dc:title>
            <dc:creator>Ada Lovelace</dc:creator>
            <dc:description>A comprehensive guide to native macOS book rendering.</dc:description>
            <dc:language>en</dc:language>
            <meta name="cover" content="cover-img"/>
          </metadata>
          <manifest>
            <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
            <item id="cover-img" href="images/cover.png" media-type="image/png" properties="cover-image"/>
            <item id="ch1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
            <item id="ch2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
          </manifest>
          <spine>
            <itemref idref="ch1"/>
            <itemref idref="ch2"/>
          </spine>
        </package>
        """

        let navXHTML = """
        <?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
          <body>
            <nav epub:type="toc">
              <ol>
                <li>
                  <a href="text/ch1.xhtml">Chapter 1: Foundations</a>
                  <ol>
                    <li><a href="text/ch2.xhtml">Chapter 2: Typography &amp; Security</a></li>
                  </ol>
                </li>
              </ol>
            </nav>
          </body>
        </html>
        """

        // Chapter 1 deliberately embeds malicious <script> and javascript: URI to verify zero script execution/stripping
        let ch1XHTML = """
        <?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml">
          <head>
            <title>Chapter 1: Foundations</title>
            <script type="text/javascript">window.__XSS_PWNED__ = true; alert("XSS_PAYLOAD_HEAD");</script>
          </head>
          <body>
            <h1>Chapter 1: Foundations</h1>
            <script>document.write("INJECTED_SCRIPT_TEXT");</script>
            <p>Native rendering delivers instant <strong>TextKit</strong> speed with zero WebView overhead.</p>
            <p>Check out this <a href="javascript:alert('bad')">sanitized link</a> and our cover:</p>
            <img src="../images/cover.png" alt="Cover diagram"/>
          </body>
        </html>
        """

        let ch2XHTML = """
        <?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml">
          <head><title>Chapter 2</title></head>
          <body>
            <h1>Chapter 2: Typography &amp; Security</h1>
            <blockquote>Good typography is invisible until it breaks.</blockquote>
            <pre><code class="language-swift">let reader = "LaPlace"
        print(reader)</code></pre>
            <p>Searchable sentinel token: QUASAR_NATIVE_9921 appears here.</p>
          </body>
        </html>
        """

        var writer = ZIPWriter()
        // Per EPUB OCF spec: mimetype MUST be first and STORED uncompressed with 0 extra fields
        try writer.addEntry(path: "mimetype", data: Data("application/epub+zip".utf8), compression: .stored)
        try writer.addEntry(path: "META-INF/container.xml", data: Data(containerXML.utf8), compression: .deflated)
        try writer.addEntry(path: "OEBPS/content.opf", data: Data(contentOPF.utf8), compression: .deflated)
        try writer.addEntry(path: "OEBPS/nav.xhtml", data: Data(navXHTML.utf8), compression: .deflated)
        try writer.addEntry(path: "OEBPS/images/cover.png", data: coverPNG, compression: .stored)
        try writer.addEntry(path: "OEBPS/text/ch1.xhtml", data: Data(ch1XHTML.utf8), compression: .deflated)
        try writer.addEntry(path: "OEBPS/text/ch2.xhtml", data: Data(ch2XHTML.utf8), compression: .deflated)
        try writer.write(to: url)
    }

    private func createSyntheticPDF(at url: URL) throws {
        var pageRect = CGRect(x: 0, y: 0, width: 612, height: 792)
        let info: [CFString: Any] = [
            kCGPDFContextTitle: "Native PDF Handbook",
            kCGPDFContextAuthor: "Grace Hopper"
        ]
        guard let consumer = CGDataConsumer(url: url as CFURL),
              let ctx = CGContext(consumer: consumer, mediaBox: &pageRect, info as CFDictionary) else {
            XCTFail("Failed to create PDF CGContext")
            return
        }

        let pages = [
            "Page One: Native PDFKit rendering with high precision.",
            "Page Two: Searching PDF_SENTINEL_404 across pages works reliably."
        ]

        let font = CTFontCreateWithName("Helvetica" as CFString, 18, nil)
        for text in pages {
            ctx.beginPDFPage(nil)
            ctx.setFillColor(NSColor.white.cgColor)
            ctx.fill(pageRect)

            let attr = NSAttributedString(string: text, attributes: [
                NSAttributedString.Key(kCTFontAttributeName as String): font,
                NSAttributedString.Key(kCTForegroundColorAttributeName as String): NSColor.black.cgColor
            ])
            let line = CTLineCreateWithAttributedString(attr)
            ctx.textPosition = CGPoint(x: 50, y: 700)
            CTLineDraw(line, ctx)
            ctx.endPDFPage()
        }
        ctx.closePDF()
    }

    // MARK: - 1. EPUB Parsing, Metadata, TOC, Cover, Search & Script Immunity

    func testSyntheticEPUBParsingSearchAndXSSScriptImmunity() async throws {
        let epubURL = tempDir.appendingPathComponent("sample.epub")
        try createSyntheticEPUB(at: epubURL)

        // Verify ZIPArchive round-trip & EPUB OCF mimetype entry first + stored
        let zip = try ZIPArchive(url: epubURL)
        XCTAssertEqual(zip.entries.first?.path, "mimetype")
        XCTAssertEqual(zip.entries.first?.compressionMethod, ZIPCompressionMethod.stored.rawValue)

        // Extract fast metadata
        let meta = try await router.extractMetadata(at: epubURL)
        XCTAssertEqual(meta.title, "LaPlace Native Architecture")
        XCTAssertEqual(meta.author, "Ada Lovelace")
        XCTAssertEqual(meta.language, "en")
        XCTAssertEqual(meta.format, .epub)
        XCTAssertNotNil(meta.coverImageData)
        XCTAssertGreaterThan(meta.coverImageData?.count ?? 0, 20)

        // Open full EPUB
        let book = try await router.openBook(at: epubURL)
        XCTAssertEqual(book.chapters.count, 2)
        XCTAssertEqual(book.toc.count, 1)
        XCTAssertEqual(book.toc[0].title, "Chapter 1: Foundations")
        XCTAssertEqual(book.toc[0].children.first?.title, "Chapter 2: Typography & Security")
        XCTAssertEqual(book.toc[0].children.first?.chapterIndex, 1)

        // CRITICAL SECURITY CHECK: <script> tags & javascript: links MUST NEVER be executed or leaked!
        let ch1 = book.chapters[0]
        XCTAssertFalse(ch1.plainText.contains("XSS_PAYLOAD_HEAD"), "Head <script> content must be stripped")
        XCTAssertFalse(ch1.plainText.contains("INJECTED_SCRIPT_TEXT"), "Body <script> content must be stripped")
        XCTAssertFalse(ch1.plainText.contains("__XSS_PWNED__"), "Script code must not appear in text")
        XCTAssertTrue(ch1.plainText.contains("Native rendering delivers instant TextKit speed"))

        // Verify javascript: linkHref was stripped from all TextRuns
        for block in ch1.blocks {
            if case .paragraph(let runs) = block {
                for run in runs {
                    if let href = run.linkHref {
                        XCTAssertFalse(href.lowercased().hasPrefix("javascript:"), "javascript: href must be stripped")
                    }
                }
            }
        }

        // Verify inline image extracted in chapter 1
        let hasImageBlock = ch1.blocks.contains { block in
            if case .image(let data, _, _) = block { return !data.isEmpty }
            return false
        }
        XCTAssertTrue(hasImageBlock, "EPUB chapter image should be extracted into ContentBlock.image")

        // Verify full-text search
        let hits = router.searchBook(book, query: "QUASAR_NATIVE_9921")
        XCTAssertEqual(hits.count, 1)
        let firstHit = try XCTUnwrap(hits.first)
        XCTAssertEqual(firstHit.chapterIndex, 1)
        XCTAssertTrue(firstHit.snippet.contains("QUASAR_NATIVE_9921"))

        // Verify chapter text retrieval + maxChars cap + href lookup
        let truncated = router.getChapterText(book, chapterIndex: 0, maxChars: 20)
        XCTAssertEqual(truncated.count, 20)
        let byHref = router.getChapterTextByHref(book, href: "OEBPS/text/ch2.xhtml")
        XCTAssertNotNil(byHref)
        XCTAssertTrue(byHref?.contains("QUASAR_NATIVE_9921") == true)
    }

    // MARK: - 2. TXT Multi-Encoding (UTF-8, GB18030/GBK, French/German UTF-8), Chinese Chapters & EPUB Export

    func testTXTEncodingsChineseChaptersAndEPUBExport() async throws {
        // 2a. UTF-8 Chinese novel with 《Title》, 作者：, and chapters
        let cnContent = """
        《星海漫游》
        作者：刘慈欣测试
        简介：一部关于原生阅读器的科幻短篇。

        第一章 启航
        清晨的阳光洒在港口，飞船缓缓升空。

        第二章 深空
        在遥远的星云深处，信号再次响起。
        """
        let cnURL = tempDir.appendingPathComponent("cn_utf8.txt")
        try Data(cnContent.utf8).write(to: cnURL)

        let cnBook = try await router.openBook(at: cnURL)
        XCTAssertEqual(cnBook.metadata.title, "星海漫游")
        XCTAssertEqual(cnBook.metadata.author, "刘慈欣测试")
        XCTAssertGreaterThanOrEqual(cnBook.chapters.count, 2)
        XCTAssertTrue(cnBook.chapters.contains { $0.title.contains("第一章") })
        XCTAssertTrue(cnBook.chapters.contains { $0.title.contains("第二章") })

        // 2b. GB18030 / GBK encoded Chinese TXT
        let gbEncoding = String.Encoding(
            rawValue: CFStringConvertEncodingToNSStringEncoding(
                CFStringEncoding(CFStringEncodings.GB_18030_2000.rawValue)
            )
        )
        let gbSource = "《古典诗集》\n作者：杜甫\n\n第一回 春望\n国破山河在，城春草木深。感时花溅泪，恨别鸟惊心。"
        let gbData = try XCTUnwrap(gbSource.data(using: gbEncoding))
        let gbDecoded = try TXTParser.decodeText(from: gbData)
        XCTAssertEqual(gbDecoded.encodingName, "GB18030")
        XCTAssertTrue(gbDecoded.text.contains("国破山河在"))

        let gbURL = tempDir.appendingPathComponent("gbk_book.txt")
        try gbData.write(to: gbURL)
        let gbBook = try await router.openBook(at: gbURL)
        XCTAssertEqual(gbBook.metadata.title, "古典诗集")
        XCTAssertTrue(gbBook.chapters.map(\.plainText).joined().contains("城春草木深"))

        // 2c. Accented French & German UTF-8 MUST stay UTF-8 (NEVER misclassified as GBK!)
        let euroText = """
        Chapter 1: L'Été à Zürich
        Café crème, naïve élève, über die Straße nach München — façade, œuvre, Grüße!
        """
        let euroData = Data(euroText.utf8)
        let euroDecoded = try TXTParser.decodeText(from: euroData)
        XCTAssertEqual(euroDecoded.encodingName, "UTF-8")
        XCTAssertEqual(euroDecoded.text, euroText)

        // 2d. Export TXT to EPUB and parse back natively
        let exportedEPUB = tempDir.appendingPathComponent("exported_from_txt.epub")
        try await router.exportTXTAsEPUB(from: cnURL, to: exportedEPUB)
        let reparsed = try await router.openBook(at: exportedEPUB)
        XCTAssertEqual(reparsed.metadata.format, .epub)
        XCTAssertEqual(reparsed.metadata.title, "星海漫游")
        XCTAssertGreaterThanOrEqual(reparsed.chapters.count, 2)
    }

    // MARK: - 3. FB2 & FB2.ZIP Parsing

    func testFB2AndFB2ZipParsing() async throws {
        let coverBase64 = makeTestPNG(red: 0.8, green: 0.2, blue: 0.3).base64EncodedString()
        let fb2XML = """
        <?xml version="1.0" encoding="UTF-8"?>
        <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink">
          <description>
            <title-info>
              <author><first-name>Leo</first-name><last-name>Tolstoy</last-name></author>
              <book-title>FB2 Native Sample</book-title>
              <annotation><p>Sample FictionBook description.</p></annotation>
              <lang>en</lang>
              <coverpage><image l:href="#cover.png"/></coverpage>
            </title-info>
          </description>
          <body>
            <section>
              <title><p>Part I</p></title>
              <epigraph><p>All happy families are alike.</p></epigraph>
              <p>Opening paragraph of the FB2 novel.</p>
              <section>
                <title><p>Scene 1</p></title>
                <p>Nested section text inside Scene 1.</p>
              </section>
            </section>
          </body>
          <binary id="cover.png" content-type="image/png">\(coverBase64)</binary>
        </FictionBook>
        """

        let fb2URL = tempDir.appendingPathComponent("sample.fb2")
        try Data(fb2XML.utf8).write(to: fb2URL)

        let fb2Book = try await router.openBook(at: fb2URL)
        XCTAssertEqual(fb2Book.metadata.format, .fb2)
        XCTAssertEqual(fb2Book.metadata.title, "FB2 Native Sample")
        XCTAssertEqual(fb2Book.metadata.author, "Leo Tolstoy")
        XCTAssertNotNil(fb2Book.metadata.coverImageData)
        XCTAssertFalse(fb2Book.chapters.isEmpty)
        XCTAssertTrue(fb2Book.chapters.map(\.plainText).joined(separator: "\n").contains("Nested section text"))

        // Also verify .fb2.zip archive
        let fb2ZipURL = tempDir.appendingPathComponent("sample.fb2.zip")
        try ZIPArchive.createArchive(
            entries: [ZIPArchive.WritableEntry(path: "book.fb2", data: Data(fb2XML.utf8), compression: .deflated)],
            to: fb2ZipURL
        )
        let zippedBook = try await router.openBook(at: fb2ZipURL)
        XCTAssertEqual(zippedBook.metadata.title, "FB2 Native Sample")
    }

    // MARK: - 4. CBZ Comic Archive Parsing & Natural Page Sorting

    func testCBZNaturalSortingAndImageExtraction() async throws {
        let img1 = makeTestPNG(red: 1, green: 0, blue: 0)
        let img2 = makeTestPNG(red: 0, green: 1, blue: 0)
        let img10 = makeTestPNG(red: 0, green: 0, blue: 1)

        let cbzURL = tempDir.appendingPathComponent("My Manga Vol 1.cbz")
        try ZIPArchive.createArchive(
            entries: [
                ZIPArchive.WritableEntry(path: "pages/page10.png", data: img10, compression: .stored),
                ZIPArchive.WritableEntry(path: "pages/page2.png", data: img2, compression: .stored),
                ZIPArchive.WritableEntry(path: "pages/page1.png", data: img1, compression: .stored),
                ZIPArchive.WritableEntry(path: "__MACOSX/._page1.png", data: Data([0x00]), compression: .stored)
            ],
            to: cbzURL
        )

        let cbzBook = try await router.openBook(at: cbzURL)
        XCTAssertEqual(cbzBook.metadata.format, .cbz)
        XCTAssertEqual(cbzBook.comicImageEntries, ["pages/page1.png", "pages/page2.png", "pages/page10.png"])
        XCTAssertEqual(cbzBook.metadata.coverImageData, img1)

        let extractedPage2 = try router.extractComicImage(at: cbzURL, entryPath: "pages/page2.png")
        XCTAssertEqual(extractedPage2, img2)
    }

    // MARK: - 5. Native PDFKit Parsing & Search

    func testSyntheticPDFParsingMetadataCoverAndSearch() async throws {
        let pdfURL = tempDir.appendingPathComponent("handbook.pdf")
        try createSyntheticPDF(at: pdfURL)

        let pdfBook = try await router.openBook(at: pdfURL)
        XCTAssertEqual(pdfBook.metadata.format, .pdf)
        XCTAssertEqual(pdfBook.metadata.title, "Native PDF Handbook")
        XCTAssertEqual(pdfBook.metadata.author, "Grace Hopper")
        XCTAssertEqual(pdfBook.pdfURL, pdfURL)
        XCTAssertEqual(pdfBook.chapters.count, 2)
        XCTAssertEqual(pdfBook.pdfPageSizes.count, 2)
        XCTAssertNotNil(pdfBook.metadata.coverImageData)

        let pdfHits = router.searchBook(pdfBook, query: "PDF_SENTINEL_404")
        XCTAssertEqual(pdfHits.count, 1)
        XCTAssertEqual(pdfHits[0].chapterIndex, 1)
    }

    // MARK: - 6. AttributedChapterBuilder & TextKit BookPaginationEngine

    func testAttributedChapterBuilderAndTextKitPagination() {
        let longParagraph = String(repeating: "Swift native typography with TextKit renders crisply on macOS. ", count: 60)
        let chapter = BookChapter(
            id: "ch-pag",
            index: 0,
            title: "Pagination Test",
            href: "ch0.xhtml",
            plainText: "Pagination Test\n" + longParagraph,
            blocks: [
                .heading(level: 1, text: "Pagination Test"),
                .paragraph(runs: [TextRun(text: longParagraph)]),
                .codeBlock(language: "swift", code: "let x = 42\nreturn x")
            ]
        )

        let note = BookNote(
            id: 7,
            bookId: 1,
            content: "TextKit renders crisply",
            location: BookLocation(chapterIndex: 0, characterOffset: 20).encodedString(),
            chapter: "Pagination Test",
            type: .highlight,
            colorHex: "FFD54F"
        )

        let render = AttributedChapterBuilder.build(
            chapter: chapter,
            style: BookStyle(fontSize: 18, lineHeight: 1.6, columnMode: .double),
            theme: .paperLight,
            notes: [note],
            bilingualTranslations: [1: "使用 TextKit 的原生排版在 macOS 上清晰流畅。"],
            translationMode: .bilingual
        )
        XCTAssertGreaterThan(render.attributedString.length, 200)
        XCTAssertNotNil(render.noteRanges[7], "Highlight note range must be applied to NSAttributedString")
        XCTAssertTrue(render.attributedString.string.contains("原生排版"))

        // Paginate into small viewport -> multiple pages
        let singleStyle = BookStyle(fontSize: 18, marginHorizontal: 24, marginVertical: 24, columnMode: .single)
        let pagSingle = BookPaginationEngine.paginate(
            attributedString: render.attributedString,
            chapterIndex: 0,
            viewportSize: CGSize(width: 480, height: 320),
            style: singleStyle
        )
        XCTAssertEqual(pagSingle.columnsPerSpread, 1)
        XCTAssertGreaterThan(pagSingle.totalPages, 1)

        // Verify contiguous page coverage & offset mapping
        let page1Start = BookPaginationEngine.characterOffset(forPageIndex: 1, in: pagSingle)
        XCTAssertEqual(BookPaginationEngine.pageIndex(forCharacterOffset: page1Start, in: pagSingle), 1)

        // Wide viewport with double-column mode yields 2 columns per spread
        let doubleStyle = BookStyle(fontSize: 16, marginHorizontal: 32, marginVertical: 24, columnMode: .auto, columnThreshold: 800)
        let pagDouble = BookPaginationEngine.paginate(
            attributedString: render.attributedString,
            chapterIndex: 0,
            viewportSize: CGSize(width: 1100, height: 500),
            style: doubleStyle
        )
        XCTAssertEqual(pagDouble.columnsPerSpread, 2)

        // Book progress & location restoration round-trip
        let lengths = [1000, 2000, 1000]
        let progress = BookPaginationEngine.bookProgress(chapterIndex: 1, characterOffset: 1000, chapterLengths: lengths)
        XCTAssertEqual(progress, 0.5, accuracy: 0.0001)
        let restored = BookPaginationEngine.location(forBookProgress: 0.5, chapterLengths: lengths)
        XCTAssertEqual(restored.chapterIndex, 1)
        XCTAssertEqual(restored.characterOffset, 1000)
    }

    // MARK: - 7. ChineseTextConverter (S2T / T2S)

    func testChineseTextConverterS2TAndT2S() {
        let simplified = "阅读电子书和电脑软件开发"
        let traditional = ChineseTextConverter.toTraditional(simplified)
        XCTAssertNotEqual(traditional, simplified)
        XCTAssertTrue(traditional.contains("閱讀"))
        XCTAssertTrue(traditional.contains("軟體") || traditional.contains("軟件"))

        let roundTrip = ChineseTextConverter.toSimplified(traditional)
        XCTAssertTrue(roundTrip.contains("阅读"))
        XCTAssertTrue(roundTrip.contains("电子书"))

        XCTAssertEqual(ChineseTextConverter.convert(simplified, mode: .none), simplified)
        XCTAssertEqual(ChineseTextConverter.convert(simplified, mode: .s2t), traditional)
        XCTAssertEqual(ChineseTextConverter.convert(traditional, mode: .t2s), roundTrip)
    }

    // MARK: - 8. CodeSyntaxHighlighter

    func testCodeSyntaxHighlighterLanguagesAndThemes() {
        let swiftCode = """
        // Native Swift sample
        struct Book {
            let count: Int = 42
            func greet() -> String { return "Hello" }
        }
        """
        let tokens = CodeSyntaxHighlighter.tokenize(swiftCode, language: "swift")
        let kinds = Set(tokens.map(\.kind))
        XCTAssertTrue(kinds.contains(.comment))
        XCTAssertTrue(kinds.contains(.keyword))
        XCTAssertTrue(kinds.contains(.type))
        XCTAssertTrue(kinds.contains(.number))
        XCTAssertTrue(kinds.contains(.string))
        XCTAssertTrue(kinds.contains(.function))

        let pythonTokens = CodeSyntaxHighlighter.tokenize("# comment\ndef foo(x):\n    return 'ok'", language: "python")
        XCTAssertTrue(pythonTokens.contains { $0.kind == .comment })
        XCTAssertTrue(pythonTokens.contains { $0.kind == .keyword })

        let jsonTokens = CodeSyntaxHighlighter.tokenize("{\"key\": 123, \"flag\": true}", language: "json")
        XCTAssertTrue(jsonTokens.contains { $0.kind == .property })
        XCTAssertTrue(jsonTokens.contains { $0.kind == .number })
        XCTAssertTrue(jsonTokens.contains { $0.kind == .keyword })

        // Verify all 12 CodeHighlightTheme cases resolve valid palettes & highlight cleanly
        for theme in CodeHighlightTheme.allCases {
            let pal = CodeSyntaxHighlighter.palette(for: theme, isDark: true)
            XCTAssertFalse(pal.backgroundHex.isEmpty)
            let attr = CodeSyntaxHighlighter.highlight(swiftCode, language: "swift", palette: pal, fontSize: 13)
            XCTAssertEqual(attr.string, swiftCode)
        }
    }
}
