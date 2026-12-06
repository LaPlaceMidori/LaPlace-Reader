package com.laplacereader.engine.parser

import com.laplacereader.core.model.ChapterSplitRule
import com.laplacereader.engine.model.BookChapter
import com.laplacereader.engine.model.ContentBlock
import com.laplacereader.engine.model.ParsedBook
import com.laplacereader.engine.model.TextRun
import com.laplacereader.engine.zip.ZipArchiveWriter
import java.io.File
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * Pure-Kotlin EPUB 3 exporter backed by [ZipArchiveWriter].
 * Guarantees an uncompressed `STORED` `mimetype` first entry with zero extra fields per EPUB OCF 3.x,
 * complete with `META-INF/container.xml`, `OEBPS/content.opf`, `OEBPS/nav.xhtml`, `OEBPS/toc.ncx`,
 * `OEBPS/Styles/main.css`, chapter XHTML documents, and embedded cover/inline images.
 */
object EPUBExporter {

    private val EPUB_DATE_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC)

    /** Convert a `.txt` file directly into an EPUB 3 archive using an optional [ChapterSplitRule]. */
    fun exportTXT(
        sourceTxtFile: File,
        destinationEpubFile: File,
        chapterSplitRule: ChapterSplitRule? = null
    ) {
        val parsed = TXTParser.open(sourceTxtFile, chapterSplitRule)
        exportParsedBook(parsed, destinationEpubFile)
    }

    /** Export a [ParsedBook] into a valid EPUB 3 archive at [destinationEpubFile]. */
    fun exportParsedBook(book: ParsedBook, destinationEpubFile: File) {
        val writer = buildEPUBWriter(book)
        writer.writeToFile(destinationEpubFile)
    }

    /** Build a valid EPUB 3 binary archive in memory. */
    fun buildEPUBBytes(book: ParsedBook): ByteArray {
        return buildEPUBWriter(book).toByteArray()
    }

    // MARK: - Archive Construction

    private fun buildEPUBWriter(book: ParsedBook): ZipArchiveWriter {
        val writer = ZipArchiveWriter()

        // 1. EPUB OCF spec: `mimetype` MUST be the very first entry, STORED (uncompressed), ASCII, no extra field
        writer.addStoredEntry(
            path = "mimetype",
            bytes = "application/epub+zip".toByteArray(StandardCharsets.US_ASCII)
        )

        // 2. META-INF/container.xml
        val containerXml = """
            |<?xml version="1.0" encoding="UTF-8"?>
            |<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
            |  <rootfiles>
            |    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
            |  </rootfiles>
            |</container>
        """.trimMargin()
        writer.addDeflatedEntry("META-INF/container.xml", containerXml.toByteArray(StandardCharsets.UTF_8))

        // 3. OEBPS/Styles/main.css
        val mainCss = """
            |body { font-family: serif; line-height: 1.7; margin: 1.2em; }
            |h1, h2, h3, h4, h5, h6 { line-height: 1.3; margin-top: 1.2em; }
            |p { text-indent: 2em; margin: 0.6em 0; }
            |blockquote { margin: 1em 1.5em; padding-left: 1em; border-left: 3px solid #999; font-style: italic; }
            |pre { font-family: monospace; white-space: pre-wrap; padding: 0.8em; background: #f4f4f4; }
            |figure { margin: 1em 0; text-align: center; }
            |img { max-width: 100%; height: auto; }
            |table { border-collapse: collapse; width: 100%; margin: 1em 0; }
            |th, td { border: 1px solid #ccc; padding: 0.4em 0.6em; }
        """.trimMargin()
        writer.addDeflatedEntry("OEBPS/Styles/main.css", mainCss.toByteArray(StandardCharsets.UTF_8))

        // 4. Optional cover image
        var coverManifestItem = ""
        var coverMeta = ""
        val coverBytes = book.coverImageBytes
        if (coverBytes != null && coverBytes.isNotEmpty()) {
            val (ext, mime) = detectImageFormat(coverBytes)
            val coverHref = "Images/cover.$ext"
            writer.addDeflatedEntry("OEBPS/$coverHref", coverBytes)
            coverManifestItem =
                "    <item id=\"cover-image\" href=\"$coverHref\" media-type=\"$mime\" properties=\"cover-image\"/>\n"
            coverMeta = "    <meta name=\"cover\" content=\"cover-image\"/>\n"
        }

        // 5. Chapter XHTML files & embedded inline images
        val manifestItems = mutableListOf<String>()
        val spineItems = mutableListOf<String>()
        val navListItems = mutableListOf<String>()
        val ncxNavPoints = mutableListOf<String>()
        var inlineImageCounter = 0

        val language = book.language?.takeIf { it.isNotBlank() } ?: "zh-CN"
        val chaptersToWrite: List<BookChapter> = if (book.chapters.isEmpty()) {
            listOf(
                BookChapter.create(
                    index = 0,
                    title = book.title,
                    href = "chapter_0001.xhtml",
                    blocks = listOf(ContentBlock.Paragraph(listOf(TextRun(""))))
                )
            )
        } else {
            book.chapters
        }

        for ((idx, chapter) in chaptersToWrite.withIndex()) {
            val fileNum = String.format(Locale.ROOT, "%04d", idx + 1)
            val itemId = "ch$fileNum"
            val fileName = "chapter_$fileNum.xhtml"
            val xhtml = renderChapterXHTML(
                chapter = chapter,
                language = language,
                registerImage = { imageBytes ->
                    inlineImageCounter++
                    val (ext, mime) = detectImageFormat(imageBytes)
                    val imgId = String.format(Locale.ROOT, "img%04d", inlineImageCounter)
                    val imgHref = String.format(Locale.ROOT, "Images/img_%04d.%s", inlineImageCounter, ext)
                    writer.addDeflatedEntry("OEBPS/$imgHref", imageBytes)
                    manifestItems.add("    <item id=\"$imgId\" href=\"$imgHref\" media-type=\"$mime\"/>")
                    imgHref
                }
            )
            writer.addDeflatedEntry("OEBPS/$fileName", xhtml.toByteArray(StandardCharsets.UTF_8))

            manifestItems.add("    <item id=\"$itemId\" href=\"$fileName\" media-type=\"application/xhtml+xml\"/>")
            spineItems.add("    <itemref idref=\"$itemId\"/>")
            navListItems.add("      <li><a href=\"$fileName\">${xmlEscape(chapter.title)}</a></li>")
            ncxNavPoints.add(
                "    <navPoint id=\"navPoint-${idx + 1}\" playOrder=\"${idx + 1}\">\n" +
                    "      <navLabel><text>${xmlEscape(chapter.title)}</text></navLabel>\n" +
                    "      <content src=\"$fileName\"/>\n" +
                    "    </navPoint>"
            )
        }

        // 6. EPUB 3 nav.xhtml
        val navXhtml = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<!DOCTYPE html>\n")
            append("<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" xml:lang=\"${xmlEscape(language)}\">\n")
            append("<head>\n")
            append("  <meta charset=\"utf-8\"/>\n")
            append("  <title>${xmlEscape(book.title)}</title>\n")
            append("  <link rel=\"stylesheet\" type=\"text/css\" href=\"Styles/main.css\"/>\n")
            append("</head>\n")
            append("<body>\n")
            append("  <nav epub:type=\"toc\" id=\"toc\">\n")
            append("    <h1>目录</h1>\n")
            append("    <ol>\n")
            append(navListItems.joinToString("\n"))
            if (navListItems.isNotEmpty()) append('\n')
            append("    </ol>\n")
            append("  </nav>\n")
            append("</body>\n")
            append("</html>\n")
        }
        writer.addDeflatedEntry("OEBPS/nav.xhtml", navXhtml.toByteArray(StandardCharsets.UTF_8))

        // 7. EPUB 2 compatibility toc.ncx
        val bookUuid = "urn:uuid:${UUID.randomUUID().toString().lowercase(Locale.ROOT)}"
        val ncxXml = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\">\n")
            append("  <head>\n")
            append("    <meta name=\"dtb:uid\" content=\"$bookUuid\"/>\n")
            append("    <meta name=\"dtb:depth\" content=\"1\"/>\n")
            append("    <meta name=\"dtb:totalPageCount\" content=\"0\"/>\n")
            append("    <meta name=\"dtb:maxPageNumber\" content=\"0\"/>\n")
            append("  </head>\n")
            append("  <docTitle><text>${xmlEscape(book.title)}</text></docTitle>\n")
            append("  <navMap>\n")
            append(ncxNavPoints.joinToString("\n"))
            if (ncxNavPoints.isNotEmpty()) append('\n')
            append("  </navMap>\n")
            append("</ncx>\n")
        }
        writer.addDeflatedEntry("OEBPS/toc.ncx", ncxXml.toByteArray(StandardCharsets.UTF_8))

        // 8. OEBPS/content.opf
        val isoDate = EPUB_DATE_FORMATTER.format(Instant.now())
        val author = book.author.ifBlank { "未知作者" }
        val opfXml = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"BookId\">\n")
            append("  <metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n")
            append("    <dc:identifier id=\"BookId\">$bookUuid</dc:identifier>\n")
            append("    <dc:title>${xmlEscape(book.title)}</dc:title>\n")
            append("    <dc:creator>${xmlEscape(author)}</dc:creator>\n")
            append("    <dc:language>${xmlEscape(language)}</dc:language>\n")
            append("    <dc:description>${xmlEscape(book.bookDescription)}</dc:description>\n")
            append("    <meta property=\"dcterms:modified\">$isoDate</meta>\n")
            append(coverMeta)
            append("  </metadata>\n")
            append("  <manifest>\n")
            append("    <item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>\n")
            append("    <item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>\n")
            append("    <item id=\"css\" href=\"Styles/main.css\" media-type=\"text/css\"/>\n")
            append(coverManifestItem)
            append(manifestItems.joinToString("\n"))
            if (manifestItems.isNotEmpty()) append('\n')
            append("  </manifest>\n")
            append("  <spine toc=\"ncx\">\n")
            append(spineItems.joinToString("\n"))
            if (spineItems.isNotEmpty()) append('\n')
            append("  </spine>\n")
            append("</package>\n")
        }
        writer.addDeflatedEntry("OEBPS/content.opf", opfXml.toByteArray(StandardCharsets.UTF_8))

        return writer
    }

    // MARK: - XHTML Rendering

    private fun renderChapterXHTML(
        chapter: BookChapter,
        language: String,
        registerImage: (ByteArray) -> String
    ): String {
        val bodyParts = mutableListOf<String>()
        val blocks = chapter.blocks
        var i = 0
        while (i < blocks.size) {
            when (val block = blocks[i]) {
                is ContentBlock.Heading -> {
                    val clamped = block.level.coerceIn(1, 6)
                    bodyParts.add("  <h$clamped>${xmlEscape(block.text)}</h$clamped>")
                }
                is ContentBlock.Paragraph -> {
                    bodyParts.add("  <p>${renderRuns(block.runs)}</p>")
                }
                is ContentBlock.Blockquote -> {
                    bodyParts.add("  <blockquote><p>${renderRuns(block.runs)}</p></blockquote>")
                }
                is ContentBlock.CodeBlock -> {
                    val cls = block.language?.takeIf { it.isNotBlank() }
                        ?.let { " class=\"language-${xmlEscape(it)}\"" }
                        ?: ""
                    bodyParts.add("  <pre><code$cls>${xmlEscape(block.code)}</code></pre>")
                }
                is ContentBlock.Image -> {
                    if (block.data.isNotEmpty()) {
                        val imgHref = registerImage(block.data)
                        val altEsc = xmlEscape(block.alt)
                        val cap = block.caption?.takeIf { it.isNotBlank() }
                        if (cap != null) {
                            bodyParts.add(
                                "  <figure><img src=\"$imgHref\" alt=\"$altEsc\"/><figcaption>${xmlEscape(cap)}</figcaption></figure>"
                            )
                        } else {
                            bodyParts.add("  <figure><img src=\"$imgHref\" alt=\"$altEsc\"/></figure>")
                        }
                    } else if (!block.caption.isNullOrBlank()) {
                        bodyParts.add("  <p><em>${xmlEscape(block.caption)}</em></p>")
                    } else if (block.alt.isNotBlank()) {
                        bodyParts.add("  <p><em>[${xmlEscape(block.alt)}]</em></p>")
                    }
                }
                is ContentBlock.ListItem -> {
                    val ordered = block.ordered
                    val tag = if (ordered) "ol" else "ul"
                    val listItems = mutableListOf<String>()
                    while (i < blocks.size) {
                        val item = blocks[i] as? ContentBlock.ListItem ?: break
                        if (item.ordered != ordered) break
                        listItems.add("    <li>${renderRuns(item.runs)}</li>")
                        i++
                    }
                    bodyParts.add("  <$tag>\n${listItems.joinToString("\n")}\n  </$tag>")
                    continue
                }
                is ContentBlock.HorizontalRule -> {
                    bodyParts.add("  <hr/>")
                }
                is ContentBlock.Table -> {
                    val sb = StringBuilder("  <table>")
                    if (block.headers.isNotEmpty()) {
                        sb.append("<thead><tr>")
                        for (h in block.headers) {
                            sb.append("<th>").append(xmlEscape(h)).append("</th>")
                        }
                        sb.append("</tr></thead>")
                    }
                    if (block.rows.isNotEmpty()) {
                        sb.append("<tbody>")
                        for (row in block.rows) {
                            sb.append("<tr>")
                            for (cell in row) {
                                sb.append("<td>").append(xmlEscape(cell)).append("</td>")
                            }
                            sb.append("</tr>")
                        }
                        sb.append("</tbody>")
                    }
                    sb.append("</table>")
                    bodyParts.add(sb.toString())
                }
                is ContentBlock.Footnote -> {
                    bodyParts.add(
                        "  <aside epub:type=\"footnote\" id=\"${xmlEscape(block.id)}\">${xmlEscape(block.text)}</aside>"
                    )
                }
            }
            i++
        }

        return buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<!DOCTYPE html>\n")
            append("<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" xml:lang=\"${xmlEscape(language)}\">\n")
            append("<head>\n")
            append("  <meta charset=\"utf-8\"/>\n")
            append("  <title>${xmlEscape(chapter.title)}</title>\n")
            append("  <link rel=\"stylesheet\" type=\"text/css\" href=\"Styles/main.css\"/>\n")
            append("</head>\n")
            append("<body>\n")
            append(bodyParts.joinToString("\n"))
            if (bodyParts.isNotEmpty()) append('\n')
            append("</body>\n")
            append("</html>\n")
        }
    }

    private fun renderRuns(runs: List<TextRun>): String {
        val sb = StringBuilder()
        for (run in runs) {
            var html = if (!run.rubyBase.isNullOrEmpty() && !run.rubyText.isNullOrEmpty()) {
                "<ruby>${xmlEscape(run.rubyBase)}<rt>${xmlEscape(run.rubyText)}</rt></ruby>"
            } else {
                xmlEscape(run.text).replace("\n", "<br/>")
            }
            if (run.isCode) html = "<code>$html</code>"
            if (run.isBold) html = "<strong>$html</strong>"
            if (run.isItalic) html = "<em>$html</em>"
            if (run.isUnderline) html = "<u>$html</u>"
            if (run.isStrikethrough) html = "<s>$html</s>"
            val href = run.linkHref
            if (!href.isNullOrEmpty()) {
                html = "<a href=\"${xmlEscape(href)}\">$html</a>"
            }
            sb.append(html)
        }
        return sb.toString()
    }

    private fun detectImageFormat(bytes: ByteArray): Pair<String, String> {
        if (bytes.size >= 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) {
                return "png" to "image/png"
            }
            if (b0 == 0x47 && b1 == 0x49 && b2 == 0x46) {
                return "gif" to "image/gif"
            }
            if (b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46) {
                return "webp" to "image/webp"
            }
        }
        return "jpg" to "image/jpeg"
    }

    private fun xmlEscape(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                '\t', '\n', '\r' -> sb.append(ch)
                else -> {
                    // Strip illegal XML 1.0 control characters
                    if (ch.code >= 0x20 && ch != '\uFFFE' && ch != '\uFFFF') {
                        sb.append(ch)
                    }
                }
            }
        }
        return sb.toString()
    }
}
