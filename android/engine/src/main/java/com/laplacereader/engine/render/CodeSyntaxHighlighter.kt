package com.laplacereader.engine.render

import com.laplacereader.core.model.CodeHighlightTheme
import java.util.Locale

// MARK: - Syntax Token & Palette Models

enum class SyntaxTokenKind(val rawValue: String) {
    PLAIN("plain"),
    KEYWORD("keyword"),
    STRING("string"),
    COMMENT("comment"),
    NUMBER("number"),
    TYPE("type"),
    FUNCTION("function"),
    PROPERTY("property"),
    PREPROCESSOR("preprocessor"),
    OPERATOR("operator"),
    PUNCTUATION("punctuation"),
    TAG("tag"),
    ATTRIBUTE("attribute")
}

/**
 * Theme-independent lexer token over UTF-16 indices `[start, end)`.
 */
data class RawSyntaxToken(
    val kind: SyntaxTokenKind,
    val start: Int,
    val end: Int
) {
    val length: Int get() = (end - start).coerceAtLeast(0)
    val range: IntRange get() = start until end
}

/**
 * Pure-Kotlin syntax highlighting token over UTF-16 code-unit range `[start, end)`.
 */
data class SyntaxToken(
    val start: Int,
    val end: Int,
    val colorHex: String,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val kind: SyntaxTokenKind = SyntaxTokenKind.PLAIN
) {
    val length: Int get() = (end - start).coerceAtLeast(0)
    val range: IntRange get() = start until end
}

/**
 * Curated code syntax highlighting palette (Light & Dark).
 */
data class CodeThemePalette(
    val id: String,
    val displayName: String,
    val isDark: Boolean,
    val backgroundColorHex: String,
    val borderColorHex: String,
    val textColorHex: String,
    val keywordColorHex: String,
    val stringColorHex: String,
    val commentColorHex: String,
    val numberColorHex: String,
    val typeColorHex: String,
    val functionColorHex: String,
    val operatorColorHex: String,
    val propertyColorHex: String = numberColorHex,
    val preprocessorColorHex: String = keywordColorHex,
    val tagColorHex: String = keywordColorHex,
    val attributeColorHex: String = numberColorHex
) {
    fun colorHex(kind: SyntaxTokenKind): String = when (kind) {
        SyntaxTokenKind.PLAIN, SyntaxTokenKind.PUNCTUATION -> textColorHex
        SyntaxTokenKind.KEYWORD -> keywordColorHex
        SyntaxTokenKind.STRING -> stringColorHex
        SyntaxTokenKind.COMMENT -> commentColorHex
        SyntaxTokenKind.NUMBER -> numberColorHex
        SyntaxTokenKind.TYPE -> typeColorHex
        SyntaxTokenKind.FUNCTION -> functionColorHex
        SyntaxTokenKind.PROPERTY -> propertyColorHex
        SyntaxTokenKind.PREPROCESSOR -> preprocessorColorHex
        SyntaxTokenKind.OPERATOR -> operatorColorHex
        SyntaxTokenKind.TAG -> tagColorHex
        SyntaxTokenKind.ATTRIBUTE -> attributeColorHex
    }
}

// MARK: - Pure-Kotlin Multi-Language Code Syntax Highlighter

/**
 * Pure-Kotlin lexer and syntax highlighter supporting 17+ programming/markup languages
 * and all 11 curated Light & Dark code themes (plus `AUTO` and Catppuccin presets).
 * Ported faithfully from macOS `CodeSyntaxHighlighter.swift`.
 */
object CodeSyntaxHighlighter {

    // MARK: - Curated Palettes

    val allPalettes: List<CodeThemePalette> = listOf(
        CodeThemePalette(
            id = "github-light",
            displayName = "GitHub 浅色",
            isDark = false,
            backgroundColorHex = "#F6F8FA",
            borderColorHex = "#D0D7DE",
            textColorHex = "#24292F",
            keywordColorHex = "#CF222E",
            stringColorHex = "#0A3069",
            commentColorHex = "#6E7781",
            numberColorHex = "#0550AE",
            typeColorHex = "#953800",
            functionColorHex = "#8250DF",
            operatorColorHex = "#CF222E",
            propertyColorHex = "#0550AE",
            preprocessorColorHex = "#CF222E",
            tagColorHex = "#116329",
            attributeColorHex = "#0550AE"
        ),
        CodeThemePalette(
            id = "github-dark",
            displayName = "GitHub 深色",
            isDark = true,
            backgroundColorHex = "#161B22",
            borderColorHex = "#30363D",
            textColorHex = "#E6EDF3",
            keywordColorHex = "#FF7B72",
            stringColorHex = "#A5D6FF",
            commentColorHex = "#8B949E",
            numberColorHex = "#79C0FF",
            typeColorHex = "#FFA657",
            functionColorHex = "#D2A8FF",
            operatorColorHex = "#FF7B72",
            propertyColorHex = "#79C0FF",
            preprocessorColorHex = "#FF7B72",
            tagColorHex = "#7EE787",
            attributeColorHex = "#79C0FF"
        ),
        CodeThemePalette(
            id = "xcode-light",
            displayName = "Xcode 浅色",
            isDark = false,
            backgroundColorHex = "#F5F5F7",
            borderColorHex = "#D2D2D7",
            textColorHex = "#1D1D1F",
            keywordColorHex = "#9B2393",
            stringColorHex = "#C41A16",
            commentColorHex = "#5D6C79",
            numberColorHex = "#1C00CF",
            typeColorHex = "#3900A0",
            functionColorHex = "#326D74",
            operatorColorHex = "#1D1D1F",
            propertyColorHex = "#326D74",
            preprocessorColorHex = "#643820",
            tagColorHex = "#9B2393",
            attributeColorHex = "#836C28"
        ),
        CodeThemePalette(
            id = "xcode-dark",
            displayName = "Xcode 深色",
            isDark = true,
            backgroundColorHex = "#1F1F24",
            borderColorHex = "#383842",
            textColorHex = "#FFFFFF",
            keywordColorHex = "#FC5FA3",
            stringColorHex = "#FC6A5D",
            commentColorHex = "#6C7986",
            numberColorHex = "#D0BF69",
            typeColorHex = "#5DD8FF",
            functionColorHex = "#67B7A4",
            operatorColorHex = "#FFFFFF",
            propertyColorHex = "#A167E6",
            preprocessorColorHex = "#FD8F3F",
            tagColorHex = "#FC5FA3",
            attributeColorHex = "#BF8555"
        ),
        CodeThemePalette(
            id = "one-light",
            displayName = "One 浅色",
            isDark = false,
            backgroundColorHex = "#FAFAFA",
            borderColorHex = "#E5E5E6",
            textColorHex = "#383A42",
            keywordColorHex = "#A626A4",
            stringColorHex = "#50A14F",
            commentColorHex = "#A0A1A7",
            numberColorHex = "#986801",
            typeColorHex = "#C18401",
            functionColorHex = "#4078F2",
            operatorColorHex = "#0184BC",
            propertyColorHex = "#E45649",
            preprocessorColorHex = "#A626A4",
            tagColorHex = "#E45649",
            attributeColorHex = "#986801"
        ),
        CodeThemePalette(
            id = "one-dark",
            displayName = "One 深色",
            isDark = true,
            backgroundColorHex = "#282C34",
            borderColorHex = "#3E4451",
            textColorHex = "#ABB2BF",
            keywordColorHex = "#C678DD",
            stringColorHex = "#98C379",
            commentColorHex = "#5C6370",
            numberColorHex = "#D19A66",
            typeColorHex = "#E5C07B",
            functionColorHex = "#61AFEF",
            operatorColorHex = "#56B6C2",
            propertyColorHex = "#E06C75",
            preprocessorColorHex = "#C678DD",
            tagColorHex = "#E06C75",
            attributeColorHex = "#D19A66"
        ),
        CodeThemePalette(
            id = "solarized-light",
            displayName = "Solarized 浅色",
            isDark = false,
            backgroundColorHex = "#FDF6E3",
            borderColorHex = "#EEE8D5",
            textColorHex = "#657B83",
            keywordColorHex = "#859900",
            stringColorHex = "#2AA198",
            commentColorHex = "#93A1A1",
            numberColorHex = "#D33682",
            typeColorHex = "#B58900",
            functionColorHex = "#268BD2",
            operatorColorHex = "#859900",
            propertyColorHex = "#268BD2",
            preprocessorColorHex = "#CB4B16",
            tagColorHex = "#268BD2",
            attributeColorHex = "#93A1A1"
        ),
        CodeThemePalette(
            id = "solarized-dark",
            displayName = "Solarized 深色",
            isDark = true,
            backgroundColorHex = "#002B36",
            borderColorHex = "#073642",
            textColorHex = "#839496",
            keywordColorHex = "#859900",
            stringColorHex = "#2AA198",
            commentColorHex = "#586E75",
            numberColorHex = "#D33682",
            typeColorHex = "#B58900",
            functionColorHex = "#268BD2",
            operatorColorHex = "#859900",
            propertyColorHex = "#268BD2",
            preprocessorColorHex = "#CB4B16",
            tagColorHex = "#268BD2",
            attributeColorHex = "#93A1A1"
        ),
        CodeThemePalette(
            id = "dracula",
            displayName = "Dracula",
            isDark = true,
            backgroundColorHex = "#282A36",
            borderColorHex = "#44475A",
            textColorHex = "#F8F8F2",
            keywordColorHex = "#FF79C6",
            stringColorHex = "#F1FA8C",
            commentColorHex = "#6272A4",
            numberColorHex = "#BD93F9",
            typeColorHex = "#8BE9FD",
            functionColorHex = "#50FA7B",
            operatorColorHex = "#FF79C6",
            propertyColorHex = "#8BE9FD",
            preprocessorColorHex = "#FF79C6",
            tagColorHex = "#FF79C6",
            attributeColorHex = "#50FA7B"
        ),
        CodeThemePalette(
            id = "nord",
            displayName = "Nord",
            isDark = true,
            backgroundColorHex = "#2E3440",
            borderColorHex = "#434C5E",
            textColorHex = "#D8DEE9",
            keywordColorHex = "#81A1C1",
            stringColorHex = "#A3BE8C",
            commentColorHex = "#616E88",
            numberColorHex = "#B48EAD",
            typeColorHex = "#8FBCBB",
            functionColorHex = "#88C0D0",
            operatorColorHex = "#81A1C1",
            propertyColorHex = "#88C0D0",
            preprocessorColorHex = "#5E81AC",
            tagColorHex = "#81A1C1",
            attributeColorHex = "#8FBCBB"
        ),
        CodeThemePalette(
            id = "monokai",
            displayName = "Monokai",
            isDark = true,
            backgroundColorHex = "#272822",
            borderColorHex = "#49483E",
            textColorHex = "#F8F8F2",
            keywordColorHex = "#F92672",
            stringColorHex = "#E6DB74",
            commentColorHex = "#75715E",
            numberColorHex = "#AE81FF",
            typeColorHex = "#66D9EF",
            functionColorHex = "#A6E22E",
            operatorColorHex = "#F92672",
            propertyColorHex = "#FD971F",
            preprocessorColorHex = "#F92672",
            tagColorHex = "#F92672",
            attributeColorHex = "#A6E22E"
        ),
        CodeThemePalette(
            id = "catppuccin-latte",
            displayName = "Catppuccin 浅色",
            isDark = false,
            backgroundColorHex = "#EFF1F5",
            borderColorHex = "#CCD0DA",
            textColorHex = "#4C4F69",
            keywordColorHex = "#8839EF",
            stringColorHex = "#40A02B",
            commentColorHex = "#9CA0B0",
            numberColorHex = "#FE640B",
            typeColorHex = "#DF8E1D",
            functionColorHex = "#1E66F5",
            operatorColorHex = "#04A5E5",
            propertyColorHex = "#179299",
            preprocessorColorHex = "#EA76CB",
            tagColorHex = "#1E66F5",
            attributeColorHex = "#DF8E1D"
        ),
        CodeThemePalette(
            id = "catppuccin-mocha",
            displayName = "Catppuccin 深色",
            isDark = true,
            backgroundColorHex = "#1E1E2E",
            borderColorHex = "#313244",
            textColorHex = "#CDD6F4",
            keywordColorHex = "#CBA6F7",
            stringColorHex = "#A6E3A1",
            commentColorHex = "#6C7086",
            numberColorHex = "#FAB387",
            typeColorHex = "#F9E2AF",
            functionColorHex = "#89B4FA",
            operatorColorHex = "#89DCEB",
            propertyColorHex = "#94E2D5",
            preprocessorColorHex = "#F5C2E7",
            tagColorHex = "#89B4FA",
            attributeColorHex = "#F9E2AF"
        )
    )

    private val paletteById: Map<String, CodeThemePalette> = allPalettes.associateBy { it.id }

    fun palette(theme: CodeHighlightTheme, isDarkTheme: Boolean = false): CodeThemePalette = when (theme) {
        CodeHighlightTheme.AUTO -> if (isDarkTheme) paletteById.getValue("github-dark") else paletteById.getValue("github-light")
        CodeHighlightTheme.GITHUB_LIGHT -> paletteById.getValue("github-light")
        CodeHighlightTheme.GITHUB_DARK -> paletteById.getValue("github-dark")
        CodeHighlightTheme.XCODE_LIGHT -> paletteById.getValue("xcode-light")
        CodeHighlightTheme.XCODE_DARK -> paletteById.getValue("xcode-dark")
        CodeHighlightTheme.ONE_LIGHT -> paletteById.getValue("one-light")
        CodeHighlightTheme.ONE_DARK -> paletteById.getValue("one-dark")
        CodeHighlightTheme.SOLARIZED_LIGHT -> paletteById.getValue("solarized-light")
        CodeHighlightTheme.SOLARIZED_DARK -> paletteById.getValue("solarized-dark")
        CodeHighlightTheme.DRACULA -> paletteById.getValue("dracula")
        CodeHighlightTheme.NORD -> paletteById.getValue("nord")
        CodeHighlightTheme.MONOKAI -> paletteById.getValue("monokai")
    }

    fun palette(named: String?, isDarkTheme: Boolean = false): CodeThemePalette {
        val normalized = (named ?: "").trim().lowercase(Locale.ROOT)
        if (normalized.isNotEmpty() && normalized != "auto" && normalized != "default") {
            val hyphenated = normalized
                .replace("light", "-light")
                .replace("dark", "-dark")
                .replace("--", "-")
                .trimStart('-')
            allPalettes.firstOrNull {
                it.id == normalized ||
                    it.id == hyphenated ||
                    it.displayName.lowercase(Locale.ROOT) == normalized
            }?.let { return it }
        }
        return if (isDarkTheme) paletteById.getValue("github-dark") else paletteById.getValue("github-light")
    }

    // MARK: - Language Normalization

    enum class Language {
        SWIFT, PYTHON, JAVASCRIPT, TYPESCRIPT, RUST, GO, C, CPP, JAVA, KOTLIN, DART,
        JSON, SQL, HTML, CSS, BASH, MARKDOWN, PLAIN;

        companion object {
            fun resolve(raw: String?): Language {
                val trimmed = raw?.trim()?.lowercase(Locale.ROOT)
                if (trimmed.isNullOrEmpty()) return PLAIN
                val cleaned = trimmed
                    .removePrefix("language-")
                    .removePrefix("lang-")
                    .substringBefore(' ')
                    .trim()
                return when (cleaned) {
                    "swift" -> SWIFT
                    "python", "py", "python3" -> PYTHON
                    "javascript", "js", "jsx", "mjs", "cjs" -> JAVASCRIPT
                    "typescript", "ts", "tsx" -> TYPESCRIPT
                    "rust", "rs" -> RUST
                    "go", "golang" -> GO
                    "c", "h" -> C
                    "cpp", "c++", "cc", "cxx", "hpp", "objc", "objective-c" -> CPP
                    "java" -> JAVA
                    "kotlin", "kt", "kts" -> KOTLIN
                    "dart", "flutter" -> DART
                    "json", "jsonc", "json5" -> JSON
                    "sql", "sqlite", "mysql", "postgresql", "postgres" -> SQL
                    "html", "htm", "xhtml", "xml", "svg" -> HTML
                    "css", "scss", "sass", "less" -> CSS
                    "bash", "sh", "zsh", "shell", "console", "terminal" -> BASH
                    "markdown", "md" -> MARKDOWN
                    else -> PLAIN
                }
            }
        }
    }

    // MARK: - Highlight Entry Points

    fun highlight(
        code: String,
        language: String?,
        theme: CodeHighlightTheme = CodeHighlightTheme.AUTO,
        isDarkTheme: Boolean = false
    ): List<SyntaxToken> {
        val resolvedPalette = palette(theme = theme, isDarkTheme = isDarkTheme)
        return highlight(code = code, language = language, palette = resolvedPalette)
    }

    fun highlight(
        code: String,
        language: String?,
        palette: CodeThemePalette
    ): List<SyntaxToken> {
        if (code.isEmpty()) return emptyList()
        val rawTokens = tokenize(code, language)
        val result = ArrayList<SyntaxToken>(rawTokens.size)
        for (token in rawTokens) {
            if (token.kind == SyntaxTokenKind.PLAIN) continue
            if (token.start < 0 || token.end > code.length || token.start >= token.end) continue
            result.add(
                SyntaxToken(
                    start = token.start,
                    end = token.end,
                    colorHex = palette.colorHex(token.kind),
                    isBold = token.kind == SyntaxTokenKind.KEYWORD,
                    isItalic = token.kind == SyntaxTokenKind.COMMENT,
                    kind = token.kind
                )
            )
        }
        return result
    }

    // MARK: - Native Scanner / Lexer

    fun tokenize(code: String, language: String?): List<RawSyntaxToken> {
        if (code.isEmpty()) return emptyList()
        return when (val lang = Language.resolve(language)) {
            Language.HTML -> tokenizeHTML(code)
            Language.MARKDOWN -> tokenizeMarkdown(code)
            Language.CSS -> tokenizeCSS(code)
            Language.JSON -> tokenizeJSON(code)
            else -> tokenizeGeneral(code, lang)
        }
    }

    // MARK: - General C-like / Python / SQL / Bash Tokenizer

    private fun tokenizeGeneral(code: String, language: Language): List<RawSyntaxToken> {
        val tokens = mutableListOf<RawSyntaxToken>()
        val n = code.length
        var i = 0

        val keywords = keywordSet(language)
        val isCaseInsensitiveKeywords = (language == Language.SQL)
        val supportsHashComment = (language == Language.PYTHON || language == Language.BASH)
        val supportsDashComment = (language == Language.SQL)
        val supportsSlashComment = (language != Language.PYTHON && language != Language.BASH && language != Language.SQL)
        val supportsBacktickString = (language == Language.JAVASCRIPT || language == Language.TYPESCRIPT || language == Language.GO || language == Language.BASH || language == Language.SWIFT)
        val supportsTripleQuote = (language == Language.PYTHON || language == Language.SWIFT || language == Language.KOTLIN || language == Language.DART)
        val supportsPreprocessor = (language == Language.C || language == Language.CPP || language == Language.SWIFT || language == Language.RUST)

        while (i < n) {
            val c = code[i]

            // Whitespace
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                i++
                continue
            }

            // Line comments: //
            if (supportsSlashComment && c == '/' && i + 1 < n && code[i + 1] == '/') {
                val start = i
                i += 2
                while (i < n && code[i] != '\n') i++
                tokens.add(RawSyntaxToken(SyntaxTokenKind.COMMENT, start, i))
                continue
            }

            // Block comments: /* ... */
            if ((supportsSlashComment || language == Language.SQL) && c == '/' && i + 1 < n && code[i + 1] == '*') {
                val start = i
                i += 2
                var depth = 1
                while (i < n && depth > 0) {
                    if ((language == Language.SWIFT || language == Language.KOTLIN) &&
                        code[i] == '/' && i + 1 < n && code[i + 1] == '*'
                    ) {
                        depth++
                        i += 2
                    } else if (code[i] == '*' && i + 1 < n && code[i + 1] == '/') {
                        depth--
                        i += 2
                    } else {
                        i++
                    }
                }
                tokens.add(RawSyntaxToken(SyntaxTokenKind.COMMENT, start, i))
                continue
            }

            // Hash comments: # ... (Python, Bash)
            if (supportsHashComment && c == '#') {
                val start = i
                i++
                while (i < n && code[i] != '\n') i++
                tokens.add(RawSyntaxToken(SyntaxTokenKind.COMMENT, start, i))
                continue
            }

            // SQL -- comments
            if (supportsDashComment && c == '-' && i + 1 < n && code[i + 1] == '-') {
                val start = i
                i += 2
                while (i < n && code[i] != '\n') i++
                tokens.add(RawSyntaxToken(SyntaxTokenKind.COMMENT, start, i))
                continue
            }

            // Preprocessor / attributes / annotations: #include, #if, @MainActor, #[derive]
            if ((supportsPreprocessor && c == '#') || c == '@') {
                val start = i
                i++
                if (c == '#' && i < n && code[i] == '[') { // Rust #[...]
                    var depth = 1
                    i++
                    while (i < n && depth > 0) {
                        if (code[i] == '[') depth++
                        else if (code[i] == ']') depth--
                        i++
                    }
                } else {
                    while (i < n && isIdentPart(code[i])) i++
                }
                if (i > start + 1) {
                    tokens.add(RawSyntaxToken(SyntaxTokenKind.PREPROCESSOR, start, i))
                }
                continue
            }

            // Triple-quoted strings """ ... """ or ''' ... '''
            if (supportsTripleQuote && (c == '"' || c == '\'') && i + 2 < n && code[i + 1] == c && code[i + 2] == c) {
                val quote = c
                val start = i
                i += 3
                while (i < n) {
                    if (code[i] == '\\' && i + 1 < n) {
                        i += 2
                        continue
                    }
                    if (code[i] == quote && i + 2 < n && code[i + 1] == quote && code[i + 2] == quote) {
                        i += 3
                        break
                    }
                    i++
                }
                tokens.add(RawSyntaxToken(SyntaxTokenKind.STRING, start, i))
                continue
            }

            // Single/double/backtick strings
            if (c == '"' || c == '\'' || (supportsBacktickString && c == '`')) {
                // In Rust, single quote before ident can be a lifetime ('a), not a char literal
                if (language == Language.RUST && c == '\'') {
                    if (i + 2 < n && code[i + 1] != '\\' && code[i + 2] != '\'') {
                        val start = i
                        i++
                        while (i < n && isIdentPart(code[i])) i++
                        tokens.add(RawSyntaxToken(SyntaxTokenKind.TYPE, start, i))
                        continue
                    }
                }
                val quote = c
                val start = i
                i++
                while (i < n) {
                    if (code[i] == '\\' && i + 1 < n) {
                        i += 2
                        continue
                    }
                    if (code[i] == quote) {
                        i++
                        break
                    }
                    if (quote != '`' && code[i] == '\n') {
                        break
                    }
                    i++
                }
                tokens.add(RawSyntaxToken(SyntaxTokenKind.STRING, start, i))
                continue
            }

            // Numbers (decimal, hex 0x, binary 0b, float, underscore separators)
            if (isDigit(c)) {
                val start = i
                i++
                while (i < n && (isDigit(code[i]) || isHexAlpha(code[i]) || code[i] == '.' || code[i] == '_' ||
                        code[i] == 'x' || code[i] == 'X' || code[i] == 'b' || code[i] == 'B')
                ) {
                    i++
                }
                tokens.add(RawSyntaxToken(SyntaxTokenKind.NUMBER, start, i))
                continue
            }

            // Identifiers, keywords, types, functions, properties
            if (isIdentStart(c)) {
                val start = i
                val precededByDot = (start > 0 && code[start - 1] == '.')
                i++
                while (i < n && isIdentPart(code[i])) i++

                val word = code.substring(start, i)
                val lookup = if (isCaseInsensitiveKeywords) word.uppercase(Locale.ROOT) else word

                // Peek ahead past horizontal whitespace for '('
                var look = i
                while (look < n && (code[look] == ' ' || code[look] == '\t')) look++
                val followedByParen = (look < n && code[look] == '(')

                val kind = when {
                    lookup in keywords -> SyntaxTokenKind.KEYWORD
                    followedByParen -> SyntaxTokenKind.FUNCTION
                    precededByDot -> SyntaxTokenKind.PROPERTY
                    isUpperASCII(code[start]) && word.length > 1 -> SyntaxTokenKind.TYPE
                    else -> SyntaxTokenKind.PLAIN
                }
                if (kind != SyntaxTokenKind.PLAIN) {
                    tokens.add(RawSyntaxToken(kind, start, i))
                }
                continue
            }

            // Bash $VAR variables
            if (language == Language.BASH && c == '$') {
                val start = i
                i++
                if (i < n && code[i] == '{') {
                    while (i < n && code[i] != '}') i++
                    if (i < n) i++
                } else {
                    while (i < n && isIdentPart(code[i])) i++
                }
                tokens.add(RawSyntaxToken(SyntaxTokenKind.PROPERTY, start, i))
                continue
            }

            // Symbolic operators (excluding '.' so member access detection remains exact)
            if (isOperatorChar(c)) {
                val start = i
                i++
                while (i < n && isOperatorChar(code[i])) {
                    // Stop before // or /* comment start or -- SQL comment
                    if (supportsSlashComment && code[i] == '/' && i + 1 < n && (code[i + 1] == '/' || code[i + 1] == '*')) break
                    if (supportsDashComment && code[i] == '-' && i + 1 < n && code[i + 1] == '-') break
                    i++
                }
                tokens.add(RawSyntaxToken(SyntaxTokenKind.OPERATOR, start, i))
                continue
            }

            i++
        }

        return tokens
    }

    // MARK: - JSON Tokenizer

    private fun tokenizeJSON(code: String): List<RawSyntaxToken> {
        val tokens = mutableListOf<RawSyntaxToken>()
        val n = code.length
        var i = 0
        while (i < n) {
            val c = code[i]
            if (c == '"') {
                val start = i
                i++
                while (i < n) {
                    if (code[i] == '\\' && i + 1 < n) {
                        i += 2
                        continue
                    }
                    if (code[i] == '"') {
                        i++
                        break
                    }
                    i++
                }
                var look = i
                while (look < n && (code[look] == ' ' || code[look] == '\t' || code[look] == '\n' || code[look] == '\r')) {
                    look++
                }
                val isKey = (look < n && code[look] == ':')
                tokens.add(RawSyntaxToken(if (isKey) SyntaxTokenKind.PROPERTY else SyntaxTokenKind.STRING, start, i))
                continue
            }
            if (isDigit(c) || (c == '-' && i + 1 < n && isDigit(code[i + 1]))) {
                val start = i
                i++
                while (i < n && (isDigit(code[i]) || code[i] == '.' || code[i] == 'e' || code[i] == 'E' || code[i] == '+' || code[i] == '-')) {
                    i++
                }
                tokens.add(RawSyntaxToken(SyntaxTokenKind.NUMBER, start, i))
                continue
            }
            if (isIdentStart(c)) {
                val start = i
                while (i < n && isIdentPart(code[i])) i++
                val word = code.substring(start, i)
                if (word == "true" || word == "false" || word == "null") {
                    tokens.add(RawSyntaxToken(SyntaxTokenKind.KEYWORD, start, i))
                }
                continue
            }
            i++
        }
        return tokens
    }

    // MARK: - HTML/XML Tokenizer

    private fun tokenizeHTML(code: String): List<RawSyntaxToken> {
        val tokens = mutableListOf<RawSyntaxToken>()
        val n = code.length
        var i = 0
        while (i < n) {
            if (code[i] == '<') {
                // Comment <!-- ... -->
                if (i + 3 < n && code[i + 1] == '!' && code[i + 2] == '-' && code[i + 3] == '-') {
                    val start = i
                    i += 4
                    while (i + 2 < n && !(code[i] == '-' && code[i + 1] == '-' && code[i + 2] == '>')) {
                        i++
                    }
                    i = minOf(n, i + 3)
                    tokens.add(RawSyntaxToken(SyntaxTokenKind.COMMENT, start, i))
                    continue
                }
                i++
                if (i < n && (code[i] == '/' || code[i] == '!' || code[i] == '?')) i++
                val tagStart = i
                while (i < n && (isIdentPart(code[i]) || code[i] == '-' || code[i] == ':')) i++
                if (i > tagStart) {
                    tokens.add(RawSyntaxToken(SyntaxTokenKind.TAG, tagStart, i))
                }
                // Attributes until '>'
                while (i < n && code[i] != '>') {
                    if (code[i] == '"' || code[i] == '\'') {
                        val q = code[i]
                        val sStart = i
                        i++
                        while (i < n && code[i] != q) i++
                        if (i < n) i++
                        tokens.add(RawSyntaxToken(SyntaxTokenKind.STRING, sStart, i))
                    } else if (isIdentStart(code[i])) {
                        val aStart = i
                        while (i < n && (isIdentPart(code[i]) || code[i] == '-' || code[i] == ':')) i++
                        tokens.add(RawSyntaxToken(SyntaxTokenKind.ATTRIBUTE, aStart, i))
                    } else {
                        i++
                    }
                }
                if (i < n) i++
            } else {
                i++
            }
        }
        return tokens
    }

    // MARK: - CSS Tokenizer

    private fun tokenizeCSS(code: String): List<RawSyntaxToken> {
        val tokens = mutableListOf<RawSyntaxToken>()
        val n = code.length
        var i = 0
        var insideBlock = false

        while (i < n) {
            val c = code[i]
            if (c == '/' && i + 1 < n && code[i + 1] == '*') {
                val start = i
                i += 2
                while (i + 1 < n && !(code[i] == '*' && code[i + 1] == '/')) i++
                i = minOf(n, i + 2)
                tokens.add(RawSyntaxToken(SyntaxTokenKind.COMMENT, start, i))
                continue
            }
            if (c == '{') {
                insideBlock = true
                i++
                continue
            }
            if (c == '}') {
                insideBlock = false
                i++
                continue
            }
            if (c == '"' || c == '\'') {
                val q = c
                val start = i
                i++
                while (i < n && code[i] != q) i++
                if (i < n) i++
                tokens.add(RawSyntaxToken(SyntaxTokenKind.STRING, start, i))
                continue
            }
            if (c == '@') {
                val start = i
                i++
                while (i < n && (isIdentPart(code[i]) || code[i] == '-')) i++
                tokens.add(RawSyntaxToken(SyntaxTokenKind.KEYWORD, start, i))
                continue
            }
            if (c == '#' && insideBlock) {
                val start = i
                i++
                while (i < n && (isDigit(code[i]) || isHexAlpha(code[i]))) i++
                tokens.add(RawSyntaxToken(SyntaxTokenKind.NUMBER, start, i))
                continue
            }
            if (isDigit(c) && insideBlock) {
                val start = i
                while (i < n && (isDigit(code[i]) || code[i] == '.' || isAlphaASCII(code[i]) || code[i] == '%')) i++
                tokens.add(RawSyntaxToken(SyntaxTokenKind.NUMBER, start, i))
                continue
            }
            if (isIdentStart(c) || c == '.' || c == '#' || c == '-') {
                val start = i
                i++
                while (i < n && (isIdentPart(code[i]) || code[i] == '-')) i++
                if (insideBlock) {
                    var look = i
                    while (look < n && (code[look] == ' ' || code[look] == '\t')) look++
                    if (look < n && code[look] == ':') {
                        tokens.add(RawSyntaxToken(SyntaxTokenKind.PROPERTY, start, i))
                    }
                } else {
                    tokens.add(RawSyntaxToken(SyntaxTokenKind.TAG, start, i))
                }
                continue
            }
            i++
        }
        return tokens
    }

    // MARK: - Markdown Tokenizer

    private fun tokenizeMarkdown(code: String): List<RawSyntaxToken> {
        val tokens = mutableListOf<RawSyntaxToken>()
        val n = code.length
        var i = 0
        var lineStart = true

        while (i < n) {
            if (lineStart && code[i] == '#') {
                val start = i
                while (i < n && code[i] != '\n') i++
                tokens.add(RawSyntaxToken(SyntaxTokenKind.KEYWORD, start, i))
                lineStart = false
                continue
            }
            if (lineStart && code[i] == '>') {
                val start = i
                while (i < n && code[i] != '\n') i++
                tokens.add(RawSyntaxToken(SyntaxTokenKind.COMMENT, start, i))
                lineStart = false
                continue
            }
            if (code[i] == '`') {
                val start = i
                i++
                while (i < n && code[i] != '`' && code[i] != '\n') i++
                if (i < n && code[i] == '`') i++
                tokens.add(RawSyntaxToken(SyntaxTokenKind.STRING, start, i))
                lineStart = false
                continue
            }
            if (code[i] == '\n') {
                lineStart = true
            } else if (code[i] != ' ' && code[i] != '\t') {
                lineStart = false
            }
            i++
        }
        return tokens
    }

    // MARK: - Keyword Tables

    private fun keywordSet(language: Language): Set<String> = when (language) {
        Language.SWIFT -> SWIFT_KEYWORDS
        Language.PYTHON -> PYTHON_KEYWORDS
        Language.JAVASCRIPT, Language.TYPESCRIPT -> JS_TS_KEYWORDS
        Language.RUST -> RUST_KEYWORDS
        Language.GO -> GO_KEYWORDS
        Language.C, Language.CPP -> C_CPP_KEYWORDS
        Language.JAVA -> JAVA_KEYWORDS
        Language.KOTLIN -> KOTLIN_KEYWORDS
        Language.DART -> DART_KEYWORDS
        Language.SQL -> SQL_KEYWORDS
        Language.BASH -> BASH_KEYWORDS
        else -> DEFAULT_KEYWORDS
    }

    private val SWIFT_KEYWORDS = setOf(
        "actor", "as", "associatedtype", "async", "await", "break", "case", "catch", "class",
        "continue", "default", "defer", "deinit", "do", "else", "enum", "extension", "fallthrough",
        "false", "fileprivate", "for", "func", "guard", "if", "import", "in", "indirect", "init",
        "inout", "internal", "is", "isolated", "let", "mutating", "nil", "nonisolated", "open",
        "operator", "override", "private", "protocol", "public", "repeat", "rethrows", "return",
        "self", "Self", "some", "static", "struct", "subscript", "super", "switch", "throw",
        "throws", "true", "try", "typealias", "var", "weak", "where", "while", "any", "sending"
    )

    private val PYTHON_KEYWORDS = setOf(
        "False", "None", "True", "and", "as", "assert", "async", "await", "break", "class",
        "continue", "def", "del", "elif", "else", "except", "finally", "for", "from", "global",
        "if", "import", "in", "is", "lambda", "match", "case", "nonlocal", "not", "or", "pass",
        "raise", "return", "try", "while", "with", "yield", "self"
    )

    private val JS_TS_KEYWORDS = setOf(
        "abstract", "as", "async", "await", "break", "case", "catch", "class", "const", "continue",
        "debugger", "declare", "default", "delete", "do", "else", "enum", "export", "extends",
        "false", "finally", "for", "from", "function", "get", "if", "implements", "import", "in",
        "instanceof", "interface", "keyof", "let", "module", "namespace", "new", "null", "of",
        "private", "protected", "public", "readonly", "return", "set", "static", "super", "switch",
        "this", "throw", "true", "try", "type", "typeof", "undefined", "var", "void", "while", "yield"
    )

    private val RUST_KEYWORDS = setOf(
        "as", "async", "await", "break", "const", "continue", "crate", "dyn", "else", "enum",
        "extern", "false", "fn", "for", "if", "impl", "in", "let", "loop", "match", "mod", "move",
        "mut", "pub", "ref", "return", "self", "Self", "static", "struct", "super", "trait",
        "true", "type", "unsafe", "use", "where", "while"
    )

    private val GO_KEYWORDS = setOf(
        "break", "case", "chan", "const", "continue", "default", "defer", "else", "fallthrough",
        "false", "for", "func", "go", "goto", "if", "import", "interface", "map", "nil", "package",
        "range", "return", "select", "struct", "switch", "true", "type", "var"
    )

    private val C_CPP_KEYWORDS = setOf(
        "alignas", "alignof", "auto", "bool", "break", "case", "catch", "char", "class", "const",
        "constexpr", "continue", "default", "delete", "do", "double", "else", "enum", "explicit",
        "extern", "false", "float", "for", "friend", "goto", "if", "inline", "int", "long",
        "mutable", "namespace", "new", "noexcept", "nullptr", "NULL", "operator", "override",
        "private", "protected", "public", "register", "return", "short", "signed", "sizeof",
        "static", "struct", "switch", "template", "this", "throw", "true", "try", "typedef",
        "typename", "union", "unsigned", "using", "virtual", "void", "volatile", "while"
    )

    private val JAVA_KEYWORDS = setOf(
        "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class",
        "continue", "default", "do", "double", "else", "enum", "extends", "false", "final",
        "finally", "float", "for", "if", "implements", "import", "instanceof", "int", "interface",
        "long", "native", "new", "null", "package", "private", "protected", "public", "record",
        "return", "sealed", "short", "static", "super", "switch", "synchronized", "this", "throw",
        "throws", "transient", "true", "try", "var", "void", "volatile", "while"
    )

    private val KOTLIN_KEYWORDS = setOf(
        "abstract", "annotation", "as", "break", "by", "catch", "class", "companion", "const",
        "constructor", "continue", "data", "do", "else", "enum", "false", "final", "finally",
        "for", "fun", "if", "import", "in", "init", "inner", "interface", "internal", "is",
        "lateinit", "null", "object", "open", "operator", "out", "override", "package", "private",
        "protected", "public", "return", "sealed", "super", "suspend", "this", "throw", "true",
        "try", "typealias", "val", "var", "vararg", "when", "where", "while"
    )

    private val DART_KEYWORDS = setOf(
        "abstract", "as", "assert", "async", "await", "base", "break", "case", "catch", "class",
        "const", "continue", "default", "deferred", "do", "dynamic", "else", "enum", "export",
        "extends", "extension", "external", "factory", "false", "final", "finally", "for", "get",
        "if", "implements", "import", "in", "interface", "is", "late", "library", "mixin", "new",
        "null", "on", "operator", "part", "required", "rethrow", "return", "sealed", "set", "show",
        "static", "super", "switch", "sync", "this", "throw", "true", "try", "typedef", "var",
        "void", "when", "while", "with", "yield"
    )

    private val SQL_KEYWORDS = setOf(
        "ADD", "ALL", "ALTER", "AND", "AS", "ASC", "BETWEEN", "BY", "CASE", "CHECK", "COLUMN",
        "COMMIT", "CONSTRAINT", "CREATE", "DEFAULT", "DELETE", "DESC", "DISTINCT", "DROP", "ELSE",
        "END", "EXISTS", "FOREIGN", "FROM", "FULL", "GROUP", "HAVING", "IN", "INDEX", "INNER",
        "INSERT", "INTO", "IS", "JOIN", "KEY", "LEFT", "LIKE", "LIMIT", "NOT", "NULL", "OFFSET",
        "ON", "OR", "ORDER", "OUTER", "PRAGMA", "PRIMARY", "REFERENCES", "RIGHT", "ROLLBACK",
        "SELECT", "SET", "TABLE", "THEN", "TRANSACTION", "UNION", "UNIQUE", "UPDATE", "VACUUM",
        "VALUES", "VIEW", "WHEN", "WHERE"
    )

    private val BASH_KEYWORDS = setOf(
        "case", "do", "done", "elif", "else", "esac", "export", "fi", "for", "function", "if",
        "in", "local", "readonly", "return", "select", "then", "until", "while", "true", "false"
    )

    private val DEFAULT_KEYWORDS = setOf(
        "if", "else", "for", "while", "return", "true", "false", "null", "nil",
        "func", "function", "class", "var", "let", "const"
    )

    // MARK: - Character Helpers & Pure-Kotlin Color Parsing

    private fun isDigit(c: Char): Boolean = c in '0'..'9'
    private fun isUpperASCII(c: Char): Boolean = c in 'A'..'Z'
    private fun isLowerASCII(c: Char): Boolean = c in 'a'..'z'
    private fun isAlphaASCII(c: Char): Boolean = isUpperASCII(c) || isLowerASCII(c)
    private fun isHexAlpha(c: Char): Boolean = c in 'A'..'F' || c in 'a'..'f'
    private fun isIdentStart(c: Char): Boolean = isAlphaASCII(c) || c == '_'
    private fun isIdentPart(c: Char): Boolean = isAlphaASCII(c) || isDigit(c) || c == '_'
    private fun isOperatorChar(c: Char): Boolean =
        c == '+' || c == '-' || c == '*' || c == '/' || c == '%' ||
            c == '=' || c == '!' || c == '<' || c == '>' ||
            c == '&' || c == '|' || c == '^' || c == '~' || c == '?'

    /**
     * Pure-Kotlin hex color parser supporting `#RGB`, `#RRGGBB`, and CSS `#RRGGBBAA`
     * (plus optional `0x` prefix). Returns packed 32-bit Android ARGB (`0xAARRGGBB`) or `null`.
     */
    fun parseColorArgb(hex: String): Int? {
        var cleaned = hex.trim()
        if (cleaned.startsWith("#")) cleaned = cleaned.substring(1)
        if (cleaned.startsWith("0x", ignoreCase = true)) cleaned = cleaned.substring(2)
        if (cleaned.isEmpty()) return null
        val value = cleaned.toLongOrNull(16) ?: return null
        return when (cleaned.length) {
            3 -> {
                val r = (((value shr 8) and 0xF) * 17).toInt()
                val g = (((value shr 4) and 0xF) * 17).toInt()
                val b = ((value and 0xF) * 17).toInt()
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            6 -> {
                val rgb = (value and 0xFFFFFFL).toInt()
                (0xFF shl 24) or rgb
            }
            8 -> {
                // CSS #RRGGBBAA -> ARGB
                val r = ((value shr 24) and 0xFF).toInt()
                val g = ((value shr 16) and 0xFF).toInt()
                val b = ((value shr 8) and 0xFF).toInt()
                val a = (value and 0xFF).toInt()
                (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            else -> null
        }
    }

    /** Format a packed ARGB int as `#RRGGBB` (or `#RRGGBBAA` when alpha < 254). */
    fun formatColorHex(argb: Int): String {
        val a = (argb ushr 24) and 0xFF
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return if (a < 254) {
            String.format(Locale.ROOT, "#%02X%02X%02X%02X", r, g, b, a)
        } else {
            String.format(Locale.ROOT, "#%02X%02X%02X", r, g, b)
        }
    }
}
