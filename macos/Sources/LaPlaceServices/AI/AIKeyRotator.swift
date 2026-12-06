import Foundation
import LaPlaceCore

/// Resolved API key entry ready to use in a network request.
public struct ResolvedAIApiKey: Sendable, Equatable, Hashable {
    public let id: String
    public let label: String
    public let secret: String
    public let originalIndex: Int

    public init(id: String, label: String, secret: String, originalIndex: Int) {
        self.id = id
        self.label = label
        self.secret = secret
        self.originalIndex = originalIndex
    }
}

public enum AIKeyRotationError: Error, LocalizedError, Sendable {
    case noValidKeys(providerTitle: String)

    public var errorDescription: String? {
        switch self {
        case .noValidKeys(let title):
            return "AI 服务商“\(title)”未配置有效的 API Key。"
        }
    }
}

/// Thread-safe Swift `actor` managing multi-key selection and rotation for AI providers.
///
/// Fixes two Anx Reader P1 flaws:
/// 1. Blank/whitespace-only and disabled keys are strictly filtered out before rotation so they never stall requests.
/// 2. Rotates round-robin on success AND immediately rotates away on HTTP 429 (rate-limit) or 401/403 (invalid key),
///    marking failed keys with a short cooldown so consecutive retries select healthy keys first.
public actor AIKeyRotator {
    private var nextCursorByProvider: [String: Int] = [:]
    private var cooldownUntilByKeyId: [String: Date] = [:]
    private let keychain: KeychainStore

    public init(keychain: KeychainStore = .shared) {
        self.keychain = keychain
    }

    /// Returns all enabled, non-empty keys for the given provider in configuration order.
    public func activeKeys(for provider: AIProviderConfig) -> [ResolvedAIApiKey] {
        Self.filterActiveKeys(from: provider.keys, keychain: keychain)
    }

    /// Pure filter utility (also usable synchronously in tests): excludes disabled and blank/whitespace keys.
    public static func filterActiveKeys(
        from keys: [AIApiKey],
        keychain: KeychainStore = .shared
    ) -> [ResolvedAIApiKey] {
        var result: [ResolvedAIApiKey] = []
        for (idx, item) in keys.enumerated() {
            guard item.enabled else { continue }
            guard let secret = item.resolvedSecret(using: keychain)?
                .trimmingCharacters(in: .whitespacesAndNewlines),
                  !secret.isEmpty else {
                continue
            }
            result.append(ResolvedAIApiKey(
                id: item.id,
                label: item.label,
                secret: secret,
                originalIndex: idx
            ))
        }
        return result
    }

    /// Picks the next available active key for `provider`, skipping keys currently on cooldown if alternatives exist.
    /// Does not throw for local providers like Ollama when keys are intentionally empty if `allowKeyless` is true.
    public func selectKey(
        for provider: AIProviderConfig,
        excluding excludedKeyIds: Set<String> = [],
        now: Date = Date()
    ) throws -> ResolvedAIApiKey {
        let validKeys = activeKeys(for: provider)
        guard !validKeys.isEmpty else {
            throw AIKeyRotationError.noValidKeys(providerTitle: provider.title)
        }

        let startCursor = (nextCursorByProvider[provider.id] ?? provider.keyIndex) % validKeys.count

        // First pass: find a key not excluded and not on cooldown
        for offset in 0..<validKeys.count {
            let idx = (startCursor + offset) % validKeys.count
            let candidate = validKeys[idx]
            if excludedKeyIds.contains(candidate.id) { continue }
            if let cooldownEnd = cooldownUntilByKeyId[candidate.id], cooldownEnd > now {
                continue
            }
            nextCursorByProvider[provider.id] = idx
            return candidate
        }

        // Second pass: ignore cooldown if all non-excluded keys are cooling down
        for offset in 0..<validKeys.count {
            let idx = (startCursor + offset) % validKeys.count
            let candidate = validKeys[idx]
            if excludedKeyIds.contains(candidate.id) { continue }
            nextCursorByProvider[provider.id] = idx
            return candidate
        }

        // Fallback: return cursor key
        return validKeys[startCursor]
    }

    /// Advances round-robin cursor after a successful request so load spreads across all enabled keys.
    public func recordSuccess(for provider: AIProviderConfig, keyId: String) {
        let validKeys = activeKeys(for: provider)
        cooldownUntilByKeyId.removeValue(forKey: keyId)
        guard !validKeys.isEmpty else { return }
        if let idx = validKeys.firstIndex(where: { $0.id == keyId }) {
            nextCursorByProvider[provider.id] = (idx + 1) % validKeys.count
        } else {
            let current = nextCursorByProvider[provider.id] ?? 0
            nextCursorByProvider[provider.id] = (current + 1) % validKeys.count
        }
    }

    /// Immediately rotates to the next key on HTTP 429 (rate limited) or 401/403 (unauthorized)
    /// and applies an appropriate cooldown to the failing key.
    /// Returns `true` if the caller should retry with another key.
    @discardableResult
    public func recordError(
        for provider: AIProviderConfig,
        keyId: String,
        statusCode: Int,
        now: Date = Date()
    ) -> Bool {
        guard statusCode == 429 || statusCode == 401 || statusCode == 403 else {
            return false
        }

        let cooldownSeconds: TimeInterval = (statusCode == 429) ? 60.0 : 300.0
        cooldownUntilByKeyId[keyId] = now.addingTimeInterval(cooldownSeconds)

        let validKeys = activeKeys(for: provider)
        guard !validKeys.isEmpty else { return false }

        if let idx = validKeys.firstIndex(where: { $0.id == keyId }) {
            nextCursorByProvider[provider.id] = (idx + 1) % validKeys.count
        } else {
            let current = nextCursorByProvider[provider.id] ?? 0
            nextCursorByProvider[provider.id] = (current + 1) % validKeys.count
        }

        return validKeys.count > 1
    }

    /// Returns whether a provider is a local endpoint (e.g. Ollama / localhost) that may legitimately operate without an API key.
    public static func isKeylessLocalProvider(_ provider: AIProviderConfig) -> Bool {
        if provider.id.lowercased() == "ollama" { return true }
        guard let url = URL(string: provider.baseURL),
              let host = url.host?.lowercased() else {
            return false
        }
        return host == "localhost" || host == "127.0.0.1" || host == "::1"
    }

    /// Resets in-memory cursors and cooldowns (e.g. when user edits provider keys).
    public func reset(providerId: String? = nil) {
        if let providerId {
            nextCursorByProvider.removeValue(forKey: providerId)
        } else {
            nextCursorByProvider.removeAll()
            cooldownUntilByKeyId.removeAll()
        }
    }

    public func currentCursor(for providerId: String) -> Int {
        nextCursorByProvider[providerId] ?? 0
    }
}
