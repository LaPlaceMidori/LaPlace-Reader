package com.laplacereader.services.ai

import com.laplacereader.core.model.AIMessageRole
import com.laplacereader.core.model.AIProtocol
import com.laplacereader.core.model.AIProviderConfig
import com.laplacereader.core.model.AIReasoningEffort
import com.laplacereader.core.model.BuiltInPromptKind
import com.laplacereader.services.network.NetworkClientFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

// MARK: - Wire Types & Streaming Events

/**
 * Tool invocation requested by an LLM during a streaming turn.
 */
@Serializable
data class AIToolCallRequest(
    val id: String,
    val name: String,
    val argumentsJson: String,
    val thoughtSignature: String? = null
)

/**
 * Tool schema sent to OpenAI / Anthropic / Gemini APIs.
 */
data class AIWireToolSchema(
    val name: String,
    val description: String,
    val parametersJson: String
) {
    fun parametersJsonObject(): JsonObject {
        val parsed = runCatching { ProtocolJson.parseToJsonElement(parametersJson) }.getOrNull()
        return parsed as? JsonObject ?: buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {})
        }
    }
}

/**
 * Wire-level chat message passed into [AIProtocolClient].
 */
data class AIWireMessage(
    val role: AIMessageRole,
    val content: String,
    val reasoningContent: String? = null,
    val toolCalls: List<AIToolCallRequest> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null
)

/**
 * Events yielded incrementally by [AIProtocolClient.streamChat].
 */
sealed class AIProtocolStreamEvent {
    data class TextDelta(val delta: String) : AIProtocolStreamEvent()
    data class ReasoningDelta(val delta: String) : AIProtocolStreamEvent()
    data class ToolCallsReady(val calls: List<AIToolCallRequest>) : AIProtocolStreamEvent()
    data class Finished(val stopReason: String?) : AIProtocolStreamEvent()
}

sealed class AIProtocolError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class InvalidEndpointUrl(raw: String) : AIProtocolError("无效的 AI 接口地址：“$raw”。")
    class HttpError(val statusCode: Int, val body: String) :
        AIProtocolError("AI 接口请求失败（HTTP $statusCode）：$body")
    data object InvalidResponse : AIProtocolError("AI 服务返回了无效的 HTTP 响应。")
    class SerializationError(detail: String) : AIProtocolError("编码 AI 请求数据失败：$detail")
    data object Cancelled : AIProtocolError("AI 请求已取消。")
}

internal val ProtocolJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    encodeDefaults = true
}

// MARK: - Bounded LRU Cache for Gemini Thought Signatures

/**
 * Thread-safe bounded LRU cache storing Gemini `thoughtSignature` metadata keyed by tool call ID.
 */
class GeminiThoughtSignatureCache(capacity: Int = 256) {
    private val maxCapacity = capacity.coerceAtLeast(1)
    private val mutex = Mutex()
    private val storage = LinkedHashMap<String, String>(16, 0.75f, true)

    suspend fun store(signature: String, toolCallId: String) = mutex.withLock {
        if (signature.isEmpty() || toolCallId.isEmpty()) return@withLock
        storage[toolCallId] = signature
        while (storage.size > maxCapacity) {
            val eldestKey = storage.keys.firstOrNull() ?: break
            storage.remove(eldestKey)
        }
    }

    suspend fun signature(toolCallId: String): String? = mutex.withLock {
        storage[toolCallId]
    }

    suspend fun count(): Int = mutex.withLock { storage.size }

    suspend fun clear() = mutex.withLock { storage.clear() }
}

// MARK: - Inline `<think>...</think>` Stream Splitter

/**
 * Separates inline `<think>...</think>` blocks emitted inside standard text deltas
 * (used by some OpenAI-compatible gateways / Ollama reasoning models) into reasoning vs content deltas.
 */
internal class InlineThinkTagSplitter {
    private var insideThink = false
    private val pending = StringBuilder()

    data class Segment(val isReasoning: Boolean, val text: String)

    fun push(chunk: String): List<Segment> {
        pending.append(chunk)
        val outputs = mutableListOf<Segment>()

        while (pending.isNotEmpty()) {
            val current = pending.toString()
            if (!insideThink) {
                val openIdx = current.indexOf(OPEN_TAG)
                if (openIdx >= 0) {
                    if (openIdx > 0) {
                        outputs.add(Segment(false, current.substring(0, openIdx)))
                    }
                    pending.delete(0, openIdx + OPEN_TAG.length)
                    insideThink = true
                } else {
                    val holdback = partialPrefixHoldback(current, OPEN_TAG)
                    val emitCount = current.length - holdback
                    if (emitCount > 0) {
                        outputs.add(Segment(false, current.substring(0, emitCount)))
                        pending.delete(0, emitCount)
                    }
                    break
                }
            } else {
                val closeIdx = current.indexOf(CLOSE_TAG)
                if (closeIdx >= 0) {
                    if (closeIdx > 0) {
                        outputs.add(Segment(true, current.substring(0, closeIdx)))
                    }
                    pending.delete(0, closeIdx + CLOSE_TAG.length)
                    insideThink = false
                } else {
                    val holdback = partialPrefixHoldback(current, CLOSE_TAG)
                    val emitCount = current.length - holdback
                    if (emitCount > 0) {
                        outputs.add(Segment(true, current.substring(0, emitCount)))
                        pending.delete(0, emitCount)
                    }
                    break
                }
            }
        }
        return outputs
    }

    fun flush(): List<Segment> {
        if (pending.isEmpty()) return emptyList()
        val rest = pending.toString()
        pending.setLength(0)
        return listOf(Segment(insideThink, rest))
    }

    private fun partialPrefixHoldback(text: String, tag: String): Int {
        val maxCheck = minOf(text.length, tag.length - 1)
        for (len in maxCheck downTo 1) {
            if (text.endsWith(tag.substring(0, len))) {
                return len
            }
        }
        return 0
    }

    companion object {
        private const val OPEN_TAG = "<think>"
        private const val CLOSE_TAG = "</think>"
    }
}

// MARK: - AIProtocolClient

/**
 * Native OkHttp SSE streaming client supporting ALL 3 AI protocols:
 * - **OpenAI-compatible** (`OPENAI`: OpenAI, DeepSeek, OpenRouter, Requesty, DashScope/Qwen, Ollama, Custom)
 * - **Anthropic Claude** (`CLAUDE`: `/v1/messages` with `thinking`, `tool_use`, `tool_result`)
 * - **Google Gemini** (`GEMINI`: `streamGenerateContent?alt=sse` with `thought` parts + bounded LRU `thoughtSignature`)
 */
class AIProtocolClient(
    private val clientFactory: NetworkClientFactory = NetworkClientFactory(),
    val rateLimiter: AIRateLimiter = AIRateLimiter(),
    val keyRotator: AIKeyRotator = AIKeyRotator(),
    val geminiSignatureCache: GeminiThoughtSignatureCache = GeminiThoughtSignatureCache(256)
) {

    /**
     * Streams chat completion events for [provider], automatically applying RPM throttling,
     * multi-key rotation on HTTP 429/401/403, and immediate OkHttp call cancellation on coroutine cancellation.
     */
    fun streamChat(
        provider: AIProviderConfig,
        messages: List<AIWireMessage>,
        tools: List<AIWireToolSchema> = emptyList(),
        temperature: Double? = null,
        maxTokens: Int? = null
    ): Flow<AIProtocolStreamEvent> = flow {
        executeWithKeyRotation(
            provider = provider,
            messages = messages,
            tools = tools,
            temperature = temperature,
            maxTokens = maxTokens,
            collector = this
        )
    }.flowOn(Dispatchers.IO)

    /**
     * Streams a live connection test response (accumulated text) for Settings -> AI -> Test Connection.
     */
    fun streamTestConnection(
        provider: AIProviderConfig,
        prompt: String = BuiltInPromptKind.TEST.defaultPrompt
    ): Flow<String> = flow {
        val accumulated = StringBuilder()
        streamChat(
            provider = provider,
            messages = listOf(AIWireMessage(role = AIMessageRole.USER, content = prompt)),
            tools = emptyList()
        ).collect { event ->
            if (event is AIProtocolStreamEvent.TextDelta) {
                accumulated.append(event.delta)
                emit(accumulated.toString())
            }
        }
    }

    private suspend fun executeWithKeyRotation(
        provider: AIProviderConfig,
        messages: List<AIWireMessage>,
        tools: List<AIWireToolSchema>,
        temperature: Double?,
        maxTokens: Int?,
        collector: FlowCollector<AIProtocolStreamEvent>
    ) {
        val activeKeys = keyRotator.activeKeys(provider)
        val isLocalKeyless = activeKeys.isEmpty() && AIKeyRotator.isKeylessLocalProvider(provider)
        val maxAttempts = if (isLocalKeyless) 1 else maxOf(1, activeKeys.size)
        val triedKeyIds = mutableSetOf<String>()

        for (attempt in 0 until maxAttempts) {
            currentCoroutineContext().ensureActive()
            rateLimiter.acquire()

            val selectedKey: ResolvedAIApiKey? = if (isLocalKeyless) {
                null
            } else {
                keyRotator.selectKey(provider, excludingKeyIds = triedKeyIds).also {
                    triedKeyIds.add(it.id)
                }
            }

            try {
                when (provider.protocolType) {
                    AIProtocol.OPENAI -> streamOpenAI(
                        provider = provider,
                        apiKey = selectedKey?.secret,
                        messages = messages,
                        tools = tools,
                        temperature = temperature,
                        maxTokens = maxTokens,
                        collector = collector
                    )
                    AIProtocol.CLAUDE -> streamAnthropic(
                        provider = provider,
                        apiKey = selectedKey?.secret.orEmpty(),
                        messages = messages,
                        tools = tools,
                        temperature = temperature,
                        maxTokens = maxTokens,
                        collector = collector
                    )
                    AIProtocol.GEMINI -> streamGemini(
                        provider = provider,
                        apiKey = selectedKey?.secret.orEmpty(),
                        messages = messages,
                        tools = tools,
                        temperature = temperature,
                        maxTokens = maxTokens,
                        collector = collector
                    )
                }

                if (selectedKey != null) {
                    keyRotator.recordSuccess(provider, selectedKey.id)
                }
                return
            } catch (e: AIProtocolError.HttpError) {
                if (selectedKey != null) {
                    val canRetry = keyRotator.recordError(provider, selectedKey.id, e.statusCode)
                    if (canRetry && attempt + 1 < maxAttempts) {
                        continue
                    }
                }
                throw e
            }
        }
    }

    // MARK: - OpenAI-Compatible SSE Streaming

    private suspend fun streamOpenAI(
        provider: AIProviderConfig,
        apiKey: String?,
        messages: List<AIWireMessage>,
        tools: List<AIWireToolSchema>,
        temperature: Double?,
        maxTokens: Int?,
        collector: FlowCollector<AIProtocolStreamEvent>
    ) {
        val url = openAiEndpointUrl(provider.baseURL)
            ?: throw AIProtocolError.InvalidEndpointUrl(provider.baseURL)

        val payload = buildJsonObject {
            put("model", provider.model)
            put("stream", true)
            if (temperature != null) put("temperature", temperature)
            if (maxTokens != null) put("max_tokens", maxTokens)
            if (provider.reasoningEffort != AIReasoningEffort.AUTO) {
                put("reasoning_effort", provider.reasoningEffort.rawValue)
            }
            put("messages", buildJsonArray {
                for (msg in messages) {
                    when (msg.role) {
                        AIMessageRole.SYSTEM -> add(buildJsonObject {
                            put("role", "system")
                            put("content", msg.content)
                        })
                        AIMessageRole.USER -> add(buildJsonObject {
                            put("role", "user")
                            put("content", msg.content)
                        })
                        AIMessageRole.ASSISTANT -> add(buildJsonObject {
                            put("role", "assistant")
                            if (msg.content.isNotEmpty() || msg.toolCalls.isEmpty()) {
                                put("content", msg.content)
                            }
                            if (msg.toolCalls.isNotEmpty()) {
                                put("tool_calls", buildJsonArray {
                                    for (call in msg.toolCalls) {
                                        add(buildJsonObject {
                                            put("id", call.id)
                                            put("type", "function")
                                            put("function", buildJsonObject {
                                                put("name", call.name)
                                                put("arguments", call.argumentsJson)
                                            })
                                        })
                                    }
                                })
                            }
                        })
                        AIMessageRole.TOOL -> add(buildJsonObject {
                            put("role", "tool")
                            put("content", msg.content)
                            if (msg.toolCallId != null) put("tool_call_id", msg.toolCallId)
                            if (msg.toolName != null) put("name", msg.toolName)
                        })
                    }
                }
            })
            if (tools.isNotEmpty()) {
                put("tools", buildJsonArray {
                    for (tool in tools) {
                        add(buildJsonObject {
                            put("type", "function")
                            put("function", buildJsonObject {
                                put("name", tool.name)
                                put("description", tool.description)
                                put("parameters", tool.parametersJsonObject())
                            })
                        })
                    }
                })
                put("tool_choice", "auto")
            }
        }

        val requestBuilder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
        if (!apiKey.isNullOrEmpty()) {
            requestBuilder.header("Authorization", "Bearer $apiKey")
        }

        data class PartialToolCall(
            var id: String = "",
            var name: String = "",
            val arguments: StringBuilder = StringBuilder()
        )

        val toolBuilders = linkedMapOf<Int, PartialToolCall>()
        val splitter = InlineThinkTagSplitter()
        var finalStopReason: String? = null

        executeSseRequest(requestBuilder.build()) { dataStr ->
            if (dataStr == "[DONE]") return@executeSseRequest false

            val obj = runCatching { ProtocolJson.parseToJsonElement(dataStr) as? JsonObject }.getOrNull()
                ?: return@executeSseRequest true
            val choices = obj["choices"] as? JsonArray ?: return@executeSseRequest true
            val choice = choices.firstOrNull() as? JsonObject ?: return@executeSseRequest true

            choice["finish_reason"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotEmpty() }
                ?.let { finalStopReason = it }

            val delta = choice["delta"] as? JsonObject ?: return@executeSseRequest true

            val reasoning = delta["reasoning_content"]?.jsonPrimitive?.contentOrNull
                ?: delta["reasoning"]?.jsonPrimitive?.contentOrNull
            if (!reasoning.isNullOrEmpty()) {
                collector.emit(AIProtocolStreamEvent.ReasoningDelta(reasoning))
            }

            val content = delta["content"]?.jsonPrimitive?.contentOrNull
            if (!content.isNullOrEmpty()) {
                for (seg in splitter.push(content)) {
                    if (seg.isReasoning) {
                        collector.emit(AIProtocolStreamEvent.ReasoningDelta(seg.text))
                    } else {
                        collector.emit(AIProtocolStreamEvent.TextDelta(seg.text))
                    }
                }
            }

            val toolCallsArr = delta["tool_calls"] as? JsonArray
            if (toolCallsArr != null) {
                for (item in toolCallsArr) {
                    val tcObj = item as? JsonObject ?: continue
                    val idx = tcObj["index"]?.jsonPrimitive?.intOrNull ?: 0
                    val builder = toolBuilders.getOrPut(idx) { PartialToolCall() }
                    tcObj["id"]?.jsonPrimitive?.contentOrNull
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { builder.id = it }
                    val fnObj = tcObj["function"] as? JsonObject
                    if (fnObj != null) {
                        fnObj["name"]?.jsonPrimitive?.contentOrNull
                            ?.takeIf { it.isNotEmpty() }
                            ?.let { builder.name += it }
                        fnObj["arguments"]?.jsonPrimitive?.contentOrNull
                            ?.takeIf { it.isNotEmpty() }
                            ?.let { builder.arguments.append(it) }
                    }
                }
            }
            true
        }

        for (seg in splitter.flush()) {
            if (seg.isReasoning) {
                collector.emit(AIProtocolStreamEvent.ReasoningDelta(seg.text))
            } else {
                collector.emit(AIProtocolStreamEvent.TextDelta(seg.text))
            }
        }

        if (toolBuilders.isNotEmpty()) {
            val sortedCalls = toolBuilders.keys.sorted().mapNotNull { key ->
                val b = toolBuilders[key] ?: return@mapNotNull null
                if (b.name.isEmpty()) return@mapNotNull null
                val callId = b.id.ifEmpty { "call_${UUID.randomUUID().toString().take(12)}" }
                val args = b.arguments.toString().trim().ifEmpty { "{}" }
                AIToolCallRequest(id = callId, name = b.name, argumentsJson = args)
            }
            if (sortedCalls.isNotEmpty()) {
                collector.emit(AIProtocolStreamEvent.ToolCallsReady(sortedCalls))
            }
        }

        collector.emit(AIProtocolStreamEvent.Finished(finalStopReason))
    }

    // MARK: - Anthropic Claude Native `/v1/messages` SSE Streaming

    private suspend fun streamAnthropic(
        provider: AIProviderConfig,
        apiKey: String,
        messages: List<AIWireMessage>,
        tools: List<AIWireToolSchema>,
        temperature: Double?,
        maxTokens: Int?,
        collector: FlowCollector<AIProtocolStreamEvent>
    ) {
        val url = anthropicEndpointUrl(provider.baseURL)
            ?: throw AIProtocolError.InvalidEndpointUrl(provider.baseURL)

        val systemParts = mutableListOf<String>()
        val anthropicMessages = mutableListOf<JsonObject>()

        var i = 0
        while (i < messages.size) {
            val msg = messages[i]
            when (msg.role) {
                AIMessageRole.SYSTEM -> {
                    if (msg.content.isNotEmpty()) systemParts.add(msg.content)
                    i++
                }
                AIMessageRole.USER -> {
                    anthropicMessages.add(buildJsonObject {
                        put("role", "user")
                        put("content", msg.content)
                    })
                    i++
                }
                AIMessageRole.ASSISTANT -> {
                    val blocks = buildJsonArray {
                        if (msg.content.isNotEmpty()) {
                            add(buildJsonObject {
                                put("type", "text")
                                put("text", msg.content)
                            })
                        }
                        for (call in msg.toolCalls) {
                            add(buildJsonObject {
                                put("type", "tool_use")
                                put("id", call.id)
                                put("name", call.name)
                                put("input", parseJsonObjectOrEmpty(call.argumentsJson))
                            })
                        }
                        if (msg.content.isEmpty() && msg.toolCalls.isEmpty()) {
                            add(buildJsonObject {
                                put("type", "text")
                                put("text", "")
                            })
                        }
                    }
                    anthropicMessages.add(buildJsonObject {
                        put("role", "assistant")
                        put("content", blocks)
                    })
                    i++
                }
                AIMessageRole.TOOL -> {
                    val resultBlocks = buildJsonArray {
                        while (i < messages.size && messages[i].role == AIMessageRole.TOOL) {
                            val toolMsg = messages[i]
                            add(buildJsonObject {
                                put("type", "tool_result")
                                put("tool_use_id", toolMsg.toolCallId ?: "unknown")
                                put("content", toolMsg.content)
                            })
                            i++
                        }
                    }
                    anthropicMessages.add(buildJsonObject {
                        put("role", "user")
                        put("content", resultBlocks)
                    })
                }
            }
        }

        val resolvedMaxTokens = maxTokens ?: 8192
        val payload = buildJsonObject {
            put("model", provider.model)
            put("max_tokens", resolvedMaxTokens)
            put("stream", true)
            put("messages", JsonArray(anthropicMessages))
            if (systemParts.isNotEmpty()) {
                put("system", systemParts.joinToString("\n\n"))
            }
            if (provider.reasoningEffort != AIReasoningEffort.AUTO) {
                val budget = when (provider.reasoningEffort) {
                    AIReasoningEffort.LOW -> 1024
                    AIReasoningEffort.MEDIUM -> 2048
                    AIReasoningEffort.HIGH -> 4096
                    AIReasoningEffort.AUTO -> 0
                }
                if (budget > 0) {
                    put("thinking", buildJsonObject {
                        put("type", "enabled")
                        put("budget_tokens", minOf(budget, maxOf(1024, resolvedMaxTokens - 512)))
                    })
                }
            } else if (temperature != null) {
                put("temperature", temperature)
            }
            if (tools.isNotEmpty()) {
                put("tools", buildJsonArray {
                    for (tool in tools) {
                        add(buildJsonObject {
                            put("name", tool.name)
                            put("description", tool.description)
                            put("input_schema", tool.parametersJsonObject())
                        })
                    }
                })
            }
        }

        val request = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .header("x-api-key", apiKey)
            .header("anthropic-version", ANTHROPIC_VERSION)
            .build()

        data class AnthropicToolBuilder(
            val id: String,
            val name: String,
            val partialJson: StringBuilder = StringBuilder()
        )

        val activeTools = linkedMapOf<Int, AnthropicToolBuilder>()
        var finalStopReason: String? = null

        executeSseRequest(request) { dataStr ->
            val obj = runCatching { ProtocolJson.parseToJsonElement(dataStr) as? JsonObject }.getOrNull()
                ?: return@executeSseRequest true
            val eventType = obj["type"]?.jsonPrimitive?.contentOrNull ?: return@executeSseRequest true

            when (eventType) {
                "content_block_start" -> {
                    val index = obj["index"]?.jsonPrimitive?.intOrNull ?: 0
                    val block = obj["content_block"] as? JsonObject
                    val blockType = block?.get("type")?.jsonPrimitive?.contentOrNull
                    when (blockType) {
                        "tool_use" -> {
                            val id = block["id"]?.jsonPrimitive?.contentOrNull
                                ?: "toolu_${UUID.randomUUID().toString().take(12)}"
                            val name = block["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            activeTools[index] = AnthropicToolBuilder(id = id, name = name)
                        }
                        "thinking" -> {
                            val thinking = block["thinking"]?.jsonPrimitive?.contentOrNull
                            if (!thinking.isNullOrEmpty()) {
                                collector.emit(AIProtocolStreamEvent.ReasoningDelta(thinking))
                            }
                        }
                        "text" -> {
                            val text = block["text"]?.jsonPrimitive?.contentOrNull
                            if (!text.isNullOrEmpty()) {
                                collector.emit(AIProtocolStreamEvent.TextDelta(text))
                            }
                        }
                    }
                }
                "content_block_delta" -> {
                    val index = obj["index"]?.jsonPrimitive?.intOrNull ?: 0
                    val delta = obj["delta"] as? JsonObject
                    val deltaType = delta?.get("type")?.jsonPrimitive?.contentOrNull
                    when (deltaType) {
                        "text_delta" -> {
                            val text = delta["text"]?.jsonPrimitive?.contentOrNull
                            if (!text.isNullOrEmpty()) {
                                collector.emit(AIProtocolStreamEvent.TextDelta(text))
                            }
                        }
                        "thinking_delta" -> {
                            val thinking = delta["thinking"]?.jsonPrimitive?.contentOrNull
                            if (!thinking.isNullOrEmpty()) {
                                collector.emit(AIProtocolStreamEvent.ReasoningDelta(thinking))
                            }
                        }
                        "input_json_delta" -> {
                            val partial = delta["partial_json"]?.jsonPrimitive?.contentOrNull
                            if (!partial.isNullOrEmpty()) {
                                activeTools[index]?.partialJson?.append(partial)
                            }
                        }
                    }
                }
                "message_delta" -> {
                    val delta = obj["delta"] as? JsonObject
                    delta?.get("stop_reason")?.jsonPrimitive?.contentOrNull
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { finalStopReason = it }
                }
                "error" -> {
                    val errObj = obj["error"] as? JsonObject
                    val errMsg = errObj?.get("message")?.jsonPrimitive?.contentOrNull ?: "Anthropic 流式接口错误"
                    throw AIProtocolError.HttpError(500, errMsg)
                }
            }
            true
        }

        if (activeTools.isNotEmpty()) {
            val calls = activeTools.keys.sorted().mapNotNull { idx ->
                val b = activeTools[idx] ?: return@mapNotNull null
                if (b.name.isEmpty()) return@mapNotNull null
                val args = b.partialJson.toString().trim().ifEmpty { "{}" }
                AIToolCallRequest(id = b.id, name = b.name, argumentsJson = args)
            }
            if (calls.isNotEmpty()) {
                collector.emit(AIProtocolStreamEvent.ToolCallsReady(calls))
            }
        }

        collector.emit(AIProtocolStreamEvent.Finished(finalStopReason))
    }

    // MARK: - Google Gemini Native `streamGenerateContent?alt=sse`

    private suspend fun streamGemini(
        provider: AIProviderConfig,
        apiKey: String,
        messages: List<AIWireMessage>,
        tools: List<AIWireToolSchema>,
        temperature: Double?,
        maxTokens: Int?,
        collector: FlowCollector<AIProtocolStreamEvent>
    ) {
        val url = geminiStreamEndpointUrl(provider.baseURL, provider.model)
            ?: throw AIProtocolError.InvalidEndpointUrl(provider.baseURL)

        val systemParts = mutableListOf<String>()
        val contents = mutableListOf<JsonObject>()

        var i = 0
        while (i < messages.size) {
            val msg = messages[i]
            when (msg.role) {
                AIMessageRole.SYSTEM -> {
                    if (msg.content.isNotEmpty()) systemParts.add(msg.content)
                    i++
                }
                AIMessageRole.USER -> {
                    contents.add(buildJsonObject {
                        put("role", "user")
                        put("parts", buildJsonArray {
                            add(buildJsonObject { put("text", msg.content) })
                        })
                    })
                    i++
                }
                AIMessageRole.ASSISTANT -> {
                    val partsList = mutableListOf<JsonObject>()
                    if (msg.content.isNotEmpty()) {
                        partsList.add(buildJsonObject { put("text", msg.content) })
                    }
                    for (call in msg.toolCalls) {
                        val sig = call.thoughtSignature?.takeIf { it.isNotEmpty() }
                            ?: geminiSignatureCache.signature(call.id)
                        partsList.add(buildJsonObject {
                            put("functionCall", buildJsonObject {
                                put("name", call.name)
                                put("args", parseJsonObjectOrEmpty(call.argumentsJson))
                            })
                            if (!sig.isNullOrEmpty()) {
                                put("thoughtSignature", sig)
                            }
                        })
                    }
                    if (partsList.isEmpty()) {
                        partsList.add(buildJsonObject { put("text", "") })
                    }
                    contents.add(buildJsonObject {
                        put("role", "model")
                        put("parts", JsonArray(partsList))
                    })
                    i++
                }
                AIMessageRole.TOOL -> {
                    val fnResponseParts = buildJsonArray {
                        while (i < messages.size && messages[i].role == AIMessageRole.TOOL) {
                            val toolMsg = messages[i]
                            add(buildJsonObject {
                                put("functionResponse", buildJsonObject {
                                    put("name", toolMsg.toolName ?: "tool")
                                    put("response", parseJsonResponseObject(toolMsg.content))
                                })
                            })
                            i++
                        }
                    }
                    contents.add(buildJsonObject {
                        put("role", "user")
                        put("parts", fnResponseParts)
                    })
                }
            }
        }

        val payload = buildJsonObject {
            put("contents", JsonArray(contents))
            if (systemParts.isNotEmpty()) {
                put("systemInstruction", buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", systemParts.joinToString("\n\n")) })
                    })
                })
            }

            val genConfig = buildJsonObject {
                if (temperature != null) put("temperature", temperature)
                if (maxTokens != null) put("maxOutputTokens", maxTokens)
                if (provider.reasoningEffort != AIReasoningEffort.AUTO) {
                    val budget = when (provider.reasoningEffort) {
                        AIReasoningEffort.LOW -> 1024
                        AIReasoningEffort.MEDIUM -> 4096
                        AIReasoningEffort.HIGH -> 8192
                        AIReasoningEffort.AUTO -> 0
                    }
                    put("thinkingConfig", buildJsonObject {
                        put("includeThoughts", true)
                        put("thinkingBudget", budget)
                    })
                } else {
                    val lowerModel = provider.model.lowercase(Locale.ROOT)
                    if (lowerModel.contains("2.5") || lowerModel.contains("thinking")) {
                        put("thinkingConfig", buildJsonObject {
                            put("includeThoughts", true)
                        })
                    }
                }
            }
            if (genConfig.isNotEmpty()) {
                put("generationConfig", genConfig)
            }

            if (tools.isNotEmpty()) {
                put("tools", buildJsonArray {
                    add(buildJsonObject {
                        put("functionDeclarations", buildJsonArray {
                            for (tool in tools) {
                                add(buildJsonObject {
                                    put("name", tool.name)
                                    put("description", tool.description)
                                    put("parameters", sanitizeSchemaForGemini(tool.parametersJsonObject()))
                                })
                            }
                        })
                    })
                })
            }
        }

        val request = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .header("x-goog-api-key", apiKey)
            .build()

        val collectedToolCalls = mutableListOf<AIToolCallRequest>()
        var finalStopReason: String? = null

        executeSseRequest(request) { dataStr ->
            val obj = runCatching { ProtocolJson.parseToJsonElement(dataStr) as? JsonObject }.getOrNull()
                ?: return@executeSseRequest true
            val candidates = obj["candidates"] as? JsonArray ?: return@executeSseRequest true
            val firstCandidate = candidates.firstOrNull() as? JsonObject ?: return@executeSseRequest true

            firstCandidate["finishReason"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotEmpty() }
                ?.let { finalStopReason = it }

            val contentObj = firstCandidate["content"] as? JsonObject ?: return@executeSseRequest true
            val parts = contentObj["parts"] as? JsonArray ?: return@executeSseRequest true

            for (partElem in parts) {
                val part = partElem as? JsonObject ?: continue
                val isThought = part["thought"]?.jsonPrimitive?.booleanOrNull ?: false
                val text = part["text"]?.jsonPrimitive?.contentOrNull
                if (!text.isNullOrEmpty()) {
                    if (isThought) {
                        collector.emit(AIProtocolStreamEvent.ReasoningDelta(text))
                    } else {
                        collector.emit(AIProtocolStreamEvent.TextDelta(text))
                    }
                }

                val functionCall = part["functionCall"] as? JsonObject
                val fnName = functionCall?.get("name")?.jsonPrimitive?.contentOrNull
                if (functionCall != null && !fnName.isNullOrEmpty()) {
                    val argsObj = functionCall["args"] as? JsonObject ?: buildJsonObject {}
                    val callId = "gemini_${UUID.randomUUID().toString().take(12)}"
                    val signature = part["thoughtSignature"]?.jsonPrimitive?.contentOrNull
                        ?: part["thought_signature"]?.jsonPrimitive?.contentOrNull
                        ?: functionCall["thoughtSignature"]?.jsonPrimitive?.contentOrNull
                        ?: functionCall["thought_signature"]?.jsonPrimitive?.contentOrNull

                    if (!signature.isNullOrEmpty()) {
                        geminiSignatureCache.store(signature, callId)
                    }

                    collectedToolCalls.add(
                        AIToolCallRequest(
                            id = callId,
                            name = fnName,
                            argumentsJson = argsObj.toString(),
                            thoughtSignature = signature
                        )
                    )
                }
            }
            true
        }

        if (collectedToolCalls.isNotEmpty()) {
            collector.emit(AIProtocolStreamEvent.ToolCallsReady(collectedToolCalls))
        }
        collector.emit(AIProtocolStreamEvent.Finished(finalStopReason))
    }

    // MARK: - Cooperative Cancellable OkHttp SSE Execution

    private suspend fun executeSseRequest(
        request: Request,
        onDataLine: suspend (String) -> Boolean
    ) {
        val client = clientFactory.makeStreamingClient()
        val call: Call = client.newCall(request)
        val job = currentCoroutineContext()[Job]
        val cancelHandle = job?.invokeOnCompletion { cause ->
            if (cause != null) {
                call.cancel()
            }
        }

        try {
            val response = try {
                call.execute()
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                throw e
            }

            response.use { resp ->
                if (!resp.isSuccessful) {
                    val errBody = runCatching { resp.body?.string()?.take(65_536) }.getOrNull().orEmpty()
                    throw AIProtocolError.HttpError(resp.code, errBody)
                }

                val body = resp.body ?: throw AIProtocolError.InvalidResponse
                val source = body.source()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val rawLine = try {
                        source.readUtf8Line()
                    } catch (e: IOException) {
                        currentCoroutineContext().ensureActive()
                        throw e
                    } ?: break

                    val trimmed = rawLine.trim()
                    if (!trimmed.startsWith("data:")) continue
                    val dataStr = trimmed.removePrefix("data:").trim()
                    if (dataStr.isEmpty()) continue
                    val keepGoing = onDataLine(dataStr)
                    if (!keepGoing) break
                }
            }
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        } finally {
            cancelHandle?.dispose()
        }
    }

    // MARK: - JSON & Endpoint Helpers

    private fun parseJsonObjectOrEmpty(json: String): JsonObject {
        val parsed = runCatching { ProtocolJson.parseToJsonElement(json) }.getOrNull()
        return parsed as? JsonObject ?: buildJsonObject {}
    }

    private fun parseJsonResponseObject(text: String): JsonObject {
        val parsed = runCatching { ProtocolJson.parseToJsonElement(text) }.getOrNull()
        if (parsed is JsonObject) return parsed
        return buildJsonObject { put("result", text) }
    }

    private fun sanitizeSchemaForGemini(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> buildJsonObject {
            for ((k, v) in element) {
                if (k == "additionalProperties" || k == "\$schema") continue
                put(k, sanitizeSchemaForGemini(v))
            }
        }
        is JsonArray -> JsonArray(element.map { sanitizeSchemaForGemini(it) })
        else -> element
    }

    companion object {
        private const val ANTHROPIC_VERSION = "2023-06-01"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun openAiEndpointUrl(rawBaseUrl: String): String? {
            var base = AIModelDiscoveryService.normalizedBaseUrl(rawBaseUrl)
            if (base.isEmpty()) return null
            val parsed = runCatching { URI(base) }.getOrNull() ?: return null
            if (parsed.host.isNullOrBlank()) return null
            val path = parsed.path?.trim('/').orEmpty()
            if (path.isEmpty()) {
                base += "/v1"
            }
            return "$base/chat/completions"
        }

        fun anthropicEndpointUrl(rawBaseUrl: String): String? {
            var base = AIModelDiscoveryService.normalizedBaseUrl(rawBaseUrl)
            if (base.isEmpty()) return null
            val parsed = runCatching { URI(base) }.getOrNull() ?: return null
            if (parsed.host.isNullOrBlank()) return null
            val path = parsed.path?.trim('/').orEmpty()
            if (path.isEmpty()) {
                base += "/v1"
            }
            return "$base/messages"
        }

        fun geminiStreamEndpointUrl(rawBaseUrl: String, model: String): String? {
            var base = AIModelDiscoveryService.normalizedBaseUrl(rawBaseUrl)
            if (base.isEmpty()) return null
            val parsed = runCatching { URI(base) }.getOrNull() ?: return null
            if (parsed.host.isNullOrBlank()) return null
            val path = parsed.path?.trim('/').orEmpty()
            if (path.isEmpty()) {
                base += "/v1beta"
            }
            val cleanModel = model.trim().removePrefix("models/")
            if (cleanModel.isEmpty()) return null
            val encodedModel = URLEncoder.encode(cleanModel, StandardCharsets.UTF_8.name()).replace("+", "%20")
            return "$base/models/$encodedModel:streamGenerateContent?alt=sse"
        }
    }
}
