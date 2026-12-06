package com.laplacereader.android.ui.reader

import android.graphics.Typeface
import android.os.Build
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookLocation
import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.BookStyle
import com.laplacereader.core.model.NoteType
import com.laplacereader.core.model.ReadTheme
import com.laplacereader.core.model.ReadingInfoConfig
import com.laplacereader.core.model.TTSPlaybackState
import com.laplacereader.core.model.TTSVoiceInfo
import com.laplacereader.core.model.TranslationDisplayMode
import com.laplacereader.core.model.TranslationLanguage
import com.laplacereader.engine.model.BookSentence
import com.laplacereader.engine.model.ParsedBook
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Decoupled data & persistence callbacks for [ReaderScreen].
 * Stage 2C wires `AppContainer` repositories and preferences into these interfaces cleanly.
 */
interface ReaderBookDataDelegate {
    suspend fun loadBook(bookId: Long): Book? = null
    suspend fun loadNotes(bookId: Long): List<BookNote> = emptyList()
    fun observeNotes(bookId: Long): Flow<List<BookNote>> = emptyFlow()

    suspend fun saveNote(note: BookNote): Long = note.id
    suspend fun updateNote(note: BookNote) {}
    suspend fun deleteNote(noteId: Long) {}

    suspend fun saveReadingProgress(
        bookId: Long,
        location: BookLocation,
        readingPercentage: Double,
        lastReadTime: Long = System.currentTimeMillis()
    ) {}

    suspend fun recordReadingTime(bookId: Long, seconds: Int) {}

    suspend fun createTheme(theme: ReadTheme): Long = theme.id
    suspend fun updateTheme(theme: ReadTheme) {}
    suspend fun deleteTheme(themeId: Long) {}
}

/**
 * Decoupled translation service delegate for excerpt & full-chapter bilingual translation.
 */
interface ReaderTranslationDelegate {
    suspend fun translateExcerpt(
        text: String,
        from: TranslationLanguage = TranslationLanguage.AUTO,
        to: TranslationLanguage = TranslationLanguage.SIMPLIFIED_CHINESE
    ): Result<String> = Result.failure(UnsupportedOperationException("翻译服务尚未连接"))

    suspend fun translateParagraphs(
        bookId: Long,
        chapterIndex: Int,
        paragraphs: Map<Int, String>,
        from: TranslationLanguage = TranslationLanguage.AUTO,
        to: TranslationLanguage = TranslationLanguage.SIMPLIFIED_CHINESE,
        onProgress: (completed: Int, total: Int, blockIndex: Int, translatedText: String) -> Unit = { _, _, _, _ -> }
    ): Result<Map<Int, String>> = Result.failure(UnsupportedOperationException("全文翻译服务尚未连接"))
}

/**
 * Decoupled TTS narration delegate.
 */
interface ReaderTTSDelegate {
    val playbackState: StateFlow<TTSPlaybackState>
        get() = MutableStateFlow(TTSPlaybackState()).asStateFlow()

    val availableVoices: StateFlow<List<TTSVoiceInfo>>
        get() = MutableStateFlow<List<TTSVoiceInfo>>(emptyList()).asStateFlow()

    fun startNarration(
        bookId: Long,
        bookTitle: String,
        sentences: List<BookSentence>,
        startIndex: Int = 0
    ) {}

    fun togglePlayPause() {}
    fun pause() {}
    fun resume() {}
    fun stop() {}
    fun nextSentence() {}
    fun previousSentence() {}
    fun setRate(rate: Double) {}
    fun setSleepTimerMinutes(minutes: Int?) {}
    fun selectVoice(voiceId: String) {}
}

/**
 * Decoupled AI Assistant delegate invoked from Reader toolbar & text selection ("问 AI").
 */
interface ReaderAIDelegate {
    fun openAIAssistant(
        book: Book,
        parsedBook: ParsedBook?,
        chapterIndex: Int,
        chapterTitle: String,
        readingPercentage: Double,
        prefillPrompt: String? = null
    ) {}
}

/**
 * Preference mutation hooks for Reader style, active theme, reading info bar, and translation mode.
 */
interface ReaderPreferencesDelegate {
    fun onBookStyleChanged(style: BookStyle) {}
    fun onActiveThemeChanged(themeId: Long) {}
    fun onReadingInfoChanged(config: ReadingInfoConfig) {}
    fun onTranslationDisplayModeChanged(bookId: Long, mode: TranslationDisplayMode) {}
    fun onDefaultAnnotationStyleChanged(type: NoteType, colorHex: String) {}
    fun onKeepScreenAwakeChanged(minutes: Int) {}
    fun onResetStyleToDefaults() {}
}

/**
 * Bundled delegates passed into [ReaderScreen]. Every delegate has a safe no-op default so
 * previews, tests, and incremental Stage 2C wiring work seamlessly.
 */
data class ReaderDelegates(
    val bookData: ReaderBookDataDelegate = object : ReaderBookDataDelegate {},
    val translation: ReaderTranslationDelegate = object : ReaderTranslationDelegate {},
    val tts: ReaderTTSDelegate = object : ReaderTTSDelegate {},
    val ai: ReaderAIDelegate = object : ReaderAIDelegate {},
    val preferences: ReaderPreferencesDelegate = object : ReaderPreferencesDelegate {}
)

/**
 * Resolves user-selected font family names, embedded EPUB font files, and user-imported fonts
 * in `AppStoragePaths.fontsDirectory` into cached native Android [Typeface] instances.
 */
object ReaderFontResolver {

    data class FontOption(
        val id: String,
        val displayName: String,
        val isCustom: Boolean = false,
        val filePath: String? = null
    )

    val builtinFontOptions: List<FontOption> = listOf(
        FontOption("System", "系统默认"),
        FontOption("Serif", "衬线体（宋体风格）"),
        FontOption("SansSerif", "无衬线体（黑体风格）"),
        FontOption("Monospace", "等宽字体"),
        FontOption("Noto Serif CJK", "思源宋体 / 衬线"),
        FontOption("Noto Sans CJK", "思源黑体 / 无衬线")
    )

    private val typefaceCache = ConcurrentHashMap<String, Typeface>()
    private val fileTypefaceCache = ConcurrentHashMap<String, Typeface>()

    fun availableFonts(
        storagePaths: AppStoragePaths?,
        embeddedFonts: List<File> = emptyList()
    ): List<FontOption> {
        val result = mutableListOf<FontOption>()
        result.addAll(builtinFontOptions)

        val seen = HashSet<String>(result.map { it.id.lowercase() })

        for (file in embeddedFonts) {
            if (!file.exists() || !file.isFile) continue
            val name = file.nameWithoutExtension.trim()
            if (name.isNotEmpty() && seen.add(name.lowercase())) {
                result.add(
                    FontOption(
                        id = name,
                        displayName = "$name（书籍内嵌）",
                        isCustom = true,
                        filePath = file.absolutePath
                    )
                )
            }
        }

        storagePaths?.listImportedFonts()?.forEach { file ->
            val name = file.nameWithoutExtension.trim()
            if (name.isNotEmpty() && seen.add(name.lowercase())) {
                result.add(
                    FontOption(
                        id = name,
                        displayName = "$name（已导入）",
                        isCustom = true,
                        filePath = file.absolutePath
                    )
                )
            }
        }
        return result
    }

    fun fontDisplayName(fontFamily: String): String {
        val trimmed = fontFamily.trim()
        builtinFontOptions.firstOrNull { it.id.equals(trimmed, ignoreCase = true) }
            ?.let { return it.displayName }
        if (trimmed.isEmpty() || trimmed.equals("System", ignoreCase = true)) {
            return "系统默认"
        }
        return trimmed
    }

    fun resolveTypeface(
        fontFamily: String,
        fontWeight: Int = 400,
        isItalic: Boolean = false,
        isMonospace: Boolean = false,
        storagePaths: AppStoragePaths? = null,
        embeddedFonts: List<File> = emptyList()
    ): Typeface {
        val effectiveFamily = if (isMonospace) "Monospace" else fontFamily.trim().ifEmpty { "System" }
        val normalizedWeight = fontWeight.coerceIn(100, 900)
        val cacheKey = "$effectiveFamily|$normalizedWeight|$isItalic|${storagePaths?.fontsDirectory?.absolutePath.orEmpty()}|${embeddedFonts.size}"
        typefaceCache[cacheKey]?.let { return it }

        val base = resolveBaseTypeface(effectiveFamily, storagePaths, embeddedFonts)
        val styled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(base, normalizedWeight, isItalic)
        } else {
            val styleBits = when {
                normalizedWeight >= 600 && isItalic -> Typeface.BOLD_ITALIC
                normalizedWeight >= 600 -> Typeface.BOLD
                isItalic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
            Typeface.create(base, styleBits)
        }
        typefaceCache[cacheKey] = styled
        return styled
    }

    private fun resolveBaseTypeface(
        family: String,
        storagePaths: AppStoragePaths?,
        embeddedFonts: List<File>
    ): Typeface {
        return when (family.lowercase()) {
            "system", "default", "sans", "sansserif", "sans-serif", "pingfang sc", "noto sans cjk" ->
                Typeface.SANS_SERIF
            "serif", "songti", "songti sc", "georgia", "baskerville", "palatino", "charter", "new york", "noto serif cjk", "kaiti", "kaiti sc" ->
                Typeface.SERIF
            "monospace", "mono", "menlo", "courier" ->
                Typeface.MONOSPACE
            else -> {
                // 1. Direct absolute path
                val directFile = File(family)
                if (directFile.isFile && directFile.exists()) {
                    loadFileTypeface(directFile)?.let { return it }
                }
                // 2. Imported font directory match
                storagePaths?.listImportedFonts()?.firstOrNull {
                    it.nameWithoutExtension.equals(family, ignoreCase = true) ||
                        it.name.equals(family, ignoreCase = true)
                }?.let { file ->
                    loadFileTypeface(file)?.let { return it }
                }
                // 3. Embedded EPUB font match
                embeddedFonts.firstOrNull {
                    it.nameWithoutExtension.equals(family, ignoreCase = true) ||
                        it.name.equals(family, ignoreCase = true)
                }?.let { file ->
                    loadFileTypeface(file)?.let { return it }
                }
                // 4. Platform named family fallback
                runCatching { Typeface.create(family, Typeface.NORMAL) }.getOrDefault(Typeface.SERIF)
            }
        }
    }

    private fun loadFileTypeface(file: File): Typeface? {
        val path = file.absolutePath
        fileTypefaceCache[path]?.let { return it }
        return runCatching { Typeface.createFromFile(file) }.getOrNull()?.also {
            fileTypefaceCache[path] = it
        }
    }

    fun clearCache() {
        typefaceCache.clear()
        fileTypefaceCache.clear()
    }
}
