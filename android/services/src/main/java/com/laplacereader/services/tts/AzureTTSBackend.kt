package com.laplacereader.services.tts

import com.laplacereader.core.model.TTSBackendType
import com.laplacereader.core.model.TTSConfig
import com.laplacereader.core.model.TTSVoiceInfo
import com.laplacereader.core.security.InMemorySecretStore
import com.laplacereader.core.security.SecretStore
import com.laplacereader.services.network.NetworkClientFactory
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 微软 Azure 认知服务语音 (Speech TTS) 在线合成后端。
 *
 * 与 macOS `AzureTTSBackend.swift` 保持完全一致：
 * - 严格转义 SSML XML 特殊字符（`&`, `<`, `>`, `"`, `'`）并剔除非法的 XML 1.0 控制字符，
 *   彻底杜绝原文包含标点/标签时导致的 HTTP 400 合成失败。
 * - 使用 `audio-24khz-48kbitrate-mono-mp3` 输出格式并通过 [NetworkClientFactory] 发起请求。
 */
class AzureTTSBackend(
    private val clientFactory: NetworkClientFactory = NetworkClientFactory(),
    private val secretStore: SecretStore = InMemorySecretStore()
) : OnlineTTSBackend {

    override val engineKind: TTSBackendType = TTSBackendType.AZURE

    override suspend fun synthesize(
        text: String,
        config: TTSConfig,
        rate: Double,
        pitch: Double
    ): ByteArray {
        val key = secretStore.getString(config.effectiveApiKeyRef)?.trim().orEmpty()
        val region = config.region.trim()
        val customEndpoint = config.endpointURL.trim()

        if (key.isEmpty()) {
            throw OnlineTTSError.MissingConfiguration("缺少微软 Azure 语音订阅密钥。")
        }
        if (region.isEmpty() && customEndpoint.isEmpty()) {
            throw OnlineTTSError.MissingConfiguration("缺少微软 Azure 语音区域（例如 eastasia、eastus）。")
        }

        val endpoint = customEndpoint.ifEmpty {
            "https://$region.tts.speech.microsoft.com/cognitiveservices/v1"
        }
        val httpUrl = endpoint.toHttpUrlOrNull()
            ?: throw OnlineTTSError.InvalidEndpoint(endpoint)

        val ssml = buildSsml(
            text = text,
            voice = config.voiceId,
            rate = rate,
            pitch = pitch
        )

        val request = Request.Builder()
            .url(httpUrl)
            .post(ssml.toByteArray(StandardCharsets.UTF_8).toRequestBody(SSML_MEDIA_TYPE))
            .header("Ocp-Apim-Subscription-Key", key)
            .header("Content-Type", "application/ssml+xml")
            .header("X-Microsoft-OutputFormat", OUTPUT_FORMAT)
            .header("User-Agent", "LaPlaceReader")
            .build()

        val client = clientFactory.makeClient(
            connectTimeoutSeconds = 15L,
            readTimeoutSeconds = 15L,
            writeTimeoutSeconds = 15L
        )
        val response = client.executeBytesCancellable(request)
        if (response.code != 200) {
            val errText = response.bodyBytes.toString(StandardCharsets.UTF_8)
            throw OnlineTTSError.HttpError(response.code, errText)
        }
        if (response.bodyBytes.isEmpty()) {
            throw OnlineTTSError.EmptyAudioData
        }
        return response.bodyBytes
    }

    override suspend fun fetchVoices(config: TTSConfig): List<TTSVoiceInfo> {
        val key = secretStore.getString(config.effectiveApiKeyRef)?.trim().orEmpty()
        val region = config.region.trim()
        val customEndpoint = config.endpointURL.trim()
        if (key.isEmpty() || (region.isEmpty() && customEndpoint.isEmpty())) {
            return fallbackVoices
        }

        val endpoint = if (customEndpoint.isNotEmpty()) {
            if (customEndpoint.endsWith("/v1")) {
                customEndpoint.removeSuffix("/v1") + "/voices/list"
            } else {
                customEndpoint
            }
        } else {
            "https://$region.tts.speech.microsoft.com/cognitiveservices/voices/list"
        }

        val httpUrl = endpoint.toHttpUrlOrNull() ?: return fallbackVoices
        val request = Request.Builder()
            .url(httpUrl)
            .get()
            .header("Ocp-Apim-Subscription-Key", key)
            .header("User-Agent", "LaPlaceReader")
            .build()

        val client = clientFactory.makeClient(
            connectTimeoutSeconds = 15L,
            readTimeoutSeconds = 15L,
            writeTimeoutSeconds = 15L
        )
        val response = try {
            client.executeBytesCancellable(request)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return fallbackVoices
        }
        if (response.code != 200 || response.bodyBytes.isEmpty()) {
            return fallbackVoices
        }

        val jsonText = response.bodyBytes.toString(StandardCharsets.UTF_8)
        val parsed = parseVoicesJson(jsonText)
        return parsed.ifEmpty { fallbackVoices }
    }

    companion object {
        const val DEFAULT_VOICE = "zh-CN-XiaoxiaoNeural"
        const val DEFAULT_REGION = "eastasia"
        const val OUTPUT_FORMAT = "audio-24khz-48kbitrate-mono-mp3"

        private val SSML_MEDIA_TYPE = "application/ssml+xml".toMediaType()
        private val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }

        val fallbackVoices: List<TTSVoiceInfo> = listOf(
            TTSVoiceInfo(id = "zh-CN-XiaoxiaoNeural", name = "晓晓（普通话女声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.AZURE, quality = "神经网络"),
            TTSVoiceInfo(id = "zh-CN-YunxiNeural", name = "云希（普通话男声）", languageCode = "zh-CN", gender = "男声", engine = TTSBackendType.AZURE, quality = "神经网络"),
            TTSVoiceInfo(id = "zh-CN-YunyangNeural", name = "云扬（普通话男声）", languageCode = "zh-CN", gender = "男声", engine = TTSBackendType.AZURE, quality = "神经网络"),
            TTSVoiceInfo(id = "zh-CN-XiaoyiNeural", name = "晓伊（普通话女声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.AZURE, quality = "神经网络"),
            TTSVoiceInfo(id = "zh-TW-HsiaoChenNeural", name = "晓臻（台湾女声）", languageCode = "zh-TW", gender = "女声", engine = TTSBackendType.AZURE, quality = "神经网络"),
            TTSVoiceInfo(id = "en-US-JennyNeural", name = "Jenny（美式英语女声）", languageCode = "en-US", gender = "女声", engine = TTSBackendType.AZURE, quality = "神经网络"),
            TTSVoiceInfo(id = "en-US-GuyNeural", name = "Guy（美式英语男声）", languageCode = "en-US", gender = "男声", engine = TTSBackendType.AZURE, quality = "神经网络"),
            TTSVoiceInfo(id = "en-US-AriaNeural", name = "Aria（美式英语女声）", languageCode = "en-US", gender = "女声", engine = TTSBackendType.AZURE, quality = "神经网络"),
            TTSVoiceInfo(id = "en-GB-SoniaNeural", name = "Sonia（英式英语女声）", languageCode = "en-GB", gender = "女声", engine = TTSBackendType.AZURE, quality = "神经网络"),
            TTSVoiceInfo(id = "ja-JP-NanamiNeural", name = "七海（日语女声）", languageCode = "ja-JP", gender = "女声", engine = TTSBackendType.AZURE, quality = "神经网络")
        )

        /**
         * 严格转义 XML 特殊实体（`&`, `<`, `>`, `"`, `'`）并过滤非法 XML 1.0 控制字符。
         */
        fun escapeXml(input: String): String {
            val sb = StringBuilder(input.length + 16)
            var index = 0
            while (index < input.length) {
                val cp = input.codePointAt(index)
                val charCount = Character.charCount(cp)
                when (cp) {
                    '&'.code -> sb.append("&amp;")
                    '<'.code -> sb.append("&lt;")
                    '>'.code -> sb.append("&gt;")
                    '"'.code -> sb.append("&quot;")
                    '\''.code -> sb.append("&apos;")
                    else -> {
                        val isValidXml10 = cp == 0x09 ||
                            cp == 0x0A ||
                            cp == 0x0D ||
                            (cp in 0x20..0xD7FF) ||
                            (cp in 0xE000..0xFFFD) ||
                            (cp in 0x10000..0x10FFFF)
                        if (isValidXml10) {
                            sb.appendCodePoint(cp)
                        }
                    }
                }
                index += charCount
            }
            return sb.toString()
        }

        /**
         * 从 Azure 语音短名（如 `zh-CN-XiaoxiaoNeural`）推导 BCP-47 语言区域代码（`zh-CN`）。
         */
        fun inferLocale(voice: String): String {
            val parts = voice.trim().split('-').filter { it.isNotEmpty() }
            return if (parts.size >= 2) {
                "${parts[0]}-${parts[1]}"
            } else {
                "en-US"
            }
        }

        /**
         * 构建符合 XML 1.0 规范且严格转义的 Azure SSML 请求体。
         */
        fun buildSsml(
            text: String,
            voice: String,
            rate: Double,
            pitch: Double
        ): String {
            val resolvedVoice = voice.trim().ifEmpty { DEFAULT_VOICE }
            val locale = inferLocale(resolvedVoice)

            val ratePercent = ((rate.coerceIn(0.25, 3.0) - 1.0) * 100.0).roundToInt()
            val rateStr = if (ratePercent >= 0) "+$ratePercent%" else "$ratePercent%"

            val pitchPercent = ((pitch.coerceIn(0.5, 2.0) - 1.0) * 50.0).roundToInt()
            val pitchStr = if (pitchPercent >= 0) "+$pitchPercent%" else "$pitchPercent%"

            val escapedText = escapeXml(text)
            val escapedVoice = escapeXml(resolvedVoice)
            val escapedLocale = escapeXml(locale)

            return buildString {
                append("<speak version='1.0' xml:lang='").append(escapedLocale).append("'>\n")
                append("  <voice xml:lang='").append(escapedLocale).append("' name='").append(escapedVoice).append("'>\n")
                append("    <prosody rate='").append(rateStr).append("' pitch='").append(pitchStr).append("'>")
                append(escapedText)
                append("</prosody>\n")
                append("  </voice>\n")
                append("</speak>")
            }
        }

        internal fun parseVoicesJson(jsonText: String): List<TTSVoiceInfo> {
            val root = runCatching { lenientJson.parseToJsonElement(jsonText) }.getOrNull() as? JsonArray
                ?: return emptyList()

            return root.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val shortName = obj["ShortName"]?.jsonPrimitive?.contentOrNull?.trim()
                    ?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val localName = obj["LocalName"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: obj["DisplayName"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: shortName
                val locale = obj["Locale"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: inferLocale(shortName)
                val gender = localizeGender(obj["Gender"]?.jsonPrimitive?.contentOrNull)
                val quality = localizeVoiceType(obj["VoiceType"]?.jsonPrimitive?.contentOrNull)
                TTSVoiceInfo(
                    id = shortName,
                    name = localName,
                    languageCode = locale,
                    gender = gender,
                    engine = TTSBackendType.AZURE,
                    quality = quality
                )
            }
        }

        private fun localizeGender(raw: String?): String? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "female" -> "女声"
            "male" -> "男声"
            "neutral" -> "中性"
            null, "" -> null
            else -> raw.trim()
        }

        private fun localizeVoiceType(raw: String?): String? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "neural" -> "神经网络"
            "neuralhd" -> "高清神经网络"
            "standard" -> "标准"
            null, "" -> null
            else -> raw.trim()
        }
    }
}
