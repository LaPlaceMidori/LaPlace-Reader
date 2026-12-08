package com.laplacereader.services.sync

import com.laplacereader.core.model.Iso8601DateHelper
import com.laplacereader.core.model.RemoteFileInfo
import com.laplacereader.services.network.NetworkClientFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import javax.xml.parsers.DocumentBuilderFactory

/**
 * WebDAV `PROPFIND` / `HEAD` 返回的远端资源元数据。
 */
@Serializable
data class WebDAVResource(
    val path: String,
    val name: String,
    val isDirectory: Boolean = false,
    val contentLength: Long = 0L,
    val lastModifiedEpochMillis: Long? = null,
    val etag: String? = null
) {
    fun toRemoteFileInfo(): RemoteFileInfo = RemoteFileInfo(
        path = path,
        name = name,
        isDirectory = isDirectory,
        size = contentLength,
        modifiedTime = lastModifiedEpochMillis,
        etag = etag
    )
}

/**
 * 显式区分资源存在（[Found]）、明确不存在（HTTP 404 -> [NotFound]）与网络/鉴权异常（抛出 [WebDAVError]）。
 * 彻底杜绝将网络中断误判为云端文件不存在而覆盖云端数据。
 */
sealed class WebDAVPropsLookupResult {
    data class Found(val resource: WebDAVResource) : WebDAVPropsLookupResult()
    data object NotFound : WebDAVPropsLookupResult()
}

/**
 * WebDAV 操作错误（简体中文用户提示）。
 */
sealed class WebDAVError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class InvalidURL(val rawUrl: String) : WebDAVError("无效的 WebDAV 地址：$rawUrl")
    data object Unauthorized : WebDAVError("WebDAV 认证失败（HTTP 401/403），请检查用户名和密码。")
    class NotFound(val remotePath: String) : WebDAVError("未找到 WebDAV 资源（404）：$remotePath")
    class HttpError(val statusCode: Int, val serverMessage: String) :
        WebDAVError("WebDAV 服务器返回错误（HTTP $statusCode）：$serverMessage")
    class TooManyRedirects(val maxHops: Int) : WebDAVError("WebDAV 请求重定向次数超过上限（$maxHops 次）。")
    data object InvalidResponse : WebDAVError("WebDAV 服务器返回了非 HTTP 响应。")
    class XmlParseError(val detail: String, cause: Throwable? = null) :
        WebDAVError("解析 WebDAV XML 响应失败：$detail", cause)
    class NetworkError(val detail: String, cause: Throwable? = null) :
        WebDAVError("WebDAV 网络错误：$detail", cause)
}

/**
 * WebDAV 重定向安全策略：
 * - 最多跟随 5 跳（防止无限重定向）
 * - 跨源重定向（协议、主机或端口变化）时严格剥离 `Authorization` 请求头，防止向第三方 CDN 泄漏凭据
 * - 对 301/302/307/308 保留原始 WebDAV 方法与请求体，对 303 转换为 GET
 */
object WebDAVRedirectPolicy {
    const val MAX_REDIRECTS = 5
    val REDIRECT_STATUS_CODES: Set<Int> = setOf(301, 302, 303, 307, 308)

    fun isSameOrigin(a: HttpUrl, b: HttpUrl): Boolean =
        a.scheme.equals(b.scheme, ignoreCase = true) &&
            a.host.equals(b.host, ignoreCase = true) &&
            a.port == b.port

    fun isSameOrigin(a: URI, b: URI): Boolean {
        val schemeA = a.scheme?.lowercase(Locale.ROOT).orEmpty()
        val schemeB = b.scheme?.lowercase(Locale.ROOT).orEmpty()
        val hostA = a.host?.lowercase(Locale.ROOT).orEmpty()
        val hostB = b.host?.lowercase(Locale.ROOT).orEmpty()
        val portA = if (a.port > 0) a.port else if (schemeA == "https") 443 else 80
        val portB = if (b.port > 0) b.port else if (schemeB == "https") 443 else 80
        return schemeA.isNotEmpty() &&
            hostA.isNotEmpty() &&
            schemeA == schemeB &&
            hostA == hostB &&
            portA == portB
    }

    fun makeRedirectedRequest(
        originalRequest: Request,
        responseStatusCode: Int,
        locationHeader: String
    ): Request? {
        val trimmedLocation = locationHeader.trim()
        if (trimmedLocation.isEmpty()) return null
        val resolvedUrl = originalRequest.url.resolve(trimmedLocation)
            ?: originalRequest.url.resolve(trimmedLocation.replace(" ", "%20"))
            ?: return null
        val scheme = resolvedUrl.scheme.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null

        val sameOrigin = isSameOrigin(originalRequest.url, resolvedUrl)
        val builder = Request.Builder().url(resolvedUrl)

        if (responseStatusCode == 303) {
            builder.method("GET", null)
        } else {
            builder.method(originalRequest.method, originalRequest.body)
        }

        val headers = originalRequest.headers
        for (i in 0 until headers.size) {
            val name = headers.name(i)
            val value = headers.value(i)
            if (!sameOrigin && (
                    name.equals("Authorization", ignoreCase = true) ||
                        name.equals("Cookie", ignoreCase = true)
                    )
            ) {
                // 关键安全边界：跨源跳转必须剥离认证凭据与 Cookie
                continue
            }
            if (name.equals("Host", ignoreCase = true)) {
                continue
            }
            if (responseStatusCode == 303 && (
                    name.equals("Content-Length", ignoreCase = true) ||
                        name.equals("Content-Type", ignoreCase = true)
                    )
            ) {
                continue
            }
            builder.addHeader(name, value)
        }

        return builder.build()
    }
}

/**
 * WebDAV 传输层抽象接口，便于 [SyncCoordinator] 进行确定性单元测试与替身注入。
 */
interface WebDAVTransport {
    suspend fun testConnection()
    suspend fun readProps(remotePath: String): WebDAVPropsLookupResult
    suspend fun listDirectory(remotePath: String): List<WebDAVResource>
    suspend fun createDirectory(remotePath: String, recursive: Boolean = true)
    suspend fun head(remotePath: String): WebDAVPropsLookupResult = readProps(remotePath)
    suspend fun downloadData(remotePath: String): ByteArray
    suspend fun downloadFile(remotePath: String, localFile: File)
    suspend fun uploadData(
        data: ByteArray,
        remotePath: String,
        contentType: String = "application/octet-stream"
    )
    suspend fun uploadFile(
        localFile: File,
        remotePath: String,
        contentType: String = "application/octet-stream"
    )
    suspend fun move(from: String, to: String, overwrite: Boolean = true)
    suspend fun delete(remotePath: String)
}

/**
 * 基于 OkHttp 4.12 的纯 Kotlin WebDAV 客户端。
 * 支持 `PROPFIND`（Depth 0/1）、`MKCOL`、`HEAD`、`GET`、`PUT`、`MOVE`、`DELETE`，
 * 具备严格重定向控制、逐路径段百分号编码以及流式文件读写能力。
 */
class WebDAVClient(
    val baseUrl: HttpUrl,
    val username: String,
    private val password: String,
    clientFactory: NetworkClientFactory = NetworkClientFactory()
) : WebDAVTransport {

    private val client: OkHttpClient = clientFactory.makeClient(
        followRedirects = false,
        followSslRedirects = false
    )

    constructor(
        baseUrlString: String,
        username: String,
        password: String,
        clientFactory: NetworkClientFactory = NetworkClientFactory()
    ) : this(
        baseUrl = parseAndValidateBaseUrl(baseUrlString),
        username = username,
        password = password,
        clientFactory = clientFactory
    )

    override suspend fun testConnection() {
        val lookup = readProps("")
        if (lookup is WebDAVPropsLookupResult.NotFound) {
            throw WebDAVError.NotFound(safeLogUrl(baseUrl))
        }
    }

    override suspend fun readProps(remotePath: String): WebDAVPropsLookupResult {
        val url = buildUrl(remotePath)
        val body = PROPFIND_REQUEST_XML.toRequestBody(XML_MEDIA_TYPE)
        val request = newRequestBuilder(url)
            .method("PROPFIND", body)
            .header("Depth", "0")
            .build()

        return executeWithRedirects(request) { response ->
            if (response.code == 404) {
                return@executeWithRedirects WebDAVPropsLookupResult.NotFound
            }
            validateStatus(response, remotePath, ACCEPTABLE_PROPFIND_CODES)
            val xmlBytes = response.body?.bytes() ?: ByteArray(0)
            val resources = WebDAVXMLParser.parseMultistatus(xmlBytes, baseUrl.encodedPath)
            val first = resources.firstOrNull()
            if (first != null) {
                WebDAVPropsLookupResult.Found(first)
            } else {
                val normalized = normalizeRemotePath(remotePath)
                WebDAVPropsLookupResult.Found(
                    WebDAVResource(
                        path = normalized,
                        name = normalized.substringAfterLast('/'),
                        isDirectory = remotePath.isEmpty() || remotePath.endsWith("/"),
                        contentLength = 0L,
                        lastModifiedEpochMillis = null,
                        etag = null
                    )
                )
            }
        }
    }

    override suspend fun listDirectory(remotePath: String): List<WebDAVResource> {
        val normalizedDir = normalizeRemotePath(remotePath)
        val dirPath = if (normalizedDir.isEmpty()) "" else "$normalizedDir/"
        val url = buildUrl(dirPath)
        val body = PROPFIND_REQUEST_XML.toRequestBody(XML_MEDIA_TYPE)
        val request = newRequestBuilder(url)
            .method("PROPFIND", body)
            .header("Depth", "1")
            .build()

        return executeWithRedirects(request) { response ->
            if (response.code == 404) {
                return@executeWithRedirects emptyList()
            }
            validateStatus(response, remotePath, ACCEPTABLE_PROPFIND_CODES)
            val xmlBytes = response.body?.bytes() ?: ByteArray(0)
            val allItems = WebDAVXMLParser.parseMultistatus(xmlBytes, baseUrl.encodedPath)
            val targetTrimmed = normalizedDir.trim('/')
            allItems.filter { item ->
                item.path.trim('/') != targetTrimmed
            }
        }
    }

    override suspend fun createDirectory(remotePath: String, recursive: Boolean) {
        val normalized = normalizeRemotePath(remotePath)
        if (normalized.isEmpty()) return

        if (directoryExists(normalized)) {
            return
        }

        if (recursive) {
            val parts = normalized.split('/').filter { it.isNotEmpty() }
            var current = ""
            for (part in parts) {
                current = if (current.isEmpty()) part else "$current/$part"
                if (current != normalized && directoryExists(current)) {
                    continue
                }
                mkcolSingle(current)
            }
        } else {
            mkcolSingle(normalized)
        }
    }

    private suspend fun directoryExists(normalizedPath: String, tryWithoutTrailingSlash: Boolean = false): Boolean {
        return try {
            val withSlash = readProps("$normalizedPath/")
            if (withSlash is WebDAVPropsLookupResult.Found && withSlash.resource.isDirectory) {
                true
            } else if (!tryWithoutTrailingSlash && withSlash is WebDAVPropsLookupResult.NotFound) {
                false
            } else {
                val withoutSlash = readProps(normalizedPath)
                withoutSlash is WebDAVPropsLookupResult.Found && withoutSlash.resource.isDirectory
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (auth: WebDAVError.Unauthorized) {
            throw auth
        } catch (_: Throwable) {
            false
        }
    }

    private suspend fun mkcolSingle(remotePath: String) {
        val url = buildUrl("$remotePath/")
        val request = newRequestBuilder(url)
            .method("MKCOL", null)
            .build()

        val ambiguousFailure = executeWithRedirects(request) { response ->
            when (response.code) {
                in ACCEPTABLE_MKCOL_CODES -> null
                301, 403, 409 -> response.code to response.message.ifBlank { "HTTP ${response.code}" }
                else -> {
                    validateStatus(response, remotePath, ACCEPTABLE_MKCOL_CODES)
                    null
                }
            }
        }

        if (ambiguousFailure != null) {
            // Some WebDAV servers (e.g. Jianguoyun/Nextcloud/AList) return 301/403/409
            // when creating an already-existing directory; verify via PROPFIND before failing.
            if (directoryExists(remotePath, tryWithoutTrailingSlash = true)) {
                return
            }
            val (statusCode, reason) = ambiguousFailure
            if (statusCode == 403) {
                throw WebDAVError.Unauthorized
            }
            throw WebDAVError.HttpError(statusCode, reason)
        }
    }

    override suspend fun head(remotePath: String): WebDAVPropsLookupResult {
        val url = buildUrl(remotePath)
        val request = newRequestBuilder(url)
            .head()
            .build()

        return executeWithRedirects(request) { response ->
            if (response.code == 404) {
                return@executeWithRedirects WebDAVPropsLookupResult.NotFound
            }
            validateStatus(response, remotePath, ACCEPTABLE_HEAD_CODES)
            val normalized = normalizeRemotePath(remotePath)
            val contentLength = response.header("Content-Length")?.trim()?.toLongOrNull() ?: 0L
            val lastModified = response.header("Last-Modified")?.let { WebDAVXMLParser.parseHttpDate(it) }
            val etag = response.header("ETag")?.trim()?.trim('"')?.ifEmpty { null }
            WebDAVPropsLookupResult.Found(
                WebDAVResource(
                    path = normalized,
                    name = normalized.substringAfterLast('/'),
                    isDirectory = remotePath.isEmpty() || remotePath.endsWith("/"),
                    contentLength = contentLength,
                    lastModifiedEpochMillis = lastModified,
                    etag = etag
                )
            )
        }
    }

    override suspend fun downloadData(remotePath: String): ByteArray {
        val url = buildUrl(remotePath)
        val request = newRequestBuilder(url)
            .get()
            .build()

        return executeWithRedirects(request) { response ->
            validateStatus(response, remotePath, ACCEPTABLE_GET_CODES)
            response.body?.bytes() ?: ByteArray(0)
        }
    }

    override suspend fun downloadFile(remotePath: String, localFile: File) {
        val url = buildUrl(remotePath)
        val request = newRequestBuilder(url)
            .get()
            .build()

        executeWithRedirects(request) { response ->
            validateStatus(response, remotePath, ACCEPTABLE_GET_CODES)
            val parentDir = localFile.parentFile
            if (parentDir != null && !parentDir.exists()) {
                parentDir.mkdirs()
            }
            val tempFile = File(parentDir, ".${localFile.name}.${UUID.randomUUID()}.part")
            try {
                val body = response.body
                val expectedLength = body?.contentLength() ?: -1L
                val inputStream = body?.byteStream()
                var totalBytes = 0L
                FileOutputStream(tempFile).use { output ->
                    if (inputStream != null) {
                        inputStream.use { input ->
                            val buffer = ByteArray(STREAM_BUFFER_BYTES)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (read > 0) {
                                    output.write(buffer, 0, read)
                                    totalBytes += read
                                }
                            }
                        }
                    }
                    output.flush()
                }
                if (expectedLength > 0L && totalBytes < expectedLength) {
                    throw WebDAVError.NetworkError("下载中断：已接收 $totalBytes / $expectedLength 字节")
                }
                if (!tempFile.renameTo(localFile)) {
                    if (localFile.exists()) {
                        localFile.delete()
                    }
                    if (!tempFile.renameTo(localFile)) {
                        tempFile.copyTo(localFile, overwrite = true)
                        tempFile.delete()
                    }
                }
            } catch (t: Throwable) {
                runCatching { tempFile.delete() }
                if (t is WebDAVError || t is CancellationException) throw t
                throw WebDAVError.NetworkError("写入下载文件失败：${t.message ?: t.javaClass.simpleName}", t)
            }
        }
    }

    override suspend fun uploadData(data: ByteArray, remotePath: String, contentType: String) {
        val url = buildUrl(remotePath)
        val body = data.toRequestBody(contentType.toMediaTypeOrNull())
        val request = newRequestBuilder(url)
            .put(body)
            .build()

        executeWithRedirects(request) { response ->
            validateStatus(response, remotePath, ACCEPTABLE_PUT_CODES)
        }
    }

    override suspend fun uploadFile(localFile: File, remotePath: String, contentType: String) {
        val url = buildUrl(remotePath)
        val body = localFile.asRequestBody(contentType.toMediaTypeOrNull())
        val request = newRequestBuilder(url)
            .put(body)
            .build()

        executeWithRedirects(request) { response ->
            validateStatus(response, remotePath, ACCEPTABLE_PUT_CODES)
        }
    }

    override suspend fun move(from: String, to: String, overwrite: Boolean) {
        val srcUrl = buildUrl(from)
        val dstUrl = buildUrl(to)
        val request = newRequestBuilder(srcUrl)
            .method("MOVE", null)
            .header("Destination", dstUrl.toString())
            .header("Overwrite", if (overwrite) "T" else "F")
            .build()

        executeWithRedirects(request) { response ->
            validateStatus(response, from, ACCEPTABLE_MOVE_CODES)
        }
    }

    override suspend fun delete(remotePath: String) {
        val url = buildUrl(remotePath)
        val request = newRequestBuilder(url)
            .delete()
            .build()

        executeWithRedirects(request) { response ->
            if (response.code == 404) {
                return@executeWithRedirects
            }
            validateStatus(response, remotePath, ACCEPTABLE_DELETE_CODES)
        }
    }

    /**
     * 为相对 WebDAV 路径构造逐段百分号编码后的完整 [HttpUrl]，正确处理空格、括号与中文字符。
     */
    fun buildUrl(remotePath: String): HttpUrl = Companion.buildUrl(baseUrl, remotePath)

    private fun newRequestBuilder(url: HttpUrl): Request.Builder {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
        if (username.isNotEmpty() || password.isNotEmpty()) {
            val credential = Credentials.basic(username, password, StandardCharsets.UTF_8)
            builder.header("Authorization", credential)
        }
        return builder
    }

    private suspend fun <T> executeWithRedirects(
        initialRequest: Request,
        handler: suspend (Response) -> T
    ): T = withContext(Dispatchers.IO) {
        var currentRequest = initialRequest
        var hopCount = 0

        while (hopCount <= WebDAVRedirectPolicy.MAX_REDIRECTS) {
            currentCoroutineContext().ensureActive()
            val logUrl = safeLogUrlForLogcat(currentRequest.url)
            val response = try {
                client.newCall(currentRequest).execute()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                runCatching {
                    android.util.Log.w(
                        LOG_TAG,
                        "WebDAV ${currentRequest.method} $logUrl -> ERROR ${t.javaClass.simpleName}: ${t.message}"
                    )
                }
                throw WebDAVError.NetworkError(t.message ?: t.javaClass.simpleName, t)
            }

            runCatching {
                android.util.Log.i(
                    LOG_TAG,
                    "WebDAV ${currentRequest.method} $logUrl -> HTTP ${response.code}"
                )
            }

            if (response.code in WebDAVRedirectPolicy.REDIRECT_STATUS_CODES) {
                val location = response.header("Location")
                if (!location.isNullOrBlank()) {
                    val statusCode = response.code
                    response.close()
                    hopCount += 1
                    if (hopCount > WebDAVRedirectPolicy.MAX_REDIRECTS) {
                        throw WebDAVError.TooManyRedirects(WebDAVRedirectPolicy.MAX_REDIRECTS)
                    }
                    currentRequest = WebDAVRedirectPolicy.makeRedirectedRequest(
                        originalRequest = currentRequest,
                        responseStatusCode = statusCode,
                        locationHeader = location
                    ) ?: throw WebDAVError.InvalidURL(location)
                    continue
                }
            }

            return@withContext response.use { finalResponse ->
                handler(finalResponse)
            }
        }
        throw WebDAVError.TooManyRedirects(WebDAVRedirectPolicy.MAX_REDIRECTS)
    }

    private fun validateStatus(response: Response, path: String, acceptable: Set<Int>) {
        if (response.code in acceptable) return
        if (response.code == 401 || response.code == 403) {
            throw WebDAVError.Unauthorized
        }
        if (response.code == 404) {
            throw WebDAVError.NotFound(safeLogUrl(response.request.url))
        }
        val reason = response.message.ifBlank { "HTTP ${response.code}" }
        throw WebDAVError.HttpError(response.code, reason)
    }

    companion object {
        private const val LOG_TAG = "LaPlaceSync"
        private const val USER_AGENT = "LaPlaceReader/1.0"
        private const val STREAM_BUFFER_BYTES = 64 * 1024
        private val XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaType()
        private val ACCEPTABLE_PROPFIND_CODES = setOf(200, 207)
        private val ACCEPTABLE_MKCOL_CODES = setOf(200, 201, 204, 405)
        private val ACCEPTABLE_HEAD_CODES = setOf(200, 204)
        private val ACCEPTABLE_GET_CODES = setOf(200, 206)
        private val ACCEPTABLE_PUT_CODES = setOf(200, 201, 204)
        private val ACCEPTABLE_MOVE_CODES = setOf(200, 201, 204)
        private val ACCEPTABLE_DELETE_CODES = setOf(200, 202, 204, 404)

        private const val PROPFIND_REQUEST_XML = """<?xml version="1.0" encoding="utf-8" ?>
<D:propfind xmlns:D="DAV:">
  <D:prop>
    <D:resourcetype/>
    <D:getcontentlength/>
    <D:getlastmodified/>
    <D:getetag/>
    <D:displayname/>
  </D:prop>
</D:propfind>"""

        fun buildUrl(baseUrl: HttpUrl, remotePath: String): HttpUrl {
            val trimmedRaw = remotePath.trim()
            val normalized = normalizeRemotePath(trimmedRaw)
            val preserveTrailingSlash = trimmedRaw.endsWith("/")

            if (normalized.isEmpty()) {
                return if (preserveTrailingSlash && !baseUrl.encodedPath.endsWith("/")) {
                    baseUrl.newBuilder().addPathSegment("").build()
                } else {
                    baseUrl
                }
            }

            val builder = baseUrl.newBuilder()
            val existingSegments = baseUrl.pathSegments
            if (existingSegments.isNotEmpty() && existingSegments.last().isEmpty()) {
                builder.removePathSegment(existingSegments.lastIndex)
            }

            for (segment in normalized.split('/').filter { it.isNotEmpty() }) {
                builder.addPathSegment(segment)
            }
            if (preserveTrailingSlash) {
                builder.addPathSegment("")
            }
            return builder.build()
        }

        internal fun safeLogUrl(url: HttpUrl): String =
            if (url.username.isEmpty() && url.password.isEmpty()) {
                url.toString()
            } else {
                url.newBuilder().username("").password("").build().toString()
            }

        private fun safeLogUrlForLogcat(url: HttpUrl): String {
            val sanitized = if (url.username.isEmpty() && url.password.isEmpty()) {
                url
            } else {
                url.newBuilder().username("").password("").build()
            }
            return if (sanitized.encodedQuery != null) {
                sanitized.newBuilder().encodedQuery(null).build().toString() + "?<redacted>"
            } else {
                sanitized.toString()
            }
        }

        internal fun normalizeRemotePath(path: String): String =
            path.trim().trim('/')

        private fun parseAndValidateBaseUrl(raw: String): HttpUrl {
            val trimmed = raw.trim()
            val parsed = trimmed.toHttpUrlOrNull()
                ?: throw WebDAVError.InvalidURL(raw)
            val scheme = parsed.scheme.lowercase(Locale.ROOT)
            if ((scheme != "http" && scheme != "https") || parsed.host.isBlank()) {
                throw WebDAVError.InvalidURL(raw)
            }
            return parsed
        }
    }
}

/**
 * 标准 JVM/Android 命名空间感知 WebDAV Multistatus XML 解析器。
 * 使用 `javax.xml.parsers.DocumentBuilderFactory`，在纯 JVM 单测与 Android 真机上行为完全一致。
 */
object WebDAVXMLParser {

    private val legacyHttpDateFormatters: List<DateTimeFormatter> = listOf(
        DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US),
        DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss zzz", Locale.US),
        DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US),
        DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss Z", Locale.US),
        DateTimeFormatter.ofPattern("EEEE, dd-MMM-yy HH:mm:ss zzz", Locale.US)
    )

    private val asctimeFormatters: List<DateTimeFormatter> = listOf(
        DateTimeFormatter.ofPattern("EEE MMM d HH:mm:ss yyyy", Locale.US),
        DateTimeFormatter.ofPattern("EEE MMM  d HH:mm:ss yyyy", Locale.US)
    )

    fun parseMultistatus(xmlBytes: ByteArray, basePath: String): List<WebDAVResource> {
        if (xmlBytes.isEmpty()) return emptyList()

        val document = try {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isExpandEntityReferences = false
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            }
            factory.newDocumentBuilder().parse(ByteArrayInputStream(xmlBytes))
        } catch (t: Throwable) {
            throw WebDAVError.XmlParseError(t.message ?: "XML 格式错误", t)
        }

        val normalizedBasePath = safePercentDecode(basePath).trim('/')
        val results = mutableListOf<WebDAVResource>()
        val responseElements = mutableListOf<Element>()
        document.documentElement?.let { root ->
            collectElementsByLocalName(root, "response", responseElements)
        }

        for (responseElement in responseElements) {
            parseResponseElement(responseElement, normalizedBasePath)?.let { results.add(it) }
        }
        return results
    }

    private fun collectElementsByLocalName(
        element: Element,
        targetLocalName: String,
        output: MutableList<Element>
    ) {
        if (localNameOf(element) == targetLocalName) {
            output.add(element)
            return
        }
        val children = element.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            collectElementsByLocalName(child, targetLocalName, output)
        }
    }

    private fun parseResponseElement(responseElement: Element, normalizedBasePath: String): WebDAVResource? {
        var href = ""
        var displayName = ""
        var isCollection = false
        var contentLength = 0L
        var lastModifiedStr = ""
        var etag: String? = null

        val children = responseElement.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            when (localNameOf(child)) {
                "href" -> {
                    href = child.textContent.orEmpty().trim()
                }
                "propstat" -> {
                    val statusText = findDirectChildText(child, "status")?.trim().orEmpty()
                    if (statusText.isNotEmpty() && !isSuccessStatusLine(statusText)) {
                        continue
                    }
                    val propElem = findDirectChildElement(child, "prop") ?: continue
                    val propChildren = propElem.childNodes
                    for (j in 0 until propChildren.length) {
                        val propNode = propChildren.item(j) as? Element ?: continue
                        val propName = localNameOf(propNode)
                        val text = propNode.textContent.orEmpty().trim()
                        when (propName) {
                            "displayname" -> if (text.isNotEmpty()) displayName = text
                            "getcontentlength" -> text.toLongOrNull()?.let { contentLength = it }
                            "getlastmodified" -> if (text.isNotEmpty()) lastModifiedStr = text
                            "getetag" -> {
                                val cleaned = text.removePrefix("W/").trim('"').trim()
                                if (cleaned.isNotEmpty()) etag = cleaned
                            }
                            "resourcetype" -> {
                                if (containsDescendantLocalName(propNode, "collection")) {
                                    isCollection = true
                                }
                            }
                        }
                    }
                }
            }
        }

        val rawPath = extractHrefPath(href)
        val decodedPath = safePercentDecode(rawPath)
        val trimmedFull = decodedPath.trim('/')

        val relativePath = if (normalizedBasePath.isNotEmpty()) {
            when {
                trimmedFull == normalizedBasePath -> ""
                trimmedFull.startsWith("$normalizedBasePath/") ->
                    trimmedFull.substring(normalizedBasePath.length + 1)
                else -> trimmedFull
            }
        } else {
            trimmedFull
        }

        val hrefName = relativePath.substringAfterLast('/')
        val resolvedName = hrefName.ifEmpty { displayName }
        val lastModifiedMillis = parseHttpDate(lastModifiedStr)

        return WebDAVResource(
            path = relativePath,
            name = resolvedName,
            isDirectory = isCollection || href.endsWith("/"),
            contentLength = contentLength,
            lastModifiedEpochMillis = lastModifiedMillis,
            etag = etag
        )
    }

    fun parseHttpDate(raw: String): Long? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        runCatching {
            return ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant()
                .toEpochMilli()
        }

        for (formatter in legacyHttpDateFormatters) {
            runCatching {
                return ZonedDateTime.parse(trimmed, formatter).toInstant().toEpochMilli()
            }
        }

        for (formatter in asctimeFormatters) {
            runCatching {
                return LocalDateTime.parse(trimmed, formatter).toInstant(ZoneOffset.UTC).toEpochMilli()
            }
        }

        return Iso8601DateHelper.parseEpochMillis(trimmed)
    }

    private fun extractHrefPath(href: String): String {
        val trimmed = href.trim()
        if (trimmed.isEmpty()) return ""
        val schemeIdx = trimmed.indexOf("://")
        if (schemeIdx > 0) {
            val pathStart = trimmed.indexOf('/', startIndex = schemeIdx + 3)
            return if (pathStart >= 0) trimmed.substring(pathStart) else "/"
        }
        return trimmed
    }

    private fun safePercentDecode(input: String): String {
        if (!input.contains('%')) return input
        return runCatching {
            URLDecoder.decode(input.replace("+", "%2B"), StandardCharsets.UTF_8.name())
        }.getOrDefault(input)
    }

    private fun localNameOf(node: Node): String {
        val local = node.localName
        if (!local.isNullOrEmpty()) return local.lowercase(Locale.ROOT)
        val raw = node.nodeName.orEmpty()
        val colonIdx = raw.lastIndexOf(':')
        return (if (colonIdx >= 0) raw.substring(colonIdx + 1) else raw).lowercase(Locale.ROOT)
    }

    private fun findDirectChildElement(parent: Element, localName: String): Element? {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            if (localNameOf(child) == localName) return child
        }
        return null
    }

    private fun findDirectChildText(parent: Element, localName: String): String? =
        findDirectChildElement(parent, localName)?.textContent

    private fun containsDescendantLocalName(parent: Element, targetLocalName: String): Boolean {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            if (localNameOf(child) == targetLocalName) return true
            if (containsDescendantLocalName(child, targetLocalName)) return true
        }
        return false
    }

    private fun isSuccessStatusLine(statusLine: String): Boolean {
        val parts = statusLine.trim().split(Regex("\\s+"))
        val code = parts.getOrNull(1)?.toIntOrNull() ?: return true
        return code in 200..299
    }
}
