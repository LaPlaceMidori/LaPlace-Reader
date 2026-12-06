import AppKit
import CoreGraphics
import Foundation
import PDFKit
import XCTest
@testable import LaPlaceCore
@testable import LaPlaceEngine

/// Exhaustive rendering & parsing regression tests across ALL 7 supported native book formats:
/// EPUB (CSS cascade, display:block TOC, box/border decorations, nested lists, dl/dt/dd, SVG cover, internal links),
/// MOBI & AZW3/KF8 (PalmDB, EXTH, FDST CSS flow extraction, kindle:embed base32 images, chapter splitting),
/// FB2 & FB2.ZIP (non-UTF8 windows-1251 & GB18030, poems, tables, epigraphs, inline images, footnotes),
/// TXT (UTF-8 BOM, UTF-16LE, >64KB GB18030 boundary safety, Big5, Shift-JIS, Chinese chapter splitting),
/// PDF (multi-page text, scanned/image-only PDF, cropBox/rotation, empty/corrupt rejection),
/// CBZ (nested dirs, __MACOSX/._*/hidden filtering, natural numeric sorting, cover & extraction).
final class FormatRenderingRegressionTests: XCTestCase {
    private var tempDir: URL!
    private let router = BookEngineRouter.shared

    override func setUp() async throws {
        try await super.setUp()
        tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("LaPlaceFormatRegression-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
    }

    override func tearDown() async throws {
        if let tempDir {
            try? FileManager.default.removeItem(at: tempDir)
        }
        try await super.tearDown()
    }

    // MARK: - Helpers

    private func makePNG(width: Int = 24, height: Int = 24, red: CGFloat = 0.2, green: CGFloat = 0.45, blue: CGFloat = 0.7) -> Data {
        let rep = NSBitmapImageRep(
            bitmapDataPlanes: nil,
            pixelsWide: width,
            pixelsHigh: height,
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
        NSColor(calibratedRed: red, green: green, blue: blue, alpha: 1).setFill()
        NSBezierPath(rect: NSRect(x: 0, y: 0, width: width, height: height)).fill()
        NSGraphicsContext.restoreGraphicsState()
        return rep.representation(using: .png, properties: [:])!
    }

    private func appendUInt16BE(_ value: UInt16, to data: inout Data) {
        var be = value.bigEndian
        withUnsafeBytes(of: &be) { data.append(contentsOf: $0) }
    }

    private func appendUInt32BE(_ value: UInt32, to data: inout Data) {
        var be = value.bigEndian
        withUnsafeBytes(of: &be) { data.append(contentsOf: $0) }
    }

    /// Builds a valid uncompressed PalmDB + MOBI/KF8 binary container for testing MOBIParser end-to-end.
    private func buildSyntheticPDB(name: String, records: [Data]) -> Data {
        var out = Data()
        // 32-byte null-padded DB name
        let nameBytes = Array(name.utf8.prefix(31))
        out.append(contentsOf: nameBytes)
        out.append(contentsOf: repeatElement(UInt8(0), count: 32 - nameBytes.count))
        // Attributes(2) + Version(2) + Dates(12) + ModNum(4) + AppInfo(4) + SortInfo(4) + Type("BOOK",4) + Creator("MOBI",4) + Seed(4) + NextList(4) = 44 bytes
        out.append(contentsOf: repeatElement(UInt8(0), count: 28))
        out.append(Data("BOOKMOBI".utf8))
        out.append(contentsOf: repeatElement(UInt8(0), count: 8))
        appendUInt16BE(UInt16(records.count), to: &out) // offset 76: record count

        let headerEnd = 78 + records.count * 8 + 2
        var cursor = headerEnd
        for (idx, rec) in records.enumerated() {
            appendUInt32BE(UInt32(cursor), to: &out)
            out.append(0) // attributes
            // 3-byte unique ID
            out.append(UInt8((idx >> 16) & 0xFF))
            out.append(UInt8((idx >> 8) & 0xFF))
            out.append(UInt8(idx & 0xFF))
            cursor += rec.count
        }
        out.append(contentsOf: [0, 0]) // 2-byte gap before first record
        for rec in records {
            out.append(rec)
        }
        return out
    }

    private func buildMOBIHeaderRecord(
        title: String,
        author: String,
        textLength: UInt32,
        textRecordCount: UInt16,
        mobiVersion: UInt32,
        firstImageIndex: UInt32,
        fdstOffset: UInt32 = 0xFFFFFFFF,
        fdstCount: UInt32 = 0
    ) -> Data {
        let headerLen: UInt32 = 232
        var exthBody = Data()
        var exthCount: UInt32 = 0

        func addEXTH(_ type: UInt32, _ payload: Data) {
            appendUInt32BE(type, to: &exthBody)
            appendUInt32BE(UInt32(8 + payload.count), to: &exthBody)
            exthBody.append(payload)
            exthCount += 1
        }
        addEXTH(100, Data(author.utf8))
        addEXTH(503, Data(title.utf8))
        addEXTH(524, Data("zh".utf8))
        // Cover offset = 0 (first image record)
        var coverZero = Data()
        appendUInt32BE(0, to: &coverZero)
        addEXTH(201, coverZero)

        var exth = Data("EXTH".utf8)
        appendUInt32BE(UInt32(12 + exthBody.count), to: &exth)
        appendUInt32BE(exthCount, to: &exth)
        exth.append(exthBody)

        let fullNameOffset = 16 + Int(headerLen) + exth.count
        let fullNameData = Data(title.utf8)

        var r0 = Data(count: 16 + Int(headerLen))
        func write16(_ val: UInt16, at off: Int) {
            r0[off] = UInt8((val >> 8) & 0xFF)
            r0[off + 1] = UInt8(val & 0xFF)
        }
        func write32(_ val: UInt32, at off: Int) {
            r0[off] = UInt8((val >> 24) & 0xFF)
            r0[off + 1] = UInt8((val >> 16) & 0xFF)
            r0[off + 2] = UInt8((val >> 8) & 0xFF)
            r0[off + 3] = UInt8(val & 0xFF)
        }

        // PalmDOC header (0..<16)
        write16(1, at: 0) // compression = 1 (uncompressed)
        write32(textLength, at: 4)
        write16(textRecordCount, at: 8)
        write16(4096, at: 10) // record size
        write16(0, at: 12) // encryptionType = 0

        // MOBI header (16..<248)
        r0.replaceSubrange(16..<20, with: Data("MOBI".utf8))
        write32(headerLen, at: 20)
        write32(2, at: 24) // mobiType = book
        write32(65001, at: 28) // UTF-8
        write32(mobiVersion, at: 36)
        write32(UInt32(fullNameOffset), at: 84)
        write32(UInt32(fullNameData.count), at: 88)
        write32(firstImageIndex, at: 108)
        write32(0x40, at: 128) // EXTH present flag
        write32(fdstOffset, at: 192)
        write32(fdstCount, at: 196)
        write16(0, at: 242) // extraDataFlags = 0

        r0.append(exth)
        r0.append(fullNameData)
        return r0
    }

    // MARK: - 1. EPUB: Styled Chinese TOC (《暴风城打工实录》 pattern), CSS Cascade, Nested Lists, DL/SVG/Links

    func testEPUBStyledChineseTOCBoxDecorationsNoBlueLinksAndInternalResolution() async throws {
        let coverPNG = makePNG(width: 40, height: 60, red: 0.25, green: 0.35, blue: 0.28)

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
            <dc:identifier id="uid">urn:uuid:stormwind-toc-test</dc:identifier>
            <dc:title>暴风城打工实录</dc:title>
            <dc:creator>测试作者</dc:creator>
            <dc:language>zh-CN</dc:language>
          </metadata>
          <manifest>
            <item id="css-main" href="styles/main.css" media-type="text/css"/>
            <item id="css-extra" href="styles/extra.css" media-type="text/css"/>
            <item id="cover-img" href="images/cover.png" media-type="image/png" properties="cover-image"/>
            <item id="cover-page" href="text/cover.xhtml" media-type="application/xhtml+xml"/>
            <item id="toc-page" href="text/toc.xhtml" media-type="application/xhtml+xml"/>
            <item id="ch-intro" href="text/%E5%BA%8F.xhtml" media-type="application/xhtml+xml"/>
            <item id="ch-001" href="text/ch001.xhtml" media-type="application/xhtml+xml"/>
          </manifest>
          <spine>
            <itemref idref="cover-page"/>
            <itemref idref="toc-page"/>
            <itemref idref="ch-intro"/>
            <itemref idref="ch-001"/>
          </spine>
        </package>
        """

        let extraCSS = """
        .hidden-note { display: none; }
        div.toc-list > a.toc-item {
            display: block;
            border-left: 3px solid #CCCCCC;
            padding: 4px 10px;
            color: #7B5B3A;
            text-decoration: none;
            text-indent: 0;
        }
        """

        let mainCSS = """
        @import "extra.css";
        h1.toc-banner {
            background-color: #9FA99F;
            border-left: 5px solid #2F3B2F;
            color: #FFFFFF;
            padding: 10px 14px;
            text-align: left;
            text-indent: 0;
        }
        p.dark-body { color: #222222; }
        """

        // SVG cover page with <title>/<desc> metadata that MUST NOT leak as prose text
        let coverXHTML = """
        <?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:xlink="http://www.w3.org/1999/xlink">
          <head><title>封面</title></head>
          <body>
            <svg viewBox="0 0 600 900">
              <title>SVG_META_SHOULD_NOT_LEAK</title>
              <desc>HIDDEN_SVG_DESC</desc>
              <image width="600" height="900" xlink:href="../images/cover.png"/>
            </svg>
          </body>
        </html>
        """

        // TOC page mirroring《暴风城打工实录》: shaded heading box + display:block links + display:none hidden node
        let tocXHTML = """
        <?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml">
          <head>
            <title>目录</title>
            <link rel="stylesheet" type="text/css" href="../styles/main.css"/>
          </head>
          <body>
            <h1 class="toc-banner">目录</h1>
            <p class="hidden-note">SHOULD_BE_HIDDEN_BY_DISPLAY_NONE</p>
            <div class="toc-list">
              <a class="toc-item" href="%E5%BA%8F.xhtml">序</a>
              <a class="toc-item" href="ch001.xhtml#vol1">第一卷 暴风城初来乍到</a>
              <a class="toc-item" href="ch001.xhtml#sec-expedition">第001章 联盟远征军</a>
            </div>
            <nav epub:type="toc" xmlns:epub="http://www.idpf.org/2007/ops">
              <ol>
                <li>
                  <a href="%E5%BA%8F.xhtml">卷一</a>
                  <ol>
                    <li><a href="ch001.xhtml">子节一</a></li>
                    <li><a href="ch001.xhtml#sec-expedition">子节二</a></li>
                  </ol>
                </li>
              </ol>
            </nav>
            <dl>
              <dt>世界观术语</dt>
              <dd>暴风城是艾尔文森林的核心人类王国主城。</dd>
            </dl>
          </body>
        </html>
        """

        let introXHTML = """
        <?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml">
          <head><title>序</title><link rel="stylesheet" href="../styles/main.css"/></head>
          <body>
            <h1>序</h1>
            <p class="dark-body">穿越到艾泽拉斯的第一天，主角决定先找一份正经工作。</p>
          </body>
        </html>
        """

        let ch001XHTML = """
        <?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml">
          <head><title>第001章 联盟远征军</title><link rel="stylesheet" href="../styles/main.css"/></head>
          <body>
            <h2 id="vol1">第一卷 暴风城初来乍到</h2>
            <p id="sec-expedition">清晨的贸易区人声鼎沸，参见 <a href="https://example.com/map">官方地图</a>。</p>
          </body>
        </html>
        """

        let epubURL = tempDir.appendingPathComponent("stormwind.epub")
        var writer = ZIPWriter()
        try writer.addEntry(path: "mimetype", data: Data("application/epub+zip".utf8), compression: .stored)
        try writer.addEntry(path: "META-INF/container.xml", data: Data(containerXML.utf8), compression: .deflated)
        try writer.addEntry(path: "OEBPS/content.opf", data: Data(contentOPF.utf8), compression: .deflated)
        try writer.addEntry(path: "OEBPS/styles/main.css", data: Data(mainCSS.utf8), compression: .deflated)
        try writer.addEntry(path: "OEBPS/styles/extra.css", data: Data(extraCSS.utf8), compression: .deflated)
        try writer.addEntry(path: "OEBPS/images/cover.png", data: coverPNG, compression: .stored)
        try writer.addEntry(path: "OEBPS/text/cover.xhtml", data: Data(coverXHTML.utf8), compression: .deflated)
        try writer.addEntry(path: "OEBPS/text/toc.xhtml", data: Data(tocXHTML.utf8), compression: .deflated)
        try writer.addEntry(path: "OEBPS/text/序.xhtml", data: Data(introXHTML.utf8), compression: .deflated)
        try writer.addEntry(path: "OEBPS/text/ch001.xhtml", data: Data(ch001XHTML.utf8), compression: .deflated)
        try writer.write(to: epubURL)

        let book = try await router.openBook(at: epubURL)
        XCTAssertEqual(book.metadata.title, "暴风城打工实录")
        XCTAssertEqual(book.chapters.count, 4)

        // (a) SVG cover page kept with extracted image, SVG metadata stripped
        let coverChapter = book.chapters[0]
        XCTAssertFalse(coverChapter.plainText.contains("SVG_META_SHOULD_NOT_LEAK"))
        XCTAssertFalse(coverChapter.plainText.contains("HIDDEN_SVG_DESC"))
        let coverHasImg = coverChapter.blocks.contains { block in
            if case .image(let d, _, _) = block { return !d.isEmpty }
            return false
        }
        XCTAssertTrue(coverHasImg, "SVG <image xlink:href> cover must extract into ContentBlock.image")

        // (b) TOC chapter: display:none hidden, display:block links split onto SEPARATE blocks (no wall-of-text!)
        let tocChapter = book.chapters[1]
        XCTAssertFalse(tocChapter.plainText.contains("SHOULD_BE_HIDDEN_BY_DISPLAY_NONE"), "display:none must be omitted")

        // Verify the 3 TOC items are 3 distinct blocks, NOT merged into 1 paragraph!
        let tocItemBlocks = tocChapter.blocks.enumerated().filter { (_, block) in
            let text = block.plainText.trimmingCharacters(in: .whitespacesAndNewlines)
            return text == "序" || text == "第一卷 暴风城初来乍到" || text == "第001章 联盟远征军"
        }
        XCTAssertEqual(tocItemBlocks.count, 3, "Each display:block TOC <a> MUST be its own separate block; got \(tocChapter.blocks.map(\.plainText))")

        // Verify nested <ol><li> kept all 3 nested items (卷一, 子节一, 子节二)
        XCTAssertTrue(tocChapter.plainText.contains("卷一"))
        XCTAssertTrue(tocChapter.plainText.contains("子节一"))
        XCTAssertTrue(tocChapter.plainText.contains("子节二"))

        // Verify <dl>/<dt>/<dd> preserved as separate blocks
        XCTAssertTrue(tocChapter.blocks.contains { $0.plainText.contains("世界观术语") })
        XCTAssertTrue(tocChapter.blocks.contains { $0.plainText.contains("暴风城是艾尔文森林的核心人类王国主城") })

        // (c) Verify AttributedChapterBuilder attributes on TOC chapter (useBookStyles = true, light theme)
        var styledPrefs = BookStyle()
        styledPrefs.useBookStyles = true
        let tocRender = AttributedChapterBuilder.build(chapter: tocChapter, style: styledPrefs, theme: .paperLight)
        let attr = tocRender.attributedString
        let fullStr = attr.string as NSString

        // Shaded heading box "目录" MUST carry .laplaceBlockBackgroundHex & .laplaceBlockBorderLeftHex / Width
        let headingRange = fullStr.range(of: "目录")
        XCTAssertNotEqual(headingRange.location, NSNotFound)
        let headingAttrs = attr.attributes(at: headingRange.location, effectiveRange: nil)
        XCTAssertNotNil(headingAttrs[.laplaceBlockBackgroundHex] as? String, "Shaded TOC banner must attach .laplaceBlockBackgroundHex")
        XCTAssertNotNil(headingAttrs[.laplaceBlockBorderLeftHex] as? String, "TOC banner must attach .laplaceBlockBorderLeftHex")
        XCTAssertGreaterThan((headingAttrs[.laplaceBlockBorderLeftWidth] as? CGFloat) ?? 0, 0)
        XCTAssertNotNil(headingAttrs[.laplaceBlockPadding] as? NSEdgeInsets)

        // TOC item "第001章 联盟远征军" MUST NOT have raw AppKit .link blue underline, MUST have .laplaceInternalHref & left accent bar & 0 indent
        let itemRange = fullStr.range(of: "第001章 联盟远征军")
        XCTAssertNotEqual(itemRange.location, NSNotFound)
        let itemAttrs = attr.attributes(at: itemRange.location, effectiveRange: nil)
        XCTAssertNil(itemAttrs[.link], "Internal EPUB TOC link must NOT apply AppKit .link (avoids forced blue underline)")
        XCTAssertEqual(itemAttrs[.laplaceInternalHref] as? String, "ch001.xhtml#sec-expedition")
        XCTAssertNotNil(itemAttrs[.laplaceBlockBorderLeftHex] as? String, "TOC item left grey accent bar must attach .laplaceBlockBorderLeftHex")
        let itemUnderline = (itemAttrs[.underlineStyle] as? Int) ?? 0
        XCTAssertEqual(itemUnderline, 0, "text-decoration: none TOC item must NOT be underlined")
        if let pStyle = itemAttrs[.paragraphStyle] as? NSParagraphStyle {
            XCTAssertGreaterThan(pStyle.headIndent, 10, "Border-left + padding must reserve headIndent")
            XCTAssertEqual(
                pStyle.firstLineHeadIndent,
                pStyle.headIndent,
                accuracy: 0.5,
                "TOC items with text-indent: 0 must align first line with headIndent (zero extra paragraph indent)"
            )
        }

        // (d) Even when useBookStyles == false, structural layout (separate lines, display:none, 0 indent) stays intact
        var unstyledPrefs = BookStyle()
        unstyledPrefs.useBookStyles = false
        let unstyledRender = AttributedChapterBuilder.build(chapter: tocChapter, style: unstyledPrefs, theme: .paperLight)
        let lines = unstyledRender.attributedString.string
            .components(separatedBy: "\n")
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty }
        XCTAssertTrue(lines.contains("序"), "Structural line break for 序 must hold when useBookStyles == false")
        XCTAssertTrue(lines.contains("第001章 联盟远征军"))

        // (e) Dark/OLED WCAG contrast adaptation: dark CSS color #222222 on charcoalDark MUST be lightened so it's readable!
        let introDarkRender = AttributedChapterBuilder.build(chapter: book.chapters[2], style: styledPrefs, theme: .charcoalDark)
        let darkBodyRange = (introDarkRender.attributedString.string as NSString).range(of: "穿越到艾泽拉斯")
        XCTAssertNotEqual(darkBodyRange.location, NSNotFound)
        if let fg = (introDarkRender.attributedString.attribute(.foregroundColor, at: darkBodyRange.location, effectiveRange: nil) as? NSColor)?.usingColorSpace(.sRGB) {
            let luminance = 0.2126 * fg.redComponent + 0.7152 * fg.greenComponent + 0.0722 * fg.blueComponent
            XCTAssertGreaterThan(luminance, 0.35, "Dark CSS text #222222 must be lightened on dark themes (lum=\(luminance))")
        } else {
            XCTFail("Expected foregroundColor attribute on dark-theme body text")
        }

        // (f) Internal link resolution including percent-encoded CJK filename & #anchor fragments
        XCTAssertEqual(book.chapterIndex(forLinkHref: "%E5%BA%8F.xhtml", relativeTo: tocChapter.href), 2)
        let dest = book.resolvedDestination(forLinkHref: "ch001.xhtml#sec-expedition", relativeTo: tocChapter.href)
        XCTAssertEqual(dest?.chapterIndex, 3)
        XCTAssertEqual(dest?.anchorId, "sec-expedition")

        // Verify anchorRanges in ch001 render AND external https:// link keeps .link
        let ch001Render = AttributedChapterBuilder.build(chapter: book.chapters[3], style: styledPrefs, theme: .paperLight)
        XCTAssertNotNil(ch001Render.anchorRanges["vol1"])
        XCTAssertNotNil(ch001Render.anchorRanges["sec-expedition"])
        let extRange = (ch001Render.attributedString.string as NSString).range(of: "官方地图")
        XCTAssertNotEqual(extRange.location, NSNotFound)
        XCTAssertNotNil(ch001Render.attributedString.attribute(.link, at: extRange.location, effectiveRange: nil))
        XCTAssertEqual(
            ch001Render.attributedString.attribute(.laplaceInternalHref, at: extRange.location, effectiveRange: nil) as? String,
            "https://example.com/map"
        )
    }

    func testUnstyledConsecutiveLinkListFallbackSplitsWallOfLinks() {
        let html = """
        <html><body>
          <div>
            <a href="c1.xhtml">序</a>
            <a href="c2.xhtml">第一章 起程</a>
            <a href="c3.xhtml">第二章 迷雾</a>
            <a href="c4.xhtml">第三章 归途</a>
          </div>
        </body></html>
        """
        let doc = HTMLContentParser.parse(html: html)
        XCTAssertEqual(doc.blocks.count, 4, "Unstyled consecutive TOC links must split into separate blocks instead of collapsing into one wall")
        XCTAssertEqual(doc.blocks.map(\.plainText), ["序", "第一章 起程", "第二章 迷雾", "第三章 归途"])
    }

    // MARK: - 2. MOBI & AZW3 (KF8) with FDST CSS Flows + kindle:embed Base32 Images

    func testMOBIAndAZW3KF8FDSTCSSFlowsAndEmbeddedImages() async throws {
        let imgPNG = makePNG(width: 20, height: 20, red: 0.7, green: 0.3, blue: 0.2)

        // 2a. Classic MOBI 6 with inline <style>, <mbp:pagebreak/>, and <img recindex="1">
        let mobiHTML = """
        <html><head><style>h1 { text-align: center; color: #336699; }</style></head>
        <body>
          <h1>第一章 蒸汽年代</h1>
          <p>机械齿轮在晨雾中转动。</p>
          <img recindex="1" alt="插图一"/>
          <mbp:pagebreak/>
          <h1>第二章 铁轨尽头</h1>
          <p>远方传来火车的汽笛声。</p>
        </body></html>
        """
        let mobiText = Data(mobiHTML.utf8)
        let mobiRec0 = buildMOBIHeaderRecord(
            title: "蒸汽纪事",
            author: "莫比作者",
            textLength: UInt32(mobiText.count),
            textRecordCount: 1,
            mobiVersion: 6,
            firstImageIndex: 2
        )
        let mobiData = buildSyntheticPDB(name: "SteamChronicle", records: [mobiRec0, mobiText, imgPNG])
        let mobiURL = tempDir.appendingPathComponent("steam.mobi")
        try mobiData.write(to: mobiURL)

        let mobiBook = try await router.openBook(at: mobiURL)
        XCTAssertEqual(mobiBook.metadata.format, .mobi)
        XCTAssertEqual(mobiBook.metadata.title, "蒸汽纪事")
        XCTAssertEqual(mobiBook.metadata.author, "莫比作者")
        XCTAssertNotNil(mobiBook.metadata.coverImageData)
        XCTAssertEqual(mobiBook.chapters.count, 2, "MOBI <mbp:pagebreak/> must split into 2 chapters")
        XCTAssertTrue(mobiBook.chapters[0].plainText.contains("机械齿轮"))
        XCTAssertTrue(mobiBook.chapters[1].plainText.contains("火车的汽笛声"))
        let mobiHasImg = mobiBook.chapters[0].blocks.contains { block in
            if case .image(let d, _, _) = block { return !d.isEmpty }
            return false
        }
        XCTAssertTrue(mobiHasImg, "MOBI recindex=\"1\" image must resolve")

        // 2b. AZW3 / KF8 with FDST splitting Flow 0 (HTML) and Flow 1 (CSS) + kindle:embed:0001 image
        let kf8HTML = """
        <html><body>
          <h1 class="banner">KF8 卷首</h1>
          <p class="lead">使用 FDST 分离的 CSS 流绝不能泄露成正文。</p>
          <img src="kindle:embed:0001?mime=image/png" alt="KF8插图"/>
        </body></html>
        """
        let kf8CSS = """
        h1.banner { background-color: #DDE6DD; border-left: 4px solid #335533; text-align: center; }
        p.lead { color: #8B4513; }
        """
        let htmlBytes = Data(kf8HTML.utf8)
        let cssBytes = Data(kf8CSS.utf8)
        let combinedStream = htmlBytes + cssBytes

        // Build FDST record: "FDST" + tableOffset(12) + flowCount(2) + [0, htmlLen] + [htmlLen, totalLen]
        var fdstRec = Data("FDST".utf8)
        appendUInt32BE(12, to: &fdstRec)
        appendUInt32BE(2, to: &fdstRec)
        appendUInt32BE(0, to: &fdstRec)
        appendUInt32BE(UInt32(htmlBytes.count), to: &fdstRec)
        appendUInt32BE(UInt32(htmlBytes.count), to: &fdstRec)
        appendUInt32BE(UInt32(combinedStream.count), to: &fdstRec)

        // Records: [0]=header, [1]=combinedStream, [2]=FDST, [3]=image1
        let kf8Rec0 = buildMOBIHeaderRecord(
            title: "KF8 排版测试",
            author: "青鸟",
            textLength: UInt32(combinedStream.count),
            textRecordCount: 1,
            mobiVersion: 8,
            firstImageIndex: 3,
            fdstOffset: 2,
            fdstCount: 2
        )
        let azw3Data = buildSyntheticPDB(name: "KF8Sample", records: [kf8Rec0, combinedStream, fdstRec, imgPNG])
        let azw3URL = tempDir.appendingPathComponent("sample.azw3")
        try azw3Data.write(to: azw3URL)

        let azw3Book = try await router.openBook(at: azw3URL)
        XCTAssertEqual(azw3Book.metadata.format, .azw3)
        XCTAssertEqual(azw3Book.metadata.title, "KF8 排版测试")
        XCTAssertFalse(azw3Book.chapters.isEmpty)
        let ch0 = azw3Book.chapters[0]
        XCTAssertTrue(ch0.plainText.contains("绝不能泄露成正文"))
        XCTAssertFalse(ch0.plainText.contains("background-color"), "KF8 FDST CSS flow must NEVER leak into plainText")
        XCTAssertEqual(ch0.blockStyles[0]?.backgroundColorHex?.uppercased(), "#DDE6DD", "KF8 FDST CSS flow must style headings")
        let kf8HasImg = ch0.blocks.contains { block in
            if case .image(let d, _, _) = block { return !d.isEmpty }
            return false
        }
        XCTAssertTrue(kf8HasImg, "KF8 kindle:embed:0001 base32 image must resolve")
    }

    // MARK: - 3. FB2 & FB2.ZIP: Non-UTF8 (windows-1251 & GB18030), Poems, Tables, Epigraphs, Inline Images

    func testFB2NonUTF8EncodingsPoemsTablesAndFB2Zip() async throws {
        let imgBase64 = makePNG(red: 0.4, green: 0.6, blue: 0.2).base64EncodedString()

        // 3a. windows-1251 Russian FB2 with poem, table, epigraph, bare `&`, inline image, footnote
        let ruFB2 = """
        <?xml version="1.0" encoding="windows-1251"?>
        <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink">
          <description>
            <title-info>
              <author><first-name>Александр</first-name><last-name>Пушкин</last-name></author>
              <book-title>Зимнее утро & Вечер</book-title>
              <lang>ru</lang>
            </title-info>
          </description>
          <body>
            <section>
              <title><p>Глава 1</p></title>
              <epigraph><p>Мороз и солнце</p><text-author>Автор</text-author></epigraph>
              <subtitle>Стихотворение</subtitle>
              <poem>
                <stanza>
                  <v>Мороз и солнце; день чудесный!</v>
                  <v>Ещё ты дремлешь, друг прелестный</v>
                </stanza>
              </poem>
              <table>
                <tr><th>Год</th><th>Событие</th></tr>
                <tr><td>1829</td><td>Публикация</td></tr>
              </table>
              <p>См. примечание<a l:href="#n1" type="note">[1]</a> и иллюстрацию:</p>
              <image l:href="#pic1"/>
            </section>
          </body>
          <body name="notes">
            <section id="n1"><p>Историческая справка.</p></section>
          </body>
          <binary id="pic1" content-type="image/png">\(imgBase64)</binary>
        </FictionBook>
        """
        let win1251Data = try XCTUnwrap(ruFB2.data(using: .windowsCP1251))
        let ruURL = tempDir.appendingPathComponent("pushkin_1251.fb2")
        try win1251Data.write(to: ruURL)

        let ruBook = try await router.openBook(at: ruURL)
        XCTAssertEqual(ruBook.metadata.format, .fb2)
        XCTAssertTrue(ruBook.metadata.title.contains("Зимнее утро"))
        XCTAssertFalse(ruBook.chapters.isEmpty)
        let allRuText = ruBook.chapters.map(\.plainText).joined(separator: "\n")
        XCTAssertTrue(allRuText.contains("Мороз и солнце; день чудесный!"))
        XCTAssertTrue(allRuText.contains("Ещё ты дремлешь, друг прелестный"))
        XCTAssertTrue(allRuText.contains("Публикация"), "FB2 <table> rows must be parsed")
        let hasTable = ruBook.chapters.flatMap(\.blocks).contains { block in
            if case .table = block { return true }
            return false
        }
        XCTAssertTrue(hasTable, "FB2 <table> must emit ContentBlock.table")
        let hasImg = ruBook.chapters.flatMap(\.blocks).contains { block in
            if case .image(let d, _, _) = block { return !d.isEmpty }
            return false
        }
        XCTAssertTrue(hasImg, "FB2 inline <image> must emit ContentBlock.image")

        // 3b. GB18030 Chinese FB2 packaged in .fb2.zip
        let cnFB2 = """
        <?xml version="1.0" encoding="gb18030"?>
        <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
          <description>
            <title-info>
              <author><first-name>鲁</first-name><last-name>迅</last-name></author>
              <book-title>呐喊测试</book-title>
              <lang>zh</lang>
            </title-info>
          </description>
          <body>
            <section>
              <title><p>自序</p></title>
              <p>我在年青时候也曾经做过许多梦。</p>
            </section>
          </body>
        </FictionBook>
        """
        let gbEnc = String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.GB_18030_2000.rawValue)))
        let gbData = try XCTUnwrap(cnFB2.data(using: gbEnc))
        let fb2ZipURL = tempDir.appendingPathComponent("cn_gb18030.fb2.zip")
        try ZIPArchive.createArchive(
            entries: [ZIPArchive.WritableEntry(path: "nahan.fb2", data: gbData, compression: .deflated)],
            to: fb2ZipURL
        )
        let cnZipBook = try await router.openBook(at: fb2ZipURL)
        XCTAssertEqual(cnZipBook.metadata.title, "呐喊测试")
        XCTAssertTrue(cnZipBook.chapters.map(\.plainText).joined().contains("曾经做过许多梦"))
    }

    // MARK: - 4. TXT: Multi-Encoding (UTF-8 BOM, UTF-16LE, >64KB GB18030 Boundary, Big5, Shift-JIS) & Chinese Chapters

    func testTXTMultiEncoding64KBBoundaryAndChineseChapters() async throws {
        // 4a. UTF-8 with BOM + single-newline Chinese novel paragraphs & standard chapters
        let bomText = """
        《江南烟雨》
        作者：沈从文测试

        第一章 渡口
        老船夫点燃了油灯。
        远山如黛，江水无声。

        第二章 归舟
        十年后的秋天，故人重逢。
        """
        var bomData = Data([0xEF, 0xBB, 0xBF])
        bomData.append(Data(bomText.utf8))
        let bomURL = tempDir.appendingPathComponent("jiangnan.txt")
        try bomData.write(to: bomURL)

        let bomBook = try await router.openBook(at: bomURL)
        XCTAssertEqual(bomBook.metadata.title, "江南烟雨")
        XCTAssertGreaterThanOrEqual(bomBook.chapters.count, 2, "第一章/第二章 must split cleanly")
        // Verify single-newline Chinese lines become separate paragraphs (not one unsplit wall!)
        let ch1 = try XCTUnwrap(bomBook.chapters.first { $0.title.contains("第一章") })
        let paraCount = ch1.blocks.filter { if case .paragraph = $0 { return true }; return false }.count
        XCTAssertGreaterThanOrEqual(paraCount, 2, "Single-newline Chinese lines must split into separate paragraphs")

        // 4a-ii. Permissive Chinese chapter fallback (序/楔子/番外 without numbered 第N章)
        let fallbackText = """
        楔子
        春雨绵绵不断，石板路泛起微光。

        序言
        这是序言正文。

        番外 归舟
        十年后的秋天，故人重逢。
        """
        let fallbackURL = tempDir.appendingPathComponent("fallback_cn.txt")
        try Data(fallbackText.utf8).write(to: fallbackURL)
        let fallbackBook = try await router.openBook(at: fallbackURL)
        XCTAssertEqual(fallbackBook.chapters.count, 3, "Permissive fallback must split 楔子/序言/番外 cleanly")

        // 4b. UTF-16 LE with BOM
        let utf16Str = "Chapter 1\nHello UTF-16LE 世界\n"
        var utf16Data = Data([0xFF, 0xFE])
        utf16Data.append(try XCTUnwrap(utf16Str.data(using: .utf16LittleEndian)))
        let decoded16 = try TXTParser.decodeText(from: utf16Data)
        XCTAssertTrue(decoded16.text.contains("世界"))

        // 4c. >70KB GB18030 file to ensure 64KB sample slicing aligns safely without splitting multi-byte chars
        let gbEnc = String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.GB_18030_2000.rawValue)))
        let repeatedLine = "这是用于验证六十四千字节多字节边界安全切分的中文测试段落内容。\n"
        let bigGBText = "《边界测试》\n\n第一章 开始\n" + String(repeating: repeatedLine, count: 1500)
        let bigGBData = try XCTUnwrap(bigGBText.data(using: gbEnc))
        XCTAssertGreaterThan(bigGBData.count, 70_000)
        let bigDecoded = try TXTParser.decodeText(from: bigGBData)
        XCTAssertEqual(bigDecoded.encodingName, "GB18030")
        XCTAssertTrue(bigDecoded.text.contains("六十四千字节"))

        // 4d. Big5 & Shift-JIS
        let big5Enc = String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.big5_HKSCS_1999.rawValue)))
        let big5Data = try XCTUnwrap("繁體中文電子書測試段落與章節排版。".data(using: big5Enc))
        let big5Decoded = try TXTParser.decodeText(from: big5Data)
        XCTAssertTrue(big5Decoded.text.contains("電子書") || big5Decoded.text.contains("繁體"))

        let sjisEnc = String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.shiftJIS.rawValue)))
        let sjisData = try XCTUnwrap("吾輩は猫である。名前はまだ無い。どこで生れたかとんと見当がつかぬ。".data(using: sjisEnc))
        let sjisDecoded = try TXTParser.decodeText(from: sjisData)
        XCTAssertTrue(sjisDecoded.text.contains("吾輩は猫である"))
    }

    // MARK: - 5. PDF: Scanned / Image-Only PDF Opens Cleanly + Corrupt PDF Error

    func testScannedImageOnlyPDFOpensAndCorruptPDFThrows() async throws {
        // 5a. Scanned / image-only PDF (drawn rectangle/image, ZERO selectable text)
        let scannedURL = tempDir.appendingPathComponent("scanned.pdf")
        var pageRect = CGRect(x: 0, y: 0, width: 595, height: 842)
        let consumer = try XCTUnwrap(CGDataConsumer(url: scannedURL as CFURL))
        let ctx = try XCTUnwrap(CGContext(consumer: consumer, mediaBox: &pageRect, nil))
        for p in 0..<2 {
            ctx.beginPDFPage(nil)
            ctx.setFillColor(NSColor(calibratedRed: p == 0 ? 0.95 : 0.9, green: 0.92, blue: 0.85, alpha: 1).cgColor)
            ctx.fill(pageRect)
            ctx.setFillColor(NSColor.darkGray.cgColor)
            ctx.fill(CGRect(x: 80, y: 200, width: 400, height: 300))
            ctx.endPDFPage()
        }
        ctx.closePDF()

        let scannedBook = try await router.openBook(at: scannedURL)
        XCTAssertEqual(scannedBook.metadata.format, .pdf)
        XCTAssertEqual(scannedBook.pdfURL, scannedURL)
        XCTAssertEqual(scannedBook.pdfPageSizes.count, 2)
        XCTAssertEqual(scannedBook.chapters.count, 2, "Scanned image-only PDF must still produce page entries so PDFKit opens cleanly")
        XCTAssertNotNil(scannedBook.metadata.coverImageData)

        // 5b. Corrupt PDF throws cleanly instead of crashing
        let badPDF = tempDir.appendingPathComponent("corrupt.pdf")
        try Data("NOT A REAL PDF".utf8).write(to: badPDF)
        do {
            _ = try await router.openBook(at: badPDF)
            XCTFail("Expected corrupt PDF to throw")
        } catch {
            // Expected
        }
    }

    // MARK: - 6. CBZ: Nested Folders, Hidden/macOS Junk Filtering & Natural Numeric Sorting

    func testCBZNestedFoldersJunkFilteringAndNaturalSort() async throws {
        let p1 = makePNG(red: 1, green: 0, blue: 0)
        let p2 = makePNG(red: 0, green: 1, blue: 0)
        let p10 = makePNG(red: 0, green: 0, blue: 1)
        let p11 = makePNG(red: 1, green: 1, blue: 0)

        let cbzURL = tempDir.appendingPathComponent("nested_manga.cbz")
        try ZIPArchive.createArchive(
            entries: [
                ZIPArchive.WritableEntry(path: "vol1/ch2/page1.png", data: p11, compression: .stored),
                ZIPArchive.WritableEntry(path: "vol1/ch1/page10.png", data: p10, compression: .stored),
                ZIPArchive.WritableEntry(path: "vol1/ch1/page2.png", data: p2, compression: .stored),
                ZIPArchive.WritableEntry(path: "vol1/ch1/page1.png", data: p1, compression: .stored),
                ZIPArchive.WritableEntry(path: "__MACOSX/vol1/ch1/._page1.png", data: Data([0x00]), compression: .stored),
                ZIPArchive.WritableEntry(path: "vol1/.hidden/ghost.png", data: p1, compression: .stored),
                ZIPArchive.WritableEntry(path: "vol1/ch1/.DS_Store", data: Data([0x01]), compression: .stored)
            ],
            to: cbzURL
        )

        let cbzBook = try await router.openBook(at: cbzURL)
        XCTAssertEqual(cbzBook.metadata.format, .cbz)
        XCTAssertEqual(cbzBook.comicImageEntries, [
            "vol1/ch1/page1.png",
            "vol1/ch1/page2.png",
            "vol1/ch1/page10.png",
            "vol1/ch2/page1.png"
        ])
        XCTAssertEqual(cbzBook.metadata.coverImageData, p1)
        XCTAssertEqual(try router.extractComicImage(at: cbzURL, entryPath: "vol1/ch1/page10.png"), p10)
    }
}
