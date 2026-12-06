package com.laplacereader.engine

import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.BookStyle
import com.laplacereader.core.model.ChineseConversionMode
import com.laplacereader.core.model.CodeHighlightTheme
import com.laplacereader.core.model.ColumnMode
import com.laplacereader.core.model.NoteType
import com.laplacereader.core.model.ReadTheme
import com.laplacereader.core.model.TextAlignmentOption
import com.laplacereader.core.model.TranslationDisplayMode
import com.laplacereader.engine.model.BlockTextAlignment
import com.laplacereader.engine.model.BlockVisualStyle
import com.laplacereader.engine.model.BookChapter
import com.laplacereader.engine.model.ContentBlock
import com.laplacereader.engine.model.TextRun
import com.laplacereader.engine.render.BookPaginationEngine
import com.laplacereader.engine.render.ChapterDocumentBuilder
import com.laplacereader.engine.render.ChineseTextConverter
import com.laplacereader.engine.render.CodeSyntaxHighlighter
import com.laplacereader.engine.render.ParagraphKind
import com.laplacereader.engine.render.SyntaxTokenKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderAndPaginationTest {

    // MARK: - ChineseTextConverter

    @Test
    fun chineseTextConverter_s2tAndT2sPhrasesAndCharacters() {
        assertEquals("閱讀軟件", ChineseTextConverter.convert("阅读软件", ChineseConversionMode.S2T))
        assertEquals("頭髮與皇后", ChineseTextConverter.convert("头发与皇后", ChineseConversionMode.S2T))
        assertEquals("阅读软件", ChineseTextConverter.convert("閱讀軟件", ChineseConversionMode.T2S))
        assertEquals("复杂关系以后发现", ChineseTextConverter.convert("複雜關係以後發現", ChineseConversionMode.T2S))
        assertEquals("原文不变", ChineseTextConverter.convert("原文不变", ChineseConversionMode.NONE))
    }

    // MARK: - CodeSyntaxHighlighter

    @Test
    fun codeSyntaxHighlighter_supportsAll11ThemesAndMultiLanguageTokens() {
        for (theme in CodeHighlightTheme.entries) {
            val lightPal = CodeSyntaxHighlighter.palette(theme, isDarkTheme = false)
            val darkPal = CodeSyntaxHighlighter.palette(theme, isDarkTheme = true)
            assertTrue(lightPal.backgroundColorHex.startsWith("#"))
            assertTrue(darkPal.textColorHex.startsWith("#"))
        }

        val kotlinCode = """
            // Greeting helper
            fun greet(name: String): Int {
                val msg = "Hello, ${'$'}name"
                return 42
            }
        """.trimIndent()

        val tokens = CodeSyntaxHighlighter.highlight(kotlinCode, "kotlin", CodeHighlightTheme.DRACULA, isDarkTheme = true)
        assertTrue(tokens.any { it.kind == SyntaxTokenKind.COMMENT })
        assertTrue(tokens.any { it.kind == SyntaxTokenKind.KEYWORD })
        assertTrue(tokens.any { it.kind == SyntaxTokenKind.STRING })
        assertTrue(tokens.any { it.kind == SyntaxTokenKind.NUMBER })
    }

    // MARK: - ChapterDocumentBuilder Typography Priority & WCAG Contrast

    @Test
    fun chapterDocumentBuilder_userTypographyOverridesEasyPubCssAndPreservesDoubleBorder() {
        val chapter = BookChapter.create(
            index = 0,
            title = "第一章",
            href = "ch1.xhtml",
            blocks = listOf(
                ContentBlock.Heading(level = 2, text = "第一章 起点"),
                ContentBlock.Paragraph(runs = listOf(TextRun(text = "正文第一段，测试 EasyPub 压扁行高与首行缩进优先级。"))),
                ContentBlock.Paragraph(runs = listOf(TextRun(text = "真正无缩进段落。"))),
                ContentBlock.CodeBlock(language = "kotlin", code = "val x = 10")
            ),
            blockStyles = mapOf(
                0 to BlockVisualStyle(
                    textAlign = BlockTextAlignment.RIGHT,
                    colorHex = "#111111",
                    backgroundColorHex = "#F5F5DC",
                    borderRightColorHex = "#332211",
                    borderRightWidth = 5.0,
                    borderRightStyle = "double",
                    paddingTop = 2.0,
                    paddingBottom = 2.0
                ),
                1 to BlockVisualStyle(
                    lineHeight = 1.0, // EasyPub `p { line-height: 100%; }` MUST NOT crush user style.lineHeight!
                    textIndentEm = null, // Cleared by HTMLContentParser EasyPub fix
                    colorHex = "#000000"
                ),
                2 to BlockVisualStyle(
                    textIndentEm = 0.0 // Genuine unindented CSS stays 0 when useBookStyles=true
                )
            )
        )

        val userStyle = BookStyle(
            fontSize = 18.0,
            lineHeight = 1.85,
            paragraphSpacing = 12.0,
            indent = 2.0,
            textAlignment = TextAlignmentOption.AUTO,
            useBookStyles = true
        )

        // Test in dark OLED mode to verify WCAG contrast adaptation too
        val model = ChapterDocumentBuilder.build(
            chapter = chapter,
            style = userStyle,
            theme = ReadTheme.oledBlack,
            notes = listOf(
                BookNote(
                    id = 10L,
                    bookId = 1L,
                    content = "测试",
                    location = "0:8-10",
                    type = NoteType.HIGHLIGHT,
                    colorHex = "FFD54F"
                )
            ),
            bilingualTranslations = mapOf(1 to "First paragraph translation."),
            translationMode = TranslationDisplayMode.BILINGUAL
        )

        val headingPara = model.paragraphs.first { it.kind == ParagraphKind.HEADING }
        assertNotNull(headingPara.boxDecoration)
        assertEquals("double", headingPara.boxDecoration!!.borderRightStyle)

        // Body paragraph 1: user lineHeight=1.85 ALWAYS governs body prose (not crushed to 1.0!)
        val bodyPara1 = model.paragraphs.first { it.blockIndex == 1 && !it.isTranslation }
        assertEquals(1.85, bodyPara1.lineHeightMultiple, 0.01)
        assertTrue(bodyPara1.firstLineIndentPx > 0.0)
        assertEquals(BlockTextAlignment.JUSTIFY, bodyPara1.alignment)

        // Dark OLED WCAG check: pure #000000 text on #000000 background must be adapted to readable light color!
        val runColor = bodyPara1.runs.first().colorHex
        assertNotEquals("#000000", runColor)
        val fgArgb = CodeSyntaxHighlighter.parseColorArgb(runColor)!!
        val bgArgb = CodeSyntaxHighlighter.parseColorArgb("#000000")!!
        val contrast = ChapterDocumentBuilder.contrastRatio(fgArgb, bgArgb)
        assertTrue("Expected contrast >= 4.0 on OLED black, got $contrast (color=$runColor)", contrast >= 4.0)

        // Bilingual translation paragraph emitted right after original
        assertTrue(model.paragraphs.any { it.blockIndex == 1 && it.isTranslation && it.text.contains("First paragraph translation") })

        // Genuine zero-indent paragraph stays unindented
        val bodyPara2 = model.paragraphs.first { it.blockIndex == 2 && !it.isTranslation }
        assertEquals(0.0, bodyPara2.firstLineIndentPx, 0.01)

        // Code block highlighted
        val codePara = model.paragraphs.first { it.kind == ParagraphKind.CODE_BLOCK }
        assertTrue(codePara.isMonospace)
        assertTrue(codePara.runs.isNotEmpty())
    }

    // MARK: - BookPaginationEngine Contiguous Coverage & Progress Round-Trip

    @Test
    fun bookPaginationEngine_contiguous100PercentCoverageAndProgressRoundTrip() {
        val longBlocks = (0 until 30).map { idx ->
            ContentBlock.Paragraph(
                runs = listOf(
                    TextRun(text = "第 ${idx + 1} 段：这是一段用于测试纯原生分页引擎的中文正文内容，确保每一页无缝衔接且百分之百覆盖整章文本不遗漏任何一个字符。")
                )
            )
        }
        val chapter = BookChapter.create(
            index = 0,
            title = "分页测试章",
            href = "page-test.xhtml",
            blocks = longBlocks
        )
        val style = BookStyle(fontSize = 18.0, lineHeight = 1.68, columnMode = ColumnMode.AUTO, columnThreshold = 720.0)
        val model = ChapterDocumentBuilder.build(chapter, style, ReadTheme.paperLight)

        assertEquals(1, BookPaginationEngine.effectiveColumnCount(390.0, style))
        assertEquals(2, BookPaginationEngine.effectiveColumnCount(840.0, style))
        assertEquals(1, BookPaginationEngine.effectiveColumnCount(840.0, style.copy(columnMode = ColumnMode.SINGLE)))
        assertEquals(1, BookPaginationEngine.effectiveColumnCount(390.0, style.copy(columnMode = ColumnMode.DOUBLE)))
        assertEquals(2, BookPaginationEngine.effectiveColumnCount(480.0, style.copy(columnMode = ColumnMode.DOUBLE)))

        val result = BookPaginationEngine.paginate(
            model = model,
            chapterIndex = 0,
            viewportWidthPx = 400f,
            viewportHeightPx = 680f,
            density = 1f,
            style = style
        )
        assertTrue("Expected multiple pages, got ${result.pages.size}", result.pages.size >= 2)
        assertEquals(0, result.pages.first().startOffsetInChapter)
        assertEquals(model.plainText.length, result.pages.last().endOffsetInChapter)

        // Contiguous coverage check: no gaps, no overlaps
        for (i in 0 until result.pages.lastIndex) {
            val cur = result.pages[i]
            val next = result.pages[i + 1]
            assertTrue("Page $i must be non-empty", cur.endOffsetInChapter > cur.startOffsetInChapter)
            assertEquals("Pages $i and ${i + 1} must be contiguous", cur.endOffsetInChapter, next.startOffsetInChapter)
        }

        // pageIndex lookup
        val midOffset = model.plainText.length / 2
        val midPage = BookPaginationEngine.pageIndex(midOffset, result.pages)
        val slice = result.pages[midPage]
        assertTrue(midOffset in slice.startOffsetInChapter until slice.endOffsetInChapter)

        // Book progress round-trip across multiple chapters
        val lengths = listOf(1000, 2500, 1500)
        val progress = BookPaginationEngine.bookProgress(chapterIndex = 1, characterOffset = 1250, chapterLengths = lengths)
        assertEquals(2250.0 / 5000.0, progress, 0.0001)
        val loc = BookPaginationEngine.locationForBookProgress(progress, lengths)
        assertEquals(1, loc.chapterIndex)
        assertEquals(1250, loc.characterOffset)
    }
}
