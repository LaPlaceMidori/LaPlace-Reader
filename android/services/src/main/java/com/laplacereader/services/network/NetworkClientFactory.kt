package com.laplacereader.services.network

import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.config.NetworkSettings
import kotlinx.serialization.Serializable
import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Proxy protocol type supported by [NetworkClientConfig].
 */
@Serializable
enum class ProxyProtocolType {
    HTTP,
    SOCKS
}

/**
 * Snapshot of network proxy and scoped custom CA certificate settings.
 * Can be constructed directly in tests or bridged from [NetworkSettings].
 */
@Serializable
data class NetworkClientConfig(
    val httpProxyEnabled: Boolean = false,
    val httpProxyHost: String = "",
    val httpProxyPort: Int = 7890,
    val proxyType: ProxyProtocolType = ProxyProtocolType.HTTP,
    val httpProxyUsername: String? = null,
    val httpProxyPassword: String? = null,
    val customCACertificatePaths: List<String> = emptyList(),
    val customCAAllowedHosts: List<String> = emptyList(),
    val allowInsecureTLS: Boolean = false,
    val connectTimeoutSeconds: Long = 30L,
    val readTimeoutSeconds: Long = 60L,
    val writeTimeoutSeconds: Long = 60L,
    val callTimeoutSeconds: Long = 0L
) {
    companion object {
        fun fromPreferences(
            preferences: NetworkSettings,
            storage: AppStoragePaths
        ): NetworkClientConfig {
            val certPaths = if (preferences.customCAEnabled) {
                if (preferences.customCACertificateFileNames.isEmpty()) {
                    storage.listCertificates().map { it.absolutePath }
                } else {
                    preferences.customCACertificateFileNames.map { fileName ->
                        if (fileName.startsWith("/")) {
                            fileName
                        } else {
                            File(storage.certificatesDirectory, fileName).absolutePath
                        }
                    }
                }
            } else {
                emptyList()
            }

            return NetworkClientConfig(
                httpProxyEnabled = preferences.proxyEnabled,
                httpProxyHost = preferences.proxyHost,
                httpProxyPort = preferences.proxyPort,
                customCACertificatePaths = certPaths,
                customCAAllowedHosts = if (preferences.customCAEnabled) {
                    preferences.customCAAllowedHosts
                } else {
                    emptyList()
                }
            )
        }
    }
}

/**
 * Loads user-imported `.pem`, `.crt`, `.cer`, or `.der` X.509 certificates as [X509Certificate] instances.
 */
object CustomCertificateLoader {
    fun loadCertificates(filePaths: List<String>): List<X509Certificate> {
        val result = mutableListOf<X509Certificate>()
        for (rawPath in filePaths) {
            val trimmed = rawPath.trim()
            if (trimmed.isEmpty()) continue
            val file = File(trimmed)
            if (!file.exists() || !file.isFile) continue
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: continue
            result.addAll(parseCertificates(bytes))
        }
        return result
    }

    fun parseCertificates(data: ByteArray): List<X509Certificate> {
        if (data.isEmpty()) return emptyList()
        val certFactory = runCatching { CertificateFactory.getInstance("X.509") }.getOrNull() ?: return emptyList()

        // First try direct DER or multi-PEM stream via CertificateFactory
        val directCerts = runCatching {
            ByteArrayInputStream(data).use { input ->
                certFactory.generateCertificates(input)
                    .filterIsInstance<X509Certificate>()
            }
        }.getOrNull()
        if (!directCerts.isNullOrEmpty()) {
            return directCerts
        }

        // Manual PEM block extraction fallback
        val text = data.toString(Charsets.UTF_8)
        val beginMarker = "-----BEGIN CERTIFICATE-----"
        val endMarker = "-----END CERTIFICATE-----"
        val certs = mutableListOf<X509Certificate>()
        var searchStart = 0

        while (true) {
            val beginIdx = text.indexOf(beginMarker, startIndex = searchStart)
            if (beginIdx < 0) break
            val bodyStart = beginIdx + beginMarker.length
            val endIdx = text.indexOf(endMarker, startIndex = bodyStart)
            if (endIdx < 0) break

            val base64Body = text.substring(bodyStart, endIdx).replace(Regex("\\s+"), "")
            runCatching {
                val der = Base64.getDecoder().decode(base64Body)
                val cert = certFactory.generateCertificate(ByteArrayInputStream(der)) as? X509Certificate
                if (cert != null) certs.add(cert)
            }
            searchStart = endIdx + endMarker.length
        }
        return certs
    }
}

/**
 * Hostname matching helper and scoped custom-CA trust configuration.
 *
 * SECURITY: Custom CA certificates are trusted alongside system anchors without globally disabling
 * TLS verification. [allowInsecureTLS] is strictly opt-in (false by default).
 */
object ScopedTlsHelper {

    fun hostMatchesAllowed(host: String, allowedHosts: List<String>): Boolean {
        val normalizedHost = host.trim().lowercase(Locale.ROOT)
        if (normalizedHost.isEmpty()) return false

        for (rawPattern in allowedHosts) {
            val pattern = rawPattern.trim().lowercase(Locale.ROOT)
            if (pattern.isEmpty()) continue
            if (pattern == normalizedHost) return true
            if (pattern.startsWith("*.")) {
                val suffix = pattern.substring(1) // ".example.com"
                if (normalizedHost.endsWith(suffix) && normalizedHost.length > suffix.length) {
                    return true
                }
            }
        }
        return false
    }

    internal fun buildSystemTrustManager(): X509TrustManager {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(null as KeyStore?)
        return tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    internal fun buildCombinedTrustManager(customCerts: List<X509Certificate>): X509TrustManager {
        val systemTm = buildSystemTrustManager()
        if (customCerts.isEmpty()) return systemTm

        val customKeyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            customCerts.forEachIndexed { idx, cert ->
                setCertificateEntry("laplace_custom_ca_$idx", cert)
            }
        }
        val customTmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(customKeyStore)
        }
        val customTm = customTmf.trustManagers.filterIsInstance<X509TrustManager>().first()

        return object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
                try {
                    systemTm.checkClientTrusted(chain, authType)
                } catch (_: CertificateException) {
                    customTm.checkClientTrusted(chain, authType)
                }
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                try {
                    systemTm.checkServerTrusted(chain, authType)
                } catch (systemErr: CertificateException) {
                    try {
                        customTm.checkServerTrusted(chain, authType)
                    } catch (_: CertificateException) {
                        throw systemErr
                    }
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> =
                systemTm.acceptedIssuers + customTm.acceptedIssuers
        }
    }

    internal fun buildInsecureTrustManager(): X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    internal fun createSslContext(trustManager: X509TrustManager): SSLSocketFactory {
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
        return sslContext.socketFactory
    }

    internal fun buildScopedHostnameVerifier(
        allowedHosts: List<String>,
        allowInsecureTLS: Boolean
    ): HostnameVerifier {
        val defaultVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
        if (allowInsecureTLS) {
            return HostnameVerifier { _, _ -> true }
        }
        if (allowedHosts.isEmpty()) {
            return defaultVerifier
        }
        return HostnameVerifier { hostname, session ->
            if (defaultVerifier.verify(hostname, session)) {
                true
            } else {
                // Allow custom-CA scoped host verification only if certificate chain was accepted
                // and hostname explicitly matches allowedHosts.
                hostMatchesAllowed(hostname, allowedHosts) && runCatching {
                    session.peerCertificates.isNotEmpty()
                }.getOrDefault(false)
            }
        }
    }
}

/**
 * ProxySelector honoring configured HTTP/SOCKS proxy while ALWAYS bypassing loopback addresses
 * (`localhost`, `127.0.0.1`, `::1`, `*.local`).
 */
internal class BypassLoopbackProxySelector(
    private val proxy: Proxy
) : ProxySelector() {

    override fun select(uri: URI?): List<Proxy> {
        val host = uri?.host?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (host.isEmpty() ||
            host == "localhost" ||
            host == "127.0.0.1" ||
            host == "::1" ||
            host == "[::1]" ||
            host.endsWith(".local")
        ) {
            return listOf(Proxy.NO_PROXY)
        }
        return listOf(proxy)
    }

    override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
        // Do not silently fall back to direct when a proxy is configured.
    }
}

/**
 * Factory for creating properly configured [OkHttpClient] instances honoring [NetworkClientConfig]:
 * - HTTP/SOCKS proxy with loopback bypass (`localhost`, `127.0.0.1`, `::1`, `*.local`) and Basic auth
 * - Custom X.509 CA certificates from `storage.certificatesDirectory`
 * - Optional explicit `allowInsecureTLS`
 * - Sensible connect/read/write timeouts
 */
class NetworkClientFactory(
    initialConfig: NetworkClientConfig = NetworkClientConfig()
) {
    private val lock = Any()
    private var config: NetworkClientConfig = initialConfig
    private var cachedClient: OkHttpClient? = null

    val currentConfig: NetworkClientConfig
        get() = synchronized(lock) { config }

    fun updateConfig(newConfig: NetworkClientConfig) {
        synchronized(lock) {
            config = newConfig
            cachedClient = null
        }
    }

    fun updateFromPreferences(preferences: NetworkSettings, storage: AppStoragePaths) {
        updateConfig(NetworkClientConfig.fromPreferences(preferences, storage))
    }

    /**
     * Returns a shared [OkHttpClient] configured according to the latest [NetworkClientConfig].
     */
    fun sharedClient(): OkHttpClient = synchronized(lock) {
        cachedClient?.let { return it }
        val built = buildClient(
            cfg = config,
            customCertificates = CustomCertificateLoader.loadCertificates(config.customCACertificatePaths),
            followRedirects = true,
            followSslRedirects = true
        )
        cachedClient = built
        built
    }

    /**
     * Builds a fresh [OkHttpClient] with optional overrides (e.g. disabling automatic redirects for WebDAV,
     * disabling read timeout for long-lived SSE streams, or passing explicit certificates in unit tests).
     */
    fun makeClient(
        customCertificates: List<X509Certificate>? = null,
        connectTimeoutSeconds: Long? = null,
        readTimeoutSeconds: Long? = null,
        writeTimeoutSeconds: Long? = null,
        callTimeoutSeconds: Long? = null,
        followRedirects: Boolean = true,
        followSslRedirects: Boolean = followRedirects
    ): OkHttpClient {
        val base = currentConfig
        val effective = base.copy(
            connectTimeoutSeconds = connectTimeoutSeconds ?: base.connectTimeoutSeconds,
            readTimeoutSeconds = readTimeoutSeconds ?: base.readTimeoutSeconds,
            writeTimeoutSeconds = writeTimeoutSeconds ?: base.writeTimeoutSeconds,
            callTimeoutSeconds = callTimeoutSeconds ?: base.callTimeoutSeconds
        )
        val certs = customCertificates ?: CustomCertificateLoader.loadCertificates(effective.customCACertificatePaths)
        return buildClient(
            cfg = effective,
            customCertificates = certs,
            followRedirects = followRedirects,
            followSslRedirects = followSslRedirects
        )
    }

    /**
     * Builds a dedicated [OkHttpClient] for SSE streaming where `readTimeout` is unlimited (or extended)
     * so slow reasoning models do not prematurely time out between tokens.
     */
    fun makeStreamingClient(
        connectTimeoutSeconds: Long = 30L,
        readTimeoutSeconds: Long = 0L,
        writeTimeoutSeconds: Long = 60L
    ): OkHttpClient = makeClient(
        connectTimeoutSeconds = connectTimeoutSeconds,
        readTimeoutSeconds = readTimeoutSeconds,
        writeTimeoutSeconds = writeTimeoutSeconds,
        callTimeoutSeconds = 0L
    )

    companion object {
        fun buildClient(
            cfg: NetworkClientConfig,
            customCertificates: List<X509Certificate> = emptyList(),
            followRedirects: Boolean = true,
            followSslRedirects: Boolean = followRedirects
        ): OkHttpClient {
            val builder = OkHttpClient.Builder()
                .connectTimeout(cfg.connectTimeoutSeconds.coerceAtLeast(0L), TimeUnit.SECONDS)
                .readTimeout(cfg.readTimeoutSeconds.coerceAtLeast(0L), TimeUnit.SECONDS)
                .writeTimeout(cfg.writeTimeoutSeconds.coerceAtLeast(0L), TimeUnit.SECONDS)
                .callTimeout(cfg.callTimeoutSeconds.coerceAtLeast(0L), TimeUnit.SECONDS)
                .followRedirects(followRedirects)
                .followSslRedirects(followSslRedirects)
                .retryOnConnectionFailure(true)

            val trimmedHost = cfg.httpProxyHost.trim()
            if (cfg.httpProxyEnabled && trimmedHost.isNotEmpty() && cfg.httpProxyPort in 1..65535) {
                val javaProxyType = when (cfg.proxyType) {
                    ProxyProtocolType.HTTP -> Proxy.Type.HTTP
                    ProxyProtocolType.SOCKS -> Proxy.Type.SOCKS
                }
                val proxy = Proxy(javaProxyType, InetSocketAddress.createUnresolved(trimmedHost, cfg.httpProxyPort))
                builder.proxySelector(BypassLoopbackProxySelector(proxy))

                val user = cfg.httpProxyUsername
                if (!user.isNullOrEmpty() && cfg.proxyType == ProxyProtocolType.HTTP) {
                    val credential = Credentials.basic(user, cfg.httpProxyPassword.orEmpty())
                    builder.proxyAuthenticator(object : Authenticator {
                        override fun authenticate(route: Route?, response: Response): Request? {
                            if (response.request.header("Proxy-Authorization") != null) {
                                return null
                            }
                            return response.request.newBuilder()
                                .header("Proxy-Authorization", credential)
                                .build()
                        }
                    })
                }
            }

            if (cfg.allowInsecureTLS) {
                val insecureTm = ScopedTlsHelper.buildInsecureTrustManager()
                builder.sslSocketFactory(ScopedTlsHelper.createSslContext(insecureTm), insecureTm)
                builder.hostnameVerifier(ScopedTlsHelper.buildScopedHostnameVerifier(emptyList(), allowInsecureTLS = true))
            } else if (customCertificates.isNotEmpty()) {
                val combinedTm = ScopedTlsHelper.buildCombinedTrustManager(customCertificates)
                builder.sslSocketFactory(ScopedTlsHelper.createSslContext(combinedTm), combinedTm)
                builder.hostnameVerifier(
                    ScopedTlsHelper.buildScopedHostnameVerifier(cfg.customCAAllowedHosts, allowInsecureTLS = false)
                )
            }

            return builder.build()
        }
    }
}
