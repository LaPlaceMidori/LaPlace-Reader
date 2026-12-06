package com.laplacereader.services.ai

import com.laplacereader.core.model.AIProtocol
import com.laplacereader.core.model.AIProviderConfig
import com.laplacereader.services.network.NetworkClientFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.net.URI
import java.util.Locale

sealed class AIModelDiscoveryError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class InvalidBaseURL(raw: String) : AIModelDiscoveryError("无效的 AI 服务地址：“$raw”。")
    class HttpError(val statusCode: Int, val body: String) :
        AIModelDiscoveryError("获取模型列表失败（HTTP $statusCode）：$body")
    data object InvalidResponse : AIModelDiscoveryError("获取模型列表时返回了异常响应。")
    class DecodingError(detail: String) : AIModelDiscoveryError("无法解析模型列表：$detail")
}

/**
 * Discovers live model IDs from OpenAI-compatible (`/models`), Anthropic Claude (`/models`),
 * Google Gemini (`/models`), and Ollama (`/api/tags`) endpoints.
 */
class AIModelDiscoveryService(
    private val clientFactory: NetworkClientFactory = NetworkClientFactory(),
    private val keyRotator: AIKeyRotator = AIKeyRotator()
) {
    suspend fun fetchModels(provider: AIProviderConfig): List<String> = withContext(Dispatchers.IO) {
        val endpointUrl = modelsEndpointUrl(provider.baseURL, provider.protocolType)
            ?: throw AIModelDiscoveryError.InvalidBaseURL(provider.baseURL)

        val apiKey: String? = try {
            keyRotator.selectKey(provider).secret
        } catch (e: Throwable) {
            if (AIKeyRotator.isKeylessLocalProvider(provider)) {
                null
            } else {
                throw e
            }
        }

        val primaryResult = runCatching {
            executeModelsRequest(endpointUrl, provider.protocolType, apiKey)
        }

        if (primaryResult.isSuccess) {
            val models = primaryResult.getOrThrow()
            if (models.isNotEmpty()) return@withContext models
        }

        // Ollama fallback: if `/v1/models` fails or returns empty on an Ollama/local endpoint, try `/api/tags`.
        val ollamaTagsUrl = ollamaTagsEndpointUrl(provider.baseURL)
        if (ollamaTagsUrl != null && AIKeyRotator.isKeylessLocalProvider(provider)) {
            val fallbackResult = runCatching {
                executeModelsRequest(ollamaTagsUrl, AIProtocol.OPENAI, apiKey)
            }
            if (fallbackResult.isSuccess && fallbackResult.getOrThrow().isNotEmpty()) {
                return@withContext fallbackResult.getOrThrow()
            }
        }

        primaryResult.getOrThrow()
    }

    private fun executeModelsRequest(
        url: String,
        protocolType: AIProtocol,
        apiKey: String?
    ): List<String> {
        val builder = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")

        if (!apiKey.isNullOrEmpty()) {
            when (protocolType) {
                AIProtocol.OPENAI -> builder.header("Authorization", "Bearer $apiKey")
                AIProtocol.CLAUDE -> {
                    builder.header("x-api-key", apiKey)
                    builder.header("anthropic-version", ANTHROPIC_VERSION)
                }
                AIProtocol.GEMINI -> builder.header("x-goog-api-key", apiKey)
            }
        } else if (protocolType == AIProtocol.CLAUDE) {
            builder.header("anthropic-version", ANTHROPIC_VERSION)
        }

        val client = clientFactory.makeClient(connectTimeoutSeconds = 20L, readTimeoutSeconds = 20L)
        client.newCall(builder.build()).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw AIModelDiscoveryError.HttpError(response.code, bodyStr)
            }
            return parseModelIds(bodyStr, protocolType)
        }
    }

    companion object {
        private const val ANTHROPIC_VERSION = "2023-06-01"
        private val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }
        private val geminiGenerateSuffixRegex = Regex("""/models/[^/]+(:[A-Za-z]+)?$""", RegexOption.IGNORE_CASE)

        /**
         * Strips trailing endpoint suffixes (`/chat/completions`, `/messages`, `/models`, `/api/tags`, etc.)
         * and trailing slashes so base URLs normalize cleanly.
         */
        fun normalizedBaseUrl(rawBaseUrl: String): String {
            var cleaned = rawBaseUrl.trim()
            val queryIdx = cleaned.indexOf('?')
            if (queryIdx >= 0) cleaned = cleaned.substring(0, queryIdx)
            val fragIdx = cleaned.indexOf('#')
            if (fragIdx >= 0) cleaned = cleaned.substring(0, fragIdx)
            cleaned = cleaned.trimEnd('/')

            val suffixesToStrip = listOf(
                "/chat/completions",
                "/completions",
                "/messages",
                "/responses",
                "/embeddings",
                "/audio/speech",
                "/api/tags",
                "/models"
            )

            var changed = true
            while (changed) {
                changed = false
                val lower = cleaned.lowercase(Locale.ROOT)
                for (suffix in suffixesToStrip) {
                    if (lower.endsWith(suffix)) {
                        cleaned = cleaned.dropLast(suffix.length).trimEnd('/')
                        changed = true
                        break
                    }
                }
            }

            cleaned = geminiGenerateSuffixRegex.replace(cleaned, "").trimEnd('/')
            return cleaned
        }

        /**
         * Computes the exact `/models` endpoint URL for any [AIProtocol] and raw `baseUrl`.
         */
        fun modelsEndpointUrl(baseUrl: String, protocolType: AIProtocol): String? {
            var base = normalizedBaseUrl(baseUrl)
            if (base.isEmpty()) return null
            val parsed = runCatching { URI(base) }.getOrNull() ?: return null
            val scheme = parsed.scheme?.lowercase(Locale.ROOT)
            if ((scheme != "http" && scheme != "https") || parsed.host.isNullOrBlank()) {
                return null
            }
            val path = parsed.path?.trim('/').orEmpty()
            when (protocolType) {
                AIProtocol.OPENAI, AIProtocol.CLAUDE -> {
                    if (path.isEmpty()) base += "/v1"
                }
                AIProtocol.GEMINI -> {
                    if (path.isEmpty()) base += "/v1beta"
                }
            }
            return "$base/models"
        }

        /**
         * Computes the Ollama `/api/tags` endpoint from a base URL (e.g. `http://127.0.0.1:11434/v1` -> `http://127.0.0.1:11434/api/tags`).
         */
        fun ollamaTagsEndpointUrl(baseUrl: String): String? {
            val base = normalizedBaseUrl(baseUrl)
            if (base.isEmpty()) return null
            val parsed = runCatching { URI(base) }.getOrNull() ?: return null
            val scheme = parsed.scheme?.lowercase(Locale.ROOT)
            val host = parsed.host ?: return null
            if (scheme != "http" && scheme != "https") return null
            val portPart = if (parsed.port > 0) ":${parsed.port}" else ""
            return "$scheme://$host$portPart/api/tags"
        }

        /**
         * Parses unique sorted model IDs from OpenAI, Anthropic, Gemini, or Ollama `/api/tags` JSON responses.
         */
        fun parseModelIds(jsonText: String, protocolType: AIProtocol): List<String> {
            val root = runCatching { lenientJson.parseToJsonElement(jsonText) }.getOrElse { e ->
                throw AIModelDiscoveryError.DecodingError(e.message ?: "JSON 解析失败")
            }

            if (root is JsonArray) {
                val ids = root.mapNotNull { elem ->
                    val obj = elem as? JsonObject ?: return@mapNotNull null
                    obj["id"]?.jsonPrimitive?.contentOrNull
                        ?: obj["name"]?.jsonPrimitive?.contentOrNull
                }.filter { it.isNotBlank() }
                return ids.toSet().sorted()
            }

            val obj = root as? JsonObject
                ?: throw AIModelDiscoveryError.DecodingError("顶层 JSON 不是对象或数组。")

            val ids = mutableListOf<String>()
            when (protocolType) {
                AIProtocol.OPENAI, AIProtocol.CLAUDE -> {
                    val dataArr = obj["data"] as? JsonArray
                    val modelsArr = obj["models"] as? JsonArray
                    when {
                        dataArr != null -> {
                            for (item in dataArr) {
                                val id = (item as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull
                                if (!id.isNullOrBlank()) ids.add(id)
                            }
                        }
                        modelsArr != null -> {
                            for (item in modelsArr) {
                                val itemObj = item as? JsonObject ?: continue
                                val id = itemObj["id"]?.jsonPrimitive?.contentOrNull
                                    ?: itemObj["name"]?.jsonPrimitive?.contentOrNull
                                if (!id.isNullOrBlank()) ids.add(id)
                            }
                        }
                    }
                }
                AIProtocol.GEMINI -> {
                    val modelsArr = obj["models"] as? JsonArray
                    if (modelsArr != null) {
                        for (item in modelsArr) {
                            val itemObj = item as? JsonObject ?: continue
                            var name = itemObj["name"]?.jsonPrimitive?.contentOrNull ?: continue
                            if (name.isBlank()) continue
                            if (name.startsWith("models/")) {
                                name = name.removePrefix("models/")
                            }
                            val methods = (itemObj["supportedGenerationMethods"] as? JsonArray)
                                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                            if (!methods.isNullOrEmpty() && !methods.contains("generateContent")) {
                                continue
                            }
                            ids.add(name)
                        }
                    }
                }
            }
            return ids.toSet().sorted()
        }
    }
}
