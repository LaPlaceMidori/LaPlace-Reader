import Foundation
import LaPlaceCore

// MARK: - Native Pure-Swift MOBI / AZW3 / KF8 Parser

/// Pure-Swift PalmDB + PalmDOC LZ77 + HUFF/CDIC + MOBI/EXTH + KF8/AZW3 parser.
/// Zero external libraries and zero WebView execution.
public enum MOBIParser {

    // MARK: - Internal Structures

    private struct PDBFile {
        let name: String
        let records: [Data]
    }

    private struct MOBIHeader {
        let headerRecordIndex: Int
        let compression: UInt16
        let textLength: UInt32
        let textRecordCount: UInt16
        let encryptionType: UInt16
        let encoding: String.Encoding
        let encodingCode: UInt32
        let mobiVersion: UInt32
        let fullName: String
        let firstImageIndex: Int
        let huffRecordOffset: Int
        let huffRecordCount: Int
        let extraDataFlags: UInt16
        let fdstOffset: Int?
        let fdstCount: Int
        let exthTitle: String?
        let exthAuthors: [String]
        let exthDescription: String?
        let exthLanguage: String?
        let coverOffset: Int?
        let thumbOffset: Int?
        let kf8BoundaryOffset: Int?
    }

    // MARK: - Public Entry Points

    public static func extractMetadata(at url: URL) throws -> BookMetadata {
        guard FileManager.default.fileExists(atPath: url.path) else {
            throw BookEngineError.fileNotFound(url.path)
        }
        let data = try Data(contentsOf: url, options: [.mappedIfSafe])
        let pdb = try parsePDB(data: data)
        let (primary, kf8) = try parseHeaderCandidates(from: pdb)
        return buildMetadata(pdb: pdb, header: kf8 ?? primary, fallbackHeader: primary, url: url)
    }

    public static func open(at url: URL) throws -> ParsedBook {
        guard FileManager.default.fileExists(atPath: url.path) else {
            throw BookEngineError.fileNotFound(url.path)
        }
        let data = try Data(contentsOf: url, options: [.mappedIfSafe])
        let pdb = try parsePDB(data: data)
        let (primary, kf8Candidate) = try parseHeaderCandidates(from: pdb)
        let headerForMeta = kf8Candidate ?? primary

        if primary.encryptionType != 0 && (kf8Candidate?.encryptionType ?? primary.encryptionType) != 0 {
            throw BookEngineError.drmProtected("不支持的 MOBI/AZW3 加密类型（\(primary.encryptionType)）")
        }

        let metadata = buildMetadata(pdb: pdb, header: headerForMeta, fallbackHeader: primary, url: url)

        // Prefer KF8 when available and unencrypted (richer CSS flows); gracefully fall back to MOBI6
        let activeHeader: MOBIHeader
        let extractedStream: (html: String, cssFlows: [String])
        if let kf8 = kf8Candidate, kf8.encryptionType == 0,
           let kf8Stream = try? extractTextAndCSSFlows(from: pdb, header: kf8),
           !kf8Stream.html.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            activeHeader = kf8
            extractedStream = kf8Stream
        } else {
            if primary.encryptionType != 0 {
                throw BookEngineError.drmProtected("不支持的 MOBI/AZW3 加密类型（\(primary.encryptionType)）")
            }
            activeHeader = primary
            extractedStream = try extractTextAndCSSFlows(from: pdb, header: primary)
        }

        let fullHTML = extractedStream.html
        let sharedCSS = extractedStream.cssFlows + extractTopLevelStyleBlocks(from: fullHTML)
        let effectiveFirstImageIndex = (activeHeader.firstImageIndex > 0 && activeHeader.firstImageIndex < pdb.records.count)
            ? activeHeader.firstImageIndex
            : primary.firstImageIndex

        // Extract image records indexed 1-based for <img recindex="N"> AND KF8 `kindle:embed:XXXX` (base32)
        var imageResources: [String: Data] = [:]
        func resolveMOBIImage(_ src: String, _ attrs: [String: String]) -> Data? {
            var oneBasedIndex: Int?

            if let recStr = attrs["recindex"] ?? attrs["mediarecindex"], let val = Int(recStr), val >= 1 {
                oneBasedIndex = val
            } else if src.lowercased().hasPrefix("recindex:") {
                let tail = String(src.dropFirst("recindex:".count))
                if let val = Int(tail), val >= 1 { oneBasedIndex = val }
            } else if src.lowercased().hasPrefix("kindle:embed:") {
                let afterPrefix = src.dropFirst("kindle:embed:".count)
                let token = afterPrefix.split(separator: "?", maxSplits: 1).first.map(String.init) ?? String(afterPrefix)
                if let base32Val = decodeKindleBase32(token), base32Val >= 1 {
                    oneBasedIndex = base32Val
                }
            }

            if let oneBased = oneBasedIndex {
                let recIdx = effectiveFirstImageIndex + oneBased - 1
                if recIdx >= 0 && recIdx < pdb.records.count {
                    let imgData = pdb.records[recIdx]
                    if isImageData(imgData) {
                        imageResources["recindex:\(oneBased)"] = imgData
                        return imgData
                    }
                }
            }
            return nil
        }

        // Split HTML into chapters on <mbp:pagebreak>, <h1/<h2 boundaries, or sensible length chunks
        let rawSegments = splitMOBIHTMLIntoChapters(fullHTML)
        var chapters: [BookChapter] = []
        var toc: [BookTOCItem] = []

        for htmlSegment in rawSegments {
            let parsed = HTMLContentParser.parse(
                html: htmlSegment,
                externalCSS: sharedCSS,
                imageResolver: resolveMOBIImage
            )
            guard !parsed.blocks.isEmpty else { continue }

            let headingTitle: String? = parsed.blocks.compactMap { block in
                if case .heading(_, let text) = block, !text.isEmpty { return text }
                return nil
            }.first

            let chapterIndex = chapters.count
            let title = headingTitle ?? parsed.title ?? (chapterIndex == 0 ? metadata.title : "第 \(chapterIndex + 1) 章")
            let href = "mobi-chapter-\(chapterIndex)"

            let chapter = BookChapter(
                id: href,
                index: chapterIndex,
                title: title,
                href: href,
                plainText: parsed.plainText,
                blocks: parsed.blocks,
                footnotes: parsed.footnotes,
                blockStyles: parsed.blockStyles,
                anchorBlockIndices: parsed.anchorBlockIndices
            )
            chapters.append(chapter)
            toc.append(BookTOCItem(
                id: "mobi-toc-\(chapterIndex)",
                title: title,
                href: href,
                chapterIndex: chapterIndex,
                level: 0
            ))
        }

        if chapters.isEmpty {
            let fallbackText = HTMLContentParser.parse(
                html: fullHTML,
                externalCSS: sharedCSS,
                imageResolver: resolveMOBIImage
            )
            let blocks = fallbackText.blocks.isEmpty
                ? [ContentBlock.paragraph(runs: [TextRun(text: fullHTML.trimmingCharacters(in: .whitespacesAndNewlines))])]
                : fallbackText.blocks
            let chapter = BookChapter(
                index: 0,
                title: metadata.title,
                href: "mobi-chapter-0",
                blocks: blocks,
                blockStyles: fallbackText.blockStyles,
                anchorBlockIndices: fallbackText.anchorBlockIndices
            )
            chapters = [chapter]
            toc = [BookTOCItem(id: "mobi-toc-0", title: metadata.title, href: chapter.href, chapterIndex: 0, level: 0)]
        }

        return ParsedBook(
            sourceURL: url,
            metadata: metadata,
            toc: toc,
            chapters: chapters,
            resources: imageResources
        )
    }

    private static func extractTextAndCSSFlows(from pdb: PDBFile, header: MOBIHeader) throws -> (html: String, cssFlows: [String]) {
        let huffDecoder: HuffCDICDecoder?
        if header.compression == 17480 {
            let huffBase = (header.huffRecordOffset < pdb.records.count &&
                            pdb.records[header.huffRecordOffset].starts(with: Data("HUFF".utf8)))
                ? header.huffRecordOffset
                : (header.headerRecordIndex + header.huffRecordOffset)
            huffDecoder = try HuffCDICDecoder(pdb: pdb, huffOffset: huffBase, huffCount: header.huffRecordCount)
        } else {
            huffDecoder = nil
        }

        var rawTextData = Data()
        if header.textLength > 0 && header.textLength < 128 * 1024 * 1024 {
            rawTextData.reserveCapacity(Int(header.textLength))
        }

        let firstTextRec = header.headerRecordIndex + 1
        let lastTextRec = min(pdb.records.count - 1, firstTextRec + Int(header.textRecordCount) - 1)

        if firstTextRec <= lastTextRec {
            for recIdx in firstTextRec...lastTextRec {
                let record = pdb.records[recIdx]
                let trimmed = stripTrailingDataEntries(from: record, flags: header.extraDataFlags)
                let decompressed: Data
                switch header.compression {
                case 1:
                    decompressed = trimmed
                case 2:
                    decompressed = decompressPalmDOC(trimmed)
                case 17480:
                    decompressed = huffDecoder?.decompress(trimmed) ?? Data()
                default:
                    throw BookEngineError.corruptFile("不支持的 MOBI 压缩方式（\(header.compression)）")
                }
                rawTextData.append(decompressed)
            }
        }

        // For KF8/AZW3: split FDST flows so Flow 0 is HTML and Flows 1..N extract CSS cleanly instead of leaking CSS text!
        if header.mobiVersion >= 8, let fdstRelOffset = header.fdstOffset, fdstRelOffset > 0 {
            let candidateIndices = [header.headerRecordIndex + fdstRelOffset, fdstRelOffset]
            for fdstRecIdx in candidateIndices where fdstRecIdx >= 0 && fdstRecIdx < pdb.records.count {
                let fdst = pdb.records[fdstRecIdx]
                if fdst.count >= 12 && fdst.subdata(in: 0..<4) == Data("FDST".utf8) {
                    let tableOffset = Int(readUInt32BE(fdst, at: 4))
                    let flowCount = Int(readUInt32BE(fdst, at: 8))
                    if flowCount >= 1 && tableOffset >= 12 && tableOffset + flowCount * 8 <= fdst.count {
                        var flows: [Data] = []
                        flows.reserveCapacity(flowCount)
                        for f in 0..<flowCount {
                            let start = Int(readUInt32BE(fdst, at: tableOffset + f * 8))
                            let end = Int(readUInt32BE(fdst, at: tableOffset + f * 8 + 4))
                            if start >= 0 && start <= end && end <= rawTextData.count {
                                flows.append(rawTextData.subdata(in: start..<end))
                            }
                        }
                        if let mainFlow = flows.first, !mainFlow.isEmpty {
                            let mainHTML = decodeMOBITextData(mainFlow, encoding: header.encoding, encodingCode: header.encodingCode)
                            var cssFlows: [String] = []
                            for extra in flows.dropFirst() {
                                let text = decodeMOBITextData(extra, encoding: header.encoding, encodingCode: header.encodingCode)
                                let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
                                if !trimmed.isEmpty && !trimmed.hasPrefix("<") && trimmed.contains("{") && trimmed.contains(":") && trimmed.contains("}") {
                                    cssFlows.append(trimmed)
                                }
                            }
                            return (mainHTML, cssFlows)
                        }
                    }
                    break
                }
            }
        }

        let html = decodeMOBITextData(rawTextData, encoding: header.encoding, encodingCode: header.encodingCode)
        return (html, [])
    }

    private static func decodeMOBITextData(_ data: Data, encoding: String.Encoding, encodingCode: UInt32) -> String {
        guard !data.isEmpty else { return "" }
        if encodingCode == 65001 {
            if let strictUTF8 = String(data: data, encoding: .utf8) {
                return strictUTF8
            }
            // Lossy UTF-8 keeps Chinese/Unicode intact even if 1 boundary byte is malformed
            return String(decoding: data, as: UTF8.self)
        }
        if let decoded = String(data: data, encoding: encoding) {
            return decoded
        }
        if let utf8 = String(data: data, encoding: .utf8) {
            return utf8
        }
        let gb18030 = String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.GB_18030_2000.rawValue)))
        if let gb = String(data: data, encoding: gb18030) {
            return gb
        }
        return String(data: data, encoding: .windowsCP1252)
            ?? String(data: data, encoding: .isoLatin1)
            ?? String(decoding: data, as: UTF8.self)
    }

    private static func decodeKindleBase32(_ raw: String) -> Int? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        guard !trimmed.isEmpty else { return nil }
        var result = 0
        for scalar in trimmed.unicodeScalars {
            let v = scalar.value
            let digit: Int
            if v >= 48 && v <= 57 { // '0'...'9'
                digit = Int(v - 48)
            } else if v >= 65 && v <= 86 { // 'A'...'V'
                digit = Int(v - 65) + 10
            } else {
                return nil
            }
            result = result * 32 + digit
        }
        return result
    }

    private static func extractTopLevelStyleBlocks(from html: String) -> [String] {
        guard let regex = try? NSRegularExpression(pattern: #"<style\b[^>]*>([\s\S]*?)</style>"#, options: [.caseInsensitive]) else {
            return []
        }
        let ns = html as NSString
        var styles: [String] = []
        for m in regex.matches(in: html, range: NSRange(location: 0, length: ns.length)) {
            let r = m.range(at: 1)
            if r.location != NSNotFound {
                let css = ns.substring(with: r).trimmingCharacters(in: .whitespacesAndNewlines)
                if !css.isEmpty { styles.append(css) }
            }
        }
        return styles
    }

    // MARK: - PalmDB Parsing

    private static func parsePDB(data: Data) throws -> PDBFile {
        guard data.count >= 78 else {
            throw BookEngineError.corruptFile("文件过小，不是有效的 PalmDB/MOBI 文件")
        }

        // Database name: bytes 0..<32, null-terminated
        let nameSlice = data.subdata(in: 0..<32)
        let nullPos = nameSlice.firstIndex(of: 0) ?? nameSlice.endIndex
        let dbName = String(data: nameSlice[..<nullPos], encoding: .utf8)
            ?? String(data: nameSlice[..<nullPos], encoding: .isoLatin1)
            ?? ""

        let recordCount = Int(readUInt16BE(data, at: 76))
        guard recordCount > 0, 78 + recordCount * 8 <= data.count else {
            throw BookEngineError.corruptFile("无效的 PalmDB 记录表（\(recordCount) 条记录）")
        }

        var offsets: [Int] = []
        offsets.reserveCapacity(recordCount)
        for i in 0..<recordCount {
            let off = Int(readUInt32BE(data, at: 78 + i * 8))
            offsets.append(off)
        }

        var records: [Data] = []
        records.reserveCapacity(recordCount)
        for i in 0..<recordCount {
            let start = offsets[i]
            let end = (i + 1 < recordCount) ? offsets[i + 1] : data.count
            guard start >= 0, start <= end, end <= data.count else {
                records.append(Data())
                continue
            }
            records.append(data.subdata(in: start..<end))
        }

        return PDBFile(name: dbName, records: records)
    }

    // MARK: - MOBI / EXTH Header Parsing

    private static func parseBestMOBIHeader(from pdb: PDBFile) throws -> MOBIHeader {
        let (primary, kf8) = try parseHeaderCandidates(from: pdb)
        return kf8 ?? primary
    }

    private static func parseHeaderCandidates(from pdb: PDBFile) throws -> (primary: MOBIHeader, kf8: MOBIHeader?) {
        guard !pdb.records.isEmpty else {
            throw BookEngineError.corruptFile("MOBI 文件不包含任何记录")
        }
        let primary = try parseMOBIHeader(record: pdb.records[0], recordIndex: 0, fallbackName: pdb.name)
        guard primary.mobiVersion < 8 else {
            return (primary, nil)
        }

        // 1. Direct EXTH 121 KF8 boundary offset if present
        if let boundary = primary.kf8BoundaryOffset, boundary > 0, boundary < pdb.records.count {
            let targetIdx = (pdb.records[boundary] == Data("BOUNDARY".utf8) && boundary + 1 < pdb.records.count)
                ? boundary + 1
                : boundary
            if let kf8 = try? parseMOBIHeader(record: pdb.records[targetIdx], recordIndex: targetIdx, fallbackName: primary.fullName),
               kf8.mobiVersion >= 8 {
                return (primary, kf8)
            }
        }

        // 2. Scan records for "BOUNDARY" sentinel
        let boundaryMagic = Data("BOUNDARY".utf8)
        for idx in 1..<(pdb.records.count - 1) {
            if pdb.records[idx] == boundaryMagic {
                if let kf8 = try? parseMOBIHeader(record: pdb.records[idx + 1], recordIndex: idx + 1, fallbackName: primary.fullName),
                   kf8.mobiVersion >= 8 {
                    return (primary, kf8)
                }
            }
        }
        return (primary, nil)
    }

    private static func parseMOBIHeader(record r0: Data, recordIndex: Int, fallbackName: String) throws -> MOBIHeader {
        guard r0.count >= 16 else {
            throw BookEngineError.corruptFile("MOBI 记录 0 过小（\(r0.count) 字节）")
        }

        let compression = readUInt16BE(r0, at: 0)
        let textLength = readUInt32BE(r0, at: 4)
        let textRecordCount = readUInt16BE(r0, at: 8)
        let encryptionType = readUInt16BE(r0, at: 12)

        var encoding: String.Encoding = .utf8
        var encodingCode: UInt32 = 65001
        var mobiVersion: UInt32 = 0
        var fullName = fallbackName
        var firstImageIndex = Int(textRecordCount) + 1
        var huffRecordOffset = 0
        var huffRecordCount = 0
        var extraDataFlags: UInt16 = 0
        var fdstOffset: Int?
        var fdstCount: Int = 0

        var exthTitle: String?
        var exthAuthors: [String] = []
        var exthDescription: String?
        var exthLanguage: String?
        var coverOffset: Int?
        var thumbOffset: Int?
        var kf8BoundaryOffset: Int?

        // Check for "MOBI" identifier at offset 16
        if r0.count >= 24 && r0.subdata(in: 16..<20) == Data("MOBI".utf8) {
            let headerLength = Int(readUInt32BE(r0, at: 20))
            if r0.count >= 32 {
                encodingCode = readUInt32BE(r0, at: 28)
                switch encodingCode {
                case 65001: encoding = .utf8
                case 936, 54936:
                    encoding = String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.GB_18030_2000.rawValue)))
                case 950:
                    encoding = String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.big5_HKSCS_1999.rawValue)))
                case 932:
                    encoding = String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.shiftJIS.rawValue)))
                default:
                    encoding = .windowsCP1252
                }
            }
            if r0.count >= 40 {
                mobiVersion = readUInt32BE(r0, at: 36)
            }
            if r0.count >= 92 {
                let nameOff = Int(readUInt32BE(r0, at: 84))
                let nameLen = Int(readUInt32BE(r0, at: 88))
                if nameLen > 0 && nameOff >= 0 && nameOff + nameLen <= r0.count {
                    let nameData = r0.subdata(in: nameOff..<(nameOff + nameLen))
                    if let decoded = String(data: nameData, encoding: encoding) ?? String(data: nameData, encoding: .utf8) {
                        let trimmed = decoded.trimmingCharacters(in: .whitespacesAndNewlines)
                        if !trimmed.isEmpty { fullName = trimmed }
                    }
                }
            }
            if r0.count >= 112 {
                let imgIdx = readUInt32BE(r0, at: 108)
                if imgIdx != 0xFFFFFFFF {
                    firstImageIndex = Int(imgIdx)
                }
            }
            if r0.count >= 120 {
                huffRecordOffset = Int(readUInt32BE(r0, at: 112))
                huffRecordCount = Int(readUInt32BE(r0, at: 116))
            }
            if mobiVersion >= 8 && headerLength >= 184 && r0.count >= 200 {
                let rawFDST = readUInt32BE(r0, at: 192)
                if rawFDST != 0xFFFFFFFF && rawFDST > 0 {
                    fdstOffset = Int(rawFDST)
                    fdstCount = Int(readUInt32BE(r0, at: 196))
                }
            }
            if headerLength >= 228 && r0.count >= 244 {
                extraDataFlags = readUInt16BE(r0, at: 242)
            }

            // Parse EXTH header if bit 6 (0x40) of EXTH flags at offset 128 is set
            if r0.count >= 132 {
                let exthFlags = readUInt32BE(r0, at: 128)
                let exthStart = 16 + headerLength
                if (exthFlags & 0x40) != 0 && exthStart + 12 <= r0.count &&
                    r0.subdata(in: exthStart..<(exthStart + 4)) == Data("EXTH".utf8) {
                    let exthCount = Int(readUInt32BE(r0, at: exthStart + 8))
                    var pos = exthStart + 12
                    for _ in 0..<exthCount {
                        guard pos + 8 <= r0.count else { break }
                        let recType = readUInt32BE(r0, at: pos)
                        let recLen = Int(readUInt32BE(r0, at: pos + 4))
                        guard recLen >= 8 && pos + recLen <= r0.count else { break }
                        let valData = r0.subdata(in: (pos + 8)..<(pos + recLen))

                        switch recType {
                        case 100: // Author
                            if let s = decodeString(valData, encoding: encoding), !s.isEmpty {
                                exthAuthors.append(s)
                            }
                        case 103: // Description
                            if let s = decodeString(valData, encoding: encoding), !s.isEmpty {
                                exthDescription = s
                            }
                        case 121: // KF8 Boundary Offset
                            if valData.count >= 4 {
                                let v = readUInt32BE(valData, at: 0)
                                if v != 0xFFFFFFFF { kf8BoundaryOffset = Int(v) }
                            }
                        case 201: // CoverOffset
                            if valData.count >= 4 {
                                let v = readUInt32BE(valData, at: 0)
                                if v != 0xFFFFFFFF { coverOffset = Int(v) }
                            }
                        case 202: // ThumbOffset
                            if valData.count >= 4 {
                                let v = readUInt32BE(valData, at: 0)
                                if v != 0xFFFFFFFF { thumbOffset = Int(v) }
                            }
                        case 503: // Updated Title
                            if let s = decodeString(valData, encoding: encoding), !s.isEmpty {
                                exthTitle = s
                            }
                        case 524: // Language
                            if let s = decodeString(valData, encoding: encoding), !s.isEmpty {
                                exthLanguage = s
                            }
                        default:
                            break
                        }
                        pos += recLen
                    }
                }
            }
        }

        return MOBIHeader(
            headerRecordIndex: recordIndex,
            compression: compression,
            textLength: textLength,
            textRecordCount: textRecordCount,
            encryptionType: encryptionType,
            encoding: encoding,
            encodingCode: encodingCode,
            mobiVersion: mobiVersion,
            fullName: fullName,
            firstImageIndex: firstImageIndex,
            huffRecordOffset: huffRecordOffset,
            huffRecordCount: huffRecordCount,
            extraDataFlags: extraDataFlags,
            fdstOffset: fdstOffset,
            fdstCount: fdstCount,
            exthTitle: exthTitle,
            exthAuthors: exthAuthors,
            exthDescription: exthDescription,
            exthLanguage: exthLanguage,
            coverOffset: coverOffset,
            thumbOffset: thumbOffset,
            kf8BoundaryOffset: kf8BoundaryOffset
        )
    }

    private static func buildMetadata(
        pdb: PDBFile,
        header: MOBIHeader,
        fallbackHeader: MOBIHeader? = nil,
        url: URL
    ) -> BookMetadata {
        let fallbackTitle = url.deletingPathExtension().lastPathComponent
        let primaryTitle = (header.exthTitle?.isEmpty == false ? header.exthTitle! : header.fullName)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let title = primaryTitle.isEmpty
            ? ((fallbackHeader?.exthTitle ?? fallbackHeader?.fullName ?? "").trimmingCharacters(in: .whitespacesAndNewlines))
            : primaryTitle
        let authorsList = header.exthAuthors.isEmpty ? (fallbackHeader?.exthAuthors ?? []) : header.exthAuthors
        let author = authorsList.joined(separator: ", ")
        let rawDesc = header.exthDescription ?? fallbackHeader?.exthDescription ?? ""
        let description = rawDesc
            .replacingOccurrences(of: #"<[^>]+>"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)

        let imgBase = (header.firstImageIndex > 0 && header.firstImageIndex < pdb.records.count)
            ? header.firstImageIndex
            : (fallbackHeader?.firstImageIndex ?? header.firstImageIndex)

        var coverData: Data?
        let candidateOffsets = [header.coverOffset, header.thumbOffset, fallbackHeader?.coverOffset, fallbackHeader?.thumbOffset].compactMap { $0 }
        for offset in candidateOffsets {
            let recIdx = imgBase + offset
            if recIdx >= 0 && recIdx < pdb.records.count && isImageData(pdb.records[recIdx]) {
                coverData = pdb.records[recIdx]
                break
            }
        }
        // Fallback: check first image record directly
        if coverData == nil && imgBase >= 0 && imgBase < pdb.records.count {
            if isImageData(pdb.records[imgBase]) {
                coverData = pdb.records[imgBase]
            }
        }

        let format: BookFormat = (url.pathExtension.lowercased() == "azw3" || url.pathExtension.lowercased() == "azw" || header.mobiVersion >= 8) ? .azw3 : .mobi

        return BookMetadata(
            title: title.isEmpty ? fallbackTitle : title,
            author: author,
            description: description,
            language: header.exthLanguage ?? fallbackHeader?.exthLanguage,
            format: format,
            coverImageData: coverData
        )
    }

    // MARK: - Trailing Extra Data Stripping

    private static func stripTrailingDataEntries(from record: Data, flags: UInt16) -> Data {
        guard flags != 0, !record.isEmpty else { return record }
        var end = record.count

        // Bits 1..15: backwards-encoded variable-width integer (VWI) trailing entries
        var bit: UInt16 = 0x8000
        while bit > 1 {
            if (flags & bit) != 0 && end > 0 {
                let entrySize = readBackwardVWI(record, endOffset: end)
                if entrySize > 0 && entrySize <= end {
                    end -= entrySize
                }
            }
            bit >>= 1
        }

        // Bit 0: multibyte UTF-8 overlap trailer ((lastByte & 0x03) + 1 bytes)
        if (flags & 0x0001) != 0 && end > 0 {
            let overlapSize = Int(record[record.startIndex + end - 1] & 0x03) + 1
            if overlapSize <= end {
                end -= overlapSize
            }
        }

        return record.subdata(in: 0..<end)
    }

    private static func readBackwardVWI(_ data: Data, endOffset: Int) -> Int {
        var value = 0
        var shift = 0
        var pos = endOffset - 1
        let minPos = max(0, endOffset - 4)
        while pos >= minPos {
            let byte = data[data.startIndex + pos]
            value |= Int(byte & 0x7F) << shift
            if (byte & 0x80) != 0 {
                break
            }
            shift += 7
            pos -= 1
        }
        return value
    }

    // MARK: - PalmDOC LZ77 Decompressor

    public static func decompressPalmDOC(_ input: Data) -> Data {
        guard !input.isEmpty else { return Data() }
        var output = Data()
        output.reserveCapacity(input.count * 2)

        let bytes = [UInt8](input)
        let n = bytes.count
        var i = 0

        while i < n {
            let b = bytes[i]
            i += 1

            if b == 0x00 || (b >= 0x09 && b <= 0x7F) {
                output.append(b)
            } else if b >= 0x01 && b <= 0x08 {
                let count = min(Int(b), n - i)
                if count > 0 {
                    output.append(contentsOf: bytes[i..<(i + count)])
                    i += count
                }
            } else if b >= 0x80 && b <= 0xBF {
                guard i < n else { break }
                let next = bytes[i]
                i += 1
                let pair = (Int(b) << 8) | Int(next)
                let distance = (pair >> 3) & 0x07FF
                let length = (pair & 0x0007) + 3
                if distance > 0 && distance <= output.count {
                    for _ in 0..<length {
                        let copyIndex = output.count - distance
                        output.append(output[copyIndex])
                    }
                }
            } else {
                // 0xC0...0xFF: space + (b ^ 0x80)
                output.append(0x20)
                output.append(b ^ 0x80)
            }
        }

        return output
    }

    // MARK: - HUFF / CDIC Decompressor

    private final class HuffCDICDecoder {
        private var dict1: [(codelen: Int, term: Bool, maxcode: UInt32)] = []
        private var mincode: [UInt32] = Array(repeating: 0, count: 33)
        private var maxcode: [UInt32] = Array(repeating: 0, count: 33)
        private var dictionary: [(data: Data, isTerminal: Bool)] = []
        private var codeLenShift: Int = 0

        init(pdb: PDBFile, huffOffset: Int, huffCount: Int) throws {
            guard huffCount >= 2,
                  huffOffset >= 0,
                  huffOffset + huffCount <= pdb.records.count else {
                throw BookEngineError.corruptFile("无效的 HUFF/CDIC 记录范围")
            }

            let huff = pdb.records[huffOffset]
            guard huff.count >= 24, huff.subdata(in: 0..<4) == Data("HUFF".utf8) else {
                throw BookEngineError.corruptFile("缺少 HUFF 文件头标识")
            }

            let off1 = Int(MOBIParser.readUInt32BE(huff, at: 16))
            let off2 = Int(MOBIParser.readUInt32BE(huff, at: 20))
            guard off1 + 256 * 4 <= huff.count, off2 + 64 * 4 <= huff.count else {
                throw BookEngineError.corruptFile("HUFF 查找表越界")
            }

            dict1.reserveCapacity(256)
            for i in 0..<256 {
                let v = MOBIParser.readUInt32BE(huff, at: off1 + i * 4)
                let codelen = Int(v & 0x1F)
                let term = (v & 0x80) != 0
                var maxc = v >> 8
                if codelen > 0 && codelen < 32 {
                    maxc = ((maxc &+ 1) << (32 - codelen)) &- 1
                }
                dict1.append((codelen, term, maxc))
            }

            for i in 1...32 {
                let idx = (i - 1) * 2
                let minVal = MOBIParser.readUInt32BE(huff, at: off2 + idx * 4)
                let maxVal = MOBIParser.readUInt32BE(huff, at: off2 + (idx + 1) * 4)
                let shift = 32 - i
                mincode[i] = minVal << shift
                maxcode[i] = ((maxVal &+ 1) << shift) &- 1
            }

            // Parse CDIC records
            for cIdx in 1..<huffCount {
                let cdic = pdb.records[huffOffset + cIdx]
                guard cdic.count >= 16, cdic.subdata(in: 0..<4) == Data("CDIC".utf8) else { continue }
                let phrases = Int(MOBIParser.readUInt32BE(cdic, at: 8))
                let bits = Int(MOBIParser.readUInt32BE(cdic, at: 12))
                if cIdx == 1 { codeLenShift = bits }
                let nEntries = min(1 << bits, max(0, phrases - dictionary.count))
                for e in 0..<nEntries {
                    let offPos = 16 + e * 2
                    guard offPos + 2 <= cdic.count else { break }
                    let sliceOff = 16 + Int(MOBIParser.readUInt16BE(cdic, at: offPos))
                    guard sliceOff + 2 <= cdic.count else { continue }
                    let blen = MOBIParser.readUInt16BE(cdic, at: sliceOff)
                    let length = Int(blen & 0x7FFF)
                    let isTerm = (blen & 0x8000) != 0
                    let payloadStart = sliceOff + 2
                    let payloadEnd = min(cdic.count, payloadStart + length)
                    dictionary.append((cdic.subdata(in: payloadStart..<payloadEnd), isTerm))
                }
            }
        }

        func decompress(_ input: Data) -> Data {
            var output = Data()
            output.reserveCapacity(input.count * 2)
            unpack(input, into: &output, depth: 0)
            return output
        }

        private func unpack(_ data: Data, into output: inout Data, depth: Int) {
            guard depth < 32, !data.isEmpty else { return }
            let padded = data + Data(repeating: 0, count: 8)
            let bytes = [UInt8](padded)
            var bitsLeft = data.count * 8
            var pos = 0

            func read64(at bytePos: Int) -> UInt64 {
                var val: UInt64 = 0
                for k in 0..<8 {
                    let idx = bytePos + k
                    let b: UInt64 = idx < bytes.count ? UInt64(bytes[idx]) : 0
                    val = (val << 8) | b
                }
                return val
            }

            var x = read64(at: 0)
            var n = 32

            while true {
                while n <= 0 {
                    pos += 4
                    x = read64(at: pos)
                    n += 32
                }
                let code = UInt32(truncatingIfNeeded: x >> UInt64(n))
                let d1 = dict1[Int(code >> 24)]
                var codelen = d1.codelen
                var maxc = d1.maxcode

                if !d1.term {
                    while codelen < 32 && code < mincode[codelen] {
                        codelen += 1
                    }
                    if codelen <= 32 {
                        maxc = maxcode[codelen]
                    }
                }

                if codelen <= 0 || codelen > 32 { break }
                n -= codelen
                bitsLeft -= codelen
                if bitsLeft < 0 { break }

                let shift = 32 - codelen
                let r = Int((maxc &- code) >> UInt32(shift))
                guard r >= 0 && r < dictionary.count else { break }

                let entry = dictionary[r]
                if entry.isTerminal {
                    output.append(entry.data)
                } else {
                    unpack(entry.data, into: &output, depth: depth + 1)
                }
            }
        }
    }

    // MARK: - HTML Chapter Splitting

    private static func splitMOBIHTMLIntoChapters(_ html: String) -> [String] {
        guard !html.isEmpty else { return [] }

        // 1. Try splitting on <mbp:pagebreak .../>
        if let pbRegex = try? NSRegularExpression(pattern: #"<mbp:pagebreak\b[^>]*/?>"#, options: [.caseInsensitive]) {
            let ns = html as NSString
            let matches = pbRegex.matches(in: html, range: NSRange(location: 0, length: ns.length))
            if matches.count >= 1 {
                var segments: [String] = []
                var lastEnd = 0
                for match in matches {
                    let seg = ns.substring(with: NSRange(location: lastEnd, length: match.range.location - lastEnd))
                    if !seg.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        segments.append(seg)
                    }
                    lastEnd = match.range.location + match.range.length
                }
                if lastEnd < ns.length {
                    let tail = ns.substring(from: lastEnd)
                    if !tail.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        segments.append(tail)
                    }
                }
                if !segments.isEmpty {
                    return segments
                }
            }
        }

        // 2. Try splitting before <h1> / <h2> tags if multiple exist
        if let headingRegex = try? NSRegularExpression(pattern: #"(?=<h[12]\b[^>]*>)"#, options: [.caseInsensitive]) {
            let ns = html as NSString
            let matches = headingRegex.matches(in: html, range: NSRange(location: 0, length: ns.length))
            if matches.count >= 2 {
                var segments: [String] = []
                var lastPos = 0
                for match in matches {
                    if match.range.location > lastPos {
                        let seg = ns.substring(with: NSRange(location: lastPos, length: match.range.location - lastPos))
                        if !seg.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                            segments.append(seg)
                        }
                    }
                    lastPos = match.range.location
                }
                if lastPos < ns.length {
                    segments.append(ns.substring(from: lastPos))
                }
                if !segments.isEmpty {
                    return segments
                }
            }
        }

        return [html]
    }

    // MARK: - Binary Helpers

    private static func decodeString(_ data: Data, encoding: String.Encoding) -> String? {
        (String(data: data, encoding: encoding) ?? String(data: data, encoding: .utf8))?
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func isImageData(_ data: Data) -> Bool {
        guard data.count >= 4 else { return false }
        let b = [UInt8](data.prefix(4))
        return (b[0] == 0xFF && b[1] == 0xD8) || // JPEG
               (b[0] == 0x89 && b[1] == 0x50 && b[2] == 0x4E && b[3] == 0x47) || // PNG
               (b[0] == 0x47 && b[1] == 0x49 && b[2] == 0x46) || // GIF
               (b[0] == 0x52 && b[1] == 0x49 && b[2] == 0x46 && b[3] == 0x46)    // WEBP
    }

    @inline(__always)
    private static func readUInt16BE(_ data: Data, at offset: Int) -> UInt16 {
        let b0 = UInt16(data[data.startIndex + offset])
        let b1 = UInt16(data[data.startIndex + offset + 1])
        return (b0 << 8) | b1
    }

    @inline(__always)
    private static func readUInt32BE(_ data: Data, at offset: Int) -> UInt32 {
        let b0 = UInt32(data[data.startIndex + offset])
        let b1 = UInt32(data[data.startIndex + offset + 1])
        let b2 = UInt32(data[data.startIndex + offset + 2])
        let b3 = UInt32(data[data.startIndex + offset + 3])
        return (b0 << 24) | (b1 << 16) | (b2 << 8) | b3
    }
}
