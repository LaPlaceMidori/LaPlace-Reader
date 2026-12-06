package com.laplacereader.services

import android.media.AudioManager
import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookMetadata
import com.laplacereader.core.model.TTSBackendType
import com.laplacereader.core.model.TTSConfig
import com.laplacereader.core.model.TTSPlaybackStatus
import com.laplacereader.core.model.TTSVoiceInfo
import com.laplacereader.core.security.InMemorySecretStore
import com.laplacereader.engine.model.BookChapter
import com.laplacereader.engine.model.BookSentence
import com.laplacereader.engine.model.ContentBlock
import com.laplacereader.engine.model.ParsedBook
import com.laplacereader.engine.model.TextRun
import com.laplacereader.services.network.NetworkClientFactory
import com.laplacereader.services.tts.AliyunTTSBackend
import com.laplacereader.services.tts.AzureTTSBackend
import com.laplacereader.services.tts.OnlineTTSBackend
import com.laplacereader.services.tts.OnlineTTSError
import com.laplacereader.services.tts.OnlineTTSPipeline
import com.laplacereader.services.tts.OnlineTTSPrefetchCache
import com.laplacereader.services.tts.OpenAITTSBackend
import com.laplacereader.services.tts.SystemTTSBackend
import com.laplacereader.services.tts.TTSCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.xml.sax.InputSource
import java.io.File
import java.io.StringReader
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import javax.xml.parsers.DocumentBuilderFactory

@OptIn(ExperimentalCoroutinesApi::class)
class TTSServicesTest {

    // MARK: - 1. Azure TTS SSML XML Escaping & Strict XML Parsing

    @Test
    fun testAzureEscapeXmlAndStrictSsmlValidity() {
        val dangerousText =
            "Tom & Jerry 说：\"3 < 5 && 7 > 2\" — isn't it <script>alert('xss')</script>?\u0000\u0007\u000B\u000C"
        val escaped = AzureTTSBackend.escapeXml(dangerousText)

        assertFalse("不得残留原始 <script> 标签", escaped.contains("<script>"))
        assertTrue(escaped.contains("&amp;"))
        assertTrue(escaped.contains("&lt;"))
        assertTrue(escaped.contains("&gt;"))
        assertTrue(escaped.contains("&quot;"))
        assertTrue(escaped.contains("&apos;"))
        assertFalse("应剔除非法 XML 1.0 控制字符 NUL", escaped.contains('\u0000'))
        assertFalse("应剔除非法 XML 1.0 控制字符 BEL", escaped.contains('\u0007'))
        assertFalse("应剔除非法 XML 1.0 控制字符 VT", escaped.contains('\u000B'))
        assertFalse("应剔除非法 XML 1.0 控制字符 FF", escaped.contains('\u000C'))

        val ssml = AzureTTSBackend.buildSsml(
            text = dangerousText,
            voice = "en-US-JennyNeural",
            rate = 1.25,
            pitch = 1.1
        )
        assertTrue(ssml.contains("rate='+25%'"))
        assertTrue(ssml.contains("pitch='+5%'"))
        assertTrue(ssml.contains("xml:lang='en-US'"))
        assertTrue(ssml.contains("name='en-US-JennyNeural'"))

        // 使用标准 JDK DocumentBuilderFactory 进行严格 XML 1.0 合法性校验
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        val document = factory.newDocumentBuilder().parse(InputSource(StringReader(ssml)))
        assertEquals("speak", document.documentElement.nodeName)
        val prosodyNodes = document.getElementsByTagName("prosody")
        assertEquals(1, prosodyNodes.length)
        val parsedText = prosodyNodes.item(0).textContent
        assertTrue(parsedText.contains("Tom & Jerry"))
        assertTrue(parsedText.contains("<script>alert('xss')</script>"))

        // 校验空白 voiceId 回退默认语音与语言推导
        val fallbackSsml = AzureTTSBackend.buildSsml(
            text = "你好，世界。",
            voice = "   ",
            rate = 0.5,
            pitch = 0.8
        )
        assertTrue(fallbackSsml.contains(AzureTTSBackend.DEFAULT_VOICE))
        assertTrue(fallbackSsml.contains("xml:lang='zh-CN'"))
        assertTrue(fallbackSsml.contains("rate='-50%'"))
        assertTrue(fallbackSsml.contains("pitch='-10%'"))
        assertEquals("zh-CN", AzureTTSBackend.inferLocale("zh-CN-XiaoxiaoNeural"))
        assertEquals("en-US", AzureTTSBackend.inferLocale("invalid"))
        assertTrue(AzureTTSBackend.fallbackVoices.isNotEmpty())
    }

    @Test
    fun testAzureSynthesizeHttpHeadersAndErrorHandling() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val expectedMp3 = byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00, 0x01, 0x02)
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "audio/mpeg")
                    .setBody(Buffer().write(expectedMp3))
            )

            val secrets = InMemorySecretStore().apply {
                setString("tts.azure.apiKey", "azure-test-key-123")
            }
            val backend = AzureTTSBackend(
                clientFactory = NetworkClientFactory(),
                secretStore = secrets
            )
            val cfg = TTSConfig(
                engine = TTSBackendType.AZURE,
                voiceId = "zh-CN-XiaoxiaoNeural",
                region = "eastasia",
                endpointURL = server.url("/cognitiveservices/v1").toString(),
                apiKeyRef = "tts.azure.apiKey"
            )

            val bytes = backend.synthesize("测试 & 朗读", cfg, rate = 1.2, pitch = 1.0)
            assertArrayEquals(expectedMp3, bytes)

            val recorded = server.takeRequest()
            assertEquals("POST", recorded.method)
            assertEquals("azure-test-key-123", recorded.getHeader("Ocp-Apim-Subscription-Key"))
            assertEquals(AzureTTSBackend.OUTPUT_FORMAT, recorded.getHeader("X-Microsoft-OutputFormat"))
            assertEquals("LaPlaceReader", recorded.getHeader("User-Agent"))
            val bodyStr = recorded.body.readString(StandardCharsets.UTF_8)
            assertTrue(bodyStr.contains("测试 &amp; 朗读"))

            // 缺少密钥时应抛出 MissingConfiguration
            val missingKeyBackend = AzureTTSBackend(secretStore = InMemorySecretStore())
            try {
                missingKeyBackend.synthesize("测试", cfg, rate = 1.0, pitch = 1.0)
                fail("缺少订阅密钥时应抛出 OnlineTTSError.MissingConfiguration")
            } catch (_: OnlineTTSError.MissingConfiguration) {
                // 符合预期
            }
        } finally {
            server.shutdown()
        }
    }

    // MARK: - 2. OpenAI TTS JSON Payload, Numeric `speed` Clamping & Localhost Keyless

    @Test
    fun testOpenAIBuildRequestBodyJsonSpeedClampingAndFields() {
        val jsonStr = OpenAITTSBackend.buildRequestBodyJson(
            text = "Hello LaPlace",
            voice = "nova",
            model = "gpt-4o-mini-tts",
            rate = 1.5,
            instructions = "温柔平稳的叙事语气"
        )
        val obj = Json.parseToJsonElement(jsonStr).jsonObject

        assertEquals("gpt-4o-mini-tts", obj["model"]?.jsonPrimitive?.content)
        assertEquals("nova", obj["voice"]?.jsonPrimitive?.content)
        assertEquals("Hello LaPlace", obj["input"]?.jsonPrimitive?.content)
        assertEquals("mp3", obj["response_format"]?.jsonPrimitive?.content)
        assertEquals("温柔平稳的叙事语气", obj["instructions"]?.jsonPrimitive?.content)

        val speedPrim = obj["speed"]!!.jsonPrimitive
        assertFalse("speed 必须是 JSON 数值而非字符串", speedPrim.isString)
        assertEquals(1.5, speedPrim.double, 1e-6)

        // 上下界钳制 [0.25, 4.0] 与空白 voice/model 回退默认值
        val fastObj = Json.parseToJsonElement(
            OpenAITTSBackend.buildRequestBodyJson(text = "快", voice = "", model = "", rate = 9.0)
        ).jsonObject
        assertEquals(4.0, fastObj["speed"]!!.jsonPrimitive.double, 1e-6)
        assertEquals(OpenAITTSBackend.DEFAULT_VOICE, fastObj["voice"]!!.jsonPrimitive.content)
        assertEquals(OpenAITTSBackend.DEFAULT_MODEL, fastObj["model"]!!.jsonPrimitive.content)
        assertNull("空白 instructions 不应出现在请求 JSON 中", fastObj["instructions"])

        val slowObj = Json.parseToJsonElement(
            OpenAITTSBackend.buildRequestBodyJson(text = "慢", voice = "alloy", model = "tts-1", rate = 0.05)
        ).jsonObject
        assertEquals(0.25, slowObj["speed"]!!.jsonPrimitive.double, 1e-6)

        assertEquals(11, OpenAITTSBackend.builtinVoices.size)
        assertTrue(OpenAITTSBackend.builtinVoices.all { it.engine == TTSBackendType.OPENAI })
    }

    @Test
    fun testOpenAIKeylessLocalhostAllowedAndRemoteRequiresKey() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val mp3 = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "audio/mpeg")
                    .setBody(Buffer().write(mp3))
            )

            val backend = OpenAITTSBackend(
                clientFactory = NetworkClientFactory(),
                secretStore = InMemorySecretStore()
            )
            // 本地回环地址允许无 API Key
            val localCfg = TTSConfig(
                engine = TTSBackendType.OPENAI,
                voiceId = "alloy",
                model = "gpt-4o-mini-tts",
                endpointURL = server.url("/v1/audio/speech").toString()
            )
            val result = backend.synthesize("本地语音合成", localCfg, rate = 1.25, pitch = 1.0)
            assertArrayEquals(mp3, result)

            val req = server.takeRequest()
            assertNull(req.getHeader("Authorization"))
            val bodyJson = Json.parseToJsonElement(req.body.readString(StandardCharsets.UTF_8)).jsonObject
            assertEquals(1.25, bodyJson["speed"]!!.jsonPrimitive.double, 1e-6)

            // 远端地址缺少 API Key 必须抛出 MissingConfiguration
            val remoteCfg = TTSConfig.defaultConfig(TTSBackendType.OPENAI)
            try {
                backend.synthesize("远端请求", remoteCfg, rate = 1.0, pitch = 1.0)
                fail("远端 OpenAI 接口未配置 API Key 时应抛出 MissingConfiguration")
            } catch (_: OnlineTTSError.MissingConfiguration) {
                // 符合预期
            }
        } finally {
            server.shutdown()
        }
    }

    // MARK: - 3. Aliyun TTS POP HMAC-SHA1 Signing, Scale Mapping & 43 Built-in Voices

    @Test
    fun testAliyunScalePopEncodingHmacSha1AndSignedUrl() {
        // 语速/音调线性映射 [-500, 500]
        assertEquals(0, AliyunTTSBackend.toAliyunScale(1.0))
        assertEquals(500, AliyunTTSBackend.toAliyunScale(2.0))
        assertEquals(-500, AliyunTTSBackend.toAliyunScale(0.0))
        assertEquals(500, AliyunTTSBackend.toAliyunScale(3.5))
        assertEquals(-500, AliyunTTSBackend.toAliyunScale(-1.0))
        assertEquals(250, AliyunTTSBackend.toAliyunScale(1.5))
        assertEquals(-250, AliyunTTSBackend.toAliyunScale(0.5))

        // POP RFC 3986 百分号编码
        assertEquals("abcXYZ019-_.~", AliyunTTSBackend.popPercentEncode("abcXYZ019-_.~"))
        assertEquals("a%20b%2Bc%2Ad%2Fe%3Af", AliyunTTSBackend.popPercentEncode("a b+c*d/e:f"))
        assertEquals("%2F", AliyunTTSBackend.popPercentEncode("/"))

        // 标准 HMAC-SHA1 Base64 测试向量
        assertEquals(
            "3nybhbi3iqa8ino29wqQcBydtNk=",
            AliyunTTSBackend.signHmacSha1("The quick brown fox jumps over the lazy dog", "key")
        )

        // 确定性 POP CreateToken 签名 URL 校验
        val fixedTs = Instant.parse("2025-01-01T00:00:00Z").toEpochMilli()
        val url1 = AliyunTTSBackend.buildSignedCreateTokenUrl(
            accessKeyId = "testid",
            accessKeySecret = "testsecret",
            timestampMillis = fixedTs,
            nonce = "nonce-123"
        )
        val url2 = AliyunTTSBackend.buildSignedCreateTokenUrl(
            accessKeyId = "testid",
            accessKeySecret = "testsecret",
            timestampMillis = fixedTs,
            nonce = "nonce-123"
        )
        assertEquals(url1, url2)
        assertTrue(url1.startsWith("https://nls-meta.cn-shanghai.aliyuncs.com/?Signature=2zqnaX7rDfAWv5jayocAmk8oMhM%3D&"))
        assertTrue(url1.contains("AccessKeyId=testid"))
        assertTrue(url1.contains("Action=CreateToken"))
        assertTrue(url1.contains("Format=JSON"))
        assertTrue(url1.contains("RegionId=cn-shanghai"))
        assertTrue(url1.contains("SignatureMethod=HMAC-SHA1"))
        assertTrue(url1.contains("SignatureNonce=nonce-123"))
        assertTrue(url1.contains("SignatureVersion=1.0"))
        assertTrue(url1.contains("Timestamp=2025-01-01T00%3A00%3A00Z"))
        assertTrue(url1.contains("Version=2019-02-28"))

        // 内置 43 款精选中文/方言/外语发音人目录
        assertEquals(43, AliyunTTSBackend.builtinVoices.size)
        assertTrue(AliyunTTSBackend.builtinVoices.any { it.id == "xiaoyun" })
        assertTrue(AliyunTTSBackend.builtinVoices.any { it.id == "shanshan" && it.languageCode == "zh-HK" })
        assertTrue(AliyunTTSBackend.builtinVoices.all { it.engine == TTSBackendType.ALIYUN })
    }

    @Test
    fun testAliyunTokenCachingAndInvalidation() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val futureExpireSec = (System.currentTimeMillis() / 1000L) + 7200L
            val mp3Bytes = byteArrayOf(0x49, 0x44, 0x33, 0x04)

            // 第 1 次：获取 Token -> 合成音频；第 2 次：命中 Token 缓存直接合成；失效后第 3 次重新获取 Token
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody("""{"Token":{"Id":"tok-1","ExpireTime":$futureExpireSec}}""")
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "audio/mpeg")
                    .setBody(Buffer().write(mp3Bytes))
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "audio/mpeg")
                    .setBody(Buffer().write(mp3Bytes))
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody("""{"Token":{"Id":"tok-2","ExpireTime":$futureExpireSec}}""")
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "audio/mpeg")
                    .setBody(Buffer().write(mp3Bytes))
            )

            val secrets = InMemorySecretStore().apply {
                setString("tts.aliyun.apiKey", "ak-id")
                setString("tts.aliyun.secret", "ak-secret")
            }
            val baseUrl = server.url("").toString().trimEnd('/')
            val backend = AliyunTTSBackend(
                clientFactory = NetworkClientFactory(),
                secretStore = secrets,
                tokenBaseUrlOverride = baseUrl
            )
            val cfg = TTSConfig(
                engine = TTSBackendType.ALIYUN,
                voiceId = "xiaoyun",
                appKey = "my-app-key",
                endpointURL = server.url("/stream/v1/tts").toString(),
                apiKeyRef = "tts.aliyun.apiKey",
                secondarySecretRef = "tts.aliyun.secret"
            )

            assertArrayEquals(mp3Bytes, backend.synthesize("第一句", cfg, 1.0, 1.0))
            assertArrayEquals(mp3Bytes, backend.synthesize("第二句", cfg, 1.2, 1.0))
            assertEquals("第 2 次合成应复用缓存令牌，总共仅发出 3 次请求", 3, server.requestCount)

            backend.invalidateTokenCache()
            assertArrayEquals(mp3Bytes, backend.synthesize("第三句", cfg, 1.0, 1.0))
            assertEquals("失效缓存后应重新签发令牌，总共发出 5 次请求", 5, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    // MARK: - 4. OnlineTTSPrefetchCache Bounded Caching, Generation Invalidation & Retry

    @Test
    fun testPrefetchCacheGenerationInvalidationAndBoundedCapacity() = runTest {
        val callCounter = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()
        var blockOnText: String? = "阻塞句"

        val fakeBackend = object : OnlineTTSBackend {
            override val engineKind: TTSBackendType = TTSBackendType.OPENAI

            override suspend fun synthesize(
                text: String,
                config: TTSConfig,
                rate: Double,
                pitch: Double
            ): ByteArray {
                callCounter.incrementAndGet()
                if (text == blockOnText) {
                    gate.await()
                }
                return "AUDIO:$text".toByteArray(StandardCharsets.UTF_8)
            }

            override suspend fun fetchVoices(config: TTSConfig): List<TTSVoiceInfo> = emptyList()
        }

        val cache = OnlineTTSPrefetchCache(maxBufferedCount = 3)
        val cfg = TTSConfig.defaultConfig(TTSBackendType.OPENAI)
        val sentences = (0 until 10).map { i ->
            BookSentence(
                chapterIndex = 0,
                sentenceIndex = i,
                text = if (i == 1) "阻塞句" else "句子$i",
                characterOffset = i * 5,
                characterLength = 4
            )
        }

        assertEquals(0L, cache.generation)

        // 1. 预取窗口超出上限（0..9）时，最多仅预取 maxBufferedCount（3）条
        cache.prefetch(
            indices = 0..9,
            sentences = sentences,
            backend = fakeBackend,
            config = cfg,
            rate = 1.0,
            pitch = 1.0,
            scope = this
        )
        runCurrent()

        // 句 0 和句 2 已完成，句 1 仍在挂起中；此时触发 invalidateAll()
        assertTrue(cache.isCached(0))
        assertTrue(cache.isCached(2))
        val newGen = cache.invalidateAll()
        assertEquals(1L, newGen)
        assertEquals(1L, cache.currentGeneration())
        assertEquals("invalidateAll 必须清空全部已缓存音频", 0, cache.cachedCount())

        // 释放旧代际 gate，确认旧代际任务被取消/丢弃不会污染新缓存
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(0, cache.cachedCount())

        // 2. 顺序拉取 6 条音频，验证严格有界容量（<= 3）且命中缓存不重复调用后端
        blockOnText = null
        val beforeCalls = callCounter.get()
        for (i in 0 until 6) {
            val data = cache.audioData(i, "句子$i", fakeBackend, cfg, 1.0, 1.0)
            assertEquals("AUDIO:句子$i", data.toString(StandardCharsets.UTF_8))
            assertTrue("缓存容量不得超过 maxBufferedCount=3", cache.cachedCount() <= 3)
        }
        assertEquals(beforeCalls + 6, callCounter.get())

        // 再次读取最新缓存项（5），应直接命中缓存，不增加调用次数
        val cachedHit = cache.audioData(5, "句子5", fakeBackend, cfg, 1.0, 1.0)
        assertEquals("AUDIO:句子5", cachedHit.toString(StandardCharsets.UTF_8))
        assertEquals(beforeCalls + 6, callCounter.get())
    }

    @Test
    fun testPrefetchCacheRetriesUpToTwoTimesOnTransientError() = runTest {
        val attempts = AtomicInteger(0)
        val flakyBackend = object : OnlineTTSBackend {
            override val engineKind: TTSBackendType = TTSBackendType.AZURE

            override suspend fun synthesize(
                text: String,
                config: TTSConfig,
                rate: Double,
                pitch: Double
            ): ByteArray {
                val n = attempts.incrementAndGet()
                if (n <= 2) {
                    throw OnlineTTSError.HttpError(503, "服务暂时繁忙")
                }
                return "RECOVERED".toByteArray(StandardCharsets.UTF_8)
            }

            override suspend fun fetchVoices(config: TTSConfig): List<TTSVoiceInfo> = emptyList()
        }

        val cache = OnlineTTSPrefetchCache(maxBufferedCount = 4)
        val data = cache.audioData(
            index = 0,
            sentenceText = "重试测试句",
            backend = flakyBackend,
            config = TTSConfig.defaultConfig(TTSBackendType.AZURE),
            rate = 1.0,
            pitch = 1.0
        )
        assertEquals(3, attempts.get())
        assertEquals("RECOVERED", data.toString(StandardCharsets.UTF_8))
    }

    // MARK: - 5. TTSCoordinator Queue Navigation, Sleep Timer, Audio Focus & Headless Safety

    @Test
    fun testCoordinatorSentenceQueueNavigationAndSleepTimer() = runTest {
        val book = createSampleMultiChapterBook()
        val coordinator = TTSCoordinator(
            context = null,
            scope = this
        )
        val observedSentences = mutableListOf<BookSentence>()
        coordinator.onActiveSentenceChanged = { observedSentences.add(it) }

        try {
            // 启动朗读
            coordinator.start(book = book, bookId = 42L, chapterIndex = 0, characterOffset = 0)
            advanceUntilIdle()

            assertEquals(TTSPlaybackStatus.PLAYING, coordinator.state.value.status)
            assertEquals(42L, coordinator.state.value.bookId)
            assertEquals("三体测试卷", coordinator.currentBookTitle)
            assertEquals("刘慈欣", coordinator.currentBookAuthor)
            assertEquals("第一章 科学边界", coordinator.currentChapterTitle)
            assertNotNull(coordinator.activeSentence.value)
            assertEquals(0, coordinator.activeSentence.value?.chapterIndex)
            assertEquals(0, coordinator.activeSentence.value?.sentenceIndex)
            assertEquals(coordinator.activeSentence.value?.characterRange, coordinator.activeSentenceRange.value)
            assertTrue(observedSentences.isNotEmpty())

            // 下一句 -> 上一句
            val firstText = coordinator.activeSentence.value!!.text
            coordinator.nextSentence()
            advanceUntilIdle()
            assertEquals(1, coordinator.currentQueueIndex)
            assertEquals(1, coordinator.activeSentence.value?.sentenceIndex)

            coordinator.previousSentence()
            advanceUntilIdle()
            assertEquals(0, coordinator.currentQueueIndex)
            assertEquals(firstText, coordinator.activeSentence.value?.text)

            // 下一章 -> 上一章
            coordinator.nextChapter()
            advanceUntilIdle()
            assertEquals(1, coordinator.activeSentence.value?.chapterIndex)
            assertEquals(0, coordinator.activeSentence.value?.sentenceIndex)
            assertEquals("第二章 农场主假说", coordinator.currentChapterTitle)

            coordinator.previousChapter()
            advanceUntilIdle()
            assertEquals(0, coordinator.activeSentence.value?.chapterIndex)
            assertEquals("第一章 科学边界", coordinator.currentChapterTitle)

            // 暂停与恢复
            coordinator.pause()
            assertEquals(TTSPlaybackStatus.PAUSED, coordinator.state.value.status)
            coordinator.resume()
            assertEquals(TTSPlaybackStatus.PLAYING, coordinator.state.value.status)

            // 定时关闭（Sleep Timer）
            coordinator.setSleepTimer(minutes = 1)
            runCurrent()
            assertNotNull(coordinator.state.value.sleepTimerEndTime)
            advanceTimeBy(60_000L)
            runCurrent()
            assertEquals(TTSPlaybackStatus.STOPPED, coordinator.state.value.status)
            assertNull(coordinator.state.value.sleepTimerEndTime)
            assertNull(coordinator.activeSentence.value)
            assertNull(coordinator.activeSentenceRange.value)

            // 取消定时关闭
            coordinator.start(book = book, bookId = 42L, chapterIndex = 0, characterOffset = 0)
            advanceUntilIdle()
            coordinator.setSleepTimer(minutes = 2)
            runCurrent()
            assertNotNull(coordinator.state.value.sleepTimerEndTime)
            coordinator.cancelSleepTimer()
            assertNull(coordinator.state.value.sleepTimerEndTime)
            advanceTimeBy(120_000L)
            runCurrent()
            assertEquals(TTSPlaybackStatus.PLAYING, coordinator.state.value.status)

            // 显式停止
            coordinator.stop()
            assertEquals(TTSPlaybackStatus.STOPPED, coordinator.state.value.status)
            assertEquals("", coordinator.state.value.currentSentenceText)
            assertNull(coordinator.activeSentence.value)
        } finally {
            coordinator.release()
        }
    }

    @Test
    fun testCoordinatorAudioFocusGuardsAndDucking() = runTest {
        val book = createSampleMultiChapterBook()
        val coordinator = TTSCoordinator(context = null, scope = this)

        try {
            // 1. 在 STOPPED 状态下收到 AUDIOFOCUS_GAIN 绝不能自动起播
            assertEquals(TTSPlaybackStatus.STOPPED, coordinator.state.value.status)
            coordinator.handleAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            assertEquals(TTSPlaybackStatus.STOPPED, coordinator.state.value.status)

            // 2. 朗读中遇到短暂失焦（AUDIOFOCUS_LOSS_TRANSIENT）-> 暂停；重新获焦 -> 恢复
            coordinator.start(book = book, bookId = 1L)
            advanceUntilIdle()
            assertEquals(TTSPlaybackStatus.PLAYING, coordinator.state.value.status)

            coordinator.handleAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            assertEquals(TTSPlaybackStatus.PAUSED, coordinator.state.value.status)

            coordinator.handleAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            assertEquals(TTSPlaybackStatus.PLAYING, coordinator.state.value.status)

            // 3. 闪避降音（AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK）-> 标记闪避；重新获焦 -> 恢复音量
            coordinator.handleAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
            assertTrue(coordinator.isDucked)
            assertEquals(TTSPlaybackStatus.PLAYING, coordinator.state.value.status)

            coordinator.handleAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            assertFalse(coordinator.isDucked)

            // 4. 永久失焦（AUDIOFOCUS_LOSS）-> 暂停；之后获焦不应自动恢复
            coordinator.handleAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
            assertEquals(TTSPlaybackStatus.PAUSED, coordinator.state.value.status)

            coordinator.handleAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            assertEquals(TTSPlaybackStatus.PAUSED, coordinator.state.value.status)
        } finally {
            coordinator.release()
        }
    }

    @Test
    fun testCoordinatorOnlineAutoAdvanceAndSystemBackendHeadlessFallback() = runTest {
        // 验证 SystemTTSBackend 在无 Context 的 JVM 环境中安全降级
        val sysBackend = SystemTTSBackend(context = null)
        assertFalse(sysBackend.ensureInitialized())
        assertFalse(
            sysBackend.speak(
                text = "无头测试",
                config = TTSConfig.defaultConfig(TTSBackendType.SYSTEM),
                rate = 1.0,
                pitch = 1.0,
                volume = 1.0
            )
        )
        val voices = sysBackend.listVoices()
        assertTrue(voices.isNotEmpty())
        assertEquals("zh-CN", voices.first().languageCode)
        val grouped = sysBackend.voicesGroupedByLanguage()
        assertTrue(grouped.isNotEmpty())

        // 验证在线引擎通过自定义播放管线自动跨句、跨章朗读直至完结停止
        val playedPayloads = mutableListOf<String>()
        val fakeOnlineBackend = object : OnlineTTSBackend {
            override val engineKind: TTSBackendType = TTSBackendType.OPENAI
            override suspend fun synthesize(
                text: String,
                config: TTSConfig,
                rate: Double,
                pitch: Double
            ): ByteArray = text.toByteArray(StandardCharsets.UTF_8)

            override suspend fun fetchVoices(config: TTSConfig): List<TTSVoiceInfo> =
                OpenAITTSBackend.builtinVoices
        }
        val pipeline = OnlineTTSPipeline(
            cacheDir = null,
            customPlaybackHandler = { audioData, _ ->
                delay(10L)
                playedPayloads.add(audioData.toString(StandardCharsets.UTF_8))
                true
            }
        )
        val coordinator = TTSCoordinator(
            context = null,
            scope = this,
            onlinePipeline = pipeline,
            openAIBackend = fakeOnlineBackend
        )

        try {
            coordinator.configure(engine = TTSBackendType.OPENAI, rate = 1.25, volume = 0.8)
            assertEquals(TTSBackendType.OPENAI, coordinator.activeEngine.value)
            assertEquals(11, coordinator.availableVoices(TTSBackendType.OPENAI).size)

            val book = createSampleMultiChapterBook()
            coordinator.start(book = book, bookId = 99L)
            advanceUntilIdle()

            assertEquals(book.sentences().size, playedPayloads.size)
            assertEquals(TTSPlaybackStatus.STOPPED, coordinator.state.value.status)

            // 验证语音试听完整执行后恢复 isPreviewing = false
            coordinator.previewVoice(sampleText = "试听测试句", engine = TTSBackendType.OPENAI)
            assertFalse(coordinator.isPreviewing.value)
            assertTrue(playedPayloads.contains("试听测试句"))
        } finally {
            coordinator.release()
        }
    }

    // MARK: - Helpers

    private fun createSampleMultiChapterBook(): ParsedBook {
        val ch1 = BookChapter.create(
            index = 0,
            title = "第一章 科学边界",
            href = "ch1.xhtml",
            blocks = listOf(
                ContentBlock.Paragraph(listOf(TextRun("第一句话开始了。"))),
                ContentBlock.Paragraph(listOf(TextRun("第二句话接着读。"))),
                ContentBlock.Paragraph(listOf(TextRun("第三句话结束本章。")))
            )
        )
        val ch2 = BookChapter.create(
            index = 1,
            title = "第二章 农场主假说",
            href = "ch2.xhtml",
            blocks = listOf(
                ContentBlock.Paragraph(listOf(TextRun("第二章第一句登场。"))),
                ContentBlock.Paragraph(listOf(TextRun("第二章第二句收尾。")))
            )
        )
        return ParsedBook(
            sourceFile = File("sample_santi.epub"),
            metadata = BookMetadata(
                title = "三体测试卷",
                author = "刘慈欣",
                description = "单元测试书籍",
                language = "zh-CN",
                format = BookFormat.EPUB
            ),
            toc = emptyList(),
            chapters = listOf(ch1, ch2)
        )
    }
}
