import Foundation

// MARK: - Parsed HTML Chapter Result

public struct ParsedHTMLDocument: Sendable {
    public let title: String?
    public let blocks: [ContentBlock]
    public let footnotes: [String: String]
    public let plainText: String
    public let firstImageSource: String?
    public let blockStyles: [Int: BlockVisualStyle]
    public let anchorBlockIndices: [String: Int]
    public let fontFaces: [CSSFontFaceRule]

    public init(
        title: String?,
        blocks: [ContentBlock],
        footnotes: [String: String],
        plainText: String,
        firstImageSource: String?,
        blockStyles: [Int: BlockVisualStyle] = [:],
        anchorBlockIndices: [String: Int] = [:],
        fontFaces: [CSSFontFaceRule] = []
    ) {
        self.title = title
        self.blocks = blocks
        self.footnotes = footnotes
        self.plainText = plainText
        self.firstImageSource = firstImageSource
        self.blockStyles = blockStyles
        self.anchorBlockIndices = anchorBlockIndices
        self.fontFaces = fontFaces
    }
}

// MARK: - Secure Pure-Swift XHTML / HTML Parser

/// Secure, 100% native XHTML/HTML parser backed by `CSSStyleEngine` that converts book chapters into
/// structured `ContentBlock`s + `BlockVisualStyle`s.
/// Extracts `<link rel="stylesheet">` and `<style>` CSS into `CSSStyleEngine` while strictly stripping
/// `<script>`, `<iframe>`, `<object>`, `<embed>`, and `javascript:` URLs — zero WebKit / zero JS execution.
public enum HTMLContentParser {
    public typealias ImageResolver = (_ src: String, _ attributes: [String: String]) -> Data?
    public typealias StylesheetResolver = (_ href: String, _ basePath: String?) -> (css: String, resolvedPath: String)?

    private static let ignoredSubtreeTags: Set<String> = [
        "script", "style", "noscript", "iframe", "object", "embed", "applet", "template",
        "canvas", "audio", "video", "button", "select", "textarea", "option", "optgroup"
    ]

    private static let voidTags: Set<String> = [
        "area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta",
        "param", "source", "track", "wbr", "mbp:pagebreak"
    ]

    private static let standardBlockTags: Set<String> = [
        "p", "div", "section", "article", "aside", "header", "footer", "main", "nav",
        "address", "center", "dl", "dt", "dd", "details", "summary",
        "h1", "h2", "h3", "h4", "h5", "h6",
        "blockquote", "pre", "ul", "ol", "li", "table", "figure", "figcaption",
        "hr", "hgroup", "fieldset", "legend", "search"
    ]

    private static let nonInheritableBoxWrapperTags: Set<String> = [
        "html", "body", "section", "article", "main", "nav", "ul", "ol", "dl", "table", "tbody", "thead", "tfoot"
    ]

    // MARK: - Public Entry Points

    public static func parse(
        data: Data,
        encoding: String.Encoding = .utf8,
        imageResolver: ImageResolver? = nil
    ) -> ParsedHTMLDocument {
        parse(
            data: data,
            encoding: encoding,
            externalCSS: [],
            stylesheetResolver: nil,
            imageResolver: imageResolver
        )
    }

    public static func parse(
        data: Data,
        encoding: String.Encoding = .utf8,
        externalCSS: [String] = [],
        stylesheetResolver: StylesheetResolver? = nil,
        imageResolver: ImageResolver? = nil
    ) -> ParsedHTMLDocument {
        let html = decodeHTMLData(data, preferredEncoding: encoding)
        return parse(
            html: html,
            externalCSS: externalCSS,
            stylesheetResolver: stylesheetResolver,
            imageResolver: imageResolver
        )
    }

    public static func parse(
        html: String,
        imageResolver: ImageResolver? = nil
    ) -> ParsedHTMLDocument {
        parse(
            html: html,
            externalCSS: [],
            stylesheetResolver: nil,
            imageResolver: imageResolver
        )
    }

    public static func parse(
        html: String,
        externalCSS: [String] = [],
        stylesheetResolver: StylesheetResolver? = nil,
        imageResolver: ImageResolver? = nil
    ) -> ParsedHTMLDocument {
        guard !html.isEmpty else {
            return ParsedHTMLDocument(title: nil, blocks: [], footnotes: [:], plainText: "", firstImageSource: nil)
        }

        // 1. Build CSSStyleEngine from externalCSS + document <link rel="stylesheet"> + inline <style> tags
        let cssEngine = buildCSSEngine(
            from: html,
            externalCSS: externalCSS,
            stylesheetResolver: stylesheetResolver
        )

        // 2. Try strict XMLParser on sanitized XHTML (entities & bare `&` normalized, scripts/styles stripped)
        let sanitizedXML = sanitizeXHTMLForXMLParser(html)
        if let xmlData = sanitizedXML.data(using: .utf8) {
            let delegate = XHTMLSAXBuilder(cssEngine: cssEngine, imageResolver: imageResolver)
            let parser = XMLParser(data: xmlData)
            parser.shouldProcessNamespaces = false
            parser.shouldReportNamespacePrefixes = false
            parser.shouldResolveExternalEntities = false // Prevents XXE!
            parser.delegate = delegate
            if parser.parse(), (!delegate.blocks.isEmpty || delegate.firstImageSource != nil) {
                return delegate.buildResult()
            }
        }

        // 3. Robust pure-Swift HTML tokenizer fallback sharing the EXACT same CSSStyleEngine + BlockAccumulator
        return parseWithHTMLTokenizer(html, cssEngine: cssEngine, imageResolver: imageResolver)
    }

    // MARK: - Encoding-Aware HTML Data Decoder

    public static func decodeHTMLData(_ data: Data, preferredEncoding: String.Encoding = .utf8) -> String {
        guard !data.isEmpty else { return "" }

        // Check BOM first
        let prefix = [UInt8](data.prefix(4))
        if prefix.count >= 3 && prefix[0] == 0xEF && prefix[1] == 0xBB && prefix[2] == 0xBF {
            if let s = String(data: data.dropFirst(3), encoding: .utf8) { return s }
        }
        if prefix.count >= 2 && prefix[0] == 0xFF && prefix[1] == 0xFE {
            if let s = String(data: data.dropFirst(2), encoding: .utf16LittleEndian) { return s }
        }
        if prefix.count >= 2 && prefix[0] == 0xFE && prefix[1] == 0xFF {
            if let s = String(data: data.dropFirst(2), encoding: .utf16BigEndian) { return s }
        }

        // Inspect ASCII header for declared charset (`encoding="..."` or `charset=...`)
        let headData = data.prefix(1024)
        if let asciiHead = String(data: headData, encoding: .isoLatin1),
           let declared = detectDeclaredEncoding(in: asciiHead),
           let decoded = String(data: data, encoding: declared) {
            return decoded
        }

        if let s = String(data: data, encoding: preferredEncoding) {
            return s
        }
        if let s = String(data: data, encoding: .utf8) {
            return s
        }
        let gb18030 = String.Encoding(
            rawValue: CFStringConvertEncodingToNSStringEncoding(
                CFStringEncoding(CFStringEncodings.GB_18030_2000.rawValue)
            )
        )
        if let s = String(data: data, encoding: gb18030) {
            return s
        }
        return String(data: data, encoding: .windowsCP1252)
            ?? String(data: data, encoding: .isoLatin1)
            ?? String(decoding: data, as: UTF8.self)
    }

    private static func detectDeclaredEncoding(in head: String) -> String.Encoding? {
        let patterns = [
            #"<\?xml[^>]*encoding\s*=\s*['"]([^'"]+)['"]"#,
            #"<meta[^>]*charset\s*=\s*['"]?\s*([A-Za-z0-9._-]+)"#
        ]
        for pat in patterns {
            guard let regex = try? NSRegularExpression(pattern: pat, options: [.caseInsensitive]) else { continue }
            let ns = head as NSString
            if let match = regex.firstMatch(in: head, range: NSRange(location: 0, length: ns.length)),
               match.numberOfRanges >= 2 {
                let r = match.range(at: 1)
                if r.location != NSNotFound {
                    let name = ns.substring(with: r).trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                    if let enc = stringEncoding(forIANACharset: name) {
                        return enc
                    }
                }
            }
        }
        return nil
    }

    public static func stringEncoding(forIANACharset rawName: String) -> String.Encoding? {
        let name = rawName.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        switch name {
        case "utf-8", "utf8": return .utf8
        case "utf-16", "utf16": return .utf16
        case "utf-16le": return .utf16LittleEndian
        case "utf-16be": return .utf16BigEndian
        case "gb18030", "gbk", "gb2312", "gb_2312-80", "cp936", "x-gbk":
            return String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.GB_18030_2000.rawValue)))
        case "big5", "big5-hkscs", "cp950":
            return String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.big5_HKSCS_1999.rawValue)))
        case "shift_jis", "shift-jis", "sjis", "cp932", "ms932":
            return String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.shiftJIS.rawValue)))
        case "euc-kr", "cp949", "ks_c_5601-1987":
            return String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.EUC_KR.rawValue)))
        case "windows-1251", "cp1251":
            return .windowsCP1251
        case "windows-1252", "cp1252":
            return .windowsCP1252
        case "koi8-r", "koi8r":
            return String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.KOI8_R.rawValue)))
        case "iso-8859-1", "latin1", "latin-1":
            return .isoLatin1
        case "iso-8859-2", "latin2":
            return .isoLatin2
        default:
            let cfEnc = CFStringConvertIANACharSetNameToEncoding(name as CFString)
            if cfEnc != kCFStringEncodingInvalidId {
                return String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(cfEnc))
            }
            return nil
        }
    }

    // MARK: - CSS Extraction (<link> + <style>)

    private static func buildCSSEngine(
        from html: String,
        externalCSS: [String],
        stylesheetResolver: StylesheetResolver?
    ) -> CSSStyleEngine {
        let engine = CSSStyleEngine()
        for css in externalCSS where !css.isEmpty {
            engine.addStylesheet(css, basePath: nil, importResolver: stylesheetResolver)
        }

        // Remove comments and <script> before scanning for <link> and <style>
        var scanSource = html
        if scanSource.contains("<!--"),
           let commentRegex = try? NSRegularExpression(pattern: #"<!--[\s\S]*?-->"#, options: []) {
            scanSource = commentRegex.stringByReplacingMatches(
                in: scanSource,
                range: NSRange(scanSource.startIndex..., in: scanSource),
                withTemplate: ""
            )
        }
        if let scriptRegex = try? NSRegularExpression(pattern: #"<script\b[^>]*>[\s\S]*?</script>"#, options: [.caseInsensitive]) {
            scanSource = scriptRegex.stringByReplacingMatches(
                in: scanSource,
                range: NSRange(scanSource.startIndex..., in: scanSource),
                withTemplate: ""
            )
        }

        // Extract <link ...> and <style ...>...</style> in exact document order
        let pattern = #"<link\b([^>]*)/?>|<style\b[^>]*>([\s\S]*?)</style>"#
        guard let regex = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive]) else {
            return engine
        }
        let ns = scanSource as NSString
        let matches = regex.matches(in: scanSource, range: NSRange(location: 0, length: ns.length))
        for match in matches {
            let linkAttrsRange = match.range(at: 1)
            let styleBodyRange = match.range(at: 2)

            if linkAttrsRange.location != NSNotFound, let resolver = stylesheetResolver {
                let rawAttrs = ns.substring(with: linkAttrsRange)
                let attrs = parseLightweightAttributes(rawAttrs)
                let rel = (attrs["rel"] ?? "").lowercased()
                let type = (attrs["type"] ?? "").lowercased()
                let href = attrs["href"] ?? ""
                let isStylesheet = rel.contains("stylesheet") || type == "text/css" || href.lowercased().hasSuffix(".css")
                if isStylesheet, !href.isEmpty, let loaded = resolver(href, nil) {
                    engine.addStylesheet(loaded.css, basePath: loaded.resolvedPath, importResolver: stylesheetResolver)
                }
            } else if styleBodyRange.location != NSNotFound {
                var cssText = ns.substring(with: styleBodyRange)
                cssText = cssText
                    .replacingOccurrences(of: "<![CDATA[", with: "")
                    .replacingOccurrences(of: "]]>", with: "")
                if !cssText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    engine.addStylesheet(cssText, basePath: nil, importResolver: stylesheetResolver)
                }
            }
        }
        return engine
    }

    private static func parseLightweightAttributes(_ raw: String) -> [String: String] {
        var result: [String: String] = [:]
        guard let regex = try? NSRegularExpression(
            pattern: #"([A-Za-z0-9_:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))"#,
            options: []
        ) else { return result }
        let ns = raw as NSString
        for m in regex.matches(in: raw, range: NSRange(location: 0, length: ns.length)) {
            let key = ns.substring(with: m.range(at: 1)).lowercased()
            let val: String
            if m.range(at: 2).location != NSNotFound {
                val = ns.substring(with: m.range(at: 2))
            } else if m.range(at: 3).location != NSNotFound {
                val = ns.substring(with: m.range(at: 3))
            } else if m.range(at: 4).location != NSNotFound {
                val = ns.substring(with: m.range(at: 4))
            } else {
                val = ""
            }
            result[key] = decodeHTMLEntities(val)
        }
        return result
    }

    // MARK: - HTML Entity Decoder & XML Pre-Sanitizer

    public static func decodeHTMLEntities(_ input: String) -> String {
        guard input.contains("&") else { return input }
        var output = ""
        output.reserveCapacity(input.count)
        let scalars = Array(input.unicodeScalars)
        let count = scalars.count
        var i = 0

        while i < count {
            if scalars[i] == "&" {
                var semi = i + 1
                let maxSearch = min(count, i + 16)
                while semi < maxSearch && scalars[semi] != ";" && scalars[semi] != "&" && scalars[semi] != " " {
                    semi += 1
                }
                if semi < maxSearch && scalars[semi] == ";" {
                    let entityName = String(String.UnicodeScalarView(scalars[(i + 1)..<semi]))
                    if let decoded = decodeSingleEntity(entityName) {
                        output.append(decoded)
                        i = semi + 1
                        continue
                    }
                }
            }
            output.unicodeScalars.append(scalars[i])
            i += 1
        }
        return output
    }

    private static func decodeSingleEntity(_ entity: String) -> String? {
        if entity.hasPrefix("#x") || entity.hasPrefix("#X") {
            if let code = UInt32(entity.dropFirst(2), radix: 16), let scalar = UnicodeScalar(code) {
                return String(scalar)
            }
            return nil
        }
        if entity.hasPrefix("#") {
            if let code = UInt32(entity.dropFirst(1), radix: 10), let scalar = UnicodeScalar(code) {
                return String(scalar)
            }
            return nil
        }
        return namedEntities[entity] ?? namedEntities[entity.lowercased()]
    }

    internal static func sanitizeXHTMLForXMLParser(_ html: String) -> String {
        // Strip DOCTYPE (prevents DTD errors/XXE) and raw <script>/<style>/<noscript> blocks before XMLParser
        var s = html
        if let regex = try? NSRegularExpression(pattern: #"<!DOCTYPE[^>]*>"#, options: [.caseInsensitive]) {
            s = regex.stringByReplacingMatches(in: s, range: NSRange(s.startIndex..., in: s), withTemplate: "")
        }
        if let regex = try? NSRegularExpression(pattern: #"<(script|style|noscript)\b[^>]*>[\s\S]*?</\1>"#, options: [.caseInsensitive]) {
            s = regex.stringByReplacingMatches(in: s, range: NSRange(s.startIndex..., in: s), withTemplate: "")
        }
        // Replace non-XML named HTML entities with numeric references and escape bare `&` so XMLParser never aborts
        guard s.contains("&") else { return s }
        var out = ""
        out.reserveCapacity(s.count)
        let scalars = Array(s.unicodeScalars)
        let n = scalars.count
        var i = 0
        while i < n {
            if scalars[i] == "&" {
                var j = i + 1
                let limit = min(n, i + 16)
                while j < limit && scalars[j] != ";" && scalars[j] != "&" && scalars[j] != " " && scalars[j] != "<" && scalars[j] != "\n" && scalars[j] != "\r" {
                    j += 1
                }
                if j < limit && scalars[j] == ";" {
                    let name = String(String.UnicodeScalarView(scalars[(i + 1)..<j]))
                    if name == "amp" || name == "lt" || name == "gt" || name == "quot" || name == "apos" {
                        out.append("&" + name + ";")
                        i = j + 1
                        continue
                    } else if name.hasPrefix("#"), isValidNumericEntity(name) {
                        out.append("&" + name + ";")
                        i = j + 1
                        continue
                    } else if let resolved = namedEntities[name] ?? namedEntities[name.lowercased()],
                              let firstScalar = resolved.unicodeScalars.first {
                        out.append("&#\(firstScalar.value);")
                        i = j + 1
                        continue
                    }
                }
                // Bare ampersand -> escape for XMLParser
                out.append("&amp;")
                i += 1
                continue
            }
            out.unicodeScalars.append(scalars[i])
            i += 1
        }
        return out
    }

    private static func isValidNumericEntity(_ name: String) -> Bool {
        if name.hasPrefix("#x") || name.hasPrefix("#X") {
            let hex = name.dropFirst(2)
            return !hex.isEmpty && UInt32(hex, radix: 16).flatMap(UnicodeScalar.init) != nil
        }
        if name.hasPrefix("#") {
            let dec = name.dropFirst(1)
            return !dec.isEmpty && UInt32(dec, radix: 10).flatMap(UnicodeScalar.init) != nil
        }
        return false
    }

    private static func sanitizeHref(_ raw: String?) -> String? {
        guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else {
            return nil
        }
        let cleaned = trimmed.filter { !$0.isNewline && $0 != "\t" }
        let lower = cleaned.lowercased()
        if lower.hasPrefix("javascript:") || lower.hasPrefix("vbscript:") || lower.hasPrefix("data:text/html") {
            return nil
        }
        return cleaned
    }

    private static func extractCodeLanguage(from attributes: [String: String]) -> String? {
        if let lang = attributes["data-lang"] ?? attributes["data-language"] ?? attributes["lang"], !lang.isEmpty {
            return lang
        }
        if let cls = attributes["class"] {
            for token in cls.split(separator: " ") {
                let s = String(token).lowercased()
                if s.hasPrefix("language-") { return String(s.dropFirst("language-".count)) }
                if s.hasPrefix("lang-") { return String(s.dropFirst("lang-".count)) }
                if s.hasPrefix("brush:") { return String(s.dropFirst("brush:".count)) }
            }
        }
        return nil
    }

    private static func normalizeInlineWhitespace(_ text: String, preserveNewlines: Bool = false) -> String {
        if preserveNewlines { return text }
        var result = ""
        result.reserveCapacity(text.count)
        var lastWasSpace = false
        for ch in text {
            if ch == "\n" || ch == "\r" || ch == "\t" || ch == " " {
                if !lastWasSpace {
                    result.append(" ")
                    lastWasSpace = true
                }
            } else {
                result.append(ch)
                lastWasSpace = false
            }
        }
        return result
    }

    // MARK: - Shared CSS-Aware Block State Machine

    private final class BlockAccumulator {
        struct ElementFrame {
            let localTag: String
            let domNode: CSSDOMNode
            let style: CSSComputedStyle
            var childElementCount: Int = 0
            var lastChildTag: String?
            var lastChildClasses: [String] = []
            let hiddenByCSS: Bool
            let isEffectiveBlock: Bool
            let elementId: String?
            let openedHeading: Bool
            let openedPre: Bool
            let openedBlockquote: Bool
            let openedList: Bool
            let openedListItem: Bool
            let openedFootnote: Bool
            let openedTable: Bool
            let openedTableCell: Bool
            let openedFigure: Bool
            let openedFigCaption: Bool
            let openedSVG: Bool
            let openedRuby: Bool
            let prevLinkHref: String?
            let prevFootnoteRef: String?
            let boldInc: Bool
            let italicInc: Bool
            let underlineInc: Bool
            let strikeInc: Bool
            let codeInc: Bool
            let supInc: Bool
        }

        struct ActiveListItem {
            let ordered: Bool
            let index: Int
            let nestingLevel: Int
            let listStyleNone: Bool
            let frameStyle: CSSComputedStyle
            let wrapperBoxStyle: CSSComputedStyle?
            var childBoxStyle: CSSComputedStyle? = nil
            let elementId: String?
            var runs: [TextRun] = []
            var didFlushHeadingLine: Bool = false
        }

        let cssEngine: CSSStyleEngine
        let imageResolver: ImageResolver?
        var title: String?
        var blocks: [ContentBlock] = []
        var blockStyles: [Int: BlockVisualStyle] = [:]
        var anchorBlockIndices: [String: Int] = [:]
        var footnotes: [String: String] = [:]
        var firstImageSource: String?

        var elementStack: [ElementFrame] = []
        var ignoredDepth = 0
        var hiddenDepth = 0
        var svgDepth = 0
        var inHead = false
        var inTitle = false
        var titleBuffer = ""

        // Active block contexts
        var headingLevel: Int?
        var headingBuffer = ""
        var headingStyle: CSSComputedStyle?
        var headingWrapperBox: CSSComputedStyle?
        var headingElementId: String?
        var headingInnerColorHex: String?

        var inPre = false
        var preLanguage: String?
        var preBuffer = ""
        var preElementId: String?

        var inBlockquote = false
        var blockquoteRuns: [TextRun] = []
        var blockquoteStyle: CSSComputedStyle?
        var blockquoteElementId: String?

        var listStack: [(ordered: Bool, count: Int, listStyleNone: Bool)] = []
        var listItemStack: [ActiveListItem] = []

        var inFootnote = false
        var footnoteId = ""
        var footnoteBuffer = ""

        // Table state
        var inTable = false
        var tableHeaders: [String] = []
        var tableRows: [[String]] = []
        var currentRow: [String] = []
        var currentCellIsHeader = false
        var inTableCell = false
        var cellBuffer = ""
        var tableElementId: String?

        // Figure caption state
        var inFigure = false
        var pendingFigureImage: (data: Data, alt: String, elementId: String?)?
        var inFigCaption = false
        var figCaptionBuffer = ""

        // Inline style state
        var boldDepth = 0
        var italicDepth = 0
        var underlineDepth = 0
        var strikeDepth = 0
        var codeDepth = 0
        var supDepth = 0
        var activeLinkHref: String?
        var activeFootnoteRef: String?

        // Ruby state
        var inRuby = false
        var inRT = false
        var inRP = false
        var rubyBaseBuffer = ""
        var rubyTextBuffer = ""

        // Current paragraph runs & owning block metadata
        var currentRuns: [TextRun] = []
        var currentParagraphOwnerStyle: CSSComputedStyle?
        var currentParagraphWrapperBox: CSSComputedStyle?
        var currentParagraphOwnerTag: String?
        var currentParagraphElementId: String?
        var currentParagraphIsBlockLink: Bool = false

        init(cssEngine: CSSStyleEngine, imageResolver: ImageResolver?) {
            self.cssEngine = cssEngine
            self.imageResolver = imageResolver
        }

        // MARK: - Block Emission Helpers

        private func appendBlock(
            _ block: ContentBlock,
            visualStyle: BlockVisualStyle? = nil,
            anchorIds: [String] = []
        ) {
            let idx = blocks.count
            blocks.append(block)
            if var vs = visualStyle, !vs.isEmpty {
                if vs.elementId == nil, let firstAnchor = anchorIds.first {
                    vs.elementId = firstAnchor
                }
                blockStyles[idx] = vs
            } else if let firstAnchor = anchorIds.first {
                blockStyles[idx] = BlockVisualStyle(elementId: firstAnchor)
            }
            for aid in anchorIds where !aid.isEmpty {
                if anchorBlockIndices[aid] == nil {
                    anchorBlockIndices[aid] = idx
                }
            }
            if let eid = visualStyle?.elementId, !eid.isEmpty, anchorBlockIndices[eid] == nil {
                anchorBlockIndices[eid] = idx
            }
        }

        private func nearestBoxContainerStyle(excludingCurrent: Bool = true) -> CSSComputedStyle? {
            let upperBound = excludingCurrent ? max(0, elementStack.count - 1) : elementStack.count
            for idx in stride(from: upperBound - 1, through: 0, by: -1) {
                let frame = elementStack[idx]
                if HTMLContentParser.nonInheritableBoxWrapperTags.contains(frame.localTag) {
                    return nil
                }
                if frame.style.hasBoxDecoration {
                    return frame.style
                }
            }
            return nil
        }

        private func currentEffectiveStyle() -> CSSComputedStyle {
            elementStack.last?.style ?? CSSComputedStyle()
        }

        private func currentAnchorIdForRun() -> String? {
            for idx in stride(from: elementStack.count - 1, through: 0, by: -1) {
                if let eid = elementStack[idx].elementId {
                    return eid
                }
                if elementStack[idx].isEffectiveBlock {
                    break
                }
            }
            return nil
        }

        // MARK: - Tag Start

        func handleStartTag(_ rawName: String, attributes rawAttrs: [String: String]) {
            let tag = rawName.lowercased()
            let localTag = tag.split(separator: ":").last.map(String.init) ?? tag

            if ignoredDepth > 0 {
                if Self.isIgnored(localTag) { ignoredDepth += 1 }
                return
            }
            if Self.isIgnored(localTag) {
                ignoredDepth = 1
                return
            }

            // Inside <svg>, ignore non-visual metadata tags like <title>, <desc>, <defs>, <metadata>
            if svgDepth > 0 && (localTag == "title" || localTag == "desc" || localTag == "defs" || localTag == "metadata") {
                ignoredDepth = 1
                return
            }

            var attrs: [String: String] = [:]
            for (k, v) in rawAttrs {
                attrs[k.lowercased()] = v
            }

            if localTag == "head" {
                inHead = true
                return
            }
            if localTag == "title" && inHead {
                inTitle = true
                titleBuffer = ""
                return
            }
            if inHead { return }

            // Build DOM node & compute cascaded CSS style
            let idVal = (attrs["id"] ?? (localTag == "a" ? attrs["name"] : nil))?
                .trimmingCharacters(in: .whitespacesAndNewlines)
            let cleanId = (idVal?.isEmpty == false) ? idVal : nil
            let classes: [String] = (attrs["class"] ?? "")
                .split(whereSeparator: { $0.isWhitespace })
                .map(String.init)

            let childIdx: Int
            let prevSibTag: String?
            let prevSibClasses: [String]
            if !elementStack.isEmpty {
                let lastIdx = elementStack.count - 1
                childIdx = elementStack[lastIdx].childElementCount
                prevSibTag = elementStack[lastIdx].lastChildTag
                prevSibClasses = elementStack[lastIdx].lastChildClasses
                elementStack[lastIdx].childElementCount += 1
                elementStack[lastIdx].lastChildTag = localTag
                elementStack[lastIdx].lastChildClasses = classes
            } else {
                childIdx = 0
                prevSibTag = nil
                prevSibClasses = []
            }

            let domNode = CSSDOMNode(
                tag: localTag,
                id: cleanId,
                classes: classes,
                attributes: attrs,
                childIndex: childIdx,
                previousSiblingTag: prevSibTag,
                previousSiblingClasses: prevSibClasses
            )
            let ancestors = elementStack.map(\.domNode)
            let parentStyle = elementStack.last?.style
            let computed = cssEngine.computeStyle(
                for: domNode,
                ancestors: ancestors,
                parentStyle: parentStyle,
                inlineStyle: attrs["style"]
            )

            // Handle `display: none` subtrees
            let isHidden = (computed.display == .hidden)
            if hiddenDepth > 0 || isHidden {
                if isHidden { hiddenDepth += 1 }
                let frame = ElementFrame(
                    localTag: localTag, domNode: domNode, style: computed,
                    hiddenByCSS: isHidden, isEffectiveBlock: false, elementId: cleanId,
                    openedHeading: false, openedPre: false, openedBlockquote: false,
                    openedList: false, openedListItem: false, openedFootnote: false,
                    openedTable: false, openedTableCell: false, openedFigure: false,
                    openedFigCaption: false, openedSVG: false, openedRuby: false,
                    prevLinkHref: activeLinkHref, prevFootnoteRef: activeFootnoteRef,
                    boldInc: false, italicInc: false, underlineInc: false, strikeInc: false, codeInc: false, supInc: false
                )
                elementStack.append(frame)
                return
            }

            let isHTMLBlock = HTMLContentParser.standardBlockTags.contains(localTag)
            let isCSSBlock = (computed.display == .block || computed.display == .listItem || computed.display == .table)
            let isEffectiveBlock = isCSSBlock || (isHTMLBlock && computed.display != .inline)

            let prevLink = activeLinkHref
            let prevFn = activeFootnoteRef
            var openedHeading = false
            var openedPre = false
            var openedBlockquote = false
            var openedList = false
            var openedListItem = false
            var openedFootnote = false
            var openedTable = false
            var openedTableCell = false
            var openedFigure = false
            var openedFigCaption = false
            var openedSVG = false
            var openedRuby = false
            var boldInc = false
            var italicInc = false
            var underlineInc = false
            var strikeInc = false
            var codeInc = false
            var supInc = false

            // Check footnote containers
            let epubType = (attrs["epub:type"] ?? attrs["type"] ?? "").lowercased()
            let className = (attrs["class"] ?? "").lowercased()
            if !inFootnote && (localTag == "aside" || localTag == "div" || localTag == "section") &&
                (epubType.contains("footnote") || epubType.contains("endnote") || epubType.contains("rearnote") || className.contains("footnote")) {
                flushCurrentParagraph()
                inFootnote = true
                openedFootnote = true
                footnoteId = cleanId ?? "\(footnotes.count + 1)"
                footnoteBuffer = ""
            } else {
                // Capture link color inside heading if nested
                if headingLevel != nil, computed.hasDirectColor, let c = computed.colorHex {
                    headingInnerColorHex = c
                }

                switch localTag {
                case "svg":
                    svgDepth += 1
                    openedSVG = true

                case "h1", "h2", "h3", "h4", "h5", "h6":
                    flushCurrentParagraph()
                    flushActiveListItemLeadIfNeeded()
                    headingLevel = Int(String(localTag.last ?? "1")) ?? 1
                    headingBuffer = ""
                    headingStyle = computed
                    headingWrapperBox = computed.hasBoxDecoration ? nil : nearestBoxContainerStyle(excludingCurrent: false)
                    headingElementId = cleanId
                    headingInnerColorHex = nil
                    openedHeading = true

                case "blockquote":
                    flushCurrentParagraph()
                    flushActiveListItemLeadIfNeeded()
                    inBlockquote = true
                    openedBlockquote = true
                    blockquoteRuns = []
                    blockquoteStyle = computed
                    blockquoteElementId = cleanId

                case "pre":
                    flushCurrentParagraph()
                    flushActiveListItemLeadIfNeeded()
                    inPre = true
                    openedPre = true
                    preLanguage = HTMLContentParser.extractCodeLanguage(from: attrs)
                    preBuffer = ""
                    preElementId = cleanId

                case "code":
                    if inPre {
                        if preLanguage == nil {
                            preLanguage = HTMLContentParser.extractCodeLanguage(from: attrs)
                        }
                    } else {
                        codeDepth += 1
                        codeInc = true
                    }

                case "ul", "ol":
                    flushCurrentParagraph()
                    flushActiveListItemLeadIfNeeded()
                    let isOrdered = (localTag == "ol")
                    let parentListNoMarker = listStack.last?.listStyleNone ?? false
                    let noMarker = computed.listStyleNone ?? parentListNoMarker
                    listStack.append((ordered: isOrdered, count: 0, listStyleNone: noMarker))
                    openedList = true

                case "li":
                    flushCurrentParagraph()
                    let ordered: Bool
                    let itemIdx: Int
                    let nesting: Int
                    let listNoMarker: Bool
                    if !listStack.isEmpty {
                        listStack[listStack.count - 1].count += 1
                        let top = listStack[listStack.count - 1]
                        ordered = top.ordered
                        itemIdx = top.count
                        nesting = max(0, listStack.count - 1)
                        listNoMarker = computed.listStyleNone ?? top.listStyleNone
                    } else {
                        ordered = false
                        itemIdx = 1
                        nesting = 0
                        listNoMarker = computed.listStyleNone ?? false
                    }
                    let wrapper = computed.hasBoxDecoration ? nil : nearestBoxContainerStyle(excludingCurrent: false)
                    listItemStack.append(ActiveListItem(
                        ordered: ordered,
                        index: itemIdx,
                        nestingLevel: nesting,
                        listStyleNone: listNoMarker,
                        frameStyle: computed,
                        wrapperBoxStyle: wrapper,
                        elementId: cleanId
                    ))
                    openedListItem = true

                case "hr":
                    flushCurrentParagraph()
                    flushActiveListItemLeadIfNeeded()
                    appendBlock(.horizontalRule, anchorIds: cleanId.map { [$0] } ?? [])

                case "br":
                    if inPre {
                        preBuffer.append("\n")
                    } else if inTableCell {
                        cellBuffer.append(" ")
                    } else if inFootnote {
                        footnoteBuffer.append(" ")
                    } else if headingLevel != nil {
                        headingBuffer.append("\n")
                    } else {
                        appendRunText("\n", preserveWhitespace: true)
                    }

                case "figure":
                    flushCurrentParagraph()
                    inFigure = true
                    openedFigure = true
                    pendingFigureImage = nil

                case "figcaption":
                    if inFigure {
                        inFigCaption = true
                        openedFigCaption = true
                        figCaptionBuffer = ""
                    }

                case "img", "image":
                    let src = attrs["src"] ?? attrs["xlink:href"] ?? attrs["href"] ?? attrs["recindex"].map { "recindex:\($0)" } ?? ""
                    let alt = attrs["alt"] ?? attrs["title"] ?? ""
                    if firstImageSource == nil && !src.isEmpty {
                        firstImageSource = src
                    }
                    if let resolver = imageResolver, let imgData = resolver(src, attrs), !imgData.isEmpty {
                        flushCurrentParagraph()
                        flushActiveListItemLeadIfNeeded()
                        if inFigure {
                            pendingFigureImage = (imgData, alt, cleanId)
                        } else {
                            appendBlock(.image(data: imgData, alt: alt, caption: nil), anchorIds: cleanId.map { [$0] } ?? [])
                        }
                    } else if !alt.isEmpty {
                        appendRunText("[\(alt)]")
                    }

                case "table":
                    flushCurrentParagraph()
                    flushActiveListItemLeadIfNeeded()
                    inTable = true
                    openedTable = true
                    tableHeaders = []
                    tableRows = []
                    tableElementId = cleanId

                case "tr":
                    if inTable {
                        currentRow = []
                        currentCellIsHeader = false
                    }

                case "th":
                    if inTable {
                        inTableCell = true
                        openedTableCell = true
                        currentCellIsHeader = true
                        cellBuffer = ""
                    }

                case "td":
                    if inTable {
                        inTableCell = true
                        openedTableCell = true
                        cellBuffer = ""
                    }

                case "b", "strong", "dt", "summary":
                    if isEffectiveBlock && !inTableCell && !inFootnote && !inBlockquote && listItemStack.isEmpty {
                        flushCurrentParagraph()
                        setParagraphOwner(tag: localTag, style: computed, elementId: cleanId, isBlockLink: false)
                    }
                    boldDepth += 1
                    boldInc = true

                case "i", "em", "cite", "var":
                    if isEffectiveBlock && !inTableCell && !inFootnote && !inBlockquote && listItemStack.isEmpty {
                        flushCurrentParagraph()
                        setParagraphOwner(tag: localTag, style: computed, elementId: cleanId, isBlockLink: false)
                    }
                    italicDepth += 1
                    italicInc = true

                case "u", "ins":
                    underlineDepth += 1
                    underlineInc = true

                case "s", "del", "strike":
                    strikeDepth += 1
                    strikeInc = true

                case "tt", "kbd", "samp":
                    if !inPre {
                        codeDepth += 1
                        codeInc = true
                    }

                case "sup":
                    supDepth += 1
                    supInc = true

                case "a":
                    let safeHref = HTMLContentParser.sanitizeHref(attrs["href"] ?? attrs["xlink:href"])
                    if isEffectiveBlock && !inTableCell && !inFootnote && !inBlockquote && listItemStack.isEmpty && headingLevel == nil {
                        // CRITICAL: `a { display: block }` (or `display: list-item`) gets its own line & box style!
                        flushCurrentParagraph()
                        setParagraphOwner(tag: "a", style: computed, elementId: cleanId, isBlockLink: safeHref != nil)
                    } else if !listItemStack.isEmpty && computed.hasBoxDecoration {
                        let lastIdx = listItemStack.count - 1
                        if !listItemStack[lastIdx].frameStyle.hasBoxDecoration && listItemStack[lastIdx].childBoxStyle == nil {
                            listItemStack[lastIdx].childBoxStyle = computed
                        }
                    }
                    if let safeHref {
                        activeLinkHref = safeHref
                        if epubType.contains("noteref") || className.contains("noteref") || className.contains("footnote") || (supDepth > 0 && safeHref.contains("#")) {
                            if let hashIdx = safeHref.firstIndex(of: "#") {
                                activeFootnoteRef = String(safeHref[safeHref.index(after: hashIdx)...])
                            } else {
                                activeFootnoteRef = safeHref
                            }
                        }
                    } else if let cleanId, currentParagraphElementId == nil, currentRuns.isEmpty {
                        currentParagraphElementId = cleanId
                    }

                case "ruby":
                    inRuby = true
                    openedRuby = true
                    rubyBaseBuffer = ""
                    rubyTextBuffer = ""

                case "rt":
                    if inRuby { inRT = true }

                case "rp":
                    if inRuby { inRP = true }

                default:
                    // Standard blocks (`p`, `div`, `section`, `nav`, `dl`, `dd`, `center`, `header`, `footer`, `main`, `address`, `details`, ...)
                    // AND any inline tag styled with CSS `display: block` / `display: list-item` (e.g. `span { display: block }`)!
                    if isEffectiveBlock && !inTableCell && !inFootnote && !inBlockquote && listItemStack.isEmpty && headingLevel == nil {
                        flushCurrentParagraph()
                        if localTag != "html" && localTag != "body" {
                            setParagraphOwner(tag: localTag, style: computed, elementId: cleanId, isBlockLink: false)
                        }
                    }
                }
            }

            let frame = ElementFrame(
                localTag: localTag,
                domNode: domNode,
                style: computed,
                hiddenByCSS: false,
                isEffectiveBlock: isEffectiveBlock,
                elementId: cleanId,
                openedHeading: openedHeading,
                openedPre: openedPre,
                openedBlockquote: openedBlockquote,
                openedList: openedList,
                openedListItem: openedListItem,
                openedFootnote: openedFootnote,
                openedTable: openedTable,
                openedTableCell: openedTableCell,
                openedFigure: openedFigure,
                openedFigCaption: openedFigCaption,
                openedSVG: openedSVG,
                openedRuby: openedRuby,
                prevLinkHref: prevLink,
                prevFootnoteRef: prevFn,
                boldInc: boldInc,
                italicInc: italicInc,
                underlineInc: underlineInc,
                strikeInc: strikeInc,
                codeInc: codeInc,
                supInc: supInc
            )
            elementStack.append(frame)
        }

        private func setParagraphOwner(tag: String, style: CSSComputedStyle, elementId: String?, isBlockLink: Bool) {
            currentParagraphOwnerTag = tag
            currentParagraphOwnerStyle = style
            currentParagraphWrapperBox = style.hasBoxDecoration ? nil : nearestBoxContainerStyle(excludingCurrent: false)
            currentParagraphElementId = elementId
            currentParagraphIsBlockLink = isBlockLink
        }

        private func flushActiveListItemLeadIfNeeded() {
            guard !listItemStack.isEmpty else { return }
            let lastIdx = listItemStack.count - 1
            let trimmed = trimRuns(listItemStack[lastIdx].runs)
            guard !trimmed.isEmpty else { return }
            let item = listItemStack[lastIdx]
            emitListItemBlock(item: item, runs: trimmed)
            listItemStack[lastIdx].runs = []
            listItemStack[lastIdx].didFlushHeadingLine = true
        }

        private func emitListItemBlock(item: ActiveListItem, runs: [TextRun]) {
            let mergedStyle = mergeBoxFromWrapper(item.frameStyle, wrapper: item.childBoxStyle ?? item.wrapperBoxStyle)
            let isPureInternalLink = isSingleInternalLinkRuns(runs)
            var vs = mergedStyle.toBlockVisualStyle(
                isLinkListItem: isPureInternalLink,
                listNestingLevel: item.nestingLevel > 0 ? item.nestingLevel : nil,
                elementId: item.elementId,
                includeBoxDecorations: true
            )
            if item.listStyleNone {
                vs.suppressListMarker = true
            }
            if isPureInternalLink && vs.textIndentEm == nil {
                vs.textIndentEm = 0
            }
            let runAnchors = runs.compactMap(\.elementId)
            let anchors = ([item.elementId].compactMap { $0 }) + runAnchors
            appendBlock(.listItem(ordered: item.ordered, index: item.index, runs: runs), visualStyle: vs, anchorIds: anchors)
        }

        // MARK: - Text Handling

        func handleText(_ rawText: String) {
            if ignoredDepth > 0 || hiddenDepth > 0 { return }
            if inTitle {
                titleBuffer.append(rawText)
                return
            }
            if inHead { return }

            if inPre {
                preBuffer.append(rawText)
                return
            }
            if inRuby {
                if inRP { return }
                if inRT {
                    rubyTextBuffer.append(rawText)
                } else {
                    rubyBaseBuffer.append(rawText)
                }
                return
            }
            if inFigCaption {
                figCaptionBuffer.append(rawText)
                return
            }
            if inTableCell {
                cellBuffer.append(rawText)
                return
            }
            if inFootnote {
                footnoteBuffer.append(rawText)
                return
            }
            if headingLevel != nil {
                headingBuffer.append(rawText)
                return
            }

            // If we're starting new paragraph runs inside a still-open block container, capture its owner style
            if currentRuns.isEmpty && !inBlockquote && listItemStack.isEmpty && currentParagraphOwnerStyle == nil {
                if let owner = elementStack.last(where: { $0.isEffectiveBlock && $0.localTag != "html" && $0.localTag != "body" }) {
                    currentParagraphOwnerTag = owner.localTag
                    currentParagraphOwnerStyle = owner.style
                    currentParagraphWrapperBox = owner.style.hasBoxDecoration ? nil : nearestBoxContainerStyle(excludingCurrent: true)
                    currentParagraphElementId = owner.elementId
                }
            }

            appendRunText(rawText)
        }

        // MARK: - Tag End

        func handleEndTag(_ rawName: String) {
            let tag = rawName.lowercased()
            let localTag = tag.split(separator: ":").last.map(String.init) ?? tag

            if ignoredDepth > 0 {
                if Self.isIgnored(localTag) || (svgDepth > 0 && (localTag == "title" || localTag == "desc" || localTag == "defs" || localTag == "metadata")) {
                    ignoredDepth -= 1
                }
                return
            }

            if localTag == "title" && inTitle {
                inTitle = false
                let cleaned = titleBuffer.trimmingCharacters(in: .whitespacesAndNewlines)
                if !cleaned.isEmpty { title = cleaned }
                return
            }
            if localTag == "head" {
                inHead = false
                return
            }
            if inHead { return }

            if localTag == "rt" {
                inRT = false
            } else if localTag == "rp" {
                inRP = false
            }

            // Find matching open frame (search up to 8 frames deep to stay resilient to malformed HTML4/MOBI)
            guard let matchIdx = findMatchingFrameIndex(for: localTag) else {
                return
            }

            // Unwind frames from top down to matchIdx
            while elementStack.count > matchIdx {
                let frame = elementStack.removeLast()
                closeFrame(frame)
            }
        }

        private func findMatchingFrameIndex(for localTag: String) -> Int? {
            let lowerBound = max(0, elementStack.count - 8)
            for idx in stride(from: elementStack.count - 1, through: lowerBound, by: -1) {
                if elementStack[idx].localTag == localTag {
                    return idx
                }
            }
            return nil
        }

        private func closeFrame(_ frame: ElementFrame) {
            if frame.hiddenByCSS {
                hiddenDepth = max(0, hiddenDepth - 1)
                return
            }
            if hiddenDepth > 0 { return }

            if frame.openedSVG {
                svgDepth = max(0, svgDepth - 1)
            }

            if frame.openedFootnote {
                let text = HTMLContentParser.normalizeInlineWhitespace(footnoteBuffer).trimmingCharacters(in: .whitespacesAndNewlines)
                if !text.isEmpty {
                    footnotes[footnoteId] = text
                    appendBlock(.footnote(id: footnoteId, text: text), anchorIds: [footnoteId])
                }
                inFootnote = false
                footnoteId = ""
                footnoteBuffer = ""
                return
            }

            if frame.openedHeading, let level = headingLevel {
                // Preserve intentional `<br>` newlines inside headings while collapsing surrounding spaces
                let cleanedLines = headingBuffer
                    .components(separatedBy: "\n")
                    .map { HTMLContentParser.normalizeInlineWhitespace($0).trimmingCharacters(in: .whitespacesAndNewlines) }
                    .filter { !$0.isEmpty }
                let text = cleanedLines.joined(separator: "\n")
                if !text.isEmpty {
                    var style = mergeBoxFromWrapper(headingStyle ?? frame.style, wrapper: headingWrapperBox)
                    if !style.hasDirectColor, let innerColor = headingInnerColorHex {
                        style.colorHex = innerColor
                    }
                    let vs = style.toBlockVisualStyle(
                        isHeading: true,
                        elementId: headingElementId,
                        includeBoxDecorations: true
                    )
                    appendBlock(.heading(level: level, text: text), visualStyle: vs, anchorIds: headingElementId.map { [$0] } ?? [])
                }
                headingLevel = nil
                headingBuffer = ""
                headingStyle = nil
                headingWrapperBox = nil
                headingElementId = nil
                headingInnerColorHex = nil
            } else if frame.openedBlockquote {
                let trimmed = trimRuns(blockquoteRuns)
                if !trimmed.isEmpty {
                    let st = blockquoteStyle ?? frame.style
                    let vs = st.toBlockVisualStyle(elementId: blockquoteElementId, includeBoxDecorations: true)
                    let anchors = ([blockquoteElementId].compactMap { $0 }) + trimmed.compactMap(\.elementId)
                    appendBlock(.blockquote(runs: trimmed), visualStyle: vs, anchorIds: anchors)
                }
                inBlockquote = false
                blockquoteRuns = []
                blockquoteStyle = nil
                blockquoteElementId = nil
            } else if frame.openedPre {
                let code = preBuffer.trimmingCharacters(in: CharacterSet.newlines)
                if !code.isEmpty {
                    appendBlock(.codeBlock(language: preLanguage, code: code), anchorIds: preElementId.map { [$0] } ?? [])
                }
                inPre = false
                preLanguage = nil
                preBuffer = ""
                preElementId = nil
            } else if frame.openedList {
                if !listStack.isEmpty { listStack.removeLast() }
            } else if frame.openedListItem {
                if let item = listItemStack.popLast() {
                    let trimmed = trimRuns(item.runs)
                    if !trimmed.isEmpty {
                        emitListItemBlock(item: item, runs: trimmed)
                    }
                }
            } else if frame.openedFigCaption {
                inFigCaption = false
            } else if frame.openedFigure {
                if let img = pendingFigureImage {
                    let caption = HTMLContentParser.normalizeInlineWhitespace(figCaptionBuffer).trimmingCharacters(in: .whitespacesAndNewlines)
                    appendBlock(
                        .image(data: img.data, alt: img.alt, caption: caption.isEmpty ? nil : caption),
                        anchorIds: img.elementId.map { [$0] } ?? []
                    )
                }
                inFigure = false
                inFigCaption = false
                pendingFigureImage = nil
                figCaptionBuffer = ""
            } else if frame.openedTableCell {
                if inTableCell {
                    let text = HTMLContentParser.normalizeInlineWhitespace(cellBuffer).trimmingCharacters(in: .whitespacesAndNewlines)
                    currentRow.append(text)
                    inTableCell = false
                    cellBuffer = ""
                }
            } else if frame.localTag == "tr" {
                if inTable && !currentRow.isEmpty {
                    if currentCellIsHeader && tableHeaders.isEmpty {
                        tableHeaders = currentRow
                    } else {
                        tableRows.append(currentRow)
                    }
                    currentRow = []
                }
            } else if frame.openedTable {
                if inTable && (!tableHeaders.isEmpty || !tableRows.isEmpty) {
                    appendBlock(.table(headers: tableHeaders, rows: tableRows), anchorIds: tableElementId.map { [$0] } ?? [])
                }
                inTable = false
                tableHeaders = []
                tableRows = []
                tableElementId = nil
            } else if frame.openedRuby {
                let base = rubyBaseBuffer.trimmingCharacters(in: .whitespacesAndNewlines)
                let rt = rubyTextBuffer.trimmingCharacters(in: .whitespacesAndNewlines)
                if !base.isEmpty {
                    let st = frame.style
                    let run = TextRun(
                        text: base,
                        isBold: boldDepth > 0 || (st.fontWeight ?? 400) >= 600,
                        isItalic: italicDepth > 0 || (st.fontStyleItalic == true),
                        isUnderline: underlineDepth > 0 || st.textDecoration == .underline || st.textDecoration == .underlineAndLineThrough,
                        isStrikethrough: strikeDepth > 0 || st.textDecoration == .lineThrough || st.textDecoration == .underlineAndLineThrough,
                        isCode: codeDepth > 0,
                        linkHref: activeLinkHref,
                        rubyBase: base,
                        rubyText: rt.isEmpty ? nil : rt,
                        footnoteRef: activeFootnoteRef,
                        colorHex: st.colorHex,
                        textDecorationNone: st.textDecoration == .plain ? true : nil,
                        elementId: frame.elementId
                    )
                    appendRun(run)
                }
                inRuby = false
                inRT = false
                inRP = false
                rubyBaseBuffer = ""
                rubyTextBuffer = ""
            } else if frame.isEffectiveBlock {
                if !inTableCell && !inFootnote && !inBlockquote && listItemStack.isEmpty && headingLevel == nil {
                    flushCurrentParagraph()
                } else if inBlockquote && (frame.localTag == "p" || frame.localTag == "div") && !blockquoteRuns.isEmpty {
                    blockquoteRuns.append(TextRun(text: "\n"))
                }
            }

            // Restore inline state cleanly
            if frame.boldInc { boldDepth = max(0, boldDepth - 1) }
            if frame.italicInc { italicDepth = max(0, italicDepth - 1) }
            if frame.underlineInc { underlineDepth = max(0, underlineDepth - 1) }
            if frame.strikeInc { strikeDepth = max(0, strikeDepth - 1) }
            if frame.codeInc { codeDepth = max(0, codeDepth - 1) }
            if frame.supInc { supDepth = max(0, supDepth - 1) }
            if frame.localTag == "a" {
                activeLinkHref = frame.prevLinkHref
                activeFootnoteRef = frame.prevFootnoteRef
            }
        }

        // MARK: - Build Final Result

        func buildResult() -> ParsedHTMLDocument {
            flushCurrentParagraph()
            if inBlockquote {
                let trimmed = trimRuns(blockquoteRuns)
                if !trimmed.isEmpty {
                    let vs = blockquoteStyle?.toBlockVisualStyle(elementId: blockquoteElementId, includeBoxDecorations: true)
                    appendBlock(.blockquote(runs: trimmed), visualStyle: vs)
                }
            }
            while let item = listItemStack.popLast() {
                let trimmed = trimRuns(item.runs)
                if !trimmed.isEmpty {
                    emitListItemBlock(item: item, runs: trimmed)
                }
            }
            if let level = headingLevel {
                let text = HTMLContentParser.normalizeInlineWhitespace(headingBuffer).trimmingCharacters(in: .whitespacesAndNewlines)
                if !text.isEmpty {
                    let vs = headingStyle?.toBlockVisualStyle(isHeading: true, elementId: headingElementId, includeBoxDecorations: true)
                    appendBlock(.heading(level: level, text: text), visualStyle: vs)
                }
            }
            if inPre {
                let code = preBuffer.trimmingCharacters(in: .newlines)
                if !code.isEmpty { appendBlock(.codeBlock(language: preLanguage, code: code)) }
            }

            let plainText = blocks
                .map(\.plainText)
                .filter { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
                .joined(separator: "\n")

            return ParsedHTMLDocument(
                title: title,
                blocks: blocks,
                footnotes: footnotes,
                plainText: plainText,
                firstImageSource: firstImageSource,
                blockStyles: blockStyles,
                anchorBlockIndices: anchorBlockIndices,
                fontFaces: cssEngine.fontFaces
            )
        }

        // MARK: - Run Accumulation & Paragraph Flushing

        private func appendRunText(_ text: String, preserveWhitespace: Bool = false) {
            let normalized = HTMLContentParser.normalizeInlineWhitespace(text, preserveNewlines: preserveWhitespace)
            guard !normalized.isEmpty else { return }

            let st = currentEffectiveStyle()
            let cssBold = (st.fontWeight ?? 400) >= 600
            let cssItalic = (st.fontStyleItalic == true)
            let cssUnderline = (st.textDecoration == .underline || st.textDecoration == .underlineAndLineThrough)
            let cssStrike = (st.textDecoration == .lineThrough || st.textDecoration == .underlineAndLineThrough)
            let cssDecoNone: Bool? = (st.textDecoration == .plain) ? true : nil
            let cssScale: Double? = (st.hasExplicitFontSize && abs(st.fontSizeEm - 1.0) > 0.03) ? st.fontSizeEm : nil
            // Inline span background highlight (avoid repeating block background onto inline runs)
            let inlineBgHex: String? = (elementStack.last?.isEffectiveBlock == false) ? st.backgroundColorHex : nil

            let run = TextRun(
                text: normalized,
                isBold: boldDepth > 0 || cssBold,
                isItalic: italicDepth > 0 || cssItalic,
                isUnderline: (underlineDepth > 0 || cssUnderline) && (cssDecoNone != true),
                isStrikethrough: strikeDepth > 0 || cssStrike,
                isCode: codeDepth > 0,
                linkHref: activeLinkHref,
                footnoteRef: activeFootnoteRef,
                colorHex: st.colorHex,
                textDecorationNone: cssDecoNone,
                fontSizeScale: cssScale,
                fontWeight: st.fontWeight,
                backgroundColorHex: inlineBgHex,
                elementId: currentAnchorIdForRun()
            )
            appendRun(run)
        }

        private func appendRun(_ run: TextRun) {
            if inBlockquote {
                mergeOrAppend(run, into: &blockquoteRuns)
            } else if !listItemStack.isEmpty {
                mergeOrAppend(run, into: &listItemStack[listItemStack.count - 1].runs)
            } else {
                mergeOrAppend(run, into: &currentRuns)
            }
        }

        private func mergeOrAppend(_ run: TextRun, into target: inout [TextRun]) {
            if let last = target.last,
               last.isBold == run.isBold,
               last.isItalic == run.isItalic,
               last.isUnderline == run.isUnderline,
               last.isStrikethrough == run.isStrikethrough,
               last.isCode == run.isCode,
               last.linkHref == run.linkHref,
               last.rubyBase == nil && run.rubyBase == nil,
               last.footnoteRef == run.footnoteRef,
               last.colorHex == run.colorHex,
               last.textDecorationNone == run.textDecorationNone,
               last.fontSizeScale == run.fontSizeScale,
               last.fontWeight == run.fontWeight,
               last.backgroundColorHex == run.backgroundColorHex,
               last.elementId == run.elementId {
                target[target.count - 1].text.append(run.text)
            } else {
                target.append(run)
            }
        }

        private func flushCurrentParagraph() {
            defer {
                currentRuns = []
                currentParagraphOwnerStyle = nil
                currentParagraphWrapperBox = nil
                currentParagraphOwnerTag = nil
                currentParagraphElementId = nil
                currentParagraphIsBlockLink = false
            }

            let hadLeadingManualIndent = hasLeadingIdeographicOrEmIndent(currentRuns)
            let trimmed = trimRuns(currentRuns)
            guard !trimmed.isEmpty else { return }

            let ownerTag = currentParagraphOwnerTag
            let includeBox = (ownerTag != nil && ownerTag != "html" && ownerTag != "body")
            let ownerStyle = mergeBoxFromWrapper(currentParagraphOwnerStyle ?? CSSComputedStyle(), wrapper: currentParagraphWrapperBox)

            // Safety net for EPUB TOC / link-list blocks whose CSS didn't specify `display: block` on `<a>`
            if !currentParagraphIsBlockLink, let splitItems = splitConsecutiveLinkListIfNeeded(trimmed) {
                for (itemIdx, itemRun) in splitItems.enumerated() {
                    var vs = ownerStyle.toBlockVisualStyle(
                        isLinkListItem: true,
                        elementId: itemRun.elementId ?? (itemIdx == 0 ? currentParagraphElementId : nil),
                        includeBoxDecorations: includeBox
                    )
                    if vs.textIndentEm == nil { vs.textIndentEm = 0 }
                    let anchors = ([itemRun.elementId, itemIdx == 0 ? currentParagraphElementId : nil]).compactMap { $0 }
                    appendBlock(.paragraph(runs: [itemRun]), visualStyle: vs, anchorIds: anchors)
                }
                return
            }

            let isPureInternalLink = currentParagraphIsBlockLink || isSingleInternalLinkRuns(trimmed)
            var vs = ownerStyle.toBlockVisualStyle(
                isLinkListItem: isPureInternalLink,
                elementId: currentParagraphElementId,
                includeBoxDecorations: includeBox
            )

            // Semantics for <dt>, <dd>, <summary>, <center>, and block-level TOC links
            if ownerTag == "dt" || ownerTag == "summary" {
                if vs.textIndentEm == nil { vs.textIndentEm = 0 }
                if vs.marginBottom == nil { vs.marginBottom = 0.25 }
            } else if ownerTag == "dd" {
                if vs.textIndentEm == nil { vs.textIndentEm = 0 }
                if vs.marginLeft == nil { vs.marginLeft = 1.5 }
            } else if ownerTag == "center" {
                if vs.textAlign == nil { vs.textAlign = .center }
                if vs.textIndentEm == nil { vs.textIndentEm = 0 }
            }
            if isPureInternalLink && vs.textIndentEm == nil {
                vs.textIndentEm = 0
            }

            // EasyPub & similar Chinese EPUBs indent body paragraphs via literal leading full-width
            // ideographic/em spaces (`　　...`) paired with `.a { text-indent: 0em; }`.
            // `trimRuns` strips those literal spaces (preventing double-indent and keeping copy/TTS/search clean),
            // so when a normal body paragraph had leading manual indent stripped while CSS specified `text-indent: 0`,
            // clear `vs.textIndentEm` so AttributedChapterBuilder applies the reader's `style.indent` (default 2em).
            if hadLeadingManualIndent,
               !isPureInternalLink,
               ownerTag != "dt", ownerTag != "dd", ownerTag != "summary", ownerTag != "center",
               vs.textAlign != .center, vs.textAlign != .right,
               let cssIndent = vs.textIndentEm, abs(cssIndent) < 0.01 {
                vs.textIndentEm = nil
            }

            let anchors = ([currentParagraphElementId].compactMap { $0 }) + trimmed.compactMap(\.elementId)
            appendBlock(.paragraph(runs: trimmed), visualStyle: vs, anchorIds: anchors)
        }

        private func mergeBoxFromWrapper(_ base: CSSComputedStyle, wrapper: CSSComputedStyle?) -> CSSComputedStyle {
            guard let wrapper, !base.hasBoxDecoration, wrapper.hasBoxDecoration else { return base }
            var merged = base
            merged.backgroundColorHex = wrapper.backgroundColorHex
            merged.borderLeftColorHex = wrapper.borderLeftColorHex
            merged.borderLeftWidthPt = wrapper.borderLeftWidthPt
            merged.borderRightColorHex = wrapper.borderRightColorHex
            merged.borderRightWidthPt = wrapper.borderRightWidthPt
            merged.borderTopColorHex = wrapper.borderTopColorHex
            merged.borderTopWidthPt = wrapper.borderTopWidthPt
            merged.borderBottomColorHex = wrapper.borderBottomColorHex
            merged.borderBottomWidthPt = wrapper.borderBottomWidthPt
            if merged.paddingTopEm == nil { merged.paddingTopEm = wrapper.paddingTopEm }
            if merged.paddingBottomEm == nil { merged.paddingBottomEm = wrapper.paddingBottomEm }
            if merged.paddingLeftEm == nil { merged.paddingLeftEm = wrapper.paddingLeftEm }
            if merged.paddingRightEm == nil { merged.paddingRightEm = wrapper.paddingRightEm }
            return merged
        }

        private func isInternalChapterHref(_ href: String?) -> Bool {
            guard let href, !href.isEmpty else { return false }
            let lower = href.lowercased()
            if lower.hasPrefix("http://") || lower.hasPrefix("https://") || lower.hasPrefix("mailto:") || lower.hasPrefix("tel:") {
                return false
            }
            return true
        }

        private func isSingleInternalLinkRuns(_ runs: [TextRun]) -> Bool {
            var linkCount = 0
            var distinctHrefs: Set<String> = []
            for run in runs {
                let t = run.text.trimmingCharacters(in: .whitespacesAndNewlines)
                if t.isEmpty { continue }
                guard run.footnoteRef == nil, isInternalChapterHref(run.linkHref), let href = run.linkHref else {
                    return false
                }
                linkCount += 1
                distinctHrefs.insert(href)
            }
            return linkCount >= 1 && distinctHrefs.count == 1
        }

        /// Detects unstyled TOC / link-list walls (`<a href="c1">序</a> <a href="c2">第一卷</a> <a href="c3">第001章</a>...`)
        /// where 3+ internal chapter links are separated only by whitespace/newlines and splits them onto individual lines.
        private func splitConsecutiveLinkListIfNeeded(_ runs: [TextRun]) -> [TextRun]? {
            var linkRuns: [TextRun] = []
            var distinctHrefs: Set<String> = []

            for run in runs {
                let trimmedText = run.text.trimmingCharacters(in: .whitespacesAndNewlines)
                if trimmedText.isEmpty { continue }

                if run.footnoteRef == nil, isInternalChapterHref(run.linkHref), let href = run.linkHref {
                    var copy = run
                    copy.text = trimmedText
                    linkRuns.append(copy)
                    distinctHrefs.insert(href)
                } else {
                    // Any real prose text between links -> NOT a pure link list
                    return nil
                }
            }

            guard linkRuns.count >= 3, distinctHrefs.count >= 2 else { return nil }
            return linkRuns
        }

        /// Returns `true` when the leading whitespace prefix of `runs` (before the first non-whitespace
        /// character) contains full-width ideographic / em / en indent whitespace (`\u{3000}`, `\u{2003}`,
        /// `\u{2002}`) or 2+ non-breaking spaces (`\u{00A0}`).
        private func hasLeadingIdeographicOrEmIndent(_ runs: [TextRun]) -> Bool {
            var nbspCount = 0
            for run in runs {
                for scalar in run.text.unicodeScalars {
                    switch scalar.value {
                    case 0x3000, 0x2003, 0x2002:
                        return true
                    case 0x00A0:
                        nbspCount += 1
                        if nbspCount >= 2 { return true }
                    case 0x0020, 0x0009, 0x000A, 0x000D, 0xFEFF:
                        continue
                    default:
                        return false
                    }
                }
            }
            return false
        }

        private static func isTrimmableScalar(_ scalar: Unicode.Scalar) -> Bool {
            scalar.properties.isWhitespace || scalar.value == 0xFEFF
        }

        private func trimRuns(_ runs: [TextRun]) -> [TextRun] {
            var copy = runs
            while let first = copy.first {
                let stripped = String(first.text.unicodeScalars.drop(while: Self.isTrimmableScalar))
                if stripped.isEmpty {
                    copy.removeFirst()
                } else {
                    copy[0].text = stripped
                    break
                }
            }
            while let last = copy.last {
                var scalars = last.text.unicodeScalars[...]
                while let tail = scalars.last, Self.isTrimmableScalar(tail) {
                    scalars = scalars.dropLast()
                }
                if scalars.isEmpty {
                    copy.removeLast()
                } else {
                    copy[copy.count - 1].text = String(scalars)
                    break
                }
            }
            return copy
        }

        private static func isIgnored(_ localTag: String) -> Bool {
            HTMLContentParser.ignoredSubtreeTags.contains(localTag)
        }
    }

    // MARK: - XMLParser Delegate

    private final class XHTMLSAXBuilder: NSObject, XMLParserDelegate {
        private let acc: BlockAccumulator
        var blocks: [ContentBlock] { acc.blocks }
        var firstImageSource: String? { acc.firstImageSource }

        init(cssEngine: CSSStyleEngine, imageResolver: ImageResolver?) {
            self.acc = BlockAccumulator(cssEngine: cssEngine, imageResolver: imageResolver)
        }

        func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName qName: String?, attributes attributeDict: [String: String] = [:]) {
            acc.handleStartTag(elementName, attributes: attributeDict)
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) {
            acc.handleText(string)
        }

        func parser(_ parser: XMLParser, foundCDATA CDATABlock: Data) {
            if let str = String(data: CDATABlock, encoding: .utf8) {
                acc.handleText(str)
            }
        }

        func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) {
            acc.handleEndTag(elementName)
        }

        func buildResult() -> ParsedHTMLDocument {
            acc.buildResult()
        }
    }

    // MARK: - Pure-Swift Fault-Tolerant HTML Tokenizer Fallback

    private static func parseWithHTMLTokenizer(
        _ rawHTML: String,
        cssEngine: CSSStyleEngine,
        imageResolver: ImageResolver?
    ) -> ParsedHTMLDocument {
        // Pre-strip <script>, <style>, <noscript> subtrees completely (CSS already extracted into cssEngine!)
        var html = rawHTML
        if let regex = try? NSRegularExpression(pattern: #"<(script|style|noscript)\b[^>]*>[\s\S]*?</\1>"#, options: [.caseInsensitive]) {
            html = regex.stringByReplacingMatches(in: html, range: NSRange(html.startIndex..., in: html), withTemplate: "")
        }
        // Also strip any unclosed trailing <script>/<style> tags safely
        if let unclosedRegex = try? NSRegularExpression(pattern: #"<(script|style)\b[^>]*>[\s\S]*$"#, options: [.caseInsensitive]) {
            html = unclosedRegex.stringByReplacingMatches(in: html, range: NSRange(html.startIndex..., in: html), withTemplate: "")
        }

        let acc = BlockAccumulator(cssEngine: cssEngine, imageResolver: imageResolver)
        let units = Array(html.utf16)
        let n = units.count
        var i = 0

        func sliceString(_ start: Int, _ end: Int) -> String {
            guard end > start else { return "" }
            return String(utf16CodeUnits: Array(units[start..<end]), count: end - start)
        }

        func isTagStartChar(_ u: UInt16) -> Bool {
            (u >= 65 && u <= 90) || (u >= 97 && u <= 122) || u == 47 || u == 33 || u == 63 // A-Z a-z / ! ?
        }

        while i < n {
            if units[i] == 60 { // '<'
                // Literal `<` in text (e.g. `a < 5`) — do NOT swallow until next `>`
                if i + 1 >= n || !isTagStartChar(units[i + 1]) {
                    acc.handleText("<")
                    i += 1
                    continue
                }

                // Comment <!-- ... -->
                if i + 3 < n && units[i + 1] == 33 && units[i + 2] == 45 && units[i + 3] == 45 {
                    i += 4
                    while i + 2 < n && !(units[i] == 45 && units[i + 1] == 45 && units[i + 2] == 62) { i += 1 }
                    i = min(n, i + 3)
                    continue
                }
                // CDATA <![CDATA[ ... ]]>
                if i + 8 < n && sliceString(i, min(n, i + 9)) == "<![CDATA[" {
                    let start = i + 9
                    i = start
                    while i + 2 < n && !(units[i] == 93 && units[i + 1] == 93 && units[i + 2] == 62) { i += 1 }
                    acc.handleText(sliceString(start, i))
                    i = min(n, i + 3)
                    continue
                }
                // Processing instruction or declaration <?...?> / <!DOCTYPE ...>
                if units[i + 1] == 33 || units[i + 1] == 63 {
                    while i < n && units[i] != 62 { i += 1 }
                    i = min(n, i + 1)
                    continue
                }

                // Closing tag </tag>
                if units[i + 1] == 47 {
                    i += 2
                    let nameStart = i
                    while i < n && units[i] != 62 && units[i] != 32 && units[i] != 9 && units[i] != 10 && units[i] != 13 {
                        i += 1
                    }
                    let tagName = sliceString(nameStart, i)
                    while i < n && units[i] != 62 { i += 1 }
                    if i < n { i += 1 }
                    if !tagName.isEmpty {
                        acc.handleEndTag(tagName)
                    }
                    continue
                }

                // Opening tag <tag attr="val" ...>
                i += 1
                let nameStart = i
                while i < n && units[i] != 62 && units[i] != 47 && units[i] != 32 && units[i] != 9 && units[i] != 10 && units[i] != 13 {
                    i += 1
                }
                let tagName = sliceString(nameStart, i)
                var attrs: [String: String] = [:]
                var selfClosing = false

                while i < n && units[i] != 62 {
                    while i < n && (units[i] == 32 || units[i] == 9 || units[i] == 10 || units[i] == 13) { i += 1 }
                    if i >= n || units[i] == 62 { break }
                    if units[i] == 47 {
                        selfClosing = true
                        i += 1
                        continue
                    }
                    let aStart = i
                    while i < n && units[i] != 61 && units[i] != 62 && units[i] != 47 && units[i] != 32 && units[i] != 9 && units[i] != 10 && units[i] != 13 {
                        i += 1
                    }
                    let attrName = sliceString(aStart, i).lowercased()
                    while i < n && (units[i] == 32 || units[i] == 9 || units[i] == 10 || units[i] == 13) { i += 1 }
                    var attrVal = ""
                    if i < n && units[i] == 61 { // '='
                        i += 1
                        while i < n && (units[i] == 32 || units[i] == 9 || units[i] == 10 || units[i] == 13) { i += 1 }
                        if i < n && (units[i] == 34 || units[i] == 39) {
                            let q = units[i]
                            i += 1
                            let vStart = i
                            while i < n && units[i] != q { i += 1 }
                            attrVal = decodeHTMLEntities(sliceString(vStart, i))
                            if i < n { i += 1 }
                        } else {
                            let vStart = i
                            while i < n && units[i] != 62 && units[i] != 32 && units[i] != 9 && units[i] != 10 && units[i] != 13 {
                                i += 1
                            }
                            attrVal = decodeHTMLEntities(sliceString(vStart, i))
                        }
                    }
                    if !attrName.isEmpty {
                        attrs[attrName] = attrVal
                    }
                }
                if i < n && units[i] == 62 { i += 1 }

                if !tagName.isEmpty {
                    let lower = tagName.lowercased()
                    acc.handleStartTag(lower, attributes: attrs)
                    if selfClosing || voidTags.contains(lower) || lower == "image" {
                        acc.handleEndTag(lower)
                    }
                }
            } else {
                let textStart = i
                while i < n && units[i] != 60 { i += 1 }
                let raw = sliceString(textStart, i)
                acc.handleText(decodeHTMLEntities(raw))
            }
        }

        return acc.buildResult()
    }

    // MARK: - Common HTML Named Entities Table

    private static let namedEntities: [String: String] = [
        "amp": "&", "lt": "<", "gt": ">", "quot": "\"", "apos": "'",
        "nbsp": "\u{00A0}", "ensp": "\u{2002}", "emsp": "\u{2003}", "thinsp": "\u{2009}",
        "ndash": "–", "mdash": "—", "hellip": "…", "bull": "•", "middot": "·",
        "lsquo": "‘", "rsquo": "’", "ldquo": "“", "rdquo": "”", "laquo": "«", "raquo": "»",
        "copy": "©", "reg": "®", "trade": "™", "sect": "§", "para": "¶", "deg": "°",
        "plusmn": "±", "times": "×", "divide": "÷", "frac12": "½", "frac14": "¼", "frac34": "¾",
        "euro": "€", "pound": "£", "yen": "¥", "cent": "¢",
        "larr": "←", "uarr": "↑", "rarr": "→", "darr": "↓", "harr": "↔",
        "Agrave": "À", "Aacute": "Á", "Acirc": "Â", "Atilde": "Ã", "Auml": "Ä", "Aring": "Å", "AElig": "Æ",
        "Ccedil": "Ç", "Egrave": "È", "Eacute": "É", "Ecirc": "Ê", "Euml": "Ë",
        "Igrave": "Ì", "Iacute": "Í", "Icirc": "Î", "Iuml": "Ï", "Ntilde": "Ñ",
        "Ograve": "Ò", "Oacute": "Ó", "Ocirc": "Ô", "Otilde": "Õ", "Ouml": "Ö", "Oslash": "Ø",
        "Ugrave": "Ù", "Uacute": "Ú", "Ucirc": "Û", "Uuml": "Ü", "szlig": "ß",
        "agrave": "à", "aacute": "á", "acirc": "â", "atilde": "ã", "auml": "ä", "aring": "å", "aelig": "æ",
        "ccedil": "ç", "egrave": "è", "eacute": "é", "ecirc": "ê", "euml": "ë",
        "igrave": "ì", "iacute": "í", "icirc": "î", "iuml": "ï", "ntilde": "ñ",
        "ograve": "ò", "oacute": "ó", "ocirc": "ô", "otilde": "õ", "ouml": "ö", "oslash": "ø",
        "ugrave": "ù", "uacute": "ú", "ucirc": "û", "uuml": "ü", "yuml": "ÿ", "oelig": "œ", "OElig": "Œ"
    ]
}
