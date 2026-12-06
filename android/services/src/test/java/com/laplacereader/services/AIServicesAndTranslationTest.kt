package com.laplacereader.services

import androidx.test.core.app.ApplicationProvider
import com.laplacereader.core.config.AISettings
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.database.AIConversationRepository
import com.laplacereader.core.database.BookGroupRepository
import com.laplacereader.core.database.BookNoteRepository
import com.laplacereader.core.database.BookRepository
import com.laplacereader.core.database.BookTagRepository
import com.laplacereader.core.database.LaPlaceDatabaseHelper
import com.laplacereader.core.database.ReadingTimeRepository
import com.laplacereader.core.model.AIAPIKeyEntry
import com.laplacereader.core.model.AIChatConversation
import com.laplacereader.core.model.AIMessageRole
import com.laplacereader.core.model.AIProtocol
import com.laplacereader.core.model.AIProviderConfig
import com.laplacereader.core.model.AIToolCallStatus
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.NoteType
import com.laplacereader.core.model.TranslationLanguage
import com.laplacereader.core.model.TranslationServiceType
import com.laplacereader.core.security.InMemorySecretStore
import com.laplacereader.engine.model.BookChapter
import com.laplacereader.engine.model.ContentBlock
import com.laplacereader.engine.model.TextRun
import com.laplacereader.engine.parser.BookEngineRouter
import com.laplacereader.services.ai.AIAgentEvent
import com.laplacereader.services.ai.AIAgentRunner
import com.laplacereader.services.ai.AIKeyRotationError
import com.laplacereader.services.ai.AIKeyRotator
import com.laplacereader.services.ai.AIModelDiscoveryService
import com.laplacereader.services.ai.AIProtocolClient
import com.laplacereader.services.ai.AIProtocolStreamEvent
import com.laplacereader.services.ai.AIRateLimiter
import com.laplacereader.services.ai.AIWireMessage
import com.laplacereader.services.ai.tools.AIActiveReadingSnapshot
import com.laplacereader.services.ai.tools.AIReadingContextStore
import com.laplacereader.services.ai.tools.AIToolExecutionContext
import com.laplacereader.services.ai.tools.AIToolJson
import com.laplacereader.services.ai.tools.AIToolRegistry
import com.laplacereader.services.ai.tools.ApplyBookTagsEnvelope
import com.laplacereader.services.ai.tools.ApplyBookTagsTool
import com.laplacereader.services.ai.tools.BookshelfOrganizeEnvelope
import com.laplacereader.services.ai.tools.BookshelfOrganizeTool
import com.laplacereader.services.ai.tools.MathEvaluationError
import com.laplacereader.services.ai.tools.MathExpressionEvaluator
import com.laplacereader.services.ai.tools.MindmapOutlineParser
import com.laplacereader.services.ai.tools.MindmapParseError
import com.laplacereader.services.ai.tools.MindmapResult
import com.laplacereader.services.network.BypassLoopbackProxySelector
import com.laplacereader.services.network.NetworkClientFactory
import com.laplacereader.services.network.ProxyTester
import com.laplacereader.services.network.ScopedTlsHelper
import com.laplacereader.services.translation.TranslationBackendConfig
import com.laplacereader.services.translation.TranslationService
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AIServicesAndTranslationTest {

    private lateinit var tempDir: File
    private lateinit var storage: AppStoragePaths
    private lateinit var dbHelper: LaPlaceDatabaseHelper
    private lateinit var secretStore: InMemorySecretStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        tempDir = File(context.cacheDir, "laplace-ai-tests-${UUID.randomUUID()}").apply { mkdirs() }
        storage = AppStoragePaths(baseDirectory = tempDir, cacheDirectory = File(tempDir, "cache")).apply {
            ensureDirectoriesExist()
        }
        dbHelper = LaPlaceDatabaseHelper(context, storage.databaseFile.absolutePath)
        secretStore = InMemorySecretStore()
    }

    @After
    fun tearDown() {
        dbHelper.close()
        tempDir.deleteRecursively()
    }

    // MARK: - 1. MathExpressionEvaluator

    @Test
    fun testMathExpressionEvaluator() {
        val eval = MathExpressionEvaluator()
        assertEquals(40.0, eval.evaluate("(12 + 8) * sqrt(16) / 2"), 1e-9)
        assertEquals(512.0, eval.evaluate("2^3^2"), 1e-9)
        assertEquals(120.0, eval.evaluate("5!"), 1e-9)
        assertEquals(0.25, eval.evaluate("25%"), 1e-9)
        assertEquals(1.0, eval.evaluate("10 % 3"), 1e-9)
        assertEquals(Math.PI * 2.0, eval.evaluate("2π"), 1e-9)
        assertEquals(3.0, eval.evaluate("log(8, 2)"), 1e-9)
        assertEquals(2.0, eval.evaluate("log10(100)"), 1e-9)
        assertEquals(1.0, eval.evaluate("sin(pi / 2)"), 1e-9)
        assertEquals(7.0, eval.evaluate("max(2, 7, 3)"), 1e-9)
        assertEquals(2.0, eval.evaluate("min(2, 7, 3)"), 1e-9)
        assertEquals("42", MathExpressionEvaluator.formatResult(42.0))

        try {
            eval.evaluate("10 / 0")
            fail("Expected DivisionByZero")
        } catch (_: MathEvaluationError.DivisionByZero) {
            // expected
        }
        try {
            eval.evaluate("sqrt(-4)")
            fail("Expected DomainError")
        } catch (_: MathEvaluationError.DomainError) {
            // expected
        }
    }

    // MARK: - 2. MindmapOutlineParser

    @Test
    fun testMindmapOutlineParser() {
        val parser = MindmapOutlineParser()
        val result = parser.parse(
            title = "宇宙探索",
            outline = """
                - 太阳系
                  - 地球
                  - 火星
                - 银河系
                  - 猎户臂
                    - 太阳
            """.trimIndent()
        )
        assertEquals("宇宙探索", result.title)
        assertEquals(2, result.root.children.size)
        assertEquals(6, result.stats.nodeCount)
        assertEquals(3, result.stats.depth)
        assertEquals("太阳", result.root.children[1].children[0].children[0].label)

        try {
            parser.parse("空", "   \n  ")
            fail("Expected EmptyOutline")
        } catch (_: MindmapParseError.EmptyOutline) {
            // expected
        }
    }

    // MARK: - 3. AIKeyRotator & AIRateLimiter

    @Test
    fun testAIKeyRotatorAndRateLimiter() = runBlocking {
        secretStore.setString("ai.key.k1", "sk-live-1")
        secretStore.setString("ai.key.k2", "sk-live-2")
        secretStore.setString("ai.key.k3", "sk-live-3")

        val rotator = AIKeyRotator(secretStore)
        val provider = AIProviderConfig(
            id = "openai-multi",
            title = "OpenAI Multi",
            protocolType = AIProtocol.OPENAI,
            baseURL = "https://api.openai.com/v1",
            model = "gpt-4o-mini",
            keys = listOf(
                AIAPIKeyEntry(id = "k-blank", label = "Blank", key = "   ", enabled = true),
                AIAPIKeyEntry(id = "k-disabled", label = "Disabled", key = "sk-disabled", enabled = false),
                AIAPIKeyEntry(id = "k1", label = "Key 1", keyRef = "ai.key.k1", enabled = true),
                AIAPIKeyEntry(id = "k2", label = "Key 2", keyRef = "ai.key.k2", enabled = true),
                AIAPIKeyEntry(id = "k3", label = "Key 3", keyRef = "ai.key.k3", enabled = true)
            )
        )

        assertEquals(listOf("k1", "k2", "k3"), rotator.activeKeys(provider).map { it.id })

        val now = 1_700_000_000_000L
        val first = rotator.selectKey(provider, nowMillis = now)
        assertEquals("k1", first.id)
        assertEquals("sk-live-1", first.secret)

        // HTTP 429 rotates away from k1 and puts k1 on 60s cooldown
        assertTrue(rotator.recordError(provider, first.id, statusCode = 429, nowMillis = now))
        val second = rotator.selectKey(provider, nowMillis = now + 1_000L)
        assertEquals("k2", second.id)

        // Success advances round-robin to k3
        rotator.recordSuccess(provider, second.id)
        val third = rotator.selectKey(provider, nowMillis = now + 2_000L)
        assertEquals("k3", third.id)

        // Success on k3 skips cooling-down k1 and picks k2
        rotator.recordSuccess(provider, third.id)
        val fourth = rotator.selectKey(provider, nowMillis = now + 3_000L)
        assertEquals("k2", fourth.id)

        // Empty provider throws NoValidKeys
        val emptyProvider = provider.copy(id = "empty", keys = listOf(AIAPIKeyEntry(id = "b", key = "  ")))
        try {
            rotator.selectKey(emptyProvider)
            fail("Expected NoValidKeys")
        } catch (_: AIKeyRotationError.NoValidKeys) {
            // expected
        }

        // AIRateLimiter strict concurrency safety
        val limiter = AIRateLimiter(maxRequestsPerMinute = 5, windowSeconds = 60.0)
        val granted = coroutineScope {
            (1..25).map { async { limiter.tryAcquire(nowMillis = now) } }.awaitAll().count { it }
        }
        assertEquals(5, granted)
        assertEquals(5, limiter.recentRequestCount(nowMillis = now))
        assertTrue(limiter.tryAcquire(nowMillis = now + 61_000L))
    }

    // MARK: - 4. AIModelDiscoveryService URL Normalization & Parsing

    @Test
    fun testAIModelDiscoveryNormalizationAndParsing() {
        assertEquals(
            "https://api.openai.com/v1",
            AIModelDiscoveryService.normalizedBaseUrl("https://api.openai.com/v1/chat/completions")
        )
        assertEquals(
            "https://api.anthropic.com/v1",
            AIModelDiscoveryService.normalizedBaseUrl("https://api.anthropic.com/v1/messages")
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta",
            AIModelDiscoveryService.normalizedBaseUrl(
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse"
            )
        )
        assertEquals(
            "https://api.openai.com/v1/models",
            AIModelDiscoveryService.modelsEndpointUrl("https://api.openai.com", AIProtocol.OPENAI)
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models",
            AIModelDiscoveryService.modelsEndpointUrl("https://generativelanguage.googleapis.com", AIProtocol.GEMINI)
        )
        assertEquals(
            "http://127.0.0.1:11434/api/tags",
            AIModelDiscoveryService.ollamaTagsEndpointUrl("http://127.0.0.1:11434/v1")
        )

        val openAiIds = AIModelDiscoveryService.parseModelIds(
            """{"data":[{"id":"gpt-4o"},{"id":"gpt-4o-mini"}]}""",
            AIProtocol.OPENAI
        )
        assertEquals(listOf("gpt-4o", "gpt-4o-mini"), openAiIds)

        val geminiIds = AIModelDiscoveryService.parseModelIds(
            """{"models":[{"name":"models/gemini-2.5-flash","supportedGenerationMethods":["generateContent"]},{"name":"models/embedding-001","supportedGenerationMethods":["embedContent"]}]}""",
            AIProtocol.GEMINI
        )
        assertEquals(listOf("gemini-2.5-flash"), geminiIds)

        val ollamaIds = AIModelDiscoveryService.parseModelIds(
            """{"models":[{"name":"qwen2.5:7b"},{"name":"deepseek-r1:8b"}]}""",
            AIProtocol.OPENAI
        )
        assertEquals(listOf("deepseek-r1:8b", "qwen2.5:7b"), ollamaIds)
    }

    // MARK: - 5. ALL 15 Native AI Tools Registration, Schemas & End-to-End Execution

    @Test
    fun testAll15NativeAIToolsRegistrationAndExecution() = runBlocking {
        val registry = AIToolRegistry.shared
        assertEquals(15, registry.tools.size)
        assertEquals(AISettings.ALL_TOOL_IDS, registry.allToolIds)

        val catalog = registry.renderToolCatalogDescription(registry.tools)
        for (tool in registry.tools) {
            assertTrue("工具 ${tool.id} 描述不能为空", tool.description.isNotBlank())
            assertTrue(catalog.contains(tool.id))
            val schema = AIToolJson.parseObject(tool.parametersSchemaJson)
            assertEquals("object", schema["type"]?.jsonPrimitive?.contentOrNull)
        }

        val bookRepo = BookRepository(dbHelper)
        val noteRepo = BookNoteRepository(dbHelper)
        val timeRepo = ReadingTimeRepository(dbHelper)
        val groupRepo = BookGroupRepository(dbHelper)
        val tagRepo = BookTagRepository(dbHelper)

        val existingGroup = groupRepo.insert(name = "旧分组", parentId = 0L)
        val sampleTxt = File(storage.filesDirectory, "cosmos.txt")
        val longBody = "Stars and galaxies expand across spacetime. ".repeat(40)
        sampleTxt.writeText("《Cosmos》\n作者：Carl Sagan\n\nChapter 1: Shores\n$longBody\n\nChapter 2: Harmony\nKepler discovered planetary laws.")

        val book1 = bookRepo.insert(
            Book(
                title = "Cosmos",
                author = "Carl Sagan",
                description = "Astronomy classic",
                filePath = "cosmos.txt",
                format = BookFormat.TXT,
                groupId = existingGroup.id
            )
        )
        val book2 = bookRepo.insert(
            Book(
                title = "Kotlin Coroutines",
                author = "JetBrains",
                filePath = "kotlin.epub",
                format = BookFormat.EPUB
            )
        )
        noteRepo.insert(
            BookNote(
                bookId = book1.id,
                content = "We are made of starstuff.",
                location = "0:10",
                chapter = "Chapter 1: Shores",
                type = NoteType.HIGHLIGHT,
                colorHex = "FFD54F",
                readerNote = "经典名言"
            )
        )
        timeRepo.record(bookId = book1.id, seconds = 1200)
        val sciTag = tagRepo.upsertTag(name = "Science", colorRGB = 0x336699)
        tagRepo.addTagToBook(sciTag.id, book1.id)

        val parsedBook = BookEngineRouter.openBook(sampleTxt)
        val contextStore = AIReadingContextStore(
            AIActiveReadingSnapshot(
                book = book1,
                parsedBook = parsedBook,
                currentChapterIndex = 1,
                readingPercentage = 0.45
            )
        )
        val ctx = AIToolExecutionContext(
            dbHelper = dbHelper,
            storage = storage,
            readingContextStore = contextStore
        )

        // 1. calculator
        val calcOut = registry.execute("calculator", """{"expression":"(12 + 8) * sqrt(16) / 2"}""", ctx)
        assertEquals(40.0, AIToolJson.parseObject(calcOut.json)["result"]!!.jsonPrimitive.doubleOrNull!!, 1e-9)

        // 2. current_time
        val timeOut = registry.execute("current_time", """{"includeTimezone":true}""", ctx)
        val timeObj = AIToolJson.parseObject(timeOut.json)
        assertNotNull(timeObj["iso8601"]?.jsonPrimitive?.contentOrNull)
        assertNotNull(timeObj["timezoneIdentifier"]?.jsonPrimitive?.contentOrNull)

        // 3. mindmap_draw
        val mmOut = registry.execute(
            "mindmap_draw",
            """{"title":"Cosmos Map","hierarchicalList":"- Astronomy\n  - Stars\n  - Galaxies\n- History\n  - Kepler"}""",
            ctx
        )
        val mmResult = AIToolJson.json.decodeFromString<MindmapResult>(mmOut.json)
        assertEquals("Cosmos Map", mmResult.title)
        assertEquals(5, mmResult.stats.nodeCount)
        assertEquals(2, mmResult.stats.depth)

        // 4. book_content_search
        val searchOut = registry.execute("book_content_search", """{"bookId":${book1.id},"query":"Kepler","maxResults":10}""", ctx)
        assertEquals(1, AIToolJson.parseObject(searchOut.json)["hitCount"]?.jsonPrimitive?.intOrNull)

        // 5. bookshelf_lookup
        val lookupOut = registry.execute("bookshelf_lookup", """{"query":"Cosmos","includeDeleted":false}""", ctx)
        assertEquals(1, AIToolJson.parseObject(lookupOut.json)["totalMatched"]?.jsonPrimitive?.intOrNull)

        // 6. bookshelf_organize + transactional applyPlan
        val orgOut = registry.execute(
            "bookshelf_organize",
            """
            {
              "groups": [{"name": "天文物理", "createNew": true, "bookIds": [${book1.id}]}],
              "ungroupedBookIds": [${book2.id}],
              "cleanupGroupIds": [${existingGroup.id}],
              "summary": "整理科学书籍"
            }
            """.trimIndent(),
            ctx
        )
        assertTrue(orgOut.requiresConfirmation)
        val orgEnvelope = AIToolJson.json.decodeFromString<BookshelfOrganizeEnvelope>(orgOut.json)
        val orgApply = BookshelfOrganizeTool.applyPlan(orgEnvelope.plan, dbHelper)
        assertEquals(1, orgApply.createdGroupsCount)
        assertEquals(1, orgApply.dissolvedGroupsCount)
        assertNotEquals(existingGroup.id, bookRepo.fetch(book1.id)?.groupId)

        // 7. notes_search
        val notesOut = registry.execute("notes_search", """{"query":"starstuff","bookId":${book1.id},"types":["highlight"]}""", ctx)
        assertEquals(1, AIToolJson.parseObject(notesOut.json)["totalMatched"]?.jsonPrimitive?.intOrNull)

        // 8. reading_history
        val histOut = registry.execute("reading_history", """{"bookId":${book1.id},"limit":30}""", ctx)
        assertEquals(1200, AIToolJson.parseObject(histOut.json)["totalSeconds"]?.jsonPrimitive?.intOrNull)

        // 9. current_reading_metadata
        val metaOut = registry.execute("current_reading_metadata", "{}", ctx)
        assertEquals("Cosmos", AIToolJson.parseObject(metaOut.json)["title"]?.jsonPrimitive?.contentOrNull)

        // 10. current_book_toc
        val tocOut = registry.execute("current_book_toc", "{}", ctx)
        val tocArr = AIToolJson.parseObject(tocOut.json)["toc"] as JsonArray
        assertTrue(tocArr.size >= 2)

        // 11. current_chapter_content
        val chOut = registry.execute("current_chapter_content", """{"maxCharacters":500}""", ctx)
        val chObj = AIToolJson.parseObject(chOut.json)
        assertEquals(true, chObj["truncated"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(500, chObj["content"]?.jsonPrimitive?.contentOrNull?.length)

        // 12. chapter_content_by_href
        val lastHref = parsedBook.chapters.last().href
        val byHrefOut = registry.execute("chapter_content_by_href", """{"href":"$lastHref","maxCharacters":1000}""", ctx)
        assertTrue(AIToolJson.parseObject(byHrefOut.json)["content"]?.jsonPrimitive?.contentOrNull?.contains("Kepler") == true)

        // 13. tags_list
        val tagsOut = registry.execute("tags_list", """{"query":"Sci"}""", ctx)
        assertEquals(1, AIToolJson.parseObject(tagsOut.json)["totalCount"]?.jsonPrimitive?.intOrNull)

        // 14. books_tags_list
        val allTagsOut = registry.execute("books_tags_list", "{}", ctx)
        assertEquals(2, AIToolJson.parseObject(allTagsOut.json)["totalBooks"]?.jsonPrimitive?.intOrNull)

        // 15. apply_book_tags (both hex string "#33AA77" AND numeric integer 0xFF6600) + applyPlan
        val applyTagsOut = registry.execute(
            "apply_book_tags",
            """
            {
              "createTags": [
                {"name": "Astronomy", "rgb": "#33AA77"},
                {"name": "Programming", "rgb": 16737792}
              ],
              "updateTags": [
                {"id": ${sciTag.id}, "name": "Natural Science", "rgb": "0x2288EE"}
              ],
              "books": [
                {"bookId": ${book1.id}, "tags": ["Natural Science", "Astronomy"]},
                {"bookId": ${book2.id}, "tags": ["Programming"]}
              ]
            }
            """.trimIndent(),
            ctx
        )
        assertTrue(applyTagsOut.requiresConfirmation)
        val tagsEnvelope = AIToolJson.json.decodeFromString<ApplyBookTagsEnvelope>(applyTagsOut.json)
        assertTrue(tagsEnvelope.plan.conflicts.isEmpty())
        val tagApply = ApplyBookTagsTool.applyPlan(tagsEnvelope.plan, dbHelper)
        assertEquals(2, tagApply.createdTagsCount)
        assertEquals(2, tagApply.updatedBooksCount)
        val b2Tags = tagRepo.fetchTagsForBook(book2.id)
        assertEquals(listOf("Programming"), b2Tags.map { it.name })
        assertEquals(0xFF6600, b2Tags.first().sanitizedColorRGB)
    }

    // MARK: - 6. AIProtocolClient SSE Streaming (OpenAI + Claude + Gemini) & AIAgentRunner Tool Loop

    @Test
    fun testAIProtocolClientAllThreeProtocolsAndAgentLoop() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/v1").toString()
            val client = AIProtocolClient(
                clientFactory = NetworkClientFactory(),
                rateLimiter = AIRateLimiter(maxRequestsPerMinute = 120),
                keyRotator = AIKeyRotator(secretStore)
            )

            // 6a. OpenAI SSE with reasoning + inline <think> + content
            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody(
                        """
                        data: {"choices":[{"delta":{"reasoning_content":"先思考一下"}}]}
                        data: {"choices":[{"delta":{"content":"<think>内联推理</think>你好世界"}}]}
                        data: {"choices":[{"finish_reason":"stop"}]}
                        data: [DONE]
                        """.trimIndent()
                    )
            )
            val openAiProvider = AIProviderConfig(
                id = "test-openai",
                title = "Mock OpenAI",
                protocolType = AIProtocol.OPENAI,
                baseURL = baseUrl,
                model = "gpt-4o-mini",
                keys = listOf(AIAPIKeyEntry(id = "k1", key = "sk-test"))
            )
            val openAiEvents = client.streamChat(
                provider = openAiProvider,
                messages = listOf(AIWireMessage(role = AIMessageRole.USER, content = "Hi"))
            ).toList()
            val openAiReasoning = openAiEvents.filterIsInstance<AIProtocolStreamEvent.ReasoningDelta>().joinToString("") { it.delta }
            val openAiText = openAiEvents.filterIsInstance<AIProtocolStreamEvent.TextDelta>().joinToString("") { it.delta }
            assertEquals("先思考一下内联推理", openAiReasoning)
            assertEquals("你好世界", openAiText)

            // 6b. Anthropic Claude SSE with thinking_delta + text_delta + tool_use
            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody(
                        """
                        data: {"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}
                        data: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"分析中"}}
                        data: {"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"结果是"}}
                        data: {"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"toolu_1","name":"calculator"}}
                        data: {"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"{\"expression\":\"2+2\"}"}}
                        data: {"type":"message_delta","delta":{"stop_reason":"tool_use"}}
                        """.trimIndent()
                    )
            )
            val claudeProvider = AIProviderConfig(
                id = "test-claude",
                title = "Mock Claude",
                protocolType = AIProtocol.CLAUDE,
                baseURL = baseUrl,
                model = "claude-sonnet-4-20250514",
                keys = listOf(AIAPIKeyEntry(id = "c1", key = "sk-ant-test"))
            )
            val claudeEvents = client.streamChat(
                provider = claudeProvider,
                messages = listOf(AIWireMessage(role = AIMessageRole.USER, content = "2+2"))
            ).toList()
            assertEquals("分析中", claudeEvents.filterIsInstance<AIProtocolStreamEvent.ReasoningDelta>().joinToString("") { it.delta })
            assertEquals("结果是", claudeEvents.filterIsInstance<AIProtocolStreamEvent.TextDelta>().joinToString("") { it.delta })
            val claudeCalls = claudeEvents.filterIsInstance<AIProtocolStreamEvent.ToolCallsReady>().flatMap { it.calls }
            assertEquals(1, claudeCalls.size)
            assertEquals("calculator", claudeCalls.first().name)

            // 6c. Gemini SSE with thought + text + functionCall + thoughtSignature
            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody(
                        """
                        data: {"candidates":[{"content":{"parts":[{"text":"思考过程","thought":true},{"text":"最终答复"},{"functionCall":{"name":"current_time","args":{}},"thoughtSignature":"sig_abc123"}]},"finishReason":"STOP"}]}
                        """.trimIndent()
                    )
            )
            val geminiProvider = AIProviderConfig(
                id = "test-gemini",
                title = "Mock Gemini",
                protocolType = AIProtocol.GEMINI,
                baseURL = server.url("/v1beta").toString(),
                model = "gemini-2.5-flash",
                keys = listOf(AIAPIKeyEntry(id = "g1", key = "AIza-test"))
            )
            val geminiEvents = client.streamChat(
                provider = geminiProvider,
                messages = listOf(AIWireMessage(role = AIMessageRole.USER, content = "几点了"))
            ).toList()
            assertEquals("思考过程", geminiEvents.filterIsInstance<AIProtocolStreamEvent.ReasoningDelta>().joinToString("") { it.delta })
            assertEquals("最终答复", geminiEvents.filterIsInstance<AIProtocolStreamEvent.TextDelta>().joinToString("") { it.delta })
            val geminiCall = geminiEvents.filterIsInstance<AIProtocolStreamEvent.ToolCallsReady>().first().calls.first()
            assertEquals("sig_abc123", client.geminiSignatureCache.signature(geminiCall.id))

            // 6d. AIAgentRunner multi-step tool loop + SQLite persistence
            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody(
                        """
                        data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_calc_1","function":{"name":"calculator","arguments":"{\"expression\":\"6*7\"}"}}]}}]}
                        data: {"choices":[{"finish_reason":"tool_calls"}]}
                        data: [DONE]
                        """.trimIndent()
                    )
            )
            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody(
                        """
                        data: {"choices":[{"delta":{"content":"计算结果是 42。"}}]}
                        data: {"choices":[{"finish_reason":"stop"}]}
                        data: [DONE]
                        """.trimIndent()
                    )
            )

            val runner = AIAgentRunner(client = client, dbHelper = dbHelper, storage = storage)
            val conv = AIChatConversation(title = "新对话")
            val agentEvents = runner.sendMessage(
                userText = "帮我算一下 6*7",
                conversation = conv,
                provider = openAiProvider,
                enabledToolIds = setOf("calculator"),
                persistToDatabase = true
            ).toList()

            val completed = agentEvents.filterIsInstance<AIAgentEvent.Completed>().single().message
            assertTrue(completed.content.contains("42"))
            assertEquals(1, completed.toolCalls.size)
            assertEquals(AIToolCallStatus.SUCCESS, completed.toolCalls.first().status)

            val persisted = AIConversationRepository(dbHelper).fetch(conv.id)
            assertNotNull(persisted)
            assertEquals(2, persisted!!.messages.size)
        } finally {
            server.shutdown()
        }
    }

    // MARK: - 7. TranslationService & Network Helpers

    @Test
    fun testTranslationServiceAndNetworkHelpers() = runBlocking {
        assertEquals("ZH-HANS", TranslationService.deepLLanguageCode(TranslationLanguage.SIMPLIFIED_CHINESE, isTarget = true))
        assertEquals("ZH-HANT", TranslationService.deepLLanguageCode(TranslationLanguage.TRADITIONAL_CHINESE, isTarget = true))
        assertEquals("EN-US", TranslationService.deepLLanguageCode(TranslationLanguage.ENGLISH, isTarget = true))

        val googleReq = TranslationService.buildGoogleTranslateRequest(
            text = "Hello",
            from = TranslationLanguage.ENGLISH,
            to = TranslationLanguage.SIMPLIFIED_CHINESE,
            apiKey = "secret-google-key"
        )
        assertEquals("POST", googleReq.method)
        assertEquals("secret-google-key", googleReq.header("X-Goog-Api-Key"))
        assertFalse(googleReq.url.toString().contains("secret-google-key"))

        // MockWebServer full-chapter bilingual translation + LRU cache test
        val server = MockWebServer()
        server.start()
        try {
            secretStore.setString("translate.deepl.apiKey", "deepl-key")
            server.enqueue(MockResponse().setBody("""{"translations":[{"text":"第一章：启程"}]}"""))
            server.enqueue(MockResponse().setBody("""{"translations":[{"text":"星辰大海在眼前展开。"}]}"""))

            val translationService = TranslationService(
                clientFactory = NetworkClientFactory(),
                secretStore = secretStore
            )
            val cfg = TranslationBackendConfig(
                provider = TranslationServiceType.DEEPL,
                endpointUrl = server.url("/v2/translate").toString()
            )
            val chapter = BookChapter.create(
                index = 0,
                title = "Ch 1",
                href = "ch1.xhtml",
                blocks = listOf(
                    ContentBlock.Heading(1, "Chapter 1: Departure"),
                    ContentBlock.Paragraph(listOf(TextRun("The stars and seas unfold ahead."))),
                    ContentBlock.HorizontalRule
                )
            )

            val snapshots = translationService.translateChapter(
                chapter = chapter,
                from = TranslationLanguage.ENGLISH,
                to = TranslationLanguage.SIMPLIFIED_CHINESE,
                provider = TranslationServiceType.DEEPL,
                backendConfig = cfg,
                batchSize = 1
            ).toList()

            val finalMap = snapshots.last()
            assertEquals("第一章：启程", finalMap[0])
            assertEquals("星辰大海在眼前展开。", finalMap[1])
            assertFalse(finalMap.containsKey(2))

            // Second call should hit LRU cache (0 additional HTTP requests!)
            val cached = translationService.translate(
                text = "Chapter 1: Departure",
                from = TranslationLanguage.ENGLISH,
                to = TranslationLanguage.SIMPLIFIED_CHINESE,
                provider = TranslationServiceType.DEEPL,
                isFullText = true,
                backendConfig = cfg
            )
            assertEquals("第一章：启程", cached)
            assertEquals(2, server.requestCount)
        } finally {
            server.shutdown()
        }

        // Network helpers: scoped host matching, loopback bypass, ProxyTester validation
        assertTrue(ScopedTlsHelper.hostMatchesAllowed("dav.example.com", listOf("*.example.com")))
        assertFalse(ScopedTlsHelper.hostMatchesAllowed("evil.org", listOf("*.example.com")))

        val selector = BypassLoopbackProxySelector(
            Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("10.0.0.2", 7890))
        )
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://127.0.0.1:11434/v1/models")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://localhost:8080/test")))
        assertEquals(Proxy.Type.HTTP, selector.select(URI("https://api.openai.com/v1")).first().type())

        assertEquals(200, ProxyTester.parseHttpStatusCode("HTTP/1.1 200 Connection established"))
        val invalidProxyRes = ProxyTester.testProxy(host = "", port = 7890)
        assertFalse(invalidProxyRes.success)
        assertTrue(invalidProxyRes.message.contains("代理"))
    }
}
