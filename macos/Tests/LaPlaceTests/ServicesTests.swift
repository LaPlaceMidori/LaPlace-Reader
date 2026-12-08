import Foundation
import XCTest
@testable import LaPlaceCore
@testable import LaPlaceEngine
@testable import LaPlaceServices

final class ServicesTests: XCTestCase {
    private var tempDir: URL!
    private var storage: AppStoragePaths!
    private var db: DatabaseManager!
    private var keychain: KeychainStore!

    override func setUp() async throws {
        try await super.setUp()
        tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("LaPlaceServicesTests-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        storage = AppStoragePaths(baseDirectory: tempDir)
        try storage.ensureDirectoriesExist()
        db = DatabaseManager(databaseURL: storage.databaseFileURL)
        try await db.initialize()
        keychain = KeychainStore(
            service: "com.laplacereader.services.tests.\(UUID().uuidString)",
            fallbackFileURL: tempDir.appendingPathComponent(".secrets.json"),
            forceFileFallback: true
        )
    }

    override func tearDown() async throws {
        await db.close()
        if let tempDir {
            try? FileManager.default.removeItem(at: tempDir)
        }
        try await super.tearDown()
    }

    // MARK: - 1. AIKeyRotator (Blank Filtering + Round-Robin + 429 Rotation)

    func testAIKeyRotatorSkipsBlanksAndRotatesOn429() async throws {
        let rotator = AIKeyRotator(keychain: keychain)
        let provider = AIProviderConfig(
            id: "openai-multi",
            title: "OpenAI Multi",
            protocolType: .openai,
            baseURL: "https://api.openai.com/v1",
            model: "gpt-4o-mini",
            keys: [
                AIApiKey(id: "k-blank", label: "Blank", key: "   ", enabled: true),
                AIApiKey(id: "k-disabled", label: "Disabled", key: "sk-disabled", enabled: false),
                AIApiKey(id: "k-1", label: "Key 1", key: "sk-live-1", enabled: true),
                AIApiKey(id: "k-empty", label: "Empty", key: "", enabled: true),
                AIApiKey(id: "k-2", label: "Key 2", key: "sk-live-2", enabled: true),
                AIApiKey(id: "k-3", label: "Key 3", key: "sk-live-3", enabled: true)
            ]
        )

        let active = await rotator.activeKeys(for: provider)
        XCTAssertEqual(active.map(\.id), ["k-1", "k-2", "k-3"])

        let now = Date()
        let first = try await rotator.selectKey(for: provider, now: now)
        XCTAssertEqual(first.id, "k-1")

        // Simulate HTTP 429 on k-1 -> should immediately rotate to k-2 and put k-1 on cooldown
        let shouldRetry = await rotator.recordError(for: provider, keyId: first.id, statusCode: 429, now: now)
        XCTAssertTrue(shouldRetry)

        let second = try await rotator.selectKey(for: provider, now: now.addingTimeInterval(1))
        XCTAssertEqual(second.id, "k-2")

        // Success advances round-robin to k-3
        await rotator.recordSuccess(for: provider, keyId: second.id)
        let third = try await rotator.selectKey(for: provider, now: now.addingTimeInterval(2))
        XCTAssertEqual(third.id, "k-3")

        // Success on k-3 skips cooling-down k-1 and picks k-2!
        await rotator.recordSuccess(for: provider, keyId: third.id)
        let fourth = try await rotator.selectKey(for: provider, now: now.addingTimeInterval(3))
        XCTAssertEqual(fourth.id, "k-2", "Cooling-down key k-1 must be skipped while cooldown is active")

        // Provider with only blank/disabled keys throws noValidKeys
        let emptyProvider = AIProviderConfig(
            id: "empty",
            title: "Empty",
            protocolType: .openai,
            baseURL: "https://api.openai.com/v1",
            model: "gpt-4o",
            keys: [AIApiKey(id: "b", key: "   ", enabled: true)]
        )
        do {
            _ = try await rotator.selectKey(for: emptyProvider)
            XCTFail("Expected AIKeyRotationError.noValidKeys")
        } catch is AIKeyRotationError {
            // Expected
        }
    }

    // MARK: - 2. AIRateLimiter Actor Concurrency Safety

    func testAIRateLimiterConcurrencySafety() async throws {
        let limiter = AIRateLimiter(maxRequestsPerMinute: 5, windowSeconds: 60.0)
        let now = Date()

        // Launch 25 concurrent tasks attempting to acquire slots -> strictly at most 5 succeed!
        let grantedCount = await withTaskGroup(of: Bool.self) { group in
            for _ in 0..<25 {
                group.addTask {
                    await limiter.tryAcquire(now: now)
                }
            }
            var granted = 0
            for await ok in group {
                if ok { granted += 1 }
            }
            return granted
        }

        XCTAssertEqual(grantedCount, 5, "Actor rate limiter must strictly enforce RPM under concurrency")
        let recent = await limiter.recentRequestCount(now: now)
        XCTAssertEqual(recent, 5)

        // After sliding window expires, slots become available again
        let afterWindow = await limiter.tryAcquire(now: now.addingTimeInterval(61.0))
        XCTAssertTrue(afterWindow)
    }

    // MARK: - 3. AIModelDiscoveryService URL Normalization

    func testAIModelDiscoveryURLNormalization() throws {
        XCTAssertEqual(
            AIModelDiscoveryService.normalizedBaseURL("https://api.openai.com/v1/chat/completions"),
            "https://api.openai.com/v1"
        )
        XCTAssertEqual(
            AIModelDiscoveryService.normalizedBaseURL("https://api.deepseek.com/v1/chat/completions/"),
            "https://api.deepseek.com/v1"
        )
        XCTAssertEqual(
            AIModelDiscoveryService.normalizedBaseURL("https://api.anthropic.com/v1/messages"),
            "https://api.anthropic.com/v1"
        )
        XCTAssertEqual(
            AIModelDiscoveryService.normalizedBaseURL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse"),
            "https://generativelanguage.googleapis.com/v1beta"
        )

        XCTAssertEqual(
            AIModelDiscoveryService.modelsEndpointURL(baseURL: "https://api.openai.com/v1/chat/completions", protocolType: .openai)?.absoluteString,
            "https://api.openai.com/v1/models"
        )
        XCTAssertEqual(
            AIModelDiscoveryService.modelsEndpointURL(baseURL: "https://api.openai.com", protocolType: .openai)?.absoluteString,
            "https://api.openai.com/v1/models"
        )
        XCTAssertEqual(
            AIModelDiscoveryService.modelsEndpointURL(baseURL: "https://api.anthropic.com/v1/messages", protocolType: .claude)?.absoluteString,
            "https://api.anthropic.com/v1/models"
        )
        XCTAssertEqual(
            AIModelDiscoveryService.modelsEndpointURL(baseURL: "https://generativelanguage.googleapis.com", protocolType: .gemini)?.absoluteString,
            "https://generativelanguage.googleapis.com/v1beta/models"
        )

        // Verify response parsing for OpenAI and Gemini formats
        let openAIResp = Data(#"{"data":[{"id":"gpt-4o"},{"id":"gpt-4o-mini"}]}"#.utf8)
        XCTAssertEqual(try AIModelDiscoveryService.parseModelIDs(from: openAIResp, protocolType: .openai), ["gpt-4o", "gpt-4o-mini"])

        let geminiResp = Data(#"{"models":[{"name":"models/gemini-2.5-flash","supportedGenerationMethods":["generateContent"]},{"name":"models/embedding-001","supportedGenerationMethods":["embedContent"]}]}"#.utf8)
        XCTAssertEqual(try AIModelDiscoveryService.parseModelIDs(from: geminiResp, protocolType: .gemini), ["gemini-2.5-flash"])
    }

    // MARK: - 4. ALL 15 Native AI Tools Schema-to-Input Decoding & Execution

    func testAll15AIToolsSchemaDecodingAndExecution() async throws {
        let registry = AIToolRegistry.shared
        XCTAssertEqual(registry.tools.count, 15, "Registry must expose all 15 native AI tools")

        // Verify every tool has valid JSON schema AND non-empty description in system prompt catalog
        let catalog = registry.renderToolCatalogDescription(for: registry.tools)
        for tool in registry.tools {
            XCTAssertFalse(tool.description.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            XCTAssertTrue(catalog.contains(tool.id))
            let schemaData = try XCTUnwrap(tool.parametersSchemaJSON.data(using: .utf8))
            let schemaObj = try JSONSerialization.jsonObject(with: schemaData) as? [String: Any]
            XCTAssertEqual(schemaObj?["type"] as? String, "object", "Tool \(tool.id) schema root must be object")
        }

        // Seed realistic library data + active parsed book in reading context store
        let bookRepo = BookRepository(db: db)
        let noteRepo = NoteRepository(db: db)
        let timeRepo = ReadingTimeRepository(db: db)
        let groupRepo = GroupRepository(db: db)
        let tagRepo = TagRepository(db: db)

        let existingGroup = try await groupRepo.insert(name: "Old Folder", parentId: 0)

        let sampleTXTURL = storage.filesDirectory.appendingPathComponent("cosmos.txt")
        let longBody = String(repeating: "Stars and galaxies expand across spacetime. ", count: 40)
        try Data("《Cosmos》\n作者：Carl Sagan\n\nChapter 1: Shores\n\(longBody)\n\nChapter 2: Harmony\nKepler discovered planetary laws.".utf8)
            .write(to: sampleTXTURL)

        let book1 = try await bookRepo.insert(Book(
            title: "Cosmos",
            author: "Carl Sagan",
            description: "Astronomy classic",
            filePath: "cosmos.txt",
            format: .txt,
            groupId: existingGroup.id
        ))
        let book2 = try await bookRepo.insert(Book(
            title: "Swift Concurrency",
            author: "Apple Engineers",
            filePath: "swift.epub",
            format: .epub
        ))

        _ = try await noteRepo.insert(BookNote(
            bookId: book1.id,
            content: "We are made of starstuff.",
            location: "0:10",
            chapter: "Chapter 1: Shores",
            type: .highlight,
            colorHex: "FFD54F",
            readerNote: "Iconic quote"
        ))
        try await timeRepo.record(bookId: book1.id, seconds: 1200, date: Date())
        let sciTag = try await tagRepo.upsertTag(name: "Science", colorRGB: 0x336699)
        try await tagRepo.addTag(tagId: sciTag.id, toBookId: book1.id)

        let parsedBook = try await BookEngineRouter.shared.openBook(at: sampleTXTURL)
        let contextStore = AIReadingContextStore(initialSnapshot: AIActiveReadingSnapshot(
            book: book1,
            parsedBook: parsedBook,
            currentChapterIndex: 1,
            readingPercentage: 0.45
        ))
        let ctx = AIToolExecutionContext(database: db, storage: storage, readingContextStore: contextStore)

        // Tool 1: calculator
        let calcOut = try await registry.execute(toolId: "calculator", argumentsJSON: #"{"expression":"(12 + 8) * sqrt(16) / 2"}"#, context: ctx)
        let calcJSON = try parseJSONObject(calcOut.json)
        XCTAssertEqual(calcJSON["result"] as? Double, 40.0)

        // Tool 2: current_time
        let timeOut = try await registry.execute(toolId: "current_time", argumentsJSON: #"{"includeTimezone":true}"#, context: ctx)
        let timeJSON = try parseJSONObject(timeOut.json)
        XCTAssertNotNil(timeJSON["iso8601"] as? String)
        XCTAssertNotNil(timeJSON["timezoneIdentifier"] as? String)

        // Tool 3: mindmap_draw (matches schema key `hierarchicalList`!)
        let mmOut = try await registry.execute(
            toolId: "mindmap_draw",
            argumentsJSON: #"{"title":"Cosmos Map","hierarchicalList":"- Astronomy\n  - Stars\n  - Galaxies\n- History\n  - Kepler"}"#,
            context: ctx
        )
        let mmResult = try JSONDecoder().decode(MindmapResult.self, from: Data(mmOut.json.utf8))
        XCTAssertEqual(mmResult.title, "Cosmos Map")
        XCTAssertEqual(mmResult.root.children.count, 2)
        XCTAssertEqual(mmResult.stats.nodeCount, 5)
        XCTAssertEqual(mmResult.stats.depth, 2)

        // Tool 4: book_content_search (natively searches via LaPlaceEngine!)
        let searchOut = try await registry.execute(
            toolId: "book_content_search",
            argumentsJSON: #"{"bookId":\#(book1.id),"query":"Kepler","maxResults":10}"#,
            context: ctx
        )
        let searchJSON = try parseJSONObject(searchOut.json)
        XCTAssertEqual(searchJSON["hitCount"] as? Int, 1)

        // Tool 5: bookshelf_lookup
        let lookupOut = try await registry.execute(
            toolId: "bookshelf_lookup",
            argumentsJSON: #"{"query":"Cosmos","includeDeleted":false,"limit":20}"#,
            context: ctx
        )
        let lookupJSON = try parseJSONObject(lookupOut.json)
        XCTAssertEqual(lookupJSON["totalMatched"] as? Int, 1)

        // Tool 6: bookshelf_organize (+ transactional applyPlan!)
        let orgOut = try await registry.execute(
            toolId: "bookshelf_organize",
            argumentsJSON: """
            {
              "groups": [{"name": "Physics & Space", "createNew": true, "bookIds": [\(book1.id)]}],
              "ungroupedBookIds": [\(book2.id)],
              "cleanupGroupIds": [\(existingGroup.id)],
              "summary": "Organize science books"
            }
            """,
            context: ctx
        )
        XCTAssertTrue(orgOut.requiresConfirmation)
        let orgEnvelope = try JSONDecoder().decode(BookshelfOrganizeEnvelope.self, from: Data(orgOut.json.utf8))
        XCTAssertEqual(orgEnvelope.plan.groups.count, 1)
        let orgApply = try await BookshelfOrganizeTool.applyPlan(orgEnvelope.plan, database: db)
        XCTAssertEqual(orgApply.createdGroupsCount, 1)
        XCTAssertEqual(orgApply.dissolvedGroupsCount, 1)
        let movedBook1 = try await bookRepo.fetch(id: book1.id)
        XCTAssertNotEqual(movedBook1?.groupId, existingGroup.id)

        // Tool 7: notes_search
        let notesOut = try await registry.execute(
            toolId: "notes_search",
            argumentsJSON: #"{"query":"starstuff","bookId":\#(book1.id),"types":["highlight"]}"#,
            context: ctx
        )
        let notesJSON = try parseJSONObject(notesOut.json)
        XCTAssertEqual(notesJSON["totalMatched"] as? Int, 1)

        // Tool 8: reading_history
        let histOut = try await registry.execute(
            toolId: "reading_history",
            argumentsJSON: #"{"bookId":\#(book1.id),"limit":30}"#,
            context: ctx
        )
        let histJSON = try parseJSONObject(histOut.json)
        XCTAssertEqual(histJSON["totalSeconds"] as? Int, 1200)

        // Tool 9: current_reading_metadata
        let metaOut = try await registry.execute(toolId: "current_reading_metadata", argumentsJSON: "{}", context: ctx)
        let metaJSON = try parseJSONObject(metaOut.json)
        XCTAssertEqual(metaJSON["title"] as? String, "Cosmos")

        // Tool 10: current_book_toc
        let tocOut = try await registry.execute(toolId: "current_book_toc", argumentsJSON: "{}", context: ctx)
        let tocJSON = try parseJSONObject(tocOut.json)
        XCTAssertGreaterThanOrEqual((tocJSON["toc"] as? [[String: Any]])?.count ?? 0, 2)

        // Tool 11: current_chapter_content (verifies truncation cap!)
        let chOut = try await registry.execute(toolId: "current_chapter_content", argumentsJSON: #"{"maxCharacters":500}"#, context: ctx)
        let chJSON = try parseJSONObject(chOut.json)
        XCTAssertEqual(chJSON["truncated"] as? Bool, true)
        XCTAssertEqual((chJSON["content"] as? String)?.count, 500)

        // Tool 12: chapter_content_by_href
        let lastHref = try XCTUnwrap(parsedBook.chapters.last?.href)
        let byHrefOut = try await registry.execute(
            toolId: "chapter_content_by_href",
            argumentsJSON: #"{"href":"\#(lastHref)","maxCharacters":1000}"#,
            context: ctx
        )
        let byHrefJSON = try parseJSONObject(byHrefOut.json)
        XCTAssertTrue((byHrefJSON["content"] as? String)?.contains("Kepler") == true)

        // Tool 13: tags_list
        let tagsOut = try await registry.execute(toolId: "tags_list", argumentsJSON: #"{"query":"Sci"}"#, context: ctx)
        let tagsJSON = try parseJSONObject(tagsOut.json)
        XCTAssertEqual(tagsJSON["totalCount"] as? Int, 1)

        // Tool 14: books_tags_list (omitting bookIds MUST return ALL non-deleted books!)
        let allBookTagsOut = try await registry.execute(toolId: "books_tags_list", argumentsJSON: "{}", context: ctx)
        let allBookTagsJSON = try parseJSONObject(allBookTagsOut.json)
        XCTAssertEqual(allBookTagsJSON["totalBooks"] as? Int, 2, "books_tags_list with omitted bookIds must return ALL non-deleted books")

        // Tool 15: apply_book_tags (tests BOTH hex string rgb "#33AA77" AND numeric integer rgb 0xFF6600!)
        let applyTagsOut = try await registry.execute(
            toolId: "apply_book_tags",
            argumentsJSON: """
            {
              "createTags": [
                {"name": "Astronomy", "rgb": "#33AA77"},
                {"name": "Programming", "rgb": 16737792}
              ],
              "updateTags": [
                {"id": \(sciTag.id), "name": "Natural Science", "rgb": "0x2288EE"}
              ],
              "books": [
                {"bookId": \(book1.id), "tags": ["Natural Science", "Astronomy"]},
                {"bookId": \(book2.id), "tags": ["Programming"]}
              ]
            }
            """,
            context: ctx
        )
        XCTAssertTrue(applyTagsOut.requiresConfirmation)
        let tagsEnvelope = try JSONDecoder().decode(ApplyBookTagsEnvelope.self, from: Data(applyTagsOut.json.utf8))
        XCTAssertTrue(tagsEnvelope.plan.conflicts.isEmpty)
        let tagApplyRes = try await ApplyBookTagsTool.applyPlan(tagsEnvelope.plan, database: db)
        XCTAssertEqual(tagApplyRes.createdTagsCount, 2)
        XCTAssertEqual(tagApplyRes.updatedBooksCount, 2)
        let b2Tags = try await tagRepo.fetchTags(forBookId: book2.id)
        XCTAssertEqual(b2Tags.map(\.name), ["Programming"])
        XCTAssertEqual(b2Tags.first?.colorRGB, 0xFF6600)
    }

    // MARK: - 5. Azure TTS SSML XML Escaping & OpenAI TTS Numeric `speed` Param

    func testAzureSSMLXMLEscapingAndOpenAITTSSpeedParam() {
        let dangerousText = #"Tom & Jerry said: "3 < 5 && 7 > 2" — isn't it <script>bad</script>?"#
        let escaped = AzureTTSBackend.escapeXML(dangerousText)
        XCTAssertFalse(escaped.contains("<script>"))
        XCTAssertTrue(escaped.contains("&amp;"))
        XCTAssertTrue(escaped.contains("&lt;"))
        XCTAssertTrue(escaped.contains("&gt;"))
        XCTAssertTrue(escaped.contains("&quot;"))
        XCTAssertTrue(escaped.contains("&apos;"))

        let ssml = AzureTTSBackend.buildSSML(text: dangerousText, voice: "en-US-JennyNeural", rate: 1.25, pitch: 1.0)
        // Must parse cleanly as strict XML with zero errors!
        let parser = XMLParser(data: Data(ssml.utf8))
        XCTAssertTrue(parser.parse(), "Generated Azure SSML must be valid well-formed XML")
        XCTAssertTrue(ssml.contains("rate='+25%'"))

        // OpenAI TTS must include real numeric `speed` clamped to [0.25, 4.0]
        let body = OpenAITTSBackend.buildRequestBody(
            text: "Hello world",
            voice: "nova",
            model: "gpt-4o-mini-tts",
            rate: 1.5,
            instructions: "Warm tone"
        )
        XCTAssertEqual(body["speed"] as? Double, 1.5)
        XCTAssertEqual(body["voice"] as? String, "nova")
        XCTAssertEqual(body["model"] as? String, "gpt-4o-mini-tts")
        XCTAssertEqual(body["response_format"] as? String, "mp3")

        // Clamping extremes
        let fastBody = OpenAITTSBackend.buildRequestBody(text: "Hi", voice: "", model: "", rate: 9.0)
        XCTAssertEqual(fastBody["speed"] as? Double, 4.0)
        let slowBody = OpenAITTSBackend.buildRequestBody(text: "Hi", voice: "", model: "", rate: 0.05)
        XCTAssertEqual(slowBody["speed"] as? Double, 0.25)
    }

    // MARK: - 6. WebDAV Cross-Origin Redirect Strips `Authorization`

    func testWebDAVRedirectStripsAuthorizationCrossOrigin() {
        var req = URLRequest(url: URL(string: "https://dav.example.com/anx/database.db")!)
        req.httpMethod = "GET"
        req.setValue("Basic dXNlcjpzZWNyZXQ=", forHTTPHeaderField: "Authorization")
        req.setValue("LaPlaceReader/1.0", forHTTPHeaderField: "User-Agent")

        // 1. Same-origin redirect keeps Authorization
        let sameOrigin = WebDAVRedirectPolicy.makeRedirectedRequest(
            originalRequest: req,
            responseStatusCode: 302,
            locationHeader: "https://dav.example.com:443/v2/anx/database.db"
        )
        XCTAssertEqual(sameOrigin?.value(forHTTPHeaderField: "Authorization"), "Basic dXNlcjpzZWNyZXQ=")
        XCTAssertEqual(sameOrigin?.value(forHTTPHeaderField: "User-Agent"), "LaPlaceReader/1.0")

        // 2. Cross-host redirect (e.g. AList -> CDN) MUST strip Authorization!
        let crossHost = WebDAVRedirectPolicy.makeRedirectedRequest(
            originalRequest: req,
            responseStatusCode: 302,
            locationHeader: "https://cdn.other-domain.net/signed/database.db"
        )
        XCTAssertNil(crossHost?.value(forHTTPHeaderField: "Authorization"), "Cross-origin redirect MUST strip Authorization header!")
        XCTAssertEqual(crossHost?.value(forHTTPHeaderField: "User-Agent"), "LaPlaceReader/1.0")

        // 3. Cross-port redirect MUST strip Authorization!
        let crossPort = WebDAVRedirectPolicy.makeRedirectedRequest(
            originalRequest: req,
            responseStatusCode: 307,
            locationHeader: "https://dav.example.com:8443/anx/database.db"
        )
        XCTAssertNil(crossPort?.value(forHTTPHeaderField: "Authorization"))

        // 4. Scheme downgrade (https -> http) MUST strip Authorization!
        let schemeDowngrade = WebDAVRedirectPolicy.makeRedirectedRequest(
            originalRequest: req,
            responseStatusCode: 301,
            locationHeader: "http://dav.example.com/anx/database.db"
        )
        XCTAssertNil(schemeDowngrade?.value(forHTTPHeaderField: "Authorization"))
    }

    // MARK: - 7. SyncCoordinator Aborts File Pruning on DB Download Failure & Empty-Library Guard

    func testSyncCoordinatorAbortsPruningOnDBDownloadFailureAndGuardsEmptyUpload() async throws {
        let config = WebDAVConfig(url: "https://dav.test.local/webdav", username: "u", enabled: true, remoteBasePath: "anx")

        // 7a. Empty-library upload guard blocks uploading when local DB has 0 books
        let emptyMock = MockWebDAVTransport()
        let emptySync = SyncCoordinator(
            database: db,
            storage: storage,
            keychain: keychain,
            transportFactory: { _, _ in emptyMock }
        )
        do {
            _ = try await emptySync.sync(config: config, direction: .upload, trigger: .manual, passwordOverride: "pw")
            XCTFail("Expected emptyLocalLibraryUploadRejected when uploading with 0 local books")
        } catch SyncError.emptyLocalLibraryUploadRejected {
            // Expected!
        }
        let uploadsDuringGuard = await emptyMock.uploadedPaths
        XCTAssertTrue(uploadsDuringGuard.isEmpty, "Empty library upload guard must prevent any remote upload")

        // 7b. Populate a local book + an "orphan" local file AND an "orphan" remote file,
        // then trigger `.download` where remote DB download fails (corrupt / network error).
        // CRITICAL: SyncCoordinator MUST abort immediately and NEVER prune local or remote files!
        let bookRepo = BookRepository(db: db)
        let localBookFile = storage.filesDirectory.appendingPathComponent("keep_me.epub")
        let localOrphanFile = storage.filesDirectory.appendingPathComponent("orphan_local.epub")
        try Data("book data".utf8).write(to: localBookFile)
        try Data("orphan local".utf8).write(to: localOrphanFile)
        _ = try await bookRepo.insert(Book(title: "Keep Me", filePath: "keep_me.epub"))

        let failingMock = MockWebDAVTransport(
            remoteDBExists: true,
            failDownloadDB: true,
            remoteFiles: [
                WebDAVResource(path: "anx/data/file/remote_orphan.epub", name: "remote_orphan.epub", isDirectory: false, contentLength: 100, lastModified: Date(), etag: nil)
            ]
        )
        let failSync = SyncCoordinator(
            database: db,
            storage: storage,
            keychain: keychain,
            transportFactory: { _, _ in failingMock }
        )

        do {
            _ = try await failSync.sync(config: config, direction: .download, trigger: .manual, passwordOverride: "pw", allowPruneOrphans: true)
            XCTFail("Expected SyncError.databaseDownloadFailed")
        } catch SyncError.databaseDownloadFailed {
            // Expected!
        }

        let deletedRemote = await failingMock.deletedPaths
        XCTAssertTrue(deletedRemote.isEmpty, "MUST NOT prune remote files when DB download fails!")
        XCTAssertTrue(FileManager.default.fileExists(atPath: localOrphanFile.path), "MUST NOT prune local files when DB download fails!")
        XCTAssertTrue(FileManager.default.fileExists(atPath: localBookFile.path))

        // 7c. Verify successful upload uses atomic `database.tmp.db` -> `MOVE` to `database.db` (never deletes DB first)
        let uploadMock = MockWebDAVTransport(remoteDBExists: false)
        let okSync = SyncCoordinator(
            database: db,
            storage: storage,
            keychain: keychain,
            transportFactory: { _, _ in uploadMock }
        )
        let outcome = try await okSync.sync(config: config, direction: .upload, trigger: .manual, passwordOverride: "pw", allowPruneOrphans: false)
        XCTAssertEqual(outcome.directionExecuted, .upload)
        let uploaded = await uploadMock.uploadedPaths
        let moved = await uploadMock.movedPairs
        XCTAssertTrue(uploaded.contains("anx/database.tmp.db"))
        XCTAssertTrue(moved.contains { $0.from == "anx/database.tmp.db" && $0.to == "anx/database.db" })
    }

    // MARK: - 8. CSV UTF-8 BOM Encoding, Markdown Merge, Notes JSON Transfer & Translation Helpers

    func testNotesExportCSVUTF8BOMAndTransferAndTranslationHelpers() async throws {
        let bookRepo = BookRepository(db: db)
        let noteRepo = NoteRepository(db: db)
        let svc = NotesExportImportService()

        let book = try await bookRepo.insert(Book(
            title: "三体 — Résumé",
            author: "刘慈欣",
            filePath: "santi.epub",
            fileMd5: "11223344556677889900aabbccddeeff"
        ))
        let n1 = try await noteRepo.insert(BookNote(
            bookId: book.id,
            content: "给岁月以文明，而不是给文明以岁月。",
            location: "ch1:10",
            chapter: "第一章 科学边界",
            type: .highlight,
            colorHex: "FFD54F",
            readerNote: "Quote with, comma and \"quotes\""
        ))
        let n2 = try await noteRepo.insert(BookNote(
            bookId: book.id,
            content: "不要回答！",
            location: "ch1:50",
            chapter: "第一章 科学边界",
            type: .underline,
            colorHex: "64B5F6"
        ))

        // 1. CSV must begin with exact UTF-8 BOM [0xEF, 0xBB, 0xBF] and preserve CJK + RFC4180 escaping
        let csvOut = try svc.exportNotes(book: book, notes: [n1, n2], format: .csv)
        XCTAssertEqual(csvOut.data.prefix(3), Data([0xEF, 0xBB, 0xBF]), "CSV output MUST start with UTF-8 BOM")
        let csvBody = try XCTUnwrap(String(data: csvOut.data.dropFirst(3), encoding: .utf8))
        XCTAssertTrue(csvBody.contains("给岁月以文明"))
        XCTAssertTrue(csvBody.contains("Résumé"))
        XCTAssertTrue(csvBody.contains("\"Quote with, comma and \"\"quotes\"\"\""))

        // 2. Markdown with mergeChapters: true emits chapter heading once for consecutive same-chapter notes
        let mdOut = try svc.exportNotes(book: book, notes: [n1, n2], format: .markdown, mergeChapters: true)
        let headingOccurrences = mdOut.text.components(separatedBy: "## 第一章 科学边界").count - 1
        XCTAssertEqual(headingOccurrences, 1)

        // 3. JSON export + exact MD5 import round-trip
        let jsonOut = try svc.exportNotes(book: book, notes: [n1, n2], format: .json)
        let otherBookSameMd5 = try await bookRepo.insert(Book(
            title: "Renamed Copy",
            author: "Other",
            filePath: "copy.epub",
            fileMd5: "11223344556677889900aabbccddeeff"
        ))
        let summary = try await svc.importNotesJSON(data: jsonOut.data, targetBook: otherBookSameMd5, noteRepository: noteRepo)
        XCTAssertEqual(summary.matchKind, .exactMd5)
        XCTAssertEqual(summary.importedCount, 2)

        // 4. DeepL language codes & Google Translate v2 POST JSON header (never key in URL!)
        XCTAssertEqual(TranslationService.deepLLanguageCode(.simplifiedChinese, isTarget: true), "ZH-HANS")
        XCTAssertEqual(TranslationService.deepLLanguageCode(.traditionalChinese, isTarget: true), "ZH-HANT")
        XCTAssertEqual(TranslationService.deepLLanguageCode(.english, isTarget: true), "EN-US")

        let googleReq = try TranslationService.buildGoogleTranslateRequest(
            text: "Hello",
            from: .english,
            to: .simplifiedChinese,
            apiKey: "secret-google-key",
            endpointURL: "https://translation.googleapis.com/language/translate/v2"
        )
        XCTAssertEqual(googleReq.httpMethod, "POST")
        XCTAssertEqual(googleReq.value(forHTTPHeaderField: "X-Goog-Api-Key"), "secret-google-key")
        XCTAssertFalse(googleReq.url?.absoluteString.contains("secret-google-key") == true, "API key must NEVER appear in URL query string")

        // 5. BookImportService streaming MD5 & filename sanitization
        let sampleFile = tempDir.appendingPathComponent("md5_test.bin")
        try Data("hello laplace".utf8).write(to: sampleFile)
        let md5 = try await BookImportService.computeStreamingMD5(of: sampleFile)
        XCTAssertEqual(md5.count, 32)
        let safeStem = BookImportService.sanitizeFileStem("Book<>:\"/\\|?*#%&@$^+={}[]~;!Name")
        XCTAssertFalse(safeStem.contains("/"))
        XCTAssertFalse(safeStem.contains("?"))
        XCTAssertFalse(safeStem.contains("#"))
    }

    // MARK: - 9. Unified Sync Protocol: 4-Quadrant State Machine, A<->B Multi-Device, Clock Skew, Non-Business Ops & Safe Pruning

    func testSync4QuadrantsMultiDeviceFlowAndClockSkew() async throws {
        let server = StatefulMockWebDAVServer(clockOffsetSeconds: -3600) // Server clock is 1 hour BEHIND clients!
        let config = WebDAVConfig(url: "https://dav.test.local/webdav", username: "alice", enabled: true, remoteBasePath: "anx")

        // Create two independent devices A and B with separate DBs, storage, and external baseline stores
        let dirA = tempDir.appendingPathComponent("deviceA", isDirectory: true)
        let dirB = tempDir.appendingPathComponent("deviceB", isDirectory: true)
        let storageA = AppStoragePaths(baseDirectory: dirA)
        let storageB = AppStoragePaths(baseDirectory: dirB)
        try storageA.ensureDirectoriesExist()
        try storageB.ensureDirectoriesExist()

        let baselineA = InMemorySyncBaselineStore()
        let baselineB = InMemorySyncBaselineStore()
        let dbA = DatabaseManager(databaseURL: storageA.databaseFileURL, baselineStore: baselineA)
        let dbB = DatabaseManager(databaseURL: storageB.databaseFileURL, baselineStore: baselineB)
        try await dbA.initialize()
        try await dbB.initialize()
        defer {
            Task {
                await dbA.close()
                await dbB.close()
            }
        }

        // Opening fresh DB must NOT bump user mutation revision
        XCTAssertEqual(baselineA.currentLocalDataRevision(), 0)
        XCTAssertEqual(baselineB.currentLocalDataRevision(), 0)

        let syncA = SyncCoordinator(database: dbA, storage: storageA, keychain: keychain, baselineStore: baselineA, transportFactory: { _, _ in server })
        let syncB = SyncCoordinator(database: dbB, storage: storageB, keychain: keychain, baselineStore: baselineB, transportFactory: { _, _ in server })

        // Empty cloud + empty local in .both -> remoteDatabaseNotFound with full resolved URL
        do {
            _ = try await syncA.sync(config: config, direction: .both, trigger: .manual, passwordOverride: "pw")
            XCTFail("Expected remoteDatabaseNotFound when both local and cloud are empty")
        } catch SyncError.remoteDatabaseNotFound(let url) {
            XCTAssertEqual(url, "https://dav.test.local/webdav/anx/database.db")
        }

        // Device A adds a book + file + cover -> revision increments
        let bookRepoA = BookRepository(db: dbA)
        let noteRepoA = NoteRepository(db: dbA)
        let bookFileA = storageA.filesDirectory.appendingPathComponent("book_a.epub")
        let coverFileA = storageA.coversDirectory.appendingPathComponent("cover_a.jpg")
        try Data("epub-content-a".utf8).write(to: bookFileA)
        try Data("jpg-cover-a".utf8).write(to: coverFileA)
        let bookA = try await bookRepoA.insert(Book(
            title: "Device A Book",
            author: "Author A",
            filePath: "book_a.epub",
            coverPath: "cover_a.jpg",
            fileMd5: "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        ))
        XCTAssertGreaterThan(baselineA.currentLocalDataRevision(), 0)

        // Device A first sync -> remote 404 -> uploads DB + book + cover
        let outA1 = try await syncA.sync(config: config, direction: .both, trigger: .manual, passwordOverride: "pw")
        XCTAssertEqual(outA1.directionExecuted, .upload)
        XCTAssertEqual(outA1.uploadedFiles, 2) // book + cover
        let aBaselineAfterUpload = baselineA.loadBaseline()
        XCTAssertEqual(aBaselineAfterUpload.lastSyncedServerKey, config.serverKey)
        XCTAssertEqual(aBaselineAfterUpload.lastSyncedLocalRevision, baselineA.currentLocalDataRevision())
        XCTAssertNotNil(aBaselineAfterUpload.lastSyncedRemoteETag)
        XCTAssertNotNil(aBaselineAfterUpload.lastSyncedRemoteModified)

        // Device A immediate re-sync (even with -1h server clock skew!) -> Quadrant 3: skip!
        let outA2 = try await syncA.sync(config: config, direction: .both, trigger: .manual, passwordOverride: "pw")
        XCTAssertNil(outA2.directionExecuted, "Already in sync must skip DB transfer even with -1h clock skew")
        XCTAssertTrue(outA2.skippedDueToFreshness)

        // Zero redundant MKCOLs on second sync because directories already exist!
        let mkcolBefore = await server.mkcolPaths.count
        _ = try await syncA.sync(config: config, direction: .both, trigger: .manual, passwordOverride: "pw")
        let mkcolAfter = await server.mkcolPaths.count
        XCTAssertEqual(mkcolBefore, mkcolAfter, "Sync must not issue MKCOL when remote directories already exist")

        // Device B (empty local library) connects -> Quadrant 1: download!
        // Also place a remote orphan file to prove `.download` NEVER prunes remote files!
        await server.seedRemoteFile(path: "anx/data/file/untouched_remote.epub", data: Data("keep".utf8))
        let outB1 = try await syncB.sync(config: config, direction: .both, trigger: .manual, passwordOverride: "pw", allowPruneOrphans: true)
        XCTAssertEqual(outB1.directionExecuted, .download)
        XCTAssertEqual(outB1.prunedRemoteFiles, 0, "Download must NEVER prune remote files!")
        let remoteStillThere = await server.hasFile(path: "anx/data/file/untouched_remote.epub")
        XCTAssertTrue(remoteStillThere, "Remote orphan must remain untouched during .download")

        let bookRepoB = BookRepository(db: dbB)
        let booksOnB = try await bookRepoB.fetchAll()
        XCTAssertEqual(booksOnB.count, 1)
        XCTAssertEqual(booksOnB[0].title, "Device A Book")
        XCTAssertTrue(FileManager.default.fileExists(atPath: storageB.coversDirectory.appendingPathComponent("cover_a.jpg").path))

        // Device B immediately re-syncs (even though local DB file mtime is NOW > server -1h!) -> MUST skip (NO ping-pong re-upload!)
        let outB2 = try await syncB.sync(config: config, direction: .both, trigger: .manual, passwordOverride: "pw")
        XCTAssertNil(outB2.directionExecuted, "Device B immediate re-sync after download must skip (zero ping-pong)")
        XCTAssertTrue(outB2.skippedDueToFreshness)

        // Now switch server clock to +1h AHEAD of clients and have Device A add a note & upload (Quadrant 5)
        await server.setClockOffsetSeconds(3600)
        _ = try await noteRepoA.insert(BookNote(
            bookId: bookA.id,
            content: "Highlight from Device A",
            location: "ch1:5",
            chapter: "Chapter 1"
        ))
        let outA3 = try await syncA.sync(config: config, direction: .both, trigger: .manual, passwordOverride: "pw", allowPruneOrphans: true)
        XCTAssertEqual(outA3.directionExecuted, .upload)
        // Authoritative upload MAY prune remote orphan
        XCTAssertEqual(outA3.prunedRemoteFiles, 1)

        // Device B pulls Device A's update cleanly (Quadrant 4: !localChanged && remoteChanged -> download)
        let outB3 = try await syncB.sync(config: config, direction: .both, trigger: .manual, passwordOverride: "pw")
        XCTAssertEqual(outB3.directionExecuted, .download)
        let notesOnB = try await NoteRepository(db: dbB).fetchAll()
        XCTAssertEqual(notesOnB.count, 1)
        XCTAssertEqual(notesOnB[0].content, "Highlight from Device A")

        // Device B makes a local edit -> uploads cleanly (Quadrant 5: localChanged && !remoteChanged -> upload)
        try await bookRepoB.updateReadingProgress(bookId: booksOnB[0].id, position: "ch3:99", percentage: 0.72)
        let outB4 = try await syncB.sync(config: config, direction: .both, trigger: .manual, passwordOverride: "pw")
        XCTAssertEqual(outB4.directionExecuted, .upload)

        // Device A pulls Device B's reading progress!
        let outA4 = try await syncA.sync(config: config, direction: .both, trigger: .manual, passwordOverride: "pw")
        XCTAssertEqual(outA4.directionExecuted, .download)
        let updatedBookA = try await bookRepoA.fetch(id: bookA.id)
        XCTAssertEqual(updatedBookA?.lastReadPosition, "ch3:99")
        XCTAssertEqual(updatedBookA?.readingPercentage ?? 0, 0.72, accuracy: 0.001)

        // Both sides edit concurrently -> Quadrant 6: conflictRequiresDecision!
        try await bookRepoA.updateReadingProgress(bookId: bookA.id, position: "ch4:10", percentage: 0.80)
        _ = try await syncA.sync(config: config, direction: .both, trigger: .manual, passwordOverride: "pw")
        _ = try await NoteRepository(db: dbB).insert(BookNote(
            bookId: booksOnB[0].id,
            content: "Offline note on B",
            location: "ch2:20",
            chapter: "Chapter 2"
        ))
        do {
            _ = try await syncB.sync(config: config, direction: .both, trigger: .manual, passwordOverride: "pw")
            XCTFail("Expected conflictRequiresDecision when both local and remote changed")
        } catch SyncError.conflictRequiresDecision {
            let snap = await syncB.currentState()
            XCTAssertEqual(snap.phase, .conflict)
        }

        // Resolving conflict with .cancel MUST clear .conflict phase back to .idle
        let cancelOut = try await syncB.resolveConflict(choice: .cancel, config: config, passwordOverride: "pw")
        XCTAssertNil(cancelOut.directionExecuted)
        let stateAfterCancel = await syncB.currentState()
        XCTAssertEqual(stateAfterCancel.phase, .idle)
        XCTAssertNil(stateAfterCancel.errorMessage)
    }

    func testFirstBindConflictServerKeyInvalidationAndTransactionalMergeBoth() async throws {
        let server = StatefulMockWebDAVServer()
        let config = WebDAVConfig(url: "https://dav.test.local/webdav", username: "bob", enabled: true, remoteBasePath: "anx")

        let dirA = tempDir.appendingPathComponent("mergeA", isDirectory: true)
        let dirB = tempDir.appendingPathComponent("mergeB", isDirectory: true)
        let storageA = AppStoragePaths(baseDirectory: dirA)
        let storageB = AppStoragePaths(baseDirectory: dirB)
        try storageA.ensureDirectoriesExist()
        try storageB.ensureDirectoriesExist()

        let baselineA = InMemorySyncBaselineStore()
        let baselineB = InMemorySyncBaselineStore()
        let dbA = DatabaseManager(databaseURL: storageA.databaseFileURL, baselineStore: baselineA)
        let dbB = DatabaseManager(databaseURL: storageB.databaseFileURL, baselineStore: baselineB)
        try await dbA.initialize()
        try await dbB.initialize()
        defer {
            Task {
                await dbA.close()
                await dbB.close()
            }
        }

        let tOld = Date(timeIntervalSince1970: 1_700_000_000)
        let tNew = Date(timeIntervalSince1970: 1_700_100_000)

        // Seed Device A (will become cloud DB)
        let gParentA = try await GroupRepository(db: dbA).insert(name: "Fiction", parentId: 0)
        let gChildA = try await GroupRepository(db: dbA).insert(name: "Sci-Fi", parentId: gParentA.id)
        try Data("shared-epub".utf8).write(to: storageA.filesDirectory.appendingPathComponent("shared.epub"))
        try Data("remote-only".utf8).write(to: storageA.filesDirectory.appendingPathComponent("remote_only.epub"))

        let sharedOnA = try await BookRepository(db: dbA).insert(Book(
            title: "Shared Book (Cloud Newer Title)",
            author: "Shared Author",
            description: "Cloud description",
            filePath: "shared.epub",
            lastReadPosition: "ch5:10",
            readingPercentage: 0.85,
            rating: 4.5,
            groupId: gChildA.id,
            fileMd5: "11112222333344445555666677778888",
            createTime: tOld,
            updateTime: tNew,
            lastReadTime: tNew
        ))
        let remoteOnlyBook = try await BookRepository(db: dbA).insert(Book(
            title: "Cloud Only Book",
            author: "Cloud Author",
            filePath: "remote_only.epub",
            groupId: gChildA.id,
            fileMd5: "99998888777766665555444433332222"
        ))
        _ = try await NoteRepository(db: dbA).insert(BookNote(
            bookId: sharedOnA.id,
            content: "Cloud newer highlight",
            location: "ch1:10",
            chapter: "Ch 1",
            type: .highlight,
            createTime: tOld,
            updateTime: tNew
        ))
        _ = try await NoteRepository(db: dbA).insert(BookNote(
            bookId: remoteOnlyBook.id,
            content: "Remote book note",
            location: "ch1:1",
            chapter: "Ch 1"
        ))
        try await ReadingTimeRepository(db: dbA).record(bookId: sharedOnA.id, seconds: 900, date: tNew)
        let cloudTag = try await TagRepository(db: dbA).upsertTag(name: "CloudTag", colorRGB: 0x123456)
        try await TagRepository(db: dbA).addTag(tagId: cloudTag.id, toBookId: sharedOnA.id)
        _ = try await ThemeRepository(db: dbA).insert(ReadTheme(
            name: "云端护眼主题",
            backgroundColorHex: "EAE7DC",
            textColorHex: "2B2B2B",
            accentColorHex: "007AFF",
            isDark: false
        ))
        try await AIConversationRepository(db: dbA).saveConversation(AIConversation(
            id: "conv-cloud-1",
            title: "Cloud AI Chat",
            bookId: sharedOnA.id,
            providerId: "openai",
            model: "gpt-4o",
            createTime: tOld,
            updateTime: tNew,
            messages: [
                AIMessage(id: "msg-c1", conversationId: "conv-cloud-1", role: .user, content: "Explain chapter 5", timestamp: tOld),
                AIMessage(id: "msg-c2", conversationId: "conv-cloud-1", role: .assistant, content: "Here is a summary.", timestamp: tNew)
            ]
        ))

        let syncA = SyncCoordinator(database: dbA, storage: storageA, keychain: keychain, baselineStore: baselineA, transportFactory: { _, _ in server })
        _ = try await syncA.sync(config: config, direction: .both, trigger: .manual, passwordOverride: "pw")

        // Seed Device B (independent existing library, NO baseline yet!)
        try Data("shared-epub".utf8).write(to: storageB.filesDirectory.appendingPathComponent("shared.epub"))
        try Data("local-only".utf8).write(to: storageB.filesDirectory.appendingPathComponent("local_only.epub"))
        let sharedOnB = try await BookRepository(db: dbB).insert(Book(
            title: "Shared Book (Local Older Title)",
            author: "Shared Author",
            filePath: "shared.epub",
            lastReadPosition: "ch1:5",
            readingPercentage: 0.20,
            fileMd5: "11112222333344445555666677778888",
            createTime: tOld,
            updateTime: tOld,
            lastReadTime: tOld
        ))
        // Force older update_time explicitly on local shared book (since BookRepository.insert stamps updateTime = Date())
        try await dbB.execute(
            "UPDATE tb_books SET update_time = ?, last_read_time = ? WHERE id = ?;",
            arguments: [.from(tOld), .from(tOld), .integer(sharedOnB.id)]
        )
        _ = try await BookRepository(db: dbB).insert(Book(
            title: "Local Only Book",
            author: "Local Author",
            filePath: "local_only.epub",
            fileMd5: "abcdefabcdefabcdefabcdefabcdefab"
        ))
        _ = try await NoteRepository(db: dbB).insert(BookNote(
            bookId: sharedOnB.id,
            content: "Local stale highlight",
            location: "ch1:10",
            chapter: "Ch 1",
            type: .highlight,
            createTime: tOld,
            updateTime: tOld
        ))
        _ = try await NoteRepository(db: dbB).insert(BookNote(
            bookId: sharedOnB.id,
            content: "Local unique highlight",
            location: "ch2:30",
            chapter: "Ch 2",
            type: .highlight,
            createTime: tOld,
            updateTime: tNew
        ))
        try await ReadingTimeRepository(db: dbB).record(bookId: sharedOnB.id, seconds: 400, date: tNew)
        let localTag = try await TagRepository(db: dbB).upsertTag(name: "LocalTag", colorRGB: 0x654321)
        try await TagRepository(db: dbB).addTag(tagId: localTag.id, toBookId: sharedOnB.id)
        try await AIConversationRepository(db: dbB).saveConversation(AIConversation(
            id: "conv-local-1",
            title: "Local AI Chat",
            bookId: sharedOnB.id,
            providerId: "claude",
            model: "claude-sonnet",
            createTime: tOld,
            updateTime: tNew,
            messages: [
                AIMessage(id: "msg-l1", conversationId: "conv-local-1", role: .user, content: "Local question", timestamp: tNew)
            ]
        ))

        let syncB = SyncCoordinator(database: dbB, storage: storageB, keychain: keychain, baselineStore: baselineB, transportFactory: { _, _ in server })

        // First bind with both sides non-empty -> MUST throw conflictRequiresDecision (never blind overwrite!)
        do {
            _ = try await syncB.sync(config: config, direction: .both, trigger: .manual, passwordOverride: "pw")
            XCTFail("First bind with non-empty local and non-empty cloud MUST require conflict decision")
        } catch SyncError.conflictRequiresDecision {
            // Expected!
        }

        // Resolve via MERGE_BOTH!
        let mergeOutcome = try await syncB.resolveConflict(choice: .mergeBoth, config: config, passwordOverride: "pw")
        XCTAssertEqual(mergeOutcome.directionExecuted, .both)
        XCTAssertTrue(mergeOutcome.mergedFromRemote)

        // Verify ALL merged entities on Device B
        let mergedBooks = try await BookRepository(db: dbB).fetchAll()
        XCTAssertEqual(mergedBooks.count, 3, "MERGE_BOTH must keep local-only, cloud-only, and deduplicated shared book")
        let mergedShared = try XCTUnwrap(mergedBooks.first { $0.fileMd5 == "11112222333344445555666677778888" })
        XCTAssertEqual(mergedShared.lastReadPosition, "ch5:10", "Newer cloud progress must win")
        XCTAssertEqual(mergedShared.readingPercentage, 0.85, accuracy: 0.001)

        // Nested groups remapped
        let mergedGroups = try await GroupRepository(db: dbB).fetchAll()
        let parentGrp = try XCTUnwrap(mergedGroups.first { $0.name == "Fiction" })
        let childGrp = try XCTUnwrap(mergedGroups.first { $0.name == "Sci-Fi" })
        XCTAssertEqual(childGrp.parentId, parentGrp.id)

        // Notes: newer cloud highlight won on same location, local unique highlight preserved!
        let sharedNotes = try await NoteRepository(db: dbB).fetchNotes(bookId: mergedShared.id)
        XCTAssertEqual(sharedNotes.count, 2)
        XCTAssertEqual(sharedNotes.first(where: { $0.location == "ch1:10" })?.content, "Cloud newer highlight")
        XCTAssertEqual(sharedNotes.first(where: { $0.location == "ch2:30" })?.content, "Local unique highlight")

        // Reading time: max(400, 900) == 900 (idempotent, not 1300!)
        let mergedSeconds = try await ReadingTimeRepository(db: dbB).totalSeconds(bookId: mergedShared.id)
        XCTAssertEqual(mergedSeconds, 900)

        // Tags union on shared book
        let sharedTags = try await TagRepository(db: dbB).fetchTags(forBookId: mergedShared.id)
        XCTAssertEqual(Set(sharedTags.map(\.name)), ["CloudTag", "LocalTag"])

        // Custom themes union
        let mergedThemes = try await ThemeRepository(db: dbB).fetchAll()
        XCTAssertTrue(mergedThemes.contains { $0.name == "云端护眼主题" })

        // AI conversations & messages union
        let mergedConvs = try await AIConversationRepository(db: dbB).fetchAll()
        XCTAssertEqual(Set(mergedConvs.map(\.id)), ["conv-cloud-1", "conv-local-1"])
        let cloudConvOnB = try XCTUnwrap(mergedConvs.first { $0.id == "conv-cloud-1" })
        XCTAssertEqual(cloudConvOnB.bookId, mergedShared.id)
        XCTAssertEqual(cloudConvOnB.messages.count, 2)

        // Immediate re-sync on Device B after MERGE_BOTH must skip cleanly!
        let afterMergeOut = try await syncB.sync(config: config, direction: .both, trigger: .manual, passwordOverride: "pw")
        XCTAssertNil(afterMergeOut.directionExecuted)
        XCTAssertTrue(afterMergeOut.skippedDueToFreshness)

        // Switching server key (e.g. different remoteBasePath) invalidates baseline -> triggers first-bind conflict!
        var otherConfig = config
        otherConfig.remoteBasePath = "other_folder"
        // Seed a DB at other_folder/database.db
        if let existingDBBytes = await server.fileData(path: "anx/database.db") {
            await server.seedRemoteFile(path: "other_folder/database.db", data: existingDBBytes)
        }
        do {
            _ = try await syncB.sync(config: otherConfig, direction: .both, trigger: .manual, passwordOverride: "pw")
            XCTFail("Changing serverKey must invalidate stale baseline and require conflict decision")
        } catch SyncError.conflictRequiresDecision {
            // Expected!
        }
    }

    func testNonBusinessDBOperationsDoNotDirtyRevisionAndSyncPreferencesPersistence() async throws {
        let suiteName = "com.laplacereader.sync.baseline.test.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let prefs = SyncPreferences(defaults: defaults)
        let testDBURL = tempDir.appendingPathComponent("non_business_test.db")
        let testDB = DatabaseManager(databaseURL: testDBURL, baselineStore: prefs)
        try await testDB.initialize()

        // 1. Fresh DB init / seed data must NOT increment localDataRevision
        XCTAssertEqual(prefs.currentLocalDataRevision(), 0)

        // 2. Real business write increments revision to 1
        let bookRepo = BookRepository(db: testDB)
        _ = try await bookRepo.insert(Book(title: "Real Book", filePath: "real.epub"))
        XCTAssertEqual(prefs.currentLocalDataRevision(), 1)

        // 3. Prepare snapshot, close, re-open (runs initialize + ensureSeedData), checkpointWAL, atomicReplaceDatabase -> ZERO revision bumps!
        let snapshotURL = tempDir.appendingPathComponent("clean_snapshot.db")
        try await testDB.prepareConsistentSnapshot(to: snapshotURL)
        try await testDB.checkpointWAL()
        await testDB.close()

        let reopenedDB = DatabaseManager(databaseURL: testDBURL, baselineStore: prefs)
        try await reopenedDB.initialize()
        try await reopenedDB.checkpointWAL()
        try await reopenedDB.atomicReplaceDatabase(with: snapshotURL, backupDirectory: storage.backupsDirectory)
        XCTAssertEqual(prefs.currentLocalDataRevision(), 1, "Re-opening DB, WAL checkpoint, and atomicReplaceDatabase must NOT dirty localDataRevision")
        await reopenedDB.close()

        // 4. External baseline persistence across SyncPreferences reload + SyncCoordinator.init populates state.lastSyncTime
        let remoteDate = Date(timeIntervalSince1970: 1_750_000_000)
        let syncDate = Date(timeIntervalSince1970: 1_750_000_500)
        prefs.saveBaseline(SyncBaseline(
            lastSyncedRemoteETag: "etag-persisted",
            lastSyncedRemoteModified: remoteDate,
            localDataRevision: 1,
            lastSyncedLocalRevision: 1,
            lastSyncedServerKey: "https://dav.example.com|user|anx",
            lastSyncDate: syncDate
        ))

        let reloadedPrefs = SyncPreferences(defaults: defaults)
        let loaded = reloadedPrefs.loadBaseline()
        XCTAssertEqual(loaded.lastSyncedRemoteETag, "etag-persisted")
        XCTAssertEqual(loaded.lastSyncedRemoteModified?.timeIntervalSince1970 ?? 0, remoteDate.timeIntervalSince1970, accuracy: 0.001)
        XCTAssertEqual(loaded.localDataRevision, 1)
        XCTAssertEqual(loaded.lastSyncedLocalRevision, 1)
        XCTAssertEqual(loaded.lastSyncedServerKey, "https://dav.example.com|user|anx")
        XCTAssertEqual(loaded.lastSyncDate?.timeIntervalSince1970 ?? 0, syncDate.timeIntervalSince1970, accuracy: 0.001)

        let coordinator = SyncCoordinator(database: db, storage: storage, keychain: keychain, baselineStore: reloadedPrefs)
        let initialSnapshot = await coordinator.currentState()
        XCTAssertEqual(initialSnapshot.lastSyncTime?.timeIntervalSince1970 ?? 0, syncDate.timeIntervalSince1970, accuracy: 0.001)
    }

    // MARK: - 10. WebDAV XML Parser (200+404 Propstat, href > displayname, Dates) & MKCOL 409 Verification

    func testWebDAVXMLPropstatFilteringHrefPreferenceAndDateFormats() throws {
        // XML with 200 OK propstat followed by 404 Not Found propstat trying to clear properties,
        // plus mismatched <displayname>, weak ETag W/"...", single-digit day, and numeric timezone offset!
        let xml = """
        <?xml version="1.0" encoding="utf-8"?>
        <D:multistatus xmlns:D="DAV:">
          <D:response>
            <D:href>/dav/anx/data/file/%E4%B8%89%E4%BD%93%20Vol1.epub</D:href>
            <D:propstat>
              <D:prop>
                <D:displayname>Wrong Display Name</D:displayname>
                <D:getcontentlength>54321</D:getcontentlength>
                <D:getlastmodified>Mon, 8 Dec 2026 06:15:30 +0800</D:getlastmodified>
                <D:getetag>W/"etag-abc-123"</D:getetag>
                <D:resourcetype/>
              </D:prop>
              <D:status>HTTP/1.1 200 OK</D:status>
            </D:propstat>
            <D:propstat>
              <D:prop>
                <D:getlastmodified/>
                <D:getcontentlength/>
                <D:getetag/>
                <D:displayname/>
              </D:prop>
              <D:status>HTTP/1.1 404 Not Found</D:status>
            </D:propstat>
          </D:response>
          <D:response>
            <D:href>/dav/anx/database.db</D:href>
            <D:propstat>
              <D:prop>
                <D:getcontentlength>16384</D:getcontentlength>
                <D:getlastmodified>Tue, 9 Dec 2026 12:00:00 GMT</D:getlastmodified>
                <D:getetag>"db-etag-2"</D:getetag>
              </D:prop>
              <D:status>HTTP/1.1 200 OK</D:status>
            </D:propstat>
          </D:response>
        </D:multistatus>
        """

        let resources = try WebDAVXMLParser.parseMultistatus(data: Data(xml.utf8), basePath: "/dav")
        XCTAssertEqual(resources.count, 2)

        let bookRes = resources[0]
        XCTAssertEqual(bookRes.path, "anx/data/file/三体 Vol1.epub")
        XCTAssertEqual(bookRes.name, "三体 Vol1.epub", "Must prefer decoded href lastPathComponent over <displayname>")
        XCTAssertEqual(bookRes.contentLength, 54321, "404 propstat must NOT overwrite 200 OK contentLength")
        XCTAssertEqual(bookRes.etag, "etag-abc-123", "Weak ETag prefix W/ and quotes must be normalized and preserved")
        XCTAssertNotNil(bookRes.lastModified, "Single-digit day + numeric offset (+0800) must parse and NOT be wiped by 404 propstat")

        let dbRes = resources[1]
        XCTAssertEqual(dbRes.name, "database.db")
        XCTAssertEqual(dbRes.contentLength, 16384)
        XCTAssertEqual(dbRes.etag, "db-etag-2")
        XCTAssertNotNil(dbRes.lastModified, "Single-digit day with GMT must parse cleanly")
    }

    func testWebDAVClientMKCOL409VerifiesExistingDirectory() async throws {
        final class RequestCounter: @unchecked Sendable {
            private let lock = NSLock()
            private var _mkcol = 0
            private var _propfind = 0
            func record(method: String) {
                lock.lock()
                if method == "MKCOL" { _mkcol += 1 }
                if method == "PROPFIND" { _propfind += 1 }
                lock.unlock()
            }
            var mkcol: Int { lock.lock(); defer { lock.unlock() }; return _mkcol }
            var propfind: Int { lock.lock(); defer { lock.unlock() }; return _propfind }
        }

        let testHost = "mkcol-\(UUID().uuidString.lowercased()).test.local"
        let counter = RequestCounter()

        MockWebDAVURLProtocol.register(host: testHost) { request in
            let url = request.url!
            let method = request.httpMethod ?? "GET"
            counter.record(method: method)

            if method == "MKCOL" {
                // Server returns 409 Conflict for both existing dir and missing-parent dir
                let resp = HTTPURLResponse(url: url, statusCode: 409, httpVersion: "HTTP/1.1", headerFields: nil)!
                return (resp, Data())
            }
            if method == "PROPFIND" {
                if url.path.contains("existing_dir") {
                    let xml = """
                    <?xml version="1.0" encoding="utf-8"?>
                    <D:multistatus xmlns:D="DAV:">
                      <D:response>
                        <D:href>\(url.path)</D:href>
                        <D:propstat>
                          <D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop>
                          <D:status>HTTP/1.1 200 OK</D:status>
                        </D:propstat>
                      </D:response>
                    </D:multistatus>
                    """
                    let resp = HTTPURLResponse(url: url, statusCode: 207, httpVersion: "HTTP/1.1", headerFields: nil)!
                    return (resp, Data(xml.utf8))
                } else {
                    let resp = HTTPURLResponse(url: url, statusCode: 404, httpVersion: "HTTP/1.1", headerFields: nil)!
                    return (resp, Data())
                }
            }
            let resp = HTTPURLResponse(url: url, statusCode: 500, httpVersion: "HTTP/1.1", headerFields: nil)!
            return (resp, Data())
        }
        defer { MockWebDAVURLProtocol.unregister(host: testHost) }

        let sessionConfig = URLSessionConfiguration.ephemeral
        sessionConfig.protocolClasses = [MockWebDAVURLProtocol.self]
        let session = URLSession(configuration: sessionConfig)
        let client = try WebDAVClient(
            baseURLString: "https://\(testHost)/dav",
            username: "u",
            password: "p",
            session: session
        )

        // 1. MKCOL returns 409 -> PROPFIND confirms existing directory -> MUST succeed!
        try await client.createDirectory(remotePath: "existing_dir", recursive: false)
        XCTAssertEqual(counter.mkcol, 1)
        XCTAssertGreaterThanOrEqual(counter.propfind, 1)

        // 2. MKCOL returns 409 -> PROPFIND returns 404 (truly missing parent) -> MUST throw httpError(409)!
        do {
            try await client.createDirectory(remotePath: "missing_parent/sub", recursive: false)
            XCTFail("Expected HTTP 409 error when directory does not actually exist")
        } catch WebDAVError.httpError(let code, _) {
            XCTAssertEqual(code, 409)
        }
    }

    // MARK: - 11. Smart Remote Base Resolution, Empty remoteBasePath, 404 Full-URL Reporting & testConnectionDetailed

    func testWebDAVSmartPathResolutionEmptyBaseDeduplication404AndDetailedTest() async throws {
        // 1. Empty remoteBasePath must NOT force "anx"
        let emptyBase = WebDAVConfig(
            url: "https://webdav.kitazawa.io/onedrive/Backup/LaPlace-Reader",
            username: "kagami",
            enabled: true,
            remoteBasePath: ""
        )
        XCTAssertEqual(emptyBase.effectiveRemoteBasePath, "")
        XCTAssertEqual(emptyBase.remotePath("database.db"), "database.db")
        XCTAssertEqual(emptyBase.remotePath("database.tmp.db"), "database.tmp.db")
        XCTAssertEqual(emptyBase.remotePath("data/file"), "data/file")
        XCTAssertEqual(emptyBase.remotePath("data/cover"), "data/cover")
        XCTAssertEqual(
            emptyBase.resolvedDatabaseURLString,
            "https://webdav.kitazawa.io/onedrive/Backup/LaPlace-Reader/database.db"
        )

        let whitespaceSlashBase = WebDAVConfig(
            url: "https://webdav.kitazawa.io/onedrive/Backup/LaPlace-Reader/",
            username: "kagami",
            enabled: true,
            remoteBasePath: "  /  "
        )
        XCTAssertEqual(whitespaceSlashBase.effectiveRemoteBasePath, "")
        XCTAssertEqual(
            whitespaceSlashBase.resolvedDatabaseURLString,
            "https://webdav.kitazawa.io/onedrive/Backup/LaPlace-Reader/database.db"
        )

        // 2. Trailing-segment deduplication prevents doubling .../LaPlace-Reader/LaPlace-Reader/database.db
        let dedupSuffix = WebDAVConfig(
            url: "https://webdav.kitazawa.io/onedrive/Backup/LaPlace-Reader",
            username: "kagami",
            enabled: true,
            remoteBasePath: "LaPlace-Reader"
        )
        XCTAssertEqual(dedupSuffix.effectiveRemoteBasePath, "")
        XCTAssertEqual(
            dedupSuffix.resolvedDatabaseURLString,
            "https://webdav.kitazawa.io/onedrive/Backup/LaPlace-Reader/database.db"
        )
        XCTAssertEqual(dedupSuffix.serverKey, emptyBase.serverKey)

        let dedupRootEqual = WebDAVConfig(
            url: "https://webdav.kitazawa.io/anx/",
            username: "kagami",
            enabled: true,
            remoteBasePath: "/anx/"
        )
        XCTAssertEqual(dedupRootEqual.effectiveRemoteBasePath, "")
        XCTAssertEqual(dedupRootEqual.resolvedDatabaseURLString, "https://webdav.kitazawa.io/anx/database.db")

        let dedupPercentEncoded = WebDAVConfig(
            url: "https://webdav.kitazawa.io/onedrive/%E4%B9%A6%E5%BA%93",
            username: "kagami",
            enabled: true,
            remoteBasePath: "书库"
        )
        XCTAssertEqual(dedupPercentEncoded.effectiveRemoteBasePath, "")

        // Partial segment suffix must NOT wrongly deduplicate
        let nonMatchingPartial = WebDAVConfig(
            url: "https://webdav.kitazawa.io/onedrive/My-LaPlace-Reader",
            username: "kagami",
            enabled: true,
            remoteBasePath: "LaPlace-Reader"
        )
        XCTAssertEqual(nonMatchingPartial.effectiveRemoteBasePath, "LaPlace-Reader")
        XCTAssertEqual(
            nonMatchingPartial.resolvedDatabaseURLString,
            "https://webdav.kitazawa.io/onedrive/My-LaPlace-Reader/LaPlace-Reader/database.db"
        )

        // 3. 404 full-URL reporting (.both + 0 books -> remoteDatabaseNotFound; .download -> databaseDownloadFailed with full URL; .upload -> emptyLocalLibraryUploadRejected)
        let server = StatefulMockWebDAVServer()
        let sync = SyncCoordinator(
            database: db,
            storage: storage,
            keychain: keychain,
            transportFactory: { _, _ in server }
        )

        let expectedFullURL = "https://webdav.kitazawa.io/onedrive/Backup/LaPlace-Reader/database.db"
        do {
            _ = try await sync.sync(config: dedupSuffix, direction: .both, trigger: .manual, passwordOverride: "pw")
            XCTFail("Expected remoteDatabaseNotFound when cloud 404 and local has 0 books")
        } catch let err as SyncError {
            guard case .remoteDatabaseNotFound(let url) = err else {
                XCTFail("Expected remoteDatabaseNotFound, got \(err)")
                return
            }
            XCTAssertEqual(url, expectedFullURL)
            XCTAssertTrue(err.localizedDescription.contains("HTTP 404"))
            XCTAssertTrue(err.localizedDescription.contains(expectedFullURL))
        }

        do {
            _ = try await sync.sync(config: dedupSuffix, direction: .download, trigger: .manual, passwordOverride: "pw")
            XCTFail("Expected databaseDownloadFailed when cloud 404 on .download")
        } catch SyncError.databaseDownloadFailed(let detail) {
            XCTAssertTrue(detail.contains("HTTP 404"))
            XCTAssertTrue(detail.contains(expectedFullURL))
        }

        do {
            _ = try await sync.sync(config: dedupSuffix, direction: .upload, trigger: .manual, passwordOverride: "pw")
            XCTFail("Expected emptyLocalLibraryUploadRejected on explicit .upload with 0 local books")
        } catch SyncError.emptyLocalLibraryUploadRejected {
            // Expected!
        }

        // 4. testConnectionDetailed before and after DB upload + end-to-end empty/dedup remote path sync
        let beforeTest = try await sync.testConnectionDetailed(config: dedupSuffix, passwordOverride: "pw")
        XCTAssertFalse(beforeTest.databaseExists)
        XCTAssertEqual(beforeTest.resolvedDatabaseURL, expectedFullURL)

        let bookFile = storage.filesDirectory.appendingPathComponent("empty_base.epub")
        let coverFile = storage.coversDirectory.appendingPathComponent("empty_base.jpg")
        try Data("book-bytes".utf8).write(to: bookFile)
        try Data("cover-bytes".utf8).write(to: coverFile)
        let book = try await BookRepository(db: db).insert(Book(
            title: "Root Path Book",
            author: "Tester",
            filePath: "empty_base.epub",
            coverPath: "empty_base.jpg"
        ))

        let uploadOut = try await sync.sync(config: dedupSuffix, direction: .both, trigger: .manual, passwordOverride: "pw")
        XCTAssertEqual(uploadOut.directionExecuted, .upload)
        let hasRootDB = await server.hasFile(path: "database.db")
        let hasRootBook = await server.hasFile(path: "data/file/empty_base.epub")
        let hasRootCover = await server.hasFile(path: "data/cover/empty_base.jpg")
        let hasDoubledDB = await server.hasFile(path: "LaPlace-Reader/database.db")
        XCTAssertTrue(hasRootDB, "Deduplicated/empty remote base must store DB directly at database.db")
        XCTAssertTrue(hasRootBook, "Deduplicated/empty remote base must store books at data/file/<name>")
        XCTAssertTrue(hasRootCover, "Deduplicated/empty remote base must store covers at data/cover/<name>")
        XCTAssertFalse(hasDoubledDB, "Must NOT double LaPlace-Reader/database.db")

        let afterTest = try await sync.testConnectionDetailed(config: emptyBase, passwordOverride: "pw")
        XCTAssertTrue(afterTest.databaseExists)
        XCTAssertEqual(afterTest.resolvedDatabaseURL, expectedFullURL)

        // Verify syncStatus and downloadBookOnDemand respect effectiveRemoteBasePath
        let statuses = try await sync.syncStatus(for: [book], config: dedupSuffix, passwordOverride: "pw")
        XCTAssertEqual(statuses[book.id], .both)

        try FileManager.default.removeItem(at: bookFile)
        let downloadedURL = try await sync.downloadBookOnDemand(book, config: emptyBase, passwordOverride: "pw")
        XCTAssertTrue(FileManager.default.fileExists(atPath: downloadedURL.path))

        // 5. WebDAVClient.testConnection() throws .notFound when root URL itself returns HTTP 404
        let testHost = "root404-\(UUID().uuidString.lowercased()).test.local"
        MockWebDAVURLProtocol.register(host: testHost) { request in
            let resp = HTTPURLResponse(url: request.url!, statusCode: 404, httpVersion: "HTTP/1.1", headerFields: nil)!
            return (resp, Data())
        }
        defer { MockWebDAVURLProtocol.unregister(host: testHost) }

        let sessionConfig = URLSessionConfiguration.ephemeral
        sessionConfig.protocolClasses = [MockWebDAVURLProtocol.self]
        let client = try WebDAVClient(
            baseURLString: "https://\(testHost)/missing/path",
            username: "u",
            password: "p",
            session: URLSession(configuration: sessionConfig)
        )
        do {
            try await client.testConnection()
            XCTFail("Expected WebDAVError.notFound when root PROPFIND returns 404")
        } catch WebDAVError.notFound(let missing) {
            XCTAssertTrue(missing.contains("/missing/path"))
        }
    }

    // MARK: - Helpers

    private func parseJSONObject(_ json: String) throws -> [String: Any] {
        let data = try XCTUnwrap(json.data(using: .utf8))
        return try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
    }
}

// MARK: - Stateful In-Memory WebDAV Server Mock (Multi-Device + Clock Skew + Real SQLite Bytes)

private actor StatefulMockWebDAVServer: WebDAVTransport {
    struct StoredFile {
        var data: Data
        var etag: String
        var lastModified: Date
    }

    private var files: [String: StoredFile] = [:]
    private var directories: Set<String> = []
    private var etagCounter: Int = 0
    private var clockOffsetSeconds: TimeInterval

    private(set) var mkcolPaths: [String] = []
    private(set) var uploadedPaths: [String] = []
    private(set) var deletedPaths: [String] = []

    init(clockOffsetSeconds: TimeInterval = 0) {
        self.clockOffsetSeconds = clockOffsetSeconds
    }

    func setClockOffsetSeconds(_ offset: TimeInterval) {
        self.clockOffsetSeconds = offset
    }

    func seedRemoteFile(path: String, data: Data) {
        let normalized = normalize(path)
        ensureParentDirs(of: normalized)
        etagCounter += 1
        files[normalized] = StoredFile(
            data: data,
            etag: "etag-\(etagCounter)",
            lastModified: Date().addingTimeInterval(clockOffsetSeconds)
        )
    }

    func hasFile(path: String) -> Bool {
        files[normalize(path)] != nil
    }

    func fileData(path: String) -> Data? {
        files[normalize(path)]?.data
    }

    func testConnection() async throws {}

    func readProps(remotePath: String) async throws -> WebDAVPropsLookupResult {
        let normalized = normalize(remotePath)
        if let f = files[normalized] {
            return .found(WebDAVResource(
                path: normalized,
                name: (normalized as NSString).lastPathComponent,
                isDirectory: false,
                contentLength: Int64(f.data.count),
                lastModified: f.lastModified,
                etag: f.etag
            ))
        }
        if directories.contains(normalized) {
            return .found(WebDAVResource(
                path: normalized,
                name: (normalized as NSString).lastPathComponent,
                isDirectory: true,
                contentLength: 0,
                lastModified: Date().addingTimeInterval(clockOffsetSeconds),
                etag: nil
            ))
        }
        return .notFound
    }

    func listDirectory(remotePath: String) async throws -> [WebDAVResource] {
        let prefix = normalize(remotePath)
        var results: [WebDAVResource] = []
        for (path, f) in files {
            let parent = (path as NSString).deletingLastPathComponent
            if parent == prefix {
                results.append(WebDAVResource(
                    path: path,
                    name: (path as NSString).lastPathComponent,
                    isDirectory: false,
                    contentLength: Int64(f.data.count),
                    lastModified: f.lastModified,
                    etag: f.etag
                ))
            }
        }
        return results
    }

    func createDirectory(remotePath: String, recursive: Bool) async throws {
        let normalized = normalize(remotePath)
        mkcolPaths.append(normalized)
        if recursive {
            let parts = normalized.split(separator: "/").map(String.init)
            var current = ""
            for p in parts {
                current = current.isEmpty ? p : "\(current)/\(p)"
                directories.insert(current)
            }
        } else {
            directories.insert(normalized)
        }
    }

    func downloadData(remotePath: String) async throws -> Data {
        let normalized = normalize(remotePath)
        guard let f = files[normalized] else {
            throw WebDAVError.notFound(normalized)
        }
        return f.data
    }

    func downloadFile(remotePath: String, to localURL: URL) async throws {
        let data = try await downloadData(remotePath: remotePath)
        try FileManager.default.createDirectory(at: localURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        try data.write(to: localURL, options: .atomic)
    }

    func uploadData(_ data: Data, to remotePath: String, contentType: String) async throws {
        let normalized = normalize(remotePath)
        ensureParentDirs(of: normalized)
        etagCounter += 1
        files[normalized] = StoredFile(
            data: data,
            etag: "etag-\(etagCounter)",
            lastModified: Date().addingTimeInterval(clockOffsetSeconds)
        )
        uploadedPaths.append(normalized)
    }

    func uploadFile(from localURL: URL, to remotePath: String, contentType: String) async throws {
        let data = try Data(contentsOf: localURL)
        try await uploadData(data, to: remotePath, contentType: contentType)
    }

    func move(from sourcePath: String, to destinationPath: String, overwrite: Bool) async throws {
        let src = normalize(sourcePath)
        let dst = normalize(destinationPath)
        guard let item = files.removeValue(forKey: src) else {
            throw WebDAVError.notFound(src)
        }
        ensureParentDirs(of: dst)
        etagCounter += 1
        files[dst] = StoredFile(
            data: item.data,
            etag: "etag-\(etagCounter)",
            lastModified: Date().addingTimeInterval(clockOffsetSeconds)
        )
    }

    func delete(remotePath: String) async throws {
        let normalized = normalize(remotePath)
        files.removeValue(forKey: normalized)
        deletedPaths.append(normalized)
    }

    private func normalize(_ path: String) -> String {
        path.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
    }

    private func ensureParentDirs(of path: String) {
        let parts = path.split(separator: "/").map(String.init)
        guard parts.count > 1 else { return }
        var current = ""
        for p in parts.dropLast() {
            current = current.isEmpty ? p : "\(current)/\(p)"
            directories.insert(current)
        }
    }
}

// MARK: - Scoped URLProtocol Stub for WebDAVClient HTTP-level Tests

private final class MockWebDAVURLProtocol: URLProtocol {
    typealias Handler = @Sendable (URLRequest) -> (HTTPURLResponse, Data)

    private static let lock = NSLock()
    private static var handlers: [String: Handler] = [:]

    static func register(host: String, handler: @escaping Handler) {
        lock.lock()
        handlers[host.lowercased()] = handler
        lock.unlock()
    }

    static func unregister(host: String) {
        lock.lock()
        handlers.removeValue(forKey: host.lowercased())
        lock.unlock()
    }

    override class func canInit(with request: URLRequest) -> Bool {
        guard let host = request.url?.host?.lowercased() else { return false }
        lock.lock()
        let exists = handlers[host] != nil
        lock.unlock()
        return exists
    }

    override class func canonicalRequest(for request: URLRequest) -> URLRequest {
        request
    }

    override func startLoading() {
        guard let host = request.url?.host?.lowercased() else {
            client?.urlProtocol(self, didFailWithError: URLError(.badURL))
            return
        }
        Self.lock.lock()
        let handler = Self.handlers[host]
        Self.lock.unlock()

        guard let handler else {
            client?.urlProtocol(self, didFailWithError: URLError(.cannotFindHost))
            return
        }
        let (response, data) = handler(request)
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: data)
        client?.urlProtocolDidFinishLoading(self)
    }

    override func stopLoading() {}
}

// MARK: - Deterministic Mock WebDAV Transport for SyncCoordinator Tests

private actor MockWebDAVTransport: WebDAVTransport {
    let remoteDBExists: Bool
    let failDownloadDB: Bool
    let remoteFiles: [WebDAVResource]

    private(set) var uploadedPaths: [String] = []
    private(set) var movedPairs: [(from: String, to: String)] = []
    private(set) var deletedPaths: [String] = []

    init(
        remoteDBExists: Bool = false,
        failDownloadDB: Bool = false,
        remoteFiles: [WebDAVResource] = []
    ) {
        self.remoteDBExists = remoteDBExists
        self.failDownloadDB = failDownloadDB
        self.remoteFiles = remoteFiles
    }

    func testConnection() async throws {}

    func readProps(remotePath: String) async throws -> WebDAVPropsLookupResult {
        if remotePath.hasSuffix("database.db") && remoteDBExists {
            return .found(WebDAVResource(
                path: remotePath,
                name: "database.db",
                isDirectory: false,
                contentLength: 8192,
                lastModified: Date().addingTimeInterval(3600),
                etag: "etag-1"
            ))
        }
        return .notFound
    }

    func listDirectory(remotePath: String) async throws -> [WebDAVResource] {
        if remotePath.hasSuffix("/file") {
            return remoteFiles
        }
        return []
    }

    func createDirectory(remotePath: String, recursive: Bool) async throws {}

    func downloadData(remotePath: String) async throws -> Data {
        if failDownloadDB {
            throw WebDAVError.networkError("Simulated interrupted DB download")
        }
        return Data()
    }

    func downloadFile(remotePath: String, to localURL: URL) async throws {
        if failDownloadDB {
            throw WebDAVError.networkError("Simulated interrupted DB download")
        }
        try Data().write(to: localURL)
    }

    func uploadData(_ data: Data, to remotePath: String, contentType: String) async throws {
        uploadedPaths.append(remotePath)
    }

    func uploadFile(from localURL: URL, to remotePath: String, contentType: String) async throws {
        uploadedPaths.append(remotePath)
    }

    func move(from sourcePath: String, to destinationPath: String, overwrite: Bool) async throws {
        movedPairs.append((sourcePath, destinationPath))
    }

    func delete(remotePath: String) async throws {
        deletedPaths.append(remotePath)
    }
}
