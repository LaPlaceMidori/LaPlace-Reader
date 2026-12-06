package com.laplacereader.services.tts

import com.laplacereader.core.model.TTSBackendType
import com.laplacereader.core.model.TTSConfig
import com.laplacereader.core.model.TTSVoiceInfo
import com.laplacereader.core.security.InMemorySecretStore
import com.laplacereader.core.security.SecretStore
import com.laplacereader.services.network.NetworkClientFactory
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.roundToInt

/**
 * OpenAI 兼容 `/v1/audio/speech` 在线语音合成后端。
 *
 * 与 macOS `OpenAITTSBackend.swift` 保持完全一致：
 * - 直接向接口传递真实数值型 `speed`（钳制到 `[0.25, 4.0]`）和 `response_format = "mp3"`。
 * - 允许本地回环地址（`localhost` / `127.0.0.1` / `::1`）在无 API Key 情况下直接请求。
 */
class OpenAITTSBackend(
    private val clientFactory: NetworkClientFactory = NetworkClientFactory(),
    private val secretStore: SecretStore = InMemorySecretStore()
) : OnlineTTSBackend {

    override val engineKind: TTSBackendType = TTSBackendType.OPENAI

    override suspend fun synthesize(
        text: String,
        config: TTSConfig,
        rate: Double,
        pitch: Double
    ): ByteArray {
        val apiKey = secretStore.getString(config.effectiveApiKeyRef)?.trim().orEmpty()
        val endpointString = config.endpointURL.trim().ifEmpty { DEFAULT_ENDPOINT }
        val httpUrl = endpointString.toHttpUrlOrNull()
            ?: throw OnlineTTSError.InvalidEndpoint(endpointString)

        val host = httpUrl.host.lowercase(Locale.ROOT)
        val isLocal = host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]"
        if (apiKey.isEmpty() && !isLocal) {
            throw OnlineTTSError.MissingConfiguration("尚未配置 OpenAI TTS 的 API Key。")
        }

        val bodyJson = buildRequestBodyJson(
            text = text,
            voice = config.voiceId,
            model = config.model,
            rate = rate,
            instructions = config.instructions
        )

        val builder = Request.Builder()
            .url(httpUrl)
            .post(bodyJson.toByteArray(StandardCharsets.UTF_8).toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
        if (apiKey.isNotEmpty()) {
            builder.header("Authorization", "Bearer $apiKey")
        }

        val client = clientFactory.makeClient(
            connectTimeoutSeconds = 15L,
            readTimeoutSeconds = 15L,
            writeTimeoutSeconds = 15L
        )
        val response = client.executeBytesCancellable(builder.build())
        if (response.code != 200) {
            val errText = response.bodyBytes.toString(StandardCharsets.UTF_8)
            throw OnlineTTSError.HttpError(response.code, errText)
        }
        if (response.bodyBytes.isEmpty()) {
            throw OnlineTTSError.EmptyAudioData
        }
        return response.bodyBytes
    }

    override suspend fun fetchVoices(config: TTSConfig): List<TTSVoiceInfo> = builtinVoices

    companion object {
        const val DEFAULT_ENDPOINT = "https://api.openai.com/v1/audio/speech"
        const val DEFAULT_MODEL = "gpt-4o-mini-tts"
        const val DEFAULT_VOICE = "alloy"

        private val JSON_MEDIA_TYPE = "application/json".toMediaType()

        val builtinVoices: List<TTSVoiceInfo> = listOf(
            TTSVoiceInfo(id = "alloy", name = "Alloy", languageCode = "en-US", engine = TTSBackendType.OPENAI),
            TTSVoiceInfo(id = "ash", name = "Ash", languageCode = "en-US", engine = TTSBackendType.OPENAI),
            TTSVoiceInfo(id = "ballad", name = "Ballad", languageCode = "en-US", engine = TTSBackendType.OPENAI),
            TTSVoiceInfo(id = "coral", name = "Coral", languageCode = "en-US", engine = TTSBackendType.OPENAI),
            TTSVoiceInfo(id = "echo", name = "Echo", languageCode = "en-US", engine = TTSBackendType.OPENAI),
            TTSVoiceInfo(id = "fable", name = "Fable", languageCode = "en-US", engine = TTSBackendType.OPENAI),
            TTSVoiceInfo(id = "nova", name = "Nova", languageCode = "en-US", engine = TTSBackendType.OPENAI),
            TTSVoiceInfo(id = "onyx", name = "Onyx", languageCode = "en-US", engine = TTSBackendType.OPENAI),
            TTSVoiceInfo(id = "sage", name = "Sage", languageCode = "en-US", engine = TTSBackendType.OPENAI),
            TTSVoiceInfo(id = "shimmer", name = "Shimmer", languageCode = "en-US", engine = TTSBackendType.OPENAI),
            TTSVoiceInfo(id = "verse", name = "Verse", languageCode = "en-US", engine = TTSBackendType.OPENAI)
        )

        /**
         * 构建 OpenAI `/v1/audio/speech` 的结构化 [JsonObject] 请求体，`speed` 严格钳制在 `[0.25, 4.0]`。
         */
        fun buildRequestBody(
            text: String,
            voice: String,
            model: String,
            rate: Double,
            instructions: String = ""
        ): JsonObject {
            val clampedSpeed = rate.coerceIn(0.25, 4.0)
            val roundedSpeed = (clampedSpeed * 100.0).roundToInt() / 100.0
            val resolvedVoice = voice.trim().ifEmpty { DEFAULT_VOICE }
            val resolvedModel = model.trim().ifEmpty { DEFAULT_MODEL }
            val trimmedInstructions = instructions.trim()

            return buildJsonObject {
                put("model", resolvedModel)
                put("voice", resolvedVoice)
                put("input", text)
                put("speed", roundedSpeed)
                put("response_format", "mp3")
                if (trimmedInstructions.isNotEmpty()) {
                    put("instructions", trimmedInstructions)
                }
            }
        }

        /**
         * 构建序列化后的 OpenAI `/v1/audio/speech` JSON 字符串请求体。
         */
        fun buildRequestBodyJson(
            text: String,
            voice: String,
            model: String,
            rate: Double,
            instructions: String = ""
        ): String = buildRequestBody(
            text = text,
            voice = voice,
            model = model,
            rate = rate,
            instructions = instructions
        ).toString()
    }
}
