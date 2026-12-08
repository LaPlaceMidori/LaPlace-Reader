import Foundation
import LaPlaceCore

/// Metadata returned by WebDAV `PROPFIND`.
public struct WebDAVResource: Sendable, Equatable, Hashable, Codable {
    public let path: String
    public let name: String
    public let isDirectory: Bool
    public let contentLength: Int64
    public let lastModified: Date?
    public let etag: String?

    public init(
        path: String,
        name: String,
        isDirectory: Bool,
        contentLength: Int64,
        lastModified: Date?,
        etag: String?
    ) {
        self.path = path
        self.name = name
        self.isDirectory = isDirectory
        self.contentLength = contentLength
        self.lastModified = lastModified
        self.etag = etag
    }
}

/// Result of `readProps` explicitly distinguishing resource found, HTTP 404 not-found, vs network/auth failure!
/// Fixes Anx Reader's P0 data-loss bug where `readProps` caught all network errors and returned `nil`,
/// causing `Sync` to think the remote database didn't exist and overwrite cloud data.
public enum WebDAVPropsLookupResult: Sendable, Equatable {
    case found(WebDAVResource)
    case notFound
}

public enum WebDAVError: Error, LocalizedError, Sendable {
    case invalidURL(String)
    case unauthorized
    case notFound(String)
    case httpError(statusCode: Int, message: String)
    case tooManyRedirects(maxHops: Int)
    case invalidResponse
    case xmlParseError(String)
    case networkError(String)

    public var errorDescription: String? {
        switch self {
        case .invalidURL(let raw):
            return "无效的 WebDAV 地址：\(raw)"
        case .unauthorized:
            return "WebDAV 认证失败（HTTP 401/403），请检查用户名和密码。"
        case .notFound(let path):
            return "未找到 WebDAV 资源（404）：\(path)"
        case .httpError(let code, let message):
            return "WebDAV 服务器返回错误（HTTP \(code)）：\(message)"
        case .tooManyRedirects(let maxHops):
            return "WebDAV 请求重定向次数超过上限（\(maxHops) 次）。"
        case .invalidResponse:
            return "WebDAV 服务器返回了非 HTTP 响应。"
        case .xmlParseError(let detail):
            return "解析 WebDAV XML 响应失败：\(detail)"
        case .networkError(let detail):
            return "WebDAV 网络错误：\(detail)"
        }
    }
}

/// Helper encapsulating safe redirect policy for WebDAV `301/302/307/308` redirects:
/// - Maximum 5 hops (prevents infinite recursion)
/// - Strips `Authorization` header whenever redirecting across origins (scheme, host, or port change!)
///   Fixing Anx Reader's credential leak on AList/CDN redirects.
public enum WebDAVRedirectPolicy {
    public static let maxRedirects = 5
    public static let redirectStatusCodes: Set<Int> = [301, 302, 303, 307, 308]

    /// Returns true if two URLs share the exact same origin (scheme, host, and effective port).
    public static func isSameOrigin(_ a: URL, _ b: URL) -> Bool {
        let schemeA = (a.scheme ?? "").lowercased()
        let schemeB = (b.scheme ?? "").lowercased()
        let hostA = (a.host ?? "").lowercased()
        let hostB = (b.host ?? "").lowercased()
        let portA = a.port ?? (schemeA == "https" ? 443 : 80)
        let portB = b.port ?? (schemeB == "https" ? 443 : 80)
        return schemeA == schemeB && hostA == hostB && portA == portB
    }

    /// Produces a safe redirected `URLRequest`, stripping `Authorization` on cross-origin redirects
    /// and preserving HTTP method/body for `307`/`308` (and WebDAV methods on `301`/`302`).
    public static func makeRedirectedRequest(
        originalRequest: URLRequest,
        responseStatusCode: Int,
        locationHeader: String
    ) -> URLRequest? {
        guard let originalURL = originalRequest.url,
              let resolvedURL = URL(string: locationHeader, relativeTo: originalURL)?.absoluteURL else {
            return nil
        }

        var nextRequest = URLRequest(url: resolvedURL)
        nextRequest.timeoutInterval = originalRequest.timeoutInterval
        if responseStatusCode == 303 {
            nextRequest.httpMethod = "GET"
            nextRequest.httpBody = nil
        } else {
            nextRequest.httpMethod = originalRequest.httpMethod
            nextRequest.httpBody = originalRequest.httpBody
        }

        if let headers = originalRequest.allHTTPHeaderFields {
            let sameOrigin = isSameOrigin(originalURL, resolvedURL)
            for (key, value) in headers {
                if !sameOrigin && key.caseInsensitiveCompare("Authorization") == .orderedSame {
                    continue // CRITICAL: strip Authorization header on cross-origin redirect!
                }
                if key.caseInsensitiveCompare("Host") == .orderedSame {
                    continue
                }
                nextRequest.setValue(value, forHTTPHeaderField: key)
            }
        }
        return nextRequest
    }
}

/// Pure-Swift `URLSession`-based WebDAV client supporting `PROPFIND`, `MKCOL`, `GET`, `PUT`,
/// `DELETE`, and `MOVE` with strict redirect handling and explicit 404 vs network error semantics.
public final class WebDAVClient: @unchecked Sendable {
    public let baseURL: URL
    public let username: String
    private let password: String
    private let session: URLSession

    public init(
        baseURL: URL,
        username: String,
        password: String,
        sessionFactory: NetworkSessionFactory = NetworkSessionFactory(),
        session: URLSession? = nil
    ) {
        self.baseURL = baseURL
        self.username = username
        self.password = password
        // Disable URLSession automatic redirects so we explicitly control 301/302/307/308,
        // enforce max 5 hops, preserve WebDAV methods/bodies, and strip Authorization cross-origin!
        self.session = session ?? sessionFactory.makeSession(redirectHandler: { _, _, _, _ in nil })
    }

    public init(
        baseURLString: String,
        username: String,
        password: String,
        sessionFactory: NetworkSessionFactory = NetworkSessionFactory(),
        session: URLSession? = nil
    ) throws {
        let trimmed = baseURLString.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: trimmed),
              let scheme = url.scheme?.lowercased(),
              scheme == "http" || scheme == "https",
              url.host != nil else {
            throw WebDAVError.invalidURL(baseURLString)
        }
        self.baseURL = url
        self.username = username
        self.password = password
        self.session = session ?? sessionFactory.makeSession(redirectHandler: { _, _, _, _ in nil })
    }

    /// Tests connectivity and credentials using a Depth: 0 `PROPFIND` on the root URL.
    public func testConnection() async throws {
        let lookup = try await readProps(remotePath: "")
        if case .notFound = lookup {
            throw WebDAVError.notFound(baseURL.absoluteString)
        }
    }

    /// Queries properties of a single remote file or directory (`PROPFIND`, `Depth: 0`).
    /// Returns `.found(resource)` on 200/207, `.notFound` ONLY on HTTP 404,
    /// and throws `WebDAVError` on auth/network/server failures.
    public func readProps(remotePath: String) async throws -> WebDAVPropsLookupResult {
        let url = try buildURL(for: remotePath)
        var request = makeRequest(url: url, method: "PROPFIND")
        request.setValue("0", forHTTPHeaderField: "Depth")
        request.setValue("application/xml; charset=utf-8", forHTTPHeaderField: "Content-Type")
        request.httpBody = Data("""
        <?xml version="1.0" encoding="utf-8" ?>
        <D:propfind xmlns:D="DAV:">
          <D:prop>
            <D:resourcetype/>
            <D:getcontentlength/>
            <D:getlastmodified/>
            <D:getetag/>
            <D:displayname/>
          </D:prop>
        </D:propfind>
        """.utf8)

        let (data, response) = try await performWithRedirects(request)
        if response.statusCode == 404 {
            return .notFound
        }
        try validateStatus(response, path: remotePath, acceptable: [200, 207])

        let resources = try WebDAVXMLParser.parseMultistatus(data: data, basePath: baseURL.path)
        if let first = resources.first {
            return .found(first)
        }
        // Some servers return 200/207 with minimal body for existing root
        return .found(WebDAVResource(
            path: normalizeRemotePath(remotePath),
            name: (remotePath as NSString).lastPathComponent,
            isDirectory: remotePath.isEmpty || remotePath.hasSuffix("/"),
            contentLength: 0,
            lastModified: nil,
            etag: nil
        ))
    }

    /// Lists direct children of a remote directory (`PROPFIND`, `Depth: 1`).
    /// Excludes the queried directory itself. Returns `[]` if directory does not exist (404).
    public func listDirectory(remotePath: String) async throws -> [WebDAVResource] {
        let normalizedDir = normalizeRemotePath(remotePath)
        let dirPath = normalizedDir.isEmpty ? "" : (normalizedDir.hasSuffix("/") ? normalizedDir : normalizedDir + "/")
        let url = try buildURL(for: dirPath)

        var request = makeRequest(url: url, method: "PROPFIND")
        request.setValue("1", forHTTPHeaderField: "Depth")
        request.setValue("application/xml; charset=utf-8", forHTTPHeaderField: "Content-Type")
        request.httpBody = Data("""
        <?xml version="1.0" encoding="utf-8" ?>
        <D:propfind xmlns:D="DAV:">
          <D:prop>
            <D:resourcetype/>
            <D:getcontentlength/>
            <D:getlastmodified/>
            <D:getetag/>
            <D:displayname/>
          </D:prop>
        </D:propfind>
        """.utf8)

        let (data, response) = try await performWithRedirects(request)
        if response.statusCode == 404 {
            return []
        }
        try validateStatus(response, path: remotePath, acceptable: [200, 207])

        let allItems = try WebDAVXMLParser.parseMultistatus(data: data, basePath: baseURL.path)
        let targetTrimmed = normalizedDir.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        return allItems.filter { item in
            let itemTrimmed = item.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            return itemTrimmed != targetTrimmed
        }
    }

    /// Creates a directory (and any missing parent directories) via `MKCOL`.
    /// Accepts 200/201/204/405 and verifies existing directories via `PROPFIND` on 301/403/409.
    public func createDirectory(remotePath: String, recursive: Bool = true) async throws {
        let normalized = normalizeRemotePath(remotePath)
        guard !normalized.isEmpty else { return }

        if recursive {
            let parts = normalized.split(separator: "/").map(String.init)
            var current = ""
            for part in parts {
                current = current.isEmpty ? part : "\(current)/\(part)"
                try await mkcolSingle(remotePath: current)
            }
        } else {
            try await mkcolSingle(remotePath: normalized)
        }
    }

    private func mkcolSingle(remotePath: String) async throws {
        let url = try buildURL(for: remotePath + "/")
        let request = makeRequest(url: url, method: "MKCOL")
        let (_, response) = try await performWithRedirects(request)
        // 200 OK, 201 Created, 204 No Content, 405 Method Not Allowed (already exists)
        if [200, 201, 204, 405].contains(response.statusCode) {
            return
        }
        // Some WebDAV servers return 301/403/409 when MKCOL targets an existing directory.
        // Confirm existence via PROPFIND before failing.
        if [301, 403, 409].contains(response.statusCode) {
            if let lookup = try? await readProps(remotePath: remotePath) {
                if case .found(let resource) = lookup, resource.isDirectory {
                    return
                }
                if case .notFound = lookup,
                   case .found(let slashResource) = try? await readProps(remotePath: remotePath + "/"),
                   slashResource.isDirectory {
                    return
                }
            } else if case .found(let slashResource) = try? await readProps(remotePath: remotePath + "/"),
                      slashResource.isDirectory {
                return
            }
        }
        try validateStatus(response, path: remotePath, acceptable: [200, 201, 204, 405])
    }

    /// Downloads a remote file's raw `Data`.
    public func downloadData(remotePath: String) async throws -> Data {
        let url = try buildURL(for: remotePath)
        let request = makeRequest(url: url, method: "GET")
        let (data, response) = try await performWithRedirects(request)
        try validateStatus(response, path: remotePath, acceptable: [200, 206])
        return data
    }

    /// Downloads a remote file directly to a local file URL (atomic temp move).
    public func downloadFile(remotePath: String, to localURL: URL) async throws {
        let data = try await downloadData(remotePath: remotePath)
        let parentDir = localURL.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: parentDir, withIntermediateDirectories: true)
        try data.write(to: localURL, options: .atomic)
    }

    /// Uploads `Data` to `remotePath` via `PUT` (in-place overwrite, never deletes first!).
    public func uploadData(_ data: Data, to remotePath: String, contentType: String = "application/octet-stream") async throws {
        let url = try buildURL(for: remotePath)
        var request = makeRequest(url: url, method: "PUT")
        request.setValue(contentType, forHTTPHeaderField: "Content-Type")
        request.setValue(String(data.count), forHTTPHeaderField: "Content-Length")
        request.httpBody = data

        let (_, response) = try await performWithRedirects(request)
        try validateStatus(response, path: remotePath, acceptable: [200, 201, 204])
    }

    /// Uploads a local file to `remotePath` via `PUT` (in-place overwrite, never deletes before uploading!).
    public func uploadFile(from localURL: URL, to remotePath: String, contentType: String = "application/octet-stream") async throws {
        let data = try Data(contentsOf: localURL)
        try await uploadData(data, to: remotePath, contentType: contentType)
    }

    /// Moves/renames a remote file via WebDAV `MOVE` (`Overwrite: T`).
    /// Used for atomic database upload (`database.tmp.db` -> `database.db`).
    public func move(from sourcePath: String, to destinationPath: String, overwrite: Bool = true) async throws {
        let srcURL = try buildURL(for: sourcePath)
        let dstURL = try buildURL(for: destinationPath)

        var request = makeRequest(url: srcURL, method: "MOVE")
        request.setValue(dstURL.absoluteString, forHTTPHeaderField: "Destination")
        request.setValue(overwrite ? "T" : "F", forHTTPHeaderField: "Overwrite")

        let (_, response) = try await performWithRedirects(request)
        try validateStatus(response, path: sourcePath, acceptable: [200, 201, 204])
    }

    /// Deletes a remote file or directory via `DELETE`. Treats 404 as already deleted.
    public func delete(remotePath: String) async throws {
        let url = try buildURL(for: remotePath)
        let request = makeRequest(url: url, method: "DELETE")
        let (_, response) = try await performWithRedirects(request)
        if response.statusCode == 404 {
            return
        }
        try validateStatus(response, path: remotePath, acceptable: [200, 202, 204, 404])
    }

    // MARK: - Internals

    /// Builds a properly percent-encoded URL for a relative WebDAV path.
    /// Fixes Anx Reader's bug where `remove()` failed on filenames with spaces or CJK characters.
    public func buildURL(for remotePath: String) throws -> URL {
        let normalized = normalizeRemotePath(remotePath)
        var url = baseURL
        if !normalized.isEmpty {
            let preserveTrailingSlash = remotePath.hasSuffix("/")
            let components = normalized.split(separator: "/").map(String.init)
            for comp in components {
                url.appendPathComponent(comp, isDirectory: false)
            }
            if preserveTrailingSlash && !url.absoluteString.hasSuffix("/") {
                if let dirURL = URL(string: url.absoluteString + "/") {
                    url = dirURL
                }
            }
        }
        return url
    }

    private func normalizeRemotePath(_ path: String) -> String {
        path
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
    }

    private func makeRequest(url: URL, method: String) -> URLRequest {
        var request = URLRequest(url: url)
        request.httpMethod = method
        if !username.isEmpty || !password.isEmpty {
            let creds = "\(username):\(password)"
            if let data = creds.data(using: .utf8) {
                request.setValue("Basic \(data.base64EncodedString())", forHTTPHeaderField: "Authorization")
            }
        }
        request.setValue("LaPlaceReader/1.0", forHTTPHeaderField: "User-Agent")
        return request
    }

    private func sanitizedURLString(for url: URL?) -> String {
        guard let url else { return "<nil>" }
        if var comps = URLComponents(url: url, resolvingAgainstBaseURL: true),
           comps.user != nil || comps.password != nil {
            comps.user = nil
            comps.password = nil
            return comps.string ?? url.path
        }
        return url.absoluteString
    }

    private func performWithRedirects(_ initialRequest: URLRequest) async throws -> (Data, HTTPURLResponse) {
        var currentRequest = initialRequest
        var hopCount = 0

        while true {
            try Task.checkCancellation()
            let method = currentRequest.httpMethod ?? "UNKNOWN"
            let loggedURL = sanitizedURLString(for: currentRequest.url)

            let (data, rawResponse): (Data, URLResponse)
            do {
                (data, rawResponse) = try await session.data(for: currentRequest)
            } catch {
                AppLogger.warning("WebDAV \(method) \(loggedURL) -> 网络失败：\(error.localizedDescription)", category: "WebDAV")
                throw WebDAVError.networkError(error.localizedDescription)
            }

            guard let httpResponse = rawResponse as? HTTPURLResponse else {
                throw WebDAVError.invalidResponse
            }

            let statusCode = httpResponse.statusCode
            if ["PROPFIND", "GET", "PUT", "MOVE"].contains(method) || statusCode >= 400 {
                AppLogger.info("WebDAV \(method) \(loggedURL) -> HTTP \(statusCode)", category: "WebDAV")
            } else {
                AppLogger.debug("WebDAV \(method) \(loggedURL) -> HTTP \(statusCode)", category: "WebDAV")
            }

            if WebDAVRedirectPolicy.redirectStatusCodes.contains(httpResponse.statusCode),
               let location = httpResponse.value(forHTTPHeaderField: "Location"),
               !location.isEmpty {
                hopCount += 1
                if hopCount > WebDAVRedirectPolicy.maxRedirects {
                    throw WebDAVError.tooManyRedirects(maxHops: WebDAVRedirectPolicy.maxRedirects)
                }
                guard let redirected = WebDAVRedirectPolicy.makeRedirectedRequest(
                    originalRequest: currentRequest,
                    responseStatusCode: httpResponse.statusCode,
                    locationHeader: location
                ) else {
                    throw WebDAVError.invalidURL(location)
                }
                currentRequest = redirected
                continue
            }

            return (data, httpResponse)
        }
    }

    private func validateStatus(_ response: HTTPURLResponse, path: String, acceptable: Set<Int>) throws {
        if acceptable.contains(response.statusCode) {
            return
        }
        if response.statusCode == 401 || response.statusCode == 403 {
            throw WebDAVError.unauthorized
        }
        if response.statusCode == 404 {
            throw WebDAVError.notFound(path)
        }
        let reason = HTTPURLResponse.localizedString(forStatusCode: response.statusCode)
        throw WebDAVError.httpError(statusCode: response.statusCode, message: reason)
    }
}

// MARK: - WebDAV Multistatus XML Parser

public enum WebDAVXMLParser {
    public static func parseMultistatus(data: Data, basePath: String) throws -> [WebDAVResource] {
        guard !data.isEmpty else { return [] }
        let delegate = MultistatusXMLDelegate(basePath: basePath)
        let parser = XMLParser(data: data)
        parser.shouldProcessNamespaces = true
        parser.delegate = delegate
        guard parser.parse() else {
            let desc = parser.parserError?.localizedDescription ?? "XML 格式错误"
            throw WebDAVError.xmlParseError(desc)
        }
        return delegate.resources
    }

    private final class MultistatusXMLDelegate: NSObject, XMLParserDelegate {
        let basePath: String
        var resources: [WebDAVResource] = []

        private var inResponse = false
        private var inPropstat = false
        private var currentElement = ""
        private var currentText = ""

        // Committed response-level values (only from 2xx/omitted-status propstats)
        private var href = ""
        private var displayName = ""
        private var isCollection = false
        private var contentLength: Int64 = 0
        private var lastModifiedString = ""
        private var etag: String?

        // Per-<propstat> staging buffers so 404 Not Found propstats never overwrite valid 200 OK values
        private var propstatStatus = ""
        private var propstatDisplayName: String?
        private var propstatIsCollection = false
        private var propstatContentLength: Int64?
        private var propstatLastModifiedString: String?
        private var propstatEtag: String?

        private static let rfc1123Formatters: [DateFormatter] = {
            let formats = [
                "EEE, dd MMM yyyy HH:mm:ss zzz",
                "EEE, d MMM yyyy HH:mm:ss zzz",
                "EEE, dd MMM yyyy HH:mm:ss Z",
                "EEE, d MMM yyyy HH:mm:ss Z",
                "EEEE, dd-MMM-yy HH:mm:ss zzz",
                "EEE MMM d HH:mm:ss yyyy",
                "EEE MMM  d HH:mm:ss yyyy"
            ]
            return formats.map { fmt in
                let df = DateFormatter()
                df.locale = Locale(identifier: "en_US_POSIX")
                df.timeZone = TimeZone(secondsFromGMT: 0)
                df.dateFormat = fmt
                return df
            }
        }()

        init(basePath: String) {
            let decoded = basePath.removingPercentEncoding ?? basePath
            self.basePath = decoded.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        }

        func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName qName: String?, attributes attributeDict: [String: String] = [:]) {
            let local = stripNamespace(elementName).lowercased()
            currentElement = local
            currentText = ""

            if local == "response" {
                inResponse = true
                inPropstat = false
                href = ""
                displayName = ""
                isCollection = false
                contentLength = 0
                lastModifiedString = ""
                etag = nil
                resetPropstatBuffers()
            } else if inResponse && local == "propstat" {
                inPropstat = true
                resetPropstatBuffers()
            } else if inResponse && inPropstat && local == "collection" {
                propstatIsCollection = true
            }
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) {
            if inResponse {
                currentText += string
            }
        }

        func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) {
            let local = stripNamespace(elementName).lowercased()
            let trimmed = currentText.trimmingCharacters(in: .whitespacesAndNewlines)

            if inResponse {
                if inPropstat {
                    switch local {
                    case "status":
                        propstatStatus = trimmed
                    case "displayname":
                        if !trimmed.isEmpty {
                            propstatDisplayName = trimmed
                        }
                    case "getcontentlength":
                        if let parsed = Int64(trimmed) {
                            propstatContentLength = parsed
                        }
                    case "getlastmodified":
                        if !trimmed.isEmpty {
                            propstatLastModifiedString = trimmed
                        }
                    case "getetag":
                        let withoutWeak = trimmed.hasPrefix("W/") ? String(trimmed.dropFirst(2)) : trimmed
                        let cleaned = withoutWeak
                            .trimmingCharacters(in: CharacterSet(charactersIn: "\""))
                            .trimmingCharacters(in: .whitespacesAndNewlines)
                        if !cleaned.isEmpty {
                            propstatEtag = cleaned
                        }
                    case "propstat":
                        commitPropstatIfSuccess()
                        inPropstat = false
                        resetPropstatBuffers()
                    default:
                        break
                    }
                } else {
                    switch local {
                    case "href":
                        href = trimmed
                    case "response":
                        finalizeResponse()
                        inResponse = false
                    default:
                        break
                    }
                }
            }
            currentText = ""
        }

        private func resetPropstatBuffers() {
            propstatStatus = ""
            propstatDisplayName = nil
            propstatIsCollection = false
            propstatContentLength = nil
            propstatLastModifiedString = nil
            propstatEtag = nil
        }

        private func isSuccessPropstatStatus(_ status: String) -> Bool {
            let trimmed = status.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.isEmpty { return true }
            let parts = trimmed.split(whereSeparator: { $0.isWhitespace })
            if parts.count >= 2, let code = Int(parts[1]) {
                return (200..<300).contains(code)
            }
            if let code = Int(trimmed) {
                return (200..<300).contains(code)
            }
            return false
        }

        private func commitPropstatIfSuccess() {
            guard isSuccessPropstatStatus(propstatStatus) else { return }
            if let dn = propstatDisplayName { displayName = dn }
            if propstatIsCollection { isCollection = true }
            if let cl = propstatContentLength { contentLength = cl }
            if let lm = propstatLastModifiedString { lastModifiedString = lm }
            if let et = propstatEtag { etag = et }
        }

        private func finalizeResponse() {
            // Decode href path (may be absolute URL or server-relative path)
            let decodedPath: String
            if let url = URL(string: href), url.scheme != nil {
                decodedPath = url.path
            } else {
                decodedPath = href.removingPercentEncoding ?? href
            }
            let trimmedFull = decodedPath.trimmingCharacters(in: CharacterSet(charactersIn: "/"))

            let relativePath: String
            if !basePath.isEmpty {
                if trimmedFull == basePath {
                    relativePath = ""
                } else if trimmedFull.hasPrefix(basePath + "/") {
                    relativePath = String(trimmedFull.dropFirst(basePath.count + 1))
                } else {
                    relativePath = trimmedFull
                }
            } else {
                relativePath = trimmedFull
            }

            // Always derive filename from decoded href lastPathComponent; fallback to displayName only if empty.
            let hrefName = (relativePath as NSString).lastPathComponent
            let resolvedName = hrefName.isEmpty ? displayName : hrefName

            let parsedDate = parseWebDAVDate(lastModifiedString)
            resources.append(WebDAVResource(
                path: relativePath,
                name: resolvedName,
                isDirectory: isCollection || href.hasSuffix("/"),
                contentLength: contentLength,
                lastModified: parsedDate,
                etag: etag
            ))
        }

        private func stripNamespace(_ name: String) -> String {
            if let idx = name.lastIndex(of: ":") {
                return String(name[name.index(after: idx)...])
            }
            return name
        }

        private func parseWebDAVDate(_ string: String) -> Date? {
            guard !string.isEmpty else { return nil }
            for formatter in Self.rfc1123Formatters {
                if let date = formatter.date(from: string) {
                    return date
                }
            }
            let iso = ISO8601DateFormatter()
            iso.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
            if let d = iso.date(from: string) { return d }
            iso.formatOptions = [.withInternetDateTime]
            return iso.date(from: string)
        }
    }
}
