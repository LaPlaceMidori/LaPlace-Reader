import Foundation
import LaPlaceCore

/// Microsoft Azure Cognitive Services Speech TTS backend.
///
/// Fixes Anx Reader's P1 bug (`azure_tts_backend.dart`) where raw unescaped book text was
/// concatenated directly into SSML XML, causing HTTP 400 failures on any sentence containing
/// `&`, `<`, `>`, `"`, or `'`.
public struct AzureTTSBackend: OnlineTTSBackendProtocol, Sendable {
    public static let defaultVoice = "zh-CN-XiaoxiaoNeural"
    public static let defaultRegion = "eastasia"

    public let engineKind: TTSEngineKind = .azure
    private let sessionFactory: NetworkSessionFactory
    private let keychain: KeychainStore

    public init(
        sessionFactory: NetworkSessionFactory = NetworkSessionFactory(),
        keychain: KeychainStore = .shared
    ) {
        self.sessionFactory = sessionFactory
        self.keychain = keychain
    }

    public static let fallbackVoices: [TTSVoiceInfo] = [
        TTSVoiceInfo(id: "zh-CN-XiaoxiaoNeural", name: "晓晓（普通话女声）", languageCode: "zh-CN", gender: "女声", engine: .azure, quality: "神经网络"),
        TTSVoiceInfo(id: "zh-CN-YunxiNeural", name: "云希（普通话男声）", languageCode: "zh-CN", gender: "男声", engine: .azure, quality: "神经网络"),
        TTSVoiceInfo(id: "zh-CN-YunyangNeural", name: "云扬（普通话男声）", languageCode: "zh-CN", gender: "男声", engine: .azure, quality: "神经网络"),
        TTSVoiceInfo(id: "zh-CN-XiaoyiNeural", name: "晓伊（普通话女声）", languageCode: "zh-CN", gender: "女声", engine: .azure, quality: "神经网络"),
        TTSVoiceInfo(id: "zh-TW-HsiaoChenNeural", name: "晓臻（台湾女声）", languageCode: "zh-TW", gender: "女声", engine: .azure, quality: "神经网络"),
        TTSVoiceInfo(id: "en-US-JennyNeural", name: "Jenny（美式英语女声）", languageCode: "en-US", gender: "女声", engine: .azure, quality: "神经网络"),
        TTSVoiceInfo(id: "en-US-GuyNeural", name: "Guy（美式英语男声）", languageCode: "en-US", gender: "男声", engine: .azure, quality: "神经网络"),
        TTSVoiceInfo(id: "en-US-AriaNeural", name: "Aria（美式英语女声）", languageCode: "en-US", gender: "女声", engine: .azure, quality: "神经网络"),
        TTSVoiceInfo(id: "en-GB-SoniaNeural", name: "Sonia（英式英语女声）", languageCode: "en-GB", gender: "女声", engine: .azure, quality: "神经网络"),
        TTSVoiceInfo(id: "ja-JP-NanamiNeural", name: "七海（日语女声）", languageCode: "ja-JP", gender: "女声", engine: .azure, quality: "神经网络")
    ]

    /// Properly escapes XML entities (`&`, `<`, `>`, `"`, `'`) and strips illegal XML 1.0 control chars.
    public static func escapeXML(_ input: String) -> String {
        var result = ""
        result.reserveCapacity(input.count + 16)
        for scalar in input.unicodeScalars {
            switch scalar {
            case "&":
                result.append("&amp;")
            case "<":
                result.append("&lt;")
            case ">":
                result.append("&gt;")
            case "\"":
                result.append("&quot;")
            case "'":
                result.append("&apos;")
            default:
                // Strip illegal XML 1.0 control characters (keep tab, LF, CR)
                let v = scalar.value
                if v == 0x09 || v == 0x0A || v == 0x0D || v >= 0x20 {
                    result.unicodeScalars.append(scalar)
                }
            }
        }
        return result
    }

    /// Infers BCP-47 locale from an Azure voice short name like `zh-CN-XiaoxiaoNeural` -> `zh-CN`.
    public static func inferLocale(fromVoice voice: String) -> String {
        let parts = voice.split(separator: "-")
        if parts.count >= 2 {
            return "\(parts[0])-\(parts[1])"
        }
        return "en-US"
    }

    /// Constructs well-formed, XML-escaped SSML for Azure Speech REST synthesis.
    public static func buildSSML(
        text: String,
        voice: String,
        rate: Double,
        pitch: Double
    ) -> String {
        let resolvedVoice = voice.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? defaultVoice
            : voice.trimmingCharacters(in: .whitespacesAndNewlines)
        let locale = inferLocale(fromVoice: resolvedVoice)
        let ratePercent = Int(((min(max(rate, 0.25), 3.0) - 1.0) * 100.0).rounded())
        let rateStr = ratePercent >= 0 ? "+\(ratePercent)%" : "\(ratePercent)%"

        let pitchPercent = Int(((min(max(pitch, 0.5), 2.0) - 1.0) * 50.0).rounded())
        let pitchStr = pitchPercent >= 0 ? "+\(pitchPercent)%" : "\(pitchPercent)%"

        let escapedText = escapeXML(text)
        let escapedVoice = escapeXML(resolvedVoice)
        let escapedLocale = escapeXML(locale)

        return """
        <speak version='1.0' xml:lang='\(escapedLocale)'>
          <voice xml:lang='\(escapedLocale)' name='\(escapedVoice)'>
            <prosody rate='\(rateStr)' pitch='\(pitchStr)'>\(escapedText)</prosody>
          </voice>
        </speak>
        """
    }

    public func synthesize(
        text: String,
        config: TTSBackendConfig,
        rate: Double,
        pitch: Double
    ) async throws -> Data {
        let key = (try? keychain.getString(forKey: config.apiKeyRef))?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let region = config.region.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !key.isEmpty else {
            throw OnlineTTSError.missingConfiguration("缺少微软 Azure 语音订阅密钥。")
        }
        guard !region.isEmpty else {
            throw OnlineTTSError.missingConfiguration("缺少微软 Azure 语音区域（例如 eastasia、eastus）。")
        }

        let endpoint = "https://\(region).tts.speech.microsoft.com/cognitiveservices/v1"
        guard let url = URL(string: endpoint) else {
            throw OnlineTTSError.invalidEndpoint(endpoint)
        }

        let ssml = Self.buildSSML(text: text, voice: config.voiceId, rate: rate, pitch: pitch)
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue(key, forHTTPHeaderField: "Ocp-Apim-Subscription-Key")
        request.setValue("application/ssml+xml", forHTTPHeaderField: "Content-Type")
        request.setValue("audio-24khz-48kbitrate-mono-mp3", forHTTPHeaderField: "X-Microsoft-OutputFormat")
        request.setValue("LaPlaceReader", forHTTPHeaderField: "User-Agent")
        request.timeoutInterval = 15
        request.httpBody = Data(ssml.utf8)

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
        let key = (try? keychain.getString(forKey: config.apiKeyRef))?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let region = config.region.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !key.isEmpty, !region.isEmpty else {
            return Self.fallbackVoices
        }

        let endpoint = "https://\(region).tts.speech.microsoft.com/cognitiveservices/voices/list"
        guard let url = URL(string: endpoint) else {
            return Self.fallbackVoices
        }

        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.setValue(key, forHTTPHeaderField: "Ocp-Apim-Subscription-Key")
        request.timeoutInterval = 15

        let (data, rawResponse) = try await sessionFactory.sharedSession().data(for: request)
        guard let http = rawResponse as? HTTPURLResponse, http.statusCode == 200,
              let list = try? JSONSerialization.jsonObject(with: data) as? [[String: Any]] else {
            return Self.fallbackVoices
        }

        let parsed: [TTSVoiceInfo] = list.compactMap { item in
            guard let shortName = item["ShortName"] as? String, !shortName.isEmpty else { return nil }
            let localName = (item["LocalName"] as? String) ?? (item["DisplayName"] as? String) ?? shortName
            let locale = (item["Locale"] as? String) ?? Self.inferLocale(fromVoice: shortName)
            let gender = item["Gender"] as? String
            let voiceType = item["VoiceType"] as? String
            return TTSVoiceInfo(
                id: shortName,
                name: localName,
                languageCode: locale,
                gender: gender,
                engine: .azure,
                quality: voiceType
            )
        }
        return parsed.isEmpty ? Self.fallbackVoices : parsed
    }
}
