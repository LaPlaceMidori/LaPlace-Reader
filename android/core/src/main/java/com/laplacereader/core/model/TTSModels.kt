package com.laplacereader.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class TTSBackendType(val rawValue: String, val displayName: String) {
    @SerialName("system")
    SYSTEM("system", "系统语音"),

    @SerialName("azure")
    AZURE("azure", "微软 Azure 语音"),

    @SerialName("aliyun")
    ALIYUN("aliyun", "阿里云智能语音"),

    @SerialName("openai")
    OPENAI("openai", "OpenAI TTS");

    companion object {
        fun fromRawValue(raw: String): TTSBackendType =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: SYSTEM
    }
}

typealias TTSEngineKind = TTSBackendType

@Serializable
data class TTSVoiceInfo(
    val id: String,
    val name: String,
    val languageCode: String,
    val gender: String? = null,
    val engine: TTSBackendType = TTSBackendType.SYSTEM,
    val quality: String? = null
)

@Serializable
enum class TTSPlaybackStatus(val rawValue: String, val displayName: String) {
    @SerialName("stopped")
    STOPPED("stopped", "已停止"),

    @SerialName("playing")
    PLAYING("playing", "朗读中"),

    @SerialName("paused")
    PAUSED("paused", "已暂停"),

    @SerialName("buffering")
    BUFFERING("buffering", "缓冲中");

    companion object {
        fun fromRawValue(raw: String): TTSPlaybackStatus =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: STOPPED
    }
}

@Serializable
data class TTSPlaybackState(
    val status: TTSPlaybackStatus = TTSPlaybackStatus.STOPPED,
    val bookId: Long? = null,
    val chapterIndex: Int = 0,
    val sentenceIndex: Int = 0,
    val currentSentenceText: String = "",
    val rate: Double = 1.0,
    val pitch: Double = 1.0,
    val volume: Double = 1.0,
    val sleepTimerEndTime: Long? = null,
    val errorMessage: String? = null
)

@Serializable
data class TTSConfig(
    val engine: TTSBackendType = TTSBackendType.SYSTEM,
    val voiceId: String = "",
    val endpointURL: String = "",
    val region: String = "",
    val model: String = "",
    val appKey: String = "",
    val apiKeyRef: String = "",
    val secondarySecretRef: String = "",
    val instructions: String = "",
    val rate: Double = 1.0,
    val pitch: Double = 1.0,
    val volume: Double = 1.0
) {
    val effectiveApiKeyRef: String
        get() = apiKeyRef.ifBlank { "tts.${engine.rawValue}.apiKey" }

    val effectiveSecondarySecretRef: String
        get() = secondarySecretRef.ifBlank { "tts.${engine.rawValue}.secret" }

    companion object {
        fun defaultConfig(forEngine: TTSBackendType): TTSConfig = when (forEngine) {
            TTSBackendType.SYSTEM -> TTSConfig(engine = TTSBackendType.SYSTEM)
            TTSBackendType.OPENAI -> TTSConfig(
                engine = TTSBackendType.OPENAI,
                voiceId = "alloy",
                endpointURL = "https://api.openai.com/v1/audio/speech",
                model = "gpt-4o-mini-tts",
                apiKeyRef = "tts.openai.apiKey",
                secondarySecretRef = "tts.openai.secret"
            )
            TTSBackendType.AZURE -> TTSConfig(
                engine = TTSBackendType.AZURE,
                voiceId = "zh-CN-XiaoxiaoNeural",
                region = "eastasia",
                apiKeyRef = "tts.azure.apiKey",
                secondarySecretRef = "tts.azure.secret"
            )
            TTSBackendType.ALIYUN -> TTSConfig(
                engine = TTSBackendType.ALIYUN,
                voiceId = "xiaoyun",
                endpointURL = "https://nls-gateway-cn-shanghai.aliyuncs.com/stream/v1/tts",
                apiKeyRef = "tts.aliyun.apiKey",
                secondarySecretRef = "tts.aliyun.secret"
            )
        }
    }
}

typealias TTSBackendConfig = TTSConfig
