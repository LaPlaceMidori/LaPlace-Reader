import AppKit
import Foundation
import LaPlaceCore

// MARK: - Syntax Token & Palette Models

public enum SyntaxTokenKind: String, Sendable, Hashable {
    case plain
    case keyword
    case string
    case comment
    case number
    case type
    case function
    case property
    case preprocessor
    case punctuation
    case tag
    case attribute
}

public struct SyntaxToken: Sendable, Hashable {
    public let kind: SyntaxTokenKind
    public let range: NSRange

    public init(kind: SyntaxTokenKind, range: NSRange) {
        self.kind = kind
        self.range = range
    }
}

public struct CodeHighlightPalette: Sendable, Hashable, Identifiable {
    public let id: String
    public let displayName: String
    public let isDark: Bool
    public let backgroundHex: String
    public let plainHex: String
    public let keywordHex: String
    public let stringHex: String
    public let commentHex: String
    public let numberHex: String
    public let typeHex: String
    public let functionHex: String
    public let propertyHex: String
    public let preprocessorHex: String
    public let tagHex: String
    public let attributeHex: String

    public init(
        id: String,
        displayName: String,
        isDark: Bool,
        backgroundHex: String,
        plainHex: String,
        keywordHex: String,
        stringHex: String,
        commentHex: String,
        numberHex: String,
        typeHex: String,
        functionHex: String,
        propertyHex: String,
        preprocessorHex: String,
        tagHex: String,
        attributeHex: String
    ) {
        self.id = id
        self.displayName = displayName
        self.isDark = isDark
        self.backgroundHex = backgroundHex
        self.plainHex = plainHex
        self.keywordHex = keywordHex
        self.stringHex = stringHex
        self.commentHex = commentHex
        self.numberHex = numberHex
        self.typeHex = typeHex
        self.functionHex = functionHex
        self.propertyHex = propertyHex
        self.preprocessorHex = preprocessorHex
        self.tagHex = tagHex
        self.attributeHex = attributeHex
    }

    public func colorHex(for kind: SyntaxTokenKind) -> String {
        switch kind {
        case .plain, .punctuation: return plainHex
        case .keyword: return keywordHex
        case .string: return stringHex
        case .comment: return commentHex
        case .number: return numberHex
        case .type: return typeHex
        case .function: return functionHex
        case .property: return propertyHex
        case .preprocessor: return preprocessorHex
        case .tag: return tagHex
        case .attribute: return attributeHex
        }
    }
}

// MARK: - Native Swift Code Syntax Highlighter

/// Pure-Swift lexer and syntax highlighter supporting 16 languages and 12 curated Light & Dark palettes.
public enum CodeSyntaxHighlighter: Sendable {

    // MARK: - 12 Curated Palettes

    public static let allPalettes: [CodeHighlightPalette] = [
        CodeHighlightPalette(
            id: "github-light", displayName: "GitHub 浅色", isDark: false,
            backgroundHex: "#F6F8FA", plainHex: "#24292F", keywordHex: "#CF222E",
            stringHex: "#0A3069", commentHex: "#6E7781", numberHex: "#0550AE",
            typeHex: "#953800", functionHex: "#8250DF", propertyHex: "#0550AE",
            preprocessorHex: "#CF222E", tagHex: "#116329", attributeHex: "#0550AE"
        ),
        CodeHighlightPalette(
            id: "github-dark", displayName: "GitHub 深色", isDark: true,
            backgroundHex: "#161B22", plainHex: "#E6EDF3", keywordHex: "#FF7B72",
            stringHex: "#A5D6FF", commentHex: "#8B949E", numberHex: "#79C0FF",
            typeHex: "#FFA657", functionHex: "#D2A8FF", propertyHex: "#79C0FF",
            preprocessorHex: "#FF7B72", tagHex: "#7EE787", attributeHex: "#79C0FF"
        ),
        CodeHighlightPalette(
            id: "xcode-light", displayName: "Xcode 浅色", isDark: false,
            backgroundHex: "#F5F5F7", plainHex: "#1D1D1F", keywordHex: "#9B2393",
            stringHex: "#C41A16", commentHex: "#5D6C79", numberHex: "#1C00CF",
            typeHex: "#3900A0", functionHex: "#326D74", propertyHex: "#326D74",
            preprocessorHex: "#643820", tagHex: "#9B2393", attributeHex: "#836C28"
        ),
        CodeHighlightPalette(
            id: "xcode-dark", displayName: "Xcode 深色", isDark: true,
            backgroundHex: "#1F1F24", plainHex: "#FFFFFF", keywordHex: "#FC5FA3",
            stringHex: "#FC6A5D", commentHex: "#6C7986", numberHex: "#D0BF69",
            typeHex: "#5DD8FF", functionHex: "#67B7A4", propertyHex: "#A167E6",
            preprocessorHex: "#FD8F3F", tagHex: "#FC5FA3", attributeHex: "#BF8555"
        ),
        CodeHighlightPalette(
            id: "one-light", displayName: "One 浅色", isDark: false,
            backgroundHex: "#FAFAFA", plainHex: "#383A42", keywordHex: "#A626A4",
            stringHex: "#50A14F", commentHex: "#A0A1A7", numberHex: "#986801",
            typeHex: "#C18401", functionHex: "#4078F2", propertyHex: "#E45649",
            preprocessorHex: "#A626A4", tagHex: "#E45649", attributeHex: "#986801"
        ),
        CodeHighlightPalette(
            id: "one-dark", displayName: "One 深色", isDark: true,
            backgroundHex: "#282C34", plainHex: "#ABB2BF", keywordHex: "#C678DD",
            stringHex: "#98C379", commentHex: "#5C6370", numberHex: "#D19A66",
            typeHex: "#E5C07B", functionHex: "#61AFEF", propertyHex: "#E06C75",
            preprocessorHex: "#C678DD", tagHex: "#E06C75", attributeHex: "#D19A66"
        ),
        CodeHighlightPalette(
            id: "solarized-light", displayName: "Solarized 浅色", isDark: false,
            backgroundHex: "#FDF6E3", plainHex: "#657B83", keywordHex: "#859900",
            stringHex: "#2AA198", commentHex: "#93A1A1", numberHex: "#D33682",
            typeHex: "#B58900", functionHex: "#268BD2", propertyHex: "#268BD2",
            preprocessorHex: "#CB4B16", tagHex: "#268BD2", attributeHex: "#93A1A1"
        ),
        CodeHighlightPalette(
            id: "solarized-dark", displayName: "Solarized 深色", isDark: true,
            backgroundHex: "#002B36", plainHex: "#839496", keywordHex: "#859900",
            stringHex: "#2AA198", commentHex: "#586E75", numberHex: "#D33682",
            typeHex: "#B58900", functionHex: "#268BD2", propertyHex: "#268BD2",
            preprocessorHex: "#CB4B16", tagHex: "#268BD2", attributeHex: "#93A1A1"
        ),
        CodeHighlightPalette(
            id: "dracula", displayName: "Dracula", isDark: true,
            backgroundHex: "#282A36", plainHex: "#F8F8F2", keywordHex: "#FF79C6",
            stringHex: "#F1FA8C", commentHex: "#6272A4", numberHex: "#BD93F9",
            typeHex: "#8BE9FD", functionHex: "#50FA7B", propertyHex: "#8BE9FD",
            preprocessorHex: "#FF79C6", tagHex: "#FF79C6", attributeHex: "#50FA7B"
        ),
        CodeHighlightPalette(
            id: "nord", displayName: "Nord", isDark: true,
            backgroundHex: "#2E3440", plainHex: "#D8DEE9", keywordHex: "#81A1C1",
            stringHex: "#A3BE8C", commentHex: "#616E88", numberHex: "#B48EAD",
            typeHex: "#8FBCBB", functionHex: "#88C0D0", propertyHex: "#88C0D0",
            preprocessorHex: "#5E81AC", tagHex: "#81A1C1", attributeHex: "#8FBCBB"
        ),
        CodeHighlightPalette(
            id: "monokai", displayName: "Monokai", isDark: true,
            backgroundHex: "#272822", plainHex: "#F8F8F2", keywordHex: "#F92672",
            stringHex: "#E6DB74", commentHex: "#75715E", numberHex: "#AE81FF",
            typeHex: "#66D9EF", functionHex: "#A6E22E", propertyHex: "#FD971F",
            preprocessorHex: "#F92672", tagHex: "#F92672", attributeHex: "#A6E22E"
        ),
        CodeHighlightPalette(
            id: "catppuccin-latte", displayName: "Catppuccin 浅色", isDark: false,
            backgroundHex: "#EFF1F5", plainHex: "#4C4F69", keywordHex: "#8839EF",
            stringHex: "#40A02B", commentHex: "#9CA0B0", numberHex: "#FE640B",
            typeHex: "#DF8E1D", functionHex: "#1E66F5", propertyHex: "#179299",
            preprocessorHex: "#EA76CB", tagHex: "#1E66F5", attributeHex: "#DF8E1D"
        ),
        CodeHighlightPalette(
            id: "catppuccin-mocha", displayName: "Catppuccin 深色", isDark: true,
            backgroundHex: "#1E1E2E", plainHex: "#CDD6F4", keywordHex: "#CBA6F7",
            stringHex: "#A6E3A1", commentHex: "#6C7086", numberHex: "#FAB387",
            typeHex: "#F9E2AF", functionHex: "#89B4FA", propertyHex: "#94E2D5",
            preprocessorHex: "#F5C2E7", tagHex: "#89B4FA", attributeHex: "#F9E2AF"
        ),
    ]

    public static func palette(for theme: CodeHighlightTheme, isDark: Bool = false) -> CodeHighlightPalette {
        switch theme {
        case .auto: return isDark ? palette(named: "github-dark") : palette(named: "github-light")
        case .githubLight: return palette(named: "github-light")
        case .githubDark: return palette(named: "github-dark")
        case .xcodeLight: return palette(named: "xcode-light")
        case .xcodeDark: return palette(named: "xcode-dark")
        case .oneLight: return palette(named: "one-light")
        case .oneDark: return palette(named: "one-dark")
        case .solarizedLight: return palette(named: "solarized-light")
        case .solarizedDark: return palette(named: "solarized-dark")
        case .dracula: return palette(named: "dracula")
        case .nord: return palette(named: "nord")
        case .monokai: return palette(named: "monokai")
        }
    }

    public static func palette(named name: String?, isDark: Bool = false) -> CodeHighlightPalette {
        let normalized = (name ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if !normalized.isEmpty && normalized != "auto" && normalized != "default" {
            let hyphenated = normalized
                .replacingOccurrences(of: "light", with: "-light")
                .replacingOccurrences(of: "dark", with: "-dark")
                .replacingOccurrences(of: "--", with: "-")
            if let exact = allPalettes.first(where: {
                $0.id == normalized ||
                $0.id == hyphenated ||
                $0.displayName.lowercased() == normalized
            }) {
                return exact
            }
        }
        return isDark ? allPalettes[1] : allPalettes[0] // github-dark / github-light
    }

    // MARK: - Language Normalization

    public enum Language: String, Sendable, CaseIterable {
        case swift, python, javascript, typescript, rust, go, c, cpp, java, kotlin, dart, json, sql, html, css, bash, markdown, plain

        public static func resolve(_ raw: String?) -> Language {
            guard let raw = raw?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(), !raw.isEmpty else {
                return .plain
            }
            let cleaned = raw
                .replacingOccurrences(of: "language-", with: "")
                .replacingOccurrences(of: "lang-", with: "")
                .split(separator: " ").first.map(String.init) ?? raw

            switch cleaned {
            case "swift": return .swift
            case "python", "py", "python3": return .python
            case "javascript", "js", "jsx", "mjs", "cjs": return .javascript
            case "typescript", "ts", "tsx": return .typescript
            case "rust", "rs": return .rust
            case "go", "golang": return .go
            case "c", "h": return .c
            case "cpp", "c++", "cc", "cxx", "hpp", "objc", "objective-c": return .cpp
            case "java": return .java
            case "kotlin", "kt", "kts": return .kotlin
            case "dart", "flutter": return .dart
            case "json", "jsonc", "json5": return .json
            case "sql", "sqlite", "mysql", "postgresql", "postgres": return .sql
            case "html", "htm", "xhtml", "xml", "svg": return .html
            case "css", "scss", "sass", "less": return .css
            case "bash", "sh", "zsh", "shell", "console", "terminal": return .bash
            case "markdown", "md": return .markdown
            default: return .plain
            }
        }
    }

    // MARK: - Highlight Entry Points

    public static func highlight(
        _ code: String,
        language: String?,
        themeName: String? = nil,
        fontSize: CGFloat = 13,
        isDark: Bool = false
    ) -> NSAttributedString {
        let resolvedPalette = palette(named: themeName, isDark: isDark)
        return highlight(code, language: language, palette: resolvedPalette, fontSize: fontSize)
    }

    public static func highlight(
        _ code: String,
        language: String?,
        palette: CodeHighlightPalette,
        fontSize: CGFloat = 13
    ) -> NSAttributedString {
        let baseFont = NSFont.monospacedSystemFont(ofSize: fontSize, weight: .regular)
        let boldFont = NSFont.monospacedSystemFont(ofSize: fontSize, weight: .semibold)
        let italicFont = NSFontManager.shared.convert(baseFont, toHaveTrait: .italicFontMask)

        let paragraphStyle = NSMutableParagraphStyle()
        paragraphStyle.lineSpacing = max(3, fontSize * 0.25)
        paragraphStyle.tabStops = (1...8).map { NSTextTab(textAlignment: .left, location: CGFloat($0) * fontSize * 2.4) }

        let result = NSMutableAttributedString(string: code, attributes: [
            .font: baseFont,
            .foregroundColor: nsColor(hex: palette.plainHex) ?? NSColor.labelColor,
            .paragraphStyle: paragraphStyle
        ])

        let tokens = tokenize(code, language: language)
        for token in tokens where token.kind != .plain {
            guard token.range.location >= 0,
                  token.range.location + token.range.length <= result.length else {
                continue
            }
            if let color = nsColor(hex: palette.colorHex(for: token.kind)) {
                result.addAttribute(.foregroundColor, value: color, range: token.range)
            }
            if token.kind == .keyword {
                result.addAttribute(.font, value: boldFont, range: token.range)
            } else if token.kind == .comment {
                result.addAttribute(.font, value: italicFont, range: token.range)
            }
        }
        return result
    }

    // MARK: - Native Scanner / Lexer

    public static func tokenize(_ code: String, language: String?) -> [SyntaxToken] {
        let lang = Language.resolve(language)
        let units = Array(code.utf16)
        guard !units.isEmpty else { return [] }

        switch lang {
        case .html:
            return tokenizeHTML(units)
        case .markdown:
            return tokenizeMarkdown(units)
        case .css:
            return tokenizeCSS(units)
        case .json:
            return tokenizeJSON(units)
        default:
            return tokenizeGeneral(units, language: lang)
        }
    }

    // MARK: - General C-like / Python / SQL / Bash Tokenizer

    private static func tokenizeGeneral(_ u: [UInt16], language: Language) -> [SyntaxToken] {
        var tokens: [SyntaxToken] = []
        let n = u.count
        var i = 0

        let keywords = keywordSet(for: language)
        let isCaseInsensitiveKeywords = (language == .sql)
        let supportsHashComment = (language == .python || language == .bash)
        let supportsDashComment = (language == .sql)
        let supportsSlashComment = (language != .python && language != .bash && language != .sql)
        let supportsBacktickString = (language == .javascript || language == .typescript || language == .go || language == .bash || language == .swift)
        let supportsTripleQuote = (language == .python || language == .swift || language == .kotlin || language == .dart)
        let supportsPreprocessor = (language == .c || language == .cpp || language == .swift || language == .rust)

        while i < n {
            let c = u[i]

            // Whitespace
            if c == 32 || c == 9 || c == 10 || c == 13 {
                i += 1
                continue
            }

            // Line comments: //
            if supportsSlashComment && c == 47 && i + 1 < n && u[i + 1] == 47 {
                let start = i
                i += 2
                while i < n && u[i] != 10 { i += 1 }
                tokens.append(SyntaxToken(kind: .comment, range: NSRange(location: start, length: i - start)))
                continue
            }

            // Block comments: /* ... */
            if (supportsSlashComment || language == .sql) && c == 47 && i + 1 < n && u[i + 1] == 42 {
                let start = i
                i += 2
                var depth = 1
                while i < n && depth > 0 {
                    if language == .swift && u[i] == 47 && i + 1 < n && u[i + 1] == 42 {
                        depth += 1
                        i += 2
                    } else if u[i] == 42 && i + 1 < n && u[i + 1] == 47 {
                        depth -= 1
                        i += 2
                    } else {
                        i += 1
                    }
                }
                tokens.append(SyntaxToken(kind: .comment, range: NSRange(location: start, length: i - start)))
                continue
            }

            // Hash comments: # ... (Python, Bash)
            if supportsHashComment && c == 35 {
                let start = i
                i += 1
                while i < n && u[i] != 10 { i += 1 }
                tokens.append(SyntaxToken(kind: .comment, range: NSRange(location: start, length: i - start)))
                continue
            }

            // SQL -- comments
            if supportsDashComment && c == 45 && i + 1 < n && u[i + 1] == 45 {
                let start = i
                i += 2
                while i < n && u[i] != 10 { i += 1 }
                tokens.append(SyntaxToken(kind: .comment, range: NSRange(location: start, length: i - start)))
                continue
            }

            // Preprocessor / attributes / annotations: #include, #if, @MainActor, #[derive]
            if (supportsPreprocessor && c == 35) || c == 64 {
                let start = i
                i += 1
                if c == 35 && i < n && u[i] == 91 { // Rust #[...]
                    var depth = 1
                    i += 1
                    while i < n && depth > 0 {
                        if u[i] == 91 { depth += 1 }
                        else if u[i] == 93 { depth -= 1 }
                        i += 1
                    }
                } else {
                    while i < n && isIdentPart(u[i]) { i += 1 }
                }
                if i > start + 1 {
                    tokens.append(SyntaxToken(kind: .preprocessor, range: NSRange(location: start, length: i - start)))
                }
                continue
            }

            // Triple-quoted strings """ ... """ or ''' ... '''
            if supportsTripleQuote && (c == 34 || c == 39) && i + 2 < n && u[i + 1] == c && u[i + 2] == c {
                let quote = c
                let start = i
                i += 3
                while i < n {
                    if u[i] == 92 && i + 1 < n {
                        i += 2
                        continue
                    }
                    if u[i] == quote && i + 2 < n && u[i + 1] == quote && u[i + 2] == quote {
                        i += 3
                        break
                    }
                    i += 1
                }
                tokens.append(SyntaxToken(kind: .string, range: NSRange(location: start, length: i - start)))
                continue
            }

            // Single/double/backtick strings
            if c == 34 || c == 39 || (supportsBacktickString && c == 96) {
                // In Rust, single quote before ident can be a lifetime ('a), not a char literal unless closed soon
                if language == .rust && c == 39 {
                    if i + 2 < n && u[i + 1] != 92 && u[i + 2] != 39 {
                        let start = i
                        i += 1
                        while i < n && isIdentPart(u[i]) { i += 1 }
                        tokens.append(SyntaxToken(kind: .type, range: NSRange(location: start, length: i - start)))
                        continue
                    }
                }
                let quote = c
                let start = i
                i += 1
                while i < n {
                    if u[i] == 92 && i + 1 < n {
                        i += 2
                        continue
                    }
                    if u[i] == quote {
                        i += 1
                        break
                    }
                    if quote != 96 && u[i] == 10 {
                        break
                    }
                    i += 1
                }
                tokens.append(SyntaxToken(kind: .string, range: NSRange(location: start, length: i - start)))
                continue
            }

            // Numbers (decimal, hex 0x, binary 0b, float, underscore separators)
            if isDigit(c) {
                let start = i
                i += 1
                while i < n && (isDigit(u[i]) || isHexAlpha(u[i]) || u[i] == 46 || u[i] == 95 || u[i] == 120 || u[i] == 88 || u[i] == 98 || u[i] == 66) {
                    i += 1
                }
                tokens.append(SyntaxToken(kind: .number, range: NSRange(location: start, length: i - start)))
                continue
            }

            // Identifiers, keywords, types, functions, properties
            if isIdentStart(c) {
                let start = i
                let precededByDot = (start > 0 && u[start - 1] == 46)
                i += 1
                while i < n && isIdentPart(u[i]) { i += 1 }

                let word = String(utf16CodeUnits: Array(u[start..<i]), count: i - start)
                let lookup = isCaseInsensitiveKeywords ? word.uppercased() : word

                // Peek ahead past spaces for '('
                var look = i
                while look < n && (u[look] == 32 || u[look] == 9) { look += 1 }
                let followedByParen = (look < n && u[look] == 40)

                let kind: SyntaxTokenKind
                if keywords.contains(lookup) {
                    kind = .keyword
                } else if followedByParen {
                    kind = .function
                } else if precededByDot {
                    kind = .property
                } else if isUpperASCII(u[start]) && word.count > 1 {
                    kind = .type
                } else {
                    kind = .plain
                }
                if kind != .plain {
                    tokens.append(SyntaxToken(kind: kind, range: NSRange(location: start, length: i - start)))
                }
                continue
            }

            // Bash $VAR variables
            if language == .bash && c == 36 {
                let start = i
                i += 1
                if i < n && u[i] == 123 { // ${VAR}
                    while i < n && u[i] != 125 { i += 1 }
                    if i < n { i += 1 }
                } else {
                    while i < n && isIdentPart(u[i]) { i += 1 }
                }
                tokens.append(SyntaxToken(kind: .property, range: NSRange(location: start, length: i - start)))
                continue
            }

            i += 1
        }

        return tokens
    }

    // MARK: - JSON Tokenizer

    private static func tokenizeJSON(_ u: [UInt16]) -> [SyntaxToken] {
        var tokens: [SyntaxToken] = []
        let n = u.count
        var i = 0
        while i < n {
            let c = u[i]
            if c == 34 { // String or key
                let start = i
                i += 1
                while i < n {
                    if u[i] == 92 && i + 1 < n { i += 2; continue }
                    if u[i] == 34 { i += 1; break }
                    i += 1
                }
                var look = i
                while look < n && (u[look] == 32 || u[look] == 9 || u[look] == 10 || u[look] == 13) { look += 1 }
                let isKey = (look < n && u[look] == 58) // ':'
                tokens.append(SyntaxToken(kind: isKey ? .property : .string, range: NSRange(location: start, length: i - start)))
                continue
            }
            if isDigit(c) || (c == 45 && i + 1 < n && isDigit(u[i + 1])) {
                let start = i
                i += 1
                while i < n && (isDigit(u[i]) || u[i] == 46 || u[i] == 101 || u[i] == 69 || u[i] == 43 || u[i] == 45) {
                    i += 1
                }
                tokens.append(SyntaxToken(kind: .number, range: NSRange(location: start, length: i - start)))
                continue
            }
            if isIdentStart(c) {
                let start = i
                while i < n && isIdentPart(u[i]) { i += 1 }
                let word = String(utf16CodeUnits: Array(u[start..<i]), count: i - start)
                if word == "true" || word == "false" || word == "null" {
                    tokens.append(SyntaxToken(kind: .keyword, range: NSRange(location: start, length: i - start)))
                }
                continue
            }
            i += 1
        }
        return tokens
    }

    // MARK: - HTML/XML Tokenizer

    private static func tokenizeHTML(_ u: [UInt16]) -> [SyntaxToken] {
        var tokens: [SyntaxToken] = []
        let n = u.count
        var i = 0
        while i < n {
            if u[i] == 60 { // '<'
                // Comment <!-- ... -->
                if i + 3 < n && u[i + 1] == 33 && u[i + 2] == 45 && u[i + 3] == 45 {
                    let start = i
                    i += 4
                    while i + 2 < n && !(u[i] == 45 && u[i + 1] == 45 && u[i + 2] == 62) { i += 1 }
                    i = min(n, i + 3)
                    tokens.append(SyntaxToken(kind: .comment, range: NSRange(location: start, length: i - start)))
                    continue
                }
                i += 1
                if i < n && (u[i] == 47 || u[i] == 33 || u[i] == 63) { i += 1 }
                let tagStart = i
                while i < n && (isIdentPart(u[i]) || u[i] == 45 || u[i] == 58) { i += 1 }
                if i > tagStart {
                    tokens.append(SyntaxToken(kind: .tag, range: NSRange(location: tagStart, length: i - tagStart)))
                }
                // Attributes until '>'
                while i < n && u[i] != 62 {
                    if u[i] == 34 || u[i] == 39 {
                        let q = u[i]
                        let sStart = i
                        i += 1
                        while i < n && u[i] != q { i += 1 }
                        if i < n { i += 1 }
                        tokens.append(SyntaxToken(kind: .string, range: NSRange(location: sStart, length: i - sStart)))
                    } else if isIdentStart(u[i]) {
                        let aStart = i
                        while i < n && (isIdentPart(u[i]) || u[i] == 45 || u[i] == 58) { i += 1 }
                        tokens.append(SyntaxToken(kind: .attribute, range: NSRange(location: aStart, length: i - aStart)))
                    } else {
                        i += 1
                    }
                }
                if i < n { i += 1 }
            } else {
                i += 1
            }
        }
        return tokens
    }

    // MARK: - CSS Tokenizer

    private static func tokenizeCSS(_ u: [UInt16]) -> [SyntaxToken] {
        var tokens: [SyntaxToken] = []
        let n = u.count
        var i = 0
        var insideBlock = false

        while i < n {
            let c = u[i]
            if c == 47 && i + 1 < n && u[i + 1] == 42 {
                let start = i
                i += 2
                while i + 1 < n && !(u[i] == 42 && u[i + 1] == 47) { i += 1 }
                i = min(n, i + 2)
                tokens.append(SyntaxToken(kind: .comment, range: NSRange(location: start, length: i - start)))
                continue
            }
            if c == 123 { insideBlock = true; i += 1; continue }
            if c == 125 { insideBlock = false; i += 1; continue }
            if c == 34 || c == 39 {
                let q = c
                let start = i
                i += 1
                while i < n && u[i] != q { i += 1 }
                if i < n { i += 1 }
                tokens.append(SyntaxToken(kind: .string, range: NSRange(location: start, length: i - start)))
                continue
            }
            if c == 64 { // @media, @import
                let start = i
                i += 1
                while i < n && (isIdentPart(u[i]) || u[i] == 45) { i += 1 }
                tokens.append(SyntaxToken(kind: .keyword, range: NSRange(location: start, length: i - start)))
                continue
            }
            if c == 35 && insideBlock { // Hex color #fff
                let start = i
                i += 1
                while i < n && (isDigit(u[i]) || isHexAlpha(u[i])) { i += 1 }
                tokens.append(SyntaxToken(kind: .number, range: NSRange(location: start, length: i - start)))
                continue
            }
            if isDigit(c) && insideBlock {
                let start = i
                while i < n && (isDigit(u[i]) || u[i] == 46 || isAlphaASCII(u[i]) || u[i] == 37) { i += 1 }
                tokens.append(SyntaxToken(kind: .number, range: NSRange(location: start, length: i - start)))
                continue
            }
            if isIdentStart(c) || c == 46 || c == 35 || c == 45 {
                let start = i
                i += 1
                while i < n && (isIdentPart(u[i]) || u[i] == 45) { i += 1 }
                if insideBlock {
                    var look = i
                    while look < n && (u[look] == 32 || u[look] == 9) { look += 1 }
                    if look < n && u[look] == 58 {
                        tokens.append(SyntaxToken(kind: .property, range: NSRange(location: start, length: i - start)))
                    }
                } else {
                    tokens.append(SyntaxToken(kind: .tag, range: NSRange(location: start, length: i - start)))
                }
                continue
            }
            i += 1
        }
        return tokens
    }

    // MARK: - Markdown Tokenizer

    private static func tokenizeMarkdown(_ u: [UInt16]) -> [SyntaxToken] {
        var tokens: [SyntaxToken] = []
        let n = u.count
        var i = 0
        var lineStart = true

        while i < n {
            if lineStart && u[i] == 35 { // Heading # ...
                let start = i
                while i < n && u[i] != 10 { i += 1 }
                tokens.append(SyntaxToken(kind: .keyword, range: NSRange(location: start, length: i - start)))
                lineStart = false
                continue
            }
            if lineStart && u[i] == 62 { // Blockquote >
                let start = i
                while i < n && u[i] != 10 { i += 1 }
                tokens.append(SyntaxToken(kind: .comment, range: NSRange(location: start, length: i - start)))
                lineStart = false
                continue
            }
            if u[i] == 96 { // `inline code`
                let start = i
                i += 1
                while i < n && u[i] != 96 && u[i] != 10 { i += 1 }
                if i < n && u[i] == 96 { i += 1 }
                tokens.append(SyntaxToken(kind: .string, range: NSRange(location: start, length: i - start)))
                lineStart = false
                continue
            }
            if u[i] == 10 {
                lineStart = true
            } else if u[i] != 32 && u[i] != 9 {
                lineStart = false
            }
            i += 1
        }
        return tokens
    }

    // MARK: - Keyword Tables

    private static func keywordSet(for language: Language) -> Set<String> {
        switch language {
        case .swift:
            return ["actor", "as", "associatedtype", "async", "await", "break", "case", "catch", "class",
                    "continue", "default", "defer", "deinit", "do", "else", "enum", "extension", "fallthrough",
                    "false", "fileprivate", "for", "func", "guard", "if", "import", "in", "indirect", "init",
                    "inout", "internal", "is", "isolated", "let", "mutating", "nil", "nonisolated", "open",
                    "operator", "override", "private", "protocol", "public", "repeat", "rethrows", "return",
                    "self", "Self", "some", "static", "struct", "subscript", "super", "switch", "throw",
                    "throws", "true", "try", "typealias", "var", "weak", "where", "while", "any", "sending"]
        case .python:
            return ["False", "None", "True", "and", "as", "assert", "async", "await", "break", "class",
                    "continue", "def", "del", "elif", "else", "except", "finally", "for", "from", "global",
                    "if", "import", "in", "is", "lambda", "match", "case", "nonlocal", "not", "or", "pass",
                    "raise", "return", "try", "while", "with", "yield", "self"]
        case .javascript, .typescript:
            return ["abstract", "as", "async", "await", "break", "case", "catch", "class", "const", "continue",
                    "debugger", "declare", "default", "delete", "do", "else", "enum", "export", "extends",
                    "false", "finally", "for", "from", "function", "get", "if", "implements", "import", "in",
                    "instanceof", "interface", "keyof", "let", "module", "namespace", "new", "null", "of",
                    "private", "protected", "public", "readonly", "return", "set", "static", "super", "switch",
                    "this", "throw", "true", "try", "type", "typeof", "undefined", "var", "void", "while", "yield"]
        case .rust:
            return ["as", "async", "await", "break", "const", "continue", "crate", "dyn", "else", "enum",
                    "extern", "false", "fn", "for", "if", "impl", "in", "let", "loop", "match", "mod", "move",
                    "mut", "pub", "ref", "return", "self", "Self", "static", "struct", "super", "trait",
                    "true", "type", "unsafe", "use", "where", "while"]
        case .go:
            return ["break", "case", "chan", "const", "continue", "default", "defer", "else", "fallthrough",
                    "false", "for", "func", "go", "goto", "if", "import", "interface", "map", "nil", "package",
                    "range", "return", "select", "struct", "switch", "true", "type", "var"]
        case .c, .cpp:
            return ["alignas", "alignof", "auto", "bool", "break", "case", "catch", "char", "class", "const",
                    "constexpr", "continue", "default", "delete", "do", "double", "else", "enum", "explicit",
                    "extern", "false", "float", "for", "friend", "goto", "if", "inline", "int", "long",
                    "mutable", "namespace", "new", "noexcept", "nullptr", "NULL", "operator", "override",
                    "private", "protected", "public", "register", "return", "short", "signed", "sizeof",
                    "static", "struct", "switch", "template", "this", "throw", "true", "try", "typedef",
                    "typename", "union", "unsigned", "using", "virtual", "void", "volatile", "while"]
        case .java:
            return ["abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class",
                    "continue", "default", "do", "double", "else", "enum", "extends", "false", "final",
                    "finally", "float", "for", "if", "implements", "import", "instanceof", "int", "interface",
                    "long", "native", "new", "null", "package", "private", "protected", "public", "record",
                    "return", "sealed", "short", "static", "super", "switch", "synchronized", "this", "throw",
                    "throws", "transient", "true", "try", "var", "void", "volatile", "while"]
        case .kotlin:
            return ["abstract", "annotation", "as", "break", "by", "catch", "class", "companion", "const",
                    "constructor", "continue", "data", "do", "else", "enum", "false", "final", "finally",
                    "for", "fun", "if", "import", "in", "init", "inner", "interface", "internal", "is",
                    "lateinit", "null", "object", "open", "operator", "out", "override", "package", "private",
                    "protected", "public", "return", "sealed", "super", "suspend", "this", "throw", "true",
                    "try", "typealias", "val", "var", "vararg", "when", "where", "while"]
        case .dart:
            return ["abstract", "as", "assert", "async", "await", "base", "break", "case", "catch", "class",
                    "const", "continue", "default", "deferred", "do", "dynamic", "else", "enum", "export",
                    "extends", "extension", "external", "factory", "false", "final", "finally", "for", "get",
                    "if", "implements", "import", "in", "interface", "is", "late", "library", "mixin", "new",
                    "null", "on", "operator", "part", "required", "rethrow", "return", "sealed", "set", "show",
                    "static", "super", "switch", "sync", "this", "throw", "true", "try", "typedef", "var",
                    "void", "when", "while", "with", "yield"]
        case .sql:
            return ["ADD", "ALL", "ALTER", "AND", "AS", "ASC", "BETWEEN", "BY", "CASE", "CHECK", "COLUMN",
                    "COMMIT", "CONSTRAINT", "CREATE", "DEFAULT", "DELETE", "DESC", "DISTINCT", "DROP", "ELSE",
                    "END", "EXISTS", "FOREIGN", "FROM", "FULL", "GROUP", "HAVING", "IN", "INDEX", "INNER",
                    "INSERT", "INTO", "IS", "JOIN", "KEY", "LEFT", "LIKE", "LIMIT", "NOT", "NULL", "OFFSET",
                    "ON", "OR", "ORDER", "OUTER", "PRAGMA", "PRIMARY", "REFERENCES", "RIGHT", "ROLLBACK",
                    "SELECT", "SET", "TABLE", "THEN", "TRANSACTION", "UNION", "UNIQUE", "UPDATE", "VACUUM",
                    "VALUES", "VIEW", "WHEN", "WHERE"]
        case .bash:
            return ["case", "do", "done", "elif", "else", "esac", "export", "fi", "for", "function", "if",
                    "in", "local", "readonly", "return", "select", "then", "until", "while", "true", "false"]
        default:
            return ["if", "else", "for", "while", "return", "true", "false", "null", "nil", "func", "function", "class", "var", "let", "const"]
        }
    }

    // MARK: - Character Helpers & Color Parser

    @inline(__always) private static func isDigit(_ c: UInt16) -> Bool { c >= 48 && c <= 57 }
    @inline(__always) private static func isUpperASCII(_ c: UInt16) -> Bool { c >= 65 && c <= 90 }
    @inline(__always) private static func isLowerASCII(_ c: UInt16) -> Bool { c >= 97 && c <= 122 }
    @inline(__always) private static func isAlphaASCII(_ c: UInt16) -> Bool { isUpperASCII(c) || isLowerASCII(c) }
    @inline(__always) private static func isHexAlpha(_ c: UInt16) -> Bool { (c >= 65 && c <= 70) || (c >= 97 && c <= 102) }
    @inline(__always) private static func isIdentStart(_ c: UInt16) -> Bool { isAlphaASCII(c) || c == 95 }
    @inline(__always) private static func isIdentPart(_ c: UInt16) -> Bool { isAlphaASCII(c) || isDigit(c) || c == 95 }

    public static func nsColor(hex: String) -> NSColor? {
        var cleaned = hex.trimmingCharacters(in: .whitespacesAndNewlines)
        if cleaned.hasPrefix("#") { cleaned.removeFirst() }
        if cleaned.hasPrefix("0x") || cleaned.hasPrefix("0X") { cleaned.removeFirst(2) }

        var value: UInt64 = 0
        guard Scanner(string: cleaned).scanHexInt64(&value) else { return nil }

        switch cleaned.count {
        case 3:
            let r = CGFloat(((value >> 8) & 0xF) * 17) / 255.0
            let g = CGFloat(((value >> 4) & 0xF) * 17) / 255.0
            let b = CGFloat((value & 0xF) * 17) / 255.0
            return NSColor(srgbRed: r, green: g, blue: b, alpha: 1.0)
        case 6:
            let r = CGFloat((value >> 16) & 0xFF) / 255.0
            let g = CGFloat((value >> 8) & 0xFF) / 255.0
            let b = CGFloat(value & 0xFF) / 255.0
            return NSColor(srgbRed: r, green: g, blue: b, alpha: 1.0)
        case 8:
            // Support RRGGBBAA and AARRGGBB — default CSS #RRGGBBAA unless prefixed
            let r = CGFloat((value >> 24) & 0xFF) / 255.0
            let g = CGFloat((value >> 16) & 0xFF) / 255.0
            let b = CGFloat((value >> 8) & 0xFF) / 255.0
            let a = CGFloat(value & 0xFF) / 255.0
            return NSColor(srgbRed: r, green: g, blue: b, alpha: a)
        default:
            return nil
        }
    }
}
