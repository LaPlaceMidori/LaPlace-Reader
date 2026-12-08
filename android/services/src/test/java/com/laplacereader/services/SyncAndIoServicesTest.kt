package com.laplacereader.services

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.laplacereader.core.config.AppPreferences
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.config.InMemoryKeyValueStorage
import com.laplacereader.core.database.AIConversationRepository
import com.laplacereader.core.database.BookGroupRepository
import com.laplacereader.core.database.BookNoteRepository
import com.laplacereader.core.database.BookRepository
import com.laplacereader.core.database.BookTagRepository
import com.laplacereader.core.database.LaPlaceDatabaseHelper
import com.laplacereader.core.database.ReadingTimeRepository
import com.laplacereader.core.database.SyncStateRepository
import com.laplacereader.core.model.AIChatConversation
import com.laplacereader.core.model.AIChatMessage
import com.laplacereader.core.model.AIMessageRole
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.BookSyncStatus
import com.laplacereader.core.model.NoteType
import com.laplacereader.core.model.NotesExportFormat
import com.laplacereader.core.model.NotesJSONMatchKind
import com.laplacereader.core.model.SearchEngineConfig
import com.laplacereader.core.model.SyncConflictChoice
import com.laplacereader.core.model.SyncDirection
import com.laplacereader.core.model.SyncStatus
import com.laplacereader.core.model.SyncTrigger
import com.laplacereader.core.model.WebDAVConfig
import com.laplacereader.core.security.InMemorySecretStore
import com.laplacereader.engine.zip.ZipArchiveHelper
import com.laplacereader.engine.zip.ZipArchiveWriter
import com.laplacereader.services.importexport.BookImportError
import com.laplacereader.services.importexport.BookImportService
import com.laplacereader.services.importexport.LibraryBackupError
import com.laplacereader.services.importexport.LibraryBackupService
import com.laplacereader.services.notes.NotesExportImportService
import com.laplacereader.services.notes.NotesTransferError
import com.laplacereader.services.search.SearchEngineError
import com.laplacereader.services.search.SearchEngineService
import com.laplacereader.services.sync.AppPreferencesSyncBaselineStore
import com.laplacereader.services.sync.InMemorySyncBaselineStore
import com.laplacereader.services.sync.SyncBaseline
import com.laplacereader.services.sync.SyncCoordinator
import com.laplacereader.services.sync.SyncError
import com.laplacereader.services.sync.TestConnectionResult
import com.laplacereader.services.sync.WebDAVClient
import com.laplacereader.services.sync.WebDAVError
import com.laplacereader.services.sync.WebDAVPropsLookupResult
import com.laplacereader.services.sync.WebDAVRedirectPolicy
import com.laplacereader.services.sync.WebDAVResource
import com.laplacereader.services.sync.WebDAVTransport
import com.laplacereader.services.sync.WebDAVXMLParser
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncAndIoServicesTest {

    private lateinit var context: Context
    private lateinit var tempRoot: File
    private lateinit var storage: AppStoragePaths
    private lateinit var dbHelper: LaPlaceDatabaseHelper

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempRoot = Files.createTempDirectory("laplace_sync_io_test").toFile()
        storage = AppStoragePaths(baseDirectory = tempRoot)
        storage.ensureDirectoriesExist()
        dbHelper = LaPlaceDatabaseHelper(context, storage.databaseFile.absolutePath)
    }

    @After
    fun tearDown() {
        dbHelper.close()
        tempRoot.deleteRecursively()
    }

    // =========================================================================
    // 1. WebDAV XML Parser, Redirect Policy & OkHttp WebDAVClient Tests
    // =========================================================================

    @Test
    fun webdavXmlParser_parsesDepth0AndDepth1MultistatusWithCjkAnd404Propstat() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/dav/anx/data/file/</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype><D:collection/></D:resourcetype>
                    <D:getlastmodified>Mon, 05 May 2025 10:20:30 GMT</D:getlastmodified>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
                <D:propstat>
                  <D:prop>
                    <D:displayname/>
                  </D:prop>
                  <D:status>HTTP/1.1 404 Not Found</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/anx/data/file/%E4%B8%89%E4%BD%93%20(1).epub</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype/>
                    <D:getcontentlength>524288</D:getcontentlength>
                    <D:getlastmodified>Tue, 06 May 2025 08:00:00 GMT</D:getlastmodified>
                    <D:getetag>"abc-etag-123"</D:getetag>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val resources = WebDAVXMLParser.parseMultistatus(xml, basePath = "/dav")
        assertEquals(2, resources.size)

        val dir = resources[0]
        assertEquals("anx/data/file", dir.path)
        assertTrue(dir.isDirectory)
        assertNotNull(dir.lastModifiedEpochMillis)

        val file = resources[1]
        assertEquals("anx/data/file/三体 (1).epub", file.path)
        assertEquals("三体 (1).epub", file.name)
        assertFalse(file.isDirectory)
        assertEquals(524288L, file.contentLength)
        assertEquals("abc-etag-123", file.etag)
        assertNotNull(file.lastModifiedEpochMillis)

        val remoteInfo = file.toRemoteFileInfo()
        assertEquals(file.path, remoteInfo.path)
        assertEquals(file.contentLength, remoteInfo.size)
        assertEquals(file.etag, remoteInfo.etag)
    }

    @Test
    fun webdavRedirectPolicy_stripsAuthorizationCrossOriginAndPreservesSameOrigin() {
        val originalRequest = Request.Builder()
            .url("https://dav.example.com/dav/anx/database.db")
            .header("Authorization", "Basic dXNlcjpwYXNz")
            .header("Depth", "0")
            .method("PROPFIND", null)
            .build()

        // Same-origin redirect keeps Authorization
        val sameOriginReq = WebDAVRedirectPolicy.makeRedirectedRequest(
            originalRequest = originalRequest,
            responseStatusCode = 307,
            locationHeader = "/dav/v2/anx/database.db"
        )
        assertNotNull(sameOriginReq)
        assertEquals("https://dav.example.com/dav/v2/anx/database.db", sameOriginReq!!.url.toString())
        assertEquals("Basic dXNlcjpwYXNz", sameOriginReq.header("Authorization"))
        assertEquals("PROPFIND", sameOriginReq.method)

        // Cross-origin redirect MUST strip Authorization (AList/CDN credential leak protection!)
        val crossOriginReq = WebDAVRedirectPolicy.makeRedirectedRequest(
            originalRequest = originalRequest,
            responseStatusCode = 302,
            locationHeader = "https://cdn.other-host.net/signed/database.db"
        )
        assertNotNull(crossOriginReq)
        assertNull(crossOriginReq!!.header("Authorization"))
        assertEquals("https://cdn.other-host.net/signed/database.db", crossOriginReq.url.toString())

        // Port change is also cross-origin
        assertFalse(
            WebDAVRedirectPolicy.isSameOrigin(
                "https://dav.example.com:443/a".toHttpUrl(),
                "https://dav.example.com:8443/a".toHttpUrl()
            )
        )
        assertTrue(
            WebDAVRedirectPolicy.isSameOrigin(
                "https://dav.example.com/a".toHttpUrl(),
                "https://dav.example.com:443/b".toHttpUrl()
            )
        )
    }

    @Test
    fun webdavClient_mockWebServer_readProps404Vs500_crossOriginRedirect_andPercentEncoding() = runTest {
        val primaryServer = MockWebServer()
        val cdnServer = MockWebServer()
        primaryServer.start()
        cdnServer.start()
        try {
            val client = WebDAVClient(
                baseUrlString = primaryServer.url("/dav/").toString(),
                username = "alice",
                password = "secret"
            )

            // 1. 404 returns NotFound explicitly
            primaryServer.enqueue(MockResponse().setResponseCode(404))
            val lookup404 = client.readProps("anx/database.db")
            assertEquals(WebDAVPropsLookupResult.NotFound, lookup404)
            val req1 = primaryServer.takeRequest()
            assertEquals("PROPFIND", req1.method)
            assertEquals("0", req1.getHeader("Depth"))
            assertNotNull(req1.getHeader("Authorization"))

            // 2. 500 throws WebDAVError.HttpError (NEVER masquerades as NotFound!)
            primaryServer.enqueue(MockResponse().setResponseCode(500).setBody("Internal Error"))
            try {
                client.readProps("anx/database.db")
                fail("HTTP 500 必须抛出 WebDAVError.HttpError")
            } catch (e: WebDAVError.HttpError) {
                assertEquals(500, e.statusCode)
            }
            primaryServer.takeRequest()

            // 3. Cross-origin 302 redirect on downloadData strips Authorization before hitting cdnServer
            val cdnUrl = cdnServer.url("/blob/book.bin").toString()
            primaryServer.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .addHeader("Location", cdnUrl)
            )
            cdnServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("hello-webdav-cdn")
            )
            val downloaded = client.downloadData("anx/data/file/三体 第一部.epub")
            assertEquals("hello-webdav-cdn", String(downloaded, StandardCharsets.UTF_8))

            val primaryDownloadReq = primaryServer.takeRequest()
            assertTrue(primaryDownloadReq.path!!.contains("%E4%B8%89%E4%BD%93%20"))
            assertNotNull(primaryDownloadReq.getHeader("Authorization"))

            val cdnReq = cdnServer.takeRequest()
            assertNull("跨源重定向必须剥离 Authorization 头", cdnReq.getHeader("Authorization"))

            // 4. HEAD request parses metadata cleanly
            primaryServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Length", "4096")
                    .addHeader("ETag", "\"etag-head\"")
                    .addHeader("Last-Modified", "Wed, 07 May 2025 12:00:00 GMT")
            )
            val headResult = client.head("anx/database.db")
            assertTrue(headResult is WebDAVPropsLookupResult.Found)
            val headRes = (headResult as WebDAVPropsLookupResult.Found).resource
            assertEquals(4096L, headRes.contentLength)
            assertEquals("etag-head", headRes.etag)
            assertNotNull(headRes.lastModifiedEpochMillis)
        } finally {
            primaryServer.shutdown()
            cdnServer.shutdown()
        }
    }

    @Test
    fun webdavXmlParser_prefersDecodedHrefOverDisplayname_andIgnores404Propstat() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/dav/anx/data/file/%E4%B8%89%E4%BD%93.epub</D:href>
                <D:propstat>
                  <D:prop>
                    <D:displayname>显示别名不是文件名.txt</D:displayname>
                    <D:getcontentlength>123456</D:getcontentlength>
                    <D:getlastmodified>Tue, 6 May 2025 08:00:00 +0000</D:getlastmodified>
                    <D:getetag>W/"etag-v2"</D:getetag>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
                <D:propstat>
                  <D:prop>
                    <D:getlastmodified/>
                    <D:getcontentlength>0</D:getcontentlength>
                    <D:displayname/>
                  </D:prop>
                  <D:status>HTTP/1.1 404 Not Found</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype><D:collection/></D:resourcetype>
                    <D:displayname>RootFallback</D:displayname>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val resources = WebDAVXMLParser.parseMultistatus(xml, basePath = "/dav")
        assertEquals(2, resources.size)

        // Decoded href filename MUST win over <displayname>
        val file = resources[0]
        assertEquals("三体.epub", file.name)
        assertEquals(123456L, file.contentLength)
        assertEquals("etag-v2", file.etag)
        assertNotNull("404 propstat must NOT wipe 200 OK lastModified", file.lastModifiedEpochMillis)

        // When relativePath is empty (root), fallback to <displayname>
        val root = resources[1]
        assertEquals("", root.path)
        assertEquals("RootFallback", root.name)
        assertTrue(root.isDirectory)
    }

    @Test
    fun webdavClient_createDirectory_skipsExistingDir_andTolerates409WhenDirExists() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val client = WebDAVClient(
                baseUrlString = server.url("/dav/").toString(),
                username = "alice",
                password = "secret"
            )

            val existingDirXml = """
                <?xml version="1.0" encoding="utf-8"?>
                <D:multistatus xmlns:D="DAV:">
                  <D:response>
                    <D:href>/dav/anx/</D:href>
                    <D:propstat>
                      <D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop>
                      <D:status>HTTP/1.1 200 OK</D:status>
                    </D:propstat>
                  </D:response>
                </D:multistatus>
            """.trimIndent()

            // 1. Existing directory: initial PROPFIND returns 207 collection -> ZERO MKCOL issued
            server.enqueue(MockResponse().setResponseCode(207).setBody(existingDirXml))
            client.createDirectory("anx", recursive = true)
            assertEquals(1, server.requestCount)
            assertEquals("PROPFIND", server.takeRequest().method)

            // 2. Race / server returning 409 on MKCOL when directory actually exists -> verifies via PROPFIND and succeeds
            server.enqueue(MockResponse().setResponseCode(404)) // initial directoryExists check
            server.enqueue(MockResponse().setResponseCode(409).setBody("Already exists")) // MKCOL returns 409
            server.enqueue(MockResponse().setResponseCode(207).setBody(existingDirXml)) // fallback PROPFIND confirms dir exists
            client.createDirectory("anx", recursive = false)
            assertEquals("PROPFIND", server.takeRequest().method)
            assertEquals("MKCOL", server.takeRequest().method)
            assertEquals("PROPFIND", server.takeRequest().method)

            // 3. Genuine 409 when parent/dir truly does NOT exist -> throws HttpError(409)
            server.enqueue(MockResponse().setResponseCode(404)) // initial directoryExists
            server.enqueue(MockResponse().setResponseCode(409).setBody("Parent missing")) // MKCOL 409
            server.enqueue(MockResponse().setResponseCode(404)) // verify with slash -> NotFound
            server.enqueue(MockResponse().setResponseCode(404)) // verify without slash -> NotFound
            try {
                client.createDirectory("missing/child", recursive = false)
                fail("真正缺失父目录的 409 必须抛出异常")
            } catch (e: WebDAVError.HttpError) {
                assertEquals(409, e.statusCode)
            }
        } finally {
            server.shutdown()
        }
    }

    // =========================================================================
    // 2. SyncCoordinator Safety Guards, Atomic Upload, Conflict & Merge Tests
    // =========================================================================

    @Test
    fun syncCoordinator_rejectsEmptyLocalLibraryUpload() = runTest {
        val mockTransport = FakeWebDAVTransport()
        val coordinator = SyncCoordinator(
            dbHelper = dbHelper,
            storage = storage,
            transportFactory = { _, _ -> mockTransport }
        )
        val config = WebDAVConfig(
            url = "https://dav.example.com/dav",
            username = "u",
            enabled = true,
            remoteBasePath = "anx"
        )

        try {
            coordinator.sync(config, direction = SyncDirection.UPLOAD, trigger = SyncTrigger.MANUAL)
            fail("空书库上传必须被拦截")
        } catch (_: SyncError.EmptyLocalLibraryUploadRejected) {
            // expected
        }
        assertEquals(SyncStatus.FAILED, coordinator.status.value)
        assertTrue(mockTransport.uploadedPaths.isEmpty())
    }

    @Test
    fun syncCoordinator_bothAndDownload404_reportFullRemoteUrl_whileUploadStillRejectsEmptyLibrary() = runTest {
        val mockTransport = FakeWebDAVTransport()
        val coordinator = SyncCoordinator(
            dbHelper = dbHelper,
            storage = storage,
            transportFactory = { _, _ -> mockTransport }
        )
        val config = WebDAVConfig(
            url = "https://webdav.kitazawa.io/onedrive/Backup",
            username = "u",
            enabled = true,
            remoteBasePath = "LaPlace-Reader"
        )
        val expectedFullUrl = "https://webdav.kitazawa.io/onedrive/Backup/LaPlace-Reader/database.db"

        // 1. BOTH + remote 404 + 0 local books -> RemoteDatabaseNotFound with exact full URL
        try {
            coordinator.sync(config, direction = SyncDirection.BOTH, trigger = SyncTrigger.MANUAL)
            fail("0 本书且远端 404 时 BOTH 必须抛出 RemoteDatabaseNotFound")
        } catch (e: SyncError.RemoteDatabaseNotFound) {
            assertEquals(expectedFullUrl, e.remoteUrl)
            assertTrue(e.message!!.contains("HTTP 404"))
            assertTrue(e.message!!.contains(expectedFullUrl))
        }
        assertEquals(SyncStatus.FAILED, coordinator.status.value)
        assertTrue(coordinator.currentState().errorMessage!!.contains(expectedFullUrl))

        // 2. DOWNLOAD + remote 404 -> DatabaseDownloadFailed containing exact full URL
        try {
            coordinator.sync(config, direction = SyncDirection.DOWNLOAD, trigger = SyncTrigger.MANUAL)
            fail("远端 404 时 DOWNLOAD 必须抛出含完整 URL 的 DatabaseDownloadFailed")
        } catch (e: SyncError.DatabaseDownloadFailed) {
            assertTrue(e.detail.contains("HTTP 404"))
            assertTrue(e.detail.contains(expectedFullUrl))
            assertTrue(e.message!!.contains(expectedFullUrl))
        }

        // 3. Explicit UPLOAD + 0 local books -> STILL throws EmptyLocalLibraryUploadRejected
        try {
            coordinator.sync(config, direction = SyncDirection.UPLOAD, trigger = SyncTrigger.MANUAL)
            fail("显式 UPLOAD 空库仍必须抛出 EmptyLocalLibraryUploadRejected")
        } catch (_: SyncError.EmptyLocalLibraryUploadRejected) {
            // expected
        }
        assertTrue(mockTransport.uploadedPaths.isEmpty())
    }

    @Test
    fun syncCoordinator_emptyBasePathAndSmartDeduplication_andTestConnectionDetailed() = runTest {
        // 1. Empty remoteBasePath resolves directly to database.db under config.url (never forced back to "anx")
        val emptyBaseConfig = WebDAVConfig(
            url = "https://webdav.kitazawa.io/onedrive/Backup/LaPlace-Reader/",
            username = "reader",
            enabled = true,
            remoteBasePath = ""
        )
        assertEquals("", SyncCoordinator.effectiveRemoteBase(emptyBaseConfig))
        assertEquals("database.db", SyncCoordinator.resolveRelativePath(emptyBaseConfig, "database.db"))
        assertEquals(
            "https://webdav.kitazawa.io/onedrive/Backup/LaPlace-Reader/database.db",
            SyncCoordinator.resolveFullRemoteUrl(emptyBaseConfig, "database.db")
        )
        assertEquals(
            "webdav.kitazawa.io/onedrive/Backup/LaPlace-Reader",
            SyncCoordinator.formatDisplayEndpoint(emptyBaseConfig)
        )

        // 2. Deduplication when config.url already ends with remoteBasePath
        val dupConfig = WebDAVConfig(
            url = "https://webdav.kitazawa.io/onedrive/Backup/LaPlace-Reader",
            username = "reader",
            enabled = true,
            remoteBasePath = "LaPlace-Reader"
        )
        assertEquals("", SyncCoordinator.effectiveRemoteBase(dupConfig))
        assertEquals(
            "https://webdav.kitazawa.io/onedrive/Backup/LaPlace-Reader/database.db",
            SyncCoordinator.resolveFullRemoteUrl(dupConfig, "database.db")
        )
        assertEquals(
            SyncCoordinator.buildServerKey(emptyBaseConfig),
            SyncCoordinator.buildServerKey(dupConfig)
        )
        assertEquals(
            "webdav.kitazawa.io/onedrive/Backup/LaPlace-Reader",
            SyncCoordinator.formatDisplayEndpoint(dupConfig)
        )

        // Exact segment boundary: .../MyLaPlace-Reader + LaPlace-Reader must NOT deduplicate!
        val partialSuffixConfig = WebDAVConfig(
            url = "https://webdav.kitazawa.io/onedrive/Backup/MyLaPlace-Reader",
            username = "reader",
            enabled = true,
            remoteBasePath = "LaPlace-Reader"
        )
        assertEquals("LaPlace-Reader", SyncCoordinator.effectiveRemoteBase(partialSuffixConfig))
        assertEquals(
            "https://webdav.kitazawa.io/onedrive/Backup/MyLaPlace-Reader/LaPlace-Reader/database.db",
            SyncCoordinator.resolveFullRemoteUrl(partialSuffixConfig, "database.db")
        )

        // 3. End-to-end upload with deduplicated config writes directly to database.db & data/file/...
        val bookFile = File(storage.filesDirectory, "dedup_book.txt").apply {
            writeText("去重路径同步测试正文", StandardCharsets.UTF_8)
        }
        BookRepository(dbHelper).insert(
            Book(
                title = "去重路径测试书",
                author = "作者",
                filePath = "file/${bookFile.name}",
                format = BookFormat.TXT,
                fileMd5 = "md5_dedup_1",
                fileSize = bookFile.length()
            )
        )

        val transport = FakeWebDAVTransport()
        val coordinator = SyncCoordinator(
            dbHelper = dbHelper,
            storage = storage,
            transportFactory = { _, _ -> transport }
        )

        // testConnectionDetailed before DB exists -> databaseExists = false with exact full URL
        val beforeUpload: TestConnectionResult = coordinator.testConnectionDetailed(dupConfig)
        assertFalse(beforeUpload.databaseExists)
        assertEquals(
            "https://webdav.kitazawa.io/onedrive/Backup/LaPlace-Reader/database.db",
            beforeUpload.resolvedDatabaseUrl
        )

        val uploadOutcome = coordinator.sync(dupConfig, direction = SyncDirection.UPLOAD)
        assertEquals(SyncDirection.UPLOAD, uploadOutcome.directionExecuted)
        assertTrue(transport.files.containsKey("database.db"))
        assertTrue(transport.files.containsKey("data/file/dedup_book.txt"))
        assertFalse(transport.files.containsKey("LaPlace-Reader/database.db"))
        assertFalse(transport.files.containsKey("anx/database.db"))

        // testConnectionDetailed after DB exists -> databaseExists = true with exact full URL
        val afterUpload: TestConnectionResult = coordinator.testConnectionDetailed(emptyBaseConfig)
        assertTrue(afterUpload.databaseExists)
        assertEquals(
            "https://webdav.kitazawa.io/onedrive/Backup/LaPlace-Reader/database.db",
            afterUpload.resolvedDatabaseUrl
        )
    }

    @Test
    fun webdavClient_testConnectionThrowsNotFoundOn404Root() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val client = WebDAVClient(
                baseUrlString = server.url("/missing-root/").toString(),
                username = "alice",
                password = "secret"
            )
            server.enqueue(MockResponse().setResponseCode(404))
            try {
                client.testConnection()
                fail("根目录返回 HTTP 404 时 testConnection 必须抛出 WebDAVError.NotFound")
            } catch (e: WebDAVError.NotFound) {
                assertTrue(e.remotePath.contains("/missing-root/"))
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun syncCoordinator_atomicTmpDbUploadAndMove_andFallbackDirectPut() = runTest {
        val bookRepo = BookRepository(dbHelper)
        val localFile = File(storage.filesDirectory, "atomic_book.txt").apply {
            writeText("第一章 原子上传测试内容", StandardCharsets.UTF_8)
        }
        bookRepo.insert(
            Book(
                title = "原子测试书",
                author = "作者A",
                filePath = "file/${localFile.name}",
                format = BookFormat.TXT,
                fileMd5 = "aaa111",
                fileSize = localFile.length()
            )
        )

        // Part A: Atomic PUT to database.tmp.db -> MOVE to database.db
        val mockTransport = FakeWebDAVTransport()
        val coordinator = SyncCoordinator(
            dbHelper = dbHelper,
            storage = storage,
            transportFactory = { _, _ -> mockTransport }
        )
        val config = WebDAVConfig(
            url = "https://dav.example.com/dav",
            username = "u",
            enabled = true,
            remoteBasePath = "anx"
        )

        val outcome = coordinator.sync(config, direction = SyncDirection.UPLOAD)
        assertEquals(SyncDirection.UPLOAD, outcome.directionExecuted)
        assertEquals(1, outcome.uploadedFiles)
        assertEquals(SyncStatus.COMPLETED, coordinator.status.value)
        assertTrue(mockTransport.uploadedPaths.contains("anx/database.tmp.db"))
        assertTrue(mockTransport.moveCalls.contains("anx/database.tmp.db" to "anx/database.db"))
        assertTrue(mockTransport.files.containsKey("anx/database.db"))
        assertTrue(mockTransport.files.containsKey("anx/data/file/atomic_book.txt"))

        // Part B: When MOVE fails (e.g. 405), falls back to direct PUT to database.db without losing DB
        val fallbackTransport = FakeWebDAVTransport(failMove = true)
        val coordinatorFallback = SyncCoordinator(
            dbHelper = dbHelper,
            storage = storage,
            transportFactory = { _, _ -> fallbackTransport }
        )
        coordinatorFallback.sync(config, direction = SyncDirection.UPLOAD)
        assertTrue(fallbackTransport.uploadedPaths.contains("anx/database.tmp.db"))
        assertTrue(fallbackTransport.uploadedPaths.contains("anx/database.db"))
        assertTrue(fallbackTransport.files.containsKey("anx/database.db"))
    }

    @Test
    fun syncCoordinator_abortsWithoutPruningOnDatabaseDownloadFailure() = runTest {
        val bookRepo = BookRepository(dbHelper)
        val existingBookFile = File(storage.filesDirectory, "precious.txt").apply {
            writeText("宝贵的本地书籍内容", StandardCharsets.UTF_8)
        }
        val orphanLocalFile = File(storage.filesDirectory, "orphan_unreferenced.txt").apply {
            writeText("若数据库校验失败，此文件也绝不可被清理", StandardCharsets.UTF_8)
        }
        bookRepo.insert(
            Book(
                title = "本地书",
                filePath = "file/${existingBookFile.name}",
                format = BookFormat.TXT,
                fileSize = existingBookFile.length()
            )
        )

        val corruptTransport = FakeWebDAVTransport()
        // Corrupt remote database bytes (not a valid SQLite DB)
        corruptTransport.putRemote("anx/database.db", "NOT_A_SQLITE_DB".toByteArray())
        corruptTransport.putRemote("anx/data/file/remote_keep.epub", "remote-data".toByteArray())

        val coordinator = SyncCoordinator(
            dbHelper = dbHelper,
            storage = storage,
            transportFactory = { _, _ -> corruptTransport }
        )
        val config = WebDAVConfig(
            url = "https://dav.example.com/dav",
            username = "u",
            enabled = true,
            remoteBasePath = "anx"
        )

        try {
            coordinator.sync(config, direction = SyncDirection.DOWNLOAD, allowPruneOrphans = true)
            fail("损坏的云端数据库必须中止同步")
        } catch (_: SyncError.DatabaseDownloadFailed) {
            // expected
        }

        // CRITICAL: Zero local or remote files were pruned!
        assertTrue(existingBookFile.exists())
        assertTrue(orphanLocalFile.exists())
        assertTrue(corruptTransport.deletedPaths.isEmpty())
        assertTrue(corruptTransport.files.containsKey("anx/data/file/remote_keep.epub"))
    }

    @Test
    fun syncCoordinator_conflictDetection_mergeBoth_andCloudOnlyReleaseDownload() = runTest {
        // Prepare a second valid SQLite DB representing the remote device's updates
        val remoteTempDir = Files.createTempDirectory("laplace_remote_db").toFile()
        try {
            val remoteDbFile = File(remoteTempDir, "remote.db")
            val remoteHelper = LaPlaceDatabaseHelper(context, remoteDbFile.absolutePath)
            val remoteBookRepo = BookRepository(remoteHelper)
            val remoteNoteRepo = BookNoteRepository(remoteHelper)
            val remoteTimeRepo = ReadingTimeRepository(remoteHelper)
            val remoteTagRepo = BookTagRepository(remoteHelper)
            val remoteGroupRepo = BookGroupRepository(remoteHelper)

            val remoteGroup = remoteGroupRepo.insert("云端分组", parentId = 0L)
            val remoteOnlyBook = remoteBookRepo.insert(
                Book(
                    title = "云端独有书籍",
                    author = "远端作者",
                    filePath = "file/remote_only.txt",
                    format = BookFormat.TXT,
                    groupId = remoteGroup.id,
                    fileMd5 = "md5_remote_only",
                    fileSize = 128L
                )
            )
            remoteNoteRepo.insert(
                BookNote(
                    bookId = remoteOnlyBook.id,
                    content = "远端书摘",
                    location = "0:10-20",
                    chapter = "第一章",
                    type = NoteType.HIGHLIGHT
                )
            )
            remoteTimeRepo.recordForDateString(remoteOnlyBook.id, "2025-05-05", 900)
            val remoteTag = remoteTagRepo.upsertTag("云端标签", 0x33AA66)
            remoteTagRepo.addTagToBook(remoteTag.id, remoteOnlyBook.id)

            val remoteSnapshotFile = File(remoteTempDir, "remote_snapshot.db")
            remoteHelper.prepareConsistentSnapshot(remoteSnapshotFile)
            val remoteDbBytes = remoteSnapshotFile.readBytes()
            remoteHelper.close()

            // Prepare local DB with its own book
            val localBookRepo = BookRepository(dbHelper)
            val localFile = File(storage.filesDirectory, "local_only.txt").apply {
                writeText("本地独有正文", StandardCharsets.UTF_8)
            }
            val localBook = localBookRepo.insert(
                Book(
                    title = "本地独有书籍",
                    author = "本地作者",
                    filePath = "file/${localFile.name}",
                    format = BookFormat.TXT,
                    fileMd5 = "md5_local_only",
                    fileSize = localFile.length()
                )
            )

            // Make both local & remote modified AFTER lastSyncTime so BOTH triggers ConflictRequiresDecision
            val baseTime = dbHelper.latestModificationTime()
            val lastSyncTime = baseTime - 60_000L
            val remoteModTime = baseTime + 30_000L

            val transport = FakeWebDAVTransport()
            transport.putRemote("anx/database.db", remoteDbBytes, modifiedMillis = remoteModTime)
            transport.putRemote("anx/data/file/remote_only.txt", "云端正文内容".toByteArray(StandardCharsets.UTF_8))

            val coordinator = SyncCoordinator(
                dbHelper = dbHelper,
                storage = storage,
                initialLastSyncTimeMillis = lastSyncTime,
                transportFactory = { _, _ -> transport }
            )
            val config = WebDAVConfig(
                url = "https://dav.example.com/dav",
                username = "u",
                enabled = true,
                remoteBasePath = "anx"
            )

            // 1. Conflict is detected
            try {
                coordinator.sync(config, direction = SyncDirection.BOTH)
                fail("双方自上次同步后均有更新时必须触发冲突")
            } catch (_: SyncError.ConflictRequiresDecision) {
                assertEquals(SyncStatus.CONFLICT, coordinator.status.value)
            }

            // 2. CANCEL resets state to IDLE
            coordinator.resolveConflict(SyncConflictChoice.CANCEL, config)
            assertEquals(SyncStatus.IDLE, coordinator.status.value)

            // 3. MERGE_BOTH merges remote + local books, notes, tags, groups, reading times and uploads
            val mergeOutcome = coordinator.resolveConflict(SyncConflictChoice.MERGE_BOTH, config)
            assertTrue(mergeOutcome.mergedFromRemote)
            assertEquals(SyncStatus.COMPLETED, coordinator.status.value)

            val mergedBooks = localBookRepo.fetchAll()
            assertEquals(2, mergedBooks.size)
            val mergedRemoteBook = mergedBooks.first { it.fileMd5 == "md5_remote_only" }
            assertEquals(1, BookNoteRepository(dbHelper).fetchNotes(mergedRemoteBook.id).size)
            assertEquals(900, ReadingTimeRepository(dbHelper).totalSeconds(mergedRemoteBook.id))
            assertEquals(listOf("云端标签"), BookTagRepository(dbHelper).fetchTagsForBook(mergedRemoteBook.id).map { it.name })
            assertTrue(BookGroupRepository(dbHelper).fetchAll().any { it.name == "云端分组" })

            // 4. Cloud-only storage saving: check status -> releaseLocalBook -> downloadBookOnDemand
            val statusesBefore = coordinator.syncStatus(mergedBooks, config)
            assertEquals(BookSyncStatus.BOTH, statusesBefore[localBook.id])
            assertEquals(BookSyncStatus.REMOTE_ONLY, statusesBefore[mergedRemoteBook.id])

            coordinator.releaseLocalBook(localBook, config = config, verifyCloudCopy = true)
            assertFalse(localFile.exists())

            val statusesAfterRelease = coordinator.syncStatus(listOf(localBook), config)
            assertEquals(BookSyncStatus.REMOTE_ONLY, statusesAfterRelease[localBook.id])

            val restoredFile = coordinator.downloadBookOnDemand(localBook, config = config)
            assertTrue(restoredFile.exists())
            assertEquals("本地独有正文", restoredFile.readText(StandardCharsets.UTF_8))
        } finally {
            remoteTempDir.deleteRecursively()
        }
    }

    @Test
    fun syncCoordinator_fourQuadrants_twoDeviceLifecycle_clockSkew_andNoSqlitePollution() = runTest {
        val deviceARoot = Files.createTempDirectory("laplace_device_a").toFile()
        val deviceBRoot = Files.createTempDirectory("laplace_device_b").toFile()
        try {
            val storageA = AppStoragePaths(baseDirectory = deviceARoot).apply { ensureDirectoriesExist() }
            val storageB = AppStoragePaths(baseDirectory = deviceBRoot).apply { ensureDirectoriesExist() }
            val dbA = LaPlaceDatabaseHelper(context, storageA.databaseFile.absolutePath)
            val dbB = LaPlaceDatabaseHelper(context, storageB.databaseFile.absolutePath)

            val prefsStorageA = InMemoryKeyValueStorage()
            val prefsStorageB = InMemoryKeyValueStorage()
            val prefsA = AppPreferences(prefsStorageA)
            val prefsB = AppPreferences(prefsStorageB)
            val baselineA = AppPreferencesSyncBaselineStore(prefsA).also { it.attachTo(dbA) }
            val baselineB = AppPreferencesSyncBaselineStore(prefsB).also { it.attachTo(dbB) }

            // Simulate server clock +1 hour ahead of client clock!
            val serverClockOffsetMs = 3_600_000L
            val sharedCloud = FakeWebDAVTransport(clockOffsetMillis = serverClockOffsetMs)
            val config = WebDAVConfig(
                url = "https://dav.jianguoyun.com/dav/",
                username = "reader@example.com",
                enabled = true,
                remoteBasePath = "anx"
            )

            val syncA = SyncCoordinator(
                dbHelper = dbA,
                storage = storageA,
                baselineStore = baselineA,
                transportFactory = { _, _ -> sharedCloud }
            )
            val syncB = SyncCoordinator(
                dbHelper = dbB,
                storage = storageB,
                baselineStore = baselineB,
                transportFactory = { _, _ -> sharedCloud }
            )

            try {
                // 1. Device A adds a book & uploads to empty cloud (despite +1h server clock skew)
                val bookFileA = File(storageA.filesDirectory, "book_a.txt").apply {
                    writeText("设备 A 的第一本书", StandardCharsets.UTF_8)
                }
                val bookRepoA = BookRepository(dbA)
                val bookA = bookRepoA.insert(
                    Book(
                        title = "设备A书籍",
                        author = "作者A",
                        filePath = "file/${bookFileA.name}",
                        format = BookFormat.TXT,
                        fileMd5 = "md5_book_a",
                        fileSize = bookFileA.length()
                    )
                )
                assertEquals(1L, prefsA.sync.value.localDataRevision)

                val uploadA1 = syncA.sync(config, direction = SyncDirection.BOTH)
                assertEquals(SyncDirection.UPLOAD, uploadA1.directionExecuted)
                assertFalse(uploadA1.skippedDueToFreshness)
                assertEquals(1L, prefsA.sync.value.lastSyncedLocalRevision)
                assertNotNull(prefsA.sync.value.lastSyncedRemoteETag)
                assertNotNull(prefsA.sync.value.lastSyncedRemoteModifiedMillis)
                assertEquals(SyncCoordinator.buildServerKey(config), prefsA.sync.value.lastSyncedServerKey)
                // CRITICAL: Zero writes to SQLite tb_sync_state!
                assertTrue(SyncStateRepository(dbA).getAll().isEmpty())

                // 2. Quadrant 1 (!localChanged && !remoteChanged): Device A re-syncs -> SKIP (no ping-pong!)
                val skipA = syncA.sync(config, direction = SyncDirection.BOTH)
                assertNull(skipA.directionExecuted)
                assertTrue(skipA.skippedDueToFreshness)
                assertEquals(0, skipA.uploadedFiles)
                assertEquals(0, skipA.downloadedFiles)

                // 3. Device B (empty library, 0 books) syncs -> DOWNLOAD (even with +1h clock skew)
                sharedCloud.putRemote("anx/data/file/remote_orphan.epub", "keep-during-download".toByteArray())
                val downloadB1 = syncB.sync(config, direction = SyncDirection.BOTH, allowPruneOrphans = true)
                assertEquals(SyncDirection.DOWNLOAD, downloadB1.directionExecuted)
                assertEquals(1, BookRepository(dbB).countNonDeleted())
                // Safe orphan pruning: DOWNLOAD must NEVER delete remote files!
                assertEquals(0, downloadB1.prunedRemoteFiles)
                assertTrue(sharedCloud.files.containsKey("anx/data/file/remote_orphan.epub"))
                // atomicReplaceDatabase MUST NOT dirty localDataRevision
                assertEquals(0L, prefsB.sync.value.localDataRevision)
                assertEquals(0L, prefsB.sync.value.lastSyncedLocalRevision)

                // 4. Device B immediately re-syncs -> MUST SKIP (no ping-pong re-upload!)
                val skipB = syncB.sync(config, direction = SyncDirection.BOTH)
                assertNull(skipB.directionExecuted)
                assertTrue(skipB.skippedDueToFreshness)

                // 5. Non-business DB open / close / reopen / checkpoint / SyncState write does NOT bump localDataRevision!
                val revBeforeReopen = prefsB.sync.value.localDataRevision
                dbB.checkpointWal()
                SyncStateRepository(dbB).setValue("non_business_key", "v1")
                dbB.close()
                val reopenedDbB = LaPlaceDatabaseHelper(context, storageB.databaseFile.absolutePath)
                val reopenedPrefsB = AppPreferences(prefsStorageB)
                val reopenedBaselineB = AppPreferencesSyncBaselineStore(reopenedPrefsB).also { it.attachTo(reopenedDbB) }
                try {
                    assertEquals(1, BookRepository(reopenedDbB).countNonDeleted())
                    assertEquals(revBeforeReopen, reopenedPrefsB.sync.value.localDataRevision)

                    val reopenedSyncB = SyncCoordinator(
                        dbHelper = reopenedDbB,
                        storage = storageB,
                        baselineStore = reopenedBaselineB,
                        transportFactory = { _, _ -> sharedCloud }
                    )
                    // Still skips cleanly after restart!
                    val skipAfterRestart = reopenedSyncB.sync(config, direction = SyncDirection.BOTH)
                    assertNull(skipAfterRestart.directionExecuted)
                    assertTrue(skipAfterRestart.skippedDueToFreshness)

                    // 6. Quadrant 2 (!localChanged && remoteChanged): Device A edits -> uploads -> Device B pulls!
                    sharedCloud.advanceClockMillis(10_000L)
                    bookRepoA.updateReadingProgress(bookA.id, "2:120", 0.55)
                    val uploadA2 = syncA.sync(config, direction = SyncDirection.BOTH, allowPruneOrphans = true)
                    assertEquals(SyncDirection.UPLOAD, uploadA2.directionExecuted)
                    // Authoritative UPLOAD prunes remote orphan!
                    assertEquals(1, uploadA2.prunedRemoteFiles)
                    assertFalse(sharedCloud.files.containsKey("anx/data/file/remote_orphan.epub"))

                    val pullB = reopenedSyncB.sync(config, direction = SyncDirection.BOTH)
                    assertEquals(SyncDirection.DOWNLOAD, pullB.directionExecuted)
                    assertEquals(0.55, BookRepository(reopenedDbB).fetchAll().first().readingPercentage, 0.001)

                    // 7. Quadrant 3 (localChanged && !remoteChanged): Device B adds note -> uploads!
                    val bBookId = BookRepository(reopenedDbB).fetchAll().first().id
                    BookNoteRepository(reopenedDbB).insert(
                        BookNote(
                            bookId = bBookId,
                            content = "设备 B 的批注",
                            location = "2:120-140",
                            chapter = "第二章",
                            type = NoteType.HIGHLIGHT
                        )
                    )
                    val uploadB = reopenedSyncB.sync(config, direction = SyncDirection.BOTH)
                    assertEquals(SyncDirection.UPLOAD, uploadB.directionExecuted)

                    // Device A pulls Device B's note
                    val pullA = syncA.sync(config, direction = SyncDirection.BOTH)
                    assertEquals(SyncDirection.DOWNLOAD, pullA.directionExecuted)
                    assertEquals(1, BookNoteRepository(dbA).fetchAll().size)

                    // 8. Quadrant 4 (localChanged && remoteChanged) with -1h clock skew -> ConflictRequiresDecision!
                    sharedCloud.clockOffsetMillis = -3_600_000L
                    sharedCloud.advanceClockMillis(15_000L)
                    // A edits and uploads
                    BookNoteRepository(dbA).insert(
                        BookNote(
                            bookId = BookRepository(dbA).fetchAll().first().id,
                            content = "设备 A 并发批注",
                            location = "3:10-20",
                            chapter = "第三章",
                            type = NoteType.HIGHLIGHT
                        )
                    )
                    assertEquals(SyncDirection.UPLOAD, syncA.sync(config, direction = SyncDirection.BOTH).directionExecuted)

                    // B also edits locally without pulling first
                    BookNoteRepository(reopenedDbB).insert(
                        BookNote(
                            bookId = BookRepository(reopenedDbB).fetchAll().first().id,
                            content = "设备 B 并发批注",
                            location = "4:10-20",
                            chapter = "第四章",
                            type = NoteType.HIGHLIGHT
                        )
                    )
                    try {
                        reopenedSyncB.sync(config, direction = SyncDirection.BOTH)
                        fail("本地与云端均变更时必须抛出 ConflictRequiresDecision")
                    } catch (_: SyncError.ConflictRequiresDecision) {
                        assertEquals(SyncStatus.CONFLICT, reopenedSyncB.status.value)
                        assertNotNull(reopenedSyncB.pendingConflict.value)
                    }
                } finally {
                    reopenedDbB.close()
                }
            } finally {
                dbA.close()
                dbB.close()
            }
        } finally {
            deviceARoot.deleteRecursively()
            deviceBRoot.deleteRecursively()
        }
    }

    @Test
    fun syncCoordinator_firstBindConflict_serverSwitchConflict_mergeAiTables_andLegacyDbFallback() = runTest {
        val remoteTempDir = Files.createTempDirectory("laplace_first_bind_test").toFile()
        try {
            // Prepare remote DB containing a book + an AI conversation & messages
            val remoteDbFile = File(remoteTempDir, "remote_ai.db")
            val remoteHelper = LaPlaceDatabaseHelper(context, remoteDbFile.absolutePath)
            val remoteBook = BookRepository(remoteHelper).insert(
                Book(
                    title = "远端AI书",
                    author = "远端作者",
                    filePath = "file/remote_ai.txt",
                    format = BookFormat.TXT,
                    fileMd5 = "md5_remote_ai"
                )
            )
            val remoteAiRepo = AIConversationRepository(remoteHelper)
            remoteAiRepo.saveConversation(
                AIChatConversation(
                    id = "conv-remote-only",
                    title = "云端独立对话",
                    bookId = remoteBook.id,
                    providerId = "openai",
                    model = "gpt-4o",
                    createTime = 1_700_000_000_000L,
                    updateTime = 1_700_000_100_000L,
                    messages = listOf(
                        AIChatMessage(
                            id = "msg-r1",
                            conversationId = "conv-remote-only",
                            role = AIMessageRole.USER,
                            content = "远端提问"
                        ),
                        AIChatMessage(
                            id = "msg-r2",
                            conversationId = "conv-remote-only",
                            role = AIMessageRole.ASSISTANT,
                            content = "远端回答"
                        )
                    )
                )
            )
            remoteAiRepo.saveConversation(
                AIChatConversation(
                    id = "conv-shared",
                    title = "更新后的共享对话标题",
                    bookId = remoteBook.id,
                    providerId = "openai",
                    model = "gpt-4o",
                    createTime = 1_700_000_000_000L,
                    updateTime = 1_700_000_500_000L, // newer than local
                    messages = listOf(
                        AIChatMessage(
                            id = "msg-shared-1",
                            conversationId = "conv-shared",
                            role = AIMessageRole.USER,
                            content = "共同问题"
                        ),
                        AIChatMessage(
                            id = "msg-shared-remote-2",
                            conversationId = "conv-shared",
                            role = AIMessageRole.ASSISTANT,
                            content = "云端补充消息"
                        )
                    )
                )
            )
            val remoteSnap = File(remoteTempDir, "remote_ai_snap.db")
            remoteHelper.prepareConsistentSnapshot(remoteSnap)
            val remoteDbBytes = remoteSnap.readBytes()
            remoteHelper.close()

            // Local DB has its own book + AI conversation (NO baseline -> first bind!)
            val localBook = BookRepository(dbHelper).insert(
                Book(
                    title = "本地AI书",
                    author = "本地作者",
                    filePath = "file/local_ai.txt",
                    format = BookFormat.TXT,
                    fileMd5 = "md5_local_ai"
                )
            )
            AIConversationRepository(dbHelper).saveConversation(
                AIChatConversation(
                    id = "conv-shared",
                    title = "旧的本地标题",
                    bookId = localBook.id,
                    providerId = "openai",
                    model = "gpt-4o-mini",
                    createTime = 1_700_000_000_000L,
                    updateTime = 1_700_000_200_000L,
                    messages = listOf(
                        AIChatMessage(
                            id = "msg-shared-1",
                            conversationId = "conv-shared",
                            role = AIMessageRole.USER,
                            content = "共同问题"
                        ),
                        AIChatMessage(
                            id = "msg-shared-local-2",
                            conversationId = "conv-shared",
                            role = AIMessageRole.ASSISTANT,
                            content = "本地补充消息"
                        )
                    )
                )
            )

            val transport = FakeWebDAVTransport()
            transport.putRemote("anx/database.db", remoteDbBytes, modifiedMillis = 1_700_000_600_000L, etag = "etag-remote-1")

            val baselineStore = InMemorySyncBaselineStore().also { it.attachTo(dbHelper) }
            val coordinator = SyncCoordinator(
                dbHelper = dbHelper,
                storage = storage,
                baselineStore = baselineStore,
                transportFactory = { _, _ -> transport }
            )
            val config = WebDAVConfig(
                url = "https://dav.example.com/dav",
                username = "u",
                enabled = true,
                remoteBasePath = "anx"
            )

            // 1. First bind with both local & remote non-empty MUST throw ConflictRequiresDecision (NEVER blind overwrite!)
            try {
                coordinator.sync(config, direction = SyncDirection.BOTH)
                fail("首次关联且本地和云端均非空时必须提示冲突")
            } catch (_: SyncError.ConflictRequiresDecision) {
                assertEquals(SyncStatus.CONFLICT, coordinator.status.value)
            }

            // 2. MERGE_BOTH merges books + AI conversations + AI messages, and immediate re-sync skips cleanly!
            val mergeOutcome = coordinator.resolveConflict(SyncConflictChoice.MERGE_BOTH, config)
            assertTrue(mergeOutcome.mergedFromRemote)
            assertEquals(2, BookRepository(dbHelper).countNonDeleted())

            val mergedConvs = AIConversationRepository(dbHelper).fetchAll()
            assertEquals(2, mergedConvs.size)
            val mergedRemoteConv = mergedConvs.first { it.id == "conv-remote-only" }
            assertEquals(2, mergedRemoteConv.messages.size)
            val mergedRemoteBookId = BookRepository(dbHelper).fetchAll().first { it.fileMd5 == "md5_remote_ai" }.id
            assertEquals(mergedRemoteBookId, mergedRemoteConv.bookId)

            val mergedSharedConv = mergedConvs.first { it.id == "conv-shared" }
            assertEquals("更新后的共享对话标题", mergedSharedConv.title)
            assertEquals(3, mergedSharedConv.messages.size) // shared-1 + local-2 + remote-2

            // Immediate re-sync skips cleanly because mergeRemoteDatabaseIntoLocal did NOT dirty localDataRevision
            val afterMergeSync = coordinator.sync(config, direction = SyncDirection.BOTH)
            assertNull(afterMergeSync.directionExecuted)
            assertTrue(afterMergeSync.skippedDueToFreshness)

            // 3. Switching server key invalidates baseline -> triggers first-bind conflict on new server!
            val otherServerConfig = config.copy(remoteBasePath = "anx-other")
            transport.putRemote("anx-other/database.db", remoteDbBytes, modifiedMillis = 1_700_000_700_000L, etag = "etag-other")
            try {
                coordinator.sync(otherServerConfig, direction = SyncDirection.BOTH)
                fail("切换 WebDAV 目录/服务器后必须视为无基线并提示冲突")
            } catch (_: SyncError.ConflictRequiresDecision) {
                assertEquals(SyncStatus.CONFLICT, coordinator.status.value)
            }

            // 4. Legacy Anx fallback prefers <base>/database7.db over <base>/data/database7.db
            val emptyRoot = Files.createTempDirectory("laplace_legacy_probe").toFile()
            try {
                val emptyStorage = AppStoragePaths(baseDirectory = emptyRoot).apply { ensureDirectoriesExist() }
                val emptyDb = LaPlaceDatabaseHelper(context, emptyStorage.databaseFile.absolutePath)
                try {
                    val legacyTransport = FakeWebDAVTransport()
                    legacyTransport.putRemote("anx/database7.db", remoteDbBytes, modifiedMillis = 1_700_000_800_000L, etag = "etag-legacy-root")
                    val legacySync = SyncCoordinator(
                        dbHelper = emptyDb,
                        storage = emptyStorage,
                        transportFactory = { _, _ -> legacyTransport }
                    )
                    val legacyOut = legacySync.sync(config, direction = SyncDirection.BOTH)
                    assertEquals(SyncDirection.DOWNLOAD, legacyOut.directionExecuted)
                    assertEquals(1, BookRepository(emptyDb).countNonDeleted())
                    assertEquals("etag-legacy-root", legacySync.currentBaseline().lastSyncedRemoteETag)
                } finally {
                    emptyDb.close()
                }
            } finally {
                emptyRoot.deleteRecursively()
            }
        } finally {
            remoteTempDir.deleteRecursively()
        }
    }

    @Test
    fun syncCoordinator_downloadBookOnDemand_deduplicatesRemoteBase_andRedownloadsZeroByteFile() = runTest {
        val bookRepo = BookRepository(dbHelper)
        val fileName = "暴风城打工实录_1796698518722.epub"
        val book = bookRepo.insert(
            Book(
                title = "暴风城打工实录",
                author = "测试作者",
                filePath = "file/$fileName",
                format = BookFormat.EPUB,
                fileMd5 = "md5_stormwind_1",
                fileSize = 2048L
            )
        )

        // Config where config.url already ends with remoteBasePath ("LaPlace-Reader") -> effectiveRemoteBase == ""
        val dedupConfig = WebDAVConfig(
            url = "https://webdav.kitazawa.io/onedrive/Backup/LaPlace-Reader",
            username = "reader",
            enabled = true,
            remoteBasePath = "LaPlace-Reader"
        )
        assertEquals("", SyncCoordinator.effectiveRemoteBase(dedupConfig))
        assertEquals("data/file/$fileName", SyncCoordinator.resolveRelativePath(dedupConfig, "data/file/$fileName"))

        val transport = FakeWebDAVTransport()
        val expectedBytes = "PK\u0003\u0004synthetic-epub-payload-暴风城打工实录".toByteArray(StandardCharsets.UTF_8)
        transport.putRemote("data/file/$fileName", expectedBytes)

        val coordinator = SyncCoordinator(
            dbHelper = dbHelper,
            storage = storage,
            transportFactory = { _, _ -> transport }
        )

        // 1. Pre-create a 0-byte leftover local file -> must be treated as missing and re-downloaded!
        val localTarget = book.resolvedFile(storage)
        localTarget.parentFile?.mkdirs()
        assertTrue(localTarget.createNewFile())
        assertEquals(0L, localTarget.length())
        assertFalse(SyncCoordinator.isBookFilePresentLocally(book, storage))
        assertEquals(BookSyncStatus.REMOTE_ONLY, coordinator.syncStatus(listOf(book), dedupConfig)[book.id])

        val downloaded = coordinator.downloadBookOnDemand(book = book, config = dedupConfig)
        assertEquals(localTarget.absolutePath, downloaded.absolutePath)
        assertTrue(downloaded.exists() && downloaded.length() == expectedBytes.size.toLong())
        assertArrayEquals(expectedBytes, downloaded.readBytes())
        assertTrue(SyncCoordinator.isBookFilePresentLocally(book, storage))
        assertEquals(BookSyncStatus.BOTH, coordinator.syncStatus(listOf(book), dedupConfig)[book.id])

        // 2. Subsequent call returns existing non-empty local file without re-fetching remotely
        transport.files.remove("data/file/$fileName")
        val cached = coordinator.downloadBookOnDemand(book = book, config = dedupConfig)
        assertArrayEquals(expectedBytes, cached.readBytes())

        // 3. Remote 0-byte file must NOT leave a 0-byte local artifact and must throw BookFileUnavailableRemotely
        assertTrue(localTarget.delete())
        transport.putRemote("data/file/$fileName", ByteArray(0))
        try {
            coordinator.downloadBookOnDemand(book = book, config = dedupConfig)
            fail("0 字节远端文件下载必须失败并清理空文件")
        } catch (e: SyncError.BookFileUnavailableRemotely) {
            assertEquals(fileName, e.fileName)
        }
        assertFalse(localTarget.exists())

        // 4. Remote 404 throws BookFileUnavailableRemotely
        transport.files.remove("data/file/$fileName")
        try {
            coordinator.downloadBookOnDemand(book = book, config = dedupConfig)
            fail("远端缺失书籍文件必须抛出 BookFileUnavailableRemotely")
        } catch (e: SyncError.BookFileUnavailableRemotely) {
            assertEquals(fileName, e.fileName)
        }
    }

    @Test
    fun webdavClient_downloadFile_crossOrigin302PresignedUrl_stripsAuthorizationAndStreamsAtomically() = runTest {
        val primaryServer = MockWebServer()
        val cdnServer = MockWebServer()
        primaryServer.start()
        cdnServer.start()
        try {
            val fileName = "暴风城打工实录_1796698518722.epub"
            val book = BookRepository(dbHelper).insert(
                Book(
                    title = "暴风城打工实录",
                    author = "作者",
                    filePath = "file/$fileName",
                    format = BookFormat.EPUB,
                    fileSize = 150_000L
                )
            )

            // Build >128KB payload spanning multiple 64KB stream buffer reads
            val largePayload = ByteArray(150_000) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
            val encodedName = "%E6%9A%B4%E9%A3%8E%E5%9F%8E%E6%89%93%E5%B7%A5%E5%AE%9E%E5%BD%95_1796698518722.epub"
            val propfindXml = """
                <?xml version="1.0" encoding="utf-8"?>
                <D:multistatus xmlns:D="DAV:">
                  <D:response>
                    <D:href>/onedrive/Backup/LaPlace-Reader/data/file/$encodedName</D:href>
                    <D:propstat>
                      <D:prop>
                        <D:resourcetype/>
                        <D:getcontentlength>${largePayload.size}</D:getcontentlength>
                      </D:prop>
                      <D:status>HTTP/1.1 200 OK</D:status>
                    </D:propstat>
                  </D:response>
                </D:multistatus>
            """.trimIndent()

            val presignedQuery = "tempauth=eyJhbGciOiJSUzI1NiJ9.token%2Fpart%2B1&download=1"
            val cdnPresignedUrl = cdnServer.url("/personal/user/download.aspx").newBuilder()
                .encodedQuery(presignedQuery)
                .build()
                .toString()

            // 1. PROPFIND on AList primary server returns 207 Found
            primaryServer.enqueue(MockResponse().setResponseCode(207).setBody(propfindXml))
            // 2. GET on AList primary server returns 302 redirect to presigned cross-origin OneDrive CDN URL
            primaryServer.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .addHeader("Location", cdnPresignedUrl)
            )
            // 3. Cross-origin CDN serves the full payload
            cdnServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(okio.Buffer().write(largePayload))
            )

            val secretStore = InMemorySecretStore().apply {
                setString("sync.webdav.password", "top-secret-pass")
            }
            val config = WebDAVConfig(
                url = primaryServer.url("/onedrive/Backup/LaPlace-Reader").toString(),
                username = "kitazawa",
                enabled = true,
                remoteBasePath = "LaPlace-Reader"
            )
            val coordinator = SyncCoordinator(
                dbHelper = dbHelper,
                storage = storage,
                secretStore = secretStore
            )

            val downloaded = coordinator.downloadBookOnDemand(book = book, config = config)
            assertTrue(downloaded.exists() && downloaded.isFile)
            assertEquals(largePayload.size.toLong(), downloaded.length())
            assertArrayEquals(largePayload, downloaded.readBytes())

            // Zero leftover .part temp files in storage.filesDirectory
            val leftoverParts = storage.filesDirectory.listFiles { f -> f.name.endsWith(".part") }.orEmpty()
            assertTrue("下载完成后不应残留 .part 临时文件", leftoverParts.isEmpty())

            // Verify primary requests: PROPFIND then GET with Authorization & deduplicated URL
            val propReq = primaryServer.takeRequest()
            assertEquals("PROPFIND", propReq.method)
            assertEquals("/onedrive/Backup/LaPlace-Reader/data/file/$encodedName", propReq.path)
            assertNotNull(propReq.getHeader("Authorization"))

            val getReq = primaryServer.takeRequest()
            assertEquals("GET", getReq.method)
            assertEquals("/onedrive/Backup/LaPlace-Reader/data/file/$encodedName", getReq.path)
            assertNotNull(getReq.getHeader("Authorization"))

            // Verify cross-origin 302 CDN request: GET preserved, Authorization stripped, Host updated, query preserved
            val cdnReq = cdnServer.takeRequest()
            assertEquals("GET", cdnReq.method)
            assertNull("302 跨源重定向至 CDN 必须剥离 Authorization 头", cdnReq.getHeader("Authorization"))
            assertEquals("${cdnServer.hostName}:${cdnServer.port}", cdnReq.getHeader("Host"))
            assertEquals("/personal/user/download.aspx?$presignedQuery", cdnReq.path)
        } finally {
            primaryServer.shutdown()
            cdnServer.shutdown()
        }
    }

    // =========================================================================
    // 3. NotesExportImportService Tests
    // =========================================================================

    @Test
    fun notesExportImport_allFiveFormats_csvBomRfc4180_andJsonRoundTripDedup() = runTest {
        val bookRepo = BookRepository(dbHelper)
        val noteRepo = BookNoteRepository(dbHelper)
        val service = NotesExportImportService()

        val book = bookRepo.insert(
            Book(
                title = "三体",
                author = "刘慈欣",
                filePath = "file/santi.epub",
                format = BookFormat.EPUB,
                fileMd5 = "md5_santi_001",
                fileSize = 102400L
            )
        )

        val n1 = BookNote(
            bookId = book.id,
            content = "给岁月以文明，\"而不是\"给文明以岁月。\n第二行摘录",
            location = "1:10-40",
            chapter = "第一章 科学边界",
            type = NoteType.HIGHLIGHT,
            colorHex = "FFD54F",
            readerNote = "经典台词, 值得反复读",
            createTime = 1_700_000_000_000L,
            updateTime = 1_700_000_000_000L
        )
        val n2 = BookNote(
            bookId = book.id,
            content = "消灭人类暴政，世界属于三体。",
            location = "1:80-100",
            chapter = "第一章 科学边界",
            type = NoteType.UNDERLINE,
            colorHex = "81C784",
            readerNote = null,
            createTime = 1_700_000_100_000L,
            updateTime = 1_700_000_100_000L
        )
        val notes = listOf(n1, n2)

        // Markdown with mergeChapters = true emits "## 第一章 科学边界" only once
        val mdMerged = service.exportNotes(book, notes, NotesExportFormat.MARKDOWN, mergeChapters = true)
        assertEquals(1, Regex("## 第一章 科学边界").findAll(mdMerged.text).count())
        assertTrue(mdMerged.text.contains("> 给岁月以文明"))
        assertTrue(mdMerged.text.contains("> 第二行摘录"))
        assertTrue(mdMerged.suggestedFilename.endsWith(".md"))

        // Markdown with mergeChapters = false emits "## 第一章 科学边界" twice
        val mdUnmerged = service.exportNotes(book, notes, NotesExportFormat.MARKDOWN, mergeChapters = false)
        assertEquals(2, Regex("## 第一章 科学边界").findAll(mdUnmerged.text).count())

        // CSV starts with UTF-8 BOM [0xEF, 0xBB, 0xBF] and escapes quotes/commas/newlines per RFC 4180
        val csv = service.exportNotes(book, notes, NotesExportFormat.CSV)
        assertArrayEquals(NotesExportImportService.UTF8_BOM, csv.data.copyOfRange(0, 3))
        assertTrue(csv.text.contains("\"\"而不是\"\""))
        assertTrue(csv.text.contains("\"经典台词, 值得反复读\""))
        assertTrue(csv.text.contains("\r\n"))

        // TXT and COPY
        val txt = service.exportNotes(book, notes, NotesExportFormat.TXT, mergeChapters = true)
        assertTrue(txt.text.contains("[第一章 科学边界]"))
        assertTrue(txt.text.contains("  -> 经典台词, 值得反复读"))

        val copyOut = service.exportNotes(book, notes, NotesExportFormat.COPY)
        assertTrue(copyOut.text.contains("三体 — 刘慈欣"))
        assertTrue(copyOut.text.contains("想法：经典台词, 值得反复读"))

        // Library-wide export across multiple books
        val libCsv = service.exportLibraryNotes(listOf(book to notes), NotesExportFormat.CSV)
        assertArrayEquals(NotesExportImportService.UTF8_BOM, libCsv.data.copyOfRange(0, 3))
        assertEquals("laplace_library_notes.csv", libCsv.suggestedFilename)

        val libJson = service.exportLibraryNotes(listOf(book to notes), NotesExportFormat.JSON)
        assertTrue(libJson.text.contains("\"三体\""))

        // JSON export + exact MD5 import round-trip + timestamp dedup
        val jsonOut = service.exportNotes(book, notes, NotesExportFormat.JSON)
        val inspection = service.inspectNotesJson(jsonOut.data, book)
        assertEquals(NotesJSONMatchKind.EXACT_MD5, inspection.matchKind)
        assertEquals(2, inspection.noteCount)

        val firstImport = service.importNotesJson(jsonOut.data, book, noteRepo)
        assertEquals(2, firstImport.importedCount)
        assertEquals(0, firstImport.updatedCount)
        assertEquals(0, firstImport.skippedOlderCount)

        // Importing an older version of n1 should be skipped; newer version should update
        val olderJson = service.exportNotes(
            book,
            listOf(n1.copy(content = "过时内容", updateTime = n1.updateTime - 50_000L)),
            NotesExportFormat.JSON
        )
        val olderImport = service.importNotesJson(olderJson.data, book, noteRepo)
        assertEquals(1, olderImport.skippedOlderCount)
        assertEquals(0, olderImport.updatedCount)

        val newerJson = service.exportNotes(
            book,
            listOf(n1.copy(content = "最新修订摘录", updateTime = n1.updateTime + 50_000L)),
            NotesExportFormat.JSON
        )
        val newerImport = service.importNotesJson(newerJson.data, book, noteRepo)
        assertEquals(1, newerImport.updatedCount)
        assertTrue(noteRepo.fetchNotes(book.id).any { it.content == "最新修订摘录" })

        // Fuzzy match requires confirmation; mismatch is rejected
        val fuzzyBook = book.copy(fileMd5 = "different_md5")
        try {
            service.importNotesJson(jsonOut.data, fuzzyBook, noteRepo, allowFuzzyMatch = false)
            fail("模糊匹配未授权时必须抛出 FuzzyMatchRequiresConfirmation")
        } catch (_: NotesTransferError.FuzzyMatchRequiresConfirmation) {
            // expected
        }

        val unrelatedBook = book.copy(title = "其他书籍", author = "其他作者", fileMd5 = "other_md5")
        try {
            service.importNotesJson(jsonOut.data, unrelatedBook, noteRepo)
            fail("指纹不匹配时必须抛出 FingerprintMismatch")
        } catch (_: NotesTransferError.FingerprintMismatch) {
            // expected
        }
    }

    // =========================================================================
    // 4. BookImportService Tests
    // =========================================================================

    @Test
    fun bookImportService_streamingMd5_sanitizeStem_txtAndEpubImport_dedup_andSafUri() = runTest {
        val importService = BookImportService(dbHelper, storage)

        // 1. Streaming MD5 on multi-chunk (> 256 KB) file matches known MD5
        val smallFile = File(tempRoot, "md5_hello.txt").apply {
            writeBytes("hello".toByteArray(StandardCharsets.US_ASCII))
        }
        assertEquals("5d41402abc4b2a76b9719d911017c592", BookImportService.computeStreamingMD5(smallFile))

        val largeFile = File(tempRoot, "md5_large.bin").apply {
            writeBytes(ByteArray(300 * 1024) { (it % 251).toByte() })
        }
        val largeMd5 = BookImportService.computeStreamingMD5(largeFile)
        assertEquals(32, largeMd5.length)
        assertEquals(largeMd5, BookImportService.computeStreamingMD5Sync(largeFile))

        // 2. Filename sanitization strips WebDAV/Nutstore illegal characters & caps length
        assertEquals("三体_ 地球_往事", BookImportService.sanitizeFileStem("三体: 地球/往事*?<>|\"#%&!"))
        assertEquals("book", BookImportService.sanitizeFileStem("???///..."))
        assertTrue(BookImportService.sanitizeFileStem("a".repeat(100), maxLength = 20).length <= 20)

        // 3. Synthetic TXT import + MD5 dedup
        val txtSource = File(tempRoot, "雪国 - 川端康成.txt").apply {
            writeText("第一章 穿过县界长长的隧道\n\n穿过县界长长的隧道，便是雪国。", StandardCharsets.UTF_8)
        }
        val importedTxt = importService.importBook(txtSource, skipIfDuplicate = true)
        assertTrue(importedTxt.id > 0L)
        assertEquals(BookFormat.TXT, importedTxt.format)
        assertEquals("雪国", importedTxt.title)
        assertEquals("川端康成", importedTxt.author)
        assertNotNull(importedTxt.fileMd5)
        assertTrue(importedTxt.resolvedFile(storage).exists())

        // Re-importing same TXT triggers DuplicateBook
        try {
            importService.importBook(txtSource, skipIfDuplicate = true)
            fail("相同 MD5 书籍必须被去重跳过")
        } catch (_: BookImportError.DuplicateBook) {
            // expected
        }

        // 4. Synthetic EPUB import extracts metadata & PNG cover image
        val epubSource = createSyntheticEpub(
            File(tempRoot, "laplace_demo.epub"),
            title = "拉普拉斯之书",
            author = "拉普拉斯",
            chapterText = "量子与星辰的交汇在拉普拉斯之书中展开。"
        )
        val importedEpub = importService.importBook(epubSource, skipIfDuplicate = true)
        assertEquals("拉普拉斯之书", importedEpub.title)
        assertEquals("拉普拉斯", importedEpub.author)
        assertEquals(BookFormat.EPUB, importedEpub.format)
        assertTrue(importedEpub.coverPath.endsWith(".png"))
        assertTrue(importedEpub.resolvedCoverFile(storage)?.exists() == true)

        // 5. replaceBookFile updates MD5 & removes old file while preserving DB id
        val oldBookFile = importedTxt.resolvedFile(storage)
        val replacementTxt = File(tempRoot, "雪国_修订版.txt").apply {
            writeText("第一章 修订版正文\n\n夜空下一片白茫茫。", StandardCharsets.UTF_8)
        }
        val replaced = importService.replaceBookFile(importedTxt, replacementTxt)
        assertEquals(importedTxt.id, replaced.id)
        assertFalse(oldBookFile.exists())
        assertTrue(replaced.resolvedFile(storage).exists())
        assertEquals(BookImportService.computeStreamingMD5(replacementTxt), replaced.fileMd5)

        // 6. SAF Uri import via file:// Uri cleans up cache temp files
        val safTxt = File(tempRoot, "银河帝国.txt").apply {
            writeText("第一章 基地\n\n心理史学预言了帝国的兴衰。", StandardCharsets.UTF_8)
        }
        val safBook = importService.importBook(context, Uri.fromFile(safTxt))
        assertEquals("银河帝国", safBook.title)
        assertTrue(safBook.resolvedFile(storage).exists())

        // 7. recalculateMissingMD5s fills missing MD5s
        val bookRepo = BookRepository(dbHelper)
        bookRepo.update(safBook.copy(fileMd5 = null))
        val batchRes = importService.recalculateMissingMD5s(recalculateAll = false)
        assertEquals(1, batchRes.updatedCount)
        assertEquals(2, batchRes.skippedAlreadyHasMD5)
        assertEquals(0, batchRes.failedCount)
    }

    // =========================================================================
    // 5. LibraryBackupService Tests
    // =========================================================================

    @Test
    fun libraryBackupService_exportRestoreRoundTrip_secretsOptIn_andZipSlipRejection() = runTest {
        val secretStore = InMemorySecretStore().apply {
            setString("sync.webdav.password", "super-secret-password")
        }
        val prefs = AppPreferences(InMemoryKeyValueStorage()).apply {
            updateBookStyle { it.copy(fontSize = 22.0) }
        }
        val backupService = LibraryBackupService(dbHelper, storage, secretStore)

        // Seed library data
        val bookFile = File(storage.filesDirectory, "backup_book.txt").apply {
            writeText("备份书库正文内容", StandardCharsets.UTF_8)
        }
        val coverFile = File(storage.coversDirectory, "backup_cover.jpg").apply {
            writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()))
        }
        val bookRepo = BookRepository(dbHelper)
        val savedBook = bookRepo.insert(
            Book(
                title = "备份测试书",
                author = "备份作者",
                filePath = "file/${bookFile.name}",
                coverPath = "cover/${coverFile.name}",
                format = BookFormat.TXT,
                fileMd5 = "md5_backup_1"
            )
        )

        // 1. Export backup (secrets excluded by default!)
        val backupZip = File(tempRoot, "library_backup.zip")
        val exportResult = backupService.exportLibraryBackup(
            destinationFile = backupZip,
            preferencesSnapshot = prefs.exportBackupSnapshot(),
            includeSecretsOptIn = false,
            secretKeysToInclude = listOf("sync.webdav.password")
        )
        assertTrue(backupZip.exists())
        assertFalse(exportResult.manifest.includesSecrets)
        assertTrue(exportResult.archiveSizeBytes > 0L)

        ZipArchiveHelper.open(backupZip).use { zip ->
            assertTrue(zip.contains("databases/laplace.db"))
            assertTrue(zip.contains("file/backup_book.txt"))
            assertTrue(zip.contains("cover/backup_cover.jpg"))
            assertTrue(zip.contains("preferences.json"))
            assertTrue(zip.contains("manifest.json"))
            assertFalse("默认导出绝不可包含敏感凭据", zip.contains("secrets_opt_in.json"))
        }

        // 2. Wipe local data and restore into a fresh storage + DB
        val restoreRoot = Files.createTempDirectory("laplace_restore_test").toFile()
        try {
            val restoreStorage = AppStoragePaths(baseDirectory = restoreRoot).apply { ensureDirectoriesExist() }
            val restoreDb = LaPlaceDatabaseHelper(context, restoreStorage.databaseFile.absolutePath)
            val restoreSecrets = InMemorySecretStore()
            try {
                val restoreService = LibraryBackupService(restoreDb, restoreStorage, restoreSecrets)
                val importResult = restoreService.importLibraryBackup(backupZip)
                assertEquals(1, importResult.manifest?.version)
                assertNotNull(importResult.restoredPreferences)
                assertEquals(22.0, importResult.restoredPreferences!!.bookStyle.fontSize, 0.001)

                val restoredBooks = BookRepository(restoreDb).fetchAll()
                assertEquals(1, restoredBooks.size)
                assertEquals(savedBook.title, restoredBooks.first().title)
                assertTrue(File(restoreStorage.filesDirectory, "backup_book.txt").exists())
                assertTrue(File(restoreStorage.coversDirectory, "backup_cover.jpg").exists())
                assertNull(restoreSecrets.getString("sync.webdav.password"))

                // 3. SAF Uri export + opt-in secret round-trip
                val safZipFile = File(tempRoot, "saf_backup_with_secrets.zip")
                val optInExport = backupService.exportLibraryBackupToUri(
                    context = context,
                    destinationUri = Uri.fromFile(safZipFile),
                    preferencesSnapshot = prefs.exportBackupSnapshot(),
                    includeSecretsOptIn = true,
                    secretKeysToInclude = listOf("sync.webdav.password")
                )
                assertTrue(optInExport.manifest.includesSecrets)

                restoreService.importLibraryBackupFromUri(
                    context = context,
                    sourceUri = Uri.fromFile(safZipFile),
                    restoreOptInSecrets = true
                )
                assertEquals("super-secret-password", restoreSecrets.getString("sync.webdav.password"))
            } finally {
                restoreDb.close()
            }
        } finally {
            restoreRoot.deleteRecursively()
        }

        // 4. Zip-Slip rejection MUST throw UnsafeArchivePath without mutating anything
        val maliciousZip = File(tempRoot, "malicious_zip_slip.zip")
        ZipOutputStream(maliciousZip.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("../evil_escape.txt"))
            zos.write("pwned".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("databases/laplace.db"))
            zos.write("fake".toByteArray())
            zos.closeEntry()
        }
        try {
            backupService.importLibraryBackup(maliciousZip)
            fail("包含 ../ 路径穿越的 ZIP 备份必须被拒绝")
        } catch (e: LibraryBackupError.UnsafeArchivePath) {
            assertTrue(e.path.contains(".."))
        }
        assertFalse(File(tempRoot, "evil_escape.txt").exists())
        // Existing DB intact
        assertEquals(1, bookRepo.countNonDeleted())
    }

    // =========================================================================
    // 6. SearchEngineService Tests (External Engines + Unified Library Search)
    // =========================================================================

    @Test
    fun searchEngineService_customEngineValidation_urlBuilding_andUnifiedLibrarySearch() = runTest {
        val searchService = SearchEngineService()

        // 1. Validation checks
        try {
            searchService.validate("   ", "https://example.com/?q={query}")
            fail("空名称必须报错")
        } catch (_: SearchEngineError.EmptyName) {
            // expected
        }
        try {
            searchService.validate("无效模板", "https://example.com/search")
            fail("缺少 {query} 必须报错")
        } catch (_: SearchEngineError.InvalidURLTemplate) {
            // expected
        }
        try {
            searchService.validate("危险协议", "javascript:alert({query})")
            fail("非 http/https 协议必须报错")
        } catch (_: SearchEngineError.InvalidURLTemplate) {
            // expected
        }

        // 2. Add, update, build URL, delete custom engine & block deleting builtin
        val (created, listAfterAdd) = searchService.addCustomEngine(
            name = "维基百科",
            urlTemplate = "https://zh.wikipedia.org/wiki/Special:Search?search={query}",
            customEngines = emptyList()
        )
        assertEquals("维基百科", created.name)
        assertFalse(created.isBuiltin)
        assertEquals(SearchEngineConfig.builtins.size + 1, searchService.allEngines(listAfterAdd).size)

        val builtUrl = searchService.buildSearchUrl(
            query = "拉普拉斯 变换",
            engineId = created.id,
            customEngines = listAfterAdd
        )
        assertNotNull(builtUrl)
        assertTrue(builtUrl!!.startsWith("https://zh.wikipedia.org/wiki/Special:Search?search="))
        assertTrue(builtUrl.contains("%20"))

        val listAfterUpdate = searchService.updateCustomEngine(
            id = created.id,
            name = "中文维基",
            urlTemplate = "https://zh.wikipedia.org/w/index.php?search={query}",
            customEngines = listAfterAdd
        )
        assertEquals("中文维基", listAfterUpdate.first().name)

        try {
            searchService.deleteCustomEngine("bing", listAfterUpdate)
            fail("内置搜索引擎不可删除")
        } catch (_: SearchEngineError.CannotDeleteBuiltin) {
            // expected
        }
        assertTrue(searchService.deleteCustomEngine(created.id, listAfterUpdate).isEmpty())

        // 3. Unified global library search (metadata + tag + note + full-text inside local file)
        val bookRepo = BookRepository(dbHelper)
        val noteRepo = BookNoteRepository(dbHelper)
        val tagRepo = BookTagRepository(dbHelper)

        val bookFile = File(storage.filesDirectory, "physics_search.txt").apply {
            writeText(
                "第一章 决定论\n\n拉普拉斯妖是经典力学中著名的思想实验，探讨宇宙状态的可预测性。",
                StandardCharsets.UTF_8
            )
        }
        val book = bookRepo.insert(
            Book(
                title = "物理哲学导论",
                author = "张明",
                description = "关于拉普拉斯与经典物理学的思考",
                filePath = "file/${bookFile.name}",
                format = BookFormat.TXT,
                fileSize = bookFile.length()
            )
        )
        val tag = tagRepo.upsertTag("拉普拉斯专题", 0x5B5BD6)
        tagRepo.addTagToBook(tag.id, book.id)
        noteRepo.insert(
            BookNote(
                bookId = book.id,
                content = "拉普拉斯妖体现了机械决定论的顶峰。",
                location = "0:5-25",
                chapter = "第一章 决定论",
                type = NoteType.HIGHLIGHT
            )
        )

        val results = searchService.searchLibrary(
            query = "拉普拉斯",
            bookRepository = bookRepo,
            noteRepository = noteRepo,
            tagRepository = tagRepo,
            storage = storage,
            includeFullText = true
        )
        assertFalse(results.isEmpty)
        assertEquals(1, results.books.size)
        assertTrue(results.books.first().matchReason.contains("简介"))
        assertTrue(results.books.first().matchReason.contains("标签"))
        assertEquals(1, results.notes.size)
        assertEquals("物理哲学导论", results.notes.first().bookTitle)
        assertTrue(results.fullTextHits.isNotEmpty())
        assertTrue(results.fullTextHits.first().hit.snippet.contains("拉普拉斯"))

        // Single-book search API
        val singleHits = searchService.searchSingleBook(book, storage, "思想实验")
        assertEquals(1, singleHits.size)
        assertTrue(singleHits.first().snippet.contains("思想实验"))
    }

    // =========================================================================
    // Test Fixtures & Helpers
    // =========================================================================

    private fun createSyntheticEpub(
        destination: File,
        title: String,
        author: String,
        chapterText: String
    ): File {
        val pngBytes = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52
        )
        val writer = ZipArchiveWriter()
        writer.addStoredEntry("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
        writer.addDeflatedEntry(
            "META-INF/container.xml",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles>
                <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
              </rootfiles>
            </container>
            """.trimIndent().toByteArray(StandardCharsets.UTF_8)
        )
        writer.addDeflatedEntry(
            "OEBPS/content.opf",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <package version="3.0" xmlns="http://www.idpf.org/opf">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>$title</dc:title>
                <dc:creator>$author</dc:creator>
                <dc:language>zh</dc:language>
                <dc:description>单元测试合成 EPUB 书籍</dc:description>
              </metadata>
              <manifest>
                <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                <item id="cover" href="Images/cover.png" media-type="image/png" properties="cover-image"/>
                <item id="ch1" href="Text/ch1.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine>
                <itemref idref="ch1"/>
              </spine>
            </package>
            """.trimIndent().toByteArray(StandardCharsets.UTF_8)
        )
        writer.addDeflatedEntry(
            "OEBPS/nav.xhtml",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
              <body>
                <nav epub:type="toc">
                  <ol><li><a href="Text/ch1.xhtml">第一章</a></li></ol>
                </nav>
              </body>
            </html>
            """.trimIndent().toByteArray(StandardCharsets.UTF_8)
        )
        writer.addDeflatedEntry("OEBPS/Images/cover.png", pngBytes)
        writer.addDeflatedEntry(
            "OEBPS/Text/ch1.xhtml",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml">
              <body>
                <h1>第一章</h1>
                <p>$chapterText</p>
              </body>
            </html>
            """.trimIndent().toByteArray(StandardCharsets.UTF_8)
        )
        writer.writeToFile(destination)
        return destination
    }

    private class FakeWebDAVTransport(
        private val failMove: Boolean = false,
        var clockOffsetMillis: Long = 0L
    ) : WebDAVTransport {
        val files = linkedMapOf<String, ByteArray>()
        val modifiedTimes = linkedMapOf<String, Long>()
        val etags = linkedMapOf<String, String>()
        val directories = linkedSetOf<String>()
        val uploadedPaths = mutableListOf<String>()
        val moveCalls = mutableListOf<Pair<String, String>>()
        val deletedPaths = mutableListOf<String>()
        private var etagCounter = 0

        private fun serverNowMillis(): Long = System.currentTimeMillis() + clockOffsetMillis

        fun advanceClockMillis(deltaMillis: Long) {
            clockOffsetMillis += deltaMillis
        }

        fun putRemote(
            path: String,
            bytes: ByteArray,
            modifiedMillis: Long = serverNowMillis(),
            etag: String? = null
        ) {
            val norm = path.trim('/')
            files[norm] = bytes.copyOf()
            modifiedTimes[norm] = modifiedMillis
            etags[norm] = etag ?: "mock-${++etagCounter}-${bytes.size}"
        }

        override suspend fun testConnection() = Unit

        override suspend fun readProps(remotePath: String): WebDAVPropsLookupResult {
            val norm = remotePath.trim('/')
            val data = files[norm]
            if (data != null) {
                return WebDAVPropsLookupResult.Found(
                    WebDAVResource(
                        path = norm,
                        name = norm.substringAfterLast('/'),
                        isDirectory = false,
                        contentLength = data.size.toLong(),
                        lastModifiedEpochMillis = modifiedTimes[norm] ?: serverNowMillis(),
                        etag = etags[norm] ?: "mock-${data.size}"
                    )
                )
            }
            if (norm in directories) {
                return WebDAVPropsLookupResult.Found(
                    WebDAVResource(
                        path = norm,
                        name = norm.substringAfterLast('/'),
                        isDirectory = true,
                        contentLength = 0L,
                        lastModifiedEpochMillis = serverNowMillis(),
                        etag = null
                    )
                )
            }
            return WebDAVPropsLookupResult.NotFound
        }

        override suspend fun listDirectory(remotePath: String): List<WebDAVResource> {
            val prefix = remotePath.trim('/')
            val expectedPrefix = if (prefix.isEmpty()) "" else "$prefix/"
            return files.entries.mapNotNull { (path, data) ->
                if (!path.startsWith(expectedPrefix)) return@mapNotNull null
                val rest = path.removePrefix(expectedPrefix)
                if (rest.isEmpty() || rest.contains('/')) return@mapNotNull null
                WebDAVResource(
                    path = path,
                    name = rest,
                    isDirectory = false,
                    contentLength = data.size.toLong(),
                    lastModifiedEpochMillis = modifiedTimes[path],
                    etag = etags[path] ?: "mock-${data.size}"
                )
            }
        }

        override suspend fun createDirectory(remotePath: String, recursive: Boolean) {
            directories.add(remotePath.trim('/'))
        }

        override suspend fun downloadData(remotePath: String): ByteArray {
            val norm = remotePath.trim('/')
            return files[norm]?.copyOf() ?: throw WebDAVError.NotFound(remotePath)
        }

        override suspend fun downloadFile(remotePath: String, localFile: File) {
            val bytes = downloadData(remotePath)
            localFile.parentFile?.mkdirs()
            localFile.writeBytes(bytes)
        }

        override suspend fun uploadData(data: ByteArray, remotePath: String, contentType: String) {
            val norm = remotePath.trim('/')
            uploadedPaths.add(norm)
            files[norm] = data.copyOf()
            modifiedTimes[norm] = serverNowMillis()
            etags[norm] = "mock-${++etagCounter}-${data.size}"
        }

        override suspend fun uploadFile(localFile: File, remotePath: String, contentType: String) {
            uploadData(localFile.readBytes(), remotePath, contentType)
        }

        override suspend fun move(from: String, to: String, overwrite: Boolean) {
            val src = from.trim('/')
            val dst = to.trim('/')
            moveCalls.add(src to dst)
            if (failMove) {
                throw WebDAVError.HttpError(405, "Method Not Allowed")
            }
            val data = files.remove(src) ?: throw WebDAVError.NotFound(from)
            val mod = modifiedTimes.remove(src) ?: serverNowMillis()
            val etag = etags.remove(src) ?: "mock-${++etagCounter}-${data.size}"
            files[dst] = data
            modifiedTimes[dst] = mod
            etags[dst] = etag
        }

        override suspend fun delete(remotePath: String) {
            val norm = remotePath.trim('/')
            deletedPaths.add(norm)
            files.remove(norm)
            modifiedTimes.remove(norm)
            etags.remove(norm)
        }
    }
}
