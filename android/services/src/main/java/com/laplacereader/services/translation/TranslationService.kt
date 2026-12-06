package com.laplacereader.services.translation

import com.laplacereader.core.model.AIMessageRole
import com.laplacereader.core.model.AIProviderConfig
import com.laplacereader.core.model.BuiltInPromptKind
import com.laplacereader.core.model.TranslationConfig
import com.laplacereader.core.model.TranslationLanguage
import com.laplacereader.core.model.TranslationServiceType
import com.laplacereader.core.security.InMemorySecretStore
import com.laplacereader.core.security.SecretStore
import com.laplacereader.engine.model.BookChapter
import com.laplacereader.services.ai.AIProtocolClient
import com.laplacereader.services.ai.AIProtocolStreamEvent
import com.laplacereader.services.ai.AIWireMessage
import com.laplacereader.services.network.NetworkClientFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale

sealed class TranslationError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    data object EmptyInput : TranslationError("待翻译的文本不能为空。")
    class MissingConfiguration(detail: String) : TranslationError("翻译服务配置缺失：$detail")
    class InvalidEndpoint(raw: String) : TranslationError("无效的翻译接口地址：“$raw”。")
    class HttpError(val statusCode: Int, val body: String) :
        TranslationError("翻译接口请求失败（HTTP $statusCode）：$body")
    class UnexpectedResponse(detail: String) : TranslationError("翻译服务返回异常：$detail")
    class NativeLookupUnavailable(detail: String) : TranslationError(detail)
}

/**
 * Configuration for non-AI translation backends (DeepL, Google Cloud Translate v2, Microsoft Azure Translator v3).
 */
@Serializable
data class TranslationBackendConfig(
    val provider: TranslationServiceType,
    val endpointUrl: String = "",
    val region: String = "",
    val apiKeyRef: String = TranslationConfig.apiKeyRef(provider)
) {
    companion object {
        fun defaultConfig(provider: TranslationServiceType): TranslationBackendConfig = when (provider) {
            TranslationServiceType.DEEPL -> TranslationBackendConfig(
                provider = TranslationServiceType.DEEPL,
                endpointUrl = "https://api-free.deepl.com/v2/translate",
                apiKeyRef = TranslationConfig.apiKeyRef(TranslationServiceType.DEEPL)
            )
            TranslationServiceType.GOOGLE -> TranslationBackendConfig(
                provider = TranslationServiceType.GOOGLE,
                endpointUrl = "https://translation.googleapis.com/language/translate/v2",
                apiKeyRef = TranslationConfig.apiKeyRef(TranslationServiceType.GOOGLE)
            )
            TranslationServiceType.AZURE -> TranslationBackendConfig(
                provider = TranslationServiceType.AZURE,
                endpointUrl = "https://api.cognitive.microsofttranslator.com/translate",
                region = "global",
                apiKeyRef = TranslationConfig.apiKeyRef(TranslationServiceType.AZURE)
            )
            TranslationServiceType.AI, TranslationServiceType.SYSTEM_DICTIONARY ->
                TranslationBackendConfig(provider = provider)
        }

        fun fromTranslationConfig(
            provider: TranslationServiceType,
            config: TranslationConfig
        ): TranslationBackendConfig = when (provider) {
            TranslationServiceType.DEEPL -> defaultConfig(provider).copy(
                endpointUrl = config.deeplEndpointURL.ifBlank { "https://api-free.deepl.com/v2/translate" }
            )
            TranslationServiceType.AZURE -> defaultConfig(provider).copy(
                region = config.azureRegion.ifBlank { "global" }
            )
            else -> defaultConfig(provider)
        }
    }
}

/**
 * Bounded thread-safe in-memory LRU cache for translations to avoid redundant network traffic.
 */
class TranslationLRUCache(capacity: Int = 512) {
    private val maxCapacity = capacity.coerceAtLeast(1)
    private val mutex = Mutex()
    private val entries = LinkedHashMap<String, String>(32, 0.75f, true)

    suspend fun get(key: String): String? = mutex.withLock { entries[key] }

    suspend fun put(key: String, value: String) = mutex.withLock {
        entries[key] = value
        while (entries.size > maxCapacity) {
            val eldestKey = entries.keys.firstOrNull() ?: break
            entries.remove(eldestKey)
        }
    }

    suspend fun clear() = mutex.withLock { entries.clear() }

    suspend fun count(): Int = mutex.withLock { entries.size }
}

/**
 * Multi-provider Translation Service with bounded LRU cache supporting:
 * - **AI Translate** (`AIProviderConfig`: OpenAI / Claude / Gemini / Custom AI — streaming & real error propagation)
 * - **DeepL** (modern `ZH-HANS` / `ZH-HANT` / `EN-US` / `PT-BR` target codes)
 * - **Google Cloud Translate v2** (POST JSON body with `X-Goog-Api-Key` header — never leaks key in URL!)
 * - **Microsoft Azure Translator v3.0**
 * - **Batched full-chapter bilingual translation** producing block-index maps for `ChapterDocumentBuilder`.
 */
class TranslationService(
    private val clientFactory: NetworkClientFactory = NetworkClientFactory(),
    private val aiClient: AIProtocolClient = AIProtocolClient(clientFactory),
    private val secretStore: SecretStore = InMemorySecretStore(),
    cacheCapacity: Int = 512,
    private val dictionaryLookupHandler: ((String) -> String?)? = null
) {
    val cache: TranslationLRUCache = TranslationLRUCache(cacheCapacity)

    /**
     * Translates a single text excerpt once and caches the result in the bounded LRU cache.
     */
    suspend fun translate(
        text: String,
        from: TranslationLanguage,
        to: TranslationLanguage,
        provider: TranslationServiceType,
        contextText: String? = null,
        isFullText: Boolean = false,
        backendConfig: TranslationBackendConfig? = null,
        aiProvider: AIProviderConfig? = null,
        customPromptTemplate: String? = null,
        bypassCache: Boolean = false
    ): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) throw TranslationError.EmptyInput

        val cacheKey = makeCacheKey(
            provider = provider,
            from = from,
            to = to,
            isFullText = isFullText,
            contextText = if (isFullText) null else contextText,
            text = trimmed,
            modelId = aiProvider?.model
        )
        if (!bypassCache) {
            cache.get(cacheKey)?.let { return it }
        }

        val translated = when (provider) {
            TranslationServiceType.AI -> {
                val resolvedAi = aiProvider
                    ?: throw TranslationError.MissingConfiguration("未为 AI 翻译选择有效的 AI 服务商。")
                translateWithAI(
                    text = trimmed,
                    from = from,
                    to = to,
                    contextText = contextText,
                    isFullText = isFullText,
                    aiProvider = resolvedAi,
                    customPromptTemplate = customPromptTemplate
                )
            }
            TranslationServiceType.DEEPL -> {
                val cfg = backendConfig ?: TranslationBackendConfig.defaultConfig(TranslationServiceType.DEEPL)
                translateWithDeepL(trimmed, from, to, cfg)
            }
            TranslationServiceType.GOOGLE -> {
                val cfg = backendConfig ?: TranslationBackendConfig.defaultConfig(TranslationServiceType.GOOGLE)
                translateWithGoogle(trimmed, from, to, cfg)
            }
            TranslationServiceType.AZURE -> {
                val cfg = backendConfig ?: TranslationBackendConfig.defaultConfig(TranslationServiceType.AZURE)
                translateWithAzure(trimmed, from, to, cfg)
            }
            TranslationServiceType.SYSTEM_DICTIONARY -> {
                val customResult = dictionaryLookupHandler?.invoke(trimmed)?.trim()
                if (!customResult.isNullOrEmpty()) {
                    customResult
                } else {
                    throw TranslationError.NativeLookupUnavailable(
                        "Android 设备未内置离线系统词典接口，请改用 AI、DeepL、谷歌或微软 Azure 翻译。"
                    )
                }
            }
        }

        cache.put(cacheKey, translated)
        return translated
    }

    /**
     * Streams translation output progressively (true token streaming for AI; single emit for REST providers).
     */
    fun translateStream(
        text: String,
        from: TranslationLanguage,
        to: TranslationLanguage,
        provider: TranslationServiceType,
        contextText: String? = null,
        isFullText: Boolean = false,
        backendConfig: TranslationBackendConfig? = null,
        aiProvider: AIProviderConfig? = null,
        customPromptTemplate: String? = null
    ): Flow<String> = flow {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) throw TranslationError.EmptyInput

        val cacheKey = makeCacheKey(
            provider = provider,
            from = from,
            to = to,
            isFullText = isFullText,
            contextText = if (isFullText) null else contextText,
            text = trimmed,
            modelId = aiProvider?.model
        )
        cache.get(cacheKey)?.let { cached ->
            emit(cached)
            return@flow
        }

        if (provider == TranslationServiceType.AI) {
            val resolvedAi = aiProvider
                ?: throw TranslationError.MissingConfiguration("未为 AI 翻译选择有效的 AI 服务商。")
            val prompt = renderAiPrompt(
                text = trimmed,
                from = from,
                to = to,
                contextText = contextText,
                isFullText = isFullText,
                customTemplate = customPromptTemplate
            )
            val accumulated = StringBuilder()
            aiClient.streamChat(
                provider = resolvedAi,
                messages = listOf(AIWireMessage(role = AIMessageRole.USER, content = prompt)),
                tools = emptyList()
            ).collect { event ->
                currentCoroutineContext().ensureActive()
                if (event is AIProtocolStreamEvent.TextDelta) {
                    accumulated.append(event.delta)
                    emit(accumulated.toString())
                }
            }
            val finalOutput = accumulated.toString().trim()
            if (finalOutput.isEmpty()) {
                throw TranslationError.UnexpectedResponse("AI 服务返回了空译文。")
            }
            cache.put(cacheKey, finalOutput)
        } else {
            val result = translate(
                text = trimmed,
                from = from,
                to = to,
                provider = provider,
                contextText = contextText,
                isFullText = isFullText,
                backendConfig = backendConfig,
                aiProvider = aiProvider,
                customPromptTemplate = customPromptTemplate
            )
            emit(result)
        }
    }

    /**
     * Streams batched full-chapter bilingual translations, emitting updated `Map<blockIndex, translatedText>`
     * snapshots progressively as paragraphs finish translating.
     */
    fun translateChapter(
        chapter: BookChapter,
        from: TranslationLanguage,
        to: TranslationLanguage,
        provider: TranslationServiceType,
        backendConfig: TranslationBackendConfig? = null,
        aiProvider: AIProviderConfig? = null,
        customPromptTemplate: String? = null,
        batchSize: Int = 3
    ): Flow<Map<Int, String>> = flow {
        val translatableBlocks = chapter.blocks.mapIndexedNotNull { idx, block ->
            val text = block.plainText.trim()
            if (block.isTranslatable && text.isNotEmpty()) idx to text else null
        }
        if (translatableBlocks.isEmpty()) {
            emit(emptyMap())
            return@flow
        }

        val results = linkedMapOf<Int, String>()
        val safeBatch = batchSize.coerceIn(1, 6)
        val semaphore = Semaphore(safeBatch)

        // Process in ordered chunks so UI receives top-to-bottom progressive updates while parallelizing within each batch
        for (chunk in translatableBlocks.chunked(safeBatch)) {
            currentCoroutineContext().ensureActive()
            val batchPairs = coroutineScope {
                chunk.map { (blockIdx, blockText) ->
                    async {
                        semaphore.withPermit {
                            val translated = translate(
                                text = blockText,
                                from = from,
                                to = to,
                                provider = provider,
                                contextText = null,
                                isFullText = true,
                                backendConfig = backendConfig,
                                aiProvider = aiProvider,
                                customPromptTemplate = customPromptTemplate
                            )
                            blockIdx to translated
                        }
                    }
                }.awaitAll()
            }
            for ((idx, translated) in batchPairs) {
                results[idx] = translated
            }
            emit(results.toMap())
        }
    }.flowOn(Dispatchers.IO)

    // MARK: - Provider Implementations

    private suspend fun translateWithAI(
        text: String,
        from: TranslationLanguage,
        to: TranslationLanguage,
        contextText: String?,
        isFullText: Boolean,
        aiProvider: AIProviderConfig,
        customPromptTemplate: String?
    ): String {
        val prompt = renderAiPrompt(
            text = text,
            from = from,
            to = to,
            contextText = contextText,
            isFullText = isFullText,
            customTemplate = customPromptTemplate
        )
        val accumulated = StringBuilder()
        aiClient.streamChat(
            provider = aiProvider,
            messages = listOf(AIWireMessage(role = AIMessageRole.USER, content = prompt)),
            tools = emptyList()
        ).collect { event ->
            currentCoroutineContext().ensureActive()
            if (event is AIProtocolStreamEvent.TextDelta) {
                accumulated.append(event.delta)
            }
        }
        val cleaned = accumulated.toString().trim()
        if (cleaned.isEmpty()) {
            throw TranslationError.UnexpectedResponse("AI 服务返回了空译文。")
        }
        return cleaned
    }

    private suspend fun translateWithDeepL(
        text: String,
        from: TranslationLanguage,
        to: TranslationLanguage,
        config: TranslationBackendConfig
    ): String {
        val apiKey = secretStore.getString(config.apiKeyRef)?.trim().orEmpty()
        if (apiKey.isEmpty()) {
            throw TranslationError.MissingConfiguration("尚未配置 DeepL 的 API Key。")
        }
        val endpoint = config.endpointUrl.trim().ifEmpty { "https://api-free.deepl.com/v2/translate" }
        val request = buildDeepLRequest(text, from, to, apiKey, endpoint)

        return executeJsonRequest(request, "DeepL") { bodyStr ->
            val obj = runCatching { TranslationJson.parseToJsonElement(bodyStr) as? JsonObject }.getOrNull()
            val translations = obj?.get("translations") as? JsonArray
            val first = (translations?.firstOrNull() as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
            first ?: throw TranslationError.UnexpectedResponse("DeepL 响应中缺少 translations[0].text 字段。")
        }
    }

    private suspend fun translateWithGoogle(
        text: String,
        from: TranslationLanguage,
        to: TranslationLanguage,
        config: TranslationBackendConfig
    ): String {
        val apiKey = secretStore.getString(config.apiKeyRef)?.trim().orEmpty()
        if (apiKey.isEmpty()) {
            throw TranslationError.MissingConfiguration("尚未配置谷歌翻译的 API Key。")
        }
        val endpoint = config.endpointUrl.trim().ifEmpty { "https://translation.googleapis.com/language/translate/v2" }
        val request = buildGoogleTranslateRequest(text, from, to, apiKey, endpoint)

        return executeJsonRequest(request, "谷歌翻译") { bodyStr ->
            val obj = runCatching { TranslationJson.parseToJsonElement(bodyStr) as? JsonObject }.getOrNull()
            val dataObj = obj?.get("data") as? JsonObject
            val translations = dataObj?.get("translations") as? JsonArray
            val translated = (translations?.firstOrNull() as? JsonObject)
                ?.get("translatedText")?.jsonPrimitive?.contentOrNull
            translated ?: throw TranslationError.UnexpectedResponse("谷歌翻译响应中缺少 data.translations[0].translatedText 字段。")
        }
    }

    private suspend fun translateWithAzure(
        text: String,
        from: TranslationLanguage,
        to: TranslationLanguage,
        config: TranslationBackendConfig
    ): String {
        val apiKey = secretStore.getString(config.apiKeyRef)?.trim().orEmpty()
        if (apiKey.isEmpty()) {
            throw TranslationError.MissingConfiguration("尚未配置微软 Azure 翻译订阅密钥。")
        }
        val baseEndpoint = config.endpointUrl.trim().ifEmpty { "https://api.cognitive.microsofttranslator.com/translate" }
        val request = buildAzureTranslateRequest(text, from, to, apiKey, config.region, baseEndpoint)

        return executeJsonRequest(request, "微软 Azure 翻译") { bodyStr ->
            val arr = runCatching { TranslationJson.parseToJsonElement(bodyStr) as? JsonArray }.getOrNull()
            val firstObj = arr?.firstOrNull() as? JsonObject
            val translations = firstObj?.get("translations") as? JsonArray
            val translated = (translations?.firstOrNull() as? JsonObject)
                ?.get("text")?.jsonPrimitive?.contentOrNull
            translated ?: throw TranslationError.UnexpectedResponse("微软 Azure 翻译响应中缺少 translations 数组。")
        }
    }

    private suspend fun executeJsonRequest(
        request: Request,
        providerLabel: String,
        parseBody: (String) -> String
    ): String = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val client = clientFactory.makeClient(connectTimeoutSeconds = 20L, readTimeoutSeconds = 20L)
        client.newCall(request).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw TranslationError.HttpError(response.code, bodyStr)
            }
            parseBody(bodyStr)
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val TranslationJson = Json { ignoreUnknownKeys = true; isLenient = true }

        /**
         * Maps [TranslationLanguage] to modern DeepL API v2 language codes (`ZH-HANS`, `ZH-HANT`, `EN-US`, `PT-BR`).
         */
        fun deepLLanguageCode(lang: TranslationLanguage, isTarget: Boolean): String = when (lang) {
            TranslationLanguage.AUTO -> ""
            TranslationLanguage.SIMPLIFIED_CHINESE -> if (isTarget) "ZH-HANS" else "ZH"
            TranslationLanguage.TRADITIONAL_CHINESE -> if (isTarget) "ZH-HANT" else "ZH"
            TranslationLanguage.ENGLISH -> if (isTarget) "EN-US" else "EN"
            TranslationLanguage.PORTUGUESE -> if (isTarget) "PT-BR" else "PT"
            TranslationLanguage.NORWEGIAN -> "NB"
            else -> lang.code.uppercase(Locale.ROOT)
        }

        fun googleLanguageCode(lang: TranslationLanguage): String = when (lang) {
            TranslationLanguage.AUTO -> ""
            TranslationLanguage.SIMPLIFIED_CHINESE -> "zh-CN"
            TranslationLanguage.TRADITIONAL_CHINESE -> "zh-TW"
            TranslationLanguage.NORWEGIAN -> "no"
            else -> lang.code
        }

        fun azureLanguageCode(lang: TranslationLanguage): String = when (lang) {
            TranslationLanguage.AUTO -> ""
            TranslationLanguage.SIMPLIFIED_CHINESE -> "zh-Hans"
            TranslationLanguage.TRADITIONAL_CHINESE -> "zh-Hant"
            else -> lang.code
        }

        /**
         * Builds a secure Google Cloud Translate v2 POST request with API key strictly in `X-Goog-Api-Key` header.
         */
        fun buildGoogleTranslateRequest(
            text: String,
            from: TranslationLanguage,
            to: TranslationLanguage,
            apiKey: String,
            endpointUrl: String = "https://translation.googleapis.com/language/translate/v2"
        ): Request {
            val parsedUrl = endpointUrl.toHttpUrlOrNull()
                ?: throw TranslationError.InvalidEndpoint(endpointUrl)
            val payload = buildJsonObject {
                put("q", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(text)) })
                put("target", googleLanguageCode(to))
                put("format", "text")
                if (from != TranslationLanguage.AUTO) {
                    put("source", googleLanguageCode(from))
                }
            }
            return Request.Builder()
                .url(parsedUrl)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("X-Goog-Api-Key", apiKey)
                .build()
        }

        fun buildDeepLRequest(
            text: String,
            from: TranslationLanguage,
            to: TranslationLanguage,
            apiKey: String,
            endpointUrl: String = "https://api-free.deepl.com/v2/translate"
        ): Request {
            val parsedUrl = endpointUrl.toHttpUrlOrNull()
                ?: throw TranslationError.InvalidEndpoint(endpointUrl)
            val payload = buildJsonObject {
                put("text", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(text)) })
                put("target_lang", deepLLanguageCode(to, isTarget = true))
                if (from != TranslationLanguage.AUTO) {
                    put("source_lang", deepLLanguageCode(from, isTarget = false))
                }
            }
            return Request.Builder()
                .url(parsedUrl)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Authorization", "DeepL-Auth-Key $apiKey")
                .build()
        }

        fun buildAzureTranslateRequest(
            text: String,
            from: TranslationLanguage,
            to: TranslationLanguage,
            apiKey: String,
            region: String = "global",
            endpointUrl: String = "https://api.cognitive.microsofttranslator.com/translate"
        ): Request {
            val baseUrl = endpointUrl.toHttpUrlOrNull()
                ?: throw TranslationError.InvalidEndpoint(endpointUrl)
            val urlBuilder = baseUrl.newBuilder()
                .setQueryParameter("api-version", "3.0")
                .setQueryParameter("to", azureLanguageCode(to))
            if (from != TranslationLanguage.AUTO) {
                urlBuilder.setQueryParameter("from", azureLanguageCode(from))
            }
            val payload = buildJsonArray {
                add(buildJsonObject { put("Text", text) })
            }
            val reqBuilder = Request.Builder()
                .url(urlBuilder.build())
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Ocp-Apim-Subscription-Key", apiKey)
            val trimmedRegion = region.trim()
            if (trimmedRegion.isNotEmpty() && !trimmedRegion.equals("global", ignoreCase = true)) {
                reqBuilder.header("Ocp-Apim-Subscription-Region", trimmedRegion)
            }
            return reqBuilder.build()
        }

        fun renderAiPrompt(
            text: String,
            from: TranslationLanguage,
            to: TranslationLanguage,
            contextText: String?,
            isFullText: Boolean,
            customTemplate: String?
        ): String {
            val template = customTemplate?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (isFullText) {
                    BuiltInPromptKind.FULL_TEXT_TRANSLATE.defaultPrompt
                } else {
                    BuiltInPromptKind.TRANSLATE.defaultPrompt
                }

            val fromLabel = if (from == TranslationLanguage.AUTO) {
                "自动检测"
            } else {
                "${from.displayName} (${from.code})"
            }
            val toLabel = "${to.displayName} (${to.code})"
            return template
                .replace("{{text}}", text)
                .replace("{{from_locale}}", fromLabel)
                .replace("{{to_locale}}", toLabel)
                .replace("{{contextText}}", contextText?.trim().orEmpty())
        }

        private fun makeCacheKey(
            provider: TranslationServiceType,
            from: TranslationLanguage,
            to: TranslationLanguage,
            isFullText: Boolean,
            contextText: String?,
            text: String,
            modelId: String?
        ): String = "${provider.rawValue}|${modelId.orEmpty()}|${from.code}->${to.code}|${if (isFullText) "ft" else "sel"}|${contextText.orEmpty()}|$text"
    }
}
