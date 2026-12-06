package com.laplacereader.services.tts

import com.laplacereader.core.model.TTSBackendType
import com.laplacereader.core.model.TTSConfig
import com.laplacereader.core.model.TTSVoiceInfo
import com.laplacereader.core.security.InMemorySecretStore
import com.laplacereader.core.security.SecretStore
import com.laplacereader.services.network.NetworkClientFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.roundToInt

/**
 * 阿里云智能语音交互 (NLS) REST 听书后端。
 *
 * 与 macOS `AliyunTTSBackend.swift` 保持完全一致：
 * - 实现阿里云官方 POP HMAC-SHA1 签名（`nls-meta.cn-shanghai.aliyuncs.com` `CreateToken`）。
 * - 使用 [Mutex] 并发安全缓存访问令牌，在过期前 300 秒自动刷新。
 * - 内置 43 个精选普通话、多情感、方言与外语发音人目录。
 */
class AliyunTTSBackend(
    private val clientFactory: NetworkClientFactory = NetworkClientFactory(),
    private val secretStore: SecretStore = InMemorySecretStore(),
    private val tokenBaseUrlOverride: String? = null
) : OnlineTTSBackend {

    override val engineKind: TTSBackendType = TTSBackendType.ALIYUN

    private val tokenMutex = Mutex()
    private var cachedToken: String? = null
    private var tokenExpireEpochSeconds: Long = 0L
    private var cachedAccessKeyId: String? = null

    override suspend fun synthesize(
        text: String,
        config: TTSConfig,
        rate: Double,
        pitch: Double
    ): ByteArray {
        val appKey = config.appKey.trim()
        val accessKeyId = secretStore.getString(config.effectiveApiKeyRef)?.trim().orEmpty()
        val accessKeySecret = secretStore.getString(config.effectiveSecondarySecretRef)?.trim().orEmpty()

        if (appKey.isEmpty()) {
            throw OnlineTTSError.MissingConfiguration("缺少阿里云智能语音 AppKey。")
        }
        if (accessKeyId.isEmpty()) {
            throw OnlineTTSError.MissingConfiguration("缺少阿里云 AccessKey ID。")
        }
        if (accessKeySecret.isEmpty()) {
            throw OnlineTTSError.MissingConfiguration("缺少阿里云 AccessKey Secret。")
        }

        val token = ensureToken(accessKeyId = accessKeyId, accessKeySecret = accessKeySecret)
        val endpointString = config.endpointURL.trim().ifEmpty { DEFAULT_ENDPOINT }
        val httpUrl = endpointString.toHttpUrlOrNull()
            ?: throw OnlineTTSError.InvalidEndpoint(endpointString)

        val voice = config.voiceId.trim().ifEmpty { DEFAULT_VOICE }
        val payloadJson = buildJsonObject {
            put("appkey", appKey)
            put("token", token)
            put("text", text)
            put("format", "mp3")
            put("sample_rate", 16000)
            put("voice", voice)
            put("speech_rate", toAliyunScale(rate))
            put("pitch_rate", toAliyunScale(pitch))
        }.toString()

        val request = Request.Builder()
            .url(httpUrl)
            .post(payloadJson.toByteArray(StandardCharsets.UTF_8).toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .build()

        val client = clientFactory.makeClient(
            connectTimeoutSeconds = 15L,
            readTimeoutSeconds = 15L,
            writeTimeoutSeconds = 15L
        )
        val response = client.executeBytesCancellable(request)
        val contentType = response.contentType?.lowercase(Locale.ROOT).orEmpty()
        if (response.code == 200 && (contentType.startsWith("audio/") || contentType.contains("mpeg"))) {
            if (response.bodyBytes.isEmpty()) {
                throw OnlineTTSError.EmptyAudioData
            }
            return response.bodyBytes
        }

        val errBody = response.bodyBytes.toString(StandardCharsets.UTF_8)
        throw OnlineTTSError.HttpError(response.code, errBody)
    }

    override suspend fun fetchVoices(config: TTSConfig): List<TTSVoiceInfo> = builtinVoices

    /**
     * 清空已缓存的阿里云访问令牌，下次合成时重新签发。
     */
    suspend fun invalidateTokenCache() {
        tokenMutex.withLock {
            cachedToken = null
            tokenExpireEpochSeconds = 0L
            cachedAccessKeyId = null
        }
    }

    private suspend fun ensureToken(
        accessKeyId: String,
        accessKeySecret: String
    ): String = tokenMutex.withLock {
        val nowSec = System.currentTimeMillis() / 1000L
        val existingToken = cachedToken
        if (existingToken != null &&
            cachedAccessKeyId == accessKeyId &&
            nowSec + TOKEN_REFRESH_BUFFER_SECONDS < tokenExpireEpochSeconds
        ) {
            return@withLock existingToken
        }

        val signedUrl = buildSignedCreateTokenUrl(
            accessKeyId = accessKeyId,
            accessKeySecret = accessKeySecret,
            timestampMillis = System.currentTimeMillis(),
            nonce = UUID.randomUUID().toString(),
            baseUrl = tokenBaseUrlOverride ?: "https://$TOKEN_HOST"
        )
        val httpUrl = signedUrl.toHttpUrlOrNull()
            ?: throw OnlineTTSError.TokenFetchFailed("生成的令牌请求地址无效：$signedUrl")

        val request = Request.Builder()
            .url(httpUrl)
            .get()
            .header("Accept", "application/json")
            .build()

        val client = clientFactory.makeClient(
            connectTimeoutSeconds = 12L,
            readTimeoutSeconds = 12L,
            writeTimeoutSeconds = 12L
        )
        val response = try {
            client.executeBytesCancellable(request)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            throw OnlineTTSError.TokenFetchFailed(t.message ?: "网络请求异常", t)
        }

        val bodyText = response.bodyBytes.toString(StandardCharsets.UTF_8)
        if (response.code != 200) {
            throw OnlineTTSError.TokenFetchFailed("HTTP ${response.code}：$bodyText")
        }

        val root = runCatching { lenientJson.parseToJsonElement(bodyText) }.getOrNull() as? JsonObject
        val tokenObj = root?.get("Token") as? JsonObject
        val tokenId = tokenObj?.get("Id")?.jsonPrimitive?.contentOrNull?.trim()
        if (tokenId.isNullOrEmpty()) {
            throw OnlineTTSError.TokenFetchFailed("无效的令牌响应：$bodyText")
        }

        val expirePrimitive = tokenObj["ExpireTime"]?.jsonPrimitive
        val expireSec = expirePrimitive?.longOrNull
            ?: expirePrimitive?.doubleOrNull?.toLong()
            ?: expirePrimitive?.contentOrNull?.toDoubleOrNull()?.toLong()
            ?: (nowSec + 3600L)

        cachedToken = tokenId
        tokenExpireEpochSeconds = expireSec
        cachedAccessKeyId = accessKeyId
        tokenId
    }

    companion object {
        const val DEFAULT_ENDPOINT = "https://nls-gateway-cn-shanghai.aliyuncs.com/stream/v1/tts"
        const val DEFAULT_VOICE = "xiaoyun"
        private const val TOKEN_HOST = "nls-meta.cn-shanghai.aliyuncs.com"
        private const val TOKEN_REGION_ID = "cn-shanghai"
        private const val TOKEN_REFRESH_BUFFER_SECONDS = 300L

        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
        private val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }
        private val ISO_UTC_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                .withZone(ZoneOffset.UTC)
        private val HEX_CHARS = "0123456789ABCDEF".toCharArray()

        /**
         * 将统一倍速/音调参数（`0.5..2.0`，`1.0` 为中性）线性映射到阿里云 NLS 的 `[-500, 500]` 区间。
         */
        fun toAliyunScale(value: Double): Int {
            val scaled = ((value - 1.0) * 500.0).roundToInt()
            return scaled.coerceIn(-500, 500)
        }

        /**
         * 构造符合阿里云 POP 规范的 `CreateToken` 签名请求 URL（公开为静态方法便于确定性单元测试）。
         */
        fun buildSignedCreateTokenUrl(
            accessKeyId: String,
            accessKeySecret: String,
            timestampMillis: Long = System.currentTimeMillis(),
            nonce: String = UUID.randomUUID().toString(),
            baseUrl: String = "https://$TOKEN_HOST"
        ): String {
            val timestampString = ISO_UTC_FORMATTER.format(Instant.ofEpochMilli(timestampMillis))

            val params = mapOf(
                "AccessKeyId" to accessKeyId,
                "Action" to "CreateToken",
                "Format" to "JSON",
                "RegionId" to TOKEN_REGION_ID,
                "SignatureMethod" to "HMAC-SHA1",
                "SignatureNonce" to nonce,
                "SignatureVersion" to "1.0",
                "Timestamp" to timestampString,
                "Version" to "2019-02-28"
            )

            val canonicalQuery = params.entries
                .sortedBy { it.key }
                .joinToString("&") { (k, v) -> "${popPercentEncode(k)}=${popPercentEncode(v)}" }

            val stringToSign = "GET&${popPercentEncode("/")}&${popPercentEncode(canonicalQuery)}"
            val signature = signHmacSha1(stringToSign = stringToSign, secret = "$accessKeySecret&")
            val normalizedBase = baseUrl.trimEnd('/')
            return "$normalizedBase/?Signature=${popPercentEncode(signature)}&$canonicalQuery"
        }

        /**
         * 阿里云 POP 专用 RFC 3986 百分号编码（仅保留 `A-Za-z0-9-_.~`，空格编码为 `%20`）。
         */
        fun popPercentEncode(value: String): String {
            val bytes = value.toByteArray(StandardCharsets.UTF_8)
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                val c = b.toInt() and 0xFF
                val isUnreserved = (c in 'A'.code..'Z'.code) ||
                    (c in 'a'.code..'z'.code) ||
                    (c in '0'.code..'9'.code) ||
                    c == '-'.code ||
                    c == '_'.code ||
                    c == '.'.code ||
                    c == '~'.code
                if (isUnreserved) {
                    sb.append(c.toChar())
                } else {
                    sb.append('%')
                    sb.append(HEX_CHARS[(c ushr 4) and 0x0F])
                    sb.append(HEX_CHARS[c and 0x0F])
                }
            }
            return sb.toString()
        }

        /**
         * 使用标准 JCA `HmacSHA1` 计算待签名字符串的 Base64 签名值。
         */
        fun signHmacSha1(stringToSign: String, secret: String): String {
            val mac = Mac.getInstance("HmacSHA1")
            val keySpec = SecretKeySpec(secret.toByteArray(StandardCharsets.UTF_8), "HmacSHA1")
            mac.init(keySpec)
            val digest = mac.doFinal(stringToSign.toByteArray(StandardCharsets.UTF_8))
            return Base64.getEncoder().encodeToString(digest)
        }

        /**
         * 阿里云 NLS 精选 43 款发音人目录（普通话/听书主播 27 + 方言 6 + 外语 10）。
         */
        val builtinVoices: List<TTSVoiceInfo> = listOf(
            // 普通话通用与听书主播（27）
            TTSVoiceInfo(id = "xiaoyun", name = "小云（标准女声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "标准"),
            TTSVoiceInfo(id = "xiaogang", name = "小刚（标准男声）", languageCode = "zh-CN", gender = "男声", engine = TTSBackendType.ALIYUN, quality = "标准"),
            TTSVoiceInfo(id = "ruoxi", name = "若兮（温柔女声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "标准"),
            TTSVoiceInfo(id = "siqi", name = "思琪（温柔女声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "标准"),
            TTSVoiceInfo(id = "sijia", name = "思佳（标准女声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "标准"),
            TTSVoiceInfo(id = "sicheng", name = "思诚（标准男声）", languageCode = "zh-CN", gender = "男声", engine = TTSBackendType.ALIYUN, quality = "标准"),
            TTSVoiceInfo(id = "aiqi", name = "艾琪（温柔女声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "神经网络"),
            TTSVoiceInfo(id = "aijia", name = "艾佳（标准女声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "神经网络"),
            TTSVoiceInfo(id = "aicheng", name = "艾诚（标准男声）", languageCode = "zh-CN", gender = "男声", engine = TTSBackendType.ALIYUN, quality = "神经网络"),
            TTSVoiceInfo(id = "aida", name = "艾达（标准男声）", languageCode = "zh-CN", gender = "男声", engine = TTSBackendType.ALIYUN, quality = "神经网络"),
            TTSVoiceInfo(id = "ninger", name = "宁儿（标准女声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "标准"),
            TTSVoiceInfo(id = "ruilin", name = "瑞琳（标准女声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "标准"),
            TTSVoiceInfo(id = "zhiqi", name = "知琪（温柔女声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "精品"),
            TTSVoiceInfo(id = "zhichu", name = "知厨（舌尖男声）", languageCode = "zh-CN", gender = "男声", engine = TTSBackendType.ALIYUN, quality = "精品"),
            TTSVoiceInfo(id = "zhide", name = "知德（新闻男声）", languageCode = "zh-CN", gender = "男声", engine = TTSBackendType.ALIYUN, quality = "精品"),
            TTSVoiceInfo(id = "zhijia", name = "知佳（标准女声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "精品"),
            TTSVoiceInfo(id = "zhiru", name = "知茹（新闻女声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "精品"),
            TTSVoiceInfo(id = "zhiqian", name = "知倩（资讯女声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "精品"),
            TTSVoiceInfo(id = "zhifei", name = "知飞（激昂解说）", languageCode = "zh-CN", gender = "男声", engine = TTSBackendType.ALIYUN, quality = "精品"),
            TTSVoiceInfo(id = "zhilun", name = "知伦（悬疑解说）", languageCode = "zh-CN", gender = "男声", engine = TTSBackendType.ALIYUN, quality = "精品"),
            TTSVoiceInfo(id = "zhimiao_emo", name = "知妙（多情感女声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "多情感"),
            TTSVoiceInfo(id = "zhimi_emo", name = "知米（多情感女声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "多情感"),
            TTSVoiceInfo(id = "zhiyan_emo", name = "知燕（多情感女声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "多情感"),
            TTSVoiceInfo(id = "zhibei_emo", name = "知贝（多情感童声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "多情感"),
            TTSVoiceInfo(id = "zhitian_emo", name = "知甜（多情感女声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "多情感"),
            TTSVoiceInfo(id = "zhifeng_emo", name = "知锋（多情感男声）", languageCode = "zh-CN", gender = "男声", engine = TTSBackendType.ALIYUN, quality = "多情感"),
            TTSVoiceInfo(id = "zhibing_emo", name = "知冰（多情感男声）", languageCode = "zh-CN", gender = "男声", engine = TTSBackendType.ALIYUN, quality = "多情感"),
            // 方言（6）
            TTSVoiceInfo(id = "shanshan", name = "姗姗（粤语女声）", languageCode = "zh-HK", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "神经网络"),
            TTSVoiceInfo(id = "jiajia", name = "佳佳（粤语女声）", languageCode = "zh-HK", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "神经网络"),
            TTSVoiceInfo(id = "taozi", name = "桃子（粤语女声）", languageCode = "zh-HK", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "神经网络"),
            TTSVoiceInfo(id = "qingqing", name = "青青（台湾话女声）", languageCode = "zh-TW", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "神经网络"),
            TTSVoiceInfo(id = "cuijie", name = "翠姐（东北话女声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "神经网络"),
            TTSVoiceInfo(id = "chuangirl", name = "小玥（四川话女声）", languageCode = "zh-CN", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "神经网络"),
            // 外语（10）
            TTSVoiceInfo(id = "luca", name = "Luca（英式英语男声）", languageCode = "en-GB", gender = "男声", engine = TTSBackendType.ALIYUN, quality = "神经网络"),
            TTSVoiceInfo(id = "luna", name = "Luna（英式英语女声）", languageCode = "en-GB", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "神经网络"),
            TTSVoiceInfo(id = "emily", name = "Emily（英式英语女声）", languageCode = "en-GB", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "神经网络"),
            TTSVoiceInfo(id = "eric", name = "Eric（英式英语男声）", languageCode = "en-GB", gender = "男声", engine = TTSBackendType.ALIYUN, quality = "神经网络"),
            TTSVoiceInfo(id = "annie", name = "Annie（美式英语女声）", languageCode = "en-US", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "神经网络"),
            TTSVoiceInfo(id = "andy", name = "Andy（美式英语男声）", languageCode = "en-US", gender = "男声", engine = TTSBackendType.ALIYUN, quality = "神经网络"),
            TTSVoiceInfo(id = "ava", name = "Ava（美式英语女声）", languageCode = "en-US", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "神经网络"),
            TTSVoiceInfo(id = "tomoka", name = "智香（日语女声）", languageCode = "ja-JP", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "神经网络"),
            TTSVoiceInfo(id = "tomoya", name = "智也（日语男声）", languageCode = "ja-JP", gender = "男声", engine = TTSBackendType.ALIYUN, quality = "神经网络"),
            TTSVoiceInfo(id = "kyong", name = "Kyong（韩语女声）", languageCode = "ko-KR", gender = "女声", engine = TTSBackendType.ALIYUN, quality = "神经网络")
        )
    }
}
