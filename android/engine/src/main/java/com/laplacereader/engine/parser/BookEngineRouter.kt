package com.laplacereader.engine.parser

import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookMetadata
import com.laplacereader.core.model.ChapterSplitRule
import com.laplacereader.engine.model.BookEngineError
import com.laplacereader.engine.model.BookSearchHit
import com.laplacereader.engine.model.ParsedBook
import com.laplacereader.engine.zip.ZipArchiveHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Unified facade routing all 7 native e-book formats (EPUB, PDF, TXT, FB2/FB2.ZIP, MOBI, AZW3, CBZ)
 * plus full-text search, chapter text retrieval, comic page extraction, and TXT→EPUB export.
 */
object BookEngineRouter {

    // MARK: - Open & Parse Full Book

    suspend fun openBook(
        file: File,
        chapterSplitRule: ChapterSplitRule? = null
    ): ParsedBook = withContext(Dispatchers.IO) {
        openBookSync(file, chapterSplitRule)
    }

    fun openBookSync(
        file: File,
        chapterSplitRule: ChapterSplitRule? = null
    ): ParsedBook {
        if (!file.exists()) {
            throw BookEngineError.FileNotFound(file.absolutePath)
        }
        return when (resolveFormat(file)) {
            BookFormat.EPUB -> EPUBParser.open(file)
            BookFormat.PDF -> PDFBookParser.open(file)
            BookFormat.TXT -> TXTParser.open(file, chapterSplitRule)
            BookFormat.FB2 -> FB2Parser.open(file)
            BookFormat.MOBI, BookFormat.AZW3 -> MOBIParser.open(file)
            BookFormat.CBZ -> CBZParser.open(file)
        }
    }

    // MARK: - Fast Metadata Extraction

    suspend fun extractMetadata(file: File): BookMetadata = withContext(Dispatchers.IO) {
        extractMetadataSync(file)
    }

    fun extractMetadataSync(file: File): BookMetadata {
        if (!file.exists()) {
            throw BookEngineError.FileNotFound(file.absolutePath)
        }
        return when (resolveFormat(file)) {
            BookFormat.EPUB -> EPUBParser.extractMetadata(file)
            BookFormat.PDF -> PDFBookParser.extractMetadata(file)
            BookFormat.TXT -> TXTParser.extractMetadata(file)
            BookFormat.FB2 -> FB2Parser.extractMetadata(file)
            BookFormat.MOBI, BookFormat.AZW3 -> MOBIParser.extractMetadata(file)
            BookFormat.CBZ -> CBZParser.extractMetadata(file)
        }
    }

    // MARK: - Native Full-Text Book Search

    fun search(
        book: ParsedBook,
        query: String,
        maxResults: Int = 100
    ): List<BookSearchHit> {
        val needle = query.trim()
        if (needle.isEmpty() || maxResults <= 0) return emptyList()

        val hits = mutableListOf<BookSearchHit>()
        val contextRadius = 48

        for (chapter in book.chapters) {
            val text = chapter.plainText
            if (text.isEmpty()) continue
            val totalLength = text.length
            var searchStart = 0

            while (searchStart < totalLength && hits.size < maxResults) {
                val foundIdx = text.indexOf(needle, startIndex = searchStart, ignoreCase = true)
                if (foundIdx < 0) break

                val matchEnd = foundIdx + needle.length
                val snippetStart = max(0, foundIdx - contextRadius)
                val snippetEnd = min(totalLength, matchEnd + contextRadius)
                val rawSnippet = text.substring(snippetStart, snippetEnd)

                val prefix = if (snippetStart > 0) "…" else ""
                val suffix = if (snippetEnd < totalLength) "…" else ""
                val cleanSnippet = (prefix + rawSnippet + suffix)
                    .replace('\n', ' ')
                    .replace('\r', ' ')

                val matchStartInSnippet = prefix.length + (foundIdx - snippetStart)
                val matchEndInSnippet = min(cleanSnippet.length, matchStartInSnippet + needle.length)

                hits.add(
                    BookSearchHit(
                        chapterIndex = chapter.index,
                        chapterTitle = chapter.title,
                        chapterHref = chapter.href,
                        characterOffset = foundIdx,
                        matchLength = needle.length,
                        snippet = cleanSnippet,
                        matchStartInSnippet = matchStartInSnippet,
                        matchEndInSnippet = matchEndInSnippet,
                        pageIndex = chapter.pageIndex
                    )
                )
                searchStart = matchEnd
            }

            if (hits.size >= maxResults) break
        }
        return hits
    }

    // MARK: - Chapter Text Access (AI & TTS Support)

    fun chapterText(
        book: ParsedBook,
        chapterIndex: Int,
        maxChars: Int? = null
    ): String {
        val chapter = book.chapter(chapterIndex) ?: return ""
        return truncateIfNeeded(chapter.plainText, maxChars)
    }

    fun chapterTextByHref(
        book: ParsedBook,
        href: String,
        maxChars: Int? = null
    ): String? {
        val chapter = book.chapter(href) ?: return null
        return truncateIfNeeded(chapter.plainText, maxChars)
    }

    // MARK: - Comic Image Extraction & TXT → EPUB Export

    fun extractComicImage(archiveFile: File, entryPath: String): ByteArray =
        CBZParser.loadPageBytes(archiveFile, entryPath)

    suspend fun exportTXTAsEPUB(
        sourceTxtFile: File,
        destinationEpubFile: File,
        chapterSplitRule: ChapterSplitRule? = null
    ) = withContext(Dispatchers.IO) {
        EPUBExporter.exportTXT(sourceTxtFile, destinationEpubFile, chapterSplitRule)
    }

    // MARK: - Format Detection (Extension + Magic Bytes Fallback)

    fun resolveFormat(file: File): BookFormat {
        BookFormat.fromFileName(file.name)?.let { return it }

        // Magic byte fallback for files without standard extensions
        val header = readHeaderBytes(file, 512)
        if (header.size >= 5 &&
            header[0] == '%'.code.toByte() &&
            header[1] == 'P'.code.toByte() &&
            header[2] == 'D'.code.toByte() &&
            header[3] == 'F'.code.toByte() &&
            header[4] == '-'.code.toByte()
        ) {
            return BookFormat.PDF
        }
        if (header.size >= 68) {
            val pdbType = String(header, 60, 8, StandardCharsets.US_ASCII)
            if (pdbType == "BOOKMOBI" || pdbType == "TEXtREAd") {
                return BookFormat.MOBI
            }
        }
        if (header.size >= 4 &&
            header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            header[2] == 0x03.toByte() &&
            header[3] == 0x04.toByte()
        ) {
            runCatching {
                ZipArchiveHelper.open(file).use { archive ->
                    if (archive.contains("META-INF/container.xml") || archive.contains("mimetype")) {
                        return BookFormat.EPUB
                    }
                    if (archive.entries.any { it.path.lowercase(Locale.ROOT).endsWith(".fb2") }) {
                        return BookFormat.FB2
                    }
                    return BookFormat.CBZ
                }
            }
        }
        if (header.isNotEmpty()) {
            val textPrefix = String(header, StandardCharsets.UTF_8)
            if (textPrefix.contains("<FictionBook")) {
                return BookFormat.FB2
            }
        }

        val ext = file.extension.ifEmpty { file.name }
        throw BookEngineError.UnsupportedFormat(ext)
    }

    private fun readHeaderBytes(file: File, maxBytes: Int): ByteArray = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val len = min(raf.length(), maxBytes.toLong()).toInt()
            val buf = ByteArray(len)
            raf.readFully(buf)
            buf
        }
    }.getOrDefault(ByteArray(0))

    private fun truncateIfNeeded(text: String, maxChars: Int?): String {
        if (maxChars == null || maxChars <= 0 || text.length <= maxChars) return text
        return text.take(maxChars)
    }
}
