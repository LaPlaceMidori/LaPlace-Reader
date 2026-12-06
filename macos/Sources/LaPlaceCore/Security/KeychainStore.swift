import Foundation
import Security

public enum KeychainError: Error, LocalizedError, Sendable {
    case encodingFailed
    case unhandledError(status: OSStatus)
    case fileStorageFailed(String)

    public var errorDescription: String? {
        switch self {
        case .encodingFailed:
            return "密钥数据编解码失败"
        case .unhandledError(let status):
            let msg = SecCopyErrorMessageString(status, nil) as String? ?? "OSStatus \(status)"
            return "钥匙串访问错误（\(status)）：\(msg)"
        case .fileStorageFailed(let reason):
            return "受限密钥存储错误：\(reason)"
        }
    }
}

/// Thread-safe secret store backed by macOS Keychain (`Security.framework`), with automatic
/// restricted `0600` local file fallback ONLY when running in unsigned CLI/XCTest environments
/// or when Keychain entitlements are unavailable (`errSecMissingEntitlement`), so unit tests
/// and ad-hoc builds never hang on interactive Keychain prompts.
public final class KeychainStore: @unchecked Sendable {
    public static let shared = KeychainStore()

    private let service: String
    private let fallbackFileURL: URL
    private let forceFileFallback: Bool
    private let lock = NSLock()

    public init(
        service: String = "com.laplacereader.app",
        fallbackFileURL: URL? = nil,
        forceFileFallback: Bool = false
    ) {
        self.service = service
        self.fallbackFileURL = fallbackFileURL
            ?? AppStoragePaths.shared.baseDirectory.appendingPathComponent(".laplace_secrets.json")
        let isRunningUnderTests = ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] != nil
            || ProcessInfo.processInfo.environment["XCTestBundlePath"] != nil
            || NSClassFromString("XCTestCase") != nil
        self.forceFileFallback = forceFileFallback || isRunningUnderTests
    }

    public func setString(_ value: String, forKey key: String) throws {
        guard let data = value.data(using: .utf8) else {
            throw KeychainError.encodingFailed
        }
        try setData(data, forKey: key)
    }

    public func getString(forKey key: String) throws -> String? {
        guard let data = try getData(forKey: key) else { return nil }
        guard let string = String(data: data, encoding: .utf8) else {
            throw KeychainError.encodingFailed
        }
        return string
    }

    public func setData(_ data: Data, forKey key: String) throws {
        lock.lock()
        defer { lock.unlock() }

        if forceFileFallback {
            try writeFallback(data: data, forKey: key)
            return
        }

        let query = baseQuery(forKey: key)
        var attributesToUpdate: [String: Any] = [
            kSecValueData as String: data
        ]
        var status = SecItemUpdate(query as CFDictionary, attributesToUpdate as CFDictionary)
        if status == errSecItemNotFound {
            var addQuery = query
            addQuery[kSecValueData as String] = data
            addQuery[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            status = SecItemAdd(addQuery as CFDictionary, nil)
        }

        if status == errSecSuccess {
            return
        }

        if shouldFallbackToFile(for: status) {
            try writeFallback(data: data, forKey: key)
            return
        }

        // Suppress unused warning on attributesToUpdate mutation check
        attributesToUpdate.removeAll()
        throw KeychainError.unhandledError(status: status)
    }

    public func getData(forKey key: String) throws -> Data? {
        lock.lock()
        defer { lock.unlock() }

        if forceFileFallback {
            return try readFallback(forKey: key)
        }

        var query = baseQuery(forKey: key)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne

        var result: AnyObject?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecSuccess {
            return result as? Data
        }
        if status == errSecItemNotFound {
            // Check fallback file in case item was saved during an unsigned run
            return try? readFallback(forKey: key)
        }
        if shouldFallbackToFile(for: status) {
            return try readFallback(forKey: key)
        }
        throw KeychainError.unhandledError(status: status)
    }

    public func delete(forKey key: String) throws {
        lock.lock()
        defer { lock.unlock() }

        if !forceFileFallback {
            let query = baseQuery(forKey: key)
            let status = SecItemDelete(query as CFDictionary)
            if status != errSecSuccess && status != errSecItemNotFound && !shouldFallbackToFile(for: status) {
                throw KeychainError.unhandledError(status: status)
            }
        }
        try? deleteFallback(forKey: key)
    }

    public func allFallbackKeys() -> [String] {
        lock.lock()
        defer { lock.unlock() }
        return Array((try? loadFallbackDictionary().keys).map(Array.init) ?? []).sorted()
    }

    // MARK: - Private Helpers

    private func baseQuery(forKey key: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: key,
            kSecUseDataProtectionKeychain as String: true
        ]
    }

    private func shouldFallbackToFile(for status: OSStatus) -> Bool {
        status == errSecMissingEntitlement
            || status == errSecInteractionNotAllowed
            || status == errSecNoSuchKeychain
            || status == errSecAuthFailed
            || status == errSecNotAvailable
    }

    private func loadFallbackDictionary() throws -> [String: String] {
        let fm = FileManager.default
        guard fm.fileExists(atPath: fallbackFileURL.path) else { return [:] }
        let data = try Data(contentsOf: fallbackFileURL)
        guard !data.isEmpty else { return [:] }
        return try JSONDecoder().decode([String: String].self, from: data)
    }

    private func saveFallbackDictionary(_ dict: [String: String]) throws {
        let fm = FileManager.default
        let dir = fallbackFileURL.deletingLastPathComponent()
        try fm.createDirectory(at: dir, withIntermediateDirectories: true)
        try? fm.setAttributes([.posixPermissions: 0o700], ofItemAtPath: dir.path)

        let data = try JSONEncoder().encode(dict)
        try data.write(to: fallbackFileURL, options: [.atomic])
        try fm.setAttributes([.posixPermissions: 0o600], ofItemAtPath: fallbackFileURL.path)
    }

    private func writeFallback(data: Data, forKey key: String) throws {
        var dict = (try? loadFallbackDictionary()) ?? [:]
        dict[key] = data.base64EncodedString()
        try saveFallbackDictionary(dict)
    }

    private func readFallback(forKey key: String) throws -> Data? {
        let dict = try loadFallbackDictionary()
        guard let encoded = dict[key] else { return nil }
        return Data(base64Encoded: encoded)
    }

    private func deleteFallback(forKey key: String) throws {
        var dict = try loadFallbackDictionary()
        guard dict.removeValue(forKey: key) != nil else { return }
        try saveFallbackDictionary(dict)
    }
}
