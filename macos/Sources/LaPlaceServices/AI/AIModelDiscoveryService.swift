import Foundation
import LaPlaceCore

public enum AIModelDiscoveryError: Error, LocalizedError, Sendable {
    case invalidBaseURL(String)
    case httpError(statusCode: Int, message: String)
    case invalidResponse
    case decodingError(String)

    public var errorDescription: String? {
        switch self {
        case .invalidBaseURL(let raw):
            return "无效的 AI 服务地址：“\(raw)”。"
        case .httpError(let code, let message):
            return "获取模型列表失败（HTTP \(code)）：\(message)"
        case .invalidResponse:
            return "获取模型列表时返回了异常响应。"
        case .decodingError(let detail):
            return "无法解析模型列表：\(detail)"
        }
    }
}

/// Discovers available model IDs from OpenAI-compatible, Anthropic Claude, and Google Gemini endpoints.
///
/// Fixes Anx Reader's P1 bug (`ai_model_service.dart`) where `/chat/completions` was NOT stripped
/// before appending `/models`, resulting in HTTP 404 across all built-in OpenAI-compatible providers.
public struct AIModelDiscoveryService: Sendable {
    private let sessionFactory: NetworkSessionFactory
    private let keyRotator: AIKeyRotator

    public init(
        sessionFactory: NetworkSessionFactory = NetworkSessionFactory(),
        keyRotator: AIKeyRotator = AIKeyRotator()
    ) {
        self.sessionFactory = sessionFactory
        self.keyRotator = keyRotator
    }

    /// Strips trailing endpoint suffixes (`/chat/completions`, `/completions`, `/messages`, `/responses`,
    /// `/embeddings`, `/models`, etc.) and trailing slashes so base URLs normalize cleanly.
    public static func normalizedBaseURL(_ rawBaseURL: String) -> String {
        var cleaned = rawBaseURL.trimmingCharacters(in: .whitespacesAndNewlines)
        // Remove query string or fragment if user accidentally pasted a full endpoint URL
        if let queryIdx = cleaned.firstIndex(of: "?") {
            cleaned = String(cleaned[..<queryIdx])
        }
        if let fragIdx = cleaned.firstIndex(of: "#") {
            cleaned = String(cleaned[..<fragIdx])
        }
        while cleaned.hasSuffix("/") {
            cleaned.removeLast()
        }

        // Order matters: longest suffixes first
        let suffixesToStrip = [
            "/chat/completions",
            "/completions",
            "/messages",
            "/responses",
            "/embeddings",
            "/audio/speech",
            "/models"
        ]

        var changed = true
        while changed {
            changed = false
            let lower = cleaned.lowercased()
            for suffix in suffixesToStrip {
                if lower.hasSuffix(suffix) {
                    cleaned = String(cleaned.dropLast(suffix.count))
                    while cleaned.hasSuffix("/") {
                        cleaned.removeLast()
                    }
                    changed = true
                    break
                }
            }
        }

        // Handle Gemini full generateContent path pasted into baseURL, e.g. .../v1beta/models/gemini-2.5-flash:streamGenerateContent
        if let range = cleaned.range(of: #"/models/[^/]+(:[A-Za-z]+)?$"#, options: [.regularExpression, .caseInsensitive]) {
            cleaned.removeSubrange(range)
            while cleaned.hasSuffix("/") {
                cleaned.removeLast()
            }
        }

        return cleaned
    }

    /// Computes the exact `/models` endpoint URL for any `AIProtocol` and raw `baseURL`.
    public static func modelsEndpointURL(baseURL rawBaseURL: String, protocolType: AIProtocol) -> URL? {
        var base = normalizedBaseURL(rawBaseURL)
        guard !base.isEmpty,
              let parsed = URL(string: base),
              let scheme = parsed.scheme?.lowercased(),
              scheme == "http" || scheme == "https",
              parsed.host != nil else {
            return nil
        }

        let path = parsed.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        switch protocolType {
        case .openai:
            // If user entered bare host like `https://api.openai.com` or `http://127.0.0.1:11434`, add `/v1`
            if path.isEmpty {
                base += "/v1"
            }
            return URL(string: "\(base)/models")
        case .claude:
            if path.isEmpty {
                base += "/v1"
            }
            return URL(string: "\(base)/models")
        case .gemini:
            if path.isEmpty {
                base += "/v1beta"
            }
            return URL(string: "\(base)/models")
        }
    }

    /// Fetches and returns sorted unique model IDs from the provider's `/models` endpoint.
    public func fetchModels(for provider: AIProviderConfig) async throws -> [String] {
        guard let url = Self.modelsEndpointURL(baseURL: provider.baseURL, protocolType: provider.protocolType) else {
            throw AIModelDiscoveryError.invalidBaseURL(provider.baseURL)
        }

        let apiKey: String?
        do {
            apiKey = try await keyRotator.selectKey(for: provider).secret
        } catch {
            if AIKeyRotator.isKeylessLocalProvider(provider) {
                apiKey = nil
            } else {
                throw error
            }
        }

        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.timeoutInterval = 20

        if let apiKey, !apiKey.isEmpty {
            switch provider.protocolType {
            case .openai:
                request.setValue("Bearer \(apiKey)", forHTTPHeaderField: "Authorization")
            case .claude:
                request.setValue(apiKey, forHTTPHeaderField: "x-api-key")
                request.setValue("2023-06-01", forHTTPHeaderField: "anthropic-version")
            case .gemini:
                // Send API key in header rather than URL query string to avoid leaking credentials in logs
                request.setValue(apiKey, forHTTPHeaderField: "x-goog-api-key")
            }
        } else if provider.protocolType == .claude {
            request.setValue("2023-06-01", forHTTPHeaderField: "anthropic-version")
        }

        let session = sessionFactory.sharedSession()
        let (data, rawResponse) = try await session.data(for: request)
        guard let httpResponse = rawResponse as? HTTPURLResponse else {
            throw AIModelDiscoveryError.invalidResponse
        }

        guard (200...299).contains(httpResponse.statusCode) else {
            let body = String(data: data, encoding: .utf8) ?? ""
            throw AIModelDiscoveryError.httpError(statusCode: httpResponse.statusCode, message: body)
        }

        return try Self.parseModelIDs(from: data, protocolType: provider.protocolType)
    }

    /// Parses model IDs from OpenAI, Anthropic, Gemini, or Ollama `/models` JSON responses.
    public static func parseModelIDs(from data: Data, protocolType: AIProtocol) throws -> [String] {
        guard let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            if let arr = try JSONSerialization.jsonObject(with: data) as? [[String: Any]] {
                let ids = arr.compactMap { $0["id"] as? String ?? $0["name"] as? String }
                return Array(Set(ids)).sorted()
            }
            throw AIModelDiscoveryError.decodingError("顶层 JSON 不是对象或数组。")
        }

        var ids: [String] = []
        switch protocolType {
        case .openai, .claude:
            if let dataList = obj["data"] as? [[String: Any]] {
                for item in dataList {
                    if let id = item["id"] as? String, !id.isEmpty {
                        ids.append(id)
                    }
                }
            } else if let modelsList = obj["models"] as? [[String: Any]] {
                for item in modelsList {
                    if let id = (item["id"] as? String) ?? (item["name"] as? String), !id.isEmpty {
                        ids.append(id)
                    }
                }
            }
        case .gemini:
            if let modelsList = obj["models"] as? [[String: Any]] {
                for item in modelsList {
                    if var name = item["name"] as? String, !name.isEmpty {
                        if name.hasPrefix("models/") {
                            name = String(name.dropFirst("models/".count))
                        }
                        // Only keep models supporting generateContent when field is provided
                        if let methods = item["supportedGenerationMethods"] as? [String],
                           !methods.isEmpty,
                           !methods.contains("generateContent") {
                            continue
                        }
                        ids.append(name)
                    }
                }
            }
        }

        return Array(Set(ids)).sorted()
    }
}
