package com.laplacereader.engine.model

import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookLocation
import com.laplacereader.core.model.BookMetadata
import com.laplacereader.engine.zip.ZipArchiveHelper
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.text.BreakIterator
import java.util.Locale
import java.util.UUID

// MARK: - Engine Errors

sealed class BookEngineError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class FileNotFound(val path: String) : BookEngineError("未找到书籍文件：$path")
    class UnsupportedFormat(val formatOrExtension: String) : BookEngineError("不支持的书籍格式：$formatOrExtension")
    class InvalidArchive(val reason: String, cause: Throwable? = null) : BookEngineError("无效的压缩包：$reason", cause)
    class CorruptBook(val reason: String, cause: Throwable? = null) : BookEngineError("无法解析书籍文件：$reason", cause)
    class EncodingFailed(val reason: String) : BookEngineError("无法识别文本编码：$reason")
    class DrmProtected(val reason: String) : BookEngineError("该书籍受 DRM 保护，无法打开：$reason")
    class ExportFailed(val reason: String, cause: Throwable? = null) : BookEngineError("导出书籍失败：$reason", cause)
}

// MARK: - Block & Inline Visual Styles (Native CSS Projection)

@Serializable
enum class BlockTextAlignment(val rawValue: String) {
    @SerialName("left")
    LEFT("left"),

    @SerialName("center")
    CENTER("center"),

    @SerialName("right")
    RIGHT("right"),

    @SerialName("justify")
    JUSTIFY("justify");

    companion object {
        fun fromRawValue(raw: String): BlockTextAlignment? =
            entries.firstOrNull { it.rawValue.equals(raw.trim(), ignoreCase = true) }
    }
}

/**
 * Optional CSS-derived visual & structural style attached to a [ContentBlock] by block index.
 * Exact parity with macOS `BlockVisualStyle` plus per-side border styles (e.g. `"double"`).
 */
@Serializable
data class BlockVisualStyle(
    val textAlign: BlockTextAlignment? = null,
    val colorHex: String? = null,
    val backgroundColorHex: String? = null,
    val borderLeftColorHex: String? = null,
    val borderLeftWidth: Double? = null,
    val borderLeftStyle: String? = null,
    val borderRightColorHex: String? = null,
    val borderRightWidth: Double? = null,
    val borderRightStyle: String? = null,
    val borderTopColorHex: String? = null,
    val borderTopWidth: Double? = null,
    val borderTopStyle: String? = null,
    val borderBottomColorHex: String? = null,
    val borderBottomWidth: Double? = null,
    val borderBottomStyle: String? = null,
    val borderColorHex: String? = null,
    val borderWidth: Double? = null,
    val borderStyle: String? = null,
    val fontSizeScale: Double? = null,
    val fontWeight: Int? = null,
    val isItalic: Boolean? = null,
    val textDecorationNone: Boolean? = null,
    val textIndentEm: Double? = null,
    val marginTop: Double? = null,
    val marginBottom: Double? = null,
    val marginLeft: Double? = null,
    val marginRight: Double? = null,
    val paddingTop: Double? = null,
    val paddingBottom: Double? = null,
    val paddingLeft: Double? = null,
    val paddingRight: Double? = null,
    val lineHeight: Double? = null,
    val letterSpacingEm: Double? = null,
    val isLinkListItem: Boolean? = null,
    val suppressListMarker: Boolean? = null,
    val listNestingLevel: Int? = null,
    val pageBreakBefore: Boolean? = null,
    val elementId: String? = null
) {
    val isEmpty: Boolean
        get() = textAlign == null &&
            colorHex == null &&
            backgroundColorHex == null &&
            borderLeftWidth == null &&
            borderRightWidth == null &&
            borderTopWidth == null &&
            borderBottomWidth == null &&
            borderWidth == null &&
            borderLeftStyle == null &&
            borderRightStyle == null &&
            borderTopStyle == null &&
            borderBottomStyle == null &&
            borderStyle == null &&
            fontSizeScale == null &&
            fontWeight == null &&
            isItalic == null &&
            textDecorationNone == null &&
            textIndentEm == null &&
            marginTop == null &&
            marginBottom == null &&
            marginLeft == null &&
            marginRight == null &&
            paddingTop == null &&
            paddingBottom == null &&
            paddingLeft == null &&
            paddingRight == null &&
            lineHeight == null &&
            letterSpacingEm == null &&
            isLinkListItem == null &&
            suppressListMarker == null &&
            listNestingLevel == null &&
            pageBreakBefore == null &&
            elementId == null

    val hasBoxDecoration: Boolean
        get() = backgroundColorHex != null ||
            (borderLeftWidth ?: 0.0) > 0.0 ||
            (borderRightWidth ?: 0.0) > 0.0 ||
            (borderTopWidth ?: 0.0) > 0.0 ||
            (borderBottomWidth ?: 0.0) > 0.0 ||
            (borderWidth ?: 0.0) > 0.0
}

// MARK: - Structured Rich Document Blocks

@Serializable
data class TextRun(
    val text: String,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val isUnderline: Boolean = false,
    val isStrikethrough: Boolean = false,
    val isCode: Boolean = false,
    val linkHref: String? = null,
    val rubyBase: String? = null,
    val rubyText: String? = null,
    val footnoteRef: String? = null,
    val colorHex: String? = null,
    val textDecorationNone: Boolean? = null,
    val fontSizeScale: Double? = null,
    val fontWeight: Int? = null,
    val backgroundColorHex: String? = null,
    val elementId: String? = null
)

sealed class ContentBlock {
    data class Heading(val level: Int, val text: String) : ContentBlock()

    data class Paragraph(val runs: List<TextRun>) : ContentBlock()

    data class Blockquote(val runs: List<TextRun>) : ContentBlock()

    data class CodeBlock(val language: String? = null, val code: String) : ContentBlock()

    data class Image(
        val data: ByteArray,
        val alt: String = "",
        val caption: String? = null
    ) : ContentBlock() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Image) return false
            return data.contentEquals(other.data) && alt == other.alt && caption == other.caption
        }

        override fun hashCode(): Int {
            var result = data.contentHashCode()
            result = 31 * result + alt.hashCode()
            result = 31 * result + (caption?.hashCode() ?: 0)
            return result
        }
    }

    data class ListItem(
        val ordered: Boolean,
        val index: Int,
        val runs: List<TextRun>
    ) : ContentBlock()

    data object HorizontalRule : ContentBlock()

    data class Table(
        val headers: List<String>,
        val rows: List<List<String>>
    ) : ContentBlock()

    data class Footnote(val id: String, val text: String) : ContentBlock()

    /** Extract readable plain text for search indexing, TTS narration, and AI context. */
    val plainText: String
        get() = when (this) {
            is Heading -> text
            is Paragraph -> runs.joinToString(separator = "") { it.text }
            is Blockquote -> runs.joinToString(separator = "") { it.text }
            is ListItem -> runs.joinToString(separator = "") { it.text }
            is CodeBlock -> code
            is Image -> listOfNotNull(caption, alt).firstOrNull { it.isNotEmpty() } ?: ""
            is HorizontalRule -> ""
            is Table -> buildList {
                if (headers.isNotEmpty()) add(headers.joinToString(" | "))
                for (row in rows) {
                    add(row.joinToString(" | "))
                }
            }.joinToString("\n")
            is Footnote -> "[$id] $text"
        }

    val isTranslatable: Boolean
        get() = when (this) {
            is Heading, is Paragraph, is Blockquote, is ListItem, is Footnote ->
                plainText.trim().isNotEmpty()
            is CodeBlock, is Image, is HorizontalRule, is Table -> false
        }
}

// MARK: - Sentence Item (TTS & Highlighting)

data class BookSentence(
    val id: String,
    val chapterIndex: Int,
    val sentenceIndex: Int,
    val text: String,
    val characterOffset: Int,
    val characterLength: Int
) {
    val characterRange: IntRange
        get() = characterOffset until (characterOffset + characterLength)

    constructor(
        chapterIndex: Int,
        sentenceIndex: Int,
        text: String,
        characterOffset: Int,
        characterLength: Int
    ) : this(
        id = "$chapterIndex:$sentenceIndex",
        chapterIndex = chapterIndex,
        sentenceIndex = sentenceIndex,
        text = text,
        characterOffset = characterOffset,
        characterLength = characterLength
    )
}

// MARK: - Book Chapter & TOC Models

data class BookChapter(
    val id: String,
    val index: Int,
    val title: String,
    val href: String,
    val plainText: String,
    val blocks: List<ContentBlock>,
    val footnotes: Map<String, String> = emptyMap(),
    val pageIndex: Int? = null,
    val blockStyles: Map<Int, BlockVisualStyle> = emptyMap(),
    val anchorBlockIndices: Map<String, Int> = emptyMap()
) {
    val characterCount: Int
        get() = plainText.length

    val wordCount: Int
        get() {
            if (plainText.isEmpty()) return 0
            val iter = BreakIterator.getWordInstance(Locale.getDefault())
            iter.setText(plainText)
            var count = 0
            var start = iter.first()
            var end = iter.next()
            while (end != BreakIterator.DONE) {
                var hasWordChar = false
                for (i in start until end) {
                    if (Character.isLetterOrDigit(plainText[i])) {
                        hasWordChar = true
                        break
                    }
                }
                if (hasWordChar) count++
                start = end
                end = iter.next()
            }
            return count
        }

    /** Split chapter text into speakable sentences with exact UTF-16 character offsets for native TTS. */
    fun extractSentences(): List<BookSentence> {
        if (plainText.isEmpty()) return emptyList()
        val result = mutableListOf<BookSentence>()
        val iter = BreakIterator.getSentenceInstance(Locale.getDefault())
        iter.setText(plainText)
        var sentenceIndex = 0
        var start = iter.first()
        var end = iter.next()
        while (end != BreakIterator.DONE) {
            val raw = plainText.substring(start, end)
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty()) {
                result.add(
                    BookSentence(
                        chapterIndex = index,
                        sentenceIndex = sentenceIndex,
                        text = trimmed,
                        characterOffset = start,
                        characterLength = end - start
                    )
                )
                sentenceIndex++
            }
            start = end
            end = iter.next()
        }
        if (result.isEmpty()) {
            val trimmed = plainText.trim()
            if (trimmed.isNotEmpty()) {
                result.add(
                    BookSentence(
                        chapterIndex = index,
                        sentenceIndex = 0,
                        text = trimmed,
                        characterOffset = 0,
                        characterLength = plainText.length
                    )
                )
            }
        }
        return result
    }

    companion object {
        fun create(
            index: Int,
            title: String,
            href: String,
            blocks: List<ContentBlock>,
            id: String = "chapter-$index",
            plainText: String? = null,
            footnotes: Map<String, String> = emptyMap(),
            pageIndex: Int? = null,
            blockStyles: Map<Int, BlockVisualStyle> = emptyMap(),
            anchorBlockIndices: Map<String, Int> = emptyMap()
        ): BookChapter {
            val resolvedPlainText = plainText ?: blocks
                .map { it.plainText }
                .filter { it.trim().isNotEmpty() }
                .joinToString("\n")
            return BookChapter(
                id = id,
                index = index,
                title = title,
                href = href,
                plainText = resolvedPlainText,
                blocks = blocks,
                footnotes = footnotes,
                pageIndex = pageIndex,
                blockStyles = blockStyles,
                anchorBlockIndices = anchorBlockIndices
            )
        }
    }
}

data class BookTOCItem(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val href: String = "",
    val chapterIndex: Int,
    val pageIndex: Int? = null,
    val level: Int = 0,
    val children: List<BookTOCItem> = emptyList()
) {
    fun flattened(): List<BookTOCItem> {
        val result = mutableListOf(this)
        for (child in children) {
            result.addAll(child.flattened())
        }
        return result
    }
}

// MARK: - Search Hit Model

data class BookSearchHit(
    val id: String = UUID.randomUUID().toString(),
    val chapterIndex: Int,
    val chapterTitle: String,
    val chapterHref: String,
    val characterOffset: Int,
    val matchLength: Int,
    val snippet: String,
    val matchStartInSnippet: Int,
    val matchEndInSnippet: Int,
    val pageIndex: Int? = null
) {
    val location: BookLocation
        get() = BookLocation(
            chapterIndex = chapterIndex,
            characterOffset = characterOffset,
            endCharacterOffset = characterOffset + matchLength,
            pageIndex = pageIndex
        )
}

// MARK: - PDF Page Size & Link Destination

data class PdfPageSize(
    val width: Float,
    val height: Float
)

data class ResolvedLinkDestination(
    val chapterIndex: Int,
    val anchorId: String? = null
)

// MARK: - Unified Parsed Book Document

data class ParsedBook(
    val sourceFile: File,
    val metadata: BookMetadata,
    val toc: List<BookTOCItem>,
    val chapters: List<BookChapter>,
    val pdfFile: File? = null,
    val pdfPageSizes: List<PdfPageSize> = emptyList(),
    val comicImageEntries: List<String> = emptyList(),
    val embeddedFontFiles: List<File> = emptyList(),
    val resources: Map<String, ByteArray> = emptyMap()
) {
    val title: String get() = metadata.title
    val author: String get() = metadata.author
    val bookDescription: String get() = metadata.description
    val language: String? get() = metadata.language
    val coverImageBytes: ByteArray? get() = metadata.coverImageBytes
    val format: BookFormat get() = metadata.format

    val chapterLengths: List<Int>
        get() = chapters.map { it.characterCount }

    val totalCharacters: Int
        get() = chapters.sumOf { it.characterCount }

    fun chapter(index: Int): BookChapter? =
        if (index in chapters.indices) chapters[index] else null

    fun chapter(href: String): BookChapter? {
        val idx = chapterIndex(href = href, relativeTo = null) ?: return null
        return chapter(idx)
    }

    /**
     * Resolve an internal EPUB / book hyperlink (relative path, percent-encoded CJK path, or `#anchor`)
     * into its target chapter index. Returns `null` for external URLs (`http://`, `https://`, `mailto:`).
     */
    fun chapterIndex(href: String, relativeTo: String? = null): Int? =
        resolvedDestination(href = href, relativeTo = relativeTo)?.chapterIndex

    /**
     * Resolve an internal hyperlink into [ResolvedLinkDestination] for accurate chapter + `#id` navigation.
     */
    fun resolvedDestination(
        href: String,
        relativeTo: String? = null
    ): ResolvedLinkDestination? {
        val currentChapterHref = relativeTo
        val trimmed = href.trim()
        if (trimmed.isEmpty()) return null

        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("mailto:") ||
            lower.startsWith("tel:") ||
            lower.startsWith("javascript:")
        ) {
            return null
        }

        val hashIdx = trimmed.indexOf('#')
        val rawPath = if (hashIdx >= 0) trimmed.substring(0, hashIdx) else trimmed
        val rawAnchor = if (hashIdx >= 0) trimmed.substring(hashIdx + 1) else null
        val anchorId = rawAnchor?.let { raw ->
            val dec = safePercentDecode(raw).trim()
            dec.ifEmpty { null }
        }

        // Pure #anchor link within current chapter (or cross-chapter anchor lookup)
        if (rawPath.isEmpty()) {
            if (anchorId != null) {
                if (currentChapterHref != null) {
                    val currentIdx = matchChapterPath(currentChapterHref)
                    if (currentIdx != null &&
                        currentIdx in chapters.indices &&
                        chapters[currentIdx].anchorBlockIndices.containsKey(anchorId)
                    ) {
                        return ResolvedLinkDestination(currentIdx, anchorId)
                    }
                }
                val ownerIdx = chapters.indexOfFirst { it.anchorBlockIndices.containsKey(anchorId) }
                if (ownerIdx >= 0) {
                    return ResolvedLinkDestination(ownerIdx, anchorId)
                }
                if (currentChapterHref != null) {
                    val currentIdx = matchChapterPath(currentChapterHref)
                    if (currentIdx != null) {
                        return ResolvedLinkDestination(currentIdx, anchorId)
                    }
                }
            }
            return null
        }

        val decodedPath = safePercentDecode(rawPath)
        val candidates = mutableListOf<String>()
        if (!currentChapterHref.isNullOrEmpty() && !decodedPath.startsWith("/")) {
            val baseDir = ZipArchiveHelper.directoryPrefix(safePercentDecode(currentChapterHref))
            val resolved = if (baseDir.isEmpty()) {
                ZipArchiveHelper.normalizePath(decodedPath)
            } else {
                ZipArchiveHelper.normalizePath("$baseDir/$decodedPath")
            }
            candidates.add(resolved)
        }
        candidates.add(ZipArchiveHelper.normalizePath(decodedPath))
        if (rawPath != decodedPath) {
            candidates.add(ZipArchiveHelper.normalizePath(rawPath))
        }

        for (candidate in candidates) {
            val idx = matchChapterPath(candidate)
            if (idx != null) {
                return ResolvedLinkDestination(idx, anchorId)
            }
        }
        return null
    }

    private fun matchChapterPath(target: String): Int? {
        val hashIdx = target.indexOf('#')
        val stripped = if (hashIdx >= 0) target.substring(0, hashIdx) else target
        val decoded = safePercentDecode(stripped)
        val normalized = ZipArchiveHelper.normalizePath(decoded).lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return null

        // 1. Exact raw match
        chapters.indexOfFirst { it.href == target || it.href == stripped }
            .takeIf { it >= 0 }?.let { return it }

        // 2. Normalized & percent-decoded path match (exact or directory-suffix match)
        chapters.indexOfFirst {
            val ch = ZipArchiveHelper.normalizePath(safePercentDecode(it.href)).lowercase(Locale.ROOT)
            ch == normalized || ch.endsWith("/$normalized") || normalized.endsWith("/$ch")
        }.takeIf { it >= 0 }?.let { return it }

        // 3. Basename fallback
        val targetName = normalized.substringAfterLast('/')
        if (targetName.isNotEmpty()) {
            chapters.indexOfFirst {
                val chNorm = ZipArchiveHelper.normalizePath(safePercentDecode(it.href)).lowercase(Locale.ROOT)
                chNorm.substringAfterLast('/') == targetName
            }.takeIf { it >= 0 }?.let { return it }
        }
        return null
    }

    fun flattenedTOC(): List<BookTOCItem> = toc.flatMap { it.flattened() }

    /** Build a continuous TTS sentence queue starting from a given chapter and character offset. */
    fun sentences(startingAtChapter: Int = 0, characterOffset: Int = 0): List<BookSentence> {
        if (chapters.isEmpty()) return emptyList()
        val startIdx = startingAtChapter.coerceIn(0, chapters.lastIndex)
        val result = mutableListOf<BookSentence>()
        for (idx in startIdx until chapters.size) {
            val chapterSentences = chapters[idx].extractSentences()
            if (idx == startIdx && characterOffset > 0) {
                val filtered = chapterSentences.filter { it.characterOffset + it.characterLength > characterOffset }
                result.addAll(if (filtered.isEmpty()) chapterSentences else filtered)
            } else {
                result.addAll(chapterSentences)
            }
        }
        return result
    }

    companion object {
        internal fun safePercentDecode(input: String): String {
            if (!input.contains('%')) return input
            return try {
                // Preserve literal '+' signs (URLDecoder converts '+' to space)
                URLDecoder.decode(input.replace("+", "%2B"), StandardCharsets.UTF_8.name())
            } catch (_: Throwable) {
                input
            }
        }
    }
}
