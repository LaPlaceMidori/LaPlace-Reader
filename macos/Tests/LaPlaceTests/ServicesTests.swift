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

    // MARK: - Helpers

    private func parseJSONObject(_ json: String) throws -> [String: Any] {
        let data = try XCTUnwrap(json.data(using: .utf8))
        return try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
    }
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
