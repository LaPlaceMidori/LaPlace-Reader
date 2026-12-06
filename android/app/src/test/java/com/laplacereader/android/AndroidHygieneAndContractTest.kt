package com.laplacereader.android

import android.app.Application
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import com.laplacereader.android.app.AppContainer
import com.laplacereader.android.app.AppTab
import com.laplacereader.android.app.ReaderDelegateFactory
import com.laplacereader.android.designsystem.LaPlacePalettes
import com.laplacereader.android.designsystem.buildLaPlaceColorScheme
import com.laplacereader.android.designsystem.buildLaPlaceTokens
import com.laplacereader.android.ui.reader.ReaderProgressScrubberHelper
import com.laplacereader.android.ui.settings.SettingsPane
import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookStyle
import com.laplacereader.core.model.ColumnMode
import com.laplacereader.core.model.ReadTheme
import com.laplacereader.engine.parser.BookEngineRouter
import com.laplacereader.engine.render.BookPaginationEngine
import com.laplacereader.engine.render.ChapterDocumentBuilder
import com.laplacereader.engine.render.CodeSyntaxHighlighter
import com.laplacereader.engine.render.ParagraphKind
import com.laplacereader.services.ai.tools.AIToolRegistry
import com.laplacereader.services.importexport.BookImportService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Stage 3 final verification contract tests for `:app`:
 * - [ReaderProgressScrubberHelper.visibleTickFractions] sparse tick & barcode-prevention rules
 * - [LaPlaceApplication] / [AppContainer] / [MainActivity] / [ReaderDelegateFactory] DI & shell contract
 * - End-to-end real-file & synthetic smoke pipelines across `:services` + `:engine` + `:core` + `:app`
 */
class AndroidHygieneAndContractTest {

    // =========================================================================
    // 1. ReaderProgressScrubberHelper Tick Filtering Contracts
    // =========================================================================

    @Test
    fun scrubberHelper_hidesAllTicksWhenChapterCountExceeds36() {
        assertEquals(36, ReaderProgressScrubberHelper.MAX_DISPLAYED_TICKS)
        assertEquals(12f, ReaderProgressScrubberHelper.MIN_TICK_SPACING_DP, 0.001f)

        val ticks37 = (1..37).map { it / 38.0 }
        assertTrue(
            "Expected 0 ticks when chapter count is 37 (> 36)",
            ReaderProgressScrubberHelper.visibleTickFractions(ticks37, trackWidthPx = 1000f, density = 2f).isEmpty()
        )

        val ticks176 = (1..176).map { it / 177.0 }
        assertTrue(
            "Expected 0 ticks for 176-chapter novel",
            ReaderProgressScrubberHelper.visibleTickFractions(ticks176, trackWidthPx = 1200f, density = 3f).isEmpty()
        )
    }

    @Test
    fun scrubberHelper_enforcesMinimum12DpSpacingAndExcludesBoundaryTicks() {
        val densities = listOf(1f, 2f, 2.75f, 3f)
        val widths = listOf(160f, 360f, 720f, 1080f)

        // Test 12, 24, and exactly 36 ticks (including boundary & unsorted values)
        val tickSets = listOf(
            listOf(0.0, 0.01, 0.05, 0.12, 0.25, 0.50, 0.75, 0.90, 0.99, 1.0).reversed(),
            (1..24).map { it / 25.0 },
            (1..36).map { it / 37.0 }
        )

        for (density in densities) {
            val minSpacingPx = ReaderProgressScrubberHelper.MIN_TICK_SPACING_DP * density
            for (widthPx in widths) {
                for (ticks in tickSets) {
                    val visible = ReaderProgressScrubberHelper.visibleTickFractions(
                        ticks = ticks,
                        trackWidthPx = widthPx,
                        density = density
                    )
                    // All returned ticks must be strictly sorted and away from track edges
                    for (t in visible) {
                        assertTrue("Boundary tick leaked: $t", t > 0.015 && t < 0.985)
                    }
                    for (i in 0 until visible.lastIndex) {
                        val deltaPx = (visible[i + 1] - visible[i]).toFloat() * widthPx
                        assertTrue(
                            "Adjacent ticks closer than 12dp: deltaPx=$deltaPx < minSpacingPx=$minSpacingPx " +
                                "(width=$widthPx, density=$density)",
                            deltaPx >= minSpacingPx - 1e-3f
                        )
                    }
                }
            }
        }

        // Wide track with 10 well-spaced chapters should retain all interior ticks
        val sparse = (1..10).map { it / 11.0 }
        val retained = ReaderProgressScrubberHelper.visibleTickFractions(sparse, trackWidthPx = 900f, density = 2f)
        assertEquals(10, retained.size)

        // Edge cases: empty list & non-positive width
        assertTrue(ReaderProgressScrubberHelper.visibleTickFractions(emptyList(), 500f, 2f).isEmpty())
        assertTrue(ReaderProgressScrubberHelper.visibleTickFractions(sparse, 0f, 2f).isEmpty())
        assertTrue(ReaderProgressScrubberHelper.visibleTickFractions(sparse, -100f, 2f).isEmpty())
    }

    // =========================================================================
    // 2. LaPlaceApplication, AppContainer & Shell Wiring Contract Smoke Tests
    // =========================================================================

    @Test
    fun applicationAndContainer_exposeCompleteManualDiGraphContract() {
        // LaPlaceApplication extends android.app.Application and exposes `container: AppContainer`
        assertTrue(Application::class.java.isAssignableFrom(LaPlaceApplication::class.java))
        val containerGetter = LaPlaceApplication::class.java.getMethod("getContainer")
        assertEquals(AppContainer::class.java, containerGetter.returnType)

        // AppContainer takes android.content.Context
        val ctor = AppContainer::class.java.getConstructor(Context::class.java)
        assertNotNull(ctor)

        // Verify every required core, repository, and service property is exposed on AppContainer
        val requiredGetters = listOf(
            "getAppContext",
            "getStorage",
            "getLogger",
            "getPreferences",
            "getSecretStore",
            "getDatabaseHelper",
            "getBookRepository",
            "getBookGroupRepository",
            "getBookNoteRepository",
            "getReadingTimeRepository",
            "getBookTagRepository",
            "getReadThemeRepository",
            "getAiConversationRepository",
            "getSyncStateRepository",
            "getNetworkClientFactory",
            "getAiKeyRotator",
            "getAiRateLimiter",
            "getAiProtocolClient",
            "getAiModelDiscoveryService",
            "getAiReadingContextStore",
            "getAiAgentRunner",
            "getSyncCoordinator",
            "getTtsCoordinator",
            "getTranslationService",
            "getSearchEngineService",
            "getNotesExportImportService",
            "getBookImportService",
            "getLibraryBackupService",
            "getSettingsDependencies"
        )
        val declaredMethods = AppContainer::class.java.methods.map { it.name }.toSet()
        for (getter in requiredGetters) {
            assertTrue("AppContainer missing required DI member `$getter`", getter in declaredMethods)
        }
        assertTrue("AppContainer missing `release()` lifecycle cleanup", "release" in declaredMethods)

        // MainActivity extends ComponentActivity and handles hardware volume keys + incoming intents
        assertTrue(ComponentActivity::class.java.isAssignableFrom(MainActivity::class.java))
        assertNotNull(MainActivity::class.java.getMethod("dispatchKeyEvent", KeyEvent::class.java))
        assertNotNull(MainActivity::class.java.getDeclaredMethod("onNewIntent", Intent::class.java))

        // ReaderDelegateFactory exposes create(...)
        val createMethod = ReaderDelegateFactory::class.java.methods.firstOrNull { it.name == "create" }
        assertNotNull("ReaderDelegateFactory.create(...) must exist", createMethod)
    }

    @Test
    fun shellNavigationSettingsPanesAndAllFormatsAreCompleteZhCn() {
        // 6 top-level destinations in Simplified Chinese
        assertEquals(6, AppTab.entries.size)
        assertEquals(
            listOf("书架", "笔记", "统计", "AI", "搜索", "设置"),
            AppTab.entries.map { it.shortLabel }
        )

        // All 10 Settings panes present with concise Simplified Chinese titles & zero static explanatory subtitles
        assertEquals(10, SettingsPane.entries.size)
        for (pane in SettingsPane.entries) {
            assertTrue("SettingsPane ${pane.name} title must not be blank", pane.title.isNotBlank())
            assertEquals("SettingsPane ${pane.name} static subtitle must be null", null, pane.subtitle)
            assertTrue("SettingsPane ${pane.name} groupTitle must not be blank", pane.groupTitle.isNotBlank())
        }

        // All 7 native book formats supported
        assertEquals(
            setOf("epub", "pdf", "txt", "mobi", "azw3", "fb2", "cbz"),
            BookFormat.entries.map { it.rawValue }.toSet()
        )

        // All 15 native AI tools registered
        assertEquals(15, AIToolRegistry.shared.tools.size)

        // Dynamic accent color propagation across all 8 presets (never locked to a single accent)
        assertEquals(8, LaPlacePalettes.accentPresets.size)
        val distinctLightPrimaries = LaPlacePalettes.accentPresets.map { preset ->
            val tokens = buildLaPlaceTokens(
                accentColorHex = preset.hex,
                isDark = false,
                eInkMode = false,
                oledTrueDark = false
            )
            buildLaPlaceColorScheme(tokens).primary
        }.toSet()
        assertEquals(8, distinctLightPrimaries.size)
    }

    // =========================================================================
    // 3. End-to-End Real-File & Synthetic Pipeline Smoke Tests
    //    (BookImportService + BookEngineRouter + ChapterDocumentBuilder + BookPaginationEngine)
    // =========================================================================

    @Test
    fun endToEndSmokeTest_realTxtNovelIfPresent() {
        val samplePath = System.getenv("LAPLACE_SAMPLE_TXT") ?: return
        val sampleFile = File(samplePath)
        if (!sampleFile.exists() || !sampleFile.isFile) {
            return
        }

        // Step 1: BookImportService streaming MD5 + safe filename stem
        val md5First = BookImportService.computeStreamingMD5Sync(sampleFile)
        val md5Second = BookImportService.computeStreamingMD5Sync(sampleFile)
        assertEquals(32, md5First.length)
        assertTrue(md5First.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(md5First, md5Second)

        val safeStem = BookImportService.sanitizeFileStem(sampleFile.nameWithoutExtension)
        assertTrue(safeStem.isNotBlank())
        assertFalse(safeStem.contains('/'))
        assertFalse(safeStem.contains(':'))

        // Step 2: BookEngineRouter format + metadata + full native TXT open
        assertEquals(BookFormat.TXT, BookEngineRouter.resolveFormat(sampleFile))
        val metadata = BookEngineRouter.extractMetadataSync(sampleFile)
        assertTrue(metadata.title.isNotBlank())

        val parsed = BookEngineRouter.openBookSync(sampleFile)
        assertTrue(parsed.chapters.isNotEmpty())
        val chapterLengths = parsed.chapters.map { it.plainText.length }

        // Step 3: ChapterDocumentBuilder typography & layout model on real chapter
        val targetChapter = parsed.chapters.firstOrNull { it.plainText.length >= 600 } ?: return
        val style = BookStyle(
            fontSize = 18.0,
            lineHeight = 1.72,
            paragraphSpacing = 10.0,
            indent = 2.0,
            columnMode = ColumnMode.AUTO,
            columnThreshold = 720.0
        )
        val document = ChapterDocumentBuilder.build(targetChapter, style, ReadTheme.paperLight)
        assertTrue("Expected non-empty plainText", document.plainText.length >= 600)
        val firstBody = document.paragraphs.first { it.kind == ParagraphKind.BODY && it.text.length > 20 }
        assertEquals(1.72, firstBody.lineHeightMultiple, 0.01)
        assertTrue("Expected positive Chinese first-line indent", firstBody.firstLineIndentPx > 0.0)

        // Step 4: BookPaginationEngine contiguous pagination + book-wide progress round-trip
        val pagination = BookPaginationEngine.paginate(
            model = document,
            chapterIndex = targetChapter.index,
            viewportWidthPx = 412f,
            viewportHeightPx = 760f,
            density = 1f,
            style = style
        )
        assertTrue("Expected >= 2 pages for real chapter, got ${pagination.pages.size}", pagination.pages.size >= 2)
        assertEquals(0, pagination.pages.first().startOffsetInChapter)
        assertEquals(document.plainText.length, pagination.pages.last().endOffsetInChapter)
        for (i in 0 until pagination.pages.lastIndex) {
            assertEquals(
                "Pages $i and ${i + 1} must be 100% contiguous",
                pagination.pages[i].endOffsetInChapter,
                pagination.pages[i + 1].startOffsetInChapter
            )
        }

        val midOffset = document.plainText.length / 2
        val progress = BookPaginationEngine.bookProgress(
            chapterIndex = targetChapter.index,
            characterOffset = midOffset,
            chapterLengths = chapterLengths
        )
        assertTrue("Progress must be strictly inside (0, 1)", progress > 0.0 && progress < 1.0)
        val roundTripped = BookPaginationEngine.locationForBookProgress(progress, chapterLengths)
        assertEquals(targetChapter.index, roundTripped.chapterIndex)
        assertTrue(kotlin.math.abs(roundTripped.characterOffset - midOffset) <= 2)
    }

    @Test
    fun endToEndSmokeTest_syntheticChineseBookPipeline() {
        val tempDir = Files.createTempDirectory("laplace_app_e2e_test").toFile()
        try {
            val txtFile = File(tempDir, "星海漫游指南 - 测试作者.txt")
            val content = buildString {
                for (i in 1..12) {
                    appendLine("第${i}章 星辰起航（第${i}节）")
                    appendLine()
                    repeat(12) { p ->
                        appendLine(
                            "这是第${i}章第${p + 1}段中文正文内容。原生离线排版引擎直接通过静态布局精确测量字符边界，" +
                                "确保分页无缝衔接、标点压缩自然、深色与墨水屏模式下对比度清晰可读。"
                        )
                    }
                    appendLine()
                }
            }
            txtFile.writeText(content, Charsets.UTF_8)

            // BookImportService MD5 + safe stem
            val md5 = BookImportService.computeStreamingMD5Sync(txtFile)
            assertEquals(32, md5.length)
            assertEquals("星海漫游指南 - 测试作者", BookImportService.sanitizeFileStem(txtFile.nameWithoutExtension))

            // BookEngineRouter
            assertEquals(BookFormat.TXT, BookEngineRouter.resolveFormat(txtFile))
            val parsed = BookEngineRouter.openBookSync(txtFile)
            assertEquals("星海漫游指南", parsed.title)
            assertEquals("测试作者", parsed.author)
            assertTrue("Expected at least 12 chapters, got ${parsed.chapters.size}", parsed.chapters.size >= 12)

            // Scrubber helper: <= 36 chapters displays sparse ticks >= 12dp apart
            val ticks = (1 until parsed.chapters.size).map { it.toDouble() / parsed.chapters.size }
            val visibleTicks = ReaderProgressScrubberHelper.visibleTickFractions(ticks, trackWidthPx = 720f, density = 2f)
            assertTrue("Expected visible ticks for 12-chapter book", visibleTicks.isNotEmpty())

            // ChapterDocumentBuilder in OLED Dark mode with WCAG contrast verification
            val style = BookStyle(fontSize = 18.0, lineHeight = 1.65, indent = 2.0, columnMode = ColumnMode.AUTO)
            val darkDoc = ChapterDocumentBuilder.build(parsed.chapters.first(), style, ReadTheme.oledBlack)
            val bodyRunHex = darkDoc.paragraphs.first { it.kind == ParagraphKind.BODY }.runs.first().colorHex
            val fg = CodeSyntaxHighlighter.parseColorArgb(bodyRunHex)!!
            val bg = CodeSyntaxHighlighter.parseColorArgb("#000000")!!
            assertNotEquals("#000000", bodyRunHex)
            assertTrue(ChapterDocumentBuilder.contrastRatio(fg, bg) >= 4.0)

            // BookPaginationEngine in both phone single-column & tablet double-column modes
            val phonePages = BookPaginationEngine.paginate(
                model = darkDoc,
                chapterIndex = 0,
                viewportWidthPx = 390f,
                viewportHeightPx = 720f,
                density = 1f,
                style = style
            )
            assertEquals(1, phonePages.columnsPerSpread)
            assertEquals(0, phonePages.pages.first().startOffsetInChapter)
            assertEquals(darkDoc.plainText.length, phonePages.pages.last().endOffsetInChapter)

            val tabletPages = BookPaginationEngine.paginate(
                model = darkDoc,
                chapterIndex = 0,
                viewportWidthPx = 960f,
                viewportHeightPx = 680f,
                density = 1f,
                style = style
            )
            assertEquals(2, tabletPages.columnsPerSpread)
            assertEquals(0, tabletPages.pages.first().startOffsetInChapter)
            assertEquals(darkDoc.plainText.length, tabletPages.pages.last().endOffsetInChapter)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
