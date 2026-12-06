package com.laplacereader.engine.parser

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookMetadata
import com.laplacereader.engine.model.BookChapter
import com.laplacereader.engine.model.BookEngineError
import com.laplacereader.engine.model.BookTOCItem
import com.laplacereader.engine.model.ParsedBook
import com.laplacereader.engine.model.PdfPageSize
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Native Android `PdfRenderer`-backed PDF parser with safe pure-JVM fallback for unit tests.
 * Extracts PDF Info dictionary metadata, page count, page geometry ([PdfPageSize]), and
 * a cover PNG thumbnail of page 0.
 */
object PDFBookParser {

    private const val DEFAULT_PAGE_WIDTH = 612f
    private const val DEFAULT_PAGE_HEIGHT = 792f
    private const val COVER_MAX_DIMENSION = 640
    private const val HEADER_PROBE_BYTES = 1024
    private const val METADATA_HEAD_BYTES = 64 * 1024
    private const val METADATA_TAIL_BYTES = 256 * 1024

    private val PAGE_TYPE_REGEX = Regex("""/Type\s*/Page(?![A-Za-z0-9_])""")
    private val PAGES_COUNT_REGEX = Regex("""/Type\s*/Pages\b[\s\S]{0,256}?/Count\s+(\d+)""")
    private val GENERIC_COUNT_REGEX = Regex("""/Count\s+(\d+)""")
    private val ENCRYPT_REGEX = Regex("""/Encrypt\s+(\d+\s+\d+\s+R|<<)""")
    private val MEDIA_BOX_REGEX = Regex(
        """/MediaBox\s*\[\s*(-?\d+(?:\.\d+)?)\s+(-?\d+(?:\.\d+)?)\s+(-?\d+(?:\.\d+)?)\s+(-?\d+(?:\.\d+)?)\s*]"""
    )

    private data class PdfProbeResult(
        val pageCount: Int,
        val pageSizes: List<PdfPageSize>,
        val coverBytes: ByteArray?
    )

    private data class PdfInfoDict(
        val title: String = "",
        val author: String = "",
        val subject: String = ""
    )

    // MARK: - Fast Metadata Extraction

    fun extractMetadata(file: File): BookMetadata {
        validatePdfHeader(file)
        val probe = probePdfDocument(file, renderCover = true)
        val info = readPdfInfoDict(file)
        return buildMetadata(file, info, probe.coverBytes)
    }

    // MARK: - Full PDF Parse

    fun open(file: File): ParsedBook {
        validatePdfHeader(file)
        val probe = probePdfDocument(file, renderCover = true)
        val info = readPdfInfoDict(file)
        val metadata = buildMetadata(file, info, probe.coverBytes)

        val pageCount = probe.pageCount
        val pageSizes = probe.pageSizes

        val chapters = ArrayList<BookChapter>(pageCount)
        for (idx in 0 until pageCount) {
            chapters.add(
                BookChapter(
                    id = "pdf-page-$idx",
                    index = idx,
                    title = "第 ${idx + 1} 页",
                    href = "page:$idx",
                    plainText = "",
                    blocks = emptyList(),
                    pageIndex = idx
                )
            )
        }

        val step = if (pageCount > 50) max(1, pageCount / 25) else 1
        val toc = buildList {
            var idx = 0
            while (idx < pageCount) {
                add(
                    BookTOCItem(
                        id = "pdf-toc-$idx",
                        title = "第 ${idx + 1} 页",
                        href = "page:$idx",
                        chapterIndex = idx,
                        pageIndex = idx,
                        level = 0
                    )
                )
                idx += step
            }
        }

        return ParsedBook(
            sourceFile = file,
            metadata = metadata,
            toc = toc,
            chapters = chapters,
            pdfFile = file,
            pdfPageSizes = pageSizes
        )
    }

    // MARK: - Validation & Probing

    private fun validatePdfHeader(file: File) {
        if (!file.exists()) {
            throw BookEngineError.FileNotFound(file.absolutePath)
        }
        val length = file.length()
        if (length < 5L) {
            throw BookEngineError.CorruptBook("无法打开 PDF 文档：${file.name}")
        }
        val probeLen = minOf(length, HEADER_PROBE_BYTES.toLong()).toInt()
        val headerBytes = ByteArray(probeLen)
        try {
            RandomAccessFile(file, "r").use { raf ->
                raf.readFully(headerBytes)
            }
        } catch (t: Throwable) {
            throw BookEngineError.CorruptBook("无法读取 PDF 文件：${file.name}", t)
        }

        val headerStr = String(headerBytes, StandardCharsets.ISO_8859_1)
        if (!headerStr.contains("%PDF-")) {
            throw BookEngineError.CorruptBook("不是有效的 PDF 文件：${file.name}")
        }
    }

    private fun probePdfDocument(file: File, renderCover: Boolean): PdfProbeResult {
        // 1. Primary path: Android native PdfRenderer
        val nativeResult = tryProbeWithAndroidPdfRenderer(file, renderCover)
        if (nativeResult != null && nativeResult.pageCount > 0) {
            return nativeResult
        }

        // 2. Fallback path: pure-JVM PDF structure scanner (safe under unit tests without Robolectric)
        return fallbackScanPdf(file)
    }

    private fun tryProbeWithAndroidPdfRenderer(file: File, renderCover: Boolean): PdfProbeResult? {
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            if (pfd == null) {
                // Plain JVM Android stub jar returns null default value
                return null
            }
            renderer = PdfRenderer(pfd)
            val count = renderer.pageCount
            if (count <= 0) {
                // Could be a stubbed PdfRenderer returning default 0
                return null
            }

            val sizes = ArrayList<PdfPageSize>(count)
            var coverBytes: ByteArray? = null

            for (i in 0 until count) {
                var page: PdfRenderer.Page? = null
                try {
                    page = renderer.openPage(i)
                    val w = if (page.width > 0) page.width.toFloat() else DEFAULT_PAGE_WIDTH
                    val h = if (page.height > 0) page.height.toFloat() else DEFAULT_PAGE_HEIGHT
                    sizes.add(PdfPageSize(w, h))

                    if (i == 0 && renderCover) {
                        coverBytes = renderPageCoverBytes(page, w, h)
                    }
                } finally {
                    runCatching { page?.close() }
                }
            }

            return PdfProbeResult(pageCount = count, pageSizes = sizes, coverBytes = coverBytes)
        } catch (se: SecurityException) {
            throw BookEngineError.DrmProtected("该 PDF 文档已加密，需要密码才能打开")
        } catch (_: Throwable) {
            // Unavailable on JVM unit tests or unreadable by PdfRenderer -> fall back to scanner
            return null
        } finally {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
        }
    }

    private fun renderPageCoverBytes(page: PdfRenderer.Page, pageWidth: Float, pageHeight: Float): ByteArray? {
        var bitmap: Bitmap? = null
        return try {
            if (pageWidth <= 0f || pageHeight <= 0f) return null
            val aspect = pageWidth / pageHeight
            val targetWidth: Int
            val targetHeight: Int
            if (aspect >= 1f) {
                targetWidth = COVER_MAX_DIMENSION
                targetHeight = max(1, (COVER_MAX_DIMENSION / aspect).roundToInt())
            } else {
                targetWidth = max(1, (COVER_MAX_DIMENSION * aspect).roundToInt())
                targetHeight = COVER_MAX_DIMENSION
            }

            val created: Bitmap? = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
            if (created == null) return null
            bitmap = created
            val canvas = Canvas(created)
            canvas.drawColor(Color.WHITE)
            page.render(created, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

            val baos = ByteArrayOutputStream()
            val ok = created.compress(Bitmap.CompressFormat.PNG, 100, baos)
            val bytes = baos.toByteArray()
            if (ok && bytes.isNotEmpty()) bytes else null
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { bitmap?.recycle() }
        }
    }

    private fun fallbackScanPdf(file: File): PdfProbeResult {
        val rawBytes = try {
            file.readBytes()
        } catch (t: Throwable) {
            throw BookEngineError.CorruptBook("无法读取 PDF 文件：${file.name}", t)
        }

        val text = String(rawBytes, StandardCharsets.ISO_8859_1)
        if (ENCRYPT_REGEX.containsMatchIn(text)) {
            throw BookEngineError.DrmProtected("该 PDF 文档已加密，需要密码才能打开")
        }

        var pageCount = PAGE_TYPE_REGEX.findAll(text).count()
        if (pageCount <= 0) {
            val pagesCountMatch = PAGES_COUNT_REGEX.find(text) ?: GENERIC_COUNT_REGEX.find(text)
            pageCount = pagesCountMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        }
        if (pageCount <= 0) {
            throw BookEngineError.CorruptBook("该 PDF 文档不包含任何页面")
        }

        // Extract any explicit /MediaBox dimensions for accurate geometry in fallback mode
        val mediaBoxes = MEDIA_BOX_REGEX.findAll(text).mapNotNull { m ->
            val x0 = m.groupValues[1].toFloatOrNull() ?: return@mapNotNull null
            val y0 = m.groupValues[2].toFloatOrNull() ?: return@mapNotNull null
            val x1 = m.groupValues[3].toFloatOrNull() ?: return@mapNotNull null
            val y1 = m.groupValues[4].toFloatOrNull() ?: return@mapNotNull null
            val w = kotlin.math.abs(x1 - x0)
            val h = kotlin.math.abs(y1 - y0)
            if (w > 1f && h > 1f) PdfPageSize(w, h) else null
        }.toList()

        val defaultSize = mediaBoxes.firstOrNull() ?: PdfPageSize(DEFAULT_PAGE_WIDTH, DEFAULT_PAGE_HEIGHT)
        val pageSizes = List(pageCount) { idx ->
            mediaBoxes.getOrNull(idx) ?: defaultSize
        }

        return PdfProbeResult(
            pageCount = pageCount,
            pageSizes = pageSizes,
            coverBytes = null
        )
    }

    // MARK: - PDF Info Dictionary Metadata Extraction

    private fun buildMetadata(file: File, info: PdfInfoDict, coverBytes: ByteArray?): BookMetadata {
        val fallbackTitle = file.nameWithoutExtension
        return BookMetadata(
            title = info.title.ifBlank { fallbackTitle },
            author = info.author,
            description = info.subject,
            language = null,
            format = BookFormat.PDF,
            coverImageBytes = coverBytes
        )
    }

    private fun readPdfInfoDict(file: File): PdfInfoDict {
        val sampleText = readHeadAndTailLatin1(file) ?: return PdfInfoDict()
        val title = extractPdfDictString(sampleText, "Title")
        val author = extractPdfDictString(sampleText, "Author")
        val subject = extractPdfDictString(sampleText, "Subject")
        return PdfInfoDict(title = title, author = author, subject = subject)
    }

    private fun readHeadAndTailLatin1(file: File): String? {
        return runCatching {
            val fileLen = file.length()
            if (fileLen <= 0L) return null
            RandomAccessFile(file, "r").use { raf ->
                if (fileLen <= (METADATA_HEAD_BYTES + METADATA_TAIL_BYTES).toLong()) {
                    val all = ByteArray(fileLen.toInt())
                    raf.readFully(all)
                    String(all, StandardCharsets.ISO_8859_1)
                } else {
                    val head = ByteArray(METADATA_HEAD_BYTES)
                    raf.readFully(head)
                    raf.seek(fileLen - METADATA_TAIL_BYTES)
                    val tail = ByteArray(METADATA_TAIL_BYTES)
                    raf.readFully(tail)
                    String(head, StandardCharsets.ISO_8859_1) + "\n" + String(tail, StandardCharsets.ISO_8859_1)
                }
            }
        }.getOrNull()
    }

    private fun extractPdfDictString(source: String, key: String): String {
        val keyRegex = Regex("""/$key\s*(?=\(|<)""")
        val matches = keyRegex.findAll(source).toList()
        // Prefer the last occurrence (incremental PDF updates place newer Info dict near the tail)
        for (match in matches.asReversed()) {
            val pos = match.range.last + 1
            if (pos >= source.length) continue
            val decoded = when (source[pos]) {
                '(' -> parsePdfLiteralString(source, pos)
                '<' -> if (pos + 1 < source.length && source[pos + 1] != '<') {
                    parsePdfHexString(source, pos)
                } else {
                    null
                }
                else -> null
            }?.trim()
            if (!decoded.isNullOrEmpty()) return decoded
        }
        return ""
    }

    private fun parsePdfLiteralString(source: String, openParenPos: Int): String? {
        val bytes = ByteArrayOutputStream()
        var depth = 0
        var i = openParenPos
        val n = source.length
        while (i < n) {
            val ch = source[i]
            if (ch == '\\' && i + 1 < n) {
                val next = source[i + 1]
                when (next) {
                    'n' -> { bytes.write('\n'.code); i += 2 }
                    'r' -> { bytes.write('\r'.code); i += 2 }
                    't' -> { bytes.write('\t'.code); i += 2 }
                    'b' -> { bytes.write('\b'.code); i += 2 }
                    'f' -> { bytes.write(0x0C); i += 2 }
                    '(', ')', '\\' -> { bytes.write(next.code and 0xFF); i += 2 }
                    '\r' -> { i += if (i + 2 < n && source[i + 2] == '\n') 3 else 2 }
                    '\n' -> { i += 2 }
                    in '0'..'7' -> {
                        var oct = next - '0'
                        var consumed = 2
                        if (i + 2 < n && source[i + 2] in '0'..'7') {
                            oct = (oct shl 3) or (source[i + 2] - '0')
                            consumed = 3
                            if (i + 3 < n && source[i + 3] in '0'..'7') {
                                oct = (oct shl 3) or (source[i + 3] - '0')
                                consumed = 4
                            }
                        }
                        bytes.write(oct and 0xFF)
                        i += consumed
                    }
                    else -> { bytes.write(next.code and 0xFF); i += 2 }
                }
                continue
            }
            if (ch == '(') {
                if (depth > 0) bytes.write('('.code)
                depth++
            } else if (ch == ')') {
                depth--
                if (depth == 0) {
                    return decodePdfStringBytes(bytes.toByteArray())
                }
                bytes.write(')'.code)
            } else {
                bytes.write(ch.code and 0xFF)
            }
            i++
        }
        return null
    }

    private fun parsePdfHexString(source: String, openAnglePos: Int): String? {
        val closePos = source.indexOf('>', openAnglePos + 1)
        if (closePos < 0) return null
        val hex = buildString {
            for (i in (openAnglePos + 1) until closePos) {
                val c = source[i]
                if (!c.isWhitespace()) append(c)
            }
        }
        if (hex.isEmpty()) return null
        val padded = if (hex.length % 2 == 1) "${hex}0" else hex
        val bytes = ByteArray(padded.length / 2)
        for (i in bytes.indices) {
            val hi = Character.digit(padded[i * 2], 16)
            val lo = Character.digit(padded[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            bytes[i] = ((hi shl 4) or lo).toByte()
        }
        return decodePdfStringBytes(bytes)
    }

    private fun decodePdfStringBytes(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        if (bytes.size >= 2 && (bytes[0].toInt() and 0xFF) == 0xFE && (bytes[1].toInt() and 0xFF) == 0xFF) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
        }
        if (bytes.size >= 2 && (bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xFF) == 0xFE) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
        }
        if (bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xEF &&
            (bytes[1].toInt() and 0xFF) == 0xBB &&
            (bytes[2].toInt() and 0xFF) == 0xBF
        ) {
            return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
        }
        return String(bytes, StandardCharsets.UTF_8)
    }
}
