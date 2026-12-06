package com.laplacereader.android.app

import com.laplacereader.android.ui.reader.ReaderAIDelegate
import com.laplacereader.android.ui.reader.ReaderBookDataDelegate
import com.laplacereader.android.ui.reader.ReaderDelegates
import com.laplacereader.android.ui.reader.ReaderPreferencesDelegate
import com.laplacereader.android.ui.reader.ReaderTTSDelegate
import com.laplacereader.android.ui.reader.ReaderTranslationDelegate
import com.laplacereader.android.ui.settings.SettingsRuntimeSync
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookLocation
import com.laplacereader.core.model.BookMetadata
import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.BookStyle
import com.laplacereader.core.model.BuiltInPromptKind
import com.laplacereader.core.model.NoteType
import com.laplacereader.core.model.ReadTheme
import com.laplacereader.core.model.ReadingInfoConfig
import com.laplacereader.core.model.TTSBackendType
import com.laplacereader.core.model.TTSPlaybackState
import com.laplacereader.core.model.TTSVoiceInfo
import com.laplacereader.core.model.TranslationDisplayMode
import com.laplacereader.core.model.TranslationLanguage
import com.laplacereader.engine.model.BookChapter
import com.laplacereader.engine.model.BookSentence
import com.laplacereader.engine.model.ContentBlock
import com.laplacereader.engine.model.ParsedBook
import com.laplacereader.engine.model.TextRun
import com.laplacereader.services.ai.tools.AIActiveReadingSnapshot
import com.laplacereader.services.translation.TranslationBackendConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File

/**
 * Factory creating a fully wired [ReaderDelegates] instance connecting [ReaderScreen]
 * to real `:core` repositories, [TranslationService], [TTSCoordinator], [AIAgentRunner], and [AppPreferences].
 */
object ReaderDelegateFactory {

    fun create(
        container: AppContainer,
        scope: CoroutineScope,
        onOpenAI: (snapshot: AIActiveReadingSnapshot?, prefillPrompt: String?) -> Unit
    ): ReaderDelegates {
        val bookData = createBookDataDelegate(container)
        val translation = createTranslationDelegate(container)
        val tts = createTTSDelegate(container, scope)
        val ai = createAIDelegate(container, scope, onOpenAI)
        val preferences = createPreferencesDelegate(container)
        return ReaderDelegates(
            bookData = bookData,
            translation = translation,
            tts = tts,
            ai = ai,
            preferences = preferences
        )
    }

    private fun createBookDataDelegate(container: AppContainer): ReaderBookDataDelegate =
        object : ReaderBookDataDelegate {
            override suspend fun loadBook(bookId: Long): Book? =
                container.bookRepository.fetch(bookId)

            override suspend fun loadNotes(bookId: Long): List<BookNote> =
                container.bookNoteRepository.fetchNotes(bookId)

            override fun observeNotes(bookId: Long): Flow<List<BookNote>> =
                container.bookNoteRepository.observeForBook(bookId)

            override suspend fun saveNote(note: BookNote): Long =
                container.bookNoteRepository.insert(note).id

            override suspend fun updateNote(note: BookNote) {
                container.bookNoteRepository.update(note)
            }

            override suspend fun deleteNote(noteId: Long) {
                container.bookNoteRepository.delete(noteId)
            }

            override suspend fun saveReadingProgress(
                bookId: Long,
                location: BookLocation,
                readingPercentage: Double,
                lastReadTime: Long
            ) {
                container.bookRepository.updateReadingProgress(
                    bookId = bookId,
                    position = location.encodedString(),
                    percentage = readingPercentage,
                    lastReadTime = lastReadTime
                )
            }

            override suspend fun recordReadingTime(bookId: Long, seconds: Int) {
                container.readingTimeRepository.record(bookId = bookId, seconds = seconds)
            }

            override suspend fun createTheme(theme: ReadTheme): Long =
                container.readThemeRepository.insert(theme).id

            override suspend fun updateTheme(theme: ReadTheme) {
                container.readThemeRepository.update(theme)
            }

            override suspend fun deleteTheme(themeId: Long) {
                container.readThemeRepository.delete(themeId)
            }
        }

    private fun createTranslationDelegate(container: AppContainer): ReaderTranslationDelegate =
        object : ReaderTranslationDelegate {
            override suspend fun translateExcerpt(
                text: String,
                from: TranslationLanguage,
                to: TranslationLanguage
            ): Result<String> {
                return try {
                    val config = container.preferences.translation.value.config
                    val provider = config.selectionProvider
                    val backendCfg = TranslationBackendConfig.fromTranslationConfig(provider, config)
                    val aiSettings = container.preferences.ai.value
                    val translated = container.translationService.translate(
                        text = text,
                        from = from,
                        to = to,
                        provider = provider,
                        isFullText = false,
                        backendConfig = backendCfg,
                        aiProvider = aiSettings.selectedProvider,
                        customPromptTemplate = aiSettings.promptText(BuiltInPromptKind.TRANSLATE)
                    )
                    Result.success(translated)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Result.failure(t)
                }
            }

            override suspend fun translateParagraphs(
                bookId: Long,
                chapterIndex: Int,
                paragraphs: Map<Int, String>,
                from: TranslationLanguage,
                to: TranslationLanguage,
                onProgress: (completed: Int, total: Int, blockIndex: Int, translatedText: String) -> Unit
            ): Result<Map<Int, String>> {
                return try {
                    val config = container.preferences.translation.value.config
                    val provider = config.fullTextProvider
                    val backendCfg = TranslationBackendConfig.fromTranslationConfig(provider, config)
                    val aiSettings = container.preferences.ai.value
                    val customPrompt = aiSettings.promptText(BuiltInPromptKind.TRANSLATE)
                    val entries = paragraphs.entries.sortedBy { it.key }
                    val total = entries.size
                    val output = LinkedHashMap<Int, String>(total)

                    entries.forEachIndexed { idx, (blockIdx, rawText) ->
                        val translated = container.translationService.translate(
                            text = rawText,
                            from = from,
                            to = to,
                            provider = provider,
                            isFullText = true,
                            backendConfig = backendCfg,
                            aiProvider = aiSettings.selectedProvider,
                            customPromptTemplate = customPrompt
                        )
                        output[blockIdx] = translated
                        onProgress(idx + 1, total, blockIdx, translated)
                    }
                    Result.success(output)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Result.failure(t)
                }
            }
        }

    private fun createTTSDelegate(
        container: AppContainer,
        scope: CoroutineScope
    ): ReaderTTSDelegate {
        val voicesFlow = MutableStateFlow<List<TTSVoiceInfo>>(emptyList())

        scope.launch(Dispatchers.IO) {
            container.ttsCoordinator.activeEngine.collectLatest { engine ->
                val voices = runCatching {
                    container.ttsCoordinator.availableVoices(engine)
                }.getOrDefault(emptyList())
                voicesFlow.value = voices
            }
        }

        return object : ReaderTTSDelegate {
            override val playbackState: StateFlow<TTSPlaybackState>
                get() = container.ttsCoordinator.state

            override val availableVoices: StateFlow<List<TTSVoiceInfo>>
                get() = voicesFlow.asStateFlow()

            override fun startNarration(
                bookId: Long,
                bookTitle: String,
                sentences: List<BookSentence>,
                startIndex: Int
            ) {
                if (sentences.isEmpty()) {
                    container.ttsCoordinator.stop()
                    return
                }
                val safeStart = startIndex.coerceIn(0, sentences.lastIndex)
                val queue = sentences.subList(safeStart, sentences.size)
                val syntheticBook = buildSyntheticParsedBookForQueue(
                    bookTitle = bookTitle,
                    sentences = queue
                )
                val firstChapterIndex = queue.first().chapterIndex.coerceAtLeast(0)
                SettingsRuntimeSync.applyTTSPreferences(container.settingsDependencies)
                container.ttsCoordinator.start(
                    book = syntheticBook,
                    bookId = bookId,
                    chapterIndex = firstChapterIndex,
                    characterOffset = 0
                )
            }

            override fun togglePlayPause() {
                container.ttsCoordinator.togglePlayPause()
            }

            override fun pause() {
                container.ttsCoordinator.pause()
            }

            override fun resume() {
                container.ttsCoordinator.resume()
            }

            override fun stop() {
                container.ttsCoordinator.stop()
            }

            override fun nextSentence() {
                container.ttsCoordinator.nextSentence()
            }

            override fun previousSentence() {
                container.ttsCoordinator.previousSentence()
            }

            override fun setRate(rate: Double) {
                val clamped = rate.coerceIn(0.25, 3.0)
                container.preferences.updateTTS { it.copy(rate = clamped) }
                container.ttsCoordinator.setRate(clamped)
            }

            override fun setSleepTimerMinutes(minutes: Int?) {
                if (minutes == null || minutes <= 0) {
                    container.ttsCoordinator.cancelSleepTimer()
                } else {
                    container.ttsCoordinator.setSleepTimer(minutes)
                }
            }

            override fun selectVoice(voiceId: String) {
                container.preferences.updateTTS { current ->
                    val engine = current.selectedEngine
                    if (engine == TTSBackendType.SYSTEM) {
                        current.copy(systemVoiceId = voiceId)
                    } else {
                        val updatedCfg = current.configFor(engine).copy(voiceId = voiceId)
                        current.withConfig(updatedCfg)
                    }
                }
                SettingsRuntimeSync.applyTTSPreferences(container.settingsDependencies)
            }
        }
    }

    private fun createAIDelegate(
        container: AppContainer,
        scope: CoroutineScope,
        onOpenAI: (snapshot: AIActiveReadingSnapshot?, prefillPrompt: String?) -> Unit
    ): ReaderAIDelegate = object : ReaderAIDelegate {
        override fun openAIAssistant(
            book: Book,
            parsedBook: ParsedBook?,
            chapterIndex: Int,
            chapterTitle: String,
            readingPercentage: Double,
            prefillPrompt: String?
        ) {
            val snapshot = parsedBook?.let { parsed ->
                AIActiveReadingSnapshot(
                    book = book,
                    parsedBook = parsed,
                    currentChapterIndex = chapterIndex,
                    readingPercentage = readingPercentage
                )
            }
            scope.launch {
                container.aiAgentRunner.setActiveReadingSnapshot(snapshot)
            }
            onOpenAI(snapshot, prefillPrompt)
        }
    }

    private fun createPreferencesDelegate(container: AppContainer): ReaderPreferencesDelegate =
        object : ReaderPreferencesDelegate {
            override fun onBookStyleChanged(style: BookStyle) {
                container.preferences.updateBookStyle { style }
            }

            override fun onActiveThemeChanged(themeId: Long) {
                container.preferences.updateReading { it.copy(activeThemeId = themeId) }
            }

            override fun onReadingInfoChanged(config: ReadingInfoConfig) {
                container.preferences.updateReadingInfo { config }
            }

            override fun onTranslationDisplayModeChanged(bookId: Long, mode: TranslationDisplayMode) {
                container.preferences.updateTranslation { current ->
                    current.copy(config = current.config.withBookDisplayMode(bookId, mode))
                }
            }

            override fun onDefaultAnnotationStyleChanged(type: NoteType, colorHex: String) {
                container.preferences.updateReading {
                    it.copy(annotationType = type, annotationColorHex = colorHex)
                }
            }

            override fun onKeepScreenAwakeChanged(minutes: Int) {
                container.preferences.updateReading {
                    it.copy(keepScreenAwakeMinutes = minutes.coerceAtLeast(0))
                }
            }

            override fun onResetStyleToDefaults() {
                container.preferences.updateBookStyle { BookStyle() }
            }
        }

    /**
     * Wraps a pre-extracted [BookSentence] queue into a minimal [ParsedBook] indexed by
     * `chapterIndex` so [TTSCoordinator.start] narrates the exact requested sequence seamlessly.
     */
    private fun buildSyntheticParsedBookForQueue(
        bookTitle: String,
        sentences: List<BookSentence>
    ): ParsedBook {
        val grouped = sentences.groupBy { it.chapterIndex.coerceAtLeast(0) }
        val maxChapter = grouped.keys.maxOrNull() ?: 0
        val chapters = (0..maxChapter).map { idx ->
            val items = grouped[idx].orEmpty()
            val text = items.joinToString("\n") { it.text.trim() }
            val blocks = if (text.isBlank()) {
                emptyList()
            } else {
                listOf(ContentBlock.Paragraph(runs = listOf(TextRun(text = text))))
            }
            BookChapter.create(
                index = idx,
                title = "第 ${idx + 1} 章",
                href = "tts-chapter-$idx",
                blocks = blocks,
                plainText = text
            )
        }
        return ParsedBook(
            sourceFile = File("tts-virtual.txt"),
            metadata = BookMetadata(
                title = bookTitle.ifBlank { "正在朗读" },
                format = BookFormat.TXT
            ),
            toc = emptyList(),
            chapters = chapters
        )
    }
}
