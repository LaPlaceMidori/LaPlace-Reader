package com.laplacereader.core

import com.laplacereader.core.config.AppLogger
import com.laplacereader.core.config.AppPreferences
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.config.AppThemeMode
import com.laplacereader.core.config.InMemoryKeyValueStorage
import com.laplacereader.core.config.LogLevel
import com.laplacereader.core.model.AIAPIKeyEntry
import com.laplacereader.core.model.AIProviderConfig
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookLocation
import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.BookStyle
import com.laplacereader.core.model.BookTag
import com.laplacereader.core.model.BuiltInPromptKind
import com.laplacereader.core.model.ChapterSplitRule
import com.laplacereader.core.model.ColumnMode
import com.laplacereader.core.model.Iso8601DateHelper
import com.laplacereader.core.model.NoteType
import com.laplacereader.core.model.NotesJSONMatchKind
import com.laplacereader.core.model.NotesJSONPayload
import com.laplacereader.core.model.PageTurnStyle
import com.laplacereader.core.model.ReadTheme
import com.laplacereader.core.model.ReadingTimeRecord
import com.laplacereader.core.model.StatsTileKind
import com.laplacereader.core.model.SyncDirection
import com.laplacereader.core.model.TTSBackendType
import com.laplacereader.core.model.TTSConfig
import com.laplacereader.core.model.TextAlignmentOption
import com.laplacereader.core.model.TranslationLanguage
import com.laplacereader.core.model.WebDAVConfig
import com.laplacereader.core.security.InMemorySecretStore
import com.laplacereader.core.security.KeystoreSecretStore
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CoreModelsTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun bookFormatExtensionAndFileNameMapping() {
        assertEquals(BookFormat.EPUB, BookFormat.fromExtension(".EPUB"))
        assertEquals(BookFormat.PDF, BookFormat.fromExtension("pdf"))
        assertEquals(BookFormat.TXT, BookFormat.fromExtension("text"))
        assertEquals(BookFormat.FB2, BookFormat.fromFileName("novel.fb2.zip"))
        assertEquals(BookFormat.MOBI, BookFormat.fromExtension("prc"))
        assertEquals(BookFormat.AZW3, BookFormat.fromExtension("kf8"))
        assertEquals(BookFormat.CBZ, BookFormat.fromExtension("cbz"))
        assertNull(BookFormat.fromExtension("docx"))

        assertTrue(BookFormat.PDF.isFixedLayout)
        assertTrue(BookFormat.CBZ.isFixedLayout)
        assertFalse(BookFormat.EPUB.isFixedLayout)
        assertFalse(BookFormat.TXT.isFixedLayout)
        assertEquals(7, BookFormat.entries.size)
    }

    @Test
    fun bookLocationEncodeDecodeRoundTripAndCompat() {
        // Basic chapter + offset JSON round-trip
        val loc = BookLocation(chapterIndex = 5, characterOffset = 1024)
        val encoded = loc.encodedString()
        assertTrue(encoded.contains("\"chapterIndex\":5"))
        assertTrue(encoded.contains("\"characterOffset\":1024"))
        assertFalse(encoded.contains("cfiFallback"))
        assertEquals(loc, BookLocation.decode(encoded))

        // Highlight range JSON round-trip
        val rangeLoc = BookLocation(chapterIndex = 3, characterOffset = 100, endCharacterOffset = 250)
        assertEquals(rangeLoc, BookLocation.decode(rangeLoc.encodedString()))

        // Fixed layout page index round-trip
        val pdfLoc = BookLocation(chapterIndex = 12, characterOffset = 0, pageIndex = 12)
        assertEquals(pdfLoc, BookLocation.decode(pdfLoc.encodedString()))

        // Compact syntax compatibility
        assertEquals(BookLocation(chapterIndex = 2, characterOffset = 88), BookLocation.decode("2:88"))
        assertEquals(
            BookLocation(chapterIndex = 4, characterOffset = 10, endCharacterOffset = 55),
            BookLocation.decode("4:10-55")
        )

        // Raw integer page index
        assertEquals(BookLocation(chapterIndex = 7, characterOffset = 0, pageIndex = 7), BookLocation.decode("7"))

        // Legacy EPUB CFI fallback
        val cfi = "epubcfi(/6/4[chap01ref]!/4/2/1:0)"
        val decodedCfi = BookLocation.decode(cfi)
        assertNotNull(decodedCfi)
        assertEquals(cfi, decodedCfi?.cfiFallback)

        // macOS Swift sorted-key JSON payload compatibility
        val macOsJson = """{"chapterIndex":9,"characterOffset":321,"pageIndex":9}"""
        assertEquals(BookLocation(9, 321, null, 9, null), BookLocation.decode(macOsJson))

        // Blank string returns null
        assertNull(BookLocation.decode("   "))
    }

    @Test
    fun chapterSplitRuleAllFivePresetsCompileAndMatchSamples() {
        val presets = ChapterSplitRule.builtinPresets
        assertEquals(5, presets.size)

        val volumeColon = presets.firstOrNull { it.id == ChapterSplitRule.VOLUME_COLON_RULE_ID }
        assertNotNull("Missing volume_colon_chapter preset", volumeColon)
        assertEquals("分卷冒号（卷名 : 章节名）", volumeColon!!.name)

        for (rule in presets) {
            val regex = rule.compileRegex()
            assertTrue("Preset ${rule.id} should have sample titles", rule.samples.isNotEmpty())
            for (sample in rule.samples) {
                assertTrue(
                    "Rule '${rule.id}' failed to match sample: '$sample'",
                    regex.containsMatchIn(sample)
                )
            }
        }

        val defaultRegex = ChapterSplitRule.defaultRule.compileRegex()
        assertFalse(defaultRegex.containsMatchIn("bookshelf is organized"))
        assertFalse(defaultRegex.containsMatchIn("这是一段普通正文，不应被识别为章节标题。"))
    }

    @Test
    fun readThemeDefaultThemesExactParity() {
        val themes = ReadTheme.defaultThemes
        assertEquals(5, themes.size)

        assertEquals("纸白", ReadTheme.paperLight.name)
        assertEquals("F8F5EE", ReadTheme.paperLight.backgroundColorHex)
        assertEquals("2B2926", ReadTheme.paperLight.textColorHex)
        assertFalse(ReadTheme.paperLight.isDark)

        assertEquals("暖黄", ReadTheme.sepiaWarm.name)
        assertEquals("F2E8D0", ReadTheme.sepiaWarm.backgroundColorHex)

        assertEquals("护眼绿", ReadTheme.mintEyeCare.name)
        assertEquals("DFEBDD", ReadTheme.mintEyeCare.backgroundColorHex)

        assertEquals("深灰", ReadTheme.charcoalDark.name)
        assertEquals("1B1C20", ReadTheme.charcoalDark.backgroundColorHex)
        assertTrue(ReadTheme.charcoalDark.isDark)

        assertEquals("纯黑", ReadTheme.oledBlack.name)
        assertEquals("000000", ReadTheme.oledBlack.backgroundColorHex)
        assertTrue(ReadTheme.oledBlack.isDark)
    }

    @Test
    fun bookStyleDefaultsAndJsonRoundTrip() {
        val style = BookStyle()
        assertEquals(18.0, style.fontSize, 0.001)
        assertEquals(1.68, style.lineHeight, 0.001)
        assertEquals(8.0, style.paragraphSpacing, 0.001)
        assertEquals(24.0, style.marginHorizontal, 0.001)
        assertEquals(20.0, style.marginVertical, 0.001)
        assertEquals(2.0, style.indent, 0.001)
        assertEquals(TextAlignmentOption.JUSTIFY, style.textAlignment)
        assertEquals(PageTurnStyle.SLIDE, style.pageTurnStyle)
        assertEquals(ColumnMode.AUTO, style.columnMode)
        assertEquals(720.0, style.columnThreshold, 0.001)
        assertTrue(style.useBookStyles)
        assertEquals("", style.bgimgPath)

        val customized = style.copy(
            fontSize = 21.5,
            lineHeight = 1.85,
            pageTurnStyle = PageTurnStyle.SCROLL,
            columnMode = ColumnMode.DOUBLE,
            useBookStyles = false,
            bgimgPath = "paper.png"
        )
        val encoded = json.encodeToString(customized)
        val decoded = json.decodeFromString<BookStyle>(encoded)
        assertEquals(customized, decoded)
    }

    @Test
    fun aiPresetsTtsTranslationStatsAndNotesJsonParity() {
        // 8 AI presets
        assertEquals(8, AIProviderConfig.builtinPresets.size)
        val ids = AIProviderConfig.builtinPresets.map { it.id }.toSet()
        assertTrue(ids.containsAll(setOf("openai", "claude", "gemini", "deepseek", "openrouter", "requesty", "dashscope", "ollama")))
        assertEquals(7, BuiltInPromptKind.entries.size)

        // TTS defaults
        assertEquals("zh-CN-XiaoxiaoNeural", TTSConfig.defaultConfig(TTSBackendType.AZURE).voiceId)
        assertEquals("xiaoyun", TTSConfig.defaultConfig(TTSBackendType.ALIYUN).voiceId)
        assertEquals("alloy", TTSConfig.defaultConfig(TTSBackendType.OPENAI).voiceId)

        // 40 Translation languages
        assertEquals(40, TranslationLanguage.entries.size)
        assertEquals(TranslationLanguage.SIMPLIFIED_CHINESE, TranslationLanguage.fromCode("zh-CN"))

        // All 13 stats tiles
        assertEquals(13, StatsTileKind.entries.size)
        assertEquals(9, StatsTileKind.defaultEnabled.size)

        // BookTag hex conversion
        assertEquals(0x4A90E2, BookTag.rgbFromHex("#4A90E2"))
        assertEquals("#4A90E2", BookTag(name = "科幻", colorRGB = 0x4A90E2).colorHex)

        // NotesJSON payload & empty library guard
        val book = Book(id = 1, title = "三体", author = "刘慈欣", filePath = "santi.epub", fileMd5 = "abc123")
        val note = BookNote(id = 10, bookId = 1, content = "给岁月以文明", location = "0:42", type = NoteType.HIGHLIGHT)
        val payload = NotesJSONPayload.build(book, listOf(note))
        val decodedPayload = NotesJSONPayload.decode(payload.encodePrettyJson())
        assertEquals(1, decodedPayload.notes.size)
        assertEquals(NotesJSONMatchKind.EXACT_MD5, decodedPayload.book.matchAgainst(book))
        assertTrue(NotesJSONPayload.shouldRejectEmptyLibraryUpload(0, SyncDirection.UPLOAD))
        assertTrue(NotesJSONPayload.shouldRejectEmptyLibraryUpload(0, SyncDirection.BOTH))
        assertFalse(NotesJSONPayload.shouldRejectEmptyLibraryUpload(0, SyncDirection.DOWNLOAD))
        assertFalse(NotesJSONPayload.shouldRejectEmptyLibraryUpload(1, SyncDirection.UPLOAD))
    }

    @Test
    fun iso8601DateHelperParsesAllCrossPlatformFormats() {
        val now = 1733372912123L
        val formatted = Iso8601DateHelper.format(now)
        assertTrue(formatted.endsWith("Z"))
        assertEquals(now, Iso8601DateHelper.parseEpochMillis(formatted))

        assertNotNull(Iso8601DateHelper.parseEpochMillis("2026-12-05T04:28:32Z"))
        assertNotNull(Iso8601DateHelper.parseEpochMillis("2026-12-05T04:28:32.123456"))
        assertNotNull(Iso8601DateHelper.parseEpochMillis("2026-12-05 04:28:32"))
        assertNull(Iso8601DateHelper.parseEpochMillis(""))

        assertEquals("2026-01-05", ReadingTimeRecord.parseLocalDate("2026-01-05")?.toString())
    }

    @Test
    fun keystoreSecretStoreJvmFallbackEncryptsAndDecrypts() {
        val store = KeystoreSecretStore.forJvmTesting()
        store.setString("ai.key.openai", "sk-test-中文密钥-12345")
        assertTrue(store.contains("ai.key.openai"))
        assertEquals("sk-test-中文密钥-12345", store.getString("ai.key.openai"))

        val apiKeyEntry = AIAPIKeyEntry(id = "k1", keyRef = "ai.key.openai")
        assertEquals("sk-test-中文密钥-12345", apiKeyEntry.resolvedSecret(store))

        val webdav = WebDAVConfig(url = "https://dav.example.com", username = "user")
        store.setString(webdav.passwordKeyRef, "secret-pass!")
        assertEquals("secret-pass!", webdav.resolvedPassword(store))

        assertEquals(setOf("ai.key.openai", webdav.passwordKeyRef), store.allKeys())
        store.delete("ai.key.openai")
        assertNull(store.getString("ai.key.openai"))
        assertFalse(store.contains("ai.key.openai"))

        // Verify InMemorySecretStore as well
        val memStore = InMemorySecretStore()
        memStore.setString("k", "v")
        assertEquals("v", memStore.getString("k"))
        memStore.delete("k")
        assertNull(memStore.getString("k"))
    }

    @Test
    fun appPreferencesStateFlowAndPersistenceRoundTrip() {
        val backing = InMemoryKeyValueStorage()
        val prefs = AppPreferences(backing)

        prefs.updateAppearance { it.copy(themeMode = AppThemeMode.DARK, eInkMode = true) }
        prefs.updateBookStyle { it.copy(fontSize = 22.0, pageTurnStyle = PageTurnStyle.NONE) }
        prefs.updateReading { it.copy(selectedChapterSplitRuleId = ChapterSplitRule.VOLUME_COLON_RULE_ID) }

        assertEquals(AppThemeMode.DARK, prefs.appearance.value.themeMode)
        assertEquals(22.0, prefs.reading.value.bookStyle.fontSize, 0.001)
        assertEquals(ChapterSplitRule.VOLUME_COLON_RULE_ID, prefs.reading.value.activeChapterSplitRule.id)

        // Reload from same storage verifies JSON persistence
        val reloaded = AppPreferences(backing)
        assertEquals(AppThemeMode.DARK, reloaded.appearance.value.themeMode)
        assertTrue(reloaded.appearance.value.eInkMode)
        assertEquals(22.0, reloaded.reading.value.bookStyle.fontSize, 0.001)
        assertEquals(PageTurnStyle.NONE, reloaded.reading.value.bookStyle.pageTurnStyle)

        // Backup snapshot export & restore
        val snapshot = reloaded.exportBackupSnapshot()
        reloaded.resetAllToDefaults()
        assertEquals(18.0, reloaded.reading.value.bookStyle.fontSize, 0.001)
        reloaded.applyBackupSnapshot(snapshot)
        assertEquals(22.0, reloaded.reading.value.bookStyle.fontSize, 0.001)
    }

    @Test
    fun appLoggerRingBufferAndFileRotation() {
        val tmpDir = Files.createTempDirectory("laplace_logger_test").toFile()
        try {
            val storage = AppStoragePaths(baseDirectory = tmpDir)
            storage.ensureDirectoriesExist()
            val logger = AppLogger(logFile = storage.logFile, maxRingCount = 5, maxFileBytes = 512, maxRotations = 2)

            repeat(8) { i ->
                logger.info("消息 #$i", category = "测试")
            }
            logger.error("严重错误示例", category = "同步")

            // Ring buffer capped at 5
            assertEquals(5, logger.entries.value.size)
            assertEquals(1, logger.recentEntries(minimumLevel = LogLevel.ERROR).size)
            assertEquals(1, logger.recentEntries(query = "同步").size)

            val exported = logger.exportLogsText()
            assertTrue(exported.contains("严重错误示例"))
            assertFalse(logger.isFileCircuitOpen())

            logger.clearLogs()
            assertTrue(logger.entries.value.isEmpty())
            assertFalse(storage.logFile.exists())
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
