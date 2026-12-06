import Foundation
import LaPlaceCore

// MARK: - Native Smart TXT Book Parser

/// Pure-Swift TXT parser with strict-UTF-8-first multi-encoding detection (UTF-8, GB18030/GBK,
/// UTF-16, Big5, Shift-JIS, Windows-1252, ISO-Latin-1), metadata extraction (`《Title》`/`作者：`),
/// configurable `ChapterSplitRule` regex chapter splitting, and 20,000-char line-safe chunk fallback.
public enum TXTParser {
    public static let fallbackChunkTargetChars = 20_000

    public struct DecodedTextResult: Sendable {
        public let text: String
        public let encodingName: String
    }

    // MARK: - Public Entry Points

    public static func extractMetadata(at url: URL) throws -> BookMetadata {
        guard FileManager.default.fileExists(atPath: url.path) else {
            throw BookEngineError.fileNotFound(url.path)
        }
        // Read prefix (up to 64 KB) for fast metadata extraction, or full file if smaller
        let data = try readFilePrefix(at: url, maxBytes: 65_536)
        let decoded = try decodeText(from: data)
        let normalized = decoded.text
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
        let (title, author, desc, lang) = extractMetadataFields(from: normalized, fileURL: url)
        return BookMetadata(
            title: title,
            author: author,
            description: desc,
            language: lang,
            format: .txt,
            coverImageData: nil
        )
    }

    public static func open(at url: URL, chapterSplitRule: ChapterSplitRule? = nil) throws -> ParsedBook {
        guard FileManager.default.fileExists(atPath: url.path) else {
            throw BookEngineError.fileNotFound(url.path)
        }
        let data = try Data(contentsOf: url, options: [.mappedIfSafe])
        let decoded = try decodeText(from: data)
        return parse(text: decoded.text, sourceURL: url, chapterSplitRule: chapterSplitRule)
    }

    public static func parse(
        text rawText: String,
        sourceURL: URL,
        chapterSplitRule: ChapterSplitRule? = nil
    ) -> ParsedBook {
        let normalized = rawText
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")

        let (title, author, desc, lang) = extractMetadataFields(from: normalized, fileURL: sourceURL)
        let metadata = BookMetadata(
            title: title,
            author: author,
            description: desc,
            language: lang,
            format: .txt,
            coverImageData: nil
        )

        let rawSections = splitIntoSections(normalized, rule: chapterSplitRule, fallbackTitle: title)
        var chapters: [BookChapter] = []
        var toc: [BookTOCItem] = []
        chapters.reserveCapacity(rawSections.count)
        toc.reserveCapacity(rawSections.count)

        let trimSet = Self.paragraphTrimCharacterSet
        for (idx, section) in rawSections.enumerated() {
            var blocks: [ContentBlock] = []
            let cleanTitle = section.title.trimmingCharacters(in: trimSet)
            if !cleanTitle.isEmpty {
                blocks.append(.heading(level: 1, text: cleanTitle))
            }
            for line in section.body.components(separatedBy: "\n") {
                let trimmed = line.trimmingCharacters(in: trimSet)
                if !trimmed.isEmpty {
                    if Self.isDecorativeDividerLine(trimmed) {
                        if case .horizontalRule = blocks.last {
                            continue
                        }
                        blocks.append(.horizontalRule)
                    } else {
                        blocks.append(.paragraph(runs: [TextRun(text: trimmed)]))
                    }
                }
            }
            if blocks.isEmpty {
                blocks.append(.paragraph(runs: [TextRun(text: cleanTitle.isEmpty ? section.title : cleanTitle)]))
            }

            let href = "txt-chapter-\(idx)"
            let plain = blocks.map(\.plainText).filter { !$0.isEmpty }.joined(separator: "\n")
            let chapter = BookChapter(
                id: href,
                index: idx,
                title: section.title,
                href: href,
                plainText: plain,
                blocks: blocks
            )
            chapters.append(chapter)
            toc.append(BookTOCItem(
                id: "toc-\(idx)",
                title: section.title,
                href: href,
                chapterIndex: idx,
                level: 0
            ))
        }

        return ParsedBook(
            sourceURL: sourceURL,
            metadata: metadata,
            toc: toc,
            chapters: chapters
        )
    }

    // MARK: - Smart Multi-Encoding Detection

    /// Detects and decodes text data cleanly.
    /// Strict UTF-8 validation runs BEFORE legacy encodings so valid European accented UTF-8
    /// (French/German/Spanish/etc.) is NEVER misclassified as GBK/GB18030.
    public static func decodeText(from data: Data) throws -> DecodedTextResult {
        if data.isEmpty {
            return DecodedTextResult(text: "", encodingName: "UTF-8")
        }

        let bytes = [UInt8](data.prefix(4))

        // 1. BOM checks
        if bytes.count >= 3 && bytes[0] == 0xEF && bytes[1] == 0xBB && bytes[2] == 0xBF {
            let body = data.dropFirst(3)
            if let s = String(data: body, encoding: .utf8) {
                return DecodedTextResult(text: s, encodingName: "UTF-8-BOM")
            }
        }
        if bytes.count >= 4 && bytes[0] == 0x00 && bytes[1] == 0x00 && bytes[2] == 0xFE && bytes[3] == 0xFF {
            if let s = String(data: data.dropFirst(4), encoding: .utf32BigEndian) {
                return DecodedTextResult(text: s, encodingName: "UTF-32BE")
            }
        }
        if bytes.count >= 4 && bytes[0] == 0xFF && bytes[1] == 0xFE && bytes[2] == 0x00 && bytes[3] == 0x00 {
            if let s = String(data: data.dropFirst(4), encoding: .utf32LittleEndian) {
                return DecodedTextResult(text: s, encodingName: "UTF-32LE")
            }
        }
        if bytes.count >= 2 && bytes[0] == 0xFF && bytes[1] == 0xFE {
            if let s = String(data: data.dropFirst(2), encoding: .utf16LittleEndian) {
                return DecodedTextResult(text: s, encodingName: "UTF-16LE")
            }
        }
        if bytes.count >= 2 && bytes[0] == 0xFE && bytes[1] == 0xFF {
            if let s = String(data: data.dropFirst(2), encoding: .utf16BigEndian) {
                return DecodedTextResult(text: s, encodingName: "UTF-16BE")
            }
        }

        // 2. BOM-less UTF-16 heuristic (frequent null bytes in alternating positions)
        if let utf16Guess = detectBOMlessUTF16(data) {
            return utf16Guess
        }

        // 3. Strict UTF-8 FIRST! (Guaranteed valid for ASCII, European accented UTF-8, CJK UTF-8, Emoji)
        if let utf8 = String(data: data, encoding: .utf8) {
            return DecodedTextResult(text: utf8, encodingName: "UTF-8")
        }

        // 4. Legacy non-UTF-8 encodings via CoreFoundation CFStringConvertEncodingToNSStringEncoding
        let gb18030 = cfEncoding(.GB_18030_2000)
        let big5 = cfEncoding(.big5_HKSCS_1999)
        let shiftJIS = cfEncoding(.shiftJIS)
        let eucKR = cfEncoding(.EUC_KR)

        let candidates: [(name: String, encoding: String.Encoding)] = [
            ("GB18030", gb18030),
            ("Shift-JIS", shiftJIS),
            ("Big5", big5),
            ("EUC-KR", eucKR),
            ("Windows-1252", .windowsCP1252),
            ("ISO-Latin-1", .isoLatin1)
        ]

        // Score decodable candidates on a line-aligned prefix (up to 64 KB) so multi-byte CJK chars are NEVER split
        let sample = data.count > 65_536 ? trimToSafeLineBoundary(data.prefix(65_536)) : data
        var bestCandidate: (name: String, encoding: String.Encoding, score: Double)?

        for candidate in candidates {
            guard let decodedSample = decodeSampleSafely(sample, encoding: candidate.encoding) else {
                continue
            }
            // Verify full data also decodes without failing (or accept partial cleanly)
            let score = scoreDecodedText(decodedSample, encodingName: candidate.name)
            if bestCandidate == nil || score > bestCandidate!.score {
                bestCandidate = (candidate.name, candidate.encoding, score)
            }
        }

        if let winner = bestCandidate, let fullText = String(data: data, encoding: winner.encoding) {
            return DecodedTextResult(text: fullText, encodingName: winner.name)
        }
        if let gbText = String(data: data, encoding: gb18030) {
            return DecodedTextResult(text: gbText, encodingName: "GB18030")
        }
        if let latin = String(data: data, encoding: .isoLatin1) {
            return DecodedTextResult(text: latin, encodingName: "ISO-Latin-1")
        }

        throw BookEngineError.encodingFailed("无法解码文本文件")
    }

    private static func cfEncoding(_ cf: CFStringEncodings) -> String.Encoding {
        String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(cf.rawValue)))
    }

    private static func detectBOMlessUTF16(_ data: Data) -> DecodedTextResult? {
        let sampleCount = min(data.count, 512)
        guard sampleCount >= 8 else { return nil }
        var evenNulls = 0
        var oddNulls = 0
        for idx in 0..<sampleCount {
            if data[data.startIndex + idx] == 0 {
                if idx % 2 == 0 { evenNulls += 1 } else { oddNulls += 1 }
            }
        }
        let threshold = sampleCount / 6
        if oddNulls > threshold && evenNulls < oddNulls / 4 {
            if let s = String(data: data, encoding: .utf16LittleEndian) {
                return DecodedTextResult(text: s, encodingName: "UTF-16LE")
            }
        }
        if evenNulls > threshold && oddNulls < evenNulls / 4 {
            if let s = String(data: data, encoding: .utf16BigEndian) {
                return DecodedTextResult(text: s, encodingName: "UTF-16BE")
            }
        }
        return nil
    }

    private static let commonSimplifiedChinese: Set<Character> = Set(
        "的一是不了人我在有他这为之大来以个中上们到说国和地也子时道出而要于就下得可你年生自会那后能对着事其里所去行过家十用发天如然作方成者多日都三小军二无同么经法当起与好看学进种将还分此心前面又定见只主没公从知动现开长明已体情把高实向问力理正机手分给话回体章卷节回集诗古书名作者简介前言序目录春秋冬夏山水风花雪月草木城河鸟星海天云夜梦影声光色白黑红青金银玉龙凤剑道心意感时泪别恨惊深远近高低大小多少前后左右上下内外东西南北"
    )

    private static let commonTraditionalChinese: Set<Character> = Set(
        "這為國說時來會經發動對開長門問間關見點無從樣當實進還過後裡個們師記寫話語讀聽體機電氣車東風馬鳥魚龍華萬與專業義樂習變讓認識請謝歡愛夢畫歲歷史詩詞傳統總結線網絡編輯書學紅樓夢卷節章傳記觀點應應該際現實"
    )

    private static let commonKoreanHangul: Set<Character> = Set(
        "이가은는을를의에다하고지서로한수있것그사람들보되나도어기자리정일제장적으인대시전성중과와안못더만야요니까면데게때문생각알말없좋같크작많새우내너저하세입니안녕국테스시작끝"
    )

    private static let commonJapaneseHiragana: Set<Character> = Set(
        "のはにをがでてとたしるいうんあえおかきくけこさすせそたちつてとなぬねまみむめもやゆよらりるれろわ"
    )

    private static let cjkPunctuationSet: Set<Character> = Set(
        "，。、；：？！《》“”‘’（）【】—…·「」『』〔〕"
    )

    private static func scoreDecodedText(_ text: String, encodingName: String) -> Double {
        var commonCJK = 0
        var commonSimpHits = 0
        var commonTradHits = 0
        var hiragana = 0
        var commonHiraganaHits = 0
        var katakana = 0
        var halfwidthKatakana = 0
        var hangul = 0
        var commonHangulHits = 0
        var latinAccented = 0
        var cjkPunct = 0
        var weirdSymbols = 0
        var controlOrBad = 0
        var rareOrPrivate = 0
        var asciiSpaces = 0
        var totalNonASCII = 0

        for ch in text {
            if ch == " " { asciiSpaces += 1 }
            if cjkPunctuationSet.contains(ch) { cjkPunct += 1 }
            if commonSimplifiedChinese.contains(ch) { commonSimpHits += 1 }
            if commonTraditionalChinese.contains(ch) { commonTradHits += 1 }
            if commonKoreanHangul.contains(ch) { commonHangulHits += 1 }
            if commonJapaneseHiragana.contains(ch) { commonHiraganaHits += 1 }

            guard let scalar = ch.unicodeScalars.first else { continue }
            let v = scalar.value
            if v >= 0x80 { totalNonASCII += 1 }

            if v == 0xFFFD {
                controlOrBad += 8
            } else if v < 0x20 && v != 0x09 && v != 0x0A && v != 0x0D {
                controlOrBad += 4
            } else if v >= 0x4E00 && v <= 0x9FFF {
                commonCJK += 1
            } else if v >= 0x3400 && v <= 0x4DBF {
                // CJK Extension A (rare in ordinary novels, frequent in garbled decodings)
                rareOrPrivate += 2
            } else if v >= 0x3040 && v <= 0x309F {
                hiragana += 1
            } else if v >= 0x30A0 && v <= 0x30FF {
                katakana += 1
            } else if v >= 0xFF61 && v <= 0xFF9F {
                halfwidthKatakana += 1
            } else if v >= 0xAC00 && v <= 0xD7AF {
                hangul += 1
            } else if v >= 0x00C0 && v <= 0x024F {
                latinAccented += 1
            } else if (v >= 0xE000 && v <= 0xF8FF) || (v >= 0x0080 && v <= 0x009F) || (v >= 0xF900 && v <= 0xFAFF) {
                rareOrPrivate += 3
            } else if (v >= 0x2500 && v <= 0x26FF) || (v >= 0x0370 && v <= 0x04FF) || (v >= 0x2100 && v <= 0x24FF) {
                // Box drawing, Greek/Cyrillic, arrows/math symbols often emitted by wrong CJK codepages
                weirdSymbols += 1
            }
        }

        var score: Double = 0

        switch encodingName {
        case "GB18030":
            // Simplified Chinese: strong weight on common simplified hanzi + Chinese punctuation + clean CJK
            score = Double(commonCJK) * 2.5
                + Double(commonSimpHits) * 5.0
                + Double(cjkPunct) * 6.0
                - Double(hangul) * 4.0
                - Double(hiragana + katakana) * 2.0
                - Double(halfwidthKatakana) * 6.0
                - Double(weirdSymbols) * 4.0

        case "Big5":
            // Traditional Chinese: reward traditional-specific vocabulary and CJK punctuation
            score = Double(commonCJK) * 2.3
                + Double(commonTradHits) * 5.2
                + Double(cjkPunct) * 6.0
                - Double(hangul) * 4.0
                - Double(hiragana + katakana) * 2.0
                - Double(halfwidthKatakana) * 6.0
                - Double(weirdSymbols) * 4.0

        case "Shift-JIS":
            // Real Japanese always contains Hiragana; penalize CJK/half-width-katakana without Hiragana
            let kanaTotal = hiragana + katakana
            score = Double(commonHiraganaHits) * 6.5
                + Double(hiragana) * 3.0
                + Double(katakana) * 2.0
                + Double(commonCJK) * 1.4
                + Double(cjkPunct) * 4.0
                - Double(halfwidthKatakana) * 6.0
                - Double(weirdSymbols) * 4.0
            if kanaTotal == 0 && commonCJK > 0 {
                score -= Double(commonCJK) * 3.0
            }

        case "EUC-KR":
            // Genuine Korean text is overwhelmingly common Hangul syllables with very few Hanja.
            // GBK Chinese misdecoded as EUC-KR produces ~50% random rare Hangul + ~50% random Hanja!
            let commonHangulRatio = hangul > 0 ? Double(commonHangulHits) / Double(hangul) : 0.0
            let hanjaMixRatio = (hangul + commonCJK) > 0 ? Double(commonCJK) / Double(hangul + commonCJK) : 0.0
            score = Double(commonHangulHits) * 6.5
                + Double(hangul) * (commonHangulRatio >= 0.25 ? 2.6 : 0.4)
                + Double(asciiSpaces) * 0.6
                - Double(commonCJK) * (hanjaMixRatio > 0.20 ? 3.5 : 0.5)
                - Double(weirdSymbols) * 4.0
            if hangul > 4 && commonHangulHits == 0 {
                score -= Double(hangul) * 3.0
            }

        case "Windows-1252":
            score = Double(latinAccented) * 2.5 - Double(rareOrPrivate) * 2.5 - Double(weirdSymbols) * 2.0

        case "ISO-Latin-1":
            score = Double(latinAccented) * 2.0 - Double(rareOrPrivate) * 3.0 - Double(weirdSymbols) * 2.0

        default:
            break
        }

        score -= Double(controlOrBad) * 12.0
        score -= Double(rareOrPrivate) * 5.0

        // Small tie-break preference for GB18030 if totalNonASCII is pure CJK
        if encodingName == "GB18030" && totalNonASCII > 0 && commonCJK > 0 && hangul == 0 && hiragana == 0 {
            score += 0.5
        }
        return score
    }

    // MARK: - Decorative Divider Detection

    private static let decorativeDividerCharacters: Set<Character> = Set(
        "_=-*—–~·━─═―－＿＝＊～"
    )

    private static let decorativeDividerWhitespace: Set<Character> = Set(
        " \t\u{3000}\u{2002}\u{2003}\u{00A0}"
    )

    /// Detects lines made purely of `>= 4` decorative divider characters (plus optional whitespace),
    /// e.g. `________`, `========`, `--------`, `————————`, so they render as refined `.horizontalRule`
    /// section breaks instead of raw indented punctuation walls.
    static func isDecorativeDividerLine(_ trimmed: String) -> Bool {
        guard trimmed.count >= 4 else { return false }
        var dividerCharCount = 0
        for ch in trimmed {
            if decorativeDividerCharacters.contains(ch) {
                dividerCharCount += 1
            } else if decorativeDividerWhitespace.contains(ch) {
                continue
            } else {
                return false
            }
        }
        return dividerCharCount >= 4
    }

    // MARK: - Metadata Extraction (Filename + Strict Pre-Synopsis / Pre-Chapter Header Scan)

    private static let libraryTimestampSuffixRegex = try! NSRegularExpression(pattern: #"_\d{10,14}$"#)
    private static let filenameBookBracketRegex = try! NSRegularExpression(pattern: #"《([^》]+)》"#)
    private static let filenameParenAuthorRegex = try! NSRegularExpression(
        pattern: #"^(.+?)\s*[（(]\s*(?:作者|著|author|by)\s*[：:]?\s*([^）)]+?)\s*[）)]$"#,
        options: [.caseInsensitive]
    )
    private static let filenameTrailingAuthorRegex = try! NSRegularExpression(
        pattern: #"^(.+?)[_\s]+(?:作者|著|author)\s*[：:]\s*(.+)$"#,
        options: [.caseInsensitive]
    )
    private static let filenameByAuthorRegex = try! NSRegularExpression(
        pattern: #"^(.+?)\s+by\s+(.+)$"#,
        options: [.caseInsensitive]
    )
    private static let filenameSpacedDashRegex = try! NSRegularExpression(pattern: #"[ \t\u3000]+[-—–][ \t\u3000]+"#)
    private static let filenameNumericRangeRegex = try! NSRegularExpression(pattern: #"^\d+(?:\s*[-~—–]\s*\d+)?$"#)
    private static let filenameVolumeSuffixRegex = try! NSRegularExpression(
        pattern: #"^(?:第[一二三四五六七八九十零〇百千万两0-9]+[卷部册辑篇季章回]|(?:vol\.?|volume|part|book|season|ep\.?|episode)\s*\d+.*)$"#,
        options: [.caseInsensitive]
    )
    private static let filenameAfterBookAuthorLabelRegex = try! NSRegularExpression(
        pattern: #"^(?:作者|著|author)\s*[：:]\s*(.+)$"#,
        options: [.caseInsensitive]
    )
    private static let filenameAfterBookByRegex = try! NSRegularExpression(
        pattern: #"^by\s+(.+)$"#,
        options: [.caseInsensitive]
    )
    private static let filenameAfterBookDashRegex = try! NSRegularExpression(pattern: #"^[-—–]\s*(.+)$"#)

    private static let synopsisStartRegex = try! NSRegularExpression(
        pattern: #"^(?:简介|簡介|内容简介|內容簡介|内容提要|作品简介|文案|description|summary)(?:\s*[：:]\s*(.*)|\s*)$"#,
        options: [.caseInsensitive]
    )
    private static let explicitTitleKeyRegex = try! NSRegularExpression(
        pattern: #"^(?:书名|書名|作品名|小说名|title)\s*[：:]\s*(.+)$"#,
        options: [.caseInsensitive]
    )
    private static let explicitAuthorKeyRegex = try! NSRegularExpression(
        pattern: #"^(?:作者|著|author|by)\s*[：:]\s*(.+)$"#,
        options: [.caseInsensitive]
    )
    private static let standaloneBookTitleRegex = try! NSRegularExpression(pattern: #"^《([^》]{1,60})》$"#)

    private static let filenameNonAuthorTags: Set<String> = [
        "完结", "全本", "精校", "精校版", "校对", "校对版", "无删减", "未删节",
        "番外全", "全集", "合集", "修订版", "典藏版", "珍藏版", "完整版", "txt"
    ]

    private static let adBannerKeywords: [String] = [
        "整理", "下载", "群", "版权", "http://", "https://", "www.",
        "【", "】", "盗版", "正版", "私聊", "免费提取", "提醒您"
    ]

    private static func extractMetadataFields(from text: String, fileURL: URL) -> (title: String, author: String, description: String, language: String?) {
        let rawStem = fileURL.deletingPathExtension().lastPathComponent
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanedStem = stripLibraryTimestampSuffix(from: rawStem)

        let parsedFilename = parseFilenameMetadata(cleanedStem)
        var title = parsedFilename.title
        var author = parsedFilename.author
        let hasStructuredFilenameTitle = parsedFilename.hasStructuredTitle
        var description = ""

        // Scan only header prefix (up to 64 KB / 50 non-empty lines) before synopsis & before first chapter
        let headerChunk = String(text.prefix(65_536))
        let lineTrimSet = Self.paragraphTrimCharacterSet.union(.newlines)

        var nonEmptyCount = 0
        var inSynopsis = false
        var synopsisLines: [String] = []
        var synopsisCharCount = 0
        var blanksAfterSynopsisStart = 0
        var previousCleanLine: String? = nil
        var blanksSincePreviousLine = 0

        for rawLine in headerChunk.components(separatedBy: "\n") {
            let trimmed = rawLine.trimmingCharacters(in: lineTrimSet)
            if trimmed.isEmpty {
                if inSynopsis {
                    if !synopsisLines.isEmpty {
                        // Blank-section transition ends multi-line synopsis
                        break
                    } else {
                        blanksAfterSynopsisStart += 1
                        if blanksAfterSynopsisStart >= 2 {
                            break
                        }
                    }
                } else {
                    blanksSincePreviousLine += 1
                }
                continue
            }

            nonEmptyCount += 1
            if nonEmptyCount > 50 {
                break
            }

            // Stop header scanning completely if a chapter heading line is encountered
            if isHeaderStoppingChapterLine(trimmed: trimmed, rawLine: rawLine) {
                break
            }

            if inSynopsis {
                if isDecorativeDividerLine(trimmed) {
                    break
                }
                if synopsisLines.count < 8 && synopsisCharCount < 400 {
                    let remaining = 400 - synopsisCharCount
                    let piece = trimmed.count > remaining ? String(trimmed.prefix(remaining)) : trimmed
                    if !piece.isEmpty {
                        synopsisLines.append(piece)
                        synopsisCharCount += piece.count + 1
                    }
                }
                if synopsisLines.count >= 8 || synopsisCharCount >= 400 {
                    break
                }
                continue
            }

            // Detect synopsis start line — once synopsis starts, STOP scanning for title or author!
            if let synopsisRemainder = matchSynopsisStart(in: trimmed) {
                inSynopsis = true
                if !synopsisRemainder.isEmpty {
                    let piece = synopsisRemainder.count > 400
                        ? String(synopsisRemainder.prefix(400))
                        : synopsisRemainder
                    synopsisLines.append(piece)
                    synopsisCharCount += piece.count + 1
                }
                previousCleanLine = nil
                continue
            }

            var consumedAsMetadata = false

            // 1. Explicit `书名：` / `書名：` / `作品名：` / `小说名：` / `title:`
            if let explicitTitle = firstMatchGroup(in: trimmed, regex: explicitTitleKeyRegex) {
                consumedAsMetadata = true
                let cleaned = stripBookTitleBrackets(explicitTitle)
                if !cleaned.isEmpty && cleaned.count <= 80 && !isLikelyAdOrGroupTag(cleaned) {
                    if (!hasStructuredFilenameTitle || isGenericOrNumericStem(cleanedStem)) && title.isEmpty {
                        title = cleaned
                    }
                }
            }

            // 2. Explicit `作者：` / `著：` / `author:` / `by:` (explicit colon REQUIRED!)
            if let explicitAuthor = firstMatchGroup(in: trimmed, regex: explicitAuthorKeyRegex) {
                consumedAsMetadata = true
                let cleaned = cleanAuthorName(explicitAuthor)
                if !cleaned.isEmpty && cleaned.count <= 60 {
                    if author.isEmpty {
                        author = cleaned
                    }
                    // Title-immediately-above-Author heuristic
                    if !hasStructuredFilenameTitle && title.isEmpty,
                       blanksSincePreviousLine <= 1,
                       let prev = previousCleanLine,
                       isValidTitleAboveAuthor(prev) {
                        title = stripBookTitleBrackets(prev)
                    }
                }
            }

            // 3. Standalone `^《Title》$` (ONLY entire line, NEVER embedded in a sentence!)
            if !consumedAsMetadata && !hasStructuredFilenameTitle && title.isEmpty {
                if let standaloneTitle = firstMatchGroup(in: trimmed, regex: standaloneBookTitleRegex) {
                    let cleaned = standaloneTitle.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !cleaned.isEmpty && !isLikelyAdOrGroupTag(cleaned) {
                        title = cleaned
                        consumedAsMetadata = true
                    }
                }
            }

            if consumedAsMetadata || isDecorativeDividerLine(trimmed) || isLikelyAdOrGroupBanner(trimmed) {
                previousCleanLine = nil
            } else {
                previousCleanLine = trimmed
            }
            blanksSincePreviousLine = 0
        }

        if !synopsisLines.isEmpty {
            description = synopsisLines.joined(separator: "\n")
        }

        if title.isEmpty {
            title = cleanedStem.isEmpty ? rawStem : cleanedStem
        }

        // Quick language heuristic
        let sample = String(text.prefix(1500))
        let cjkCount = sample.unicodeScalars.filter { $0.value >= 0x4E00 && $0.value <= 0x9FFF }.count
        let language: String? = cjkCount > 20 ? "zh" : "en"

        return (title, author, description, language)
    }

    private static func stripLibraryTimestampSuffix(from stem: String) -> String {
        let ns = stem as NSString
        guard let match = libraryTimestampSuffixRegex.firstMatch(in: stem, range: NSRange(location: 0, length: ns.length)),
              match.range.location > 0 else {
            return stem
        }
        let stripped = ns.substring(to: match.range.location).trimmingCharacters(in: .whitespacesAndNewlines)
        return stripped.isEmpty ? stem : stripped
    }

    private static func parseFilenameMetadata(_ stem: String) -> (title: String, author: String, hasStructuredTitle: Bool) {
        let trimmed = stem.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return ("", "", false) }
        let ns = trimmed as NSString

        // 1. `《书名》` + optional author (`作者：X`, `- X`, `by X`, `（作者：X）`)
        if let bookMatch = filenameBookBracketRegex.firstMatch(in: trimmed, range: NSRange(location: 0, length: ns.length)),
           bookMatch.numberOfRanges >= 2 {
            let bookTitle = ns.substring(with: bookMatch.range(at: 1)).trimmingCharacters(in: .whitespacesAndNewlines)
            if !bookTitle.isEmpty {
                let afterIndex = bookMatch.range.location + bookMatch.range.length
                let afterRaw = afterIndex < ns.length
                    ? ns.substring(from: afterIndex).trimmingCharacters(in: .whitespacesAndNewlines)
                    : ""
                let parsedAuthor = parseAuthorFromFilenameRemainder(afterRaw)
                return (bookTitle, parsedAuthor, true)
            }
        }

        // 2. `书名（作者：X）` / `书名(作者:X)`
        if let match = filenameParenAuthorRegex.firstMatch(in: trimmed, range: NSRange(location: 0, length: ns.length)),
           match.numberOfRanges >= 3 {
            let left = stripBookTitleBrackets(ns.substring(with: match.range(at: 1)))
            let right = cleanAuthorName(ns.substring(with: match.range(at: 2)))
            if !left.isEmpty && !right.isEmpty && right.count <= 60 {
                return (left, right, true)
            }
        }

        // 3. `书名 作者：X` / `书名_作者：X`
        if let match = filenameTrailingAuthorRegex.firstMatch(in: trimmed, range: NSRange(location: 0, length: ns.length)),
           match.numberOfRanges >= 3 {
            let left = stripBookTitleBrackets(ns.substring(with: match.range(at: 1)))
            let right = cleanAuthorName(ns.substring(with: match.range(at: 2)))
            if !left.isEmpty && !right.isEmpty && right.count <= 60 {
                return (left, right, true)
            }
        }

        // 4. `Title by Author`
        if let match = filenameByAuthorRegex.firstMatch(in: trimmed, range: NSRange(location: 0, length: ns.length)),
           match.numberOfRanges >= 3 {
            let left = stripBookTitleBrackets(ns.substring(with: match.range(at: 1)))
            let right = cleanAuthorName(ns.substring(with: match.range(at: 2)))
            if !left.isEmpty && !right.isEmpty && right.count <= 60 && !isNonAuthorFilenameSuffix(right) {
                return (left, right, true)
            }
        }

        // 5. `书名 - 作者` / `书名 — 作者` / `书名 – 作者` (split on LAST spaced dash)
        let dashMatches = filenameSpacedDashRegex.matches(in: trimmed, range: NSRange(location: 0, length: ns.length))
        if let lastDash = dashMatches.last {
            let left = stripBookTitleBrackets(ns.substring(to: lastDash.range.location))
            let rightStart = lastDash.range.location + lastDash.range.length
            let right = rightStart < ns.length
                ? cleanAuthorName(ns.substring(from: rightStart))
                : ""
            if !left.isEmpty && !right.isEmpty && right.count <= 60 && !isNonAuthorFilenameSuffix(right) {
                return (left, right, true)
            }
        }

        return ("", "", false)
    }

    private static func parseAuthorFromFilenameRemainder(_ remainder: String) -> String {
        guard !remainder.isEmpty else { return "" }
        let unwrapped = remainder
            .trimmingCharacters(in: CharacterSet(charactersIn: " \t\u{3000}_（）()【】[]"))
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard !unwrapped.isEmpty else { return "" }

        if let labeled = firstMatchGroup(in: unwrapped, regex: filenameAfterBookAuthorLabelRegex) {
            let cleaned = cleanAuthorName(labeled)
            if !cleaned.isEmpty && cleaned.count <= 60 { return cleaned }
        }
        if let byAuthor = firstMatchGroup(in: unwrapped, regex: filenameAfterBookByRegex) {
            let cleaned = cleanAuthorName(byAuthor)
            if !cleaned.isEmpty && cleaned.count <= 60 && !isNonAuthorFilenameSuffix(cleaned) { return cleaned }
        }
        if let dashed = firstMatchGroup(in: unwrapped, regex: filenameAfterBookDashRegex) {
            let cleaned = cleanAuthorName(dashed)
            if !cleaned.isEmpty && cleaned.count <= 60 && !isNonAuthorFilenameSuffix(cleaned) { return cleaned }
        }
        return ""
    }

    private static func isNonAuthorFilenameSuffix(_ text: String) -> Bool {
        let lower = text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if lower.isEmpty { return true }
        if filenameNonAuthorTags.contains(lower) { return true }
        let ns = text as NSString
        let full = NSRange(location: 0, length: ns.length)
        if filenameNumericRangeRegex.firstMatch(in: text, range: full) != nil { return true }
        if filenameVolumeSuffixRegex.firstMatch(in: text, range: full) != nil { return true }
        return false
    }

    private static func isGenericOrNumericStem(_ stem: String) -> Bool {
        let trimmed = stem.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty { return true }
        let lower = trimmed.lowercased()
        if trimmed.allSatisfy({ $0.isNumber || $0 == "_" || $0 == "-" }) { return true }
        let genericPrefixes = ["temp", "tmp", "book", "novel", "untitled", "download", "doc", "file", "new"]
        for prefix in genericPrefixes {
            if lower == prefix || lower.hasPrefix(prefix + "_") || lower.hasPrefix(prefix + "-") || lower.hasPrefix(prefix + " ") {
                return true
            }
        }
        return false
    }

    private static func stripBookTitleBrackets(_ raw: String) -> String {
        var s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.hasPrefix("《") && s.hasSuffix("》") && s.count >= 2 {
            s = String(s.dropFirst().dropLast()).trimmingCharacters(in: .whitespacesAndNewlines)
        }
        return s
    }

    private static func cleanAuthorName(_ raw: String) -> String {
        raw.trimmingCharacters(in: CharacterSet(charactersIn: " \t\u{3000}/|[]【】（）()"))
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func isLikelyAdOrGroupTag(_ text: String) -> Bool {
        let lower = text.lowercased()
        return lower.contains("整理") || lower.contains("下载") || lower.contains("群")
            || lower.contains("版权") || lower.contains("http") || lower.contains("www.")
    }

    private static func isLikelyAdOrGroupBanner(_ text: String) -> Bool {
        let lower = text.lowercased()
        return adBannerKeywords.contains { lower.contains($0) }
    }

    private static func isValidTitleAboveAuthor(_ line: String) -> Bool {
        let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, trimmed.count <= 40 else { return false }
        if isLikelyAdOrGroupBanner(trimmed) { return false }
        if trimmed.hasSuffix("。") || trimmed.hasSuffix("；") || trimmed.contains("：") || trimmed.contains(":") {
            return false
        }
        return true
    }

    private static func matchSynopsisStart(in line: String) -> String? {
        let ns = line as NSString
        guard let match = synopsisStartRegex.firstMatch(in: line, range: NSRange(location: 0, length: ns.length)) else {
            return nil
        }
        if match.numberOfRanges >= 2 {
            let r = match.range(at: 1)
            if r.location != NSNotFound {
                return ns.substring(with: r).trimmingCharacters(in: .whitespacesAndNewlines)
            }
        }
        return ""
    }

    private static func isHeaderStoppingChapterLine(trimmed: String, rawLine: String) -> Bool {
        if matchesTierAHeading(trimmed: trimmed, rawLine: rawLine) {
            return true
        }
        if parseTierBCandidate(trimmed: trimmed, rawLine: rawLine) != nil {
            return true
        }
        return false
    }

    private static func firstMatchGroup(in text: String, regex: NSRegularExpression) -> String? {
        let ns = text as NSString
        guard let match = regex.firstMatch(in: text, range: NSRange(location: 0, length: ns.length)),
              match.numberOfRanges >= 2 else {
            return nil
        }
        let range = match.range(at: 1)
        guard range.location != NSNotFound else { return nil }
        return ns.substring(with: range).trimmingCharacters(in: .whitespacesAndNewlines)
    }

    // MARK: - Smart Multi-Tier Chapter Splitting & 20,000-Char Line-Safe Fallback

    private struct RawSection {
        let title: String
        let body: String
    }

    private struct TierBCandidate {
        let lineIndex: Int
        let charOffset: Int
        let title: String
        let volumePrefix: String
        let chapterPart: String
    }

    private struct TierCCandidate {
        let lineIndex: Int
        let charOffset: Int
        let title: String
        let number: Int
    }

    /// Tier A — Standard Chinese & English chapter headings (strict full-word structural titles,
    /// case-sensitive Roman numerals so prose words like `did`/`mild`/`civil` never match).
    private static let tierAStandardHeadingRegex = try! NSRegularExpression(
        pattern: #"^(?:(?:(?:第[一二三四五六七八九十零〇百千万两0-9]+[卷部篇册辑]|卷[一二三四五六七八九十零〇百千万两0-9]+|【[^】]{1,20}】|☆[、.\s]*|[^\s，。？！；、“”‘’\"'：:]{1,16}[ \t\u3000]+)\s*)?第[一二三四五六七八九十零〇百千万两0-9]+[章回节卷部篇集幕话](?:$|[\s：:.\-—、（）()【】\[「『《].*)|卷[一二三四五六七八九十零〇百千万两0-9]+(?:$|[\s：:.\-—、（）()【】\[].*)|(?:序章|序言|序幕|序|楔子|引子|前言|尾声|终章|后记|番外(?:篇)?[0-9一二三四五六七八九十]*)(?:$|[\s：:.\-—、0-9一二三四五六七八九十].*)|(?i:chapter|chap\.?|vol\.?|volume|part|book|episode|stage|act)(?:\s*\d+|(?:\s+|(?<=\.))(?-i:[IVXLCDM]+)|\s+(?i:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve))(?:$|[\s:：.\-—].*)|(?i:prologue|epilogue)(?:$|[\s:：.\-—].*))$"#
    )

    /// Tier A supplement for unspaced Chinese `第一章初遇` / `第1回风起` when unindented & concise.
    private static let tierAUnspacedZhangHuiRegex = try! NSRegularExpression(
        pattern: #"^(?:(?:【[^】]{1,20}】|☆[、.\s]*)\s*)?第[一二三四五六七八九十零〇百千万两0-9]+[章回][^\s，。？！；：:.\-—、].*$"#
    )

    /// Tier B — `Volume : Chapter` (`卷名 : 章节名`) format with spaces around `:`/`：`.
    private static let tierBVolumeColonRegex = try! NSRegularExpression(
        pattern: #"^([^\s：:][^：:]{0,42}?)\s+[：:]\s+(\S.{0,75})$"#
    )

    /// Checks whether Tier B's right-hand chapter title starts with a digit, Chinese numeral, or chapter marker.
    private static let tierBRightMarkerRegex = try! NSRegularExpression(
        pattern: #"^(?:\d|第[一二三四五六七八九十零〇百千万两0-9]+[章回节卷部篇集幕话]|[一二三四五六七八九十零〇百千万两]+[\.、．\s：:]|(?:序[章言幕]?|楔子|引子|前言|尾声|终章|后记|番外)|(?i:chapter|chap\.?|part|vol\.?|volume|ep\.?|episode|prologue|epilogue)\b)"#
    )

    /// Tier C — Standalone Arabic numbered chapters (`1. 标题`, `001 标题`, `1、标题`).
    private static let tierCArabicNumberedRegex = try! NSRegularExpression(
        pattern: #"^(\d{1,4})(?:[\.、．](?!\d)|[ \t\u3000]+)\s*(\S.*)$"#
    )

    /// Tier C — Standalone Chinese numbered chapters (`一、标题`, `二. 标题`, `十：标题`).
    private static let tierCChineseNumberedRegex = try! NSRegularExpression(
        pattern: #"^([一二三四五六七八九十零〇百千万两]{1,7})[\.、．：:]\s*(\S.*)$"#
    )

    private static let tierBRejectedLeftPrefixes: [String] = [
        "作者", "简介", "簡介", "书名", "書名", "本书由", "本群", "http", "https", "www."
    ]

    private static let dialogueOpeningChars: Set<Character> = Set("“\"「『‘'")

    private static func splitIntoSections(_ text: String, rule: ChapterSplitRule?, fallbackTitle: String) -> [RawSection] {
        let lines = text.components(separatedBy: "\n")

        var headingIndices: [(lineIndex: Int, title: String)] = []

        if let rule, rule.id != ChapterSplitRule.defaultRuleId {
            // Explicit non-default rule chosen by caller/user: strictly respect that exact regex.
            let preserveLeading = (rule.id == "volume_colon_chapter") || rule.pattern.hasPrefix("^[^")
            if let regex = try? rule.makeRegex() {
                headingIndices = findHeadingLines(in: lines, regex: regex, preserveLeadingWhitespace: preserveLeading)
            }
        } else {
            // Default Smart Multi-Tier Mode (`rule == nil || rule.id == ChapterSplitRule.defaultRuleId`)
            let tierA = findTierAHeadings(in: lines)

            if !tierA.isEmpty && !(text.count >= 30_000 && tierA.count < 3) {
                headingIndices = tierA
            } else {
                // Tier B: `Volume : Chapter` (`卷名 : 章节名`) when Tier A found 0 hits
                // or suspiciously few (< 3) hits on a long (>= 30,000-char) book.
                let tierB = findTierBHeadings(in: lines, totalTextLength: text.count)
                if !tierB.isEmpty && (tierA.isEmpty || tierB.count > tierA.count) {
                    headingIndices = tierB
                } else if !tierA.isEmpty {
                    headingIndices = tierA
                } else {
                    // Tier C: Standalone numbered chapters (`1. 标题` / `001 标题` / `1、标题` / `一、标题`)
                    headingIndices = findTierCHeadings(in: lines)
                }
            }
        }

        // If a tier or explicit rule matched chapters, slice cleanly
        if !headingIndices.isEmpty {
            var sections: [RawSection] = []

            // Optional preface before first chapter heading
            let firstHeadingLine = headingIndices[0].lineIndex
            if firstHeadingLine > 0 {
                let prefaceText = lines[0..<firstHeadingLine].joined(separator: "\n")
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                if !prefaceText.isEmpty {
                    sections.append(RawSection(title: fallbackTitle, body: prefaceText))
                }
            }

            for i in 0..<headingIndices.count {
                let startLine = headingIndices[i].lineIndex
                let endLine = (i + 1 < headingIndices.count) ? headingIndices[i + 1].lineIndex : lines.count
                let bodyLines = (startLine + 1 < endLine) ? lines[(startLine + 1)..<endLine] : []
                let body = bodyLines.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
                sections.append(RawSection(title: headingIndices[i].title, body: body))
            }

            return sections
        }

        // Tier D Fallback: line-safe 20,000-char chunking if text is long, otherwise single chapter
        if text.count <= fallbackChunkTargetChars {
            return [RawSection(title: fallbackTitle, body: text)]
        }

        return splitLineSafeChunks(lines: lines, targetChars: fallbackChunkTargetChars, baseTitle: fallbackTitle)
    }

    private static func isIndentedLine(_ rawLine: String) -> Bool {
        if rawLine.hasPrefix("\u{3000}") || rawLine.hasPrefix("\t") || rawLine.hasPrefix("  ") {
            return true
        }
        return false
    }

    private static func isLikelyProseSentence(trimmed: String, rawLine: String) -> Bool {
        if trimmed.count > 70 { return true }
        if let first = trimmed.first, dialogueOpeningChars.contains(first) { return true }

        let endsWithChinesePeriod = trimmed.hasSuffix("。") || trimmed.hasSuffix("。”") || trimmed.hasSuffix("。」")
        if endsWithChinesePeriod && (trimmed.count > 35 || isIndentedLine(rawLine)) {
            return true
        }
        // Multiple complete Chinese sentences on one line are prose, not a heading
        if let periodIdx = trimmed.firstIndex(of: "。"),
           trimmed.index(after: periodIdx) < trimmed.endIndex {
            let afterPeriod = trimmed[trimmed.index(after: periodIdx)...]
            if afterPeriod.contains(where: { !Self.dialogueOpeningChars.contains($0) && $0 != "”" && $0 != "」" && $0 != "）" && $0 != ")" }) {
                return true
            }
        }
        return false
    }

    private static func matchesTierAHeading(trimmed: String, rawLine: String) -> Bool {
        guard !trimmed.isEmpty, trimmed.count <= 70 else { return false }
        guard !isLikelyProseSentence(trimmed: trimmed, rawLine: rawLine) else { return false }
        let ns = trimmed as NSString
        let full = NSRange(location: 0, length: ns.length)

        if tierAStandardHeadingRegex.firstMatch(in: trimmed, range: full) != nil {
            return true
        }
        if !isIndentedLine(rawLine),
           trimmed.count <= 30,
           !trimmed.contains("。"),
           !trimmed.contains("，"),
           !trimmed.contains("；"),
           tierAUnspacedZhangHuiRegex.firstMatch(in: trimmed, range: full) != nil {
            return true
        }
        return false
    }

    private static func findTierAHeadings(in lines: [String]) -> [(lineIndex: Int, title: String)] {
        var matches: [(Int, String)] = []
        let trimSet = Self.paragraphTrimCharacterSet
        for (idx, line) in lines.enumerated() {
            let trimmed = line.trimmingCharacters(in: trimSet)
            guard !trimmed.isEmpty, trimmed.count <= 70 else { continue }
            if matchesTierAHeading(trimmed: trimmed, rawLine: line) {
                matches.append((idx, trimmed))
            }
        }
        return matches
    }

    private static func parseTierBCandidate(trimmed: String, rawLine: String) -> (volumePrefix: String, chapterPart: String)? {
        guard !isIndentedLine(rawLine) else { return nil }
        guard !trimmed.isEmpty, trimmed.count <= 90 else { return nil }
        let ns = trimmed as NSString
        guard let match = tierBVolumeColonRegex.firstMatch(in: trimmed, range: NSRange(location: 0, length: ns.length)),
              match.numberOfRanges >= 3 else {
            return nil
        }
        let left = ns.substring(with: match.range(at: 1)).trimmingCharacters(in: .whitespacesAndNewlines)
        let right = ns.substring(with: match.range(at: 2)).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !left.isEmpty, !right.isEmpty else { return nil }

        // Reject metadata/ad lines, quotes/parens, or prose sentences on the left side
        if left.contains("。") { return nil }
        if let first = left.first,
           first == "“" || first == "\"" || first == "「" || first == "（" || first == "(" {
            return nil
        }
        let leftLower = left.lowercased()
        if tierBRejectedLeftPrefixes.contains(where: { leftLower.hasPrefix($0) }) {
            return nil
        }
        return (left, right)
    }

    private static func findTierBHeadings(in lines: [String], totalTextLength: Int) -> [(lineIndex: Int, title: String)] {
        var candidates: [TierBCandidate] = []
        let trimSet = Self.paragraphTrimCharacterSet
        var charOffset = 0

        for (idx, line) in lines.enumerated() {
            let currentOffset = charOffset
            charOffset += line.count + 1

            let trimmed = line.trimmingCharacters(in: trimSet)
            guard let parsed = parseTierBCandidate(trimmed: trimmed, rawLine: line) else { continue }
            candidates.append(TierBCandidate(
                lineIndex: idx,
                charOffset: currentOffset,
                title: trimmed,
                volumePrefix: parsed.volumePrefix,
                chapterPart: parsed.chapterPart
            ))
        }

        // Structural validation (zero false positives!)
        guard candidates.count >= 3 else { return [] }

        var volumeCounts: [String: Int] = [:]
        var rightMarkerCount = 0
        for cand in candidates {
            volumeCounts[cand.volumePrefix, default: 0] += 1
            let nsRight = cand.chapterPart as NSString
            if tierBRightMarkerRegex.firstMatch(in: cand.chapterPart, range: NSRange(location: 0, length: nsRight.length)) != nil {
                rightMarkerCount += 1
            }
        }

        let hasRepeatingVolume = volumeCounts.values.contains { $0 >= 2 }
        let rightMarkerRatio = Double(rightMarkerCount) / Double(candidates.count)
        guard hasRepeatingVolume || rightMarkerRatio >= 0.5 else { return [] }

        let totalSpan = candidates.last!.charOffset - candidates.first!.charOffset
        let avgDistance = Double(totalSpan) / Double(candidates.count - 1)

        if avgDistance < 150.0 {
            // For normal/long documents, strictly enforce >= 150-char average distance.
            guard totalTextLength < 1_500, avgDistance >= 40.0 else { return [] }
            // On tiny synthetic inputs, require real non-empty body lines between every pair of candidates
            // and reject sentence-ending dialogue/script lines unless right-hand titles are chapter-numbered.
            for i in 0..<(candidates.count - 1) {
                let start = candidates[i].lineIndex + 1
                let end = candidates[i + 1].lineIndex
                let hasBody = start < end && lines[start..<end].contains { !$0.trimmingCharacters(in: trimSet).isEmpty }
                if !hasBody { return [] }
            }
            if rightMarkerRatio < 0.5 && candidates.contains(where: { $0.chapterPart.hasSuffix("。") }) {
                return []
            }
        }

        return candidates.map { ($0.lineIndex, $0.title) }
    }

    private static func findTierCHeadings(in lines: [String]) -> [(lineIndex: Int, title: String)] {
        var candidates: [TierCCandidate] = []
        let trimSet = Self.paragraphTrimCharacterSet
        var charOffset = 0

        for (idx, line) in lines.enumerated() {
            let currentOffset = charOffset
            charOffset += line.count + 1

            guard !isIndentedLine(line) else { continue }
            let trimmed = line.trimmingCharacters(in: trimSet)
            guard !trimmed.isEmpty, trimmed.count <= 50 else { continue }
            if isDecorativeDividerLine(trimmed) || isLikelyAdOrGroupBanner(trimmed) { continue }
            if trimmed.count > 25 && (trimmed.hasSuffix("。") || trimmed.hasSuffix("。”") || trimmed.hasSuffix("。」")) {
                continue
            }
            if let periodIdx = trimmed.firstIndex(of: "。"),
               trimmed.index(after: periodIdx) < trimmed.endIndex {
                continue
            }

            let ns = trimmed as NSString
            let full = NSRange(location: 0, length: ns.length)

            if let match = tierCArabicNumberedRegex.firstMatch(in: trimmed, range: full),
               match.numberOfRanges >= 3,
               let num = Int(ns.substring(with: match.range(at: 1))) {
                let rest = ns.substring(with: match.range(at: 2))
                if rest.unicodeScalars.contains(where: { CharacterSet.letters.contains($0) }) {
                    candidates.append(TierCCandidate(lineIndex: idx, charOffset: currentOffset, title: trimmed, number: num))
                }
            } else if let match = tierCChineseNumberedRegex.firstMatch(in: trimmed, range: full),
                      match.numberOfRanges >= 3,
                      let num = parseChineseNumeral(ns.substring(with: match.range(at: 1))) {
                let rest = ns.substring(with: match.range(at: 2))
                if rest.unicodeScalars.contains(where: { CharacterSet.letters.contains($0) }) {
                    candidates.append(TierCCandidate(lineIndex: idx, charOffset: currentOffset, title: trimmed, number: num))
                }
            }
        }

        guard candidates.count >= 3 else { return [] }

        // Median character gap >= 300 chars ensures in-text `1. ... 2. ... 3. ...` lists NEVER split!
        var gaps: [Int] = []
        gaps.reserveCapacity(candidates.count - 1)
        for i in 0..<(candidates.count - 1) {
            gaps.append(candidates[i + 1].charOffset - candidates[i].charOffset)
        }
        gaps.sort()
        let medianGap = gaps[gaps.count / 2]
        guard medianGap >= 300 else { return [] }

        // Predominantly monotonic numbering (>= 70% strictly increasing transitions)
        let totalTransitions = candidates.count - 1
        var increasingCount = 0
        var hasUnitStep = false
        for i in 0..<totalTransitions {
            let diff = candidates[i + 1].number - candidates[i].number
            if diff > 0 {
                increasingCount += 1
                if diff == 1 { hasUnitStep = true }
            }
        }
        let requiredIncreasing = Int(ceil(Double(totalTransitions) * 0.7))
        guard increasingCount >= requiredIncreasing else { return [] }
        guard (candidates.first?.number ?? 999) <= 10 || hasUnitStep else { return [] }

        return candidates.map { ($0.lineIndex, $0.title) }
    }

    private static func parseChineseNumeral(_ text: String) -> Int? {
        let digits: [Character: Int] = [
            "零": 0, "〇": 0, "一": 1, "二": 2, "两": 2, "三": 3, "四": 4,
            "五": 5, "六": 6, "七": 7, "八": 8, "九": 9
        ]
        let units: [Character: Int] = ["十": 10, "百": 100, "千": 1000, "万": 10_000]

        var total = 0
        var section = 0
        var current = 0
        var seenDigitOrUnit = false

        for ch in text {
            if let d = digits[ch] {
                current = d
                seenDigitOrUnit = true
            } else if let u = units[ch] {
                seenDigitOrUnit = true
                if u == 10_000 {
                    section = (section + (current == 0 && section == 0 ? 1 : current)) * u
                    total += section
                    section = 0
                    current = 0
                } else {
                    let factor = (current == 0 && u == 10 && section == 0 && total == 0) ? 1 : current
                    section += factor * u
                    current = 0
                }
            } else {
                return nil
            }
        }
        guard seenDigitOrUnit else { return nil }
        let result = total + section + current
        return result > 0 ? result : nil
    }

    /// Strips ASCII spaces/tabs plus CJK full-width ideographic spaces (`\u{3000}`), em/en spaces,
    /// NBSP, and stray BOM (`\u{FEFF}`) so TXT novels get consistent `style.indent` without double-indenting.
    private static let paragraphTrimCharacterSet = CharacterSet.whitespaces.union(
        CharacterSet(charactersIn: "\u{3000}\u{2002}\u{2003}\u{00A0}\u{FEFF}")
    )

    private static func findHeadingLines(
        in lines: [String],
        regex: NSRegularExpression,
        preserveLeadingWhitespace: Bool = false
    ) -> [(lineIndex: Int, title: String)] {
        var matches: [(Int, String)] = []
        let trimSet = Self.paragraphTrimCharacterSet
        for (idx, line) in lines.enumerated() {
            let trimmed = line.trimmingCharacters(in: trimSet)
            guard !trimmed.isEmpty, trimmed.count <= 120 else { continue }
            let target: String
            if preserveLeadingWhitespace {
                var stripped = line
                if stripped.hasPrefix("\u{FEFF}") {
                    stripped.removeFirst()
                }
                while let last = stripped.unicodeScalars.last, trimSet.contains(last) {
                    stripped.unicodeScalars.removeLast()
                }
                target = stripped
            } else {
                target = trimmed
            }
            let ns = target as NSString
            if regex.firstMatch(in: target, range: NSRange(location: 0, length: ns.length)) != nil {
                matches.append((idx, trimmed))
            }
        }
        return matches
    }

    private static func splitLineSafeChunks(lines: [String], targetChars: Int, baseTitle: String) -> [RawSection] {
        var chunks: [RawSection] = []
        var buffer: [String] = []
        var currentCount = 0

        for line in lines {
            let lineLen = line.count + 1
            if currentCount > 0 && currentCount + lineLen > targetChars {
                let partNum = chunks.count + 1
                chunks.append(RawSection(
                    title: "\(baseTitle) (\(partNum))",
                    body: buffer.joined(separator: "\n")
                ))
                buffer.removeAll(keepingCapacity: true)
                currentCount = 0
            }
            buffer.append(line)
            currentCount += lineLen
        }

        if !buffer.isEmpty {
            let partNum = chunks.count + 1
            let title = chunks.isEmpty ? baseTitle : "\(baseTitle) (\(partNum))"
            chunks.append(RawSection(title: title, body: buffer.joined(separator: "\n")))
        }

        return chunks
    }

    private static func readFilePrefix(at url: URL, maxBytes: Int) throws -> Data {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        let raw = (try handle.read(upToCount: maxBytes)) ?? Data()
        if raw.count >= maxBytes {
            return trimToSafeLineBoundary(raw)
        }
        return raw
    }

    /// Trims a truncated byte prefix back to the last newline within its trailing 2 KB
    /// so multi-byte UTF-8 / GB18030 / Big5 / Shift-JIS / EUC-KR characters are never cut in half.
    private static func trimToSafeLineBoundary(_ prefix: Data) -> Data {
        guard prefix.count > 64 else { return prefix }
        let searchStart = max(0, prefix.count - 2048)
        for idx in stride(from: prefix.count - 1, through: searchStart, by: -1) {
            if prefix[prefix.startIndex + idx] == 0x0A { // '\n'
                return prefix.subdata(in: prefix.startIndex..<(prefix.startIndex + idx + 1))
            }
        }
        return prefix
    }

    private static func decodeSampleSafely(_ sample: Data, encoding: String.Encoding) -> String? {
        if let s = String(data: sample, encoding: encoding) { return s }
        // Trim up to 3 trailing bytes in case a single-line sample ended mid-character
        for drop in 1...min(3, max(1, sample.count - 1)) {
            if let s = String(data: sample.dropLast(drop), encoding: encoding) { return s }
        }
        return nil
    }
}
