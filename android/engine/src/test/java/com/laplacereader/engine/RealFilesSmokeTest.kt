package com.laplacereader.engine

import com.laplacereader.core.model.BookStyle
import com.laplacereader.core.model.ReadTheme
import com.laplacereader.engine.parser.EPUBParser
import com.laplacereader.engine.parser.TXTParser
import com.laplacereader.engine.render.ChapterDocumentBuilder
import com.laplacereader.engine.render.ParagraphKind
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Optional read-only smoke tests against local sample books provided via environment variables
 * (`LAPLACE_SAMPLE_TXT` and `LAPLACE_SAMPLE_EPUB`). Automatically skipped when unset.
 */
class RealFilesSmokeTest {

    @Test
    fun realTxtSmokeTest_whenConfigured() {
        val path = System.getenv("LAPLACE_SAMPLE_TXT") ?: return
        val file = File(path)
        if (!file.exists()) return

        val book = TXTParser.open(file)
        assertTrue(book.title.isNotBlank())
        assertTrue(book.chapters.isNotEmpty())
    }

    @Test
    fun realEpubSmokeTest_whenConfigured() {
        val path = System.getenv("LAPLACE_SAMPLE_EPUB") ?: return
        val file = File(path)
        if (!file.exists()) return

        val book = EPUBParser.open(file)
        assertTrue(book.chapters.isNotEmpty())
        val ch1 = book.chapters.first()
        val style = BookStyle(fontSize = 18.0, lineHeight = 1.75, indent = 2.0, useBookStyles = true)
        val rendered = ChapterDocumentBuilder.build(ch1, style, ReadTheme.paperLight)
        assertTrue(rendered.paragraphs.any { it.kind == ParagraphKind.BODY })
    }
}
