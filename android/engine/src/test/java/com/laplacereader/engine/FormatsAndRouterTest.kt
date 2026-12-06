package com.laplacereader.engine

import com.laplacereader.core.model.BookFormat
import com.laplacereader.engine.model.ContentBlock
import com.laplacereader.engine.parser.BookEngineRouter
import com.laplacereader.engine.parser.CBZParser
import com.laplacereader.engine.parser.EPUBExporter
import com.laplacereader.engine.parser.EPUBParser
import com.laplacereader.engine.parser.FB2Parser
import com.laplacereader.engine.parser.MOBIParser
import com.laplacereader.engine.parser.PDFBookParser
import com.laplacereader.engine.zip.ZipArchiveHelper
import com.laplacereader.engine.zip.ZipArchiveWriter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Base64

class FormatsAndRouterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // MARK: - Synthetic FB2 & FB2.ZIP

    @Test
    fun fb2Parser_parsesPlainFb2AndFb2ZipWithCoverAndNotes() {
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01, 0x02)
        val b64 = Base64.getEncoder().encodeToString(pngBytes)
        val fb2Xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink">
              <description>
                <title-info>
                  <author><first-name>Leo</first-name><last-name>Tolstoy</last-name></author>
                  <book-title>War and Peace Sample</book-title>
                  <annotation><p>Classic historical novel excerpt.</p></annotation>
                  <coverpage><image l:href="#cover.png"/></coverpage>
                  <lang>en</lang>
                </title-info>
              </description>
              <body>
                <section>
                  <title><p>Chapter I</p></title>
                  <epigraph><p>All happy families...</p><text-author>Proverb</text-author></epigraph>
                  <p>First paragraph of the story with <a l:href="#n1" type="note">[1]</a>.</p>
                  <poem><stanza><v>Verse line one</v><v>Verse line two</v></stanza></poem>
                </section>
                <section>
                  <title><p>Chapter II</p></title>
                  <p>Second chapter content here.</p>
                </section>
              </body>
              <body name="notes">
                <section id="n1"><p>Footnote explanation text.</p></section>
              </body>
              <binary id="cover.png" content-type="image/png">$b64</binary>
            </FictionBook>
        """.trimIndent()

        val fb2File = File(tempFolder.root, "sample.fb2")
        fb2File.writeText(fb2Xml, StandardCharsets.UTF_8)

        val book = FB2Parser.open(fb2File)
        assertEquals("War and Peace Sample", book.title)
        assertEquals("Leo Tolstoy", book.author)
        assertEquals(BookFormat.FB2, book.format)
        assertArrayEquals(pngBytes, book.coverImageBytes)
        assertEquals(2, book.chapters.size)
        assertEquals("Chapter I", book.chapters[0].title)
        assertTrue(book.chapters[0].plainText.contains("First paragraph"))
        assertTrue(book.chapters[0].footnotes.values.any { it.contains("Footnote explanation") })

        // Also test .fb2.zip via BookEngineRouter
        val fb2ZipFile = File(tempFolder.root, "sample.fb2.zip")
        val writer = ZipArchiveWriter()
        writer.addDeflatedEntry("inner.fb2", fb2Xml.toByteArray(StandardCharsets.UTF_8))
        writer.writeToFile(fb2ZipFile)

        assertEquals(BookFormat.FB2, BookEngineRouter.resolveFormat(fb2ZipFile))
        val zipBook = BookEngineRouter.openBookSync(fb2ZipFile)
        assertEquals("War and Peace Sample", zipBook.title)
        assertEquals(2, zipBook.chapters.size)
    }

    // MARK: - Synthetic CBZ Natural Sorting & Lazy Extraction

    @Test
    fun cbzParser_naturalAlphanumericSortAndLazyPageLoad() {
        val cbzFile = File(tempFolder.root, "comic.cbz")
        val img1 = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x01)
        val img2 = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x02)
        val img10 = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x0A)

        val writer = ZipArchiveWriter()
        writer.addDeflatedEntry("__MACOSX/._page1.jpg", byteArrayOf(0x00))
        writer.addDeflatedEntry("page10.jpg", img10)
        writer.addDeflatedEntry("page2.jpg", img2)
        writer.addDeflatedEntry("page1.jpg", img1)
        writer.writeToFile(cbzFile)

        val book = CBZParser.open(cbzFile)
        assertEquals(BookFormat.CBZ, book.format)
        assertEquals(listOf("page1.jpg", "page2.jpg", "page10.jpg"), book.comicImageEntries)
        assertArrayEquals(img1, book.coverImageBytes)
        assertArrayEquals(img10, CBZParser.loadPageBytes(cbzFile, "page10.jpg"))
    }

    // MARK: - Synthetic MOBI (PalmDOC)

    @Test
    fun mobiParser_parsesSyntheticPalmDocMobiWithExthMetadata() {
        val mobiFile = File(tempFolder.root, "sample.mobi")
        val htmlText = "<html><body><h1>Chapter 1</h1><p>Hello from pure Kotlin MOBI parser!</p></body></html>"
        val htmlBytes = htmlText.toByteArray(StandardCharsets.UTF_8)
        mobiFile.writeBytes(buildSyntheticMobi(title = "Synthetic MOBI Book", author = "Kindle Author", htmlBytes = htmlBytes))

        assertEquals(BookFormat.MOBI, BookEngineRouter.resolveFormat(mobiFile))
        val meta = MOBIParser.extractMetadata(mobiFile)
        assertEquals("Synthetic MOBI Book", meta.title)
        assertEquals("Kindle Author", meta.author)

        val book = MOBIParser.open(mobiFile)
        assertTrue(book.chapters.isNotEmpty())
        assertTrue(book.chapters.any { it.plainText.contains("Hello from pure Kotlin MOBI parser!") })
    }

    // MARK: - Synthetic Minimal PDF (JVM Safe Fallback)

    @Test
    fun pdfBookParser_handlesMinimalPdfGracefullyOnJvm() {
        val pdfFile = File(tempFolder.root, "minimal.pdf")
        val minimalPdf = """
            %PDF-1.4
            1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj
            2 0 obj << /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >> endobj
            3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >> endobj
            4 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >> endobj
            5 0 obj << /Title (Sample PDF Book) /Author (PDF Author) >> endobj
            trailer << /Root 1 0 R /Info 5 0 R >>
            %%EOF
        """.trimIndent()
        pdfFile.writeText(minimalPdf, StandardCharsets.US_ASCII)

        val meta = PDFBookParser.extractMetadata(pdfFile)
        assertEquals(BookFormat.PDF, meta.format)
        assertEquals("Sample PDF Book", meta.title)
        assertEquals("PDF Author", meta.author)

        val book = PDFBookParser.open(pdfFile)
        assertEquals(pdfFile, book.pdfFile)
        assertEquals(2, book.chapters.size)
    }

    // MARK: - TXT -> EPUB 3 Exporter + Round-Trip + BookEngineRouter Search

    @Test
    fun epubExporter_roundTripsTxtToValidEpub3AndRouterSearchWorks() {
        val txtFile = File(tempFolder.root, "星海传奇 - 银河旅人.txt")
        txtFile.writeText(
            """
            第一章 航行开始
            　　飞船缓缓驶离地球轨道，引擎发出低沉的轰鸣。
            第二章 跃迁星门
            　　穿过璀璨的星门，拉普拉斯星云展现在眼前。
            """.trimIndent(),
            StandardCharsets.UTF_8
        )
        val exportedEpub = File(tempFolder.root, "exported.epub")
        EPUBExporter.exportTXT(txtFile, exportedEpub)
        assertTrue(exportedEpub.exists())

        // Verify EPUB OCF compliance: mimetype is first entry and uncompressed
        ZipArchiveHelper.open(exportedEpub).use { zip ->
            assertEquals("mimetype", zip.entries.first().path)
            assertEquals("application/epub+zip", zip.readTextEntry("mimetype"))
            assertTrue(zip.contains("META-INF/container.xml"))
        }

        val reopened = EPUBParser.open(exportedEpub)
        assertEquals("星海传奇", reopened.title)
        assertEquals("银河旅人", reopened.author)
        assertEquals(2, reopened.chapters.size)

        val hits = BookEngineRouter.search(reopened, "拉普拉斯")
        assertEquals(1, hits.size)
        assertEquals(1, hits[0].chapterIndex)
        assertTrue(hits[0].snippet.contains("拉普拉斯"))
    }

    // Helper: Build a minimal valid uncompressed MOBI 6 binary with EXTH author record
    private fun buildSyntheticMobi(title: String, author: String, htmlBytes: ByteArray): ByteArray {
        val titleBytes = title.toByteArray(StandardCharsets.UTF_8)
        val authorBytes = author.toByteArray(StandardCharsets.UTF_8)

        // Build EXTH block
        val exthOut = ByteArrayOutputStream()
        DataOutputStream(exthOut).use { dos ->
            dos.writeBytes("EXTH")
            val recordLen = 8 + authorBytes.size
            val exthTotalLen = 12 + recordLen
            dos.writeInt(exthTotalLen)
            dos.writeInt(1) // 1 EXTH record
            dos.writeInt(100) // EXTH 100 = Author
            dos.writeInt(recordLen)
            dos.write(authorBytes)
        }
        val exthBytes = exthOut.toByteArray()

        // Build Record 0 (PalmDOC 16B + MOBI header 232B + EXTH + Full Title)
        val mobiHeaderLen = 232
        val fullNameOffset = 16 + mobiHeaderLen + exthBytes.size
        val rec0Out = ByteArrayOutputStream()
        DataOutputStream(rec0Out).use { dos ->
            // PalmDOC header (16 bytes)
            dos.writeShort(1) // compression = 1 (uncompressed)
            dos.writeShort(0) // unused
            dos.writeInt(htmlBytes.size) // text length
            dos.writeShort(1) // record count = 1 text record
            dos.writeShort(4096) // record size
            dos.writeShort(0) // encryptionType = 0 (no DRM)
            dos.writeShort(0) // unknown

            // MOBI header (232 bytes, offset 16..247)
            val mobiHeader = ByteArray(mobiHeaderLen)
            fun putInt(off: Int, v: Int) {
                mobiHeader[off] = ((v ushr 24) and 0xFF).toByte()
                mobiHeader[off + 1] = ((v ushr 16) and 0xFF).toByte()
                mobiHeader[off + 2] = ((v ushr 8) and 0xFF).toByte()
                mobiHeader[off + 3] = (v and 0xFF).toByte()
            }
            "MOBI".toByteArray(StandardCharsets.US_ASCII).copyInto(mobiHeader, 0)
            putInt(4, mobiHeaderLen)
            putInt(8, 2) // MOBI type = 2 (Mobipocket book)
            putInt(12, 65001) // UTF-8
            putInt(16, 1) // unique ID
            putInt(20, 6) // file version 6
            putInt(68, fullNameOffset) // full name offset in record 0
            putInt(72, titleBytes.size) // full name length
            putInt(76, 9) // language EN
            putInt(92, 0xFFFFFFFF.toInt()) // first image record (none)
            putInt(112, 0x40) // EXTH flags: bit 6 set = EXTH present
            dos.write(mobiHeader)

            dos.write(exthBytes)
            dos.write(titleBytes)
            dos.writeShort(0) // null padding
        }
        val rec0 = rec0Out.toByteArray()

        // PDB Header (78 bytes) + 2 record entries (16 bytes) + 2 gap bytes = 96 bytes
        val rec0Offset = 78 + 2 * 8 + 2
        val rec1Offset = rec0Offset + rec0.size

        val pdbOut = ByteArrayOutputStream()
        DataOutputStream(pdbOut).use { dos ->
            val nameField = ByteArray(32)
            titleBytes.copyInto(nameField, 0, 0, minOf(31, titleBytes.size))
            dos.write(nameField)
            dos.writeShort(0) // attributes
            dos.writeShort(0) // version
            dos.writeInt(0) // creation date
            dos.writeInt(0) // modification date
            dos.writeInt(0) // backup date
            dos.writeInt(0) // mod number
            dos.writeInt(0) // appInfoId
            dos.writeInt(0) // sortInfoId
            dos.writeBytes("BOOK") // type
            dos.writeBytes("MOBI") // creator
            dos.writeInt(0) // uniqueIDSeed
            dos.writeInt(0) // nextRecordListID
            dos.writeShort(2) // numRecords = 2 (rec0 + rec1)

            // Record 0 entry
            dos.writeInt(rec0Offset)
            dos.writeInt(0)
            // Record 1 entry
            dos.writeInt(rec1Offset)
            dos.writeInt(1)
            // 2-byte gap
            dos.writeShort(0)

            dos.write(rec0)
            dos.write(htmlBytes)
        }
        return pdbOut.toByteArray()
    }
}
