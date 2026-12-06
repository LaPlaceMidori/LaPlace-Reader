package com.laplacereader.services.tts

import com.laplacereader.core.model.TTSBackendType
import com.laplacereader.core.model.TTSConfig
import com.laplacereader.core.model.TTSVoiceInfo
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 在线语音合成 (TTS) 服务异常定义（全简体中文错误提示）。
 */
sealed class OnlineTTSError(
    message: String,
    cause: Throwable? = null
) : Exception(message, cause) {

    class MissingConfiguration(val detail: String) :
        OnlineTTSError("听书 (TTS) 配置不完整：$detail")

    class InvalidEndpoint(val rawEndpoint: String) :
        OnlineTTSError("无效的听书 (TTS) 接口地址：“$rawEndpoint”。")

    class HttpError(val statusCode: Int, val responseMessage: String) :
        OnlineTTSError("在线语音合成失败（HTTP $statusCode）：$responseMessage")

    data object EmptyAudioData :
        OnlineTTSError("在线语音服务返回了空音频数据。")

    class TokenFetchFailed(val detail: String, cause: Throwable? = null) :
        OnlineTTSError("获取语音服务访问令牌失败：$detail", cause)
}

/**
 * 按语言分组的语音信息列表（用于设置页按语种展示音色）。
 */
data class TTSVoiceGroup(
    val languageCode: String,
    val displayName: String,
    val voices: List<TTSVoiceInfo>
)

/**
 * 统一听书 (TTS) 后端接口，涵盖本地系统语音与云端在线语音引擎。
 */
interface TTSBackend {
    val engineKind: TTSBackendType

    suspend fun speak(
        text: String,
        config: TTSConfig,
        rate: Double,
        pitch: Double,
        volume: Double,
        languageHint: String? = null
    ): Boolean

    fun stop()

    suspend fun listVoices(
        config: TTSConfig = TTSConfig.defaultConfig(engineKind)
    ): List<TTSVoiceInfo>
}

/**
 * 云端 MP3 在线语音合成后端接口（微软 Azure、阿里云 NLS、OpenAI TTS 共享）。
 */
interface OnlineTTSBackend : TTSBackend {
    override val engineKind: TTSBackendType

    suspend fun synthesize(
        text: String,
        config: TTSConfig,
        rate: Double,
        pitch: Double
    ): ByteArray

    suspend fun fetchVoices(config: TTSConfig): List<TTSVoiceInfo>

    override suspend fun listVoices(config: TTSConfig): List<TTSVoiceInfo> = fetchVoices(config)

    override suspend fun speak(
        text: String,
        config: TTSConfig,
        rate: Double,
        pitch: Double,
        volume: Double,
        languageHint: String?
    ): Boolean {
        val audio = synthesize(text = text, config = config, rate = rate, pitch = pitch)
        return audio.isNotEmpty()
    }

    override fun stop() = Unit
}

/**
 * 供内部在线 TTS 后端使用的二进制 HTTP 响应载体。
 */
internal class HttpBinaryResponse(
    val code: Int,
    val contentType: String?,
    val bodyBytes: ByteArray
)

/**
 * 可即时取消的 OkHttp 协程扩展：当协程取消时立即中止底层 HTTP 请求并关闭连接，
 * 避免切句或停止朗读时出现长阻塞。
 */
internal suspend fun OkHttpClient.executeBytesCancellable(request: Request): HttpBinaryResponse {
    val call = newCall(request)
    return suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation {
            runCatching { call.cancel() }
        }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) {
                    continuation.resumeWithException(e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use { res ->
                        val bytes = res.body?.bytes() ?: ByteArray(0)
                        val result = HttpBinaryResponse(
                            code = res.code,
                            contentType = res.header("Content-Type"),
                            bodyBytes = bytes
                        )
                        if (continuation.isActive) {
                            continuation.resume(result)
                        }
                    }
                } catch (t: Throwable) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(t)
                    }
                }
            }
        })
    }
}
