import Foundation

// MARK: - CSS Models

public enum CSSDisplay: String, Sendable, Hashable {
    case block
    case inline
    case inlineBlock = "inline-block"
    case listItem = "list-item"
    case table
    case tableRow = "table-row"
    case tableCell = "table-cell"
    case hidden = "none"
}

public enum CSSHorizontalAlign: String, Sendable, Hashable {
    case left
    case center
    case right
    case justify
}

public enum CSSTextDecoration: String, Sendable, Hashable {
    case plain = "none"
    case underline
    case lineThrough = "line-through"
    case underlineAndLineThrough = "underline line-through"
}

public struct CSSFontFaceRule: Sendable, Hashable {
    public let fontFamily: String
    public let srcURL: String
    public let fontWeight: String?
    public let fontStyle: String?

    public init(fontFamily: String, srcURL: String, fontWeight: String? = nil, fontStyle: String? = nil) {
        self.fontFamily = fontFamily
        self.srcURL = srcURL
        self.fontWeight = fontWeight
        self.fontStyle = fontStyle
    }
}

public struct CSSDOMNode: Sendable, Hashable {
    public let tag: String
    public let id: String?
    public let classes: [String]
    public let attributes: [String: String]
    public let childIndex: Int
    public let previousSiblingTag: String?
    public let previousSiblingClasses: [String]

    public init(
        tag: String,
        id: String? = nil,
        classes: [String] = [],
        attributes: [String: String] = [:],
        childIndex: Int = 0,
        previousSiblingTag: String? = nil,
        previousSiblingClasses: [String] = []
    ) {
        self.tag = tag.lowercased()
        self.id = id
        self.classes = classes
        self.attributes = attributes
        self.childIndex = childIndex
        self.previousSiblingTag = previousSiblingTag?.lowercased()
        self.previousSiblingClasses = previousSiblingClasses
    }
}

public struct CSSComputedStyle: Sendable, Hashable {
    // Non-inherited box & layout properties
    public var display: CSSDisplay?
    public var backgroundColorHex: String?
    public var borderLeftColorHex: String?
    public var borderLeftWidthPt: Double?
    public var borderRightColorHex: String?
    public var borderRightWidthPt: Double?
    public var borderTopColorHex: String?
    public var borderTopWidthPt: Double?
    public var borderBottomColorHex: String?
    public var borderBottomWidthPt: Double?
    public var marginTopEm: Double?
    public var marginBottomEm: Double?
    public var marginLeftEm: Double?
    public var marginRightEm: Double?
    public var paddingTopEm: Double?
    public var paddingBottomEm: Double?
    public var paddingLeftEm: Double?
    public var paddingRightEm: Double?
    public var pageBreakBefore: Bool = false

    // Inherited typography & text properties
    public var visibilityHidden: Bool = false
    public var colorHex: String?
    public var hasDirectColor: Bool = false
    public var textAlign: CSSHorizontalAlign?
    public var fontSizeEm: Double = 1.0
    public var hasExplicitFontSize: Bool = false
    public var fontWeight: Int?
    public var fontStyleItalic: Bool?
    public var textDecoration: CSSTextDecoration?
    public var textIndentEm: Double?
    public var lineHeight: Double?
    public var letterSpacingEm: Double?
    public var writingMode: String?
    public var listStyleNone: Bool?

    public init() {}

    /// Uniform border color/width when all four sides match.
    public var uniformBorderColorHex: String? {
        guard let l = borderLeftColorHex,
              l == borderRightColorHex,
              l == borderTopColorHex,
              l == borderBottomColorHex,
              let lw = borderLeftWidthPt, lw > 0,
              lw == borderRightWidthPt,
              lw == borderTopWidthPt,
              lw == borderBottomWidthPt
        else { return nil }
        return l
    }

    public var uniformBorderWidthPt: Double? {
        guard uniformBorderColorHex != nil else { return nil }
        return borderLeftWidthPt
    }

    /// True if this element defines a non-trivial visual box (background or border).
    public var hasBoxDecoration: Bool {
        backgroundColorHex != nil
            || (borderLeftWidthPt ?? 0) > 0
            || (borderRightWidthPt ?? 0) > 0
            || (borderTopWidthPt ?? 0) > 0
            || (borderBottomWidthPt ?? 0) > 0
    }

    /// Converts computed properties into a `BlockVisualStyle` suitable for `BookChapter` / `AttributedChapterBuilder`.
    public func toBlockVisualStyle(
        isHeading: Bool = false,
        isLinkListItem: Bool = false,
        listNestingLevel: Int? = nil,
        elementId: String? = nil,
        includeBoxDecorations: Bool = true
    ) -> BlockVisualStyle {
        let align: BlockTextAlignment? = textAlign.map {
            switch $0 {
            case .left: return .left
            case .center: return .center
            case .right: return .right
            case .justify: return .justify
            }
        }

        let uniformHex = includeBoxDecorations ? uniformBorderColorHex : nil
        let uniformW = includeBoxDecorations ? uniformBorderWidthPt : nil

        let leftW = includeBoxDecorations ? borderLeftWidthPt.flatMap { $0 > 0 ? $0 : nil } : nil
        let rightW = includeBoxDecorations ? borderRightWidthPt.flatMap { $0 > 0 ? $0 : nil } : nil
        let topW = includeBoxDecorations ? borderTopWidthPt.flatMap { $0 > 0 ? $0 : nil } : nil
        let bottomW = includeBoxDecorations ? borderBottomWidthPt.flatMap { $0 > 0 ? $0 : nil } : nil

        let resolvedLeftHex = leftW != nil ? (borderLeftColorHex ?? colorHex) : nil
        let resolvedRightHex = rightW != nil ? (borderRightColorHex ?? colorHex) : nil
        let resolvedTopHex = topW != nil ? (borderTopColorHex ?? colorHex) : nil
        let resolvedBottomHex = bottomW != nil ? (borderBottomColorHex ?? colorHex) : nil

        let sizeScale: Double?
        if hasExplicitFontSize, abs(fontSizeEm - 1.0) > 0.02 {
            sizeScale = fontSizeEm
        } else {
            sizeScale = nil
        }

        let decoNone: Bool?
        if let td = textDecoration {
            decoNone = (td == .plain) ? true : nil
        } else {
            decoNone = nil
        }

        return BlockVisualStyle(
            textAlign: align,
            colorHex: colorHex,
            backgroundColorHex: includeBoxDecorations ? backgroundColorHex : nil,
            borderLeftColorHex: resolvedLeftHex,
            borderLeftWidth: leftW,
            borderRightColorHex: resolvedRightHex,
            borderRightWidth: rightW,
            borderTopColorHex: resolvedTopHex,
            borderTopWidth: topW,
            borderBottomColorHex: resolvedBottomHex,
            borderBottomWidth: bottomW,
            borderColorHex: uniformHex,
            borderWidth: uniformW,
            fontSizeScale: isHeading ? sizeScale : sizeScale,
            fontWeight: fontWeight,
            isItalic: fontStyleItalic,
            textDecorationNone: decoNone,
            textIndentEm: textIndentEm,
            marginTop: marginTopEm,
            marginBottom: marginBottomEm,
            marginLeft: marginLeftEm,
            marginRight: marginRightEm,
            paddingTop: includeBoxDecorations ? paddingTopEm : nil,
            paddingBottom: includeBoxDecorations ? paddingBottomEm : nil,
            paddingLeft: includeBoxDecorations ? paddingLeftEm : nil,
            paddingRight: includeBoxDecorations ? paddingRightEm : nil,
            lineHeight: lineHeight,
            letterSpacingEm: letterSpacingEm,
            isLinkListItem: isLinkListItem ? true : nil,
            suppressListMarker: listStyleNone == true ? true : nil,
            listNestingLevel: listNestingLevel,
            pageBreakBefore: pageBreakBefore ? true : nil,
            elementId: elementId
        )
    }
}

// MARK: - Pure-Swift CSS Cascade & Style Engine

/// Pure-Swift CSS parser, selector matcher, cascade resolver, and computed-style engine for EPUB & KF8/MOBI.
/// Zero WebKit / JavaScript dependency — 100% deterministic native Swift.
public final class CSSStyleEngine {
    public typealias ImportResolver = (_ href: String, _ basePath: String?) -> (css: String, resolvedPath: String)?

    private struct Specificity: Comparable, Hashable {
        let ids: Int
        let classes: Int
        let tags: Int

        static func < (lhs: Specificity, rhs: Specificity) -> Bool {
            if lhs.ids != rhs.ids { return lhs.ids < rhs.ids }
            if lhs.classes != rhs.classes { return lhs.classes < rhs.classes }
            return lhs.tags < rhs.tags
        }
    }

    private enum Combinator: Equatable {
        case descendant
        case child
        case adjacentSibling
        case generalSibling
    }

    private enum AttributeOp: Equatable {
        case exists
        case equals
        case includesWord
        case dashMatch
        case prefix
        case suffix
        case substring
    }

    private struct AttributeMatcher: Equatable {
        let name: String
        let op: AttributeOp
        let value: String?
    }

    private struct CompoundSelector {
        var tag: String?
        var id: String?
        var classes: [String] = []
        var attributes: [AttributeMatcher] = []
        var requireFirstChild: Bool = false
        var isUnmatchable: Bool = false
    }

    private struct SelectorSegment {
        let combinatorToPrevious: Combinator?
        let compound: CompoundSelector
    }

    private struct Declaration {
        let property: String
        let value: String
        let important: Bool
    }

    private struct Rule {
        let segments: [SelectorSegment] // left-to-right; matched right-to-left
        let specificity: Specificity
        let order: Int
        let declarations: [Declaration]
    }

    private var rulesById: [String: [Rule]] = [:]
    private var rulesByClass: [String: [Rule]] = [:]
    private var rulesByTag: [String: [Rule]] = [:]
    private var universalRules: [Rule] = []
    private var nextOrder: Int = 0
    public private(set) var fontFaces: [CSSFontFaceRule] = []
    public var hasRules: Bool { nextOrder > 0 }

    public init() {}

    /// Parse and append a stylesheet into the engine, optionally resolving `@import` directives.
    public func addStylesheet(
        _ css: String,
        basePath: String? = nil,
        importResolver: ImportResolver? = nil
    ) {
        var visited: Set<String> = []
        if let basePath { visited.insert(basePath.lowercased()) }
        parseStylesheetInternal(css, basePath: basePath, importResolver: importResolver, visited: &visited, depth: 0)
    }

    private func parseStylesheetInternal(
        _ rawCSS: String,
        basePath: String?,
        importResolver: ImportResolver?,
        visited: inout Set<String>,
        depth: Int
    ) {
        guard depth <= 6, !rawCSS.isEmpty else { return }
        let css = stripComments(rawCSS)
        let chars = Array(css.unicodeScalars)
        let n = chars.count
        var i = 0

        func skipWS() {
            while i < n && (chars[i] == " " || chars[i] == "\t" || chars[i] == "\n" || chars[i] == "\r" || chars[i] == "\u{FEFF}") {
                i += 1
            }
        }

        func readBalancedBlock() -> String {
            // Assumes chars[i] == "{"
            guard i < n && chars[i] == "{" else { return "" }
            i += 1
            let start = i
            var braceDepth = 1
            var inQuote: UnicodeScalar?
            while i < n && braceDepth > 0 {
                let c = chars[i]
                if let q = inQuote {
                    if c == "\\" && i + 1 < n {
                        i += 2
                        continue
                    }
                    if c == q { inQuote = nil }
                } else {
                    if c == "\"" || c == "'" {
                        inQuote = c
                    } else if c == "{" {
                        braceDepth += 1
                    } else if c == "}" {
                        braceDepth -= 1
                        if braceDepth == 0 {
                            let body = String(String.UnicodeScalarView(chars[start..<i]))
                            i += 1
                            return body
                        }
                    }
                }
                i += 1
            }
            return String(String.UnicodeScalarView(chars[start..<min(i, n)]))
        }

        func readUntilSemicolonOrBrace() -> (text: String, endedWithBrace: Bool) {
            let start = i
            var inQuote: UnicodeScalar?
            while i < n {
                let c = chars[i]
                if let q = inQuote {
                    if c == "\\" && i + 1 < n {
                        i += 2
                        continue
                    }
                    if c == q { inQuote = nil }
                } else {
                    if c == "\"" || c == "'" {
                        inQuote = c
                    } else if c == ";" {
                        let txt = String(String.UnicodeScalarView(chars[start..<i]))
                        i += 1
                        return (txt, false)
                    } else if c == "{" {
                        let txt = String(String.UnicodeScalarView(chars[start..<i]))
                        return (txt, true)
                    } else if c == "}" {
                        let txt = String(String.UnicodeScalarView(chars[start..<i]))
                        i += 1
                        return (txt, false)
                    }
                }
                i += 1
            }
            return (String(String.UnicodeScalarView(chars[start..<n])), false)
        }

        while i < n {
            skipWS()
            if i >= n { break }

            // At-rule: @import, @media, @font-face, @charset, @namespace, @page, @supports, ...
            if chars[i] == "@" {
                let (prelude, hasBlock) = readUntilSemicolonOrBrace()
                let trimmedPrelude = prelude.trimmingCharacters(in: .whitespacesAndNewlines)
                let lowerPrelude = trimmedPrelude.lowercased()

                if hasBlock {
                    let blockBody = readBalancedBlock()
                    if lowerPrelude.hasPrefix("@media") {
                        let query = lowerPrelude.dropFirst("@media".count).trimmingCharacters(in: .whitespacesAndNewlines)
                        let skipMedia = query.contains("print") || query.contains("speech") || query.contains("amzn-mobi")
                        if !skipMedia {
                            parseStylesheetInternal(blockBody, basePath: basePath, importResolver: importResolver, visited: &visited, depth: depth + 1)
                        }
                    } else if lowerPrelude.hasPrefix("@supports") {
                        parseStylesheetInternal(blockBody, basePath: basePath, importResolver: importResolver, visited: &visited, depth: depth + 1)
                    } else if lowerPrelude.hasPrefix("@font-face") {
                        parseFontFace(blockBody)
                    }
                } else if lowerPrelude.hasPrefix("@import"), let resolver = importResolver {
                    if let importHref = extractImportURL(from: trimmedPrelude),
                       let loaded = resolver(importHref, basePath) {
                        let key = loaded.resolvedPath.lowercased()
                        if !visited.contains(key) {
                            visited.insert(key)
                            parseStylesheetInternal(loaded.css, basePath: loaded.resolvedPath, importResolver: importResolver, visited: &visited, depth: depth + 1)
                        }
                    }
                }
                continue
            }

            // Regular rule: selectorList { declarations }
            let (selectorText, hasBlock) = readUntilSemicolonOrBrace()
            guard hasBlock else { continue }
            let declBody = readBalancedBlock()

            let declarations = parseDeclarations(declBody)
            guard !declarations.isEmpty else { continue }

            let selectorStrings = splitSelectorList(selectorText)
            for rawSel in selectorStrings {
                guard let (segments, spec) = parseSelector(rawSel) else { continue }
                let order = nextOrder
                nextOrder += 1
                let rule = Rule(segments: segments, specificity: spec, order: order, declarations: declarations)
                indexRule(rule)
            }
        }
    }

    private func indexRule(_ rule: Rule) {
        guard let last = rule.segments.last?.compound else { return }
        if let id = last.id {
            rulesById[id, default: []].append(rule)
        } else if let firstClass = last.classes.first {
            rulesByClass[firstClass, default: []].append(rule)
        } else if let tag = last.tag {
            rulesByTag[tag, default: []].append(rule)
        } else {
            universalRules.append(rule)
        }
    }

    private func parseFontFace(_ body: String) {
        let decls = parseDeclarations(body)
        var family: String?
        var srcURL: String?
        var weight: String?
        var style: String?
        for d in decls {
            switch d.property {
            case "font-family":
                family = d.value.trimmingCharacters(in: CharacterSet(charactersIn: "\"' "))
            case "src":
                if let url = extractFirstCSSURL(from: d.value) {
                    srcURL = url
                }
            case "font-weight":
                weight = d.value
            case "font-style":
                style = d.value
            default:
                break
            }
        }
        if let family, !family.isEmpty, let srcURL, !srcURL.isEmpty {
            fontFaces.append(CSSFontFaceRule(fontFamily: family, srcURL: srcURL, fontWeight: weight, fontStyle: style))
        }
    }

    // MARK: - Style Computation

    /// Compute the cascaded & inherited `CSSComputedStyle` for `node` given its `ancestors` (root-to-parent)
    /// and the parent's already-computed style.
    public func computeStyle(
        for node: CSSDOMNode,
        ancestors: [CSSDOMNode],
        parentStyle: CSSComputedStyle?,
        inlineStyle: String? = nil
    ) -> CSSComputedStyle {
        var result = CSSComputedStyle()

        // 1. Inherit inherited properties from parent
        if let parent = parentStyle {
            result.visibilityHidden = parent.visibilityHidden
            result.colorHex = parent.colorHex
            result.textAlign = parent.textAlign
            result.fontSizeEm = parent.fontSizeEm
            result.hasExplicitFontSize = parent.hasExplicitFontSize
            result.fontWeight = parent.fontWeight
            result.fontStyleItalic = parent.fontStyleItalic
            result.textIndentEm = parent.textIndentEm
            result.lineHeight = parent.lineHeight
            result.letterSpacingEm = parent.letterSpacingEm
            result.writingMode = parent.writingMode
            result.listStyleNone = parent.listStyleNone
            if parent.textDecoration == .underline || parent.textDecoration == .lineThrough || parent.textDecoration == .underlineAndLineThrough {
                result.textDecoration = parent.textDecoration
            }
        }

        // 2. HTML legacy presentational attributes (lowest specificity)
        var presDecls: [Declaration] = []
        if let align = node.attributes["align"]?.trimmingCharacters(in: .whitespacesAndNewlines), !align.isEmpty {
            presDecls.append(Declaration(property: "text-align", value: align, important: false))
        }
        if node.tag == "center" {
            presDecls.append(Declaration(property: "text-align", value: "center", important: false))
        }
        if node.tag == "font", let color = node.attributes["color"], !color.isEmpty {
            presDecls.append(Declaration(property: "color", value: color, important: false))
        }
        if let bgcolor = node.attributes["bgcolor"], !bgcolor.isEmpty {
            presDecls.append(Declaration(property: "background-color", value: bgcolor, important: false))
        }

        // 3. Collect candidate matching rules from indexed buckets
        var matched: [Rule] = []
        if hasRules {
            if let id = node.id, let bucket = rulesById[id] {
                for rule in bucket where matches(rule: rule, node: node, ancestors: ancestors) {
                    matched.append(rule)
                }
            }
            if !node.classes.isEmpty {
                var seenOrders: Set<Int> = []
                for cls in node.classes {
                    if let bucket = rulesByClass[cls] {
                        for rule in bucket {
                            if seenOrders.insert(rule.order).inserted && matches(rule: rule, node: node, ancestors: ancestors) {
                                matched.append(rule)
                            }
                        }
                    }
                }
            }
            if let bucket = rulesByTag[node.tag] {
                for rule in bucket where matches(rule: rule, node: node, ancestors: ancestors) {
                    matched.append(rule)
                }
            }
            for rule in universalRules where matches(rule: rule, node: node, ancestors: ancestors) {
                matched.append(rule)
            }
        }

        matched.sort { lhs, rhs in
            if lhs.specificity != rhs.specificity {
                return lhs.specificity < rhs.specificity
            }
            return lhs.order < rhs.order
        }

        let inlineDecls: [Declaration]
        if let inlineStyle, !inlineStyle.isEmpty {
            inlineDecls = parseDeclarations(inlineStyle)
        } else {
            inlineDecls = []
        }

        // 4. Cascade order: presentational -> normal stylesheet -> normal inline -> !important stylesheet -> !important inline
        let parentFontEm = parentStyle?.fontSizeEm ?? 1.0
        var borderSides = BorderAccumulator()

        // Pass A: normal declarations
        for d in presDecls {
            applyDeclaration(d, to: &result, borders: &borderSides, parentFontEm: parentFontEm, parentStyle: parentStyle)
        }
        for rule in matched {
            for d in rule.declarations where !d.important {
                applyDeclaration(d, to: &result, borders: &borderSides, parentFontEm: parentFontEm, parentStyle: parentStyle)
            }
        }
        for d in inlineDecls where !d.important {
            applyDeclaration(d, to: &result, borders: &borderSides, parentFontEm: parentFontEm, parentStyle: parentStyle)
        }

        // Pass B: !important declarations
        for rule in matched {
            for d in rule.declarations where d.important {
                applyDeclaration(d, to: &result, borders: &borderSides, parentFontEm: parentFontEm, parentStyle: parentStyle)
            }
        }
        for d in inlineDecls where d.important {
            applyDeclaration(d, to: &result, borders: &borderSides, parentFontEm: parentFontEm, parentStyle: parentStyle)
        }

        // Finalize borders (resolve effective width/color only when style is not none/hidden)
        borderSides.finalize(into: &result)
        return result
    }

    // MARK: - Selector Matching

    private func matches(rule: Rule, node: CSSDOMNode, ancestors: [CSSDOMNode]) -> Bool {
        let segs = rule.segments
        guard !segs.isEmpty else { return false }
        let lastIdx = segs.count - 1
        guard matchesCompound(segs[lastIdx].compound, node: node) else { return false }
        if lastIdx == 0 { return true }
        return matchChain(segments: segs, segIndex: lastIdx - 1, combinator: segs[lastIdx].combinatorToPrevious, currentNode: node, ancestorIndex: ancestors.count - 1, ancestors: ancestors)
    }

    private func matchChain(
        segments: [SelectorSegment],
        segIndex: Int,
        combinator: Combinator?,
        currentNode: CSSDOMNode,
        ancestorIndex: Int,
        ancestors: [CSSDOMNode]
    ) -> Bool {
        let targetCompound = segments[segIndex].compound
        switch combinator {
        case .child:
            guard ancestorIndex >= 0 else { return false }
            let parent = ancestors[ancestorIndex]
            guard matchesCompound(targetCompound, node: parent) else { return false }
            if segIndex == 0 { return true }
            return matchChain(segments: segments, segIndex: segIndex - 1, combinator: segments[segIndex].combinatorToPrevious, currentNode: parent, ancestorIndex: ancestorIndex - 1, ancestors: ancestors)

        case .descendant, nil:
            var idx = ancestorIndex
            while idx >= 0 {
                let candidate = ancestors[idx]
                if matchesCompound(targetCompound, node: candidate) {
                    if segIndex == 0 { return true }
                    if matchChain(segments: segments, segIndex: segIndex - 1, combinator: segments[segIndex].combinatorToPrevious, currentNode: candidate, ancestorIndex: idx - 1, ancestors: ancestors) {
                        return true
                    }
                }
                idx -= 1
            }
            return false

        case .adjacentSibling, .generalSibling:
            guard let prevTag = currentNode.previousSiblingTag else { return false }
            let pseudoPrev = CSSDOMNode(tag: prevTag, classes: currentNode.previousSiblingClasses)
            guard matchesCompound(targetCompound, node: pseudoPrev) else { return false }
            if segIndex == 0 { return true }
            return matchChain(segments: segments, segIndex: segIndex - 1, combinator: segments[segIndex].combinatorToPrevious, currentNode: pseudoPrev, ancestorIndex: ancestorIndex, ancestors: ancestors)
        }
    }

    private func matchesCompound(_ c: CompoundSelector, node: CSSDOMNode) -> Bool {
        if c.isUnmatchable { return false }
        if let tag = c.tag, tag != node.tag { return false }
        if let id = c.id, id != node.id { return false }
        if !c.classes.isEmpty {
            for cls in c.classes {
                if !node.classes.contains(cls) { return false }
            }
        }
        if c.requireFirstChild && node.childIndex != 0 { return false }
        if !c.attributes.isEmpty {
            for attr in c.attributes {
                if !matchesAttribute(attr, on: node) { return false }
            }
        }
        return true
    }

    private func matchesAttribute(_ matcher: AttributeMatcher, on node: CSSDOMNode) -> Bool {
        let actual = node.attributes[matcher.name]
            ?? (matcher.name.contains(":") ? node.attributes[String(matcher.name.split(separator: ":").last ?? "")] : nil)
        guard let actual else { return false }
        switch matcher.op {
        case .exists:
            return true
        case .equals:
            return actual == (matcher.value ?? "")
        case .includesWord:
            guard let target = matcher.value, !target.isEmpty else { return false }
            return actual.split(whereSeparator: { $0.isWhitespace }).contains { String($0) == target }
        case .dashMatch:
            guard let target = matcher.value else { return false }
            return actual == target || actual.hasPrefix(target + "-")
        case .prefix:
            guard let target = matcher.value, !target.isEmpty else { return false }
            return actual.hasPrefix(target)
        case .suffix:
            guard let target = matcher.value, !target.isEmpty else { return false }
            return actual.hasSuffix(target)
        case .substring:
            guard let target = matcher.value, !target.isEmpty else { return false }
            return actual.contains(target)
        }
    }

    // MARK: - Selector Parsing

    private func splitSelectorList(_ raw: String) -> [String] {
        var parts: [String] = []
        var current = ""
        var bracketDepth = 0
        var parenDepth = 0
        var inQuote: Character?

        for ch in raw {
            if let q = inQuote {
                current.append(ch)
                if ch == q { inQuote = nil }
                continue
            }
            if ch == "\"" || ch == "'" {
                inQuote = ch
                current.append(ch)
            } else if ch == "[" {
                bracketDepth += 1
                current.append(ch)
            } else if ch == "]" {
                bracketDepth = max(0, bracketDepth - 1)
                current.append(ch)
            } else if ch == "(" {
                parenDepth += 1
                current.append(ch)
            } else if ch == ")" {
                parenDepth = max(0, parenDepth - 1)
                current.append(ch)
            } else if ch == "," && bracketDepth == 0 && parenDepth == 0 {
                let trimmed = current.trimmingCharacters(in: .whitespacesAndNewlines)
                if !trimmed.isEmpty { parts.append(trimmed) }
                current = ""
            } else {
                current.append(ch)
            }
        }
        let trimmed = current.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty { parts.append(trimmed) }
        return parts
    }

    private func parseSelector(_ raw: String) -> ([SelectorSegment], Specificity)? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }

        // Tokenize into compound strings + combinators
        var rawParts: [(combinator: Combinator?, token: String)] = []
        let chars = Array(trimmed)
        let n = chars.count
        var i = 0
        var pendingCombinator: Combinator? = nil
        var sawWhitespace = false

        while i < n {
            let ch = chars[i]
            if ch.isWhitespace {
                sawWhitespace = true
                i += 1
                continue
            }
            if ch == ">" || ch == "+" || ch == "~" {
                switch ch {
                case ">": pendingCombinator = .child
                case "+": pendingCombinator = .adjacentSibling
                case "~": pendingCombinator = .generalSibling
                default: break
                }
                sawWhitespace = false
                i += 1
                continue
            }

            // Read one compound selector token
            let start = i
            var bracketDepth = 0
            var parenDepth = 0
            var inQuote: Character?
            while i < n {
                let c = chars[i]
                if let q = inQuote {
                    if c == q { inQuote = nil }
                    i += 1
                    continue
                }
                if c == "\"" || c == "'" {
                    inQuote = c
                    i += 1
                } else if c == "[" {
                    bracketDepth += 1
                    i += 1
                } else if c == "]" {
                    bracketDepth = max(0, bracketDepth - 1)
                    i += 1
                } else if c == "(" {
                    parenDepth += 1
                    i += 1
                } else if c == ")" {
                    parenDepth = max(0, parenDepth - 1)
                    i += 1
                } else if bracketDepth == 0 && parenDepth == 0 && (c.isWhitespace || c == ">" || c == "+" || c == "~") {
                    break
                } else {
                    i += 1
                }
            }

            let token = String(chars[start..<i])
            let comb: Combinator? = rawParts.isEmpty ? nil : (pendingCombinator ?? (sawWhitespace ? .descendant : .descendant))
            rawParts.append((comb, token))
            pendingCombinator = nil
            sawWhitespace = false
        }

        guard !rawParts.isEmpty else { return nil }

        var segments: [SelectorSegment] = []
        var ids = 0
        var classes = 0
        var tags = 0

        for part in rawParts {
            guard let (compound, cIds, cClasses, cTags) = parseCompoundSelector(part.token) else {
                return nil
            }
            if compound.isUnmatchable { return nil }
            ids += cIds
            classes += cClasses
            tags += cTags
            segments.append(SelectorSegment(combinatorToPrevious: part.combinator, compound: compound))
        }

        return (segments, Specificity(ids: ids, classes: classes, tags: tags))
    }

    private func parseCompoundSelector(_ token: String) -> (CompoundSelector, Int, Int, Int)? {
        var compound = CompoundSelector()
        var ids = 0
        var classes = 0
        var tags = 0

        let chars = Array(token)
        let n = chars.count
        var i = 0

        func readIdent() -> String {
            let start = i
            while i < n {
                let c = chars[i]
                if c == "." || c == "#" || c == "[" || c == ":" || c == "]" || c == "(" || c == ")" {
                    break
                }
                i += 1
            }
            return String(chars[start..<i])
        }

        // Optional leading type selector or universal `*`
        if i < n && chars[i] != "." && chars[i] != "#" && chars[i] != "[" && chars[i] != ":" {
            if chars[i] == "*" {
                i += 1
            } else {
                let rawTag = readIdent().lowercased()
                if !rawTag.isEmpty {
                    // Strip namespace prefix like `epub|nav` -> `nav`
                    let local = rawTag.split(separator: "|").last.map(String.init) ?? rawTag
                    if local != "*" {
                        compound.tag = local
                        tags += 1
                    }
                }
            }
        }

        while i < n {
            let ch = chars[i]
            if ch == "#" {
                i += 1
                let id = readIdent()
                guard !id.isEmpty else { return nil }
                compound.id = id
                ids += 1
            } else if ch == "." {
                i += 1
                let cls = readIdent()
                guard !cls.isEmpty else { return nil }
                compound.classes.append(cls)
                classes += 1
            } else if ch == "[" {
                i += 1
                let start = i
                var inQuote: Character?
                while i < n {
                    let c = chars[i]
                    if let q = inQuote {
                        if c == q { inQuote = nil }
                    } else if c == "\"" || c == "'" {
                        inQuote = c
                    } else if c == "]" {
                        break
                    }
                    i += 1
                }
                let inner = String(chars[start..<i]).trimmingCharacters(in: .whitespacesAndNewlines)
                if i < n && chars[i] == "]" { i += 1 }
                if let attr = parseAttributeMatcher(inner) {
                    compound.attributes.append(attr)
                    classes += 1
                }
            } else if ch == ":" {
                // Pseudo-element `::...` or pseudo-class `:...`
                let isDoubleColon = (i + 1 < n && chars[i + 1] == ":")
                i += isDoubleColon ? 2 : 1
                let start = i
                var parenDepth = 0
                while i < n {
                    let c = chars[i]
                    if c == "(" {
                        parenDepth += 1
                    } else if c == ")" {
                        parenDepth = max(0, parenDepth - 1)
                    } else if parenDepth == 0 && (c == "." || c == "#" || c == "[" || c == ":") {
                        break
                    }
                    i += 1
                }
                let pseudo = String(chars[start..<i]).lowercased()
                if isDoubleColon {
                    // Pseudo-elements like ::before, ::after, ::first-letter do not style the element itself
                    compound.isUnmatchable = true
                    return (compound, ids, classes, tags)
                }
                switch pseudo {
                case "link", "visited", "any-link":
                    classes += 1
                case "first-child", "first-of-type":
                    compound.requireFirstChild = true
                    classes += 1
                case "hover", "active", "focus", "focus-visible", "focus-within", "target",
                     "before", "after", "first-letter", "first-line", "checked", "disabled":
                    compound.isUnmatchable = true
                    return (compound, ids, classes, tags)
                default:
                    if pseudo.hasPrefix("nth-") || pseudo.hasPrefix("lang(") || pseudo.hasPrefix("not(") {
                        // Conservative: ignore complex functional pseudo-classes rather than misapplying
                        compound.isUnmatchable = true
                        return (compound, ids, classes, tags)
                    }
                    classes += 1
                }
            } else {
                i += 1
            }
        }

        return (compound, ids, classes, tags)
    }

    private func parseAttributeMatcher(_ inner: String) -> AttributeMatcher? {
        guard !inner.isEmpty else { return nil }
        let ops: [(String, AttributeOp)] = [
            ("~=", .includesWord),
            ("|=", .dashMatch),
            ("^=", .prefix),
            ("$=", .suffix),
            ("*=", .substring),
            ("=", .equals)
        ]
        for (sym, op) in ops {
            if let range = inner.range(of: sym) {
                let rawName = String(inner[..<range.lowerBound])
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                    .lowercased()
                    .replacingOccurrences(of: "|", with: ":")
                let rawVal = String(inner[range.upperBound...])
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                    .trimmingCharacters(in: CharacterSet(charactersIn: "\"'"))
                return AttributeMatcher(name: rawName, op: op, value: rawVal)
            }
        }
        let cleanName = inner.lowercased().replacingOccurrences(of: "|", with: ":")
        return AttributeMatcher(name: cleanName, op: .exists, value: nil)
    }

    // MARK: - Declaration Parsing

    private func parseDeclarations(_ body: String) -> [Declaration] {
        var results: [Declaration] = []
        let chars = Array(body)
        let n = chars.count
        var i = 0

        while i < n {
            // Split on `;` outside quotes and parentheses
            let start = i
            var inQuote: Character?
            var parenDepth = 0
            while i < n {
                let c = chars[i]
                if let q = inQuote {
                    if c == "\\" && i + 1 < n {
                        i += 2
                        continue
                    }
                    if c == q { inQuote = nil }
                } else {
                    if c == "\"" || c == "'" {
                        inQuote = c
                    } else if c == "(" {
                        parenDepth += 1
                    } else if c == ")" {
                        parenDepth = max(0, parenDepth - 1)
                    } else if c == ";" && parenDepth == 0 {
                        break
                    }
                }
                i += 1
            }
            let chunk = String(chars[start..<i]).trimmingCharacters(in: .whitespacesAndNewlines)
            if i < n && chars[i] == ";" { i += 1 }
            guard !chunk.isEmpty, let colonIdx = chunk.firstIndex(of: ":") else { continue }

            let prop = String(chunk[..<colonIdx]).trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            var val = String(chunk[chunk.index(after: colonIdx)...]).trimmingCharacters(in: .whitespacesAndNewlines)
            guard !prop.isEmpty, !val.isEmpty else { continue }

            var important = false
            let lowerVal = val.lowercased()
            if lowerVal.hasSuffix("!important") {
                important = true
                val = String(val.dropLast("!important".count)).trimmingCharacters(in: .whitespacesAndNewlines)
            } else if let impRange = lowerVal.range(of: #"!\s*important\s*$"#, options: .regularExpression) {
                important = true
                val = String(val[..<impRange.lowerBound]).trimmingCharacters(in: .whitespacesAndNewlines)
            }

            guard !val.isEmpty else { continue }
            results.append(Declaration(property: prop, value: val, important: important))
        }
        return results
    }

    // MARK: - Property Application & Shorthand Expansion

    private struct BorderSideState {
        var widthPt: Double?
        var style: String?
        var colorHex: String?
    }

    private struct BorderAccumulator {
        var top = BorderSideState()
        var right = BorderSideState()
        var bottom = BorderSideState()
        var left = BorderSideState()

        func resolve(_ side: BorderSideState) -> (widthPt: Double?, colorHex: String?) {
            if let st = side.style, st == "none" || st == "hidden" {
                return (nil, nil)
            }
            if let w = side.widthPt {
                if w <= 0 { return (nil, nil) }
                // If style was explicitly set OR width > 0 with shorthand, treat as visible unless explicitly none
                if side.style == nil && side.colorHex == nil {
                    return (nil, nil)
                }
                return (w, side.colorHex)
            }
            if let st = side.style, st != "none" && st != "hidden" {
                // CSS default border width when style is set without width is medium (~2.5pt)
                return (2.5, side.colorHex)
            }
            return (nil, nil)
        }

        func finalize(into style: inout CSSComputedStyle) {
            let l = resolve(left)
            style.borderLeftWidthPt = l.widthPt
            style.borderLeftColorHex = l.colorHex

            let r = resolve(right)
            style.borderRightWidthPt = r.widthPt
            style.borderRightColorHex = r.colorHex

            let t = resolve(top)
            style.borderTopWidthPt = t.widthPt
            style.borderTopColorHex = t.colorHex

            let b = resolve(bottom)
            style.borderBottomWidthPt = b.widthPt
            style.borderBottomColorHex = b.colorHex
        }
    }

    private func applyDeclaration(
        _ decl: Declaration,
        to style: inout CSSComputedStyle,
        borders: inout BorderAccumulator,
        parentFontEm: Double,
        parentStyle: CSSComputedStyle?
    ) {
        let prop = decl.property
        let val = decl.value
        let lower = val.lowercased()

        switch prop {
        case "display":
            switch lower {
            case "none": style.display = .hidden
            case "block", "flex", "grid", "flow-root", "table-caption": style.display = .block
            case "inline", "inline-flex", "inline-grid": style.display = .inline
            case "inline-block": style.display = .inlineBlock
            case "list-item": style.display = .listItem
            case "table", "inline-table": style.display = .table
            case "table-row": style.display = .tableRow
            case "table-cell": style.display = .tableCell
            default: break
            }

        case "visibility":
            if lower == "hidden" || lower == "collapse" {
                style.visibilityHidden = true
            } else if lower == "visible" {
                style.visibilityHidden = false
            }

        case "color":
            if lower == "inherit" {
                style.colorHex = parentStyle?.colorHex
            } else if let hex = Self.parseColorHex(val) {
                style.colorHex = hex
                style.hasDirectColor = true
            }

        case "background-color":
            if lower == "transparent" || lower == "none" {
                style.backgroundColorHex = nil
            } else if lower == "inherit" {
                style.backgroundColorHex = parentStyle?.backgroundColorHex
            } else if let hex = Self.parseColorHex(val) {
                style.backgroundColorHex = hex
            }

        case "background":
            if lower == "none" || lower == "transparent" {
                style.backgroundColorHex = nil
            } else {
                // Extract color token from background shorthand (ignoring url(...), repeat, position)
                for tok in tokenizeCSSValues(val) {
                    let tl = tok.lowercased()
                    if tl == "transparent" {
                        style.backgroundColorHex = nil
                        break
                    }
                    if let hex = Self.parseColorHex(tok) {
                        style.backgroundColorHex = hex
                        break
                    }
                }
            }

        case "text-align":
            switch lower {
            case "left", "start", "-webkit-left": style.textAlign = .left
            case "center", "-webkit-center": style.textAlign = .center
            case "right", "end", "-webkit-right": style.textAlign = .right
            case "justify": style.textAlign = .justify
            case "inherit": style.textAlign = parentStyle?.textAlign
            default: break
            }

        case "font-size":
            if let computed = Self.parseFontSizeEm(val, parentEm: parentFontEm) {
                style.fontSizeEm = max(0.55, min(3.5, computed))
                style.hasExplicitFontSize = true
            }

        case "font-weight":
            if let w = Self.parseFontWeight(lower, parentWeight: parentStyle?.fontWeight) {
                style.fontWeight = w
            }

        case "font-style":
            if lower == "italic" || lower == "oblique" {
                style.fontStyleItalic = true
            } else if lower == "normal" {
                style.fontStyleItalic = false
            } else if lower == "inherit" {
                style.fontStyleItalic = parentStyle?.fontStyleItalic
            }

        case "font":
            applyFontShorthand(val, to: &style, parentFontEm: parentFontEm, parentStyle: parentStyle)

        case "text-decoration", "text-decoration-line":
            if lower == "none" {
                style.textDecoration = .plain
            } else {
                let hasU = lower.contains("underline")
                let hasS = lower.contains("line-through")
                if hasU && hasS {
                    style.textDecoration = .underlineAndLineThrough
                } else if hasU {
                    style.textDecoration = .underline
                } else if hasS {
                    style.textDecoration = .lineThrough
                }
            }

        case "text-indent":
            if lower == "inherit" {
                style.textIndentEm = parentStyle?.textIndentEm
            } else if let em = Self.parseLengthEm(val, currentFontEm: style.fontSizeEm) {
                style.textIndentEm = max(-4.0, min(8.0, em))
            }

        case "line-height":
            if lower == "normal" {
                style.lineHeight = nil
            } else if lower == "inherit" {
                style.lineHeight = parentStyle?.lineHeight
            } else if let lh = Self.parseLineHeight(val, currentFontEm: style.fontSizeEm) {
                style.lineHeight = max(1.0, min(3.0, lh))
            }

        case "letter-spacing":
            if lower == "normal" {
                style.letterSpacingEm = 0
            } else if let em = Self.parseLengthEm(val, currentFontEm: style.fontSizeEm) {
                style.letterSpacingEm = max(-0.2, min(1.5, em))
            }

        case "margin":
            let vals = tokenizeCSSValues(val).map { Self.parseLengthEm($0, currentFontEm: style.fontSizeEm) }
            if let (t, r, b, l) = expandFourBoxValues(vals) {
                if let t { style.marginTopEm = t }
                if let r { style.marginRightEm = r }
                if let b { style.marginBottomEm = b }
                if let l { style.marginLeftEm = l }
            }
        case "margin-top":
            if let em = Self.parseLengthEm(val, currentFontEm: style.fontSizeEm) { style.marginTopEm = em }
        case "margin-bottom":
            if let em = Self.parseLengthEm(val, currentFontEm: style.fontSizeEm) { style.marginBottomEm = em }
        case "margin-left":
            if let em = Self.parseLengthEm(val, currentFontEm: style.fontSizeEm) { style.marginLeftEm = em }
        case "margin-right":
            if let em = Self.parseLengthEm(val, currentFontEm: style.fontSizeEm) { style.marginRightEm = em }

        case "padding":
            let vals = tokenizeCSSValues(val).map { Self.parseLengthEm($0, currentFontEm: style.fontSizeEm) }
            if let (t, r, b, l) = expandFourBoxValues(vals) {
                if let t { style.paddingTopEm = max(0, t) }
                if let r { style.paddingRightEm = max(0, r) }
                if let b { style.paddingBottomEm = max(0, b) }
                if let l { style.paddingLeftEm = max(0, l) }
            }
        case "padding-top":
            if let em = Self.parseLengthEm(val, currentFontEm: style.fontSizeEm) { style.paddingTopEm = max(0, em) }
        case "padding-bottom":
            if let em = Self.parseLengthEm(val, currentFontEm: style.fontSizeEm) { style.paddingBottomEm = max(0, em) }
        case "padding-left":
            if let em = Self.parseLengthEm(val, currentFontEm: style.fontSizeEm) { style.paddingLeftEm = max(0, em) }
        case "padding-right":
            if let em = Self.parseLengthEm(val, currentFontEm: style.fontSizeEm) { style.paddingRightEm = max(0, em) }

        case "border":
            let parsed = parseBorderShorthand(val, currentFontEm: style.fontSizeEm)
            applyBorderSide(parsed, to: &borders.top)
            applyBorderSide(parsed, to: &borders.right)
            applyBorderSide(parsed, to: &borders.bottom)
            applyBorderSide(parsed, to: &borders.left)
        case "border-left":
            applyBorderSide(parseBorderShorthand(val, currentFontEm: style.fontSizeEm), to: &borders.left)
        case "border-right":
            applyBorderSide(parseBorderShorthand(val, currentFontEm: style.fontSizeEm), to: &borders.right)
        case "border-top":
            applyBorderSide(parseBorderShorthand(val, currentFontEm: style.fontSizeEm), to: &borders.top)
        case "border-bottom":
            applyBorderSide(parseBorderShorthand(val, currentFontEm: style.fontSizeEm), to: &borders.bottom)

        case "border-width":
            let vals = tokenizeCSSValues(val).map { Self.parseBorderWidthPt($0, currentFontEm: style.fontSizeEm) }
            if let (t, r, b, l) = expandFourBoxValues(vals) {
                if let t { borders.top.widthPt = t }
                if let r { borders.right.widthPt = r }
                if let b { borders.bottom.widthPt = b }
                if let l { borders.left.widthPt = l }
            }
        case "border-left-width":
            if let w = Self.parseBorderWidthPt(val, currentFontEm: style.fontSizeEm) { borders.left.widthPt = w }
        case "border-right-width":
            if let w = Self.parseBorderWidthPt(val, currentFontEm: style.fontSizeEm) { borders.right.widthPt = w }
        case "border-top-width":
            if let w = Self.parseBorderWidthPt(val, currentFontEm: style.fontSizeEm) { borders.top.widthPt = w }
        case "border-bottom-width":
            if let w = Self.parseBorderWidthPt(val, currentFontEm: style.fontSizeEm) { borders.bottom.widthPt = w }

        case "border-style":
            let vals = tokenizeCSSValues(val).map { Optional($0.lowercased()) }
            if let (t, r, b, l) = expandFourBoxValues(vals) {
                if let t { borders.top.style = t }
                if let r { borders.right.style = r }
                if let b { borders.bottom.style = b }
                if let l { borders.left.style = l }
            }
        case "border-left-style": borders.left.style = lower
        case "border-right-style": borders.right.style = lower
        case "border-top-style": borders.top.style = lower
        case "border-bottom-style": borders.bottom.style = lower

        case "border-color":
            let vals = tokenizeCSSValues(val).map { Self.parseColorHex($0) }
            if let (t, r, b, l) = expandFourBoxValues(vals) {
                if let t { borders.top.colorHex = t }
                if let r { borders.right.colorHex = r }
                if let b { borders.bottom.colorHex = b }
                if let l { borders.left.colorHex = l }
            }
        case "border-left-color":
            if let c = Self.parseColorHex(val) { borders.left.colorHex = c }
        case "border-right-color":
            if let c = Self.parseColorHex(val) { borders.right.colorHex = c }
        case "border-top-color":
            if let c = Self.parseColorHex(val) { borders.top.colorHex = c }
        case "border-bottom-color":
            if let c = Self.parseColorHex(val) { borders.bottom.colorHex = c }

        case "list-style", "list-style-type":
            let tokens = tokenizeCSSValues(val).map { $0.lowercased() }
            if tokens.contains("none") {
                style.listStyleNone = true
            } else if !tokens.isEmpty {
                style.listStyleNone = false
            }

        case "writing-mode", "-epub-writing-mode", "-webkit-writing-mode":
            if lower.contains("vertical") || lower.contains("horizontal") {
                style.writingMode = lower
            }

        case "page-break-before", "break-before":
            if lower == "always" || lower == "page" || lower == "left" || lower == "right" {
                style.pageBreakBefore = true
            }

        default:
            break
        }
    }

    private func applyFontShorthand(
        _ val: String,
        to style: inout CSSComputedStyle,
        parentFontEm: Double,
        parentStyle: CSSComputedStyle?
    ) {
        for tok in tokenizeCSSValues(val) {
            let tl = tok.lowercased()
            if tl == "italic" || tl == "oblique" {
                style.fontStyleItalic = true
            } else if tl == "bold" || tl == "bolder" || tl == "700" || tl == "800" || tl == "900" {
                style.fontWeight = Self.parseFontWeight(tl, parentWeight: parentStyle?.fontWeight)
            } else if tok.contains("/") {
                let parts = tok.split(separator: "/", maxSplits: 1).map(String.init)
                if let sz = Self.parseFontSizeEm(parts[0], parentEm: parentFontEm) {
                    style.fontSizeEm = max(0.55, min(3.5, sz))
                    style.hasExplicitFontSize = true
                }
                if parts.count == 2, let lh = Self.parseLineHeight(parts[1], currentFontEm: style.fontSizeEm) {
                    style.lineHeight = max(1.0, min(3.0, lh))
                }
            } else if let sz = Self.parseFontSizeEm(tok, parentEm: parentFontEm) {
                style.fontSizeEm = max(0.55, min(3.5, sz))
                style.hasExplicitFontSize = true
            }
        }
    }

    private func parseBorderShorthand(_ val: String, currentFontEm: Double) -> BorderSideState {
        let lower = val.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if lower == "none" || lower == "0" || lower == "hidden" {
            return BorderSideState(widthPt: 0, style: "none", colorHex: nil)
        }
        var side = BorderSideState()
        let borderStyles: Set<String> = [
            "none", "hidden", "solid", "dotted", "dashed", "double", "groove", "ridge", "inset", "outset"
        ]
        for tok in tokenizeCSSValues(val) {
            let tl = tok.lowercased()
            if borderStyles.contains(tl) {
                side.style = tl
            } else if let w = Self.parseBorderWidthPt(tok, currentFontEm: currentFontEm) {
                side.widthPt = w
            } else if let hex = Self.parseColorHex(tok) {
                side.colorHex = hex
            }
        }
        return side
    }

    private func applyBorderSide(_ parsed: BorderSideState, to target: inout BorderSideState) {
        if parsed.style == "none" || parsed.style == "hidden" || parsed.widthPt == 0 {
            target.widthPt = 0
            target.style = "none"
            target.colorHex = nil
            return
        }
        if let w = parsed.widthPt { target.widthPt = w }
        if let s = parsed.style { target.style = s }
        if let c = parsed.colorHex { target.colorHex = c }
    }

    private func expandFourBoxValues<T>(_ values: [T?]) -> (T?, T?, T?, T?)? {
        switch values.count {
        case 1: return (values[0], values[0], values[0], values[0])
        case 2: return (values[0], values[1], values[0], values[1])
        case 3: return (values[0], values[1], values[2], values[1])
        case 4...: return (values[0], values[1], values[2], values[3])
        default: return nil
        }
    }

    // MARK: - CSS Value Parsers (Public Utilities)

    public static func parseFontSizeEm(_ raw: String, parentEm: Double = 1.0) -> Double? {
        let s = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        switch s {
        case "xx-small": return 0.6
        case "x-small": return 0.75
        case "small": return 0.89
        case "medium": return 1.0
        case "large": return 1.2
        case "x-large": return 1.5
        case "xx-large": return 2.0
        case "xxx-large": return 2.5
        case "smaller": return parentEm * 0.85
        case "larger": return parentEm * 1.2
        case "inherit": return parentEm
        default: break
        }
        if s.hasSuffix("%"), let num = Double(s.dropLast()) {
            return parentEm * (num / 100.0)
        }
        if s.hasSuffix("rem"), let num = Double(s.dropLast(3)) {
            return num
        }
        if s.hasSuffix("em"), let num = Double(s.dropLast(2)) {
            return parentEm * num
        }
        if s.hasSuffix("px"), let num = Double(s.dropLast(2)) {
            return num / 16.0
        }
        if s.hasSuffix("pt"), let num = Double(s.dropLast(2)) {
            return num / 12.0
        }
        return nil
    }

    public static func parseLengthEm(_ raw: String, currentFontEm: Double = 1.0) -> Double? {
        let s = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if s == "0" || s == "0px" || s == "0pt" || s == "0em" || s == "0rem" || s == "0%" {
            return 0.0
        }
        if s == "auto" || s == "none" { return nil }
        if s.hasSuffix("rem"), let num = Double(s.dropLast(3)) {
            return num
        }
        if s.hasSuffix("em"), let num = Double(s.dropLast(2)) {
            return num * max(0.5, currentFontEm)
        }
        if s.hasSuffix("ex"), let num = Double(s.dropLast(2)) {
            return num * 0.5 * max(0.5, currentFontEm)
        }
        if s.hasSuffix("ch"), let num = Double(s.dropLast(2)) {
            return num * 0.55 * max(0.5, currentFontEm)
        }
        if s.hasSuffix("px"), let num = Double(s.dropLast(2)) {
            return num / 16.0
        }
        if s.hasSuffix("pt"), let num = Double(s.dropLast(2)) {
            return num / 12.0
        }
        if s.hasSuffix("cm"), let num = Double(s.dropLast(2)) {
            return num * 2.36
        }
        if s.hasSuffix("mm"), let num = Double(s.dropLast(2)) {
            return num * 0.236
        }
        if s.hasSuffix("in"), let num = Double(s.dropLast(2)) {
            return num * 6.0
        }
        if s.hasSuffix("%"), let num = Double(s.dropLast()) {
            // Percentage on margin/padding/indent relative to an ~32em measure
            return (num / 100.0) * 32.0
        }
        return nil
    }

    public static func parseBorderWidthPt(_ raw: String, currentFontEm: Double = 1.0) -> Double? {
        let s = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        switch s {
        case "0", "0px", "0pt", "0em", "0rem", "none": return 0.0
        case "thin": return 1.0
        case "medium": return 2.5
        case "thick": return 4.5
        default: break
        }
        if s.hasSuffix("px"), let num = Double(s.dropLast(2)) {
            if num <= 0 { return 0 }
            return max(0.75, min(36.0, num * 0.85))
        }
        if s.hasSuffix("pt"), let num = Double(s.dropLast(2)) {
            if num <= 0 { return 0 }
            return max(0.75, min(36.0, num))
        }
        if s.hasSuffix("rem"), let num = Double(s.dropLast(3)) {
            if num <= 0 { return 0 }
            return max(0.75, min(36.0, num * 16.0))
        }
        if s.hasSuffix("em"), let num = Double(s.dropLast(2)) {
            if num <= 0 { return 0 }
            return max(0.75, min(36.0, num * 16.0 * max(0.6, currentFontEm)))
        }
        if s.hasSuffix("mm"), let num = Double(s.dropLast(2)) {
            if num <= 0 { return 0 }
            return max(0.75, min(36.0, num * 2.83))
        }
        return nil
    }

    public static func parseFontWeight(_ lower: String, parentWeight: Int? = nil) -> Int? {
        switch lower {
        case "normal": return 400
        case "bold": return 700
        case "bolder": return min(900, (parentWeight ?? 400) + 200)
        case "lighter": return max(100, (parentWeight ?? 400) - 200)
        case "inherit": return parentWeight
        default:
            if let num = Int(lower), num >= 100 && num <= 900 {
                return num
            }
            return nil
        }
    }

    public static func parseLineHeight(_ raw: String, currentFontEm: Double = 1.0) -> Double? {
        let s = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if let plain = Double(s), plain > 0 {
            return plain
        }
        if s.hasSuffix("%"), let num = Double(s.dropLast()), num > 0 {
            return num / 100.0
        }
        if let em = parseLengthEm(s, currentFontEm: currentFontEm), em > 0 {
            return em / max(0.5, currentFontEm)
        }
        return nil
    }

    /// Parses `#RGB`, `#RGBA`, `#RRGGBB`, `#RRGGBBAA`, `rgb()`, `rgba()`, `hsl()`, `hsla()`, and CSS named colors
    /// into normalized `#RRGGBB` or `#RRGGBBAA` hex strings. Returns `nil` for `transparent` / invalid colors.
    public static func parseColorHex(_ raw: String) -> String? {
        let s = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !s.isEmpty, s != "transparent", s != "inherit", s != "initial", s != "unset", s != "currentcolor" else {
            return nil
        }

        // Hex colors
        if s.hasPrefix("#") {
            let hex = String(s.dropFirst())
            guard hex.allSatisfy({ $0.isHexDigit }) else { return nil }
            switch hex.count {
            case 3:
                let chars = Array(hex)
                return "#\(chars[0])\(chars[0])\(chars[1])\(chars[1])\(chars[2])\(chars[2])".uppercased()
            case 4:
                let chars = Array(hex)
                if chars[3] == "0" { return nil }
                return "#\(chars[0])\(chars[0])\(chars[1])\(chars[1])\(chars[2])\(chars[2])\(chars[3])\(chars[3])".uppercased()
            case 6:
                return "#\(hex.uppercased())"
            case 8:
                let alphaHex = String(hex.suffix(2))
                if alphaHex == "00" { return nil }
                return "#\(hex.uppercased())"
            default:
                return nil
            }
        }

        // rgb(...) / rgba(...)
        if (s.hasPrefix("rgb(") || s.hasPrefix("rgba(")) && s.hasSuffix(")") {
            guard let openParen = s.firstIndex(of: "(") else { return nil }
            let inner = String(s[s.index(after: openParen)..<s.index(before: s.endIndex)])
            let cleaned = inner.replacingOccurrences(of: "/", with: " ").replacingOccurrences(of: ",", with: " ")
            let parts = cleaned.split(whereSeparator: { $0.isWhitespace }).map(String.init)
            guard parts.count >= 3 else { return nil }

            func parseChannel(_ tok: String) -> Int? {
                if tok.hasSuffix("%"), let pct = Double(tok.dropLast()) {
                    return max(0, min(255, Int(round(pct * 2.55))))
                }
                if let val = Double(tok) {
                    return max(0, min(255, Int(round(val))))
                }
                return nil
            }

            guard let r = parseChannel(parts[0]),
                  let g = parseChannel(parts[1]),
                  let b = parseChannel(parts[2]) else { return nil }

            if parts.count >= 4 {
                let aTok = parts[3]
                let alpha: Double
                if aTok.hasSuffix("%"), let pct = Double(aTok.dropLast()) {
                    alpha = max(0, min(1, pct / 100.0))
                } else if let a = Double(aTok) {
                    alpha = max(0, min(1, a))
                } else {
                    alpha = 1.0
                }
                if alpha <= 0.01 { return nil }
                if alpha < 0.995 {
                    let aByte = max(1, min(255, Int(round(alpha * 255.0))))
                    return String(format: "#%02X%02X%02X%02X", r, g, b, aByte)
                }
            }
            return String(format: "#%02X%02X%02X", r, g, b)
        }

        // hsl(...) / hsla(...)
        if (s.hasPrefix("hsl(") || s.hasPrefix("hsla(")) && s.hasSuffix(")") {
            guard let openParen = s.firstIndex(of: "(") else { return nil }
            let inner = String(s[s.index(after: openParen)..<s.index(before: s.endIndex)])
            let cleaned = inner.replacingOccurrences(of: "/", with: " ").replacingOccurrences(of: ",", with: " ")
            let parts = cleaned.split(whereSeparator: { $0.isWhitespace }).map(String.init)
            guard parts.count >= 3 else { return nil }
            let hStr = parts[0].replacingOccurrences(of: "deg", with: "")
            guard let hRaw = Double(hStr),
                  parts[1].hasSuffix("%"), let sPct = Double(parts[1].dropLast()),
                  parts[2].hasSuffix("%"), let lPct = Double(parts[2].dropLast()) else { return nil }

            let h = ((hRaw.truncatingRemainder(dividingBy: 360.0)) + 360.0).truncatingRemainder(dividingBy: 360.0) / 360.0
            let sat = max(0, min(1, sPct / 100.0))
            let lig = max(0, min(1, lPct / 100.0))

            let (r, g, b) = hslToRGB(h: h, s: sat, l: lig)
            if parts.count >= 4 {
                let aTok = parts[3]
                let alpha: Double = aTok.hasSuffix("%") ? (Double(aTok.dropLast()) ?? 100) / 100.0 : (Double(aTok) ?? 1.0)
                if alpha <= 0.01 { return nil }
                if alpha < 0.995 {
                    return String(format: "#%02X%02X%02X%02X", r, g, b, max(1, min(255, Int(round(alpha * 255.0)))))
                }
            }
            return String(format: "#%02X%02X%02X", r, g, b)
        }

        return namedColors[s]
    }

    private static func hslToRGB(h: Double, s: Double, l: Double) -> (Int, Int, Int) {
        if s == 0 {
            let v = max(0, min(255, Int(round(l * 255))))
            return (v, v, v)
        }
        func hue2rgb(_ p: Double, _ q: Double, _ tIn: Double) -> Double {
            var t = tIn
            if t < 0 { t += 1 }
            if t > 1 { t -= 1 }
            if t < 1.0 / 6.0 { return p + (q - p) * 6.0 * t }
            if t < 1.0 / 2.0 { return q }
            if t < 2.0 / 3.0 { return p + (q - p) * (2.0 / 3.0 - t) * 6.0 }
            return p
        }
        let q = l < 0.5 ? l * (1.0 + s) : l + s - l * s
        let p = 2.0 * l - q
        let r = Int(round(hue2rgb(p, q, h + 1.0 / 3.0) * 255.0))
        let g = Int(round(hue2rgb(p, q, h) * 255.0))
        let b = Int(round(hue2rgb(p, q, h - 1.0 / 3.0) * 255.0))
        return (max(0, min(255, r)), max(0, min(255, g)), max(0, min(255, b)))
    }

    // MARK: - String Helpers

    private func stripComments(_ css: String) -> String {
        guard css.contains("/*") else { return css }
        var output = ""
        output.reserveCapacity(css.count)
        let scalars = Array(css.unicodeScalars)
        let n = scalars.count
        var i = 0
        var inQuote: UnicodeScalar?

        while i < n {
            let c = scalars[i]
            if let q = inQuote {
                output.unicodeScalars.append(c)
                if c == "\\" && i + 1 < n {
                    i += 1
                    output.unicodeScalars.append(scalars[i])
                } else if c == q {
                    inQuote = nil
                }
                i += 1
                continue
            }
            if c == "\"" || c == "'" {
                inQuote = c
                output.unicodeScalars.append(c)
                i += 1
            } else if c == "/" && i + 1 < n && scalars[i + 1] == "*" {
                i += 2
                while i + 1 < n && !(scalars[i] == "*" && scalars[i + 1] == "/") {
                    i += 1
                }
                i = min(n, i + 2)
                output.append(" ")
            } else {
                output.unicodeScalars.append(c)
                i += 1
            }
        }
        return output
    }

    private func tokenizeCSSValues(_ raw: String) -> [String] {
        var tokens: [String] = []
        var current = ""
        var parenDepth = 0
        var inQuote: Character?

        for ch in raw {
            if let q = inQuote {
                current.append(ch)
                if ch == q { inQuote = nil }
                continue
            }
            if ch == "\"" || ch == "'" {
                inQuote = ch
                current.append(ch)
            } else if ch == "(" {
                parenDepth += 1
                current.append(ch)
            } else if ch == ")" {
                parenDepth = max(0, parenDepth - 1)
                current.append(ch)
            } else if ch.isWhitespace && parenDepth == 0 {
                if !current.isEmpty {
                    tokens.append(current)
                    current = ""
                }
            } else {
                current.append(ch)
            }
        }
        if !current.isEmpty { tokens.append(current) }
        return tokens
    }

    private func extractImportURL(from prelude: String) -> String? {
        if let url = extractFirstCSSURL(from: prelude) {
            return url
        }
        // @import "foo.css" or @import 'foo.css'
        let afterImport = prelude.dropFirst("@import".count).trimmingCharacters(in: .whitespacesAndNewlines)
        if let first = afterImport.first, first == "\"" || first == "'" {
            let rest = afterImport.dropFirst()
            if let endQuote = rest.firstIndex(of: first) {
                return String(rest[..<endQuote])
            }
        }
        return nil
    }

    private func extractFirstCSSURL(from text: String) -> String? {
        guard let regex = try? NSRegularExpression(pattern: #"url\(\s*['"]?([^'")]+)['"]?\s*\)"#, options: [.caseInsensitive]) else {
            return nil
        }
        let ns = text as NSString
        guard let match = regex.firstMatch(in: text, range: NSRange(location: 0, length: ns.length)),
              match.numberOfRanges >= 2 else {
            return nil
        }
        let r = match.range(at: 1)
        guard r.location != NSNotFound else { return nil }
        return ns.substring(with: r).trimmingCharacters(in: .whitespacesAndNewlines)
    }

    // MARK: - Complete Standard CSS Named Colors

    private static let namedColors: [String: String] = [
        "aliceblue": "#F0F8FF", "antiquewhite": "#FAEBD7", "aqua": "#00FFFF", "aquamarine": "#7FFFD4",
        "azure": "#F0FFFF", "beige": "#F5F5DC", "bisque": "#FFE4C4", "black": "#000000",
        "blanchedalmond": "#FFEBCD", "blue": "#0000FF", "blueviolet": "#8A2BE2", "brown": "#A52A2A",
        "burlywood": "#DEB887", "cadetblue": "#5F9EA0", "chartreuse": "#7FFF00", "chocolate": "#D2691E",
        "coral": "#FF7F50", "cornflowerblue": "#6495ED", "cornsilk": "#FFF8DC", "crimson": "#DC143C",
        "cyan": "#00FFFF", "darkblue": "#00008B", "darkcyan": "#008B8B", "darkgoldenrod": "#B8860B",
        "darkgray": "#A9A9A9", "darkgreen": "#006400", "darkgrey": "#A9A9A9", "darkkhaki": "#BDB76B",
        "darkmagenta": "#8B008B", "darkolivegreen": "#556B2F", "darkorange": "#FF8C00", "darkorchid": "#9932CC",
        "darkred": "#8B0000", "darksalmon": "#E9967A", "darkseagreen": "#8FBC8F", "darkslateblue": "#483D8B",
        "darkslategray": "#2F4F4F", "darkslategrey": "#2F4F4F", "darkturquoise": "#00CED1", "darkviolet": "#9400D3",
        "deeppink": "#FF1493", "deepskyblue": "#00BFFF", "dimgray": "#696969", "dimgrey": "#696969",
        "dodgerblue": "#1E90FF", "firebrick": "#B22222", "floralwhite": "#FFFAF0", "forestgreen": "#228B22",
        "fuchsia": "#FF00FF", "gainsboro": "#DCDCDC", "ghostwhite": "#F8F8FF", "gold": "#FFD700",
        "goldenrod": "#DAA520", "gray": "#808080", "green": "#008000", "greenyellow": "#ADFF2F",
        "grey": "#808080", "honeydew": "#F0FFF0", "hotpink": "#FF69B4", "indianred": "#CD5C5C",
        "indigo": "#4B0082", "ivory": "#FFFFF0", "khaki": "#F0E68C", "lavender": "#E6E6FA",
        "lavenderblush": "#FFF0F5", "lawngreen": "#7CFC00", "lemonchiffon": "#FFFACD", "lightblue": "#ADD8E6",
        "lightcoral": "#F08080", "lightcyan": "#E0FFFF", "lightgoldenrodyellow": "#FAFAD2", "lightgray": "#D3D3D3",
        "lightgreen": "#90EE90", "lightgrey": "#D3D3D3", "lightpink": "#FFB6C1", "lightsalmon": "#FFA07A",
        "lightseagreen": "#20B2AA", "lightskyblue": "#87CEFA", "lightslategray": "#778899", "lightslategrey": "#778899",
        "lightsteelblue": "#B0C4DE", "lightyellow": "#FFFFE0", "lime": "#00FF00", "limegreen": "#32CD32",
        "linen": "#FAF0E6", "magenta": "#FF00FF", "maroon": "#800000", "mediumaquamarine": "#66CDAA",
        "mediumblue": "#0000CD", "mediumorchid": "#BA55D3", "mediumpurple": "#9370DB", "mediumseagreen": "#3CB371",
        "mediumslateblue": "#7B68EE", "mediumspringgreen": "#00FA9A", "mediumturquoise": "#48D1CC", "mediumvioletred": "#C71585",
        "midnightblue": "#191970", "mintcream": "#F5FFFA", "mistyrose": "#FFE4E1", "moccasin": "#FFE4B5",
        "navajowhite": "#FFDEAD", "navy": "#000080", "oldlace": "#FDF5E6", "olive": "#808000",
        "olivedrab": "#6B8E23", "orange": "#FFA500", "orangered": "#FF4500", "orchid": "#DA70D6",
        "palegoldenrod": "#EEE8AA", "palegreen": "#98FB98", "paleturquoise": "#AFEEEE", "palevioletred": "#DB7093",
        "papayawhip": "#FFEFD5", "peachpuff": "#FFDAB9", "peru": "#CD853F", "pink": "#FFC0CB",
        "plum": "#DDA0DD", "powderblue": "#B0E0E6", "purple": "#800080", "rebeccapurple": "#663399",
        "red": "#FF0000", "rosybrown": "#BC8F8F", "royalblue": "#4169E1", "saddlebrown": "#8B4513",
        "salmon": "#FA8072", "sandybrown": "#F4A460", "seagreen": "#2E8B57", "seashell": "#FFF5EE",
        "sienna": "#A0522D", "silver": "#C0C0C0", "skyblue": "#87CEEB", "slateblue": "#6A5ACD",
        "slategray": "#708090", "slategrey": "#708090", "snow": "#FFFAFA", "springgreen": "#00FF7F",
        "steelblue": "#4682B4", "tan": "#D2B48C", "teal": "#008080", "thistle": "#D8BFD8",
        "tomato": "#FF6347", "turquoise": "#40E0D0", "violet": "#EE82EE", "wheat": "#F5DEB3",
        "white": "#FFFFFF", "whitesmoke": "#F5F5F5", "yellow": "#FFFF00", "yellowgreen": "#9ACD32"
    ]
}
