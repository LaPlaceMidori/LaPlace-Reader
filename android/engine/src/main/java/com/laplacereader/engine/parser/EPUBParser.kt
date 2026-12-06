package com.laplacereader.engine.parser

import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookMetadata
import com.laplacereader.engine.model.BookChapter
import com.laplacereader.engine.model.BookEngineError
import com.laplacereader.engine.model.BookTOCItem
import com.laplacereader.engine.model.ContentBlock
import com.laplacereader.engine.model.ParsedBook
import com.laplacereader.engine.zip.ZipArchiveHelper
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.StringReader
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import javax.xml.parsers.SAXParserFactory
import kotlin.math.min

/**
 * 100% native pure-Kotlin EPUB 2 & 3 parser backed by [ZipArchiveHelper], [XmlPullParser] (with SAX fallback),
 * [CSSStyleEngine], and [HTMLContentParser].
 * Zero WebView / JavaScript execution — completely immune to EPUB XSS or script execution.
 */
object EPUBParser {

    private data class ManifestItem(
        val id: String,
        val href: String,
        val mediaType: String,
        val properties: Set<String>
    )

    private class OPFPackage {
        var title: String = ""
        val authors = mutableListOf<String>()
        var description: String = ""
        var language: String? = null
        var coverMetaId: String? = null
        var guideCoverHref: String? = null
        val manifestById = LinkedHashMap<String, ManifestItem>()
        val manifestItems = mutableListOf<ManifestItem>()
        val spineIdRefs = mutableListOf<String>()
        val allSpineIdRefs = mutableListOf<String>()
        var spineTocId: String? = null
    }

    // MARK: - Fast Metadata Extraction

    fun extractMetadata(file: File): BookMetadata {
        ZipArchiveHelper.open(file).use { archive ->
            checkDrmProtection(archive)
            val (opfPath, opf) = loadOPF(archive)
            val opfDir = directoryPrefix(opfPath)
            val coverBytes = extractCoverData(archive, opf, opfDir)

            val fallbackTitle = file.nameWithoutExtension
            val title = opf.title.trim()
            val author = opf.authors
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString(", ")

            return BookMetadata(
                title = title.ifEmpty { fallbackTitle },
                author = author,
                description = stripHTMLTags(opf.description).trim(),
                language = opf.language?.trim()?.ifEmpty { null },
                format = BookFormat.EPUB,
                coverImageBytes = coverBytes
            )
        }
    }

    // MARK: - Full EPUB Parse

    fun open(file: File, fontExtractDir: File? = null): ParsedBook {
        ZipArchiveHelper.open(file).use { archive ->
            checkDrmProtection(archive)
            val (opfPath, opf) = loadOPF(archive)
            val opfDir = directoryPrefix(opfPath)
            val coverBytes = extractCoverData(archive, opf, opfDir)

            val fallbackTitle = file.nameWithoutExtension
            val title = opf.title.trim()
            val author = opf.authors
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString(", ")

            var metadata = BookMetadata(
                title = title.ifEmpty { fallbackTitle },
                author = author,
                description = stripHTMLTags(opf.description).trim(),
                language = opf.language?.trim()?.ifEmpty { null },
                format = BookFormat.EPUB,
                coverImageBytes = coverBytes
            )

            // Determine ordered spine items (respecting linear="yes" first, falling back to all itemrefs)
            val effectiveSpineRefs = if (opf.spineIdRefs.isEmpty()) opf.allSpineIdRefs else opf.spineIdRefs
            var spineItems = effectiveSpineRefs.mapNotNull { opf.manifestById[it] }
            if (spineItems.isEmpty()) {
                spineItems = opf.manifestItems.filter {
                    val mt = it.mediaType.lowercase(Locale.ROOT)
                    val hr = it.href.lowercase(Locale.ROOT)
                    mt.contains("html") || hr.endsWith(".xhtml") || hr.endsWith(".html") || hr.endsWith(".htm")
                }
            }

            // Pre-index OPF CSS manifest items & ZIP CSS entries for fast cached stylesheet resolution
            val cssManifestByBasename = HashMap<String, String>()
            for (item in opf.manifestItems) {
                val lowerType = item.mediaType.lowercase(Locale.ROOT)
                val lowerHref = item.href.lowercase(Locale.ROOT)
                if (lowerType.contains("css") || lowerHref.endsWith(".css")) {
                    val fullCSSPath = resolveRelativePath(opfDir, item.href)
                    val baseName = fullCSSPath.substringAfterLast('/').lowercase(Locale.ROOT)
                    cssManifestByBasename.putIfAbsent(baseName, fullCSSPath)
                }
            }
            for (entry in archive.entries) {
                if (!entry.isDirectory && entry.path.lowercase(Locale.ROOT).endsWith(".css")) {
                    val baseName = entry.normalizedPath.substringAfterLast('/').lowercase(Locale.ROOT)
                    cssManifestByBasename.putIfAbsent(baseName, entry.normalizedPath)
                }
            }
            val cssCache = HashMap<String, String>()

            fun loadStylesheet(href: String, baseDir: String): Pair<String, String>? {
                val resolved = resolveRelativePath(baseDir, href)
                val cacheKey = resolved.lowercase(Locale.ROOT)
                cssCache[cacheKey]?.let { return it to resolved }
                archive.readEntry(resolved)?.let { data ->
                    val css = HTMLContentParser.decodeHTMLBytes(data)
                    cssCache[cacheKey] = css
                    return css to resolved
                }
                val targetName = resolved.substringAfterLast('/').lowercase(Locale.ROOT)
                val fallbackPath = cssManifestByBasename[targetName] ?: return null
                val fbKey = fallbackPath.lowercase(Locale.ROOT)
                cssCache[fbKey]?.let { return it to fallbackPath }
                val data = archive.readEntry(fallbackPath) ?: return null
                val css = HTMLContentParser.decodeHTMLBytes(data)
                cssCache[fbKey] = css
                cssCache[cacheKey] = css
                return css to fallbackPath
            }

            // Map normalized archive paths -> spine index
            val pathToChapterIndex = HashMap<String, Int>()
            val basenameToChapterIndex = HashMap<String, Int>()
            val spinePaths = ArrayList<Pair<ManifestItem, String>>(spineItems.size)
            for (item in spineItems) {
                val fullPath = resolveRelativePath(opfDir, item.href)
                val idx = spinePaths.size
                spinePaths.add(item to fullPath)
                pathToChapterIndex[fullPath.lowercase(Locale.ROOT)] = idx
                val rawItemNorm = ZipArchiveHelper.normalizePath(item.href).lowercase(Locale.ROOT)
                pathToChapterIndex[rawItemNorm] = idx
                val decItem = ZipArchiveHelper.safePercentDecode(item.href)
                pathToChapterIndex[ZipArchiveHelper.normalizePath(decItem).lowercase(Locale.ROOT)] = idx
                val base = fullPath.substringAfterLast('/').lowercase(Locale.ROOT)
                if (base.isNotEmpty()) basenameToChapterIndex.putIfAbsent(base, idx)
            }

            // Parse TOC first (EPUB 3 Nav -> EPUB 2 NCX) so chapters inherit clean TOC titles
            var toc = parseEPUB3Nav(archive, opf, opfDir, pathToChapterIndex, basenameToChapterIndex)
            if (toc.isEmpty()) {
                toc = parseNCX(archive, opf, opfDir, pathToChapterIndex, basenameToChapterIndex)
            }

            val tocTitleByChapter = HashMap<Int, String>()
            for (item in toc.flatMap { it.flattened() }) {
                if (!tocTitleByChapter.containsKey(item.chapterIndex) && item.title.isNotEmpty()) {
                    tocTitleByChapter[item.chapterIndex] = item.title
                }
            }

            // Pre-index archive entries by basename for O(1) image / chapter fallback lookups
            val archiveEntriesByBasename = HashMap<String, String>()
            for (entry in archive.entries) {
                if (!entry.isDirectory) {
                    val base = entry.normalizedPath.substringAfterLast('/').lowercase(Locale.ROOT)
                    if (base.isNotEmpty()) archiveEntriesByBasename.putIfAbsent(base, entry.path)
                }
            }

            // Parse chapters
            val chapters = ArrayList<BookChapter>(spinePaths.size)
            val imageResources = LinkedHashMap<String, ByteArray>()
            val spineIndexToActualChapterIndex = HashMap<Int, Int>()

            for ((spineIdx, pair) in spinePaths.withIndex()) {
                val (item, fullPath) = pair
                val chapterDir = directoryPrefix(fullPath)
                val chapterData = archive.readEntry(fullPath) ?: run {
                    val targetName = fullPath.substringAfterLast('/').lowercase(Locale.ROOT)
                    archiveEntriesByBasename[targetName]?.let { archive.readEntry(it) }
                } ?: continue

                val parsed = HTMLContentParser.parse(
                    bytes = chapterData,
                    stylesheetResolver = { href, importBasePath ->
                        val base = if (importBasePath != null) directoryPrefix(importBasePath) else chapterDir
                        loadStylesheet(href, base)
                    },
                    imageResolver = { src, _ ->
                        if (src.isEmpty()) {
                            null
                        } else if (src.lowercase(Locale.ROOT).startsWith("data:")) {
                            decodeDataURI(src)
                        } else {
                            val resolved = resolveRelativePath(chapterDir, src)
                            imageResources[resolved] ?: run {
                                val extracted = archive.readEntry(resolved) ?: run {
                                    val targetName = resolved.substringAfterLast('/').lowercase(Locale.ROOT)
                                    archiveEntriesByBasename[targetName]?.let { archive.readEntry(it) }
                                }
                                if (extracted != null && extracted.isNotEmpty()) {
                                    imageResources[resolved] = extracted
                                    extracted
                                } else {
                                    null
                                }
                            }
                        }
                    }
                )

                val headingTitle = parsed.blocks
                    .asSequence()
                    .filterIsInstance<ContentBlock.Heading>()
                    .map { it.text }
                    .firstOrNull { it.isNotEmpty() }

                val actualIndex = chapters.size
                spineIndexToActualChapterIndex[spineIdx] = actualIndex

                val resolvedTitle = tocTitleByChapter[spineIdx]
                    ?: headingTitle
                    ?: parsed.title
                    ?: "第 ${actualIndex + 1} 章"

                chapters.add(
                    BookChapter(
                        id = item.id.ifEmpty { "chapter-$actualIndex" },
                        index = actualIndex,
                        title = resolvedTitle,
                        href = fullPath,
                        plainText = parsed.plainText,
                        blocks = parsed.blocks,
                        footnotes = parsed.footnotes,
                        blockStyles = parsed.blockStyles,
                        anchorBlockIndices = parsed.anchorBlockIndices
                    )
                )
            }

            if (chapters.size != spinePaths.size && toc.isNotEmpty()) {
                toc = remapTOCIndices(toc, spineIndexToActualChapterIndex, maxOf(0, chapters.size - 1))
            }

            if (toc.isEmpty()) {
                toc = chapters.map { chapter ->
                    BookTOCItem(
                        id = "toc-${chapter.index}",
                        title = chapter.title,
                        href = chapter.href,
                        chapterIndex = chapter.index,
                        level = 0
                    )
                }
            }

            // If cover still null, try first extracted chapter image
            if (metadata.coverImageBytes == null) {
                outer@ for (chapter in chapters.take(2)) {
                    for (block in chapter.blocks) {
                        if (block is ContentBlock.Image && block.data.isNotEmpty()) {
                            metadata = metadata.copy(coverImageBytes = block.data)
                            break@outer
                        }
                    }
                }
            }

            // Collect embedded font files (excluding obfuscated fonts)
            val embeddedFontFiles = extractEmbeddedFonts(archive, opf, opfDir, file, fontExtractDir)

            return ParsedBook(
                sourceFile = file,
                metadata = metadata,
                toc = toc,
                chapters = chapters,
                embeddedFontFiles = embeddedFontFiles,
                resources = imageResources
            )
        }
    }

    // MARK: - DRM Detection (`META-INF/encryption.xml` & `META-INF/rights.xml`)

    private fun checkDrmProtection(archive: ZipArchiveHelper) {
        val encBytes = archive.readEntry("META-INF/encryption.xml") ?: return
        val xml = HTMLContentParser.decodeHTMLBytes(encBytes)
        val obfuscationAlgorithms = setOf(
            "http://www.idpf.org/2008/embedding",
            "http://ns.adobe.com/pdf/enc#rc"
        )
        var hasEncryptedData = false
        var hasRealDrmAlgorithm = false
        var hasNonFontEncryptedResource = false

        parseXml(
            xml = sanitizeXMLString(xml),
            onStart = { localTag, attrs ->
                when (localTag) {
                    "encrypteddata" -> hasEncryptedData = true
                    "encryptionmethod" -> {
                        val algo = (attrs["algorithm"] ?: "").trim().lowercase(Locale.ROOT)
                        if (algo.isNotEmpty() && algo !in obfuscationAlgorithms) {
                            hasRealDrmAlgorithm = true
                        }
                    }
                    "cipherreference" -> {
                        val uri = (attrs["uri"] ?: "").trim().lowercase(Locale.ROOT)
                        val isFont = uri.endsWith(".ttf") || uri.endsWith(".otf") || uri.endsWith(".woff") || uri.endsWith(".woff2")
                        if (uri.isNotEmpty() && !isFont) {
                            hasNonFontEncryptedResource = true
                        }
                    }
                }
            }
        )

        if (hasEncryptedData && (hasRealDrmAlgorithm || hasNonFontEncryptedResource)) {
            throw BookEngineError.DrmProtected("检测到 EPUB 加密内容 (META-INF/encryption.xml)")
        }
    }

    private fun extractEmbeddedFonts(
        archive: ZipArchiveHelper,
        opf: OPFPackage,
        opfDir: String,
        sourceFile: File,
        explicitTargetDir: File?
    ): List<File> {
        val fontPaths = mutableListOf<String>()
        for (item in opf.manifestItems) {
            val mt = item.mediaType.lowercase(Locale.ROOT)
            val hr = item.href.lowercase(Locale.ROOT)
            val isFont = mt.contains("font") ||
                hr.endsWith(".ttf") ||
                hr.endsWith(".otf") ||
                hr.endsWith(".woff") ||
                hr.endsWith(".woff2")
            if (isFont) {
                fontPaths.add(resolveRelativePath(opfDir, item.href))
            }
        }
        if (fontPaths.isEmpty()) return emptyList()

        // Skip obfuscated fonts listed in encryption.xml
        val obfuscated = HashSet<String>()
        archive.readEntry("META-INF/encryption.xml")?.let { bytes ->
            val xml = HTMLContentParser.decodeHTMLBytes(bytes)
            parseXml(
                xml = sanitizeXMLString(xml),
                onStart = { localTag, attrs ->
                    if (localTag == "cipherreference") {
                        attrs["uri"]?.trim()?.let { obfuscated.add(ZipArchiveHelper.normalizePath(it).lowercase(Locale.ROOT)) }
                    }
                }
            )
        }
        val clearFonts = fontPaths.filter { it.lowercase(Locale.ROOT) !in obfuscated }
        if (clearFonts.isEmpty()) return emptyList()

        val targetDir = explicitTargetDir ?: run {
            val digest = MessageDigest.getInstance("SHA-1")
                .digest("${sourceFile.absolutePath}:${sourceFile.length()}".toByteArray(StandardCharsets.UTF_8))
                .take(8)
                .joinToString("") { "%02x".format(it) }
            File(System.getProperty("java.io.tmpdir"), "laplace-epub-fonts/$digest")
        }
        return archive.extractSelectedSafely(clearFonts, targetDir)
    }

    // MARK: - Container & OPF Loading

    private fun loadOPF(archive: ZipArchiveHelper): Pair<String, OPFPackage> {
        var opfPath: String? = null

        archive.readEntry("META-INF/container.xml")?.let { containerBytes ->
            val xml = sanitizeXMLString(HTMLContentParser.decodeHTMLBytes(containerBytes))
            parseXml(
                xml = xml,
                onStart = { localTag, attrs ->
                    if (localTag == "rootfile" && opfPath == null) {
                        attrs["full-path"]?.takeIf { it.isNotEmpty() }?.let { opfPath = it }
                    }
                }
            )
        }

        if (opfPath == null) {
            opfPath = archive.entries.firstOrNull { !it.isDirectory && it.path.lowercase(Locale.ROOT).endsWith(".opf") }?.path
        }

        val resolvedOPFPath = opfPath
            ?: throw BookEngineError.CorruptBook("未找到 EPUB 的 OPF 配置文件")
        val opfBytes = archive.readEntry(resolvedOPFPath)
            ?: throw BookEngineError.CorruptBook("未找到 EPUB 的 OPF 配置文件：$resolvedOPFPath")

        val pkg = OPFPackage()
        var inMetadata = false
        var currentMetaProperty: String? = null
        val textBuffer = StringBuilder()

        val parsedOk = parseXml(
            xml = sanitizeXMLString(HTMLContentParser.decodeHTMLBytes(opfBytes)),
            onStart = { localTag, attrs ->
                textBuffer.setLength(0)
                when (localTag) {
                    "metadata" -> inMetadata = true
                    "meta" -> {
                        if (inMetadata) {
                            if (attrs["name"]?.equals("cover", ignoreCase = true) == true) {
                                attrs["content"]?.takeIf { it.isNotEmpty() }?.let { pkg.coverMetaId = it }
                            }
                            currentMetaProperty = attrs["property"]?.lowercase(Locale.ROOT)
                        }
                    }
                    "item" -> {
                        val id = attrs["id"]
                        val href = attrs["href"]
                        if (id != null && href != null) {
                            val mediaType = attrs["media-type"] ?: ""
                            val props = (attrs["properties"] ?: "")
                                .split(Regex("\\s+"))
                                .filter { it.isNotEmpty() }
                                .map { it.lowercase(Locale.ROOT) }
                                .toSet()
                            val item = ManifestItem(id, href, mediaType, props)
                            pkg.manifestById[id] = item
                            pkg.manifestItems.add(item)
                        }
                    }
                    "spine" -> {
                        attrs["toc"]?.takeIf { it.isNotEmpty() }?.let { pkg.spineTocId = it }
                    }
                    "itemref" -> {
                        val idref = attrs["idref"]
                        if (!idref.isNullOrEmpty()) {
                            pkg.allSpineIdRefs.add(idref)
                            if (!attrs["linear"].equals("no", ignoreCase = true)) {
                                pkg.spineIdRefs.add(idref)
                            }
                        }
                    }
                    "reference" -> {
                        if (attrs["type"]?.equals("cover", ignoreCase = true) == true && pkg.guideCoverHref == null) {
                            attrs["href"]?.takeIf { it.isNotEmpty() }?.let { pkg.guideCoverHref = it }
                        }
                    }
                }
            },
            onText = { textBuffer.append(it) },
            onEnd = { localTag ->
                val trimmed = textBuffer.toString().trim()
                if (inMetadata) {
                    when (localTag) {
                        "title" -> if (pkg.title.isEmpty() && trimmed.isNotEmpty()) pkg.title = trimmed
                        "creator" -> if (trimmed.isNotEmpty()) pkg.authors.add(trimmed)
                        "description" -> if (pkg.description.isEmpty() && trimmed.isNotEmpty()) pkg.description = trimmed
                        "language" -> if (pkg.language == null && trimmed.isNotEmpty()) pkg.language = trimmed
                        "meta" -> {
                            if (currentMetaProperty == "dcterms:title" && pkg.title.isEmpty() && trimmed.isNotEmpty()) {
                                pkg.title = trimmed
                            }
                            currentMetaProperty = null
                        }
                        "metadata" -> inMetadata = false
                    }
                }
                textBuffer.setLength(0)
            }
        )

        if (!parsedOk && pkg.manifestItems.isEmpty()) {
            throw BookEngineError.CorruptBook("解析 EPUB OPF XML 失败：$resolvedOPFPath")
        }

        return ZipArchiveHelper.normalizePath(resolvedOPFPath) to pkg
    }

    // MARK: - Cover Image Detection

    private fun extractCoverData(archive: ZipArchiveHelper, opf: OPFPackage, opfDir: String): ByteArray? {
        // 1. EPUB 3 manifest item with properties="cover-image"
        opf.manifestItems.firstOrNull { "cover-image" in it.properties }?.let { item ->
            val path = resolveRelativePath(opfDir, item.href)
            archive.readEntry(path)?.takeIf { it.isNotEmpty() }?.let { return it }
        }

        // 2. EPUB 2 <meta name="cover" content="id"/>
        opf.coverMetaId?.takeIf { it.isNotEmpty() }?.let { coverId ->
            opf.manifestById[coverId]?.let { item ->
                val path = resolveRelativePath(opfDir, item.href)
                val mt = item.mediaType.lowercase(Locale.ROOT)
                if (mt.startsWith("image/")) {
                    archive.readEntry(path)?.takeIf { it.isNotEmpty() }?.let { return it }
                } else if (mt.contains("html")) {
                    archive.readEntry(path)?.let { htmlBytes ->
                        extractFirstImageFromHTML(htmlBytes, path, archive)?.let { return it }
                    }
                }
            }
            val directPath = resolveRelativePath(opfDir, coverId)
            archive.readEntry(directPath)?.takeIf { isLikelyImageData(it) }?.let { return it }
        }

        // 3. Manifest image item whose id or href contains "cover"
        opf.manifestItems.firstOrNull {
            it.mediaType.lowercase(Locale.ROOT).startsWith("image/") &&
                (it.id.lowercase(Locale.ROOT).contains("cover") || it.href.lowercase(Locale.ROOT).contains("cover"))
        }?.let { item ->
            val path = resolveRelativePath(opfDir, item.href)
            archive.readEntry(path)?.takeIf { it.isNotEmpty() }?.let { return it }
        }

        // 4. EPUB 2 <guide><reference type="cover" href="..."/>
        opf.guideCoverHref?.takeIf { it.isNotEmpty() }?.let { guideHref ->
            val guidePath = resolveRelativePath(opfDir, guideHref)
            archive.readEntry(guidePath)?.let { guideBytes ->
                if (isLikelyImageData(guideBytes)) return guideBytes
                extractFirstImageFromHTML(guideBytes, guidePath, archive)?.let { return it }
            }
        }

        // 5. First spine XHTML page if it contains an image
        val firstId = opf.spineIdRefs.firstOrNull() ?: opf.allSpineIdRefs.firstOrNull()
        if (firstId != null) {
            opf.manifestById[firstId]?.let { firstItem ->
                val firstPath = resolveRelativePath(opfDir, firstItem.href)
                archive.readEntry(firstPath)?.let { htmlBytes ->
                    extractFirstImageFromHTML(htmlBytes, firstPath, archive)?.let { return it }
                }
            }
        }

        return null
    }

    private fun extractFirstImageFromHTML(htmlBytes: ByteArray, htmlPath: String, archive: ZipArchiveHelper): ByteArray? {
        val baseDir = directoryPrefix(htmlPath)
        var captured: ByteArray? = null
        HTMLContentParser.parse(bytes = htmlBytes) { src, _ ->
            if (captured != null || src.isEmpty()) return@parse null
            if (src.lowercase(Locale.ROOT).startsWith("data:")) {
                val decoded = decodeDataURI(src)
                if (decoded != null && decoded.isNotEmpty()) {
                    captured = decoded
                    return@parse decoded
                }
            }
            val resolved = resolveRelativePath(baseDir, src)
            archive.readEntry(resolved)?.takeIf { it.isNotEmpty() }?.let {
                captured = it
                return@parse it
            }
            val targetName = resolved.substringAfterLast('/').lowercase(Locale.ROOT)
            archive.entries.firstOrNull {
                !it.isDirectory && it.normalizedPath.substringAfterLast('/').lowercase(Locale.ROOT) == targetName
            }?.let { fallback ->
                archive.readEntry(fallback.path)?.takeIf { it.isNotEmpty() }?.let {
                    captured = it
                    return@parse it
                }
            }
            null
        }
        return captured
    }

    private fun isLikelyImageData(data: ByteArray): Boolean {
        if (data.size < 4) return false
        val b0 = data[0].toInt() and 0xFF
        val b1 = data[1].toInt() and 0xFF
        val b2 = data[2].toInt() and 0xFF
        val b3 = data[3].toInt() and 0xFF
        return (b0 == 0xFF && b1 == 0xD8) ||
            (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) ||
            (b0 == 0x47 && b1 == 0x49 && b2 == 0x46) ||
            (b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46)
    }

    // MARK: - EPUB 3 Nav TOC Parser

    private class MutableTOCNode(
        var id: String = "",
        var title: String = "",
        var href: String = "",
        var chapterIndex: Int = 0,
        var level: Int = 0,
        val children: MutableList<MutableTOCNode> = mutableListOf()
    ) {
        fun freeze(prefix: String, counter: IntArray): BookTOCItem {
            counter[0]++
            val resolvedId = id.ifEmpty { "$prefix-${counter[0]}" }
            return BookTOCItem(
                id = resolvedId,
                title = title,
                href = href,
                chapterIndex = chapterIndex,
                level = level,
                children = children.map { it.freeze(prefix, counter) }
            )
        }
    }

    private fun parseEPUB3Nav(
        archive: ZipArchiveHelper,
        opf: OPFPackage,
        opfDir: String,
        pathToChapterIndex: Map<String, Int>,
        basenameToChapterIndex: Map<String, Int>
    ): List<BookTOCItem> {
        val navItem = opf.manifestItems.firstOrNull { "nav" in it.properties } ?: return emptyList()
        val navPath = resolveRelativePath(opfDir, navItem.href)
        val rawNavBytes = archive.readEntry(navPath) ?: return emptyList()
        val navDir = directoryPrefix(navPath)

        var inTocNav = false
        var navDepth = 0
        var foundTocNav = false
        val rootNodes = mutableListOf<MutableTOCNode>()
        val stack = ArrayList<MutableTOCNode>()
        var inAnchor = false
        var inStandaloneSpan = false
        val anchorBuffer = StringBuilder()
        var currentHref = ""
        var rootItems: List<BookTOCItem> = emptyList()

        parseXml(
            xml = sanitizeXMLString(HTMLContentParser.decodeHTMLBytes(rawNavBytes)),
            onStart = { local, attrs ->
                if (local == "nav") {
                    if (!foundTocNav) {
                        val epubType = (attrs["epub:type"] ?: attrs["type"] ?: "").lowercase(Locale.ROOT)
                        val role = (attrs["role"] ?: "").lowercase(Locale.ROOT)
                        if (epubType.contains("toc") || role == "doc-toc") {
                            inTocNav = true
                            foundTocNav = true
                            navDepth = 1
                        }
                    } else if (inTocNav) {
                        navDepth++
                    }
                    return@parseXml
                }
                if (!inTocNav) return@parseXml

                when (local) {
                    "li" -> {
                        val node = MutableTOCNode(level = stack.size)
                        if (stack.isNotEmpty()) stack.last().children.add(node) else rootNodes.add(node)
                        stack.add(node)
                    }
                    "a" -> if (stack.isNotEmpty()) {
                        inAnchor = true
                        inStandaloneSpan = false
                        anchorBuffer.setLength(0)
                        currentHref = attrs["href"] ?: ""
                    }
                    "span" -> if (stack.isNotEmpty() && !inAnchor && stack.last().title.isEmpty()) {
                        inStandaloneSpan = true
                        anchorBuffer.setLength(0)
                        currentHref = ""
                    }
                }
            },
            onText = { text ->
                if (inTocNav && (inAnchor || inStandaloneSpan)) {
                    anchorBuffer.append(text)
                }
            },
            onEnd = { local ->
                if (local == "nav" && inTocNav) {
                    navDepth--
                    if (navDepth <= 0) {
                        inTocNav = false
                        val counter = intArrayOf(0)
                        rootItems = rootNodes
                            .filter { it.title.isNotEmpty() || it.children.isNotEmpty() }
                            .map { it.freeze("nav", counter) }
                    }
                    return@parseXml
                }
                if (!inTocNav) return@parseXml

                if ((local == "a" && inAnchor) || (local == "span" && inStandaloneSpan)) {
                    if (local == "a") inAnchor = false
                    if (local == "span") inStandaloneSpan = false
                    val node = stack.lastOrNull()
                    if (node != null && node.title.isEmpty()) {
                        node.title = WHITESPACE_COLLAPSE_REGEX.replace(anchorBuffer.toString(), " ").trim()
                        val resolved = resolveRelativePath(navDir, currentHref)
                        node.href = resolved
                        node.chapterIndex = lookupChapterIndex(resolved, pathToChapterIndex, basenameToChapterIndex)
                    }
                    anchorBuffer.setLength(0)
                } else if (local == "li") {
                    if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                }
            }
        )

        return rootItems
    }

    // MARK: - EPUB 2 NCX TOC Parser

    private fun parseNCX(
        archive: ZipArchiveHelper,
        opf: OPFPackage,
        opfDir: String,
        pathToChapterIndex: Map<String, Int>,
        basenameToChapterIndex: Map<String, Int>
    ): List<BookTOCItem> {
        val ncxItem = opf.spineTocId?.let { opf.manifestById[it] }
            ?: opf.manifestItems.firstOrNull {
                it.mediaType.equals("application/x-dtbncx+xml", ignoreCase = true) ||
                    it.href.lowercase(Locale.ROOT).endsWith(".ncx")
            }
            ?: return emptyList()

        val ncxPath = resolveRelativePath(opfDir, ncxItem.href)
        val rawNCXBytes = archive.readEntry(ncxPath) ?: return emptyList()
        val ncxDir = directoryPrefix(ncxPath)

        val rootPoints = mutableListOf<MutableTOCNode>()
        val stack = ArrayList<MutableTOCNode>()
        var inText = false
        val textBuffer = StringBuilder()
        var rootItems: List<BookTOCItem> = emptyList()

        parseXml(
            xml = sanitizeXMLString(HTMLContentParser.decodeHTMLBytes(rawNCXBytes)),
            onStart = { local, attrs ->
                when (local) {
                    "navpoint" -> {
                        val point = MutableTOCNode(id = attrs["id"] ?: "", level = stack.size)
                        if (stack.isNotEmpty()) stack.last().children.add(point) else rootPoints.add(point)
                        stack.add(point)
                    }
                    "text" -> if (stack.isNotEmpty()) {
                        inText = true
                        textBuffer.setLength(0)
                    }
                    "content" -> {
                        val current = stack.lastOrNull()
                        val src = attrs["src"]
                        if (current != null && src != null) {
                            val resolved = resolveRelativePath(ncxDir, src)
                            current.href = resolved
                            current.chapterIndex = lookupChapterIndex(resolved, pathToChapterIndex, basenameToChapterIndex)
                        }
                    }
                }
            },
            onText = { if (inText) textBuffer.append(it) },
            onEnd = { local ->
                when (local) {
                    "text" -> {
                        val current = stack.lastOrNull()
                        if (inText && current != null && current.title.isEmpty()) {
                            current.title = WHITESPACE_COLLAPSE_REGEX.replace(textBuffer.toString(), " ").trim()
                        }
                        inText = false
                        textBuffer.setLength(0)
                    }
                    "navpoint" -> if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                    "navmap" -> {
                        val counter = intArrayOf(0)
                        rootItems = rootPoints.map { it.freeze("ncx", counter) }
                    }
                }
            }
        )

        if (rootItems.isEmpty() && rootPoints.isNotEmpty()) {
            val counter = intArrayOf(0)
            rootItems = rootPoints.map { it.freeze("ncx", counter) }
        }
        return rootItems
    }

    private fun lookupChapterIndex(
        resolvedPath: String,
        pathToChapterIndex: Map<String, Int>,
        basenameToChapterIndex: Map<String, Int>
    ): Int {
        pathToChapterIndex[resolvedPath.lowercase(Locale.ROOT)]?.let { return it }
        val base = resolvedPath.substringAfterLast('/').lowercase(Locale.ROOT)
        basenameToChapterIndex[base]?.let { return it }
        return 0
    }

    private fun remapTOCIndices(
        items: List<BookTOCItem>,
        mapping: Map<Int, Int>,
        maxIndex: Int
    ): List<BookTOCItem> = items.map { item ->
        val mapped = mapping[item.chapterIndex] ?: min(item.chapterIndex, maxIndex)
        item.copy(
            chapterIndex = mapped,
            children = remapTOCIndices(item.children, mapping, maxIndex)
        )
    }

    // MARK: - Path, XML, & URI Helpers

    internal fun directoryPrefix(path: String): String = ZipArchiveHelper.directoryPrefix(path)

    internal fun resolveRelativePath(baseDir: String, href: String): String {
        val hashIdx = href.indexOf('#')
        val withoutFragment = if (hashIdx >= 0) href.substring(0, hashIdx) else href
        val decoded = ZipArchiveHelper.safePercentDecode(withoutFragment)
        return if (decoded.startsWith("/") || baseDir.isEmpty()) {
            ZipArchiveHelper.normalizePath(decoded)
        } else {
            ZipArchiveHelper.normalizePath("$baseDir/$decoded")
        }
    }

    private fun decodeDataURI(uri: String): ByteArray? {
        val comma = uri.indexOf(',')
        if (comma < 0) return null
        val meta = uri.substring(0, comma).lowercase(Locale.ROOT)
        val payload = uri.substring(comma + 1)
        return if (meta.contains(";base64")) {
            runCatching { Base64.getMimeDecoder().decode(payload) }.getOrNull()
        } else {
            ZipArchiveHelper.safePercentDecode(payload).toByteArray(StandardCharsets.UTF_8)
        }
    }

    private fun sanitizeXMLString(raw: String): String {
        val utf8Decl = XML_ENCODING_REGEX.replace(raw) { m -> "${m.groupValues[1]}UTF-8${m.groupValues[2]}" }
        return HTMLContentParser.sanitizeXHTMLForXMLParser(utf8Decl)
    }

    private fun stripHTMLTags(input: String): String {
        if (!input.contains('<')) return HTMLContentParser.decodeHTMLEntities(input)
        val stripped = HTML_TAG_REGEX.replace(input, " ")
        return WHITESPACE_COLLAPSE_REGEX.replace(HTMLContentParser.decodeHTMLEntities(stripped), " ")
    }

    /**
     * Unified XXE-safe XML parser using [XmlPullParser] on Android with automatic [SAXParserFactory] fallback
     * (ensuring 100% identical behavior in both Android runtime and pure JVM unit tests).
     */
    internal fun parseXml(
        xml: String,
        onStart: (localTag: String, attrs: Map<String, String>) -> Unit = { _, _ -> },
        onText: (text: String) -> Unit = {},
        onEnd: (localTag: String) -> Unit = {}
    ): Boolean {
        // 1. Try XmlPullParser first
        val pullOk = runCatching {
            val factory = XmlPullParserFactory.newInstance()
            factory.isNamespaceAware = false
            val parser = factory.newPullParser()
            runCatching { parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
            parser.setInput(StringReader(xml))

            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        val rawName = parser.name ?: ""
                        val local = rawName.substringAfterLast(':').lowercase(Locale.ROOT)
                        val count = parser.attributeCount
                        val attrs = LinkedHashMap<String, String>(count)
                        for (i in 0 until count) {
                            val k = parser.getAttributeName(i)?.lowercase(Locale.ROOT) ?: continue
                            attrs[k] = parser.getAttributeValue(i) ?: ""
                        }
                        onStart(local, attrs)
                    }
                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                        parser.text?.takeIf { it.isNotEmpty() }?.let(onText)
                    }
                    XmlPullParser.END_TAG -> {
                        val rawName = parser.name ?: ""
                        val local = rawName.substringAfterLast(':').lowercase(Locale.ROOT)
                        onEnd(local)
                    }
                }
                eventType = parser.next()
            }
            true
        }.getOrDefault(false)

        if (pullOk) return true

        // 2. SAXParserFactory fallback (built into both JDK 17 and Android API 26+)
        return runCatching {
            val saxFactory = SAXParserFactory.newInstance()
            saxFactory.isNamespaceAware = false
            runCatching { saxFactory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { saxFactory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { saxFactory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            val saxParser = saxFactory.newSAXParser()
            saxParser.parse(
                InputSource(StringReader(xml)),
                object : DefaultHandler() {
                    override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                        val rawName = qName ?: localName ?: ""
                        val local = rawName.substringAfterLast(':').lowercase(Locale.ROOT)
                        val attrs = LinkedHashMap<String, String>()
                        if (attributes != null) {
                            for (i in 0 until attributes.length) {
                                val k = attributes.getQName(i)?.lowercase(Locale.ROOT) ?: continue
                                attrs[k] = attributes.getValue(i) ?: ""
                            }
                        }
                        onStart(local, attrs)
                    }

                    override fun characters(ch: CharArray?, start: Int, length: Int) {
                        if (ch != null && length > 0) {
                            onText(String(ch, start, length))
                        }
                    }

                    override fun endElement(uri: String?, localName: String?, qName: String?) {
                        val rawName = qName ?: localName ?: ""
                        val local = rawName.substringAfterLast(':').lowercase(Locale.ROOT)
                        onEnd(local)
                    }
                }
            )
            true
        }.getOrDefault(false)
    }

    private val XML_ENCODING_REGEX = Regex("""(<\?xml[^>]*encoding\s*=\s*['"])[^'"]+(['"])""", RegexOption.IGNORE_CASE)
    private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
    private val WHITESPACE_COLLAPSE_REGEX = Regex("""\s+""")
}
