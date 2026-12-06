import Foundation
import LaPlaceCore

// MARK: - Protocol Request / Stream Types

/// Tool invocation requested by an LLM during a streaming turn.
public struct AIToolCallRequest: Codable, Hashable, Sendable, Identifiable {
    public let id: String
    public let name: String
    public let argumentsJSON: String
    /// Gemini 2.5+ thinking models attach an opaque Base64 `thoughtSignature` to `functionCall` parts
    /// that MUST be echoed back in multi-turn conversations.
    public let thoughtSignature: String?

    public init(id: String, name: String, argumentsJSON: String, thoughtSignature: String? = nil) {
        self.id = id
        self.name = name
        self.argumentsJSON = argumentsJSON
        self.thoughtSignature = thoughtSignature
    }
}

/// Tool schema sent to OpenAI / Anthropic / Gemini APIs.
public struct AIWireToolSchema: Sendable {
    public let name: String
    public let description: String
    /// JSON Schema dictionary (serialized via `JSONSerialization`).
    public let parametersJSON: String

    public init(name: String, description: String, parametersJSON: String) {
        self.name = name
        self.description = description
        self.parametersJSON = parametersJSON
    }

    public func parametersObject() -> [String: Any] {
        guard let data = parametersJSON.data(using: .utf8),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return ["type": "object", "properties": [String: Any]()]
        }
        return obj
    }
}

/// Wire-level chat message passed into `AIProtocolClient`.
public struct AIWireMessage: Sendable {
    public let role: AIMessageRole
    public let content: String
    public let reasoningContent: String?
    public let toolCalls: [AIToolCallRequest]
    public let toolCallId: String?
    public let toolName: String?

    public init(
        role: AIMessageRole,
        content: String,
        reasoningContent: String? = nil,
        toolCalls: [AIToolCallRequest] = [],
        toolCallId: String? = nil,
        toolName: String? = nil
    ) {
        self.role = role
        self.content = content
        self.reasoningContent = reasoningContent
        self.toolCalls = toolCalls
        self.toolCallId = toolCallId
        self.toolName = toolName
    }
}

/// Events yielded incrementally by `AIProtocolClient.streamChat(...)`.
public enum AIProtocolStreamEvent: Sendable, Equatable {
    case textDelta(String)
    case reasoningDelta(String)
    case toolCallsReady([AIToolCallRequest])
    case finished(stopReason: String?)
}

public enum AIProtocolError: Error, LocalizedError, Sendable {
    case invalidEndpointURL(String)
    case httpError(statusCode: Int, message: String)
    case invalidResponse
    case serializationError(String)
    case cancelled

    public var errorDescription: String? {
        switch self {
        case .invalidEndpointURL(let raw):
            return "无效的 AI 接口地址：“\(raw)”。"
        case .httpError(let code, let message):
            return "AI 接口请求失败（HTTP \(code)）：\(message)"
        case .invalidResponse:
            return "AI 服务返回了无效的 HTTP 响应。"
        case .serializationError(let detail):
            return "编码 AI 请求数据失败：\(detail)"
        case .cancelled:
            return "AI 请求已取消。"
        }
    }
}

// MARK: - Bounded LRU Cache for Gemini Thought Signatures

/// Bounded thread-safe LRU cache storing Gemini `thoughtSignature` metadata keyed by tool call ID.
/// Fixes Anx Reader's unbounded `_geminiToolContentCache` memory leak in `third_party/langchain_google`.
public actor GeminiThoughtSignatureCache {
    private let capacity: Int
    private var storage: [String: String] = [:]
    private var accessOrder: [String] = []

    public init(capacity: Int = 256) {
        self.capacity = max(1, capacity)
    }

    public func store(signature: String, forToolCallId id: String) {
        guard !signature.isEmpty, !id.isEmpty else { return }
        if storage[id] != nil {
            accessOrder.removeAll { $0 == id }
        }
        storage[id] = signature
        accessOrder.append(id)
        while accessOrder.count > capacity {
            let evicted = accessOrder.removeFirst()
            storage.removeValue(forKey: evicted)
        }
    }

    public func signature(forToolCallId id: String) -> String? {
        guard let value = storage[id] else { return nil }
        accessOrder.removeAll { $0 == id }
        accessOrder.append(id)
        return value
    }

    public func count() -> Int {
        storage.count
    }

    public func clear() {
        storage.removeAll()
        accessOrder.removeAll()
    }
}

// MARK: - Inline `<think>...</think>` Stream Splitter

/// Separates inline `<think>...</think>` blocks emitted inside standard text deltas
/// (used by some OpenAI-compatible gateways/Ollama reasoning models) into reasoning vs content deltas.
private struct InlineThinkTagSplitter {
    private var insideThink = false
    private var pending = ""

    mutating func push(_ chunk: String) -> [(isReasoning: Bool, text: String)] {
        pending += chunk
        var outputs: [(Bool, String)] = []

        while !pending.isEmpty {
            if !insideThink {
                if let openRange = pending.range(of: "<think>") {
                    let before = String(pending[..<openRange.lowerBound])
                    if !before.isEmpty { outputs.append((false, before)) }
                    pending.removeSubrange(..<openRange.upperBound)
                    insideThink = true
                } else {
                    let holdback = partialPrefixHoldback(in: pending, tag: "<think>")
                    let emitCount = pending.count - holdback
                    if emitCount > 0 {
                        let emitEnd = pending.index(pending.startIndex, offsetBy: emitCount)
                        outputs.append((false, String(pending[..<emitEnd])))
                        pending.removeSubrange(..<emitEnd)
                    }
                    break
                }
            } else {
                if let closeRange = pending.range(of: "</think>") {
                    let inside = String(pending[..<closeRange.lowerBound])
                    if !inside.isEmpty { outputs.append((true, inside)) }
                    pending.removeSubrange(..<closeRange.upperBound)
                    insideThink = false
                } else {
                    let holdback = partialPrefixHoldback(in: pending, tag: "</think>")
                    let emitCount = pending.count - holdback
                    if emitCount > 0 {
                        let emitEnd = pending.index(pending.startIndex, offsetBy: emitCount)
                        outputs.append((true, String(pending[..<emitEnd])))
                        pending.removeSubrange(..<emitEnd)
                    }
                    break
                }
            }
        }
        return outputs
    }

    mutating func flush() -> [(isReasoning: Bool, text: String)] {
        guard !pending.isEmpty else { return [] }
        let rest = pending
        pending = ""
        return [(insideThink, rest)]
    }

    private func partialPrefixHoldback(in text: String, tag: String) -> Int {
        let maxCheck = min(text.count, tag.count - 1)
        guard maxCheck > 0 else { return 0 }
        for len in stride(from: maxCheck, through: 1, by: -1) {
            if text.hasSuffix(String(tag.prefix(len))) {
                return len
            }
        }
        return 0
    }
}

// MARK: - AIProtocolClient

/// Native `URLSession.bytes` SSE streaming client supporting all 3 protocols:
/// - **OpenAI-compatible** (OpenAI, DeepSeek, OpenRouter, Requesty, DashScope/Qwen, Ollama, Custom)
/// - **Anthropic Claude** (`/v1/messages` with `thinking`, `tool_use`, `tool_result`)
/// - **Google Gemini** (`streamGenerateContent?alt=sse` with `thought` parts + bounded LRU `thoughtSignature` preservation)
public final class AIProtocolClient: Sendable {
    private let sessionFactory: NetworkSessionFactory
    public let rateLimiter: AIRateLimiter
    public let keyRotator: AIKeyRotator
    public let geminiSignatureCache: GeminiThoughtSignatureCache

    public init(
        sessionFactory: NetworkSessionFactory = NetworkSessionFactory(),
        rateLimiter: AIRateLimiter = AIRateLimiter(),
        keyRotator: AIKeyRotator = AIKeyRotator(),
        geminiSignatureCache: GeminiThoughtSignatureCache = GeminiThoughtSignatureCache(capacity: 256)
    ) {
        self.sessionFactory = sessionFactory
        self.rateLimiter = rateLimiter
        self.keyRotator = keyRotator
        self.geminiSignatureCache = geminiSignatureCache
    }

    /// Streams chat completion events for the configured provider, automatically handling:
    /// - Actor-synchronized RPM rate limiting
    /// - Multi-key selection & immediate retry/rotation on HTTP 429 / 401 / 403
    /// - Clean cancellation when the consuming Swift `Task` is cancelled
    public func streamChat(
        provider: AIProviderConfig,
        messages: [AIWireMessage],
        tools: [AIWireToolSchema] = [],
        temperature: Double? = nil,
        maxTokens: Int? = nil
    ) -> AsyncThrowingStream<AIProtocolStreamEvent, Error> {
        AsyncThrowingStream { continuation in
            let task = Task {
                do {
                    try await self.executeWithKeyRotation(
                        provider: provider,
                        messages: messages,
                        tools: tools,
                        temperature: temperature,
                        maxTokens: maxTokens,
                        continuation: continuation
                    )
                    continuation.finish()
                } catch is CancellationError {
                    continuation.finish(throwing: CancellationError())
                } catch {
                    continuation.finish(throwing: error)
                }
            }

            continuation.onTermination = { _ in
                task.cancel()
            }
        }
    }

    private func executeWithKeyRotation(
        provider: AIProviderConfig,
        messages: [AIWireMessage],
        tools: [AIWireToolSchema],
        temperature: Double?,
        maxTokens: Int?,
        continuation: AsyncThrowingStream<AIProtocolStreamEvent, Error>.Continuation
    ) async throws {
        let activeKeys = await keyRotator.activeKeys(for: provider)
        let isLocalKeyless = activeKeys.isEmpty && AIKeyRotator.isKeylessLocalProvider(provider)
        let maxAttempts = isLocalKeyless ? 1 : max(1, activeKeys.count)
        var triedKeyIds: Set<String> = []

        for attempt in 0..<maxAttempts {
            try Task.checkCancellation()
            try await rateLimiter.acquire()

            let selectedKey: ResolvedAIApiKey?
            if isLocalKeyless {
                selectedKey = nil
            } else {
                selectedKey = try await keyRotator.selectKey(for: provider, excluding: triedKeyIds)
                if let key = selectedKey {
                    triedKeyIds.insert(key.id)
                }
            }

            do {
                switch provider.protocolType {
                case .openai:
                    try await streamOpenAI(
                        provider: provider,
                        apiKey: selectedKey?.secret,
                        messages: messages,
                        tools: tools,
                        temperature: temperature,
                        maxTokens: maxTokens,
                        continuation: continuation
                    )
                case .claude:
                    try await streamAnthropic(
                        provider: provider,
                        apiKey: selectedKey?.secret ?? "",
                        messages: messages,
                        tools: tools,
                        temperature: temperature,
                        maxTokens: maxTokens,
                        continuation: continuation
                    )
                case .gemini:
                    try await streamGemini(
                        provider: provider,
                        apiKey: selectedKey?.secret ?? "",
                        messages: messages,
                        tools: tools,
                        temperature: temperature,
                        maxTokens: maxTokens,
                        continuation: continuation
                    )
                }

                if let key = selectedKey {
                    await keyRotator.recordSuccess(for: provider, keyId: key.id)
                }
                return
            } catch let protoErr as AIProtocolError {
                if case .httpError(let statusCode, _) = protoErr,
                   let key = selectedKey {
                    let canRetry = await keyRotator.recordError(
                        for: provider,
                        keyId: key.id,
                        statusCode: statusCode
                    )
                    if canRetry && attempt + 1 < maxAttempts {
                        continue
                    }
                }
                throw protoErr
            }
        }
    }

    // MARK: - OpenAI-Compatible SSE Streaming

    public static func openAIEndpointURL(baseURL rawBaseURL: String) -> URL? {
        var base = AIModelDiscoveryService.normalizedBaseURL(rawBaseURL)
        guard !base.isEmpty, let parsed = URL(string: base), parsed.host != nil else {
            return nil
        }
        let path = parsed.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        if path.isEmpty {
            base += "/v1"
        }
        return URL(string: "\(base)/chat/completions")
    }

    private func streamOpenAI(
        provider: AIProviderConfig,
        apiKey: String?,
        messages: [AIWireMessage],
        tools: [AIWireToolSchema],
        temperature: Double?,
        maxTokens: Int?,
        continuation: AsyncThrowingStream<AIProtocolStreamEvent, Error>.Continuation
    ) async throws {
        guard let url = Self.openAIEndpointURL(baseURL: provider.baseURL) else {
            throw AIProtocolError.invalidEndpointURL(provider.baseURL)
        }

        var wireMessages: [[String: Any]] = []
        for msg in messages {
            switch msg.role {
            case .system:
                wireMessages.append(["role": "system", "content": msg.content])
            case .user:
                wireMessages.append(["role": "user", "content": msg.content])
            case .assistant:
                var dict: [String: Any] = ["role": "assistant"]
                if !msg.content.isEmpty {
                    dict["content"] = msg.content
                } else if msg.toolCalls.isEmpty {
                    dict["content"] = ""
                }
                if !msg.toolCalls.isEmpty {
                    dict["tool_calls"] = msg.toolCalls.map { call -> [String: Any] in
                        [
                            "id": call.id,
                            "type": "function",
                            "function": [
                                "name": call.name,
                                "arguments": call.argumentsJSON
                            ]
                        ]
                    }
                }
                wireMessages.append(dict)
            case .tool:
                var dict: [String: Any] = [
                    "role": "tool",
                    "content": msg.content
                ]
                if let callId = msg.toolCallId {
                    dict["tool_call_id"] = callId
                }
                if let toolName = msg.toolName {
                    dict["name"] = toolName
                }
                wireMessages.append(dict)
            }
        }

        var payload: [String: Any] = [
            "model": provider.model,
            "messages": wireMessages,
            "stream": true
        ]
        if let temperature { payload["temperature"] = temperature }
        if let maxTokens { payload["max_tokens"] = maxTokens }
        if provider.reasoningEffort != .auto {
            payload["reasoning_effort"] = provider.reasoningEffort.rawValue
        }
        if !tools.isEmpty {
            payload["tools"] = tools.map { tool -> [String: Any] in
                [
                    "type": "function",
                    "function": [
                        "name": tool.name,
                        "description": tool.description,
                        "parameters": tool.parametersObject()
                    ]
                ]
            }
            payload["tool_choice"] = "auto"
        }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("text/event-stream", forHTTPHeaderField: "Accept")
        if let apiKey, !apiKey.isEmpty {
            request.setValue("Bearer \(apiKey)", forHTTPHeaderField: "Authorization")
        }
        request.httpBody = try encodeJSONObject(payload)

        let session = sessionFactory.sharedSession()
        let (bytes, rawResponse) = try await session.bytes(for: request)
        guard let httpResponse = rawResponse as? HTTPURLResponse else {
            throw AIProtocolError.invalidResponse
        }
        guard (200...299).contains(httpResponse.statusCode) else {
            let errBody = try await readAllText(from: bytes)
            throw AIProtocolError.httpError(statusCode: httpResponse.statusCode, message: errBody)
        }

        struct PartialToolCall {
            var id: String = ""
            var name: String = ""
            var arguments: String = ""
        }
        var toolCallBuilders: [Int: PartialToolCall] = [:]
        var splitter = InlineThinkTagSplitter()
        var finalStopReason: String?

        for try await rawLine in bytes.lines {
            try Task.checkCancellation()
            let line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
            guard line.hasPrefix("data:") else { continue }
            let dataStr = line.dropFirst(5).trimmingCharacters(in: .whitespaces)
            if dataStr == "[DONE]" { break }
            guard let jsonData = dataStr.data(using: .utf8),
                  let obj = try? JSONSerialization.jsonObject(with: jsonData) as? [String: Any],
                  let choices = obj["choices"] as? [[String: Any]],
                  let choice = choices.first else {
                continue
            }

            if let finish = choice["finish_reason"] as? String, !finish.isEmpty {
                finalStopReason = finish
            }

            guard let delta = choice["delta"] as? [String: Any] else { continue }

            // DeepSeek / o-series / OpenRouter reasoning delta
            if let reasoning = (delta["reasoning_content"] as? String) ?? (delta["reasoning"] as? String),
               !reasoning.isEmpty {
                continuation.yield(.reasoningDelta(reasoning))
            }

            if let content = delta["content"] as? String, !content.isEmpty {
                for segment in splitter.push(content) {
                    if segment.isReasoning {
                        continuation.yield(.reasoningDelta(segment.text))
                    } else {
                        continuation.yield(.textDelta(segment.text))
                    }
                }
            }

            if let toolCalls = delta["tool_calls"] as? [[String: Any]] {
                for item in toolCalls {
                    let idx = (item["index"] as? Int) ?? 0
                    var builder = toolCallBuilders[idx] ?? PartialToolCall()
                    if let id = item["id"] as? String, !id.isEmpty {
                        builder.id = id
                    }
                    if let fn = item["function"] as? [String: Any] {
                        if let name = fn["name"] as? String, !name.isEmpty {
                            builder.name += name
                        }
                        if let args = fn["arguments"] as? String, !args.isEmpty {
                            builder.arguments += args
                        }
                    }
                    toolCallBuilders[idx] = builder
                }
            }
        }

        for segment in splitter.flush() {
            if segment.isReasoning {
                continuation.yield(.reasoningDelta(segment.text))
            } else {
                continuation.yield(.textDelta(segment.text))
            }
        }

        if !toolCallBuilders.isEmpty {
            let sortedCalls = toolCallBuilders.keys.sorted().compactMap { key -> AIToolCallRequest? in
                guard let builder = toolCallBuilders[key], !builder.name.isEmpty else { return nil }
                let callId = builder.id.isEmpty ? "call_\(UUID().uuidString.prefix(12))" : builder.id
                let args = builder.arguments.trimmingCharacters(in: .whitespacesAndNewlines)
                return AIToolCallRequest(
                    id: callId,
                    name: builder.name,
                    argumentsJSON: args.isEmpty ? "{}" : args
                )
            }
            if !sortedCalls.isEmpty {
                continuation.yield(.toolCallsReady(sortedCalls))
            }
        }

        continuation.yield(.finished(stopReason: finalStopReason))
    }

    // MARK: - Anthropic Claude Native `/v1/messages` SSE Streaming

    public static func anthropicEndpointURL(baseURL rawBaseURL: String) -> URL? {
        var base = AIModelDiscoveryService.normalizedBaseURL(rawBaseURL)
        guard !base.isEmpty, let parsed = URL(string: base), parsed.host != nil else {
            return nil
        }
        let path = parsed.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        if path.isEmpty {
            base += "/v1"
        }
        return URL(string: "\(base)/messages")
    }

    private func streamAnthropic(
        provider: AIProviderConfig,
        apiKey: String,
        messages: [AIWireMessage],
        tools: [AIWireToolSchema],
        temperature: Double?,
        maxTokens: Int?,
        continuation: AsyncThrowingStream<AIProtocolStreamEvent, Error>.Continuation
    ) async throws {
        guard let url = Self.anthropicEndpointURL(baseURL: provider.baseURL) else {
            throw AIProtocolError.invalidEndpointURL(provider.baseURL)
        }

        var systemParts: [String] = []
        var anthropicMessages: [[String: Any]] = []

        var i = 0
        while i < messages.count {
            let msg = messages[i]
            switch msg.role {
            case .system:
                if !msg.content.isEmpty { systemParts.append(msg.content) }
                i += 1
            case .user:
                anthropicMessages.append([
                    "role": "user",
                    "content": msg.content
                ])
                i += 1
            case .assistant:
                var blocks: [[String: Any]] = []
                if !msg.content.isEmpty {
                    blocks.append(["type": "text", "text": msg.content])
                }
                for call in msg.toolCalls {
                    let inputObj = parseJSONDict(call.argumentsJSON)
                    blocks.append([
                        "type": "tool_use",
                        "id": call.id,
                        "name": call.name,
                        "input": inputObj
                    ])
                }
                if blocks.isEmpty {
                    blocks.append(["type": "text", "text": ""])
                }
                anthropicMessages.append([
                    "role": "assistant",
                    "content": blocks
                ])
                i += 1
            case .tool:
                // Group consecutive tool results into a single Anthropic user message
                var resultBlocks: [[String: Any]] = []
                while i < messages.count && messages[i].role == .tool {
                    let toolMsg = messages[i]
                    resultBlocks.append([
                        "type": "tool_result",
                        "tool_use_id": toolMsg.toolCallId ?? "unknown",
                        "content": toolMsg.content
                    ])
                    i += 1
                }
                anthropicMessages.append([
                    "role": "user",
                    "content": resultBlocks
                ])
            }
        }

        let resolvedMaxTokens = maxTokens ?? 8192
        var payload: [String: Any] = [
            "model": provider.model,
            "max_tokens": resolvedMaxTokens,
            "messages": anthropicMessages,
            "stream": true
        ]
        if !systemParts.isEmpty {
            payload["system"] = systemParts.joined(separator: "\n\n")
        }
        if provider.reasoningEffort != .auto {
            let budget: Int
            switch provider.reasoningEffort {
            case .low: budget = 1024
            case .medium: budget = 2048
            case .high: budget = 4096
            case .auto: budget = 0
            }
            if budget > 0 {
                payload["thinking"] = [
                    "type": "enabled",
                    "budget_tokens": min(budget, max(1024, resolvedMaxTokens - 512))
                ]
                // Anthropic requires temperature unset or 1 when extended thinking is enabled
            }
        } else if let temperature {
            payload["temperature"] = temperature
        }

        if !tools.isEmpty {
            payload["tools"] = tools.map { tool -> [String: Any] in
                [
                    "name": tool.name,
                    "description": tool.description,
                    "input_schema": tool.parametersObject()
                ]
            }
        }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("text/event-stream", forHTTPHeaderField: "Accept")
        request.setValue(apiKey, forHTTPHeaderField: "x-api-key")
        request.setValue("2023-06-01", forHTTPHeaderField: "anthropic-version")
        request.httpBody = try encodeJSONObject(payload)

        let session = sessionFactory.sharedSession()
        let (bytes, rawResponse) = try await session.bytes(for: request)
        guard let httpResponse = rawResponse as? HTTPURLResponse else {
            throw AIProtocolError.invalidResponse
        }
        guard (200...299).contains(httpResponse.statusCode) else {
            let errBody = try await readAllText(from: bytes)
            throw AIProtocolError.httpError(statusCode: httpResponse.statusCode, message: errBody)
        }

        struct AnthropicToolBuilder {
            var id: String
            var name: String
            var partialJSON: String
        }
        var activeTools: [Int: AnthropicToolBuilder] = [:]
        var finalStopReason: String?

        for try await rawLine in bytes.lines {
            try Task.checkCancellation()
            let line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
            guard line.hasPrefix("data:") else { continue }
            let dataStr = line.dropFirst(5).trimmingCharacters(in: .whitespaces)
            guard let jsonData = dataStr.data(using: .utf8),
                  let obj = try? JSONSerialization.jsonObject(with: jsonData) as? [String: Any],
                  let eventType = obj["type"] as? String else {
                continue
            }

            switch eventType {
            case "content_block_start":
                let index = (obj["index"] as? Int) ?? 0
                if let block = obj["content_block"] as? [String: Any],
                   let blockType = block["type"] as? String {
                    if blockType == "tool_use" {
                        let id = (block["id"] as? String) ?? "toolu_\(UUID().uuidString.prefix(12))"
                        let name = (block["name"] as? String) ?? ""
                        activeTools[index] = AnthropicToolBuilder(id: id, name: name, partialJSON: "")
                    } else if blockType == "thinking", let text = block["thinking"] as? String, !text.isEmpty {
                        continuation.yield(.reasoningDelta(text))
                    } else if blockType == "text", let text = block["text"] as? String, !text.isEmpty {
                        continuation.yield(.textDelta(text))
                    }
                }

            case "content_block_delta":
                let index = (obj["index"] as? Int) ?? 0
                if let delta = obj["delta"] as? [String: Any],
                   let deltaType = delta["type"] as? String {
                    switch deltaType {
                    case "text_delta":
                        if let text = delta["text"] as? String, !text.isEmpty {
                            continuation.yield(.textDelta(text))
                        }
                    case "thinking_delta":
                        if let thinking = delta["thinking"] as? String, !thinking.isEmpty {
                            continuation.yield(.reasoningDelta(thinking))
                        }
                    case "input_json_delta":
                        if let partial = delta["partial_json"] as? String,
                           var builder = activeTools[index] {
                            builder.partialJSON += partial
                            activeTools[index] = builder
                        }
                    default:
                        break
                    }
                }

            case "message_delta":
                if let delta = obj["delta"] as? [String: Any],
                   let stop = delta["stop_reason"] as? String {
                    finalStopReason = stop
                }

            case "error":
                if let err = obj["error"] as? [String: Any],
                   let msg = err["message"] as? String {
                    throw AIProtocolError.httpError(statusCode: 500, message: msg)
                }

            default:
                break
            }
        }

        if !activeTools.isEmpty {
            let calls = activeTools.keys.sorted().compactMap { idx -> AIToolCallRequest? in
                guard let builder = activeTools[idx], !builder.name.isEmpty else { return nil }
                let args = builder.partialJSON.trimmingCharacters(in: .whitespacesAndNewlines)
                return AIToolCallRequest(
                    id: builder.id,
                    name: builder.name,
                    argumentsJSON: args.isEmpty ? "{}" : args
                )
            }
            if !calls.isEmpty {
                continuation.yield(.toolCallsReady(calls))
            }
        }

        continuation.yield(.finished(stopReason: finalStopReason))
    }

    // MARK: - Google Gemini Native `streamGenerateContent?alt=sse`

    public static func geminiStreamEndpointURL(baseURL rawBaseURL: String, model: String) -> URL? {
        var base = AIModelDiscoveryService.normalizedBaseURL(rawBaseURL)
        guard !base.isEmpty, let parsed = URL(string: base), parsed.host != nil else {
            return nil
        }
        let path = parsed.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        if path.isEmpty {
            base += "/v1beta"
        }
        let cleanModel = model.hasPrefix("models/") ? String(model.dropFirst("models/".count)) : model
        let encodedModel = cleanModel.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? cleanModel
        return URL(string: "\(base)/models/\(encodedModel):streamGenerateContent?alt=sse")
    }

    private func streamGemini(
        provider: AIProviderConfig,
        apiKey: String,
        messages: [AIWireMessage],
        tools: [AIWireToolSchema],
        temperature: Double?,
        maxTokens: Int?,
        continuation: AsyncThrowingStream<AIProtocolStreamEvent, Error>.Continuation
    ) async throws {
        guard let url = Self.geminiStreamEndpointURL(baseURL: provider.baseURL, model: provider.model) else {
            throw AIProtocolError.invalidEndpointURL(provider.baseURL)
        }

        var systemParts: [String] = []
        var contents: [[String: Any]] = []

        var i = 0
        while i < messages.count {
            let msg = messages[i]
            switch msg.role {
            case .system:
                if !msg.content.isEmpty { systemParts.append(msg.content) }
                i += 1
            case .user:
                contents.append([
                    "role": "user",
                    "parts": [["text": msg.content]]
                ])
                i += 1
            case .assistant:
                var parts: [[String: Any]] = []
                if !msg.content.isEmpty {
                    parts.append(["text": msg.content])
                }
                for call in msg.toolCalls {
                    var part: [String: Any] = [
                        "functionCall": [
                            "name": call.name,
                            "args": parseJSONDict(call.argumentsJSON)
                        ]
                    ]
                    // Preserve thoughtSignature directly or from bounded LRU cache!
                    let sig: String?
                    if let inlineSig = call.thoughtSignature, !inlineSig.isEmpty {
                        sig = inlineSig
                    } else {
                        sig = await geminiSignatureCache.signature(forToolCallId: call.id)
                    }
                    if let sig, !sig.isEmpty {
                        part["thoughtSignature"] = sig
                    }
                    parts.append(part)
                }
                if parts.isEmpty {
                    parts.append(["text": ""])
                }
                contents.append([
                    "role": "model",
                    "parts": parts
                ])
                i += 1
            case .tool:
                // Merge consecutive tool results into a single Gemini user turn
                var fnResponseParts: [[String: Any]] = []
                while i < messages.count && messages[i].role == .tool {
                    let toolMsg = messages[i]
                    let responseBody = parseJSONResponseObject(toolMsg.content)
                    fnResponseParts.append([
                        "functionResponse": [
                            "name": toolMsg.toolName ?? "tool",
                            "response": responseBody
                        ]
                    ])
                    i += 1
                }
                contents.append([
                    "role": "user",
                    "parts": fnResponseParts
                ])
            }
        }

        var payload: [String: Any] = [
            "contents": contents
        ]
        if !systemParts.isEmpty {
            payload["systemInstruction"] = [
                "parts": [["text": systemParts.joined(separator: "\n\n")]]
            ]
        }

        var generationConfig: [String: Any] = [:]
        if let temperature { generationConfig["temperature"] = temperature }
        if let maxTokens { generationConfig["maxOutputTokens"] = maxTokens }
        if provider.reasoningEffort != .auto {
            let thinkingBudget: Int
            switch provider.reasoningEffort {
            case .low: thinkingBudget = 1024
            case .medium: thinkingBudget = 4096
            case .high: thinkingBudget = 8192
            case .auto: thinkingBudget = 0
            }
            generationConfig["thinkingConfig"] = [
                "includeThoughts": true,
                "thinkingBudget": thinkingBudget
            ]
        } else if provider.model.lowercased().contains("2.5") || provider.model.lowercased().contains("thinking") {
            generationConfig["thinkingConfig"] = [
                "includeThoughts": true
            ]
        }
        if !generationConfig.isEmpty {
            payload["generationConfig"] = generationConfig
        }

        if !tools.isEmpty {
            let declarations = tools.map { tool -> [String: Any] in
                [
                    "name": tool.name,
                    "description": tool.description,
                    "parameters": sanitizeSchemaForGemini(tool.parametersObject())
                ]
            }
            payload["tools"] = [["functionDeclarations": declarations]]
        }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("text/event-stream", forHTTPHeaderField: "Accept")
        request.setValue(apiKey, forHTTPHeaderField: "x-goog-api-key")
        request.httpBody = try encodeJSONObject(payload)

        let session = sessionFactory.sharedSession()
        let (bytes, rawResponse) = try await session.bytes(for: request)
        guard let httpResponse = rawResponse as? HTTPURLResponse else {
            throw AIProtocolError.invalidResponse
        }
        guard (200...299).contains(httpResponse.statusCode) else {
            let errBody = try await readAllText(from: bytes)
            throw AIProtocolError.httpError(statusCode: httpResponse.statusCode, message: errBody)
        }

        var collectedToolCalls: [AIToolCallRequest] = []
        var finalStopReason: String?

        for try await rawLine in bytes.lines {
            try Task.checkCancellation()
            let line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
            guard line.hasPrefix("data:") else { continue }
            let dataStr = line.dropFirst(5).trimmingCharacters(in: .whitespaces)
            guard !dataStr.isEmpty,
                  let jsonData = dataStr.data(using: .utf8),
                  let obj = try? JSONSerialization.jsonObject(with: jsonData) as? [String: Any],
                  let candidates = obj["candidates"] as? [[String: Any]],
                  let firstCandidate = candidates.first else {
                continue
            }

            if let finish = firstCandidate["finishReason"] as? String, !finish.isEmpty {
                finalStopReason = finish
            }

            guard let content = firstCandidate["content"] as? [String: Any],
                  let parts = content["parts"] as? [[String: Any]] else {
                continue
            }

            for part in parts {
                let isThought = (part["thought"] as? Bool) ?? false
                if let text = part["text"] as? String, !text.isEmpty {
                    if isThought {
                        // Surface Gemini thought parts directly into collapsible thinking UI!
                        continuation.yield(.reasoningDelta(text))
                    } else {
                        continuation.yield(.textDelta(text))
                    }
                }

                if let functionCall = part["functionCall"] as? [String: Any],
                   let name = functionCall["name"] as? String, !name.isEmpty {
                    let argsObj = (functionCall["args"] as? [String: Any]) ?? [:]
                    let argsJSON = serializeJSONString(argsObj)
                    let callId = "gemini_\(UUID().uuidString.prefix(12))"
                    let signature = (part["thoughtSignature"] as? String)
                        ?? (part["thought_signature"] as? String)
                        ?? (functionCall["thoughtSignature"] as? String)
                        ?? (functionCall["thought_signature"] as? String)

                    if let signature, !signature.isEmpty {
                        await geminiSignatureCache.store(signature: signature, forToolCallId: callId)
                    }

                    collectedToolCalls.append(AIToolCallRequest(
                        id: callId,
                        name: name,
                        argumentsJSON: argsJSON,
                        thoughtSignature: signature
                    ))
                }
            }
        }

        if !collectedToolCalls.isEmpty {
            continuation.yield(.toolCallsReady(collectedToolCalls))
        }
        continuation.yield(.finished(stopReason: finalStopReason))
    }

    // MARK: - JSON Helpers

    private func encodeJSONObject(_ object: [String: Any]) throws -> Data {
        do {
            return try JSONSerialization.data(withJSONObject: object, options: [])
        } catch {
            throw AIProtocolError.serializationError(error.localizedDescription)
        }
    }

    private func parseJSONDict(_ json: String) -> [String: Any] {
        guard let data = json.data(using: .utf8),
              let dict = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return [:]
        }
        return dict
    }

    private func parseJSONResponseObject(_ text: String) -> [String: Any] {
        if let data = text.data(using: .utf8),
           let dict = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            return dict
        }
        return ["result": text]
    }

    private func serializeJSONString(_ dict: [String: Any]) -> String {
        guard let data = try? JSONSerialization.data(withJSONObject: dict, options: [.sortedKeys]),
              let str = String(data: data, encoding: .utf8) else {
            return "{}"
        }
        return str
    }

    /// Removes JSON Schema keywords that Gemini's OpenAPI subset rejects (like `additionalProperties`).
    private func sanitizeSchemaForGemini(_ schema: [String: Any]) -> [String: Any] {
        var result: [String: Any] = [:]
        for (key, value) in schema {
            if key == "additionalProperties" || key == "$schema" {
                continue
            }
            if let subDict = value as? [String: Any] {
                result[key] = sanitizeSchemaForGemini(subDict)
            } else if let array = value as? [[String: Any]] {
                result[key] = array.map { sanitizeSchemaForGemini($0) }
            } else {
                result[key] = value
            }
        }
        return result
    }

    private func readAllText(from bytes: URLSession.AsyncBytes) async throws -> String {
        var data = Data()
        for try await byte in bytes {
            data.append(byte)
            if data.count >= 65_536 { break }
        }
        return String(data: data, encoding: .utf8) ?? ""
    }
}
