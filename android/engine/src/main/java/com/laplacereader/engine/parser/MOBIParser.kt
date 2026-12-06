package com.laplacereader.engine.parser

import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookMetadata
import com.laplacereader.engine.model.BookChapter
import com.laplacereader.engine.model.BookEngineError
import com.laplacereader.engine.model.BookTOCItem
import com.laplacereader.engine.model.ContentBlock
import com.laplacereader.engine.model.ParsedBook
import com.laplacereader.engine.model.TextRun
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Pure-Kotlin PalmDB + PalmDOC LZ77 + HUFF/CDIC + MOBI/EXTH + KF8/AZW3 (`FDST`/`FRAG`/`SKEL`/`INDX`) parser.
 * Supports `.mobi`, `.prc`, `.azw`, and `.azw3` with zero external libraries and zero WebView execution.
 */
object MOBIParser {

    private val MAGIC_MOBI = "MOBI".toByteArray(StandardCharsets.US_ASCII)
    private val MAGIC_EXTH = "EXTH".toByteArray(StandardCharsets.US_ASCII)
    private val MAGIC_BOUNDARY = "BOUNDARY".toByteArray(StandardCharsets.US_ASCII)
    private val MAGIC_HUFF = "HUFF".toByteArray(StandardCharsets.US_ASCII)
    private val MAGIC_CDIC = "CDIC".toByteArray(StandardCharsets.US_ASCII)
    private val MAGIC_FDST = "FDST".toByteArray(StandardCharsets.US_ASCII)
    private val MAGIC_INDX = "INDX".toByteArray(StandardCharsets.US_ASCII)
    private val MAGIC_IDXT = "IDXT".toByteArray(StandardCharsets.US_ASCII)
    private val MAGIC_TAGX = "TAGX".toByteArray(StandardCharsets.US_ASCII)

    private val STYLE_BLOCK_REGEX = Regex("""<style\b[^>]*>([\s\S]*?)</style>""", RegexOption.IGNORE_CASE)
    private val HTML_TAG_STRIP_REGEX = Regex("""<[^>]+>""")
    private val PAGEBREAK_REGEX = Regex("""<mbp:pagebreak\b[^>]*/?>""", RegexOption.IGNORE_CASE)
    private val HEADING_SPLIT_REGEX = Regex("""(?=<h[12]\b[^>]*>)""", RegexOption.IGNORE_CASE)

    // MARK: - Internal Structures

    private data class PDBFile(
        val name: String,
        val records: List<ByteArray>
    )

    private data class MOBIHeader(
        val headerRecordIndex: Int,
        val compression: Int,
        val textLength: Long,
        val textRecordCount: Int,
        val encryptionType: Int,
        val charset: Charset,
        val encodingCode: Long,
        val mobiVersion: Long,
        val fullName: String,
        val firstImageIndex: Int,
        val huffRecordOffset: Int,
        val huffRecordCount: Int,
        val extraDataFlags: Int,
        val fdstOffset: Int?,
        val fdstCount: Int,
        val ncxIndex: Int?,
        val fragIndex: Int?,
        val skelIndex: Int?,
        val exthTitle: String?,
        val exthAuthors: List<String>,
        val exthDescription: String?,
        val exthLanguage: String?,
        val coverOffset: Int?,
        val thumbOffset: Int?,
        val kf8BoundaryOffset: Int?
    )

    private data class ExtractedStream(
        val html: String,
        val cssFlows: List<String>,
        val kf8Parts: List<String> = emptyList()
    )

    private data class FragSlice(
        val insertPos: Int,
        val start: Int,
        val len: Int
    )

    // MARK: - Public Entry Points

    fun extractMetadata(file: File): BookMetadata {
        if (!file.exists()) {
            throw BookEngineError.FileNotFound(file.absolutePath)
        }
        val data = readFileBytes(file)
        val pdb = parsePDB(data)
        val (primary, kf8) = parseHeaderCandidates(pdb)
        return buildMetadata(pdb = pdb, header = kf8 ?: primary, fallbackHeader = primary, file = file)
    }

    fun open(file: File): ParsedBook {
        if (!file.exists()) {
            throw BookEngineError.FileNotFound(file.absolutePath)
        }
        val data = readFileBytes(file)
        val pdb = parsePDB(data)
        val (primary, kf8Candidate) = parseHeaderCandidates(pdb)
        val headerForMeta = kf8Candidate ?: primary

        if (primary.encryptionType != 0 && (kf8Candidate?.encryptionType ?: primary.encryptionType) != 0) {
            throw BookEngineError.DrmProtected("不支持的 MOBI/AZW3 加密类型（${primary.encryptionType}）")
        }

        val metadata = buildMetadata(pdb = pdb, header = headerForMeta, fallbackHeader = primary, file = file)

        // Prefer KF8 when available and unencrypted (richer CSS flows & SKEL/FRAG), else fall back to MOBI6
        val activeHeader: MOBIHeader
        val extractedStream: ExtractedStream
        val kf8Stream = if (kf8Candidate != null && kf8Candidate.encryptionType == 0) {
            runCatching { extractTextAndCSSFlows(pdb, kf8Candidate) }.getOrNull()
        } else {
            null
        }

        if (kf8Candidate != null && kf8Stream != null &&
            (kf8Stream.kf8Parts.isNotEmpty() || kf8Stream.html.trim().isNotEmpty())
        ) {
            activeHeader = kf8Candidate
            extractedStream = kf8Stream
        } else {
            if (primary.encryptionType != 0) {
                throw BookEngineError.DrmProtected("不支持的 MOBI/AZW3 加密类型（${primary.encryptionType}）")
            }
            activeHeader = primary
            extractedStream = extractTextAndCSSFlows(pdb, primary)
        }

        val fullHtml = extractedStream.html
        val sharedCss = extractedStream.cssFlows + extractTopLevelStyleBlocks(fullHtml)
        val effectiveFirstImageIndex = if (activeHeader.firstImageIndex in 1 until pdb.records.size) {
            activeHeader.firstImageIndex
        } else {
            primary.firstImageIndex
        }

        // Extract image records indexed 1-based for <img recindex="N"> AND KF8 `kindle:embed:XXXX` (base32)
        val imageResources = LinkedHashMap<String, ByteArray>()
        fun resolveMobiImage(src: String, attrs: Map<String, String>): ByteArray? {
            var oneBasedIndex: Int? = null

            val recAttr = attrs["recindex"]
                ?: attrs["mediarecindex"]
                ?: attrs.entries.firstOrNull {
                    it.key.equals("recindex", ignoreCase = true) ||
                        it.key.equals("mediarecindex", ignoreCase = true)
                }?.value
            val lowerSrc = src.lowercase(Locale.ROOT)

            if (recAttr != null) {
                recAttr.trim().toIntOrNull()?.takeIf { it >= 1 }?.let { oneBasedIndex = it }
            } else if (lowerSrc.startsWith("recindex:")) {
                src.substring("recindex:".length).trim().toIntOrNull()?.takeIf { it >= 1 }?.let { oneBasedIndex = it }
            } else if (lowerSrc.startsWith("kindle:embed:")) {
                val afterPrefix = src.substring("kindle:embed:".length)
                val token = afterPrefix.substringBefore('?').trim()
                decodeKindleBase32(token)?.takeIf { it >= 1 }?.let { oneBasedIndex = it }
            }

            val oneBased = oneBasedIndex ?: return null
            val recIdx = effectiveFirstImageIndex + oneBased - 1
            if (recIdx in pdb.records.indices) {
                val imgBytes = pdb.records[recIdx]
                if (isImageData(imgBytes)) {
                    imageResources["recindex:$oneBased"] = imgBytes
                    return imgBytes
                }
            }
            return null
        }

        // Optional NCX TOC labels extracted from INDX/CNCX records
        val ncxTitles = parseNcxTitles(pdb, activeHeader)

        // Use assembled KF8 SKEL/FRAG parts when available, otherwise split MOBI HTML on pagebreaks/headings
        val rawSegments = if (extractedStream.kf8Parts.isNotEmpty()) {
            extractedStream.kf8Parts
        } else {
            splitMobiHtmlIntoChapters(fullHtml)
        }

        val chapters = mutableListOf<BookChapter>()
        val toc = mutableListOf<BookTOCItem>()

        for (htmlSegment in rawSegments) {
            val parsed = HTMLContentParser.parse(
                html = htmlSegment,
                externalCSS = sharedCss,
                imageResolver = { src, attrs -> resolveMobiImage(src, attrs) }
            )
            if (parsed.blocks.isEmpty()) continue

            val headingTitle = parsed.blocks.firstNotNullOfOrNull { block ->
                (block as? ContentBlock.Heading)?.text?.takeIf { it.isNotEmpty() }
            }

            val chapterIndex = chapters.size
            val ncxFallbackTitle = ncxTitles.getOrNull(chapterIndex)?.takeIf { it.isNotEmpty() }
            val title = headingTitle
                ?: parsed.title?.takeIf { it.isNotEmpty() }
                ?: ncxFallbackTitle
                ?: if (chapterIndex == 0) metadata.title else "第 ${chapterIndex + 1} 章"
            val href = "mobi-chapter-$chapterIndex"

            chapters.add(
                BookChapter(
                    id = href,
                    index = chapterIndex,
                    title = title,
                    href = href,
                    plainText = parsed.plainText,
                    blocks = parsed.blocks,
                    footnotes = parsed.footnotes,
                    blockStyles = parsed.blockStyles,
                    anchorBlockIndices = parsed.anchorBlockIndices
                )
            )
            toc.add(
                BookTOCItem(
                    id = "mobi-toc-$chapterIndex",
                    title = title,
                    href = href,
                    chapterIndex = chapterIndex,
                    level = 0
                )
            )
        }

        if (chapters.isEmpty()) {
            val fallbackParsed = HTMLContentParser.parse(
                html = fullHtml,
                externalCSS = sharedCss,
                imageResolver = { src, attrs -> resolveMobiImage(src, attrs) }
            )
            val blocks = fallbackParsed.blocks.ifEmpty {
                listOf(ContentBlock.Paragraph(listOf(TextRun(fullHtml.trim()))))
            }
            val chapter = BookChapter.create(
                id = "mobi-chapter-0",
                index = 0,
                title = metadata.title,
                href = "mobi-chapter-0",
                blocks = blocks,
                footnotes = fallbackParsed.footnotes,
                blockStyles = fallbackParsed.blockStyles,
                anchorBlockIndices = fallbackParsed.anchorBlockIndices
            )
            chapters.add(chapter)
            toc.add(
                BookTOCItem(
                    id = "mobi-toc-0",
                    title = metadata.title,
                    href = chapter.href,
                    chapterIndex = 0,
                    level = 0
                )
            )
        }

        return ParsedBook(
            sourceFile = file,
            metadata = metadata,
            toc = toc,
            chapters = chapters,
            resources = imageResources
        )
    }

    // MARK: - Text, FDST, and KF8 SKEL/FRAG Extraction

    private fun extractTextAndCSSFlows(pdb: PDBFile, header: MOBIHeader): ExtractedStream {
        val huffDecoder = if (header.compression == 17480) {
            val huffBase = if (header.huffRecordOffset in pdb.records.indices &&
                startsWithMagic(pdb.records[header.huffRecordOffset], MAGIC_HUFF)
            ) {
                header.huffRecordOffset
            } else {
                header.headerRecordIndex + header.huffRecordOffset
            }
            HuffCDICDecoder(pdb, huffBase, header.huffRecordCount)
        } else {
            null
        }

        val initialCap = if (header.textLength in 1L..(128L * 1024L * 1024L)) {
            header.textLength.toInt()
        } else {
            4096
        }
        val rawTextOut = ByteArrayOutputStream(initialCap)

        val firstTextRec = header.headerRecordIndex + 1
        val lastTextRec = minOf(pdb.records.lastIndex, firstTextRec + header.textRecordCount - 1)

        if (firstTextRec <= lastTextRec) {
            for (recIdx in firstTextRec..lastTextRec) {
                val record = pdb.records[recIdx]
                val trimmed = stripTrailingDataEntries(record, header.extraDataFlags)
                val decompressed = when (header.compression) {
                    1 -> trimmed
                    2 -> decompressPalmDOC(trimmed)
                    17480 -> huffDecoder?.decompress(trimmed) ?: ByteArray(0)
                    else -> throw BookEngineError.CorruptBook("不支持的 MOBI 压缩方式（${header.compression}）")
                }
                if (decompressed.isNotEmpty()) {
                    rawTextOut.write(decompressed)
                }
            }
        }

        val rawTextBytes = rawTextOut.toByteArray()

        // For KF8/AZW3: split FDST flows so Flow 0 is HTML and Flows 1..N extract CSS cleanly
        if (header.mobiVersion >= 8L && header.fdstOffset != null && header.fdstOffset > 0) {
            val candidateIndices = listOf(header.headerRecordIndex + header.fdstOffset, header.fdstOffset).distinct()
            for (fdstRecIdx in candidateIndices) {
                if (fdstRecIdx !in pdb.records.indices) continue
                val fdst = pdb.records[fdstRecIdx]
                if (fdst.size >= 12 && startsWithMagic(fdst, MAGIC_FDST)) {
                    val tableOffset = readUInt32BE(fdst, 4).toInt()
                    val flowCount = readUInt32BE(fdst, 8).toInt()
                    if (flowCount >= 1 && tableOffset >= 12 && tableOffset + flowCount * 8 <= fdst.size) {
                        val flows = ArrayList<ByteArray>(flowCount)
                        for (f in 0 until flowCount) {
                            val start = readUInt32BE(fdst, tableOffset + f * 8).toInt()
                            val end = readUInt32BE(fdst, tableOffset + f * 8 + 4).toInt()
                            if (start in 0..end && end <= rawTextBytes.size) {
                                flows.add(rawTextBytes.copyOfRange(start, end))
                            }
                        }
                        val mainFlow = flows.firstOrNull()
                        if (mainFlow != null && mainFlow.isNotEmpty()) {
                            val cssFlows = mutableListOf<String>()
                            for (i in 1 until flows.size) {
                                val text = decodeMobiTextBytes(flows[i], header.charset, header.encodingCode).trim()
                                if (text.isNotEmpty() && !text.startsWith("<") &&
                                    text.contains('{') && text.contains(':') && text.contains('}')
                                ) {
                                    cssFlows.add(text)
                                }
                            }
                            val assembledParts = assembleKf8SkelFragParts(pdb, header, mainFlow)
                            val mainHtml = if (assembledParts.isNotEmpty()) {
                                assembledParts.joinToString("\n")
                            } else {
                                decodeMobiTextBytes(mainFlow, header.charset, header.encodingCode)
                            }
                            return ExtractedStream(
                                html = mainHtml,
                                cssFlows = cssFlows,
                                kf8Parts = assembledParts
                            )
                        }
                    }
                    break
                }
            }
        }

        val html = decodeMobiTextBytes(rawTextBytes, header.charset, header.encodingCode)
        return ExtractedStream(html = html, cssFlows = emptyList())
    }

    /**
     * Reassembles KF8 HTML skeleton parts with their FRAG chunks using the SKEL & FRAG INDX tables.
     * Returns an empty list on any missing or malformed table so the caller falls back cleanly to raw Flow 0.
     */
    private fun assembleKf8SkelFragParts(pdb: PDBFile, header: MOBIHeader, flow0: ByteArray): List<String> {
        val skelRel = header.skelIndex ?: return emptyList()
        val fragRel = header.fragIndex ?: return emptyList()
        if (skelRel <= 0 || fragRel <= 0) return emptyList()

        return runCatching {
            val skelIndx = parseIndxTable(pdb, header.headerRecordIndex, skelRel, header.charset) ?: return emptyList()
            val fragIndx = parseIndxTable(pdb, header.headerRecordIndex, fragRel, header.charset) ?: return emptyList()
            if (skelIndx.entries.isEmpty()) return emptyList()

            val parts = mutableListOf<String>()
            var fragCursor = 0
            var totalAssembledBytes = 0

            for (skelEntry in skelIndx.entries) {
                val chunkCount = skelEntry.tags[1]?.firstOrNull()?.toInt() ?: 0
                val geom = skelEntry.tags[6] ?: continue
                if (geom.size < 2) continue
                val skelStart = geom[0].toInt()
                val skelLen = geom[1].toInt()
                if (skelStart < 0 || skelLen < 0 || skelStart + skelLen > flow0.size) continue

                val slices = mutableListOf<FragSlice>()
                val fragBase = skelStart + skelLen
                for (c in 0 until chunkCount) {
                    if (fragCursor >= fragIndx.entries.size) break
                    val fe = fragIndx.entries[fragCursor++]
                    val insertPos = fe.label.trim().toIntOrNull() ?: continue
                    if (insertPos < skelStart || insertPos > skelStart + skelLen) continue
                    val fGeom = fe.tags[6] ?: continue
                    if (fGeom.size < 2) continue
                    val fOff = fGeom[0].toInt()
                    val fLen = fGeom[1].toInt()
                    val fStart = fragBase + fOff
                    if (fOff >= 0 && fLen >= 0 && fStart >= 0 && fStart + fLen <= flow0.size) {
                        slices.add(FragSlice(insertPos = insertPos, start = fStart, len = fLen))
                    }
                }

                val assembled = ByteArrayOutputStream(skelLen + slices.sumOf { it.len })
                var cursor = 0
                for (slice in slices.sortedBy { it.insertPos }) {
                    val rel = (slice.insertPos - skelStart).coerceIn(cursor, skelLen)
                    if (rel > cursor) {
                        assembled.write(flow0, skelStart + cursor, rel - cursor)
                    }
                    if (slice.len > 0) {
                        assembled.write(flow0, slice.start, slice.len)
                    }
                    cursor = rel
                }
                if (cursor < skelLen) {
                    assembled.write(flow0, skelStart + cursor, skelLen - cursor)
                }

                val partBytes = assembled.toByteArray()
                totalAssembledBytes += partBytes.size
                val partHtml = decodeMobiTextBytes(partBytes, header.charset, header.encodingCode)
                if (partHtml.trim().isNotEmpty()) {
                    parts.add(partHtml)
                }
            }
            // Safety guard: ensure SKEL/FRAG reassembly preserved the majority of Flow 0 content
            if (parts.isEmpty() || totalAssembledBytes < flow0.size / 2) {
                emptyList()
            } else {
                parts
            }
        }.getOrDefault(emptyList())
    }

    private fun parseNcxTitles(pdb: PDBFile, header: MOBIHeader): List<String> {
        val ncxRel = header.ncxIndex ?: return emptyList()
        if (ncxRel <= 0) return emptyList()
        return runCatching {
            val ncx = parseIndxTable(pdb, header.headerRecordIndex, ncxRel, header.charset) ?: return emptyList()
            ncx.entries.mapNotNull { entry ->
                val labelOff = entry.tags[3]?.firstOrNull()?.toInt() ?: return@mapNotNull null
                ncx.cncxStrings[labelOff]?.trim()?.takeIf { it.isNotEmpty() }
            }
        }.getOrDefault(emptyList())
    }

    // MARK: - INDX / TAGX / IDXT / CNCX Table Parser

    private data class TagxDef(
        val tag: Int,
        val numValues: Int,
        val bitmask: Int,
        val endFlag: Int
    )

    private data class IndxEntry(
        val label: String,
        val tags: Map<Int, List<Long>>
    )

    private data class ParsedIndxTable(
        val entries: List<IndxEntry>,
        val cncxStrings: Map<Int, String>
    )

    private fun parseIndxTable(
        pdb: PDBFile,
        headerRecordIndex: Int,
        relOffset: Int,
        charset: Charset
    ): ParsedIndxTable? {
        val candidates = listOf(headerRecordIndex + relOffset, relOffset).distinct()
        val metaRecIdx = candidates.firstOrNull { idx ->
            idx in pdb.records.indices &&
                pdb.records[idx].size >= 56 &&
                startsWithMagic(pdb.records[idx], MAGIC_INDX)
        } ?: return null

        val meta = pdb.records[metaRecIdx]
        val headerLen = readUInt32BE(meta, 4).toInt()
        val childCount = readUInt32BE(meta, 24).toInt()
        val cncxCount = readUInt32BE(meta, 52).toInt()
        if (childCount <= 0 || metaRecIdx + childCount >= pdb.records.size) return null

        // Parse TAGX definition right after INDX header
        var controlByteCount = 0
        val tagDefs = mutableListOf<TagxDef>()
        if (headerLen >= 56 && headerLen + 12 <= meta.size && matchesMagicAt(meta, headerLen, MAGIC_TAGX)) {
            val tagxLen = readUInt32BE(meta, headerLen + 4).toInt()
            controlByteCount = readUInt32BE(meta, headerLen + 8).toInt()
            val tagxEnd = minOf(meta.size, headerLen + tagxLen)
            var p = headerLen + 12
            while (p + 4 <= tagxEnd) {
                tagDefs.add(
                    TagxDef(
                        tag = meta[p].toInt() and 0xFF,
                        numValues = meta[p + 1].toInt() and 0xFF,
                        bitmask = meta[p + 2].toInt() and 0xFF,
                        endFlag = meta[p + 3].toInt() and 0xFF
                    )
                )
                p += 4
            }
        }

        // Parse CNCX string records if present
        val cncxStrings = LinkedHashMap<Int, String>()
        val cncxStartIdx = metaRecIdx + 1 + childCount
        if (cncxCount > 0 && cncxStartIdx < pdb.records.size) {
            val safeCncxCount = minOf(cncxCount, pdb.records.size - cncxStartIdx)
            for (c in 0 until safeCncxCount) {
                val rec = pdb.records[cncxStartIdx + c]
                var pos = 0
                while (pos < rec.size) {
                    val key = c * 0x10000 + pos
                    val (strLen, consumed) = readForwardVWI(rec, pos, rec.size)
                    if (consumed <= 0 || strLen < 0L) break
                    val strStart = pos + consumed
                    val strEnd = strStart + strLen.toInt()
                    if (strEnd > rec.size) break
                    cncxStrings[key] = decodeMobiTextBytes(rec.copyOfRange(strStart, strEnd), charset, 65001L)
                    pos = strEnd
                }
            }
        }

        // Parse child data INDX records
        val allEntries = mutableListOf<IndxEntry>()
        for (i in 1..childCount) {
            val recIdx = metaRecIdx + i
            if (recIdx !in pdb.records.indices) break
            val rec = pdb.records[recIdx]
            if (rec.size < 28 || !startsWithMagic(rec, MAGIC_INDX)) continue

            val idxtStart = readUInt32BE(rec, 20).toInt()
            val entryCount = readUInt32BE(rec, 24).toInt()
            if (entryCount <= 0 || idxtStart < 28 || idxtStart + 4 + entryCount * 2 > rec.size) continue
            if (!matchesMagicAt(rec, idxtStart, MAGIC_IDXT)) continue

            val offsets = IntArray(entryCount)
            for (e in 0 until entryCount) {
                offsets[e] = readUInt16BE(rec, idxtStart + 4 + e * 2)
            }

            for (e in 0 until entryCount) {
                val entryStart = offsets[e]
                val entryEnd = if (e + 1 < entryCount) offsets[e + 1] else idxtStart
                if (entryStart < 0 || entryStart >= entryEnd || entryEnd > rec.size) continue

                val labelLen = rec[entryStart].toInt() and 0xFF
                val labelStart = entryStart + 1
                val labelEnd = labelStart + labelLen
                if (labelEnd > entryEnd) continue

                val label = String(rec, labelStart, labelLen, StandardCharsets.UTF_8)
                val tags = decodeTagxValues(rec, labelEnd, entryEnd, controlByteCount, tagDefs)
                allEntries.add(IndxEntry(label = label, tags = tags))
            }
        }

        return ParsedIndxTable(entries = allEntries, cncxStrings = cncxStrings)
    }

    private fun decodeTagxValues(
        rec: ByteArray,
        payloadStart: Int,
        payloadEnd: Int,
        controlByteCount: Int,
        tagDefs: List<TagxDef>
    ): Map<Int, List<Long>> {
        if (controlByteCount <= 0 || tagDefs.isEmpty() || payloadStart + controlByteCount > payloadEnd) {
            return emptyMap()
        }
        val controlBytes = IntArray(controlByteCount) { i -> rec[payloadStart + i].toInt() and 0xFF }
        var pos = payloadStart + controlByteCount
        val result = LinkedHashMap<Int, MutableList<Long>>()

        var ctrlIdx = 0
        for (def in tagDefs) {
            if (def.endFlag == 1) {
                ctrlIdx++
                continue
            }
            if (ctrlIdx >= controlByteCount) break
            val bits = controlBytes[ctrlIdx] and def.bitmask
            if (bits == 0) continue

            val tz = Integer.numberOfTrailingZeros(def.bitmask)
            val shifted = bits ushr tz
            val values = result.getOrPut(def.tag) { mutableListOf() }

            if (bits == def.bitmask && Integer.bitCount(def.bitmask) > 1) {
                val (byteLen, consumed) = readForwardVWI(rec, pos, payloadEnd)
                if (consumed <= 0) break
                pos += consumed
                val limit = minOf(payloadEnd, pos + byteLen.toInt())
                while (pos < limit) {
                    val (v, c) = readForwardVWI(rec, pos, limit)
                    if (c <= 0) break
                    values.add(v)
                    pos += c
                }
            } else {
                val count = if (bits == def.bitmask) 1 else shifted
                val totalReads = count * def.numValues
                for (r in 0 until totalReads) {
                    if (pos >= payloadEnd) break
                    val (v, c) = readForwardVWI(rec, pos, payloadEnd)
                    if (c <= 0) break
                    values.add(v)
                    pos += c
                }
            }
        }
        return result
    }

    private fun readForwardVWI(data: ByteArray, start: Int, end: Int): Pair<Long, Int> {
        var value = 0L
        var consumed = 0
        while (start + consumed < end && consumed < 5) {
            val b = data[start + consumed].toInt() and 0xFF
            consumed++
            value = (value shl 7) or (b and 0x7F).toLong()
            if ((b and 0x80) != 0) break
        }
        return value to consumed
    }

    // MARK: - PalmDB Parsing

    private fun parsePDB(data: ByteArray): PDBFile {
        if (data.size < 78) {
            throw BookEngineError.CorruptBook("文件过小，不是有效的 PalmDB/MOBI 文件")
        }

        // Database name: bytes 0..<32, null-terminated
        var nullPos = 32
        for (i in 0 until 32) {
            if (data[i].toInt() == 0) {
                nullPos = i
                break
            }
        }
        val nameBytes = data.copyOfRange(0, nullPos)
        val dbName = decodeStrictly(nameBytes, StandardCharsets.UTF_8)
            ?: String(nameBytes, StandardCharsets.ISO_8859_1)

        val recordCount = readUInt16BE(data, 76)
        if (recordCount <= 0 || 78 + recordCount * 8 > data.size) {
            throw BookEngineError.CorruptBook("无效的 PalmDB 记录表（$recordCount 条记录）")
        }

        val offsets = IntArray(recordCount)
        for (i in 0 until recordCount) {
            val off = readUInt32BE(data, 78 + i * 8)
            offsets[i] = if (off > Int.MAX_VALUE) data.size else off.toInt()
        }

        val records = ArrayList<ByteArray>(recordCount)
        for (i in 0 until recordCount) {
            val start = offsets[i]
            val end = if (i + 1 < recordCount) offsets[i + 1] else data.size
            if (start < 0 || start > end || end > data.size) {
                records.add(ByteArray(0))
            } else {
                records.add(data.copyOfRange(start, end))
            }
        }

        return PDBFile(name = dbName, records = records)
    }

    // MARK: - MOBI / EXTH Header Parsing

    private fun parseHeaderCandidates(pdb: PDBFile): Pair<MOBIHeader, MOBIHeader?> {
        if (pdb.records.isEmpty()) {
            throw BookEngineError.CorruptBook("MOBI 文件不包含任何记录")
        }
        val primary = parseMobiHeader(pdb.records[0], recordIndex = 0, fallbackName = pdb.name)
        if (primary.mobiVersion >= 8L) {
            return primary to null
        }

        // 1. Direct EXTH 121 KF8 boundary offset if present
        val boundary = primary.kf8BoundaryOffset
        if (boundary != null && boundary > 0 && boundary < pdb.records.size) {
            val targetIdx = if (pdb.records[boundary].contentEquals(MAGIC_BOUNDARY) &&
                boundary + 1 < pdb.records.size
            ) {
                boundary + 1
            } else {
                boundary
            }
            val kf8 = runCatching {
                parseMobiHeader(pdb.records[targetIdx], recordIndex = targetIdx, fallbackName = primary.fullName)
            }.getOrNull()
            if (kf8 != null && kf8.mobiVersion >= 8L) {
                return primary to kf8
            }
        }

        // 2. Scan records for "BOUNDARY" sentinel
        for (idx in 1 until (pdb.records.size - 1)) {
            if (pdb.records[idx].contentEquals(MAGIC_BOUNDARY)) {
                val kf8 = runCatching {
                    parseMobiHeader(pdb.records[idx + 1], recordIndex = idx + 1, fallbackName = primary.fullName)
                }.getOrNull()
                if (kf8 != null && kf8.mobiVersion >= 8L) {
                    return primary to kf8
                }
            }
        }

        return primary to null
    }

    private fun parseMobiHeader(r0: ByteArray, recordIndex: Int, fallbackName: String): MOBIHeader {
        if (r0.size < 16) {
            throw BookEngineError.CorruptBook("MOBI 记录 0 过小（${r0.size} 字节）")
        }

        val compression = readUInt16BE(r0, 0)
        val textLength = readUInt32BE(r0, 4)
        val textRecordCount = readUInt16BE(r0, 8)
        val encryptionType = readUInt16BE(r0, 12)

        var charset: Charset = StandardCharsets.UTF_8
        var encodingCode = 65001L
        var mobiVersion = 0L
        var fullName = fallbackName
        var firstImageIndex = textRecordCount + 1
        var huffRecordOffset = 0
        var huffRecordCount = 0
        var extraDataFlags = 0
        var fdstOffset: Int? = null
        var fdstCount = 0
        var ncxIndex: Int? = null
        var fragIndex: Int? = null
        var skelIndex: Int? = null

        var exthTitle: String? = null
        val exthAuthors = mutableListOf<String>()
        var exthDescription: String? = null
        var exthLanguage: String? = null
        var coverOffset: Int? = null
        var thumbOffset: Int? = null
        var kf8BoundaryOffset: Int? = null

        // Check for "MOBI" identifier at offset 16
        if (r0.size >= 24 && matchesMagicAt(r0, 16, MAGIC_MOBI)) {
            val headerLength = readUInt32BE(r0, 20).toInt()
            if (r0.size >= 32) {
                encodingCode = readUInt32BE(r0, 28)
                charset = charsetForMobiEncodingCode(encodingCode)
            }
            if (r0.size >= 40) {
                mobiVersion = readUInt32BE(r0, 36)
            }
            if (r0.size >= 92) {
                val nameOff = readUInt32BE(r0, 84).toInt()
                val nameLen = readUInt32BE(r0, 88).toInt()
                if (nameLen > 0 && nameOff >= 0 && nameOff + nameLen <= r0.size) {
                    val nameData = r0.copyOfRange(nameOff, nameOff + nameLen)
                    val decoded = decodeString(nameData, charset)
                    if (!decoded.isNullOrEmpty()) {
                        fullName = decoded
                    }
                }
            }
            if (r0.size >= 112) {
                val imgIdx = readUInt32BE(r0, 108)
                if (imgIdx != 0xFFFFFFFFL) {
                    firstImageIndex = imgIdx.toInt()
                }
            }
            if (r0.size >= 120) {
                huffRecordOffset = readUInt32BE(r0, 112).toInt()
                huffRecordCount = readUInt32BE(r0, 116).toInt()
            }
            if (mobiVersion >= 8L && headerLength >= 184 && r0.size >= 200) {
                val rawFdst = readUInt32BE(r0, 192)
                if (rawFdst != 0xFFFFFFFFL && rawFdst > 0L) {
                    fdstOffset = rawFdst.toInt()
                    fdstCount = readUInt32BE(r0, 196).toInt()
                }
            }
            if (headerLength >= 228 && r0.size >= 244) {
                extraDataFlags = readUInt16BE(r0, 242)
            }
            if (headerLength >= 232 && r0.size >= 248) {
                val rawNcx = readUInt32BE(r0, 244)
                if (rawNcx != 0xFFFFFFFFL) ncxIndex = rawNcx.toInt()
            }
            if (mobiVersion >= 8L && headerLength >= 236 && r0.size >= 252) {
                val rawFrag = readUInt32BE(r0, 248)
                if (rawFrag != 0xFFFFFFFFL) fragIndex = rawFrag.toInt()
            }
            if (mobiVersion >= 8L && headerLength >= 240 && r0.size >= 256) {
                val rawSkel = readUInt32BE(r0, 252)
                if (rawSkel != 0xFFFFFFFFL) skelIndex = rawSkel.toInt()
            }

            // Parse EXTH header if bit 6 (0x40) of EXTH flags at offset 128 is set
            if (r0.size >= 132) {
                val exthFlags = readUInt32BE(r0, 128)
                val exthStart = 16 + headerLength
                if ((exthFlags and 0x40L) != 0L &&
                    exthStart >= 16 &&
                    exthStart + 12 <= r0.size &&
                    matchesMagicAt(r0, exthStart, MAGIC_EXTH)
                ) {
                    val exthCount = readUInt32BE(r0, exthStart + 8).toInt()
                    var pos = exthStart + 12
                    for (i in 0 until exthCount) {
                        if (pos + 8 > r0.size) break
                        val recType = readUInt32BE(r0, pos)
                        val recLen = readUInt32BE(r0, pos + 4).toInt()
                        if (recLen < 8 || pos + recLen > r0.size) break
                        val valData = r0.copyOfRange(pos + 8, pos + recLen)

                        when (recType) {
                            100L -> decodeString(valData, charset)?.takeIf { it.isNotEmpty() }?.let { exthAuthors.add(it) }
                            103L -> decodeString(valData, charset)?.takeIf { it.isNotEmpty() }?.let { exthDescription = it }
                            121L -> if (valData.size >= 4) {
                                val v = readUInt32BE(valData, 0)
                                if (v != 0xFFFFFFFFL) kf8BoundaryOffset = v.toInt()
                            }
                            201L -> if (valData.size >= 4) {
                                val v = readUInt32BE(valData, 0)
                                if (v != 0xFFFFFFFFL) coverOffset = v.toInt()
                            }
                            202L -> if (valData.size >= 4) {
                                val v = readUInt32BE(valData, 0)
                                if (v != 0xFFFFFFFFL) thumbOffset = v.toInt()
                            }
                            503L -> decodeString(valData, charset)?.takeIf { it.isNotEmpty() }?.let { exthTitle = it }
                            524L -> decodeString(valData, charset)?.takeIf { it.isNotEmpty() }?.let { exthLanguage = it }
                        }
                        pos += recLen
                    }
                }
            }
        }

        return MOBIHeader(
            headerRecordIndex = recordIndex,
            compression = compression,
            textLength = textLength,
            textRecordCount = textRecordCount,
            encryptionType = encryptionType,
            charset = charset,
            encodingCode = encodingCode,
            mobiVersion = mobiVersion,
            fullName = fullName,
            firstImageIndex = firstImageIndex,
            huffRecordOffset = huffRecordOffset,
            huffRecordCount = huffRecordCount,
            extraDataFlags = extraDataFlags,
            fdstOffset = fdstOffset,
            fdstCount = fdstCount,
            ncxIndex = ncxIndex,
            fragIndex = fragIndex,
            skelIndex = skelIndex,
            exthTitle = exthTitle,
            exthAuthors = exthAuthors,
            exthDescription = exthDescription,
            exthLanguage = exthLanguage,
            coverOffset = coverOffset,
            thumbOffset = thumbOffset,
            kf8BoundaryOffset = kf8BoundaryOffset
        )
    }

    private fun buildMetadata(
        pdb: PDBFile,
        header: MOBIHeader,
        fallbackHeader: MOBIHeader? = null,
        file: File
    ): BookMetadata {
        val fallbackTitle = file.nameWithoutExtension
        val primaryTitle = (if (!header.exthTitle.isNullOrEmpty()) header.exthTitle else header.fullName).trim()
        val title = primaryTitle.ifEmpty {
            (fallbackHeader?.exthTitle?.takeIf { it.isNotEmpty() } ?: fallbackHeader?.fullName ?: "").trim()
        }
        val authorsList = header.exthAuthors.ifEmpty { fallbackHeader?.exthAuthors ?: emptyList() }
        val author = authorsList.joinToString(", ")
        val rawDesc = header.exthDescription ?: fallbackHeader?.exthDescription ?: ""
        val description = HTML_TAG_STRIP_REGEX.replace(rawDesc, " ").trim()

        val imgBase = if (header.firstImageIndex in 1 until pdb.records.size) {
            header.firstImageIndex
        } else {
            fallbackHeader?.firstImageIndex ?: header.firstImageIndex
        }

        var coverBytes: ByteArray? = null
        val candidateOffsets = listOfNotNull(
            header.coverOffset,
            header.thumbOffset,
            fallbackHeader?.coverOffset,
            fallbackHeader?.thumbOffset
        )
        for (offset in candidateOffsets) {
            val recIdx = imgBase + offset
            if (recIdx in pdb.records.indices && isImageData(pdb.records[recIdx])) {
                coverBytes = pdb.records[recIdx]
                break
            }
        }
        if (coverBytes == null && imgBase in pdb.records.indices && isImageData(pdb.records[imgBase])) {
            coverBytes = pdb.records[imgBase]
        }

        val ext = file.extension.lowercase(Locale.ROOT)
        val format = if (ext == "azw3" || ext == "azw" || ext == "kf8" || header.mobiVersion >= 8L) {
            BookFormat.AZW3
        } else {
            BookFormat.MOBI
        }

        return BookMetadata(
            title = title.ifEmpty { fallbackTitle },
            author = author,
            description = description,
            language = header.exthLanguage ?: fallbackHeader?.exthLanguage,
            format = format,
            coverImageBytes = coverBytes
        )
    }

    // MARK: - Trailing Extra Data Stripping

    private fun stripTrailingDataEntries(record: ByteArray, flags: Int): ByteArray {
        if (flags == 0 || record.isEmpty()) return record
        var end = record.size

        // Bits 1..15: backwards-encoded variable-width integer (VWI) trailing entries
        var bit = 0x8000
        while (bit > 1) {
            if ((flags and bit) != 0 && end > 0) {
                val entrySize = readBackwardVWI(record, end)
                if (entrySize in 1..end) {
                    end -= entrySize
                }
            }
            bit = bit ushr 1
        }

        // Bit 0: multibyte UTF-8 overlap trailer ((lastByte & 0x03) + 1 bytes)
        if ((flags and 0x0001) != 0 && end > 0) {
            val overlapSize = (record[end - 1].toInt() and 0x03) + 1
            if (overlapSize <= end) {
                end -= overlapSize
            }
        }

        return if (end == record.size) record else record.copyOfRange(0, end)
    }

    private fun readBackwardVWI(data: ByteArray, endOffset: Int): Int {
        var value = 0
        var shift = 0
        var pos = endOffset - 1
        val minPos = maxOf(0, endOffset - 4)
        while (pos >= minPos) {
            val b = data[pos].toInt() and 0xFF
            value = value or ((b and 0x7F) shl shift)
            if ((b and 0x80) != 0) break
            shift += 7
            pos--
        }
        return value
    }

    // MARK: - PalmDOC LZ77 Decompressor

    fun decompressPalmDOC(input: ByteArray): ByteArray {
        if (input.isEmpty()) return ByteArray(0)
        val out = GrowableByteBuffer(maxOf(64, input.size * 2))
        val n = input.size
        var i = 0

        while (i < n) {
            val b = input[i].toInt() and 0xFF
            i++

            when {
                b == 0x00 || (b in 0x09..0x7F) -> {
                    out.append(b.toByte())
                }
                b in 0x01..0x08 -> {
                    val count = minOf(b, n - i)
                    if (count > 0) {
                        out.append(input, i, count)
                        i += count
                    }
                }
                b in 0x80..0xBF -> {
                    if (i >= n) break
                    val next = input[i].toInt() and 0xFF
                    i++
                    val pair = (b shl 8) or next
                    val distance = (pair ushr 3) and 0x07FF
                    val length = (pair and 0x0007) + 3
                    if (distance in 1..out.size) {
                        for (k in 0 until length) {
                            val copyIndex = out.size - distance
                            out.append(out[copyIndex])
                        }
                    }
                }
                else -> {
                    // 0xC0..0xFF: space + (b ^ 0x80)
                    out.append(0x20.toByte())
                    out.append((b xor 0x80).toByte())
                }
            }
        }

        return out.toByteArray()
    }

    // MARK: - HUFF / CDIC Decompressor

    private class HuffCDICDecoder(pdb: PDBFile, huffOffset: Int, huffCount: Int) {
        private data class Dict1Entry(val codelen: Int, val term: Boolean, val maxcode: Long)
        private data class CdicEntry(val data: ByteArray, val isTerminal: Boolean)

        private val dict1 = ArrayList<Dict1Entry>(256)
        private val mincode = LongArray(33)
        private val maxcode = LongArray(33)
        private val dictionary = mutableListOf<CdicEntry>()

        init {
            if (huffCount < 2 || huffOffset < 0 || huffOffset + huffCount > pdb.records.size) {
                throw BookEngineError.CorruptBook("无效的 HUFF/CDIC 记录范围")
            }

            val huff = pdb.records[huffOffset]
            if (huff.size < 24 || !startsWithMagic(huff, MAGIC_HUFF)) {
                throw BookEngineError.CorruptBook("缺少 HUFF 文件头标识")
            }

            val off1 = readUInt32BE(huff, 16).toInt()
            val off2 = readUInt32BE(huff, 20).toInt()
            if (off1 < 0 || off2 < 0 || off1 + 256 * 4 > huff.size || off2 + 64 * 4 > huff.size) {
                throw BookEngineError.CorruptBook("HUFF 查找表越界")
            }

            for (i in 0 until 256) {
                val v = readUInt32BE(huff, off1 + i * 4)
                val codelen = (v and 0x1FL).toInt()
                val term = (v and 0x80L) != 0L
                var maxc = (v ushr 8) and 0xFFFFFFFFL
                if (codelen in 1..31) {
                    maxc = ((((maxc + 1L) and 0xFFFFFFFFL) shl (32 - codelen)) - 1L) and 0xFFFFFFFFL
                }
                dict1.add(Dict1Entry(codelen, term, maxc))
            }

            for (i in 1..32) {
                val idx = (i - 1) * 2
                val minVal = readUInt32BE(huff, off2 + idx * 4)
                val maxVal = readUInt32BE(huff, off2 + (idx + 1) * 4)
                val shift = 32 - i
                mincode[i] = (minVal shl shift) and 0xFFFFFFFFL
                maxcode[i] = ((((maxVal + 1L) and 0xFFFFFFFFL) shl shift) - 1L) and 0xFFFFFFFFL
            }

            // Parse CDIC records
            for (cIdx in 1 until huffCount) {
                val cdic = pdb.records[huffOffset + cIdx]
                if (cdic.size < 16 || !startsWithMagic(cdic, MAGIC_CDIC)) continue
                val phrases = readUInt32BE(cdic, 8).toInt()
                val bits = readUInt32BE(cdic, 12).toInt()
                if (bits !in 0..24) continue
                val nEntries = minOf(1 shl bits, maxOf(0, phrases - dictionary.size))
                for (e in 0 until nEntries) {
                    val offPos = 16 + e * 2
                    if (offPos + 2 > cdic.size) break
                    val sliceOff = 16 + readUInt16BE(cdic, offPos)
                    if (sliceOff + 2 > cdic.size) continue
                    val blen = readUInt16BE(cdic, sliceOff)
                    val length = blen and 0x7FFF
                    val isTerm = (blen and 0x8000) != 0
                    val payloadStart = sliceOff + 2
                    val payloadEnd = minOf(cdic.size, payloadStart + length)
                    dictionary.add(CdicEntry(cdic.copyOfRange(payloadStart, payloadEnd), isTerm))
                }
            }
        }

        fun decompress(input: ByteArray): ByteArray {
            val out = ByteArrayOutputStream(maxOf(64, input.size * 2))
            unpack(input, out, depth = 0)
            return out.toByteArray()
        }

        private fun unpack(data: ByteArray, out: ByteArrayOutputStream, depth: Int) {
            if (depth >= 32 || data.isEmpty()) return
            val padded = ByteArray(data.size + 8)
            System.arraycopy(data, 0, padded, 0, data.size)

            var bitsLeft = data.size * 8
            var pos = 0

            fun read64(bytePos: Int): Long {
                var v = 0L
                for (k in 0 until 8) {
                    val idx = bytePos + k
                    val b = if (idx < padded.size) (padded[idx].toLong() and 0xFFL) else 0L
                    v = (v shl 8) or b
                }
                return v
            }

            var x = read64(0)
            var n = 32

            while (true) {
                while (n <= 0) {
                    pos += 4
                    x = read64(pos)
                    n += 32
                }
                val code = (x ushr n) and 0xFFFFFFFFL
                val d1 = dict1[(code ushr 24).toInt()]
                var codelen = d1.codelen
                var maxc = d1.maxcode

                if (!d1.term) {
                    while (codelen < 32 && code < mincode[codelen]) {
                        codelen++
                    }
                    if (codelen <= 32) {
                        maxc = maxcode[codelen]
                    }
                }

                if (codelen <= 0 || codelen > 32) break
                n -= codelen
                bitsLeft -= codelen
                if (bitsLeft < 0) break

                val shift = 32 - codelen
                val r = (((maxc - code) and 0xFFFFFFFFL) ushr shift).toInt()
                if (r !in dictionary.indices) break

                val entry = dictionary[r]
                if (entry.isTerminal) {
                    out.write(entry.data)
                } else {
                    unpack(entry.data, out, depth + 1)
                }
            }
        }
    }

    // MARK: - HTML Chapter Splitting & CSS Extraction

    private fun splitMobiHtmlIntoChapters(html: String): List<String> {
        if (html.isEmpty()) return emptyList()

        // 1. Try splitting on <mbp:pagebreak .../>
        val pbMatches = PAGEBREAK_REGEX.findAll(html).toList()
        if (pbMatches.isNotEmpty()) {
            val segments = mutableListOf<String>()
            var lastEnd = 0
            for (match in pbMatches) {
                val seg = html.substring(lastEnd, match.range.first)
                if (seg.trim().isNotEmpty()) segments.add(seg)
                lastEnd = match.range.last + 1
            }
            if (lastEnd < html.length) {
                val tail = html.substring(lastEnd)
                if (tail.trim().isNotEmpty()) segments.add(tail)
            }
            if (segments.isNotEmpty()) return segments
        }

        // 2. Try splitting before <h1> / <h2> tags if multiple exist
        val headingMatches = HEADING_SPLIT_REGEX.findAll(html).toList()
        if (headingMatches.size >= 2) {
            val segments = mutableListOf<String>()
            var lastPos = 0
            for (match in headingMatches) {
                val pos = match.range.first
                if (pos > lastPos) {
                    val seg = html.substring(lastPos, pos)
                    if (seg.trim().isNotEmpty()) segments.add(seg)
                }
                lastPos = pos
            }
            if (lastPos < html.length) {
                val tail = html.substring(lastPos)
                if (tail.trim().isNotEmpty()) segments.add(tail)
            }
            if (segments.isNotEmpty()) return segments
        }

        return listOf(html)
    }

    private fun extractTopLevelStyleBlocks(html: String): List<String> {
        return STYLE_BLOCK_REGEX.findAll(html).mapNotNull { m ->
            m.groupValues.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
        }.toList()
    }

    // MARK: - Text Decoding & Binary Helpers

    private fun charsetForMobiEncodingCode(code: Long): Charset {
        return when (code) {
            65001L -> StandardCharsets.UTF_8
            936L, 54936L -> runCatching { Charset.forName("GB18030") }.getOrDefault(StandardCharsets.UTF_8)
            950L -> runCatching { Charset.forName("Big5") }.getOrDefault(StandardCharsets.UTF_8)
            932L -> runCatching { Charset.forName("Shift_JIS") }.getOrDefault(StandardCharsets.UTF_8)
            else -> runCatching { Charset.forName("windows-1252") }.getOrDefault(StandardCharsets.ISO_8859_1)
        }
    }

    private fun decodeMobiTextBytes(data: ByteArray, charset: Charset, encodingCode: Long): String {
        if (data.isEmpty()) return ""
        if (encodingCode == 65001L) {
            // UTF-8 decoding in JVM replaces lone malformed boundary bytes gracefully without losing CJK text
            return String(data, StandardCharsets.UTF_8)
        }
        decodeStrictly(data, charset)?.let { return it }
        decodeStrictly(data, StandardCharsets.UTF_8)?.let { return it }
        val gb18030 = runCatching { Charset.forName("GB18030") }.getOrNull()
        if (gb18030 != null) {
            decodeStrictly(data, gb18030)?.let { return it }
        }
        return String(data, charset)
    }

    private fun decodeString(data: ByteArray, charset: Charset): String? {
        if (data.isEmpty()) return null
        val decoded = decodeStrictly(data, charset)
            ?: decodeStrictly(data, StandardCharsets.UTF_8)
            ?: String(data, charset)
        return decoded.trim()
    }

    private fun decodeStrictly(bytes: ByteArray, charset: Charset): String? {
        return try {
            val decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: Throwable) {
            null
        }
    }

    private fun decodeKindleBase32(raw: String): Int? {
        val trimmed = raw.trim().uppercase(Locale.ROOT)
        if (trimmed.isEmpty()) return null
        var result = 0
        for (ch in trimmed) {
            val digit = when (ch) {
                in '0'..'9' -> ch - '0'
                in 'A'..'V' -> (ch - 'A') + 10
                else -> return null
            }
            result = result * 32 + digit
        }
        return result
    }

    private fun isImageData(data: ByteArray): Boolean {
        if (data.size < 4) return false
        val b0 = data[0].toInt() and 0xFF
        val b1 = data[1].toInt() and 0xFF
        val b2 = data[2].toInt() and 0xFF
        val b3 = data[3].toInt() and 0xFF
        return (b0 == 0xFF && b1 == 0xD8) || // JPEG
            (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) || // PNG
            (b0 == 0x47 && b1 == 0x49 && b2 == 0x46) || // GIF
            (b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46) || // WEBP
            (b0 == 0x42 && b1 == 0x4D) // BMP
    }

    private fun readFileBytes(file: File): ByteArray {
        return try {
            file.readBytes()
        } catch (t: Throwable) {
            throw BookEngineError.CorruptBook("无法读取 MOBI/AZW3 文件：${file.name}", t)
        }
    }

    private fun startsWithMagic(data: ByteArray, magic: ByteArray): Boolean =
        matchesMagicAt(data, 0, magic)

    private fun matchesMagicAt(data: ByteArray, offset: Int, magic: ByteArray): Boolean {
        if (offset < 0 || offset + magic.size > data.size) return false
        for (i in magic.indices) {
            if (data[offset + i] != magic[i]) return false
        }
        return true
    }

    private fun readUInt16BE(data: ByteArray, offset: Int): Int {
        val b0 = data[offset].toInt() and 0xFF
        val b1 = data[offset + 1].toInt() and 0xFF
        return (b0 shl 8) or b1
    }

    private fun readUInt32BE(data: ByteArray, offset: Int): Long {
        val b0 = data[offset].toLong() and 0xFFL
        val b1 = data[offset + 1].toLong() and 0xFFL
        val b2 = data[offset + 2].toLong() and 0xFFL
        val b3 = data[offset + 3].toLong() and 0xFFL
        return (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
    }

    /** Compact growable byte buffer with O(1) indexed reads for LZ77 back-references. */
    private class GrowableByteBuffer(initialCapacity: Int) {
        private var buf = ByteArray(maxOf(16, initialCapacity))
        var size: Int = 0
            private set

        operator fun get(index: Int): Byte = buf[index]

        fun append(b: Byte) {
            ensureCapacity(size + 1)
            buf[size++] = b
        }

        fun append(src: ByteArray, offset: Int, length: Int) {
            ensureCapacity(size + length)
            System.arraycopy(src, offset, buf, size, length)
            size += length
        }

        private fun ensureCapacity(needed: Int) {
            if (needed <= buf.size) return
            var newSize = buf.size shl 1
            while (newSize < needed) newSize = newSize shl 1
            buf = buf.copyOf(newSize)
        }

        fun toByteArray(): ByteArray = buf.copyOf(size)
    }
}
