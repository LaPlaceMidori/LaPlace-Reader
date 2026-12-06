package com.laplacereader.services.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit

data class ProxyTestResult(
    val success: Boolean,
    val statusCode: Int?,
    val latencyMs: Int,
    val message: String
)

sealed class ProxyTestError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    data object InvalidHost : ProxyTestError("代理服务器主机地址为空或无效。")
    data object InvalidPort : ProxyTestError("代理端口必须在 1 到 65535 之间。")
    data object InvalidTestURL : ProxyTestError("测试 URL 必须是有效的 http:// 或 https:// 地址。")
    class ConnectionFailed(detail: String, cause: Throwable? = null) : ProxyTestError("连接代理服务器失败：$detail", cause)
    data object TimedOut : ProxyTestError("代理服务器连接超时。")
    class InvalidProxyResponse(detail: String) : ProxyTestError("代理服务器返回了无效的 HTTP 响应：$detail")
    class ProxyRejected(val statusCode: Int, val statusLine: String) :
        ProxyTestError("代理服务器拒绝了请求（HTTP $statusCode）：$statusLine")
}

/**
 * Strict HTTP/HTTPS proxy and direct connectivity tester.
 *
 * Connects directly to the proxy TCP socket and speaks HTTP proxy protocol
 * (`CONNECT` for HTTPS or absolute-URI `HEAD` for HTTP) with zero silent fallback to direct.
 */
object ProxyTester {

    /**
     * Strictly tests HTTP/HTTPS proxy connectivity by opening a raw TCP socket to `host:port`
     * and issuing either an HTTP `CONNECT` tunnel request (for `https://`) or an HTTP `HEAD`
     * request (for `http://`). Never silently falls back to a direct connection.
     */
    suspend fun testProxy(
        host: String,
        port: Int,
        testUrlString: String = "https://connectivitycheck.gstatic.com/generate_204",
        username: String? = null,
        password: String? = null,
        timeoutSeconds: Double = 8.0
    ): ProxyTestResult = withContext(Dispatchers.IO) {
        val startNanos = System.nanoTime()
        val trimmedHost = host.trim()
        if (trimmedHost.isEmpty()) {
            return@withContext ProxyTestResult(
                success = false,
                statusCode = null,
                latencyMs = 0,
                message = ProxyTestError.InvalidHost.message!!
            )
        }
        if (port !in 1..65535) {
            return@withContext ProxyTestResult(
                success = false,
                statusCode = null,
                latencyMs = 0,
                message = ProxyTestError.InvalidPort.message!!
            )
        }

        val targetUri = runCatching { URI(testUrlString.trim()) }.getOrNull()
        val scheme = targetUri?.scheme?.lowercase(Locale.ROOT)
        val targetHost = targetUri?.host?.trim().orEmpty()
        if (targetUri == null || (scheme != "http" && scheme != "https") || targetHost.isEmpty()) {
            return@withContext ProxyTestResult(
                success = false,
                statusCode = null,
                latencyMs = 0,
                message = ProxyTestError.InvalidTestURL.message!!
            )
        }

        val targetPort = if (targetUri.port > 0) targetUri.port else if (scheme == "https") 443 else 80
        val authHeader = if (!username.isNullOrEmpty()) {
            val encoded = Base64.getEncoder()
                .encodeToString("$username:${password.orEmpty()}".toByteArray(StandardCharsets.UTF_8))
            "Proxy-Authorization: Basic $encoded\r\n"
        } else {
            ""
        }

        val requestPayload = if (scheme == "https") {
            "CONNECT $targetHost:$targetPort HTTP/1.1\r\n" +
                "Host: $targetHost:$targetPort\r\n" +
                authHeader +
                "Proxy-Connection: Keep-Alive\r\n\r\n"
        } else {
            "HEAD ${targetUri.toASCIIString()} HTTP/1.1\r\n" +
                "Host: $targetHost\r\n" +
                authHeader +
                "Proxy-Connection: Close\r\n" +
                "Connection: Close\r\n\r\n"
        }

        val timeoutMs = (timeoutSeconds.coerceAtLeast(0.5) * 1000.0).toInt()
        try {
            val statusLine = performRawProxyHandshake(
                proxyHost = trimmedHost,
                proxyPort = port,
                payload = requestPayload.toByteArray(StandardCharsets.UTF_8),
                timeoutMs = timeoutMs
            )
            val elapsedMs = ((System.nanoTime() - startNanos) / 1_000_000L).toInt().coerceAtLeast(0)
            val statusCode = parseHttpStatusCode(statusLine)
                ?: return@withContext ProxyTestResult(
                    success = false,
                    statusCode = null,
                    latencyMs = elapsedMs,
                    message = ProxyTestError.InvalidProxyResponse(statusLine).message!!
                )

            val isSuccess = if (scheme == "https") {
                statusCode in 200..299
            } else {
                statusCode in 200..399
            }

            ProxyTestResult(
                success = isSuccess,
                statusCode = statusCode,
                latencyMs = elapsedMs,
                message = if (isSuccess) {
                    "代理连接成功（$statusLine）"
                } else {
                    ProxyTestError.ProxyRejected(statusCode, statusLine).message!!
                }
            )
        } catch (e: SocketTimeoutException) {
            val elapsedMs = ((System.nanoTime() - startNanos) / 1_000_000L).toInt().coerceAtLeast(0)
            ProxyTestResult(
                success = false,
                statusCode = null,
                latencyMs = elapsedMs,
                message = ProxyTestError.TimedOut.message!!
            )
        } catch (e: ProxyTestError) {
            val elapsedMs = ((System.nanoTime() - startNanos) / 1_000_000L).toInt().coerceAtLeast(0)
            ProxyTestResult(
                success = false,
                statusCode = null,
                latencyMs = elapsedMs,
                message = e.message ?: "连接代理服务器失败。"
            )
        } catch (e: Throwable) {
            val elapsedMs = ((System.nanoTime() - startNanos) / 1_000_000L).toInt().coerceAtLeast(0)
            ProxyTestResult(
                success = false,
                statusCode = null,
                latencyMs = elapsedMs,
                message = ProxyTestError.ConnectionFailed(e.message ?: e.javaClass.simpleName, e).message!!
            )
        }
    }

    /**
     * Tests connectivity using a configured [OkHttpClient] (either direct or through the configured proxy).
     */
    suspend fun testConnectivity(
        testUrlString: String = "https://connectivitycheck.gstatic.com/generate_204",
        clientFactory: NetworkClientFactory = NetworkClientFactory(),
        timeoutSeconds: Long = 8L
    ): ProxyTestResult = withContext(Dispatchers.IO) {
        val startNanos = System.nanoTime()
        val trimmedUrl = testUrlString.trim()
        val uri = runCatching { URI(trimmedUrl) }.getOrNull()
        val scheme = uri?.scheme?.lowercase(Locale.ROOT)
        if (uri == null || (scheme != "http" && scheme != "https") || uri.host.isNullOrBlank()) {
            return@withContext ProxyTestResult(
                success = false,
                statusCode = null,
                latencyMs = 0,
                message = ProxyTestError.InvalidTestURL.message!!
            )
        }

        val client: OkHttpClient = clientFactory.makeClient(
            connectTimeoutSeconds = timeoutSeconds,
            readTimeoutSeconds = timeoutSeconds,
            writeTimeoutSeconds = timeoutSeconds,
            callTimeoutSeconds = timeoutSeconds
        )
        val request = Request.Builder()
            .url(trimmedUrl)
            .head()
            .header("User-Agent", "LaPlaceReader/1.0")
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val elapsedMs = ((System.nanoTime() - startNanos) / 1_000_000L).toInt().coerceAtLeast(0)
                val code = response.code
                val ok = code in 200..399
                ProxyTestResult(
                    success = ok,
                    statusCode = code,
                    latencyMs = elapsedMs,
                    message = if (ok) {
                        "网络连接正常（HTTP $code，耗时 ${elapsedMs}ms）"
                    } else {
                        "网络测试返回异常状态码（HTTP $code）"
                    }
                )
            }
        } catch (e: SocketTimeoutException) {
            val elapsedMs = ((System.nanoTime() - startNanos) / 1_000_000L).toInt().coerceAtLeast(0)
            ProxyTestResult(
                success = false,
                statusCode = null,
                latencyMs = elapsedMs,
                message = "网络连接超时。"
            )
        } catch (e: Throwable) {
            val elapsedMs = ((System.nanoTime() - startNanos) / 1_000_000L).toInt().coerceAtLeast(0)
            ProxyTestResult(
                success = false,
                statusCode = null,
                latencyMs = elapsedMs,
                message = "网络连接失败：${e.message ?: e.javaClass.simpleName}"
            )
        }
    }

    /**
     * Parses status code from an HTTP status line like `HTTP/1.1 200 Connection established`.
     */
    fun parseHttpStatusCode(responseHeader: String): Int? {
        val firstLine = responseHeader
            .replace("\r\n", "\n")
            .lineSequence()
            .firstOrNull { it.isNotBlank() }
            ?: responseHeader
        val parts = firstLine.trim().split(Regex("\\s+"))
        if (parts.size < 2 || !parts[0].uppercase(Locale.ROOT).startsWith("HTTP/")) {
            return null
        }
        return parts[1].toIntOrNull()
    }

    private fun performRawProxyHandshake(
        proxyHost: String,
        proxyPort: Int,
        payload: ByteArray,
        timeoutMs: Int
    ): String {
        Socket().use { socket ->
            socket.soTimeout = timeoutMs
            socket.connect(InetSocketAddress(proxyHost, proxyPort), timeoutMs)
            val output = socket.getOutputStream()
            output.write(payload)
            output.flush()

            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1))
            val firstLine = reader.readLine()?.trim()
            if (firstLine.isNullOrEmpty()) {
                throw ProxyTestError.InvalidProxyResponse("代理返回了空响应")
            }
            return firstLine
        }
    }
}
