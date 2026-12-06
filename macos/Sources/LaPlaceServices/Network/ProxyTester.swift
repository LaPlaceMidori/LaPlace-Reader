import Foundation
import Network
import Security

/// Strict HTTP/HTTPS proxy connectivity tester.
///
/// Unlike Anx Reader's flawed `PROXY host:port; DIRECT` approach which silently fell
/// back to a direct connection when the proxy was down (producing false positives),
/// `ProxyTester` connects **directly to the proxy TCP socket** and speaks HTTP proxy
/// protocol (`CONNECT` for HTTPS or absolute-URI `GET`/`HEAD` for HTTP) with zero
/// fallback to a direct connection.
public struct ProxyTestResult: Sendable, Equatable {
    public let success: Bool
    public let statusCode: Int?
    public let latencyMs: Int
    public let message: String

    public init(success: Bool, statusCode: Int?, latencyMs: Int, message: String) {
        self.success = success
        self.statusCode = statusCode
        self.latencyMs = latencyMs
        self.message = message
    }
}

public enum ProxyTestError: Error, LocalizedError, Sendable {
    case invalidHost
    case invalidPort
    case invalidTestURL
    case connectionFailed(String)
    case timedOut
    case invalidProxyResponse(String)
    case proxyRejected(statusCode: Int, statusLine: String)

    public var errorDescription: String? {
        switch self {
        case .invalidHost:
            return "代理服务器主机地址为空或无效。"
        case .invalidPort:
            return "代理端口必须在 1 到 65535 之间。"
        case .invalidTestURL:
            return "测试 URL 必须是有效的 http:// 或 https:// 地址。"
        case .connectionFailed(let detail):
            return "连接代理服务器失败：\(detail)"
        case .timedOut:
            return "代理服务器连接超时。"
        case .invalidProxyResponse(let detail):
            return "代理服务器返回了无效的 HTTP 响应：\(detail)"
        case .proxyRejected(let code, let line):
            return "代理服务器拒绝了请求（HTTP \(code)）：\(line)"
        }
    }
}

public enum ProxyTester {
    /// Strictly tests proxy connectivity by opening a raw TCP connection to `host:port`
    /// and issuing either an HTTP `CONNECT` tunnel request (for `https://` test URLs) or
    /// an HTTP proxy `HEAD` request (for `http://` test URLs). Never falls back to direct.
    public static func testProxy(
        host: String,
        port: Int,
        testURLString: String = "https://www.apple.com",
        username: String? = nil,
        password: String? = nil,
        timeoutSeconds: TimeInterval = 8.0
    ) async -> ProxyTestResult {
        let start = Date()
        let trimmedHost = host.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedHost.isEmpty else {
            return ProxyTestResult(success: false, statusCode: nil, latencyMs: 0, message: ProxyTestError.invalidHost.localizedDescription)
        }
        guard (1...65535).contains(port), let nwPort = NWEndpoint.Port(rawValue: UInt16(port)) else {
            return ProxyTestResult(success: false, statusCode: nil, latencyMs: 0, message: ProxyTestError.invalidPort.localizedDescription)
        }
        guard let targetURL = URL(string: testURLString.trimmingCharacters(in: .whitespacesAndNewlines)),
              let scheme = targetURL.scheme?.lowercased(),
              (scheme == "http" || scheme == "https"),
              let targetHost = targetURL.host, !targetHost.isEmpty else {
            return ProxyTestResult(success: false, statusCode: nil, latencyMs: 0, message: ProxyTestError.invalidTestURL.localizedDescription)
        }

        let targetPort = targetURL.port ?? (scheme == "https" ? 443 : 80)
        var authHeader = ""
        if let user = username, !user.isEmpty {
            let creds = "\(user):\(password ?? "")"
            if let data = creds.data(using: .utf8) {
                authHeader = "Proxy-Authorization: Basic \(data.base64EncodedString())\r\n"
            }
        }

        let requestText: String
        if scheme == "https" {
            requestText = "CONNECT \(targetHost):\(targetPort) HTTP/1.1\r\nHost: \(targetHost):\(targetPort)\r\n\(authHeader)Proxy-Connection: Keep-Alive\r\n\r\n"
        } else {
            requestText = "HEAD \(targetURL.absoluteString) HTTP/1.1\r\nHost: \(targetHost)\r\n\(authHeader)Proxy-Connection: Close\r\nConnection: Close\r\n\r\n"
        }

        do {
            let responseLine = try await performRawProxyHandshake(
                proxyHost: trimmedHost,
                proxyPort: nwPort,
                payload: Data(requestText.utf8),
                timeoutSeconds: timeoutSeconds
            )
            let elapsed = Int(Date().timeIntervalSince(start) * 1000)
            guard let statusCode = parseHTTPStatusCode(from: responseLine) else {
                return ProxyTestResult(
                    success: false,
                    statusCode: nil,
                    latencyMs: elapsed,
                    message: ProxyTestError.invalidProxyResponse(responseLine).localizedDescription
                )
            }
            // For CONNECT, 200 Connection Established means tunnel succeeded.
            // For HTTP HEAD, 2xx or 3xx indicates proxy successfully reached upstream.
            let isSuccess = scheme == "https" ? (200...299).contains(statusCode) : (200...399).contains(statusCode)
            return ProxyTestResult(
                success: isSuccess,
                statusCode: statusCode,
                latencyMs: elapsed,
                message: isSuccess ? "连接成功（\(responseLine)）" : ProxyTestError.proxyRejected(statusCode: statusCode, statusLine: responseLine).localizedDescription
            )
        } catch {
            let elapsed = Int(Date().timeIntervalSince(start) * 1000)
            return ProxyTestResult(
                success: false,
                statusCode: nil,
                latencyMs: elapsed,
                message: error.localizedDescription
            )
        }
    }

    /// Parses status code from an HTTP status line like `HTTP/1.1 200 Connection established`.
    public static func parseHTTPStatusCode(from responseHeader: String) -> Int? {
        let firstLine = responseHeader
            .replacingOccurrences(of: "\r\n", with: "\n")
            .split(separator: "\n", maxSplits: 1, omittingEmptySubsequences: true)
            .first
            .map(String.init) ?? responseHeader
        let parts = firstLine.split(separator: " ", omittingEmptySubsequences: true)
        guard parts.count >= 2, parts[0].uppercased().hasPrefix("HTTP/") else {
            return nil
        }
        return Int(parts[1])
    }

    private static func performRawProxyHandshake(
        proxyHost: String,
        proxyPort: NWEndpoint.Port,
        payload: Data,
        timeoutSeconds: TimeInterval
    ) async throws -> String {
        let endpoint = NWEndpoint.hostPort(host: NWEndpoint.Host(proxyHost), port: proxyPort)
        let connection = NWConnection(to: endpoint, using: .tcp)
        let queue = DispatchQueue(label: "com.laplacereader.proxytester.\(UUID().uuidString)")

        return try await withThrowingTaskGroup(of: String.self) { group in
            group.addTask {
                try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<String, Error>) in
                    let lock = NSLock()
                    var completed = false
                    func finish(_ result: Result<String, Error>) {
                        lock.lock()
                        defer { lock.unlock() }
                        guard !completed else { return }
                        completed = true
                        connection.stateUpdateHandler = nil
                        connection.cancel()
                        continuation.resume(with: result)
                    }

                    connection.stateUpdateHandler = { state in
                        switch state {
                        case .ready:
                            connection.send(content: payload, completion: .contentProcessed { sendError in
                                if let sendError {
                                    finish(.failure(ProxyTestError.connectionFailed(sendError.localizedDescription)))
                                    return
                                }
                                connection.receive(minimumIncompleteLength: 1, maximumLength: 4096) { data, _, _, recvError in
                                    if let recvError {
                                        finish(.failure(ProxyTestError.connectionFailed(recvError.localizedDescription)))
                                        return
                                    }
                                    guard let data, !data.isEmpty,
                                          let text = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .isoLatin1) else {
                                        finish(.failure(ProxyTestError.invalidProxyResponse("代理返回了空响应")))
                                        return
                                    }
                                    let firstLine = text
                                        .replacingOccurrences(of: "\r\n", with: "\n")
                                        .split(separator: "\n", maxSplits: 1, omittingEmptySubsequences: true)
                                        .first
                                        .map(String.init) ?? text.trimmingCharacters(in: .whitespacesAndNewlines)
                                    finish(.success(firstLine))
                                }
                            })
                        case .failed(let error):
                            finish(.failure(ProxyTestError.connectionFailed(error.localizedDescription)))
                        case .waiting(let error):
                            // Fail fast on immediate refusal / unreachable rather than hanging until timeout
                            finish(.failure(ProxyTestError.connectionFailed(error.localizedDescription)))
                        case .cancelled:
                            finish(.failure(ProxyTestError.timedOut))
                        default:
                            break
                        }
                    }

                    connection.start(queue: queue)
                }
            }

            group.addTask {
                let nanos = UInt64(max(0.5, timeoutSeconds) * 1_000_000_000)
                try await Task.sleep(nanoseconds: nanos)
                connection.cancel()
                throw ProxyTestError.timedOut
            }

            defer { group.cancelAll() }
            guard let result = try await group.next() else {
                throw ProxyTestError.timedOut
            }
            return result
        }
    }
}
