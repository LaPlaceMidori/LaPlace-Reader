package com.laplacereader.services.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Looper
import com.laplacereader.core.model.TTSBackendType
import com.laplacereader.core.model.TTSConfig
import com.laplacereader.core.model.TTSPlaybackState
import com.laplacereader.core.model.TTSPlaybackStatus
import com.laplacereader.core.model.TTSVoiceInfo
import com.laplacereader.core.security.InMemorySecretStore
import com.laplacereader.core.security.SecretStore
import com.laplacereader.engine.model.BookSentence
import com.laplacereader.engine.model.ParsedBook
import com.laplacereader.services.network.NetworkClientFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/**
 * 统一原生 Android 听书 (TTS) 协调器。
 *
 * 与 macOS `TTSCoordinator.swift` 保持全功能对等：
 * - 直接从 [ParsedBook.sentences] 构建连续跨章句子队列，零 WebView 依赖，切章与后台朗读永不中断。
 * - 统一驱动本地系统语音（[SystemTTSBackend]）及三大云端引擎（微软 Azure、阿里云 NLS、OpenAI TTS）
 *   配合 [OnlineTTSPipeline] 有界预取播放管线。
 * - 集成 Android 原生 [AudioManager] / [AudioFocusRequest] 音频焦点管理：
 *   - 永久失去焦点（`AUDIOFOCUS_LOSS`）与短暂失去焦点（`AUDIOFOCUS_LOSS_TRANSIENT`）时自动暂停；
 *   - 可闪避焦点丢失（`AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK`）时临时压低音量；
 *   - 重新获得焦点（`AUDIOFOCUS_GAIN`）时仅在因短暂丢焦暂停或闪避时恢复，绝不会在已停止状态下误触发自动播放。
 */
class TTSCoordinator(
    private val context: Context? = null,
    clientFactory: NetworkClientFactory = NetworkClientFactory(),
    secretStore: SecretStore = InMemorySecretStore(),
    cacheDir: File? = null,
    scope: CoroutineScope? = null,
    dispatcher: CoroutineDispatcher? = null,
    private val systemBackend: SystemTTSBackend = SystemTTSBackend(context),
    private val onlinePipeline: OnlineTTSPipeline = OnlineTTSPipeline(
        cacheDir = cacheDir ?: runCatching { context?.cacheDir }.getOrNull()
    ),
    private val openAIBackend: OnlineTTSBackend = OpenAITTSBackend(clientFactory, secretStore),
    private val azureBackend: OnlineTTSBackend = AzureTTSBackend(clientFactory, secretStore),
    private val aliyunBackend: OnlineTTSBackend = AliyunTTSBackend(clientFactory, secretStore)
) {
    private val coroutineScope: CoroutineScope =
        scope ?: CoroutineScope(SupervisorJob() + (dispatcher ?: resolveDefaultDispatcher()))
    private val ownsScope: Boolean = (scope == null)

    // MARK: - Reactive StateFlows

    private val _state = MutableStateFlow(TTSPlaybackState())
    val state: StateFlow<TTSPlaybackState> = _state.asStateFlow()

    private val _activeSentence = MutableStateFlow<BookSentence?>(null)
    val activeSentence: StateFlow<BookSentence?> = _activeSentence.asStateFlow()

    private val _activeSentenceRange = MutableStateFlow<IntRange?>(null)
    val activeSentenceRange: StateFlow<IntRange?> = _activeSentenceRange.asStateFlow()

    private val _activeWordRangeInSentence = MutableStateFlow<IntRange?>(null)
    val activeWordRangeInSentence: StateFlow<IntRange?> = _activeWordRangeInSentence.asStateFlow()

    private val _activeEngine = MutableStateFlow(TTSBackendType.SYSTEM)
    val activeEngine: StateFlow<TTSBackendType> = _activeEngine.asStateFlow()

    private val _isPreviewing = MutableStateFlow(false)
    val isPreviewing: StateFlow<Boolean> = _isPreviewing.asStateFlow()

    var currentBookTitle: String = ""
        private set

    var currentBookAuthor: String = ""
        private set

    var currentChapterTitle: String = ""
        private set

    /**
     * 当前朗读句子切换时的回调，便于阅读器界面同步高亮与自动滚屏。
     */
    var onActiveSentenceChanged: ((BookSentence) -> Unit)? = null

    // MARK: - Internal State

    private val configs = mutableMapOf(
        TTSBackendType.SYSTEM to TTSConfig.defaultConfig(TTSBackendType.SYSTEM),
        TTSBackendType.OPENAI to TTSConfig.defaultConfig(TTSBackendType.OPENAI),
        TTSBackendType.AZURE to TTSConfig.defaultConfig(TTSBackendType.AZURE),
        TTSBackendType.ALIYUN to TTSConfig.defaultConfig(TTSBackendType.ALIYUN)
    )

    private var currentBook: ParsedBook? = null
    private var sentenceQueue: List<BookSentence> = emptyList()
    private var queueIndex: Int = 0
    private var playbackJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var cacheInvalidationJob: Job? = null
    private var playbackSessionId: Long = 0L
    private var lastNotifiedSessionId: Long = -1L
    private var lastNotifiedQueueIndex: Int = -1

    // AudioManager Focus State
    private val audioManager: AudioManager? = if (Build.VERSION.SDK_INT > 0) {
        runCatching {
            val appCtx = context?.applicationContext ?: context
            appCtx?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }.getOrNull()
    } else {
        null
    }

    private var audioFocusRequest: AudioFocusRequest? = null

    @Volatile
    private var hasAudioFocus: Boolean = false

    @Volatile
    private var pausedByTransientFocusLoss: Boolean = false

    @Volatile
    private var isDuckedByFocusLoss: Boolean = false

    @Volatile
    private var preDuckVolume: Double? = null

    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        handleAudioFocusChange(focusChange)
    }

    init {
        systemBackend.onWordRange = { range, _ ->
            _activeWordRangeInSentence.value = range
        }
    }

    // MARK: - Convenience Accessors

    val isPlaying: Boolean
        get() = _state.value.status == TTSPlaybackStatus.PLAYING ||
            _state.value.status == TTSPlaybackStatus.BUFFERING

    val isPaused: Boolean
        get() = _state.value.status == TTSPlaybackStatus.PAUSED

    val isStopped: Boolean
        get() = _state.value.status == TTSPlaybackStatus.STOPPED

    val sentences: List<BookSentence>
        get() = sentenceQueue

    val currentQueueIndex: Int
        get() = queueIndex

    val currentSentence: BookSentence?
        get() = sentenceQueue.getOrNull(queueIndex)

    val backendConfigs: Map<TTSBackendType, TTSConfig>
        get() = configs.toMap()

    // MARK: - Configuration & Voice Discovery

    fun configure(
        engine: TTSBackendType,
        backendConfig: TTSConfig? = null,
        rate: Double? = null,
        pitch: Double? = null,
        volume: Double? = null
    ) {
        val engineChanged = (_activeEngine.value != engine)
        _activeEngine.value = engine
        if (backendConfig != null) {
            configs[engine] = backendConfig
        }

        _state.update { current ->
            current.copy(
                rate = rate?.coerceIn(0.25, 3.0) ?: current.rate,
                pitch = pitch?.coerceIn(0.5, 2.0) ?: current.pitch,
                volume = volume?.coerceIn(0.0, 1.0) ?: current.volume
            )
        }

        if (volume != null) {
            applyPlayerVolume(volume.coerceIn(0.0, 1.0))
        }

        if (isPlaying && (engineChanged || rate != null || pitch != null || backendConfig != null)) {
            restartFromCurrentSentence(invalidateCache = true)
        }
    }

    fun updateBackendConfig(config: TTSConfig) {
        configs[config.engine] = config
        if (config.engine == _activeEngine.value && isPlaying) {
            restartFromCurrentSentence(invalidateCache = true)
        }
    }

    fun setRate(rate: Double) {
        val clamped = rate.coerceIn(0.25, 3.0)
        _state.update { it.copy(rate = clamped) }
        if (isPlaying) {
            restartFromCurrentSentence(invalidateCache = true)
        }
    }

    fun setPitch(pitch: Double) {
        val clamped = pitch.coerceIn(0.5, 2.0)
        _state.update { it.copy(pitch = clamped) }
        if (isPlaying) {
            restartFromCurrentSentence(invalidateCache = true)
        }
    }

    fun setVolume(volume: Double) {
        val clamped = volume.coerceIn(0.0, 1.0)
        _state.update { it.copy(volume = clamped) }
        applyPlayerVolume(clamped)
    }

    suspend fun availableVoices(engine: TTSBackendType? = null): List<TTSVoiceInfo> {
        val targetEngine = engine ?: _activeEngine.value
        val cfg = configs[targetEngine] ?: TTSConfig.defaultConfig(targetEngine)
        return when (targetEngine) {
            TTSBackendType.SYSTEM -> systemBackend.listVoices(cfg)
            TTSBackendType.OPENAI -> openAIBackend.fetchVoices(cfg)
            TTSBackendType.AZURE -> azureBackend.fetchVoices(cfg)
            TTSBackendType.ALIYUN -> aliyunBackend.fetchVoices(cfg)
        }
    }

    suspend fun systemVoicesGroupedByLanguage(
        displayLocale: Locale = Locale.SIMPLIFIED_CHINESE
    ): List<TTSVoiceGroup> = systemBackend.voicesGroupedByLanguage(displayLocale)

    /**
     * 在设置界面试听当前或指定引擎与音色的朗读效果。
     */
    suspend fun previewVoice(
        sampleText: String = DEFAULT_PREVIEW_SAMPLE_TEXT,
        engine: TTSBackendType? = null,
        configOverride: TTSConfig? = null
    ) {
        stop()
        _isPreviewing.value = true
        requestAudioFocus()
        try {
            val targetEngine = engine ?: _activeEngine.value
            val cfg = configOverride ?: configs[targetEngine] ?: TTSConfig.defaultConfig(targetEngine)
            val currentState = _state.value

            when (targetEngine) {
                TTSBackendType.SYSTEM -> {
                    systemBackend.speak(
                        text = sampleText,
                        config = cfg,
                        rate = currentState.rate,
                        pitch = currentState.pitch,
                        volume = effectivePlaybackVolume()
                    )
                }
                TTSBackendType.OPENAI, TTSBackendType.AZURE, TTSBackendType.ALIYUN -> {
                    val backend = resolveOnlineBackend(targetEngine)
                    val data = backend.synthesize(
                        text = sampleText,
                        config = cfg,
                        rate = currentState.rate,
                        pitch = currentState.pitch
                    )
                    onlinePipeline.play(
                        audioData = data,
                        volume = effectivePlaybackVolume()
                    )
                }
            }
        } finally {
            _isPreviewing.value = false
            if (_state.value.status == TTSPlaybackStatus.STOPPED) {
                abandonAudioFocus()
            }
        }
    }

    // MARK: - Playback Controls

    /**
     * 从指定章节与 UTF-16 字符偏移位置开始朗读整本书。
     */
    fun start(
        book: ParsedBook,
        bookId: Long,
        chapterIndex: Int = 0,
        characterOffset: Int = 0
    ) {
        stopInternal(keepSleepTimer = true, scheduleCacheInvalidation = false)

        currentBook = book
        currentBookTitle = book.title
        currentBookAuthor = book.author
        sentenceQueue = book.sentences(
            startingAtChapter = chapterIndex,
            characterOffset = characterOffset
        )
        queueIndex = 0
        _state.update {
            it.copy(
                bookId = bookId,
                errorMessage = null
            )
        }

        if (sentenceQueue.isEmpty()) {
            currentChapterTitle = ""
            _activeSentence.value = null
            _activeSentenceRange.value = null
            _activeWordRangeInSentence.value = null
            _state.update {
                it.copy(
                    status = TTSPlaybackStatus.STOPPED,
                    currentSentenceText = "",
                    errorMessage = "未在此书中找到可朗读的文本。"
                )
            }
            return
        }

        beginPlaybackLoop(invalidateCache = true)
    }

    /**
     * 点击句子切换/跳转朗读：若点击当前正在朗读的句子则切换暂停/继续，否则跳转到该处开始朗读。
     */
    fun toggleOrSpeak(
        book: ParsedBook,
        bookId: Long,
        chapterIndex: Int,
        characterOffset: Int
    ) {
        val active = currentSentence
        if (_state.value.bookId == bookId &&
            _state.value.status != TTSPlaybackStatus.STOPPED &&
            active != null &&
            active.chapterIndex == chapterIndex &&
            characterOffset >= active.characterOffset &&
            characterOffset <= active.characterOffset + active.characterLength
        ) {
            togglePlayPause()
            return
        }
        start(
            book = book,
            bookId = bookId,
            chapterIndex = chapterIndex,
            characterOffset = characterOffset
        )
    }

    fun togglePlayPause() {
        when (_state.value.status) {
            TTSPlaybackStatus.PLAYING, TTSPlaybackStatus.BUFFERING -> pause()
            TTSPlaybackStatus.PAUSED -> resume()
            TTSPlaybackStatus.STOPPED -> {
                if (currentBook != null && sentenceQueue.isNotEmpty()) {
                    beginPlaybackLoop(invalidateCache = false)
                }
            }
        }
    }

    fun pause() {
        pauseInternal(fromTransientFocusLoss = false)
    }

    fun resume() {
        if (_state.value.status != TTSPlaybackStatus.PAUSED) return
        pausedByTransientFocusLoss = false
        requestAudioFocus()
        _state.update { it.copy(status = TTSPlaybackStatus.PLAYING) }

        if (_activeEngine.value == TTSBackendType.SYSTEM) {
            if (systemBackend.isPaused) {
                systemBackend.resume()
            } else if (playbackJob?.isActive != true && sentenceQueue.isNotEmpty()) {
                beginPlaybackLoop(invalidateCache = false)
            }
        } else {
            if (onlinePipeline.isPaused) {
                onlinePipeline.resume()
            } else if (playbackJob?.isActive != true && sentenceQueue.isNotEmpty()) {
                beginPlaybackLoop(invalidateCache = false)
            }
        }
    }

    fun nextSentence() {
        if (sentenceQueue.isEmpty()) return
        if (queueIndex + 1 < sentenceQueue.size) {
            queueIndex += 1
            restartFromCurrentSentence(invalidateCache = false)
        } else {
            stop()
        }
    }

    fun previousSentence() {
        if (sentenceQueue.isEmpty()) return
        if (queueIndex > 0) {
            queueIndex -= 1
        }
        restartFromCurrentSentence(invalidateCache = false)
    }

    fun nextChapter() {
        val current = currentSentence ?: return
        val nextIdx = sentenceQueue.indexOfFirst { it.chapterIndex > current.chapterIndex }
        if (nextIdx >= 0) {
            queueIndex = nextIdx
            restartFromCurrentSentence(invalidateCache = false)
        }
    }

    fun previousChapter() {
        val current = currentSentence ?: return
        val earlierChapter = sentenceQueue
            .asSequence()
            .filter { it.chapterIndex < current.chapterIndex }
            .maxOfOrNull { it.chapterIndex }

        if (earlierChapter != null) {
            val prevIdx = sentenceQueue.indexOfFirst { it.chapterIndex == earlierChapter }
            if (prevIdx >= 0) {
                queueIndex = prevIdx
                restartFromCurrentSentence(invalidateCache = false)
                return
            }
        }

        val book = currentBook
        val bookId = _state.value.bookId
        if (book != null && bookId != null && current.chapterIndex > 0) {
            val targetChapter = (current.chapterIndex - 1).coerceAtLeast(0)
            start(book = book, bookId = bookId, chapterIndex = targetChapter, characterOffset = 0)
        } else if (sentenceQueue.isNotEmpty()) {
            queueIndex = 0
            restartFromCurrentSentence(invalidateCache = false)
        }
    }

    fun stop(keepSleepTimer: Boolean = false) {
        stopInternal(keepSleepTimer = keepSleepTimer, scheduleCacheInvalidation = true)
    }

    private fun stopInternal(
        keepSleepTimer: Boolean,
        scheduleCacheInvalidation: Boolean
    ) {
        playbackSessionId += 1L
        playbackJob?.cancel()
        playbackJob = null
        cacheInvalidationJob?.cancel()
        cacheInvalidationJob = null

        pausedByTransientFocusLoss = false
        clearDuckState()

        systemBackend.stop()
        onlinePipeline.stopPlayerOnly()
        abandonAudioFocus()

        if (scheduleCacheInvalidation) {
            cacheInvalidationJob = coroutineScope.launch {
                onlinePipeline.prefetchCache.invalidateAll()
            }
        }

        if (!keepSleepTimer) {
            cancelSleepTimer()
        }

        _state.update {
            it.copy(
                status = TTSPlaybackStatus.STOPPED,
                currentSentenceText = ""
            )
        }
        _activeSentence.value = null
        _activeSentenceRange.value = null
        _activeWordRangeInSentence.value = null
    }

    // MARK: - Sleep Timer

    fun setSleepTimer(minutes: Int) {
        cancelSleepTimer()
        if (minutes <= 0) return

        val durationMillis = minutes.toLong() * 60_000L
        val targetEndTime = System.currentTimeMillis() + durationMillis
        _state.update { it.copy(sleepTimerEndTime = targetEndTime) }

        sleepTimerJob = coroutineScope.launch {
            try {
                delay(durationMillis)
                if (!isActive) return@launch
                stop(keepSleepTimer = false)
            } catch (_: CancellationException) {
                // 定时关闭已取消
            }
        }
    }

    fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _state.update { it.copy(sleepTimerEndTime = null) }
    }

    /**
     * 释放全部底层音频、语音引擎与协程资源。
     */
    fun release() {
        stopInternal(keepSleepTimer = false, scheduleCacheInvalidation = false)
        onlinePipeline.release()
        systemBackend.shutdown()
        if (ownsScope) {
            coroutineScope.cancel()
        }
    }

    // MARK: - Audio Focus Handling (API 26+)

    internal fun handleAudioFocusChange(focusChange: Int) {
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                pausedByTransientFocusLoss = false
                restoreDuckVolumeIfNeeded()
                if (isPlaying) {
                    pauseInternal(fromTransientFocusLoss = false)
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                restoreDuckVolumeIfNeeded()
                if (isPlaying) {
                    pausedByTransientFocusLoss = true
                    pauseInternal(fromTransientFocusLoss = true)
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (isPlaying && !isDuckedByFocusLoss) {
                    preDuckVolume = _state.value.volume
                    isDuckedByFocusLoss = true
                    val ducked = (_state.value.volume * DUCK_VOLUME_MULTIPLIER).coerceIn(0.0, 1.0)
                    onlinePipeline.updateVolume(ducked)
                }
            }

            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                restoreDuckVolumeIfNeeded()
                if (pausedByTransientFocusLoss) {
                    pausedByTransientFocusLoss = false
                    // 严格保护：仅在因短暂失焦而暂停时恢复，绝不从 STOPPED 状态自动起播
                    if (_state.value.status == TTSPlaybackStatus.PAUSED) {
                        resume()
                    }
                }
            }
        }
    }

    internal val isDucked: Boolean
        get() = isDuckedByFocusLoss

    private fun requestAudioFocus(): Boolean {
        val am = audioManager ?: return true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        if (hasAudioFocus) return true

        return runCatching {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(audioFocusChangeListener)
                .build()
                .also { audioFocusRequest = it }

            val result = am.requestAudioFocus(req)
            hasAudioFocus = (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            hasAudioFocus
        }.getOrDefault(true)
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        val req = audioFocusRequest ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching {
            am.abandonAudioFocusRequest(req)
        }
        hasAudioFocus = false
    }

    private fun pauseInternal(fromTransientFocusLoss: Boolean) {
        if (!isPlaying) return
        if (!fromTransientFocusLoss) {
            pausedByTransientFocusLoss = false
        }
        _state.update { it.copy(status = TTSPlaybackStatus.PAUSED) }
        if (_activeEngine.value == TTSBackendType.SYSTEM) {
            systemBackend.pause()
        } else {
            onlinePipeline.pause()
        }
    }

    private fun applyPlayerVolume(logicalVolume: Double) {
        if (isDuckedByFocusLoss) {
            preDuckVolume = logicalVolume
            val ducked = (logicalVolume * DUCK_VOLUME_MULTIPLIER).coerceIn(0.0, 1.0)
            onlinePipeline.updateVolume(ducked)
        } else {
            onlinePipeline.updateVolume(logicalVolume)
        }
    }

    private fun restoreDuckVolumeIfNeeded() {
        if (!isDuckedByFocusLoss) return
        val restoreVol = (preDuckVolume ?: _state.value.volume).coerceIn(0.0, 1.0)
        clearDuckState()
        onlinePipeline.updateVolume(restoreVol)
    }

    private fun clearDuckState() {
        isDuckedByFocusLoss = false
        preDuckVolume = null
    }

    private fun effectivePlaybackVolume(): Double {
        val base = _state.value.volume.coerceIn(0.0, 1.0)
        return if (isDuckedByFocusLoss) (base * DUCK_VOLUME_MULTIPLIER).coerceIn(0.0, 1.0) else base
    }

    // MARK: - Internal Playback Loop

    private fun restartFromCurrentSentence(invalidateCache: Boolean) {
        playbackSessionId += 1L
        playbackJob?.cancel()
        playbackJob = null
        pausedByTransientFocusLoss = false
        systemBackend.stop()
        onlinePipeline.stopPlayerOnly()
        beginPlaybackLoop(invalidateCache = invalidateCache)
    }

    private fun beginPlaybackLoop(invalidateCache: Boolean) {
        playbackSessionId += 1L
        val sessionId = playbackSessionId
        cacheInvalidationJob?.cancel()
        cacheInvalidationJob = null
        pausedByTransientFocusLoss = false
        requestAudioFocus()

        val initialStatus = if (_activeEngine.value == TTSBackendType.SYSTEM) {
            TTSPlaybackStatus.PLAYING
        } else {
            TTSPlaybackStatus.BUFFERING
        }
        _state.update {
            it.copy(
                status = initialStatus,
                errorMessage = null
            )
        }

        // 先同步当前句元数据与高亮范围，使调用方及单元测试可立即观测到最新句子状态
        syncActiveSentence(sessionId)

        playbackJob = coroutineScope.launch {
            runQueue(sessionId = sessionId, invalidateCache = invalidateCache)
        }
    }

    private fun syncActiveSentence(sessionId: Long): BookSentence? {
        val sentence = sentenceQueue.getOrNull(queueIndex) ?: return null
        val alreadyNotified = (lastNotifiedSessionId == sessionId && lastNotifiedQueueIndex == queueIndex)

        currentChapterTitle = currentBook?.chapter(sentence.chapterIndex)?.title.orEmpty()
        _activeSentence.value = sentence
        _activeSentenceRange.value = sentence.characterRange
        _activeWordRangeInSentence.value = null
        _state.update {
            it.copy(
                chapterIndex = sentence.chapterIndex,
                sentenceIndex = sentence.sentenceIndex,
                currentSentenceText = sentence.text
            )
        }

        if (!alreadyNotified) {
            lastNotifiedSessionId = sessionId
            lastNotifiedQueueIndex = queueIndex
            onActiveSentenceChanged?.invoke(sentence)
        }
        return sentence
    }

    private suspend fun runQueue(sessionId: Long, invalidateCache: Boolean) {
        if (invalidateCache) {
            onlinePipeline.prefetchCache.invalidateAll()
            if (!currentCoroutineContext().isActive || playbackSessionId != sessionId) return
        }

        while (currentCoroutineContext().isActive && playbackSessionId == sessionId) {
            if (queueIndex !in sentenceQueue.indices) {
                stop(keepSleepTimer = false)
                return
            }

            val sentence = syncActiveSentence(sessionId) ?: run {
                stop(keepSleepTimer = false)
                return
            }

            val engine = _activeEngine.value
            val cfg = configs[engine] ?: TTSConfig.defaultConfig(engine)
            val snapshot = _state.value

            if (engine == TTSBackendType.SYSTEM) {
                if (snapshot.status != TTSPlaybackStatus.PAUSED) {
                    _state.update { it.copy(status = TTSPlaybackStatus.PLAYING) }
                }

                val finished = systemBackend.speak(
                    text = sentence.text,
                    config = cfg,
                    rate = snapshot.rate,
                    pitch = snapshot.pitch,
                    volume = effectivePlaybackVolume(),
                    languageHint = currentBook?.language
                )
                if (!currentCoroutineContext().isActive || playbackSessionId != sessionId) return
                if (finished) {
                    queueIndex += 1
                } else {
                    return
                }
            } else {
                if (_state.value.status == TTSPlaybackStatus.PAUSED) return
                _state.update { it.copy(status = TTSPlaybackStatus.BUFFERING) }

                val backend = resolveOnlineBackend(engine)
                onlinePipeline.prefetchCache.prune(aroundIndex = queueIndex)
                val prefetchEnd = minOf(sentenceQueue.lastIndex, queueIndex + PREFETCH_LOOKAHEAD)
                if (queueIndex + 1 <= prefetchEnd) {
                    onlinePipeline.prefetchCache.prefetch(
                        indices = (queueIndex + 1)..prefetchEnd,
                        sentences = sentenceQueue,
                        backend = backend,
                        config = cfg,
                        rate = snapshot.rate,
                        pitch = snapshot.pitch,
                        scope = coroutineScope
                    )
                }

                try {
                    val audioData = onlinePipeline.prefetchCache.audioData(
                        index = queueIndex,
                        sentenceText = sentence.text,
                        backend = backend,
                        config = cfg,
                        rate = snapshot.rate,
                        pitch = snapshot.pitch
                    )
                    if (!currentCoroutineContext().isActive || playbackSessionId != sessionId) return
                    // 若用户在网络缓冲阶段按下了暂停，则不自动起播（保留已缓存音频待 resume 时秒播）
                    if (_state.value.status == TTSPlaybackStatus.PAUSED) return

                    _state.update { it.copy(status = TTSPlaybackStatus.PLAYING) }

                    val finished = onlinePipeline.play(
                        audioData = audioData,
                        volume = effectivePlaybackVolume()
                    )
                    if (!currentCoroutineContext().isActive || playbackSessionId != sessionId) return
                    if (finished) {
                        queueIndex += 1
                    } else {
                        return
                    }
                } catch (_: CancellationException) {
                    return
                } catch (t: Throwable) {
                    if (playbackSessionId != sessionId) return
                    abandonAudioFocus()
                    _state.update {
                        it.copy(
                            status = TTSPlaybackStatus.STOPPED,
                            errorMessage = t.message ?: "在线语音朗读发生未知错误。"
                        )
                    }
                    return
                }
            }
        }
    }

    private fun resolveOnlineBackend(engine: TTSBackendType): OnlineTTSBackend = when (engine) {
        TTSBackendType.OPENAI -> openAIBackend
        TTSBackendType.AZURE -> azureBackend
        TTSBackendType.ALIYUN -> aliyunBackend
        TTSBackendType.SYSTEM -> openAIBackend
    }

    companion object {
        const val DEFAULT_PREVIEW_SAMPLE_TEXT = "欢迎使用 LaPlace 阅读。阅读是一场跨越时空的对话。"
        private const val PREFETCH_LOOKAHEAD = 5
        private const val DUCK_VOLUME_MULTIPLIER = 0.25

        internal fun resolveDefaultDispatcher(): CoroutineDispatcher {
            val hasMainLooper = runCatching {
                Build.VERSION.SDK_INT > 0 && Looper.getMainLooper() != null
            }.getOrDefault(false)
            return if (hasMainLooper) {
                runCatching { Dispatchers.Main.immediate }.getOrDefault(Dispatchers.Default)
            } else {
                Dispatchers.Default
            }
        }
    }
}
