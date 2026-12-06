package com.laplacereader.services.ai

import com.laplacereader.core.model.AIAPIKeyEntry
import com.laplacereader.core.model.AIProviderConfig
import com.laplacereader.core.security.InMemorySecretStore
import com.laplacereader.core.security.SecretStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI
import java.util.Locale

/**
 * Resolved API key entry ready to use in a network request.
 */
data class ResolvedAIApiKey(
    val id: String,
    val label: String,
    val secret: String,
    val originalIndex: Int
)

sealed class AIKeyRotationError(message: String) : Exception(message) {
    class NoValidKeys(val providerTitle: String) :
        AIKeyRotationError("AI 服务商“$providerTitle”未配置有效的 API Key。")
}

/**
 * Thread-safe round-robin multi-API-key rotator backed by [SecretStore] (e.g. `KeystoreSecretStore`).
 *
 * - Strictly filters out disabled and blank/whitespace-only keys before rotation.
 * - Advances round-robin on success to distribute load across all healthy keys.
 * - Immediately rotates away on HTTP 429 (60s cooldown) or 401/403 (300s cooldown).
 */
class AIKeyRotator(
    private val secretStore: SecretStore = InMemorySecretStore()
) {
    private val mutex = Mutex()
    private val nextCursorByProvider = mutableMapOf<String, Int>()
    private val cooldownUntilMillisByKeyId = mutableMapOf<String, Long>()

    /**
     * Returns all enabled, non-empty keys for [provider] in configuration order.
     */
    suspend fun activeKeys(provider: AIProviderConfig): List<ResolvedAIApiKey> =
        filterActiveKeys(provider.keys, secretStore)

    /**
     * Picks the next available active key for [provider], skipping excluded keys and keys on cooldown
     * whenever healthy alternatives exist.
     */
    suspend fun selectKey(
        provider: AIProviderConfig,
        excludingKeyIds: Set<String> = emptySet(),
        nowMillis: Long = System.currentTimeMillis()
    ): ResolvedAIApiKey = mutex.withLock {
        val validKeys = filterActiveKeys(provider.keys, secretStore)
        if (validKeys.isEmpty()) {
            throw AIKeyRotationError.NoValidKeys(provider.title)
        }

        val rawCursor = nextCursorByProvider[provider.id] ?: provider.keyIndex
        val startCursor = ((rawCursor % validKeys.size) + validKeys.size) % validKeys.size

        // First pass: find a key not excluded and not on cooldown
        for (offset in validKeys.indices) {
            val idx = (startCursor + offset) % validKeys.size
            val candidate = validKeys[idx]
            if (candidate.id in excludingKeyIds) continue
            val cooldownEnd = cooldownUntilMillisByKeyId[candidate.id]
            if (cooldownEnd != null && cooldownEnd > nowMillis) continue
            nextCursorByProvider[provider.id] = idx
            return@withLock candidate
        }

        // Second pass: ignore cooldown if all non-excluded keys are cooling down
        for (offset in validKeys.indices) {
            val idx = (startCursor + offset) % validKeys.size
            val candidate = validKeys[idx]
            if (candidate.id in excludingKeyIds) continue
            nextCursorByProvider[provider.id] = idx
            return@withLock candidate
        }

        validKeys[startCursor]
    }

    /**
     * Advances the round-robin cursor after a successful request and clears any cooldown on [keyId].
     */
    suspend fun recordSuccess(provider: AIProviderConfig, keyId: String) = mutex.withLock {
        val validKeys = filterActiveKeys(provider.keys, secretStore)
        cooldownUntilMillisByKeyId.remove(keyId)
        if (validKeys.isEmpty()) return@withLock
        val idx = validKeys.indexOfFirst { it.id == keyId }
        if (idx >= 0) {
            nextCursorByProvider[provider.id] = (idx + 1) % validKeys.size
        } else {
            val current = nextCursorByProvider[provider.id] ?: 0
            nextCursorByProvider[provider.id] = (current + 1) % validKeys.size
        }
    }

    /**
     * Immediately rotates away on HTTP 429 (rate-limited, 60s cooldown) or 401/403 (unauthorized, 300s cooldown).
     * Returns `true` if another active key is available and the caller should retry.
     */
    suspend fun recordError(
        provider: AIProviderConfig,
        keyId: String,
        statusCode: Int,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean = mutex.withLock {
        if (statusCode != 429 && statusCode != 401 && statusCode != 403) {
            return@withLock false
        }
        val cooldownMillis = if (statusCode == 429) 60_000L else 300_000L
        cooldownUntilMillisByKeyId[keyId] = nowMillis + cooldownMillis

        val validKeys = filterActiveKeys(provider.keys, secretStore)
        if (validKeys.isEmpty()) return@withLock false

        val idx = validKeys.indexOfFirst { it.id == keyId }
        if (idx >= 0) {
            nextCursorByProvider[provider.id] = (idx + 1) % validKeys.size
        } else {
            val current = nextCursorByProvider[provider.id] ?: 0
            nextCursorByProvider[provider.id] = (current + 1) % validKeys.size
        }
        validKeys.size > 1
    }

    /**
     * Resets in-memory cursors and cooldowns (e.g., after user edits provider keys).
     */
    suspend fun reset(providerId: String? = null) = mutex.withLock {
        if (providerId != null) {
            nextCursorByProvider.remove(providerId)
        } else {
            nextCursorByProvider.clear()
            cooldownUntilMillisByKeyId.clear()
        }
    }

    suspend fun currentCursor(providerId: String): Int = mutex.withLock {
        nextCursorByProvider[providerId] ?: 0
    }

    companion object {
        /**
         * Pure filter utility usable synchronously in tests: excludes disabled and blank/whitespace keys.
         */
        fun filterActiveKeys(
            keys: List<AIAPIKeyEntry>,
            secretStore: SecretStore
        ): List<ResolvedAIApiKey> = buildList {
            keys.forEachIndexed { idx, item ->
                if (!item.enabled) return@forEachIndexed
                val secret = item.resolvedSecret(secretStore)?.trim()
                if (secret.isNullOrEmpty()) return@forEachIndexed
                add(
                    ResolvedAIApiKey(
                        id = item.id,
                        label = item.label,
                        secret = secret,
                        originalIndex = idx
                    )
                )
            }
        }

        /**
         * Returns true if [provider] targets a local endpoint (Ollama / localhost / loopback)
         * that may legitimately operate without an API key.
         */
        fun isKeylessLocalProvider(provider: AIProviderConfig): Boolean {
            if (provider.id.equals("ollama", ignoreCase = true)) return true
            val host = runCatching { URI(provider.baseURL.trim()).host?.lowercase(Locale.ROOT) }.getOrNull()
                ?: return false
            return host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]"
        }
    }
}
