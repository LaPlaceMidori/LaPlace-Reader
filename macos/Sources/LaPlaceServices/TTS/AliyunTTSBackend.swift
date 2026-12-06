import CryptoKit
import Foundation
import LaPlaceCore

/// Alibaba Cloud Intelligent Speech Interaction (NLS) REST TTS backend.
///
/// Implements official Alibaba Cloud POP HMAC-SHA1 signature (`CreateToken` at
/// `nls-meta.cn-shanghai.aliyuncs.com`) with actor-synchronized token caching (refreshed 300s
/// before expiry) and HTTPS REST MP3 synthesis.
public actor AliyunTTSBackend: OnlineTTSBackendProtocol {
    public static let defaultEndpoint = "https://nls-gateway-cn-shanghai.aliyuncs.com/stream/v1/tts"
    public static let defaultVoice = "xiaoyun"
    private static let tokenHost = "nls-meta.cn-shanghai.aliyuncs.com"
    private static let tokenRegionId = "cn-shanghai"
    private static let tokenRefreshBufferSeconds: TimeInterval = 300

    public nonisolated let engineKind: TTSEngineKind = .aliyun
    private let sessionFactory: NetworkSessionFactory
    private let keychain: KeychainStore

    private var cachedToken: String?
    private var tokenExpireTimestamp: TimeInterval = 0
    private var cachedAccessKeyId: String?

    public init(
        sessionFactory: NetworkSessionFactory = NetworkSessionFactory(),
        keychain: KeychainStore = .shared
    ) {
        self.sessionFactory = sessionFactory
        self.keychain = keychain
    }

    /// Maps unified rate/pitch (`0.5...2.0`, `1.0` = neutral) into Aliyun NLS `[-500, 500]` range.
    public static func toAliyunScale(_ value: Double) -> Int {
        let scaled = Int(((value - 1.0) * 500.0).rounded())
        return min(max(scaled, -500), 500)
    }

    public func synthesize(
        text: String,
        config: TTSBackendConfig,
        rate: Double,
        pitch: Double
    ) async throws -> Data {
        let appKey = config.appKey.trimmingCharacters(in: .whitespacesAndNewlines)
        let accessKeyId = (try? keychain.getString(forKey: config.apiKeyRef))?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let accessKeySecret = (try? keychain.getString(forKey: config.secondarySecretRef))?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""

        guard !appKey.isEmpty else {
            throw OnlineTTSError.missingConfiguration("缺少阿里云智能语音 AppKey。")
        }
        guard !accessKeyId.isEmpty else {
            throw OnlineTTSError.missingConfiguration("缺少阿里云 AccessKey ID。")
        }
        guard !accessKeySecret.isEmpty else {
            throw OnlineTTSError.missingConfiguration("缺少阿里云 AccessKey Secret。")
        }

        let token = try await ensureToken(accessKeyId: accessKeyId, accessKeySecret: accessKeySecret)
        let endpointString = config.endpointURL.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? Self.defaultEndpoint
            : config.endpointURL.trimmingCharacters(in: .whitespacesAndNewlines)

        guard let url = URL(string: endpointString), url.host != nil else {
            throw OnlineTTSError.invalidEndpoint(endpointString)
        }

        let voice = config.voiceId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? Self.defaultVoice
            : config.voiceId.trimmingCharacters(in: .whitespacesAndNewlines)

        let bodyDict: [String: Any] = [
            "appkey": appKey,
            "token": token,
            "text": text,
            "format": "mp3",
            "sample_rate": 16000,
            "voice": voice,
            "speech_rate": Self.toAliyunScale(rate),
            "pitch_rate": Self.toAliyunScale(pitch)
        ]

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.timeoutInterval = 15
        request.httpBody = try JSONSerialization.data(withJSONObject: bodyDict)

        let (data, rawResponse) = try await sessionFactory.sharedSession().data(for: request)
        guard let http = rawResponse as? HTTPURLResponse else {
            throw OnlineTTSError.httpError(statusCode: 0, message: "非 HTTP 响应")
        }

        let contentType = http.value(forHTTPHeaderField: "Content-Type")?.lowercased() ?? ""
        if http.statusCode == 200 && (contentType.hasPrefix("audio/") || contentType.contains("mpeg")) {
            guard !data.isEmpty else { throw OnlineTTSError.emptyAudioData }
            return data
        }

        let errBody = String(data: data, encoding: .utf8) ?? ""
        throw OnlineTTSError.httpError(statusCode: http.statusCode, message: errBody)
    }

    public func fetchVoices(config: TTSBackendConfig) async throws -> [TTSVoiceInfo] {
        Self.builtinVoices
    }

    public func invalidateTokenCache() {
        cachedToken = nil
        tokenExpireTimestamp = 0
        cachedAccessKeyId = nil
    }

    // MARK: - POP HMAC-SHA1 Token Signing

    private func ensureToken(accessKeyId: String, accessKeySecret: String) async throws -> String {
        let now = Date().timeIntervalSince1970
        if let token = cachedToken,
           cachedAccessKeyId == accessKeyId,
           now + Self.tokenRefreshBufferSeconds < tokenExpireTimestamp {
            return token
        }

        let signedURL = Self.buildSignedCreateTokenURL(
            accessKeyId: accessKeyId,
            accessKeySecret: accessKeySecret,
            timestamp: Date(),
            nonce: UUID().uuidString
        )

        var request = URLRequest(url: signedURL)
        request.httpMethod = "GET"
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.timeoutInterval = 12

        let (data, rawResponse) = try await sessionFactory.sharedSession().data(for: request)
        guard let http = rawResponse as? HTTPURLResponse else {
            throw OnlineTTSError.tokenFetchFailed("非 HTTP 响应")
        }
        guard http.statusCode == 200 else {
            let body = String(data: data, encoding: .utf8) ?? ""
            throw OnlineTTSError.tokenFetchFailed("HTTP \(http.statusCode)：\(body)")
        }

        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let tokenObj = obj["Token"] as? [String: Any],
              let tokenId = tokenObj["Id"] as? String, !tokenId.isEmpty else {
            let body = String(data: data, encoding: .utf8) ?? ""
            throw OnlineTTSError.tokenFetchFailed("无效的令牌响应：\(body)")
        }

        let expire: TimeInterval
        if let intVal = tokenObj["ExpireTime"] as? Int {
            expire = TimeInterval(intVal)
        } else if let dblVal = tokenObj["ExpireTime"] as? Double {
            expire = dblVal
        } else if let strVal = tokenObj["ExpireTime"] as? String, let parsed = Double(strVal) {
            expire = parsed
        } else {
            expire = Date().timeIntervalSince1970 + 3600
        }

        cachedToken = tokenId
        tokenExpireTimestamp = expire
        cachedAccessKeyId = accessKeyId
        return tokenId
    }

    /// Builds a POP-signed `CreateToken` URL (exposed as `public static` for deterministic unit testing).
    public static func buildSignedCreateTokenURL(
        accessKeyId: String,
        accessKeySecret: String,
        timestamp: Date,
        nonce: String
    ) -> URL {
        let isoFormatter = DateFormatter()
        isoFormatter.locale = Locale(identifier: "en_US_POSIX")
        isoFormatter.timeZone = TimeZone(secondsFromGMT: 0)
        isoFormatter.dateFormat = "yyyy-MM-dd'T'HH:mm:ss'Z'"
        let timestampString = isoFormatter.string(from: timestamp)

        let params: [String: String] = [
            "AccessKeyId": accessKeyId,
            "Action": "CreateToken",
            "Format": "JSON",
            "RegionId": tokenRegionId,
            "SignatureMethod": "HMAC-SHA1",
            "SignatureNonce": nonce,
            "SignatureVersion": "1.0",
            "Timestamp": timestampString,
            "Version": "2019-02-28"
        ]

        let canonicalQuery = params.keys.sorted().map { key in
            "\(popPercentEncode(key))=\(popPercentEncode(params[key]!))"
        }.joined(separator: "&")

        let stringToSign = "GET&\(popPercentEncode("/"))&\(popPercentEncode(canonicalQuery))"
        let signature = signHMACSHA1(stringToSign: stringToSign, secret: "\(accessKeySecret)&")
        let fullURLString = "https://\(tokenHost)/?Signature=\(popPercentEncode(signature))&\(canonicalQuery)"
        return URL(string: fullURLString)!
    }

    public static func popPercentEncode(_ value: String) -> String {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-_.~")
        return value.addingPercentEncoding(withAllowedCharacters: allowed) ?? value
    }

    public static func signHMACSHA1(stringToSign: String, secret: String) -> String {
        let key = SymmetricKey(data: Data(secret.utf8))
        let mac = HMAC<Insecure.SHA1>.authenticationCode(for: Data(stringToSign.utf8), using: key)
        return Data(mac).base64EncodedString()
    }

    // MARK: - Curated Aliyun NLS Voice Catalog

    public static let builtinVoices: [TTSVoiceInfo] = [
        // 普通话通用与听书主播
        TTSVoiceInfo(id: "xiaoyun", name: "小云（标准女声）", languageCode: "zh-CN", gender: "女声", engine: .aliyun, quality: "标准"),
        TTSVoiceInfo(id: "xiaogang", name: "小刚（标准男声）", languageCode: "zh-CN", gender: "男声", engine: .aliyun, quality: "标准"),
        TTSVoiceInfo(id: "ruoxi", name: "若兮（温柔女声）", languageCode: "zh-CN", gender: "女声", engine: .aliyun, quality: "标准"),
        TTSVoiceInfo(id: "siqi", name: "思琪（温柔女声）", languageCode: "zh-CN", gender: "女声", engine: .aliyun, quality: "标准"),
        TTSVoiceInfo(id: "sijia", name: "思佳（标准女声）", languageCode: "zh-CN", gender: "女声", engine: .aliyun, quality: "标准"),
        TTSVoiceInfo(id: "sicheng", name: "思诚（标准男声）", languageCode: "zh-CN", gender: "男声", engine: .aliyun, quality: "标准"),
        TTSVoiceInfo(id: "aiqi", name: "艾琪（温柔女声）", languageCode: "zh-CN", gender: "女声", engine: .aliyun, quality: "神经网络"),
        TTSVoiceInfo(id: "aijia", name: "艾佳（标准女声）", languageCode: "zh-CN", gender: "女声", engine: .aliyun, quality: "神经网络"),
        TTSVoiceInfo(id: "aicheng", name: "艾诚（标准男声）", languageCode: "zh-CN", gender: "男声", engine: .aliyun, quality: "神经网络"),
        TTSVoiceInfo(id: "aida", name: "艾达（标准男声）", languageCode: "zh-CN", gender: "男声", engine: .aliyun, quality: "神经网络"),
        TTSVoiceInfo(id: "ninger", name: "宁儿（标准女声）", languageCode: "zh-CN", gender: "女声", engine: .aliyun, quality: "标准"),
        TTSVoiceInfo(id: "ruilin", name: "瑞琳（标准女声）", languageCode: "zh-CN", gender: "女声", engine: .aliyun, quality: "标准"),
        TTSVoiceInfo(id: "zhiqi", name: "知琪（温柔女声）", languageCode: "zh-CN", gender: "女声", engine: .aliyun, quality: "精品"),
        TTSVoiceInfo(id: "zhichu", name: "知厨（舌尖男声）", languageCode: "zh-CN", gender: "男声", engine: .aliyun, quality: "精品"),
        TTSVoiceInfo(id: "zhide", name: "知德（新闻男声）", languageCode: "zh-CN", gender: "男声", engine: .aliyun, quality: "精品"),
        TTSVoiceInfo(id: "zhijia", name: "知佳（标准女声）", languageCode: "zh-CN", gender: "女声", engine: .aliyun, quality: "精品"),
        TTSVoiceInfo(id: "zhiru", name: "知茹（新闻女声）", languageCode: "zh-CN", gender: "女声", engine: .aliyun, quality: "精品"),
        TTSVoiceInfo(id: "zhiqian", name: "知倩（资讯女声）", languageCode: "zh-CN", gender: "女声", engine: .aliyun, quality: "精品"),
        TTSVoiceInfo(id: "zhifei", name: "知飞（激昂解说）", languageCode: "zh-CN", gender: "男声", engine: .aliyun, quality: "精品"),
        TTSVoiceInfo(id: "zhilun", name: "知伦（悬疑解说）", languageCode: "zh-CN", gender: "男声", engine: .aliyun, quality: "精品"),
        TTSVoiceInfo(id: "zhimiao_emo", name: "知妙（多情感女声）", languageCode: "zh-CN", gender: "女声", engine: .aliyun, quality: "多情感"),
        TTSVoiceInfo(id: "zhimi_emo", name: "知米（多情感女声）", languageCode: "zh-CN", gender: "女声", engine: .aliyun, quality: "多情感"),
        TTSVoiceInfo(id: "zhiyan_emo", name: "知燕（多情感女声）", languageCode: "zh-CN", gender: "女声", engine: .aliyun, quality: "多情感"),
        TTSVoiceInfo(id: "zhibei_emo", name: "知贝（多情感童声）", languageCode: "zh-CN", gender: "女声", engine: .aliyun, quality: "多情感"),
        TTSVoiceInfo(id: "zhitian_emo", name: "知甜（多情感女声）", languageCode: "zh-CN", gender: "女声", engine: .aliyun, quality: "多情感"),
        TTSVoiceInfo(id: "zhifeng_emo", name: "知锋（多情感男声）", languageCode: "zh-CN", gender: "男声", engine: .aliyun, quality: "多情感"),
        TTSVoiceInfo(id: "zhibing_emo", name: "知冰（多情感男声）", languageCode: "zh-CN", gender: "男声", engine: .aliyun, quality: "多情感"),
        // 方言
        TTSVoiceInfo(id: "shanshan", name: "姗姗（粤语女声）", languageCode: "zh-HK", gender: "女声", engine: .aliyun, quality: "神经网络"),
        TTSVoiceInfo(id: "jiajia", name: "佳佳（粤语女声）", languageCode: "zh-HK", gender: "女声", engine: .aliyun, quality: "神经网络"),
        TTSVoiceInfo(id: "taozi", name: "桃子（粤语女声）", languageCode: "zh-HK", gender: "女声", engine: .aliyun, quality: "神经网络"),
        TTSVoiceInfo(id: "qingqing", name: "青青（台湾话女声）", languageCode: "zh-TW", gender: "女声", engine: .aliyun, quality: "神经网络"),
        TTSVoiceInfo(id: "cuijie", name: "翠姐（东北话女声）", languageCode: "zh-CN", gender: "女声", engine: .aliyun, quality: "神经网络"),
        TTSVoiceInfo(id: "chuangirl", name: "小玥（四川话女声）", languageCode: "zh-CN", gender: "女声", engine: .aliyun, quality: "神经网络"),
        // 外语
        TTSVoiceInfo(id: "luca", name: "Luca（英式英语男声）", languageCode: "en-GB", gender: "男声", engine: .aliyun, quality: "神经网络"),
        TTSVoiceInfo(id: "luna", name: "Luna（英式英语女声）", languageCode: "en-GB", gender: "女声", engine: .aliyun, quality: "神经网络"),
        TTSVoiceInfo(id: "emily", name: "Emily（英式英语女声）", languageCode: "en-GB", gender: "女声", engine: .aliyun, quality: "神经网络"),
        TTSVoiceInfo(id: "eric", name: "Eric（英式英语男声）", languageCode: "en-GB", gender: "男声", engine: .aliyun, quality: "神经网络"),
        TTSVoiceInfo(id: "annie", name: "Annie（美式英语女声）", languageCode: "en-US", gender: "女声", engine: .aliyun, quality: "神经网络"),
        TTSVoiceInfo(id: "andy", name: "Andy（美式英语男声）", languageCode: "en-US", gender: "男声", engine: .aliyun, quality: "神经网络"),
        TTSVoiceInfo(id: "ava", name: "Ava（美式英语女声）", languageCode: "en-US", gender: "女声", engine: .aliyun, quality: "神经网络"),
        TTSVoiceInfo(id: "tomoka", name: "智香（日语女声）", languageCode: "ja-JP", gender: "女声", engine: .aliyun, quality: "神经网络"),
        TTSVoiceInfo(id: "tomoya", name: "智也（日语男声）", languageCode: "ja-JP", gender: "男声", engine: .aliyun, quality: "神经网络"),
        TTSVoiceInfo(id: "kyong", name: "Kyong（韩语女声）", languageCode: "ko-KR", gender: "女声", engine: .aliyun, quality: "神经网络")
    ]
}
