import Foundation

public enum TTSEngineKind: String, Codable, CaseIterable, Hashable, Sendable {
    case system
    case openai
    case azure
    case aliyun

    public var displayName: String {
        switch self {
        case .system: return "macOS 系统语音"
        case .openai: return "OpenAI TTS"
        case .azure: return "微软 Azure 语音"
        case .aliyun: return "阿里云智能语音"
        }
    }
}

public struct TTSVoiceInfo: Identifiable, Codable, Hashable, Sendable {
    public var id: String
    public var name: String
    public var languageCode: String
    public var gender: String?
    public var engine: TTSEngineKind
    public var quality: String?

    public init(
        id: String,
        name: String,
        languageCode: String,
        gender: String? = nil,
        engine: TTSEngineKind,
        quality: String? = nil
    ) {
        self.id = id
        self.name = name
        self.languageCode = languageCode
        self.gender = gender
        self.engine = engine
        self.quality = quality
    }
}

public enum TTSPlaybackStatus: String, Codable, CaseIterable, Hashable, Sendable {
    case stopped
    case playing
    case paused
    case buffering

    public var displayName: String {
        switch self {
        case .stopped: return "已停止"
        case .playing: return "朗读中"
        case .paused: return "已暂停"
        case .buffering: return "缓冲中"
        }
    }
}

public struct TTSPlaybackState: Codable, Hashable, Sendable {
    public var status: TTSPlaybackStatus
    public var bookId: Int64?
    public var chapterIndex: Int
    public var sentenceIndex: Int
    public var currentSentenceText: String
    public var rate: Double
    public var pitch: Double
    public var volume: Double
    public var sleepTimerEndDate: Date?
    public var errorMessage: String?

    public init(
        status: TTSPlaybackStatus = .stopped,
        bookId: Int64? = nil,
        chapterIndex: Int = 0,
        sentenceIndex: Int = 0,
        currentSentenceText: String = "",
        rate: Double = 1.0,
        pitch: Double = 1.0,
        volume: Double = 1.0,
        sleepTimerEndDate: Date? = nil,
        errorMessage: String? = nil
    ) {
        self.status = status
        self.bookId = bookId
        self.chapterIndex = chapterIndex
        self.sentenceIndex = sentenceIndex
        self.currentSentenceText = currentSentenceText
        self.rate = rate
        self.pitch = pitch
        self.volume = volume
        self.sleepTimerEndDate = sleepTimerEndDate
        self.errorMessage = errorMessage
    }
}

public struct TTSBackendConfig: Codable, Hashable, Sendable {
    public var engine: TTSEngineKind
    public var voiceId: String
    public var endpointURL: String
    public var region: String
    public var model: String
    public var appKey: String
    public var apiKeyRef: String
    public var secondarySecretRef: String
    public var instructions: String

    public init(
        engine: TTSEngineKind,
        voiceId: String = "",
        endpointURL: String = "",
        region: String = "",
        model: String = "",
        appKey: String = "",
        apiKeyRef: String = "",
        secondarySecretRef: String = "",
        instructions: String = ""
    ) {
        self.engine = engine
        self.voiceId = voiceId
        self.endpointURL = endpointURL
        self.region = region
        self.model = model
        self.appKey = appKey
        self.apiKeyRef = apiKeyRef.isEmpty ? "tts.\(engine.rawValue).apiKey" : apiKeyRef
        self.secondarySecretRef = secondarySecretRef.isEmpty ? "tts.\(engine.rawValue).secret" : secondarySecretRef
        self.instructions = instructions
    }

    public static func defaultConfig(for engine: TTSEngineKind) -> TTSBackendConfig {
        switch engine {
        case .system:
            return TTSBackendConfig(engine: .system)
        case .openai:
            return TTSBackendConfig(
                engine: .openai,
                voiceId: "alloy",
                endpointURL: "https://api.openai.com/v1/audio/speech",
                model: "gpt-4o-mini-tts"
            )
        case .azure:
            return TTSBackendConfig(
                engine: .azure,
                voiceId: "zh-CN-XiaoxiaoNeural",
                region: "eastasia"
            )
        case .aliyun:
            return TTSBackendConfig(
                engine: .aliyun,
                voiceId: "xiaoyun",
                endpointURL: "https://nls-gateway-cn-shanghai.aliyuncs.com/stream/v1/tts"
            )
        }
    }
}
