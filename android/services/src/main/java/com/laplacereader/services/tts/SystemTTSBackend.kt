package com.laplacereader.services.tts

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.laplacereader.core.model.TTSBackendType
import com.laplacereader.core.model.TTSConfig
import com.laplacereader.core.model.TTSVoiceInfo
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

/**
 * Android 原生 [TextToSpeech] 本地听书后端。
 *
 * 特性：
 * - 延迟异步初始化（[ensureInitialized]），支持 `context == null` 或无头 JVM 单元测试环境安全降级不崩溃。
 * - 当 `voiceId` 为空或不可用时，自动按语言提示与 `zh-CN` 简体中文回退，彻底杜绝首次安装无音色崩溃。
 * - 支持通过 [Bundle] + [TextToSpeech.Engine.KEY_PARAM_VOLUME] 调节音量，支持逐词高亮（API 26+ `onRangeStart`），
 *   并通过记录当前词偏移量模拟原生暂停/继续朗读。
 */
class SystemTTSBackend(
    private val context: Context? = null
) : TTSBackend {

    override val engineKind: TTSBackendType = TTSBackendType.SYSTEM

    var onWordRange: ((IntRange, String) -> Unit)? = null
    var onSentenceFinished: ((Boolean) -> Unit)? = null

    private val initMutex = Mutex()
    private val stateLock = Any()

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var initialized: Boolean = false

    @Volatile
    private var paused: Boolean = false

    private var activeUtteranceId: String? = null
    private var activeContinuation: CancellableContinuation<Boolean>? = null
    private var activeFullText: String = ""
    private var activeVolume: Float = 1.0f
    private var resumeBaseOffset: Int = 0
    private var lastWordOffset: Int = 0

    val isInitialized: Boolean
        get() = initialized && tts != null

    val isSpeaking: Boolean
        get() = !paused && runCatching { tts?.isSpeaking == true }.getOrDefault(false)

    val isPaused: Boolean
        get() = paused

    /**
     * 延迟初始化原生 Android [TextToSpeech] 引擎。
     * 在无 `Context` 或纯 JVM 单元测试环境中安全返回 `false`。
     */
    suspend fun ensureInitialized(): Boolean {
        val ctx = context ?: return false
        if (Build.VERSION.SDK_INT == 0) return false
        if (initialized && tts != null) return true

        return initMutex.withLock {
            if (initialized && tts != null) return@withLock true

            val initDeferred = CompletableDeferred<Boolean>()
            val appCtx = ctx.applicationContext ?: ctx
            val engine = runCatching {
                TextToSpeech(appCtx) { status ->
                    initDeferred.complete(status == TextToSpeech.SUCCESS)
                }
            }.getOrNull() ?: return@withLock false

            val ok = withTimeoutOrNull(INIT_TIMEOUT_MS) {
                initDeferred.await()
            } == true

            if (!ok) {
                runCatching { engine.shutdown() }
                return@withLock false
            }

            engine.setOnUtteranceProgressListener(createProgressListener())
            tts = engine
            initialized = true
            true
        }
    }

    override suspend fun speak(
        text: String,
        config: TTSConfig,
        rate: Double,
        pitch: Double,
        volume: Double,
        languageHint: String?
    ): Boolean = speak(
        text = text,
        voiceId = config.voiceId,
        rate = rate,
        pitch = pitch,
        volume = volume,
        languageHint = languageHint
    )

    /**
     * 朗读单句文本并挂起等待朗读完成（正常播完返回 `true`，被中断或不可用返回 `false`）。
     */
    suspend fun speak(
        text: String,
        voiceId: String?,
        rate: Double,
        pitch: Double,
        volume: Double,
        languageHint: String? = null
    ): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return true

        if (!ensureInitialized()) return false
        val engine = tts ?: return false

        // 先干净停止上一句（避免遗留未恢复的 continuation）
        stop()

        configureEngine(
            engine = engine,
            voiceId = voiceId,
            rate = rate,
            pitch = pitch,
            languageHint = languageHint
        )

        val clampedVolume = volume.coerceIn(0.0, 1.0).toFloat()
        val utteranceId = "laplace-tts-${UUID.randomUUID()}"

        return suspendCancellableCoroutine { continuation ->
            synchronized(stateLock) {
                paused = false
                activeFullText = trimmed
                activeVolume = clampedVolume
                resumeBaseOffset = 0
                lastWordOffset = 0
                activeUtteranceId = utteranceId
                activeContinuation = continuation
            }

            continuation.invokeOnCancellation {
                stop()
            }

            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, clampedVolume)
            }
            val result = runCatching {
                engine.speak(trimmed, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
            }.getOrDefault(TextToSpeech.ERROR)

            if (result == TextToSpeech.ERROR) {
                finishActiveUtterance(utteranceId, finishedNormally = false)
            }
        }
    }

    /**
     * 暂停当前系统朗读：立即静音并记录当前朗读进度，等待 [resume] 从断点续读。
     */
    fun pause() {
        val engine = tts ?: return
        synchronized(stateLock) {
            if (paused || activeContinuation == null) return
            paused = true
            // 清空当前 utteranceId，忽略接下来 engine.stop() 触发的 onStop 回调
            activeUtteranceId = null
        }
        runCatching { engine.stop() }
    }

    /**
     * 从上次暂停的词偏移位置继续朗读当前句子。
     */
    fun resume() {
        val engine = tts ?: return
        val remainingText: String
        val utteranceId: String
        val volumeToUse: Float

        synchronized(stateLock) {
            if (!paused || activeContinuation == null) return
            paused = false
            val safeOffset = lastWordOffset.coerceIn(0, activeFullText.length)
            val tail = activeFullText.substring(safeOffset).trim()
            if (tail.isNotEmpty()) {
                resumeBaseOffset = safeOffset
                remainingText = tail
            } else {
                resumeBaseOffset = 0
                remainingText = activeFullText
            }
            utteranceId = "laplace-tts-${UUID.randomUUID()}"
            activeUtteranceId = utteranceId
            volumeToUse = activeVolume
        }

        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volumeToUse)
        }
        val result = runCatching {
            engine.speak(remainingText, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        }.getOrDefault(TextToSpeech.ERROR)

        if (result == TextToSpeech.ERROR) {
            finishActiveUtterance(utteranceId, finishedNormally = false)
        }
    }

    /**
     * 立即停止当前系统朗读并安全结束等待中的协程。
     */
    override fun stop() {
        val pending: CancellableContinuation<Boolean>?
        synchronized(stateLock) {
            paused = false
            activeUtteranceId = null
            activeFullText = ""
            resumeBaseOffset = 0
            lastWordOffset = 0
            pending = activeContinuation
            activeContinuation = null
        }
        runCatching { tts?.stop() }
        if (pending != null && pending.isActive) {
            pending.resume(false)
        }
    }

    /**
     * 释放原生 [TextToSpeech] 引擎资源。
     */
    fun shutdown() {
        stop()
        val engine = tts
        tts = null
        initialized = false
        runCatching { engine?.shutdown() }
    }

    /**
     * 列举设备已安装的系统语音列表；在无头测试或引擎不可用时返回简体中文默认占位音色。
     */
    override suspend fun listVoices(config: TTSConfig): List<TTSVoiceInfo> {
        if (!ensureInitialized()) return fallbackVoices
        val engine = tts ?: return fallbackVoices
        val rawVoices = runCatching { engine.voices }.getOrNull()
        if (rawVoices.isNullOrEmpty()) return fallbackVoices

        return rawVoices
            .map { voice ->
                val langTag = runCatching { voice.locale?.toLanguageTag() }.getOrNull()
                    ?.takeIf { it.isNotBlank() } ?: DEFAULT_LANGUAGE_TAG
                TTSVoiceInfo(
                    id = voice.name,
                    name = formatVoiceDisplayName(voice),
                    languageCode = langTag,
                    gender = null,
                    engine = TTSBackendType.SYSTEM,
                    quality = mapVoiceQuality(voice.quality)
                )
            }
            .sortedWith(
                compareBy<TTSVoiceInfo> { it.languageCode }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            )
    }

    /**
     * 按语言代码对系统可用音色进行分组，并提供简体中文语言展示名。
     */
    suspend fun voicesGroupedByLanguage(
        displayLocale: Locale = Locale.SIMPLIFIED_CHINESE
    ): List<TTSVoiceGroup> {
        val voices = listVoices()
        val grouped = voices.groupBy { it.languageCode }
        return grouped.keys.sorted().map { code ->
            val display = runCatching {
                Locale.forLanguageTag(code).getDisplayName(displayLocale)
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: code
            TTSVoiceGroup(
                languageCode = code,
                displayName = display,
                voices = grouped[code].orEmpty()
            )
        }
    }

    private fun configureEngine(
        engine: TextToSpeech,
        voiceId: String?,
        rate: Double,
        pitch: Double,
        languageHint: String?
    ) {
        val clampedRate = rate.coerceIn(0.25, 3.0).toFloat()
        val clampedPitch = pitch.coerceIn(0.5, 2.0).toFloat()
        runCatching { engine.setSpeechRate(clampedRate) }
        runCatching { engine.setPitch(clampedPitch) }

        val resolvedVoice = resolveVoice(engine, voiceId, languageHint)
        if (resolvedVoice != null) {
            runCatching { engine.voice = resolvedVoice }
            return
        }

        val fallbackLocale = resolveFallbackLocale(voiceId, languageHint)
        val availability = runCatching { engine.setLanguage(fallbackLocale) }
            .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (availability == TextToSpeech.LANG_MISSING_DATA ||
            availability == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            runCatching { engine.setLanguage(Locale.SIMPLIFIED_CHINESE) }
        }
    }

    private fun resolveVoice(
        engine: TextToSpeech,
        voiceId: String?,
        languageHint: String?
    ): Voice? {
        val available = runCatching { engine.voices }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: return null

        val trimmedId = voiceId?.trim().orEmpty()
        if (trimmedId.isNotEmpty()) {
            available.firstOrNull { it.name == trimmedId }?.let { return it }
            available.firstOrNull { it.name.equals(trimmedId, ignoreCase = true) }?.let { return it }

            val idLocale = parseLocaleTag(trimmedId)
            if (idLocale != null) {
                findBestVoiceForLocale(available, idLocale)?.let { return it }
            }
        }

        val hintLocale = parseLocaleTag(languageHint)
        if (hintLocale != null) {
            findBestVoiceForLocale(available, hintLocale)?.let { return it }
        }

        return findBestVoiceForLocale(available, Locale.SIMPLIFIED_CHINESE)
            ?: findBestVoiceForLocale(available, Locale.getDefault())
            ?: findBestVoiceForLocale(available, Locale.US)
            ?: available.firstOrNull()
    }

    private fun findBestVoiceForLocale(voices: Set<Voice>, target: Locale): Voice? {
        val exact = voices.filter { voice ->
            val vl = voice.locale ?: return@filter false
            vl.language.equals(target.language, ignoreCase = true) &&
                (target.country.isEmpty() || vl.country.equals(target.country, ignoreCase = true))
        }
        val candidates = exact.ifEmpty {
            voices.filter { voice ->
                voice.locale?.language.equals(target.language, ignoreCase = true)
            }
        }
        if (candidates.isEmpty()) return null
        return candidates.sortedWith(
            compareBy<Voice> { it.isNetworkConnectionRequired }
                .thenByDescending { it.quality }
                .thenBy { it.latency }
        ).firstOrNull()
    }

    private fun createProgressListener(): UtteranceProgressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit

        override fun onDone(utteranceId: String?) {
            finishActiveUtterance(utteranceId, finishedNormally = true)
        }

        @Deprecated("Deprecated in Android SDK, kept for base abstract class contract")
        override fun onError(utteranceId: String?) {
            finishActiveUtterance(utteranceId, finishedNormally = false)
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            finishActiveUtterance(utteranceId, finishedNormally = false)
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            finishActiveUtterance(utteranceId, finishedNormally = false)
        }

        override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
            val callback: ((IntRange, String) -> Unit)?
            val fullText: String
            val range: IntRange

            synchronized(stateLock) {
                if (utteranceId == null || utteranceId != activeUtteranceId) return
                val adjustedStart = (resumeBaseOffset + start).coerceIn(0, activeFullText.length)
                val adjustedEnd = (resumeBaseOffset + end).coerceIn(adjustedStart, activeFullText.length)
                lastWordOffset = adjustedStart
                fullText = activeFullText
                range = adjustedStart until adjustedEnd
                callback = onWordRange
            }

            callback?.invoke(range, fullText)
        }
    }

    private fun finishActiveUtterance(utteranceId: String?, finishedNormally: Boolean) {
        val pending: CancellableContinuation<Boolean>?
        val finishedCallback: ((Boolean) -> Unit)?

        synchronized(stateLock) {
            if (utteranceId == null || utteranceId != activeUtteranceId) return
            activeUtteranceId = null
            paused = false
            activeFullText = ""
            resumeBaseOffset = 0
            lastWordOffset = 0
            pending = activeContinuation
            activeContinuation = null
            finishedCallback = onSentenceFinished
        }

        if (pending != null && pending.isActive) {
            pending.resume(finishedNormally)
        }
        finishedCallback?.invoke(finishedNormally)
    }

    companion object {
        const val DEFAULT_LANGUAGE_TAG = "zh-CN"
        private const val INIT_TIMEOUT_MS = 5_000L

        val fallbackVoices: List<TTSVoiceInfo> = listOf(
            TTSVoiceInfo(
                id = "",
                name = "系统默认语音（简体中文）",
                languageCode = DEFAULT_LANGUAGE_TAG,
                gender = null,
                engine = TTSBackendType.SYSTEM,
                quality = "默认"
            )
        )

        internal fun parseLocaleTag(raw: String?): Locale? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            val normalized = trimmed.replace('_', '-')
            val locale = Locale.forLanguageTag(normalized)
            return if (locale.language.isNullOrBlank() || locale.language == "und") null else locale
        }

        internal fun resolveFallbackLocale(voiceId: String?, languageHint: String?): Locale {
            return parseLocaleTag(voiceId)
                ?: parseLocaleTag(languageHint)
                ?: Locale.SIMPLIFIED_CHINESE
        }

        internal fun mapVoiceQuality(quality: Int): String = when {
            quality >= Voice.QUALITY_VERY_HIGH -> "极高品质"
            quality >= Voice.QUALITY_HIGH -> "高品质"
            quality >= Voice.QUALITY_NORMAL -> "标准"
            else -> "默认"
        }

        private fun formatVoiceDisplayName(voice: Voice): String {
            val langDisplay = runCatching {
                voice.locale?.getDisplayName(Locale.SIMPLIFIED_CHINESE)
            }.getOrNull()?.takeIf { it.isNotBlank() }
            val networkTag = if (voice.isNetworkConnectionRequired) "在线" else "离线"
            return if (langDisplay != null) {
                "$langDisplay（${voice.name} · $networkTag）"
            } else {
                "${voice.name}（$networkTag）"
            }
        }
    }
}
