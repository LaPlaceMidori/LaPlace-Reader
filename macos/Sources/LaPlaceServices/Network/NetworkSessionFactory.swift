import Foundation
import LaPlaceCore
import Security

/// Snapshot of network proxy and scoped custom CA certificate settings.
/// Can be constructed directly in tests or bridged from `LaPlaceCore.NetworkPreferences`.
public struct NetworkClientConfig: Sendable, Equatable, Codable {
    public var httpProxyEnabled: Bool
    public var httpProxyHost: String
    public var httpProxyPort: Int
    public var httpProxyUsername: String?
    public var httpProxyPassword: String?
    public var customCACertificatePaths: [String]
    public var customCAAllowedHosts: [String]
    public var requestTimeoutSeconds: TimeInterval
    public var resourceTimeoutSeconds: TimeInterval

    public init(
        httpProxyEnabled: Bool = false,
        httpProxyHost: String = "",
        httpProxyPort: Int = 7890,
        httpProxyUsername: String? = nil,
        httpProxyPassword: String? = nil,
        customCACertificatePaths: [String] = [],
        customCAAllowedHosts: [String] = [],
        requestTimeoutSeconds: TimeInterval = 60,
        resourceTimeoutSeconds: TimeInterval = 300
    ) {
        self.httpProxyEnabled = httpProxyEnabled
        self.httpProxyHost = httpProxyHost
        self.httpProxyPort = httpProxyPort
        self.httpProxyUsername = httpProxyUsername
        self.httpProxyPassword = httpProxyPassword
        self.customCACertificatePaths = customCACertificatePaths
        self.customCAAllowedHosts = customCAAllowedHosts
        self.requestTimeoutSeconds = requestTimeoutSeconds
        self.resourceTimeoutSeconds = resourceTimeoutSeconds
    }

    public init(preferences: NetworkPreferences, storage: AppStoragePaths = .shared) {
        let certPaths: [String]
        if preferences.customCAEnabled {
            if preferences.customCACertificateFileNames.isEmpty {
                certPaths = storage.listCertificates().map(\.path)
            } else {
                certPaths = preferences.customCACertificateFileNames.map { fileName in
                    if fileName.hasPrefix("/") { return fileName }
                    return storage.certificatesDirectory.appendingPathComponent(fileName).path
                }
            }
        } else {
            certPaths = []
        }

        self.init(
            httpProxyEnabled: preferences.proxyEnabled,
            httpProxyHost: preferences.proxyHost,
            httpProxyPort: preferences.proxyPort,
            customCACertificatePaths: certPaths,
            customCAAllowedHosts: preferences.customCAEnabled ? preferences.customCAAllowedHosts : []
        )
    }
}

/// Loads user-imported `.pem`, `.crt`, or `.cer`/`.der` X.509 certificates as `SecCertificate` objects.
public enum CustomCertificateLoader {
    public static func loadCertificates(fromFilePaths paths: [String]) -> [SecCertificate] {
        var result: [SecCertificate] = []
        for path in paths {
            let trimmed = path.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty,
                  let data = try? Data(contentsOf: URL(fileURLWithPath: trimmed)) else {
                continue
            }
            result.append(contentsOf: parseCertificates(from: data))
        }
        return result
    }

    public static func parseCertificates(from data: Data) -> [SecCertificate] {
        // First try DER directly
        if let cert = SecCertificateCreateWithData(nil, data as CFData) {
            return [cert]
        }

        // Otherwise try PEM blocks (`-----BEGIN CERTIFICATE----- ... -----END CERTIFICATE-----`)
        guard let text = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .ascii) else {
            return []
        }

        let beginMarker = "-----BEGIN CERTIFICATE-----"
        let endMarker = "-----END CERTIFICATE-----"
        var certs: [SecCertificate] = []
        var searchStart = text.startIndex

        while let beginRange = text.range(of: beginMarker, range: searchStart..<text.endIndex),
              let endRange = text.range(of: endMarker, range: beginRange.upperBound..<text.endIndex) {
            let base64Body = text[beginRange.upperBound..<endRange.lowerBound]
                .components(separatedBy: .whitespacesAndNewlines)
                .joined()
            if let derData = Data(base64Encoded: base64Body),
               let cert = SecCertificateCreateWithData(nil, derData as CFData) {
                certs.append(cert)
            }
            searchStart = endRange.upperBound
        }

        return certs
    }
}

/// Scoped TLS trust evaluator that validates server certificates against user-imported CA
/// anchors ONLY for explicitly configured hosts (`allowedHosts`).
///
/// SECURITY: Unlike Anx Reader's dangerous global `badCertificateCallback = (_) => true`,
/// this delegate NEVER globally disables TLS verification. Any host not matching
/// `allowedHosts` (or when no valid custom CA certificates are loaded) falls back to strict
/// system default TLS validation (`.performDefaultHandling`).
public final class ScopedTrustSessionDelegate: NSObject, URLSessionDelegate, URLSessionTaskDelegate, @unchecked Sendable {
    private let customCertificates: [SecCertificate]
    private let allowedHosts: [String]
    private let redirectHandler: (@Sendable (URLSession, URLSessionTask, HTTPURLResponse, URLRequest) -> URLRequest?)?

    public init(
        customCertificates: [SecCertificate],
        allowedHosts: [String],
        redirectHandler: (@Sendable (URLSession, URLSessionTask, HTTPURLResponse, URLRequest) -> URLRequest?)? = nil
    ) {
        self.customCertificates = customCertificates
        self.allowedHosts = allowedHosts
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
            .filter { !$0.isEmpty }
        self.redirectHandler = redirectHandler
        super.init()
    }

    /// Checks whether a host matches any entry in `allowedHosts` (supports exact match or `*.domain.com` wildcard).
    public static func host(_ host: String, matchesAllowed allowedHosts: [String]) -> Bool {
        let normalizedHost = host.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !normalizedHost.isEmpty else { return false }

        for rawPattern in allowedHosts {
            let pattern = rawPattern.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            guard !pattern.isEmpty else { continue }
            if pattern == normalizedHost {
                return true
            }
            if pattern.hasPrefix("*.") {
                let suffix = String(pattern.dropFirst(1)) // ".example.com"
                if normalizedHost.hasSuffix(suffix) && normalizedHost.count > suffix.count {
                    return true
                }
            }
        }
        return false
    }

    public func urlSession(
        _ session: URLSession,
        didReceive challenge: URLAuthenticationChallenge,
        completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
    ) {
        guard challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust,
              let serverTrust = challenge.protectionSpace.serverTrust else {
            completionHandler(.performDefaultHandling, nil)
            return
        }

        let host = challenge.protectionSpace.host
        guard !customCertificates.isEmpty,
              Self.host(host, matchesAllowed: allowedHosts) else {
            // Strict system default TLS verification for all non-allowlisted hosts
            completionHandler(.performDefaultHandling, nil)
            return
        }

        // Attach user-imported CA certificates alongside system trust anchors (not bypassing validation!)
        let anchorStatus = SecTrustSetAnchorCertificates(serverTrust, customCertificates as CFArray)
        let allowSystemStatus = SecTrustSetAnchorCertificatesOnly(serverTrust, false)
        guard anchorStatus == errSecSuccess && allowSystemStatus == errSecSuccess else {
            completionHandler(.cancelAuthenticationChallenge, nil)
            return
        }

        var evalError: CFError?
        if SecTrustEvaluateWithError(serverTrust, &evalError) {
            completionHandler(.useCredential, URLCredential(trust: serverTrust))
        } else {
            completionHandler(.cancelAuthenticationChallenge, nil)
        }
    }

    public func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        if let redirectHandler {
            completionHandler(redirectHandler(session, task, response, request))
        } else {
            completionHandler(request)
        }
    }
}

/// Factory for creating properly configured `URLSession` instances with HTTP/HTTPS proxy
/// support (always bypassing `localhost`, `127.0.0.1`, `::1`) and optional scoped custom CA trust.
public final class NetworkSessionFactory: @unchecked Sendable {
    private let lock = NSLock()
    private var _config: NetworkClientConfig
    private var _cachedSession: URLSession?
    private var _cachedDelegate: ScopedTrustSessionDelegate?

    public init(config: NetworkClientConfig = NetworkClientConfig()) {
        self._config = config
    }

    public var currentConfig: NetworkClientConfig {
        lock.lock()
        defer { lock.unlock() }
        return _config
    }

    public func updateConfig(_ newConfig: NetworkClientConfig) {
        lock.lock()
        let oldSession = _cachedSession
        _config = newConfig
        _cachedSession = nil
        _cachedDelegate = nil
        lock.unlock()
        oldSession?.finishTasksAndInvalidate()
    }

    /// Returns a shared `URLSession` configured according to the latest `NetworkClientConfig`.
    public func sharedSession() -> URLSession {
        lock.lock()
        defer { lock.unlock() }
        if let existing = _cachedSession {
            return existing
        }
        let (session, delegate) = Self.buildSession(
            config: _config,
            customCertificates: CustomCertificateLoader.loadCertificates(fromFilePaths: _config.customCACertificatePaths)
        )
        _cachedSession = session
        _cachedDelegate = delegate
        return session
    }

    /// Builds a fresh `URLSession` with optional custom redirect handler or explicit certificates
    /// (useful for WebDAV redirects or unit tests).
    public func makeSession(
        customCertificates: [SecCertificate]? = nil,
        requestTimeout: TimeInterval? = nil,
        resourceTimeout: TimeInterval? = nil,
        redirectHandler: (@Sendable (URLSession, URLSessionTask, HTTPURLResponse, URLRequest) -> URLRequest?)? = nil
    ) -> URLSession {
        var cfg = currentConfig
        if let requestTimeout { cfg.requestTimeoutSeconds = requestTimeout }
        if let resourceTimeout { cfg.resourceTimeoutSeconds = resourceTimeout }
        let certs = customCertificates ?? CustomCertificateLoader.loadCertificates(fromFilePaths: cfg.customCACertificatePaths)
        return Self.buildSession(config: cfg, customCertificates: certs, redirectHandler: redirectHandler).session
    }

    /// Builds a `URLSessionConfiguration` with proxy settings (always bypassing loopback addresses).
    public static func makeConfiguration(from config: NetworkClientConfig) -> URLSessionConfiguration {
        let sessionConfig = URLSessionConfiguration.default
        sessionConfig.timeoutIntervalForRequest = config.requestTimeoutSeconds
        sessionConfig.timeoutIntervalForResource = config.resourceTimeoutSeconds
        sessionConfig.waitsForConnectivity = false

        let trimmedHost = config.httpProxyHost.trimmingCharacters(in: .whitespacesAndNewlines)
        if config.httpProxyEnabled && !trimmedHost.isEmpty && (1...65535).contains(config.httpProxyPort) {
            var proxyDict: [AnyHashable: Any] = [
                kCFNetworkProxiesHTTPEnable as String: 1,
                kCFNetworkProxiesHTTPProxy as String: trimmedHost,
                kCFNetworkProxiesHTTPPort as String: config.httpProxyPort,
                kCFNetworkProxiesHTTPSEnable as String: 1,
                kCFNetworkProxiesHTTPSProxy as String: trimmedHost,
                kCFNetworkProxiesHTTPSPort as String: config.httpProxyPort,
                kCFNetworkProxiesExceptionsList as String: ["localhost", "127.0.0.1", "::1", "*.local"]
            ]
            if let user = config.httpProxyUsername, !user.isEmpty {
                proxyDict[kCFProxyUsernameKey as String] = user
                proxyDict[kCFProxyPasswordKey as String] = config.httpProxyPassword ?? ""
            }
            sessionConfig.connectionProxyDictionary = proxyDict
        }
        return sessionConfig
    }

    private static func buildSession(
        config: NetworkClientConfig,
        customCertificates: [SecCertificate],
        redirectHandler: (@Sendable (URLSession, URLSessionTask, HTTPURLResponse, URLRequest) -> URLRequest?)? = nil
    ) -> (session: URLSession, delegate: ScopedTrustSessionDelegate) {
        let configuration = makeConfiguration(from: config)
        let delegate = ScopedTrustSessionDelegate(
            customCertificates: customCertificates,
            allowedHosts: config.customCAAllowedHosts,
            redirectHandler: redirectHandler
        )
        let session = URLSession(configuration: configuration, delegate: delegate, delegateQueue: nil)
        return (session, delegate)
    }
}
