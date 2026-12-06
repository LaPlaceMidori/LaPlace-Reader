package com.laplacereader.core.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class SecretStoreException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Interface for secure secret storage (AI API keys, WebDAV passwords, Translation/TTS credentials).
 */
interface SecretStore {
    fun setString(key: String, value: String)
    fun getString(key: String): String?
    fun setBytes(key: String, value: ByteArray)
    fun getBytes(key: String): ByteArray?
    fun delete(key: String)
    fun contains(key: String): Boolean
    fun allKeys(): Set<String>
}

/**
 * Pure in-memory SecretStore implementation for JVM unit tests.
 */
class InMemorySecretStore : SecretStore {
    private val map = linkedMapOf<String, ByteArray>()

    override fun setString(key: String, value: String) {
        setBytes(key, value.toByteArray(StandardCharsets.UTF_8))
    }

    override fun getString(key: String): String? =
        getBytes(key)?.toString(StandardCharsets.UTF_8)

    override fun setBytes(key: String, value: ByteArray) {
        synchronized(map) {
            map[key] = value.copyOf()
        }
    }

    override fun getBytes(key: String): ByteArray? = synchronized(map) {
        map[key]?.copyOf()
    }

    override fun delete(key: String) {
        synchronized(map) {
            map.remove(key)
        }
    }

    override fun contains(key: String): Boolean = synchronized(map) {
        map.containsKey(key)
    }

    override fun allKeys(): Set<String> = synchronized(map) {
        map.keys.toSet()
    }
}

/**
 * Native Android Keystore AES-256-GCM encrypted secret store for AI API keys, WebDAV passwords,
 * and Translation/TTS keys.
 *
 * Uses `AndroidKeyStore` hardware/TEE-backed AES-256-GCM (`AES/GCM/NoPadding`) on real Android
 * devices, with a clean automatic software AES-256-GCM fallback in JVM/Robolectric unit tests
 * where the `AndroidKeyStore` JCA provider is unavailable.
 */
class KeystoreSecretStore private constructor(
    private val prefs: SharedPreferences?,
    private val keyAlias: String,
    private val allowSoftwareFallback: Boolean
) : SecretStore {

    private val lock = Any()
    private val inMemoryCiphertexts = linkedMapOf<String, String>()
    @Volatile
    private var softwareFallbackKey: SecretKey? = null

    val isUsingAndroidKeystore: Boolean
        get() = runCatching { resolveAndroidKeystoreKey() != null }.getOrDefault(false)

    constructor(
        context: Context,
        prefsName: String = DEFAULT_PREFS_NAME,
        keyAlias: String = DEFAULT_KEY_ALIAS,
        allowSoftwareFallback: Boolean = true
    ) : this(
        prefs = (context.applicationContext ?: context).getSharedPreferences(prefsName, Context.MODE_PRIVATE),
        keyAlias = keyAlias,
        allowSoftwareFallback = allowSoftwareFallback
    )

    override fun setString(key: String, value: String) {
        setBytes(key, value.toByteArray(StandardCharsets.UTF_8))
    }

    override fun getString(key: String): String? =
        getBytes(key)?.toString(StandardCharsets.UTF_8)

    override fun setBytes(key: String, value: ByteArray) {
        synchronized(lock) {
            val secretKey = obtainOrCreateSecretKey()
            val encryptedBlob = encryptAesGcm(secretKey, value)
            val encoded = Base64.getEncoder().encodeToString(encryptedBlob)
            if (prefs != null) {
                prefs.edit().putString(key, encoded).apply()
            } else {
                inMemoryCiphertexts[key] = encoded
            }
        }
    }

    override fun getBytes(key: String): ByteArray? = synchronized(lock) {
        val encoded = prefs?.getString(key, null) ?: inMemoryCiphertexts[key] ?: return null
        val blob = runCatching { Base64.getDecoder().decode(encoded) }.getOrNull() ?: return null
        val secretKey = obtainOrCreateSecretKey()
        runCatching { decryptAesGcm(secretKey, blob) }.getOrNull()
    }

    override fun delete(key: String) {
        synchronized(lock) {
            prefs?.edit()?.remove(key)?.apply()
            inMemoryCiphertexts.remove(key)
        }
    }

    override fun contains(key: String): Boolean = synchronized(lock) {
        if (key == INTERNAL_FALLBACK_KEY_PREF) return false
        prefs?.contains(key) ?: inMemoryCiphertexts.containsKey(key)
    }

    override fun allKeys(): Set<String> = synchronized(lock) {
        (prefs?.all?.keys ?: inMemoryCiphertexts.keys)
            .filterTo(linkedSetOf()) { it != INTERNAL_FALLBACK_KEY_PREF }
    }

    private fun obtainOrCreateSecretKey(): SecretKey {
        val ksKey = runCatching { resolveAndroidKeystoreKey() }.getOrNull()
        if (ksKey != null) return ksKey

        if (!allowSoftwareFallback) {
            throw SecretStoreException("Android Keystore 不可用且已禁用回退模式")
        }

        softwareFallbackKey?.let { return it }

        // Deterministic per-store AES-256 fallback key for JVM/Robolectric test runs
        val keyBytes = ByteArray(32)
        val storedKeyB64 = prefs?.getString(INTERNAL_FALLBACK_KEY_PREF, null)
        val created = if (storedKeyB64 != null) {
            runCatching {
                val decoded = Base64.getDecoder().decode(storedKeyB64)
                if (decoded.size == 32) SecretKeySpec(decoded, "AES") else null
            }.getOrNull()
        } else {
            null
        } ?: run {
            SecureRandom().nextBytes(keyBytes)
            prefs?.edit()?.putString(
                INTERNAL_FALLBACK_KEY_PREF,
                Base64.getEncoder().encodeToString(keyBytes)
            )?.apply()
            SecretKeySpec(keyBytes, "AES")
        }
        softwareFallbackKey = created
        return created
    }

    private fun resolveAndroidKeystoreKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER)
        keyStore.load(null)
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun encryptAesGcm(secretKey: SecretKey, plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext)
        // Format: [1 byte ivLength][iv][ciphertext+tag]
        val output = ByteArray(1 + iv.size + ciphertext.size)
        output[0] = iv.size.toByte()
        System.arraycopy(iv, 0, output, 1, iv.size)
        System.arraycopy(ciphertext, 0, output, 1 + iv.size, ciphertext.size)
        return output
    }

    private fun decryptAesGcm(secretKey: SecretKey, blob: ByteArray): ByteArray {
        if (blob.size < 2) throw SecretStoreException("密文数据损坏")
        val ivLength = blob[0].toInt() and 0xFF
        if (ivLength <= 0 || blob.size <= 1 + ivLength) {
            throw SecretStoreException("密文 IV 长度无效")
        }
        val iv = blob.copyOfRange(1, 1 + ivLength)
        val ciphertext = blob.copyOfRange(1 + ivLength, blob.size)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        return cipher.doFinal(ciphertext)
    }

    companion object {
        private const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_LENGTH_BITS = 128
        private const val DEFAULT_PREFS_NAME = "com.laplacereader.secure_secrets"
        private const val DEFAULT_KEY_ALIAS = "com.laplacereader.master_aes256_gcm"
        private const val INTERNAL_FALLBACK_KEY_PREF = "__laplace_test_fallback_key__"

        /**
         * Creates an AES-256-GCM software-backed instance suitable for headless JVM unit tests.
         */
        fun forJvmTesting(keyAlias: String = DEFAULT_KEY_ALIAS): KeystoreSecretStore =
            KeystoreSecretStore(prefs = null, keyAlias = keyAlias, allowSoftwareFallback = true)
    }
}
