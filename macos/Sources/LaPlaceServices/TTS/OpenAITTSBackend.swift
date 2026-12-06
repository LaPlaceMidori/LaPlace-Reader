import Foundation
import LaPlaceCore

public enum OnlineTTSError: Error, LocalizedError, Sendable {
    case missingConfiguration(String)
    case invalidEndpoint(String)
    case httpError(statusCode: Int, message: String)
    case emptyAudioData
    case tokenFetchFailed(String)

    public var errorDescription: String? {
        switch self {
        case .missingConfiguration(let detail):
            return "听书 (TTS) 配置不完整：\(detail)"
        case .invalidEndpoint(let raw):
            return "无效的听书 (TTS) 接口地址：“\(raw)”。"
        case .httpError(let code, let message):
            return "在线语音合成失败（HTTP \(code)）：\(message)"
        case .emptyAudioData:
            return "在线语音服务返回了空音频数据。"
        case .tokenFetchFailed(let detail):
            return "获取语音服务访问令牌失败：\(detail)"
        }
    }
}

/// Protocol shared by all cloud-based MP3 TTS synthesizers (OpenAI, Azure, Aliyun).
public protocol OnlineTTSBackendProtocol: Sendable {
    var engineKind: TTSEngineKind { get }
    func synthesize(
        text: String,
        config: TTSBackendConfig,
        rate: Double,
        pitch: Double
    ) async throws -> Data
    func fetchVoices(config: TTSBackendConfig) async throws -> [TTSVoiceInfo]
}

/// OpenAI-compatible `/v1/audio/speech` TTS backend.
///
/// Fixes Anx Reader's P1 bug (`openai_tts_backend.dart`) by passing the standard numeric
/// `speed` JSON parameter (`0.25...4.0`) directly to the API instead of only embedding it in `instructions`.
public struct OpenAITTSBackend: OnlineTTSBackendProtocol, Sendable {
    public static let defaultEndpoint = "https://api.openai.com/v1/audio/speech"
    public static let defaultModel = "gpt-4o-mini-tts"
    public static let defaultVoice = "alloy"

    public let engineKind: TTSEngineKind = .openai
    private let sessionFactory: NetworkSessionFactory
    private let keychain: KeychainStore

    public init(
        sessionFactory: NetworkSessionFactory = NetworkSessionFactory(),
        keychain: KeychainStore = .shared
    ) {
        self.sessionFactory = sessionFactory
        self.keychain = keychain
    }

    public static let builtinVoices: [TTSVoiceInfo] = [
        TTSVoiceInfo(id: "alloy", name: "Alloy", languageCode: "en-US", engine: .openai),
        TTSVoiceInfo(id: "ash", name: "Ash", languageCode: "en-US", engine: .openai),
        TTSVoiceInfo(id: "ballad", name: "Ballad", languageCode: "en-US", engine: .openai),
        TTSVoiceInfo(id: "coral", name: "Coral", languageCode: "en-US", engine: .openai),
        TTSVoiceInfo(id: "echo", name: "Echo", languageCode: "en-US", engine: .openai),
        TTSVoiceInfo(id: "fable", name: "Fable", languageCode: "en-US", engine: .openai),
        TTSVoiceInfo(id: "nova", name: "Nova", languageCode: "en-US", engine: .openai),
        TTSVoiceInfo(id: "onyx", name: "Onyx", languageCode: "en-US", engine: .openai),
        TTSVoiceInfo(id: "sage", name: "Sage", languageCode: "en-US", engine: .openai),
        TTSVoiceInfo(id: "shimmer", name: "Shimmer", languageCode: "en-US", engine: .openai),
        TTSVoiceInfo(id: "verse", name: "Verse", languageCode: "en-US", engine: .openai)
    ]

    /// Builds the OpenAI `/v1/audio/speech` JSON payload with real numeric `speed` clamped to `[0.25, 4.0]`.
    public static func buildRequestBody(
        text: String,
        voice: String,
        model: String,
        rate: Double,
        instructions: String = ""
    ) -> [String: Any] {
        let clampedSpeed = min(max(rate, 0.25), 4.0)
        let resolvedVoice = voice.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? defaultVoice
            : voice.trimmingCharacters(in: .whitespacesAndNewlines)
        let resolvedModel = model.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? defaultModel
            : model.trimmingCharacters(in: .whitespacesAndNewlines)

        var payload: [String: Any] = [
            "model": resolvedModel,
            "voice": resolvedVoice,
            "input": text,
            "speed": (clampedSpeed * 100).rounded() / 100.0,
            "response_format": "mp3"
        ]
        let trimmedInstructions = instructions.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmedInstructions.isEmpty {
            payload["instructions"] = trimmedInstructions
        }
        return payload
    }

    public func synthesize(
        text: String,
        config: TTSBackendConfig,
        rate: Double,
        pitch: Double
    ) async throws -> Data {
        let apiKey = (try? keychain.getString(forKey: config.apiKeyRef))?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let endpointString = config.endpointURL.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? Self.defaultEndpoint
            : config.endpointURL.trimmingCharacters(in: .whitespacesAndNewlines)

        guard let url = URL(string: endpointString), url.host != nil else {
            throw OnlineTTSError.invalidEndpoint(endpointString)
        }
        let isLocal = url.host == "localhost" || url.host == "127.0.0.1" || url.host == "::1"
        if apiKey.isEmpty && !isLocal {
            throw OnlineTTSError.missingConfiguration("尚未配置 OpenAI TTS 的 API Key。")
        }

        let bodyDict = Self.buildRequestBody(
            text: text,
            voice: config.voiceId,
            model: config.model,
            rate: rate,
            instructions: config.instructions
        )

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        if !apiKey.isEmpty {
            request.setValue("Bearer \(apiKey)", forHTTPHeaderField: "Authorization")
        }
        request.timeoutInterval = 15
        request.httpBody = try JSONSerialization.data(withJSONObject: bodyDict)

        let (data, rawResponse) = try await sessionFactory.sharedSession().data(for: request)
        guard let http = rawResponse as? HTTPURLResponse else {
            throw OnlineTTSError.httpError(statusCode: 0, message: "非 HTTP 响应")
        }
        guard http.statusCode == 200 else {
            let errText = String(data: data, encoding: .utf8) ?? ""
            throw OnlineTTSError.httpError(statusCode: http.statusCode, message: errText)
        }
        guard !data.isEmpty else {
            throw OnlineTTSError.emptyAudioData
        }
        return data
    }

    public func fetchVoices(config: TTSBackendConfig) async throws -> [TTSVoiceInfo] {
        Self.builtinVoices
    }
}
