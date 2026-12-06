package com.laplacereader.engine

import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import com.laplacereader.core.model.BookStyle
import com.laplacereader.core.model.ReadTheme
import com.laplacereader.engine.model.BookChapter
import com.laplacereader.engine.model.ContentBlock
import com.laplacereader.engine.model.TextRun
import com.laplacereader.engine.render.BookPaginationEngine
import com.laplacereader.engine.render.ChapterDocumentBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EngineRobolectricTest {

    @Test
    fun chapterDocumentBuilder_buildSpannableAndStaticLayoutPagination() {
        val chapter = BookChapter.create(
            index = 0,
            title = "Robolectric Chapter",
            href = "robo.xhtml",
            blocks = listOf(
                ContentBlock.Heading(level = 1, text = "第一章 原生排版测试"),
                ContentBlock.Paragraph(
                    runs = listOf(
                        TextRun(text = "普通文本与"),
                        TextRun(text = "加粗强调", isBold = true, colorHex = "#C0392B"),
                        TextRun(text = "，以及足够长的后续正文段落用于验证 Android StaticLayout 原生分页切片。".repeat(8))
                    )
                ),
                ContentBlock.Paragraph(
                    runs = listOf(
                        TextRun(text = "第二段正文内容，继续验证多段落之间的无缝衔接与零字符丢失。".repeat(8))
                    )
                )
            )
        )

        val style = BookStyle(fontSize = 18.0, lineHeight = 1.68, indent = 2.0)
        val model = ChapterDocumentBuilder.build(chapter, style, ReadTheme.paperLight, density = 2f)

        val fullSpannable = ChapterDocumentBuilder.buildFullSpannable(model, density = 2f)
        assertTrue(fullSpannable.isNotEmpty())
        val styleSpans = fullSpannable.getSpans(0, fullSpannable.length, StyleSpan::class.java)
        val colorSpans = fullSpannable.getSpans(0, fullSpannable.length, ForegroundColorSpan::class.java)
        assertTrue("Expected StyleSpans on Android SpannableStringBuilder", styleSpans.isNotEmpty())
        assertTrue("Expected ForegroundColorSpans on Android SpannableStringBuilder", colorSpans.isNotEmpty())

        val layoutResult = BookPaginationEngine.paginateWithLayout(
            model = model,
            chapterIndex = 0,
            viewportWidthPx = 720f,
            viewportHeightPx = 1000f,
            density = 2f,
            style = style
        )
        assertTrue(layoutResult.pages.isNotEmpty())
        assertEquals(0, layoutResult.pages.first().startOffsetInChapter)
        assertEquals(model.plainText.length, layoutResult.pages.last().endOffsetInChapter)
        for (i in 0 until layoutResult.pages.lastIndex) {
            assertEquals(layoutResult.pages[i].endOffsetInChapter, layoutResult.pages[i + 1].startOffsetInChapter)
        }
    }
}
