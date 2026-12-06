package com.laplacereader.engine.parser

import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookMetadata
import com.laplacereader.engine.model.BookChapter
import com.laplacereader.engine.model.BookEngineError
import com.laplacereader.engine.model.BookTOCItem
import com.laplacereader.engine.model.ParsedBook
import com.laplacereader.engine.zip.ZipArchiveHelper
import com.laplacereader.engine.zip.ZipEntryMeta
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale
import javax.xml.parsers.SAXParserFactory

/**
 * Pure-Kotlin CBZ (ZIP comic book) archive parser with natural alphanumeric filename sorting,
 * optional `ComicInfo.xml` metadata extraction, and lazy per-page image loading.
 */
object CBZParser {

    private val supportedImageExtensions: Set<String> = setOf(
        "jpg", "jpeg", "jfif", "png", "webp", "gif", "bmp", "heic", "avif", "jp2", "tif", "tiff"
    )

    // MARK: - Fast Metadata Extraction

    fun extractMetadata(file: File): BookMetadata {
        return ZipArchiveHelper.open(file).use { archive ->
            val imageEntries = sortedImageEntries(archive)
            val coverBytes = imageEntries.firstOrNull()?.let { first ->
                runCatching { archive.readEntry(first.path) }.getOrNull()?.takeIf { it.isNotEmpty() }
            }
            val comicInfo = parseComicInfo(archive)
            val fallbackTitle = file.nameWithoutExtension

            BookMetadata(
                title = comicInfo.title.ifEmpty { fallbackTitle },
                author = comicInfo.author,
                description = comicInfo.summary,
                language = comicInfo.language,
                format = BookFormat.CBZ,
                coverImageBytes = coverBytes
            )
        }
    }

    // MARK: - Full CBZ Parse

    fun open(file: File): ParsedBook {
        return ZipArchiveHelper.open(file).use { archive ->
            val imageEntries = sortedImageEntries(archive)
            if (imageEntries.isEmpty()) {
                throw BookEngineError.CorruptBook("CBZ 压缩包内未包含受支持的图片")
            }

            val coverBytes = runCatching { archive.readEntry(imageEntries[0].path) }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
            val comicInfo = parseComicInfo(archive)
            val fallbackTitle = file.nameWithoutExtension

            val metadata = BookMetadata(
                title = comicInfo.title.ifEmpty { fallbackTitle },
                author = comicInfo.author,
                description = comicInfo.summary,
                language = comicInfo.language,
                format = BookFormat.CBZ,
                coverImageBytes = coverBytes
            )

            val chapters = ArrayList<BookChapter>(imageEntries.size)
            val seenFolders = HashSet<String>()
            val folderTOC = mutableListOf<BookTOCItem>()

            for ((index, entry) in imageEntries.withIndex()) {
                val baseName = entry.normalizedPath.substringAfterLast('/')
                val fileNameNoExt = baseName.substringBeforeLast('.', baseName)
                val title = "第 ${index + 1} 页"
                chapters.add(
                    BookChapter(
                        id = "cbz-page-$index",
                        index = index,
                        title = title,
                        href = entry.path,
                        plainText = fileNameNoExt,
                        blocks = emptyList(),
                        pageIndex = index
                    )
                )

                val folder = ZipArchiveHelper.directoryPrefix(entry.path)
                if (folder.isNotEmpty() && seenFolders.add(folder)) {
                    val folderName = folder.substringAfterLast('/')
                    folderTOC.add(
                        BookTOCItem(
                            id = "cbz-folder-${folderTOC.size}",
                            title = folderName,
                            href = entry.path,
                            chapterIndex = index,
                            pageIndex = index,
                            level = 0
                        )
                    )
                }
            }

            val toc: List<BookTOCItem> = if (folderTOC.size >= 2) {
                folderTOC
            } else {
                val step = if (imageEntries.size > 60) maxOf(1, imageEntries.size / 30) else 1
                buildList {
                    var idx = 0
                    while (idx < imageEntries.size) {
                        add(
                            BookTOCItem(
                                id = "cbz-toc-$idx",
                                title = "第 ${idx + 1} 页",
                                href = imageEntries[idx].path,
                                chapterIndex = idx,
                                pageIndex = idx,
                                level = 0
                            )
                        )
                        idx += step
                    }
                }
            }

            val resources = LinkedHashMap<String, ByteArray>()
            if (coverBytes != null) {
                resources[imageEntries[0].path] = coverBytes
            }

            ParsedBook(
                sourceFile = file,
                metadata = metadata,
                toc = toc,
                chapters = chapters,
                comicImageEntries = imageEntries.map { it.path },
                resources = resources
            )
        }
    }

    /** Load a specific comic page image on demand from the CBZ archive. */
    fun loadPageBytes(file: File, entryPath: String): ByteArray {
        return ZipArchiveHelper.open(file).use { archive ->
            archive.readEntryOrThrow(entryPath)
        }
    }

    /** Alias for [loadPageBytes] matching macOS `CBZParser.extractImage`. */
    fun extractImage(file: File, entryPath: String): ByteArray = loadPageBytes(file, entryPath)

    // MARK: - Helpers

    private fun sortedImageEntries(archive: ZipArchiveHelper): List<ZipEntryMeta> {
        return archive.entries
            .filter { entry ->
                if (entry.isDirectory) return@filter false
                val norm = entry.normalizedPath
                if (norm.isEmpty()) return@filter false
                val components = norm.split('/')
                for (comp in components) {
                    if (comp.isEmpty()) continue
                    if (comp.startsWith(".") || comp.equals("__macosx", ignoreCase = true)) {
                        return@filter false
                    }
                }
                val fileName = components.last()
                val dotIdx = fileName.lastIndexOf('.')
                if (dotIdx < 0 || dotIdx == fileName.lastIndex) return@filter false
                val ext = fileName.substring(dotIdx + 1).lowercase(Locale.ROOT)
                supportedImageExtensions.contains(ext)
            }
            .sortedWith { lhs, rhs -> naturalCompare(lhs.normalizedPath, rhs.normalizedPath) }
    }

    /**
     * Natural alphanumeric comparator: sorts `"page2.jpg"` before `"page10.jpg"`
     * and `"ch1/p2.png"` before `"ch1/p10.png"`, case-insensitively with deterministic tie-breaking.
     */
    internal fun naturalCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        val lenA = a.length
        val lenB = b.length

        while (i < lenA && j < lenB) {
            val chA = a[i]
            val chB = b[j]

            if (chA in '0'..'9' && chB in '0'..'9') {
                val startA = i
                while (i < lenA && a[i] in '0'..'9') i++
                val startB = j
                while (j < lenB && b[j] in '0'..'9') j++

                // Skip leading zeros for numeric magnitude comparison
                var nzA = startA
                while (nzA < i && a[nzA] == '0') nzA++
                var nzB = startB
                while (nzB < j && b[nzB] == '0') nzB++

                val sigLenA = i - nzA
                val sigLenB = j - nzB
                if (sigLenA != sigLenB) {
                    return sigLenA.compareTo(sigLenB)
                }

                for (k in 0 until sigLenA) {
                    val dA = a[nzA + k]
                    val dB = b[nzB + k]
                    if (dA != dB) return dA.compareTo(dB)
                }

                // Numerically equal; shorter digit sequence (fewer leading zeros) first
                val rawLenA = i - startA
                val rawLenB = j - startB
                if (rawLenA != rawLenB) {
                    return rawLenA.compareTo(rawLenB)
                }
            } else {
                val lowerA = chA.lowercaseChar()
                val lowerB = chB.lowercaseChar()
                if (lowerA != lowerB) {
                    return lowerA.compareTo(lowerB)
                }
                i++
                j++
            }
        }

        if (i != lenA) return 1
        if (j != lenB) return -1
        return a.compareTo(b)
    }

    private data class ComicInfo(
        var title: String = "",
        var author: String = "",
        var summary: String = "",
        var language: String? = null
    )

    private fun parseComicInfo(archive: ZipArchiveHelper): ComicInfo {
        val entry = archive.entries.firstOrNull { meta ->
            !meta.isDirectory &&
                meta.normalizedPath.substringAfterLast('/').equals("comicinfo.xml", ignoreCase = true)
        } ?: return ComicInfo()

        val bytes = runCatching { archive.readEntry(entry.path) }.getOrNull() ?: return ComicInfo()
        if (bytes.isEmpty()) return ComicInfo()

        val info = ComicInfo()
        var series = ""
        val buffer = StringBuilder()

        fun handleStart() {
            buffer.setLength(0)
        }

        fun handleText(text: String) {
            buffer.append(text)
        }

        fun handleEnd(rawName: String) {
            val trimmed = buffer.toString().trim()
            val tag = rawName.substringAfterLast(':').lowercase(Locale.ROOT)
            if (tag == "comicinfo") {
                if (info.title.isEmpty() && series.isNotEmpty()) {
                    info.title = series
                }
                return
            }
            if (trimmed.isEmpty()) return
            when (tag) {
                "title" -> info.title = trimmed
                "series" -> series = trimmed
                "writer", "author" -> if (info.author.isEmpty()) info.author = trimmed
                "summary" -> info.summary = trimmed
                "languageiso" -> info.language = trimmed
            }
        }

        // Try XmlPullParser first (native Android runtime & Robolectric)
        val pullSuccess = runCatching {
            val factory = XmlPullParserFactory.newInstance() ?: return@runCatching false
            factory.isNamespaceAware = false
            val parser = factory.newPullParser() ?: return@runCatching false
            parser.setInput(ByteArrayInputStream(bytes), null)
            var event = parser.eventType
            var sawNonStartDoc = false
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        sawNonStartDoc = true
                        handleStart()
                    }
                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                        parser.text?.let { handleText(it) }
                    }
                    XmlPullParser.END_TAG -> {
                        sawNonStartDoc = true
                        parser.name?.let { handleEnd(it) }
                    }
                }
                val nextEvent = parser.next()
                // Guard against Android stub jar where next() always returns 0 (START_DOCUMENT)
                if (nextEvent == XmlPullParser.START_DOCUMENT && !sawNonStartDoc) {
                    return@runCatching false
                }
                event = nextEvent
            }
            sawNonStartDoc
        }.getOrDefault(false)

        if (pullSuccess) return info

        // Pure-JVM fallback via standard JDK SAXParserFactory
        val fallbackInfo = ComicInfo()
        series = ""
        buffer.setLength(0)
        runCatching {
            val spf = SAXParserFactory.newInstance()
            spf.isNamespaceAware = false
            runCatching { spf.setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { spf.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { spf.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            val saxParser = spf.newSAXParser()
            saxParser.parse(
                ByteArrayInputStream(bytes),
                object : DefaultHandler() {
                    override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                        buffer.setLength(0)
                    }

                    override fun characters(ch: CharArray, start: Int, length: Int) {
                        buffer.append(ch, start, length)
                    }

                    override fun endElement(uri: String?, localName: String?, qName: String?) {
                        val name = (qName ?: localName ?: return).substringAfterLast(':').lowercase(Locale.ROOT)
                        val trimmed = buffer.toString().trim()
                        if (name == "comicinfo") {
                            if (fallbackInfo.title.isEmpty() && series.isNotEmpty()) {
                                fallbackInfo.title = series
                            }
                            return
                        }
                        if (trimmed.isEmpty()) return
                        when (name) {
                            "title" -> fallbackInfo.title = trimmed
                            "series" -> series = trimmed
                            "writer", "author" -> if (fallbackInfo.author.isEmpty()) fallbackInfo.author = trimmed
                            "summary" -> fallbackInfo.summary = trimmed
                            "languageiso" -> fallbackInfo.language = trimmed
                        }
                    }
                }
            )
        }
        return fallbackInfo
    }
}
