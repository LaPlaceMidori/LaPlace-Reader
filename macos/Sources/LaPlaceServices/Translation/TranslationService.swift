import CoreServices
import Foundation
import LaPlaceCore

public enum TranslationError: Error, LocalizedError, Sendable {
    case emptyInput
    case missingConfiguration(String)
    case invalidEndpoint(String)
    case httpError(statusCode: Int, message: String)
    case unexpectedResponse(String)
    case nativeLookupUnavailable(String)

    public var errorDescription: String? {
        switch self {
        case .emptyInput:
            return "待翻译的文本不能为空。"
        case .missingConfiguration(let detail):
            return "翻译服务配置缺失：\(detail)"
        case .invalidEndpoint(let raw):
            return "无效的翻译接口地址：“\(raw)”。"
        case .httpError(let code, let message):
            return "翻译接口请求失败（HTTP \(code)）：\(message)"
        case .unexpectedResponse(let detail):
            return "翻译服务返回异常：\(detail)"
        case .nativeLookupUnavailable(let detail):
            return detail
        }
    }
}

/// Configuration for a non-AI translation backend (DeepL, Google Cloud v2, Azure Translator v3).
public struct TranslationBackendConfig: Codable, Hashable, Sendable {
    public var provider: TranslateProviderKind
    public var endpointURL: String
    public var region: String
    public var apiKeyRef: String

    public init(
        provider: TranslateProviderKind,
        endpointURL: String = "",
        region: String = "",
        apiKeyRef: String = ""
    ) {
        self.provider = provider
        self.endpointURL = endpointURL
        self.region = region
        self.apiKeyRef = apiKeyRef.isEmpty ? "translate.\(provider.rawValue).apiKey" : apiKeyRef
    }

    public static func defaultConfig(for provider: TranslateProviderKind) -> TranslationBackendConfig {
        switch provider {
        case .deepl:
            return TranslationBackendConfig(
                provider: .deepl,
                endpointURL: "https://api-free.deepl.com/v2/translate"
            )
        case .google:
            return TranslationBackendConfig(
                provider: .google,
                endpointURL: "https://translation.googleapis.com/language/translate/v2"
            )
        case .azure:
            return TranslationBackendConfig(
                provider: .azure,
                endpointURL: "https://api.cognitive.microsofttranslator.com/translate",
                region: "global"
            )
        case .ai, .appleNative:
            return TranslationBackendConfig(provider: provider)
        }
    }
}

/// Bounded in-memory LRU cache for translations to eliminate redundant network traffic.
public actor TranslationLRUCache {
    private let capacity: Int
    private var entries: [String: String] = [:]
    private var accessOrder: [String] = []

    public init(capacity: Int = 512) {
        self.capacity = max(1, capacity)
    }

    public func get(_ key: String) -> String? {
        guard let value = entries[key] else { return nil }
        accessOrder.removeAll { $0 == key }
        accessOrder.append(key)
        return value
    }

    public func set(_ value: String, forKey key: String) {
        if entries[key] != nil {
            accessOrder.removeAll { $0 == key }
        }
        entries[key] = value
        accessOrder.append(key)
        while accessOrder.count > capacity {
            let oldest = accessOrder.removeFirst()
            entries.removeValue(forKey: oldest)
        }
    }

    public func clear() {
        entries.removeAll()
        accessOrder.removeAll()
    }

    public func count() -> Int {
        entries.count
    }
}

/// Unified Translation Service with bounded LRU cache supporting:
/// - **AI Translate** (streams & propagates real errors — never writes error messages as fake translations!)
/// - **DeepL** (modern `ZH-HANS` / `ZH-HANT` / `EN-US` / `PT-BR` target codes!)
/// - **Google Cloud Translate v2** (POST JSON body with `X-Goog-Api-Key` header — never leaks key in URL!)
/// - **Microsoft Azure Translator v3.0**
/// - **Apple Native macOS Dictionary / Services bridge** (`DCSCopyTextDefinition`)
public final class TranslationService: Sendable {
    private let sessionFactory: NetworkSessionFactory
    private let aiClient: AIProtocolClient
    private let keychain: KeychainStore
    public let cache: TranslationLRUCache

    public init(
        sessionFactory: NetworkSessionFactory = NetworkSessionFactory(),
        aiClient: AIProtocolClient = AIProtocolClient(),
        keychain: KeychainStore = .shared,
        cacheCapacity: Int = 512
    ) {
        self.sessionFactory = sessionFactory
        self.aiClient = aiClient
        self.keychain = keychain
        self.cache = TranslationLRUCache(capacity: cacheCapacity)
    }

    // MARK: - Language Code Mapping Helpers

    /// Maps `TranslationLanguage` to DeepL API v2 language codes.
    /// Fixes Anx Reader's outdated `ZH`/`EN`/`PT` codes by distinguishing `ZH-HANS`, `ZH-HANT`, `EN-US`, `PT-BR`.
    public static func deepLLanguageCode(_ lang: TranslationLanguage, isTarget: Bool) -> String {
        switch lang {
        case .auto:
            return ""
        case .simplifiedChinese:
            return isTarget ? "ZH-HANS" : "ZH"
        case .traditionalChinese:
            return isTarget ? "ZH-HANT" : "ZH"
        case .english:
            return isTarget ? "EN-US" : "EN"
        case .portuguese:
            return isTarget ? "PT-BR" : "PT"
        case .norwegian:
            return "NB"
        default:
            return lang.rawValue.uppercased()
        }
    }

    public static func googleLanguageCode(_ lang: TranslationLanguage) -> String {
        switch lang {
        case .auto: return ""
        case .simplifiedChinese: return "zh-CN"
        case .traditionalChinese: return "zh-TW"
        case .norwegian: return "no"
        default: return lang.rawValue
        }
    }

    public static func azureLanguageCode(_ lang: TranslationLanguage) -> String {
        switch lang {
        case .auto: return ""
        case .simplifiedChinese: return "zh-Hans"
        case .traditionalChinese: return "zh-Hant"
        default: return lang.rawValue
        }
    }

    // MARK: - Request Builders (Pure helpers for deterministic unit tests)

    /// Builds a secure Google Cloud Translate v2 POST `URLRequest`:
    /// API key is placed strictly in `X-Goog-Api-Key` header and text is in JSON body (never URL query!).
    public static func buildGoogleTranslateRequest(
        text: String,
        from: TranslationLanguage,
        to: TranslationLanguage,
        apiKey: String,
        endpointURL: String = "https://translation.googleapis.com/language/translate/v2"
    ) throws -> URLRequest {
        guard let url = URL(string: endpointURL), url.host != nil else {
            throw TranslationError.invalidEndpoint(endpointURL)
        }
        var payload: [String: Any] = [
            "q": [text],
            "target": googleLanguageCode(to),
            "format": "text"
        ]
        if from != .auto {
            payload["source"] = googleLanguageCode(from)
        }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        request.setValue(apiKey, forHTTPHeaderField: "X-Goog-Api-Key")
        request.timeoutInterval = 20
        request.httpBody = try JSONSerialization.data(withJSONObject: payload)
        return request
    }

    public static func buildDeepLRequest(
        text: String,
        from: TranslationLanguage,
        to: TranslationLanguage,
        apiKey: String,
        endpointURL: String = "https://api-free.deepl.com/v2/translate"
    ) throws -> URLRequest {
        guard let url = URL(string: endpointURL), url.host != nil else {
            throw TranslationError.invalidEndpoint(endpointURL)
        }
        var payload: [String: Any] = [
            "text": [text],
            "target_lang": deepLLanguageCode(to, isTarget: true)
        ]
        if from != .auto {
            payload["source_lang"] = deepLLanguageCode(from, isTarget: false)
        }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        request.setValue("DeepL-Auth-Key \(apiKey)", forHTTPHeaderField: "Authorization")
        request.timeoutInterval = 20
        request.httpBody = try JSONSerialization.data(withJSONObject: payload)
        return request
    }

    // MARK: - Unified Translate APIs

    /// Translates `text` once and caches the result in the bounded LRU cache.
    /// Throws real errors on failure (never silently returns error text as a translation!).
    public func translate(
        text: String,
        from: TranslationLanguage,
        to: TranslationLanguage,
        provider: TranslateProviderKind,
        contextText: String? = nil,
        isFullText: Bool = false,
        backendConfig: TranslationBackendConfig? = nil,
        aiProvider: AIProviderConfig? = nil,
        customPromptTemplate: String? = nil,
        bypassCache: Bool = false
    ) async throws -> String {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            throw TranslationError.emptyInput
        }

        let cacheKey = Self.makeCacheKey(
            provider: provider,
            from: from,
            to: to,
            isFullText: isFullText,
            contextText: isFullText ? nil : contextText,
            text: trimmed,
            modelId: aiProvider?.model
        )

        if !bypassCache, let cached = await cache.get(cacheKey) {
            return cached
        }

        let translated: String
        switch provider {
        case .ai:
            guard let aiProvider else {
                throw TranslationError.missingConfiguration("未为 AI 翻译选择有效的 AI 服务商。")
            }
            translated = try await translateWithAI(
                text: trimmed,
                from: from,
                to: to,
                contextText: contextText,
                isFullText: isFullText,
                aiProvider: aiProvider,
                customPromptTemplate: customPromptTemplate
            )
        case .deepl:
            let cfg = backendConfig ?? .defaultConfig(for: .deepl)
            translated = try await translateWithDeepL(text: trimmed, from: from, to: to, config: cfg)
        case .google:
            let cfg = backendConfig ?? .defaultConfig(for: .google)
            translated = try await translateWithGoogle(text: trimmed, from: from, to: to, config: cfg)
        case .azure:
            let cfg = backendConfig ?? .defaultConfig(for: .azure)
            translated = try await translateWithAzure(text: trimmed, from: from, to: to, config: cfg)
        case .appleNative:
            translated = try lookupWithAppleDictionary(text: trimmed)
        }

        await cache.set(translated, forKey: cacheKey)
        return translated
    }

    /// Streams translation output progressively (true token streaming for AI Translate; single yield for REST/Native).
    /// Errors are propagated as stream failures — never yielded as translated text!
    public func translateStream(
        text: String,
        from: TranslationLanguage,
        to: TranslationLanguage,
        provider: TranslateProviderKind,
        contextText: String? = nil,
        isFullText: Bool = false,
        backendConfig: TranslationBackendConfig? = nil,
        aiProvider: AIProviderConfig? = nil,
        customPromptTemplate: String? = nil
    ) -> AsyncThrowingStream<String, Error> {
        AsyncThrowingStream { continuation in
            let task = Task {
                do {
                    let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard !trimmed.isEmpty else {
                        throw TranslationError.emptyInput
                    }

                    let cacheKey = Self.makeCacheKey(
                        provider: provider,
                        from: from,
                        to: to,
                        isFullText: isFullText,
                        contextText: isFullText ? nil : contextText,
                        text: trimmed,
                        modelId: aiProvider?.model
                    )
                    if let cached = await self.cache.get(cacheKey) {
                        continuation.yield(cached)
                        continuation.finish()
                        return
                    }

                    if provider == .ai {
                        guard let aiProvider else {
                            throw TranslationError.missingConfiguration("未为 AI 翻译选择有效的 AI 服务商。")
                        }
                        let prompt = Self.renderAIPrompt(
                            text: trimmed,
                            from: from,
                            to: to,
                            contextText: contextText,
                            isFullText: isFullText,
                            customTemplate: customPromptTemplate
                        )
                        var accumulated = ""
                        let stream = self.aiClient.streamChat(
                            provider: aiProvider,
                            messages: [AIWireMessage(role: .user, content: prompt)],
                            tools: []
                        )
                        for try await event in stream {
                            try Task.checkCancellation()
                            if case .textDelta(let delta) = event {
                                accumulated += delta
                                continuation.yield(accumulated)
                            }
                        }
                        let finalOutput = accumulated.trimmingCharacters(in: .whitespacesAndNewlines)
                        guard !finalOutput.isEmpty else {
                            throw TranslationError.unexpectedResponse("AI 服务返回了空译文。")
                        }
                        await self.cache.set(finalOutput, forKey: cacheKey)
                        continuation.finish()
                    } else {
                        let result = try await self.translate(
                            text: trimmed,
                            from: from,
                            to: to,
                            provider: provider,
                            contextText: contextText,
                            isFullText: isFullText,
                            backendConfig: backendConfig,
                            aiProvider: aiProvider,
                            customPromptTemplate: customPromptTemplate
                        )
                        continuation.yield(result)
                        continuation.finish()
                    }
                } catch {
                    continuation.finish(throwing: error)
                }
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    // MARK: - Provider Implementations

    private func translateWithAI(
        text: String,
        from: TranslationLanguage,
        to: TranslationLanguage,
        contextText: String?,
        isFullText: Bool,
        aiProvider: AIProviderConfig,
        customPromptTemplate: String?
    ) async throws -> String {
        let prompt = Self.renderAIPrompt(
            text: text,
            from: from,
            to: to,
            contextText: contextText,
            isFullText: isFullText,
            customTemplate: customPromptTemplate
        )
        var accumulated = ""
        let stream = aiClient.streamChat(
            provider: aiProvider,
            messages: [AIWireMessage(role: .user, content: prompt)],
            tools: []
        )
        for try await event in stream {
            try Task.checkCancellation()
            if case .textDelta(let delta) = event {
                accumulated += delta
            }
        }
        let cleaned = accumulated.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleaned.isEmpty else {
            throw TranslationError.unexpectedResponse("AI 服务返回了空译文。")
        }
        return cleaned
    }

    private func translateWithDeepL(
        text: String,
        from: TranslationLanguage,
        to: TranslationLanguage,
        config: TranslationBackendConfig
    ) async throws -> String {
        let apiKey = (try? keychain.getString(forKey: config.apiKeyRef))?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        guard !apiKey.isEmpty else {
            throw TranslationError.missingConfiguration("尚未配置 DeepL 的 API Key。")
        }
        let endpoint = config.endpointURL.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? "https://api-free.deepl.com/v2/translate"
            : config.endpointURL.trimmingCharacters(in: .whitespacesAndNewlines)

        let request = try Self.buildDeepLRequest(
            text: text,
            from: from,
            to: to,
            apiKey: apiKey,
            endpointURL: endpoint
        )
        let (data, rawResponse) = try await sessionFactory.sharedSession().data(for: request)
        guard let http = rawResponse as? HTTPURLResponse else {
            throw TranslationError.unexpectedResponse("DeepL 返回了非 HTTP 响应。")
        }
        guard (200...299).contains(http.statusCode) else {
            let body = String(data: data, encoding: .utf8) ?? ""
            throw TranslationError.httpError(statusCode: http.statusCode, message: body)
        }
        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let translations = obj["translations"] as? [[String: Any]],
              let first = translations.first?["text"] as? String else {
            throw TranslationError.unexpectedResponse("DeepL 响应中缺少 translations[0].text 字段。")
        }
        return first
    }

    private func translateWithGoogle(
        text: String,
        from: TranslationLanguage,
        to: TranslationLanguage,
        config: TranslationBackendConfig
    ) async throws -> String {
        let apiKey = (try? keychain.getString(forKey: config.apiKeyRef))?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        guard !apiKey.isEmpty else {
            throw TranslationError.missingConfiguration("尚未配置谷歌翻译的 API Key。")
        }
        let endpoint = config.endpointURL.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? "https://translation.googleapis.com/language/translate/v2"
            : config.endpointURL.trimmingCharacters(in: .whitespacesAndNewlines)

        let request = try Self.buildGoogleTranslateRequest(
            text: text,
            from: from,
            to: to,
            apiKey: apiKey,
            endpointURL: endpoint
        )
        let (data, rawResponse) = try await sessionFactory.sharedSession().data(for: request)
        guard let http = rawResponse as? HTTPURLResponse else {
            throw TranslationError.unexpectedResponse("谷歌翻译返回了非 HTTP 响应。")
        }
        guard (200...299).contains(http.statusCode) else {
            let body = String(data: data, encoding: .utf8) ?? ""
            throw TranslationError.httpError(statusCode: http.statusCode, message: body)
        }
        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let dataDict = obj["data"] as? [String: Any],
              let translations = dataDict["translations"] as? [[String: Any]],
              let translatedText = translations.first?["translatedText"] as? String else {
            throw TranslationError.unexpectedResponse("谷歌翻译响应中缺少 data.translations[0].translatedText 字段。")
        }
        return translatedText
    }

    private func translateWithAzure(
        text: String,
        from: TranslationLanguage,
        to: TranslationLanguage,
        config: TranslationBackendConfig
    ) async throws -> String {
        let apiKey = (try? keychain.getString(forKey: config.apiKeyRef))?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        guard !apiKey.isEmpty else {
            throw TranslationError.missingConfiguration("尚未配置微软 Azure 翻译订阅密钥。")
        }
        let baseEndpoint = config.endpointURL.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? "https://api.cognitive.microsofttranslator.com/translate"
            : config.endpointURL.trimmingCharacters(in: .whitespacesAndNewlines)

        guard var comps = URLComponents(string: baseEndpoint) else {
            throw TranslationError.invalidEndpoint(baseEndpoint)
        }
        var queryItems = [
            URLQueryItem(name: "api-version", value: "3.0"),
            URLQueryItem(name: "to", value: Self.azureLanguageCode(to))
        ]
        if from != .auto {
            queryItems.append(URLQueryItem(name: "from", value: Self.azureLanguageCode(from)))
        }
        comps.queryItems = queryItems
        guard let url = comps.url else {
            throw TranslationError.invalidEndpoint(baseEndpoint)
        }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        request.setValue(apiKey, forHTTPHeaderField: "Ocp-Apim-Subscription-Key")
        let trimmedRegion = config.region.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmedRegion.isEmpty && trimmedRegion.lowercased() != "global" {
            request.setValue(trimmedRegion, forHTTPHeaderField: "Ocp-Apim-Subscription-Region")
        }
        request.timeoutInterval = 20
        request.httpBody = try JSONSerialization.data(withJSONObject: [["Text": text]])

        let (data, rawResponse) = try await sessionFactory.sharedSession().data(for: request)
        guard let http = rawResponse as? HTTPURLResponse else {
            throw TranslationError.unexpectedResponse("微软 Azure 翻译返回了非 HTTP 响应。")
        }
        guard (200...299).contains(http.statusCode) else {
            let body = String(data: data, encoding: .utf8) ?? ""
            throw TranslationError.httpError(statusCode: http.statusCode, message: body)
        }
        guard let list = try? JSONSerialization.jsonObject(with: data) as? [[String: Any]],
              let translations = list.first?["translations"] as? [[String: Any]],
              let translatedText = translations.first?["text"] as? String else {
            throw TranslationError.unexpectedResponse("微软 Azure 翻译响应中缺少 translations 数组。")
        }
        return translatedText
    }

    /// Native macOS CoreServices Dictionary lookup (`DCSCopyTextDefinition`), completely offline.
    public func lookupWithAppleDictionary(text: String) throws -> String {
        let cfText = text as CFString
        let range = CFRange(location: 0, length: CFStringGetLength(cfText))
        if let definition = DCSCopyTextDefinition(nil, cfText, range)?.takeRetainedValue() as String?,
           !definition.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return definition.trimmingCharacters(in: .whitespacesAndNewlines)
        }
        // Try first word if multi-word selection has no phrase definition
        let words = text.split(whereSeparator: { $0.isWhitespace || $0.isPunctuation })
        if let firstWord = words.first, firstWord.count < text.count {
            let cfWord = String(firstWord) as CFString
            let wordRange = CFRange(location: 0, length: CFStringGetLength(cfWord))
            if let def = DCSCopyTextDefinition(nil, cfWord, wordRange)?.takeRetainedValue() as String?,
               !def.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                return def.trimmingCharacters(in: .whitespacesAndNewlines)
            }
        }
        throw TranslationError.nativeLookupUnavailable(
            "未在 macOS 离线系统词典中找到“\(text.prefix(40))”的释义，请改用 AI、DeepL、谷歌或 Azure 进行整句翻译。"
        )
    }

    // MARK: - Helpers

    public static func renderAIPrompt(
        text: String,
        from: TranslationLanguage,
        to: TranslationLanguage,
        contextText: String?,
        isFullText: Bool,
        customTemplate: String?
    ) -> String {
        let template = (customTemplate?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false)
            ? customTemplate!
            : (isFullText ? BuiltInPromptKind.fullTextTranslate.defaultPrompt : BuiltInPromptKind.translate.defaultPrompt)

        return template
            .replacingOccurrences(of: "{{text}}", with: text)
            .replacingOccurrences(of: "{{from_locale}}", with: from == .auto ? "自动检测" : "\(from.displayName) (\(from.code))")
            .replacingOccurrences(of: "{{to_locale}}", with: "\(to.displayName) (\(to.code))")
            .replacingOccurrences(of: "{{contextText}}", with: contextText?.trimmingCharacters(in: .whitespacesAndNewlines) ?? "")
    }

    private static func makeCacheKey(
        provider: TranslateProviderKind,
        from: TranslationLanguage,
        to: TranslationLanguage,
        isFullText: Bool,
        contextText: String?,
        text: String,
        modelId: String?
    ) -> String {
        "\(provider.rawValue)|\(modelId ?? "")|\(from.rawValue)->\(to.rawValue)|\(isFullText ? "ft" : "sel")|\(contextText ?? "")|\(text)"
    }
}
