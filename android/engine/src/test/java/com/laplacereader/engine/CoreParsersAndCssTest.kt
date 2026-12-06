package com.laplacereader.engine

import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.ChapterSplitRule
import com.laplacereader.engine.model.BlockTextAlignment
import com.laplacereader.engine.model.BookEngineError
import com.laplacereader.engine.model.ContentBlock
import com.laplacereader.engine.parser.CSSDOMNode
import com.laplacereader.engine.parser.CSSDisplay
import com.laplacereader.engine.parser.CSSStyleEngine
import com.laplacereader.engine.parser.EPUBParser
import com.laplacereader.engine.parser.HTMLContentParser
import com.laplacereader.engine.parser.TXTParser
import com.laplacereader.engine.zip.ZipArchiveHelper
import com.laplacereader.engine.zip.ZipArchiveWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CoreParsersAndCssTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // MARK: - ZipArchiveHelper & Zip-Slip Protection

    @Test
    fun zipArchiveHelper_blocksZipSlipAndNormalizesPaths() {
        assertFalse(ZipArchiveHelper.isSafeEntryPath("../evil.txt"))
        assertFalse(ZipArchiveHelper.isSafeEntryPath("a/../../evil.txt"))
        assertFalse(ZipArchiveHelper.isSafeEntryPath("/etc/passwd"))
        assertFalse(ZipArchiveHelper.isSafeEntryPath("C:\\Windows\\System32\\cmd.exe"))
        assertFalse(ZipArchiveHelper.isSafeEntryPath("foo\u0000bar.txt"))
        assertTrue(ZipArchiveHelper.isSafeEntryPath("OEBPS/Text/chapter1.xhtml"))
        assertTrue(ZipArchiveHelper.isSafeEntryPath("OEBPS/Text/../Styles/main.css"))

        assertEquals(
            "OEBPS/Styles/main.css",
            ZipArchiveHelper.resolveRelativePath("OEBPS/Text/chapter1.xhtml", "../Styles/main.css#top")
        )

        // Create ZIP containing a malicious zip-slip entry and a safe entry
        val zipFile = File(tempFolder.root, "slip.zip")
        ZipOutputStream(zipFile.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("../../escaped.txt"))
            zos.write("bad".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("safe/hello.txt"))
            zos.write("good".toByteArray())
            zos.closeEntry()
        }

        val outDir = File(tempFolder.root, "out")
        ZipArchiveHelper.open(zipFile).use { archive ->
            assertNull(archive.readEntry("../../escaped.txt"))
            assertEquals("good", archive.readTextEntry("SAFE/HELLO.TXT"))
            archive.extractAllSafely(outDir)
        }
        assertTrue(File(outDir, "safe/hello.txt").exists())
        assertFalse(File(tempFolder.root, "escaped.txt").exists())
    }

    // MARK: - CSSStyleEngine

    @Test
    fun cssStyleEngine_cascadeSpecificityShorthandsAndDoubleBorder() {
        val css = """
            /* EasyPub style heading + body */
            @import "extra.css";
            body p { color: #333; line-height: 100%; margin: 1em 2em; }
            p.intro { color: rgb(255, 0, 128); text-indent: 0em; }
            #hero { color: crimson !important; }
            h2.chapter-title {
                text-align: right;
                border-right: double 5px #8B4513;
                background-color: #f5f5dc;
                padding: 0.5em 1em;
                font-size: 1.5em;
            }
            .hidden-note { display: none; }
        """.trimIndent()

        val engine = CSSStyleEngine()
        engine.addStylesheet(css, basePath = "Styles/main.css") { href, _ ->
            if (href == "extra.css") {
                "p { letter-spacing: 0.05em; }" to "Styles/extra.css"
            } else {
                null
            }
        }

        val bodyNode = CSSDOMNode(tag = "body")
        val bodyStyle = engine.computeStyle(bodyNode, emptyList(), null)

        val pIntro = CSSDOMNode(tag = "p", id = "hero", classes = listOf("intro"))
        val pStyle = engine.computeStyle(pIntro, listOf(bodyNode), bodyStyle, inlineStyle = "color: blue;")
        // !important in #hero beats non-important inline style
        assertEquals("#DC143C", pStyle.colorHex)
        assertEquals(0.0, pStyle.textIndentEm ?: -1.0, 0.001)
        assertEquals(1.0, pStyle.lineHeight ?: -1.0, 0.001)
        assertEquals(0.05, pStyle.letterSpacingEm ?: -1.0, 0.001)

        val h2 = CSSDOMNode(tag = "h2", classes = listOf("chapter-title"))
        val h2Style = engine.computeStyle(h2, listOf(bodyNode), bodyStyle)
        val vs = h2Style.toBlockVisualStyle(isHeading = true)
        assertEquals(BlockTextAlignment.RIGHT, vs.textAlign)
        assertEquals("#8B4513", vs.borderRightColorHex)
        assertEquals("double", vs.borderRightStyle)
        assertTrue((vs.borderRightWidth ?: 0.0) > 0.0)
        assertEquals("#F5F5DC", vs.backgroundColorHex)

        val hidden = CSSDOMNode(tag = "div", classes = listOf("hidden-note"))
        val hiddenStyle = engine.computeStyle(hidden, listOf(bodyNode), bodyStyle)
        assertEquals(CSSDisplay.HIDDEN, hiddenStyle.display)
    }

    // MARK: - HTMLContentParser & Critical EasyPub Fix

    @Test
    fun htmlContentParser_easyPubManualIndentClearsZeroIndentWhileGenuineZeroStaysZero() {
        val html = """
            <?xml version="1.0" encoding="utf-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml">
            <head>
              <title>第1章</title>
              <style>
                p { line-height: 100%; }
                .a { text-indent: 0em; }
                .noindent { text-indent: 0em; }
                .secret { display: none; }
              </style>
            </head>
            <body>
              <script>alert('xss')</script>
              <h2 style="border-right: double 5px #884422;">第一章 起点</h2>
              <p class="a">　　这是使用全角空格缩进的 EasyPub 正文段落。</p>
              <p class="noindent">这是真正无缩进的居左声明段落。</p>
              <div class="secret">隐藏内容不应出现</div>
              <p><a href="javascript:alert(1)">危险链接</a> 与 <a href="ch2.xhtml#sec1">正常链接</a></p>
              <p><ruby>漢字<rp>(</rp><rt>かんじ</rt><rp>)</rp></ruby></p>
            </body>
            </html>
        """.trimIndent()

        val parsed = HTMLContentParser.parse(html)
        assertFalse(parsed.plainText.contains("alert"))
        assertFalse(parsed.plainText.contains("隐藏内容"))

        val headingIdx = parsed.blocks.indexOfFirst { it is ContentBlock.Heading }
        assertTrue(headingIdx >= 0)
        assertEquals("double", parsed.blockStyles[headingIdx]?.borderRightStyle)

        // Paragraph 0: had leading `\u3000\u3000` -> stripped cleanly AND textIndentEm cleared to null so reader's style.indent applies!
        val easyPubIdx = parsed.blocks.indexOfFirst { it.plainText.startsWith("这是使用全角空格缩进") }
        assertTrue(easyPubIdx >= 0)
        assertFalse(parsed.blocks[easyPubIdx].plainText.startsWith("\u3000"))
        assertNull(parsed.blockStyles[easyPubIdx]?.textIndentEm)

        // Paragraph 1: genuine CSS `text-indent: 0em` WITHOUT leading `\u3000` -> textIndentEm stays 0.0!
        val noIndentIdx = parsed.blocks.indexOfFirst { it.plainText.startsWith("这是真正无缩进") }
        assertTrue(noIndentIdx >= 0)
        assertEquals(0.0, parsed.blockStyles[noIndentIdx]?.textIndentEm ?: -1.0, 0.001)

        // Dangerous javascript: href stripped while internal link kept
        val linkPara = parsed.blocks.filterIsInstance<ContentBlock.Paragraph>()
            .first { it.plainText.contains("危险链接") }
        val dangerRun = linkPara.runs.first { it.text.contains("危险链接") }
        val safeRun = linkPara.runs.first { it.text.contains("正常链接") }
        assertNull(dangerRun.linkHref)
        assertEquals("ch2.xhtml#sec1", safeRun.linkHref)

        // Ruby annotation preserved
        val rubyPara = parsed.blocks.filterIsInstance<ContentBlock.Paragraph>()
            .first { it.plainText.contains("漢字") }
        val rubyRun = rubyPara.runs.first { it.rubyBase == "漢字" }
        assertEquals("かんじ", rubyRun.rubyText)
    }

    // MARK: - Synthetic EPUB 3 Test

    @Test
    fun epubParser_parsesSyntheticEpub3WithCssNavAndImages() {
        val epubFile = File(tempFolder.root, "sample.epub")
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val writer = ZipArchiveWriter()
        writer.addStoredEntry("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
        writer.addDeflatedEntry(
            "META-INF/container.xml",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles>
                <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
              </rootfiles>
            </container>
            """.trimIndent().toByteArray()
        )
        writer.addDeflatedEntry(
            "OEBPS/content.opf",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <package version="3.0" xmlns="http://www.idpf.org/2007/opf">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>拉普拉斯之书</dc:title>
                <dc:creator>测试作者</dc:creator>
                <dc:language>zh</dc:language>
                <dc:description>一本测试用的 EPUB3 电子书。</dc:description>
              </metadata>
              <manifest>
                <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                <item id="css" href="Styles/book.css" media-type="text/css"/>
                <item id="cover" href="Images/cover.png" media-type="image/png" properties="cover-image"/>
                <item id="ch1" href="Text/ch1.xhtml" media-type="application/xhtml+xml"/>
                <item id="ch2" href="Text/ch2.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine>
                <itemref idref="ch1"/>
                <itemref idref="ch2"/>
              </spine>
            </package>
            """.trimIndent().toByteArray()
        )
        writer.addDeflatedEntry(
            "OEBPS/nav.xhtml",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
              <body>
                <nav epub:type="toc">
                  <ol>
                    <li><a href="Text/ch1.xhtml">第一章 启程</a></li>
                    <li><a href="Text/ch2.xhtml">第二章 归途</a></li>
                  </ol>
                </nav>
              </body>
            </html>
            """.trimIndent().toByteArray()
        )
        writer.addDeflatedEntry(
            "OEBPS/Styles/book.css",
            """
            p { line-height: 100%; }
            .a { text-indent: 0em; }
            h1 { border-right: double 4px #663300; }
            """.trimIndent().toByteArray()
        )
        writer.addDeflatedEntry("OEBPS/Images/cover.png", pngBytes)
        writer.addDeflatedEntry(
            "OEBPS/Text/ch1.xhtml",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml">
              <head><link rel="stylesheet" type="text/css" href="../Styles/book.css"/></head>
              <body>
                <h1 id="top">第一章 启程</h1>
                <p class="a">　　清晨的薄雾散去，船只驶离港口。</p>
                <p><a href="ch2.xhtml#end">前往第二章</a></p>
              </body>
            </html>
            """.trimIndent().toByteArray()
        )
        writer.addDeflatedEntry(
            "OEBPS/Text/ch2.xhtml",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml">
              <head><link rel="stylesheet" type="text/css" href="../Styles/book.css"/></head>
              <body>
                <h1 id="end">第二章 归途</h1>
                <p>星光落在甲板上。</p>
              </body>
            </html>
            """.trimIndent().toByteArray()
        )
        writer.writeToFile(epubFile)

        val meta = EPUBParser.extractMetadata(epubFile)
        assertEquals("拉普拉斯之书", meta.title)
        assertEquals("测试作者", meta.author)
        assertEquals(BookFormat.EPUB, meta.format)
        assertNotNull(meta.coverImageBytes)

        val book = EPUBParser.open(epubFile)
        assertEquals(2, book.chapters.size)
        assertEquals(2, book.toc.size)
        assertEquals("第一章 启程", book.chapters[0].title)
        assertEquals("double", book.chapters[0].blockStyles[0]?.borderRightStyle)

        // EasyPub Ch.1 body paragraph had `\u3000\u3000` stripped and textIndentEm cleared
        assertEquals("清晨的薄雾散去，船只驶离港口。", book.chapters[0].blocks[1].plainText)
        assertNull(book.chapters[0].blockStyles[1]?.textIndentEm)

        // Internal cross-chapter link resolution
        val dest = book.resolvedDestination("ch2.xhtml#end", relativeTo = book.chapters[0].href)
        assertNotNull(dest)
        assertEquals(1, dest!!.chapterIndex)
        assertEquals("end", dest.anchorId)
    }

    @Test(expected = BookEngineError.DrmProtected::class)
    fun epubParser_detectsDrmEncryptedContent() {
        val epubFile = File(tempFolder.root, "drm.epub")
        val writer = ZipArchiveWriter()
        writer.addStoredEntry("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
        writer.addDeflatedEntry(
            "META-INF/encryption.xml",
            """
            <encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container"
                        xmlns:enc="http://www.w3.org/2001/04/xmlenc#">
              <enc:EncryptedData>
                <enc:EncryptionMethod Algorithm="http://www.w3.org/2001/04/xmlenc#aes128-cbc"/>
                <enc:CipherData><enc:CipherReference URI="OEBPS/ch1.xhtml"/></enc:CipherData>
              </enc:EncryptedData>
            </encryption>
            """.trimIndent().toByteArray()
        )
        writer.writeToFile(epubFile)
        EPUBParser.open(epubFile)
    }

    // MARK: - Smart 4-Tier TXT Parser Tests

    @Test
    fun txtParser_filenameMetadataAndTierBVolumeColonAndDividers() {
        val txtFile = File(tempFolder.root, "鲁鲁修之帝国陨落 - 笑的像朵老菊花_1700000000000.txt")
        val content = buildString {
            appendLine("简介：")
            appendLine("穿越到鲁鲁修的世界，顺便联动一下《罪恶王冠》的设定。")
            appendLine("________")
            appendLine()
            appendLine("暖场 : 1.那个布里塔尼亚人")
            appendLine("　　第一段正文内容，描述了帝国的黄昏与风起云涌的局势，长度足够超过门槛以确保结构检测精准有效。".repeat(3))
            appendLine("========")
            appendLine("　　第二段继续推进剧情。")
            appendLine()
            appendLine("暖场 : 2.帝国的阴影")
            appendLine("　　第二章正文内容，继续展开复杂的谋略与交锋，包含多句完整描写以确保章节间距正常。".repeat(3))
            appendLine()
            appendLine("暖场 : 3.黎明前的抉择")
            appendLine("　　第三章正文内容，所有人物齐聚一堂，新的风暴即将来临。".repeat(3))
        }
        txtFile.writeText(content, StandardCharsets.UTF_8)

        val book = TXTParser.open(txtFile)
        assertEquals("鲁鲁修之帝国陨落", book.title)
        assertEquals("笑的像朵老菊花", book.author)
        assertTrue(book.bookDescription.contains("罪恶王冠"))
        // Should have preface + 3 real Tier-B chapters
        val realChapters = book.chapters.filter { it.title.startsWith("暖场 :") }
        assertEquals(3, realChapters.size)

        // Leading `\u3000\u3000` stripped and decorative divider coalesced to HorizontalRule
        val ch1 = realChapters[0]
        assertTrue(ch1.blocks.any { it is ContentBlock.HorizontalRule })
        val firstPara = ch1.blocks.filterIsInstance<ContentBlock.Paragraph>().first()
        assertFalse(firstPara.plainText.startsWith("\u3000"))
    }

    @Test
    fun txtParser_decodesGb18030AndRespectsExplicitRuleAndTierC() {
        val gbFile = File(tempFolder.root, "古籍测试.txt")
        val gbText = """
            第一章 风起青萍
            　　天地玄黄，宇宙洪荒。日月盈昃，辰宿列张。
            第二章 剑指苍穹
            　　寒来暑往，秋收冬藏。闰余成岁，律吕调阳。
        """.trimIndent()
        gbFile.writeBytes(gbText.toByteArray(Charset.forName("GB18030")))

        val parsed = TXTParser.open(gbFile)
        assertEquals(2, parsed.chapters.size)
        assertEquals("第一章 风起青萍", parsed.chapters[0].title)
        assertTrue(parsed.chapters[0].plainText.contains("天地玄黄"))

        // Explicit custom rule honored strictly
        val customRule = ChapterSplitRule(
            id = "custom_hash",
            name = "Hash",
            pattern = """^###\s+.+$"""
        )
        val customText = """
            ### Part Alpha
            Hello alpha body
            ### Part Beta
            Hello beta body
        """.trimIndent()
        val customBook = TXTParser.parse(customText, File(tempFolder.root, "custom.txt"), chapterSplitRule = customRule)
        assertEquals(2, customBook.chapters.size)
        assertEquals("### Part Alpha", customBook.chapters[0].title)
    }
}
