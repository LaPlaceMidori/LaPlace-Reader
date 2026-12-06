package com.laplacereader.services.importexport

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.database.BookRepository
import com.laplacereader.core.database.LaPlaceDatabaseHelper
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookMetadata
import com.laplacereader.engine.model.BookEngineError
import com.laplacereader.engine.parser.BookEngineRouter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * 书籍导入预检候选项（含格式识别、大小、流式 MD5 与重复检测结果）。
 */
data class BookImportCandidate(
    val id: String = UUID.randomUUID().toString(),
    val sourceFile: File,
    val fileName: String,
    val format: BookFormat?,
    val fileSize: Long,
    val md5: String?,
    val existingDuplicate: Book? = null,
    val errorMessage: String? = null
) {
    val isSupported: Boolean
        get() = format != null && errorMessage == null

    val isDuplicate: Boolean
        get() = existingDuplicate != null
}

/**
 * 单本导入失败记录。
 */
data class BookImportFailure(
    val sourceName: String,
    val reason: String,
    val sourceFile: File? = null,
    val sourceUri: Uri? = null
)

/**
 * 批量书籍导入汇总报告。
 */
data class BookImportReport(
    val importedBooks: List<Book> = emptyList(),
    val skippedDuplicates: List<String> = emptyList(),
    val failures: List<BookImportFailure> = emptyList()
)

/**
 * 批量补算/重算书籍 MD5 结果统计。
 */
data class BatchMD5Result(
    val updatedCount: Int,
    val skippedAlreadyHasMD5: Int,
    val missingFileCount: Int,
    val failedCount: Int
)

/**
 * 书籍导入错误（纯简体中文用户提示）。
 */
sealed class BookImportError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class FileNotFound(val path: String) : BookImportError("未找到文件：$path")
    class UnsupportedFormat(val ext: String) : BookImportError("不支持的电子书格式：$ext")
    class DuplicateBook(val existingTitle: String) : BookImportError("该书籍已在书库中：《$existingTitle》。")
    class FailedToCopyFile(val detail: String, cause: Throwable? = null) :
        BookImportError("导入书籍文件失败：$detail", cause)
    class UnreadableUri(val uriString: String, cause: Throwable? = null) :
        BookImportError("无法读取所选文件内容：$uriString", cause)
}

/**
 * 原生书籍导入服务：
 * - 256 KB 分块流式 MD5 计算（零 OOM 风险）；
 * - WebDAV / 坚果云安全文件名清洗；
 * - 通过 [BookEngineRouter] 纯 Kotlin 原生提取元数据与封面（零 WebView）；
 * - 支持直接 [File] 导入及 Android SAF [Uri]（`ContentResolver`）流式导入；
 * - 数据库写入失败时自动回滚已复制的书籍与封面文件。
 */
class BookImportService(
    private val dbHelper: LaPlaceDatabaseHelper,
    private val storage: AppStoragePaths
) {
    private val bookRepository = BookRepository(dbHelper)

    // MARK: - 预检扫描

    /**
     * 扫描本地文件列表，检测格式、流式计算 MD5 并比对书库中是否已有重复书籍。
     */
    suspend fun inspectFiles(files: List<File>): List<BookImportCandidate> {
        val candidates = ArrayList<BookImportCandidate>(files.size)
        for (file in files) {
            currentCoroutineContext().ensureActive()
            val fileName = file.name
            if (!file.exists() || !file.isFile) {
                candidates.add(
                    BookImportCandidate(
                        sourceFile = file,
                        fileName = fileName,
                        format = null,
                        fileSize = 0L,
                        md5 = null,
                        errorMessage = "文件不存在。"
                    )
                )
                continue
            }

            val fileSize = file.length()
            val format = runCatching { BookEngineRouter.resolveFormat(file) }.getOrNull()
            if (format == null) {
                val extLabel = file.extension.ifBlank { fileName }
                candidates.add(
                    BookImportCandidate(
                        sourceFile = file,
                        fileName = fileName,
                        format = null,
                        fileSize = fileSize,
                        md5 = null,
                        errorMessage = "不支持的格式：.$extLabel"
                    )
                )
                continue
            }

            try {
                val md5 = computeStreamingMD5(file)
                val duplicate = bookRepository.fetchByMd5(md5, includeDeleted = false)
                candidates.add(
                    BookImportCandidate(
                        sourceFile = file,
                        fileName = fileName,
                        format = format,
                        fileSize = fileSize,
                        md5 = md5,
                        existingDuplicate = duplicate
                    )
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                candidates.add(
                    BookImportCandidate(
                        sourceFile = file,
                        fileName = fileName,
                        format = format,
                        fileSize = fileSize,
                        md5 = null,
                        errorMessage = t.message ?: "读取文件失败。"
                    )
                )
            }
        }
        return candidates
    }

    // MARK: - 直接 File 导入与替换

    /**
     * 导入单本本地书籍文件：解析元数据与封面、以安全文件名流式复制至 `storage.filesDirectory`，
     * 保存封面至 `storage.coversDirectory`，并写入 SQLite（失败自动回滚）。
     */
    suspend fun importBook(
        sourceFile: File,
        skipIfDuplicate: Boolean = true,
        targetGroupId: Long = 0L,
        originalDisplayName: String? = null
    ): Book {
        if (!sourceFile.exists() || !sourceFile.isFile) {
            throw BookImportError.FileNotFound(sourceFile.absolutePath)
        }
        storage.ensureDirectoriesExist()

        val format = try {
            BookEngineRouter.resolveFormat(sourceFile)
        } catch (e: BookEngineError.UnsupportedFormat) {
            throw BookImportError.UnsupportedFormat(e.formatOrExtension)
        }

        val md5 = computeStreamingMD5(sourceFile)
        if (skipIfDuplicate) {
            val existing = bookRepository.fetchByMd5(md5, includeDeleted = false)
            if (existing != null) {
                throw BookImportError.DuplicateBook(existing.title)
            }
        }

        val fileSize = sourceFile.length()
        val effectiveName = originalDisplayName?.trim()?.takeIf { it.isNotEmpty() } ?: sourceFile.name
        val fallbackTitle = stripBookExtension(effectiveName).ifBlank { "未命名书籍" }

        val metadata: BookMetadata = runCatching {
            BookEngineRouter.extractMetadata(sourceFile)
        }.getOrElse {
            BookMetadata(title = fallbackTitle, format = format)
        }

        val resolvedTitle = metadata.title.trim().ifEmpty { fallbackTitle }
        val resolvedAuthor = metadata.author.trim()
        val resolvedDescription = metadata.description.trim()

        val stem = sanitizeFileStem(resolvedTitle.ifEmpty { fallbackTitle })
        val ext = if (effectiveName.lowercase(Locale.ROOT).endsWith(".fb2.zip")) {
            "fb2.zip"
        } else {
            format.fileExtension
        }
        val uniqueSuffix = generateUniqueSuffix(storage.filesDirectory, stem, ext)
        val safeBookFilename = "${stem}_${uniqueSuffix}.$ext"
        val destinationFile = File(storage.filesDirectory, safeBookFilename)

        try {
            copyFileStreaming(sourceFile, destinationFile)
        } catch (ce: CancellationException) {
            runCatching { destinationFile.delete() }
            throw ce
        } catch (t: Throwable) {
            runCatching { destinationFile.delete() }
            throw BookImportError.FailedToCopyFile(t.message ?: t.javaClass.simpleName, t)
        }

        var coverRelativePath = ""
        var writtenCoverFile: File? = null
        val coverBytes = metadata.coverImageBytes
        if (coverBytes != null && coverBytes.isNotEmpty()) {
            val coverExt = detectImageExtension(coverBytes)
            val safeCoverFilename = "${stem}_${uniqueSuffix}.$coverExt"
            val coverFile = File(storage.coversDirectory, safeCoverFilename)
            val wroteCover = runCatching {
                writeBytesAtomically(coverFile, coverBytes)
                true
            }.getOrDefault(false)
            if (wroteCover) {
                coverRelativePath = "cover/$safeCoverFilename"
                writtenCoverFile = coverFile
            }
        }

        val now = System.currentTimeMillis()
        val newBook = Book(
            title = resolvedTitle,
            author = resolvedAuthor,
            description = resolvedDescription,
            filePath = "file/$safeBookFilename",
            coverPath = coverRelativePath,
            format = format,
            groupId = targetGroupId,
            fileMd5 = md5,
            fileSize = fileSize,
            isDeleted = false,
            createTime = now,
            updateTime = now
        )

        return try {
            bookRepository.insert(newBook)
        } catch (t: Throwable) {
            // 数据库插入失败时回滚已复制的文件，避免产生孤立文件
            runCatching { destinationFile.delete() }
            writtenCoverFile?.let { runCatching { it.delete() } }
            throw t
        }
    }

    /**
     * 顺序批量导入多个本地文件，附带实时进度回调。
     */
    suspend fun importBooks(
        files: List<File>,
        skipDuplicates: Boolean = true,
        targetGroupId: Long = 0L,
        onProgress: ((completed: Int, total: Int, currentName: String) -> Unit)? = null
    ): BookImportReport {
        val imported = mutableListOf<Book>()
        val skipped = mutableListOf<String>()
        val failures = mutableListOf<BookImportFailure>()

        files.forEachIndexed { idx, file ->
            currentCoroutineContext().ensureActive()
            onProgress?.invoke(idx, files.size, file.name)
            try {
                val book = importBook(
                    sourceFile = file,
                    skipIfDuplicate = skipDuplicates,
                    targetGroupId = targetGroupId
                )
                imported.add(book)
            } catch (_: BookImportError.DuplicateBook) {
                skipped.add(file.absolutePath)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                failures.add(
                    BookImportFailure(
                        sourceName = file.name,
                        reason = t.message ?: "导入失败",
                        sourceFile = file
                    )
                )
            }
        }
        onProgress?.invoke(files.size, files.size, "完成")
        return BookImportReport(
            importedBooks = imported,
            skippedDuplicates = skipped,
            failures = failures
        )
    }

    /**
     * 安全替换已有书籍的底层电子书文件（保留阅读进度、笔记、标签与数据库主键 ID），
     * 更新 MD5、大小与格式，并在成功后清理旧文件；若更新失败自动回滚新文件。
     */
    suspend fun replaceBookFile(
        book: Book,
        newSourceFile: File,
        originalDisplayName: String? = null
    ): Book {
        if (!newSourceFile.exists() || !newSourceFile.isFile) {
            throw BookImportError.FileNotFound(newSourceFile.absolutePath)
        }
        storage.ensureDirectoriesExist()

        val format = try {
            BookEngineRouter.resolveFormat(newSourceFile)
        } catch (e: BookEngineError.UnsupportedFormat) {
            throw BookImportError.UnsupportedFormat(e.formatOrExtension)
        }

        val md5 = computeStreamingMD5(newSourceFile)
        val fileSize = newSourceFile.length()
        val effectiveName = originalDisplayName?.trim()?.takeIf { it.isNotEmpty() } ?: newSourceFile.name

        val stem = sanitizeFileStem(book.title.ifBlank { stripBookExtension(effectiveName) })
        val ext = if (effectiveName.lowercase(Locale.ROOT).endsWith(".fb2.zip")) {
            "fb2.zip"
        } else {
            format.fileExtension
        }
        val uniqueSuffix = generateUniqueSuffix(storage.filesDirectory, stem, ext)
        val newFileName = "${stem}_${uniqueSuffix}.$ext"
        val newFile = File(storage.filesDirectory, newFileName)

        try {
            copyFileStreaming(newSourceFile, newFile)
        } catch (ce: CancellationException) {
            runCatching { newFile.delete() }
            throw ce
        } catch (t: Throwable) {
            runCatching { newFile.delete() }
            throw BookImportError.FailedToCopyFile(t.message ?: t.javaClass.simpleName, t)
        }

        val oldFile = book.resolvedFile(storage)
        val updated = book.copy(
            filePath = "file/$newFileName",
            format = format,
            fileMd5 = md5,
            fileSize = fileSize,
            updateTime = System.currentTimeMillis()
        )

        return try {
            bookRepository.update(updated)
            if (oldFile.absolutePath != newFile.absolutePath && oldFile.exists()) {
                runCatching { oldFile.delete() }
            }
            updated
        } catch (t: Throwable) {
            runCatching { newFile.delete() }
            throw t
        }
    }

    /**
     * 批量补算（或强制重算）书库中所有非删除书籍的 MD5 摘要与文件大小。
     */
    suspend fun recalculateMissingMD5s(
        recalculateAll: Boolean = false,
        onProgress: ((completed: Int, total: Int) -> Unit)? = null
    ): BatchMD5Result {
        val books = bookRepository.fetchAll(includeDeleted = false)
        var updated = 0
        var skipped = 0
        var missing = 0
        var failed = 0

        books.forEachIndexed { idx, book ->
            currentCoroutineContext().ensureActive()
            onProgress?.invoke(idx, books.size)

            if (!recalculateAll && !book.fileMd5.isNullOrBlank()) {
                skipped += 1
                return@forEachIndexed
            }

            val file = book.resolvedFile(storage)
            if (!file.exists() || !file.isFile) {
                missing += 1
                return@forEachIndexed
            }

            try {
                val md5 = computeStreamingMD5(file)
                val size = file.length()
                bookRepository.update(
                    book.copy(
                        fileMd5 = md5,
                        fileSize = size,
                        updateTime = System.currentTimeMillis()
                    )
                )
                updated += 1
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                failed += 1
            }
        }

        onProgress?.invoke(books.size, books.size)
        return BatchMD5Result(
            updatedCount = updated,
            skippedAlreadyHasMD5 = skipped,
            missingFileCount = missing,
            failedCount = failed
        )
    }

    // MARK: - Android SAF Uri 导入与替换（ContentResolver）

    /**
     * 通过 Android SAF `ContentResolver` 导入单本书籍：
     * 解析 `OpenableColumns.DISPLAY_NAME`，流式暂存至 `storage.cacheDirectory`，执行完整导入管线并在 `finally` 清理临时文件。
     */
    suspend fun importBook(
        context: Context,
        uri: Uri,
        skipIfDuplicate: Boolean = true,
        targetGroupId: Long = 0L
    ): Book {
        storage.ensureDirectoriesExist()
        val displayName = resolveDisplayName(context.contentResolver, uri)
        val tempDir = File(storage.cacheDirectory, "saf_import_${UUID.randomUUID()}")
        val tempFile = File(tempDir, safeTempFileName(displayName))
        try {
            streamUriToFile(context.contentResolver, uri, tempFile)
            return importBook(
                sourceFile = tempFile,
                skipIfDuplicate = skipIfDuplicate,
                targetGroupId = targetGroupId,
                originalDisplayName = displayName
            )
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    /**
     * 通过 Android SAF 批量导入多本书籍 URI，附带实时进度回调。
     */
    suspend fun importBooks(
        context: Context,
        uris: List<Uri>,
        skipDuplicates: Boolean = true,
        targetGroupId: Long = 0L,
        onProgress: ((completed: Int, total: Int, currentName: String) -> Unit)? = null
    ): BookImportReport {
        val imported = mutableListOf<Book>()
        val skipped = mutableListOf<String>()
        val failures = mutableListOf<BookImportFailure>()

        uris.forEachIndexed { idx, uri ->
            currentCoroutineContext().ensureActive()
            val displayName = resolveDisplayName(context.contentResolver, uri)
            onProgress?.invoke(idx, uris.size, displayName)
            try {
                val book = importBook(
                    context = context,
                    uri = uri,
                    skipIfDuplicate = skipDuplicates,
                    targetGroupId = targetGroupId
                )
                imported.add(book)
            } catch (_: BookImportError.DuplicateBook) {
                skipped.add(displayName)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                failures.add(
                    BookImportFailure(
                        sourceName = displayName,
                        reason = t.message ?: "导入失败",
                        sourceUri = uri
                    )
                )
            }
        }
        onProgress?.invoke(uris.size, uris.size, "完成")
        return BookImportReport(
            importedBooks = imported,
            skippedDuplicates = skipped,
            failures = failures
        )
    }

    /**
     * 通过 Android SAF URI 安全替换已有书籍文件，并在 `finally` 中清理临时缓存。
     */
    suspend fun replaceBookFile(
        context: Context,
        book: Book,
        newSourceUri: Uri
    ): Book {
        storage.ensureDirectoriesExist()
        val displayName = resolveDisplayName(context.contentResolver, newSourceUri)
        val tempDir = File(storage.cacheDirectory, "saf_replace_${UUID.randomUUID()}")
        val tempFile = File(tempDir, safeTempFileName(displayName))
        try {
            streamUriToFile(context.contentResolver, newSourceUri, tempFile)
            return replaceBookFile(
                book = book,
                newSourceFile = tempFile,
                originalDisplayName = displayName
            )
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    // MARK: - 内部文件流工具

    private suspend fun streamUriToFile(
        contentResolver: ContentResolver,
        uri: Uri,
        destinationFile: File
    ) = withContext(Dispatchers.IO) {
        destinationFile.parentFile?.mkdirs()
        try {
            val input = if (ContentResolver.SCHEME_FILE == uri.scheme && !uri.path.isNullOrEmpty()) {
                FileInputStream(File(uri.path!!))
            } else {
                contentResolver.openInputStream(uri)
                    ?: throw BookImportError.UnreadableUri(uri.toString())
            }
            input.use { stream ->
                FileOutputStream(destinationFile).use { output ->
                    val buffer = ByteArray(MD5_CHUNK_SIZE_BYTES)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = stream.read(buffer)
                        if (read < 0) break
                        if (read > 0) output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
        } catch (err: BookImportError) {
            throw err
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            throw BookImportError.UnreadableUri("${uri}（${t.message ?: t.javaClass.simpleName}）", t)
        }
    }

    private suspend fun copyFileStreaming(source: File, destination: File) = withContext(Dispatchers.IO) {
        destination.parentFile?.mkdirs()
        FileInputStream(source).use { input ->
            FileOutputStream(destination).use { output ->
                val buffer = ByteArray(MD5_CHUNK_SIZE_BYTES)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read > 0) output.write(buffer, 0, read)
                }
                output.flush()
            }
        }
    }

    private suspend fun writeBytesAtomically(destination: File, bytes: ByteArray) = withContext(Dispatchers.IO) {
        destination.parentFile?.mkdirs()
        val tempFile = File(destination.parentFile, ".${destination.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(tempFile).use { fos ->
                fos.write(bytes)
                fos.flush()
            }
            if (destination.exists()) {
                destination.delete()
            }
            if (!tempFile.renameTo(destination)) {
                tempFile.copyTo(destination, overwrite = true)
                tempFile.delete()
            }
        } catch (t: Throwable) {
            runCatching { tempFile.delete() }
            throw t
        }
    }

    private fun generateUniqueSuffix(directory: File, stem: String, ext: String): String {
        val baseStamp = System.currentTimeMillis()
        var candidate = baseStamp.toString()
        var counter = 1
        while (File(directory, "${stem}_${candidate}.$ext").exists()) {
            candidate = "${baseStamp}_${counter}"
            counter += 1
        }
        return candidate
    }

    private fun stripBookExtension(fileName: String): String {
        val lower = fileName.lowercase(Locale.ROOT)
        if (lower.endsWith(".fb2.zip")) {
            return fileName.dropLast(".fb2.zip".length)
        }
        val dot = fileName.lastIndexOf('.')
        return if (dot > 0) fileName.substring(0, dot) else fileName
    }

    private fun safeTempFileName(displayName: String): String {
        val sanitized = displayName
            .replace('/', '_')
            .replace('\\', '_')
            .replace('\u0000', '_')
            .trim()
        return if (sanitized.isEmpty() || sanitized == "." || sanitized == "..") {
            "imported_${UUID.randomUUID()}.bin"
        } else {
            sanitized
        }
    }

    companion object {
        const val MD5_CHUNK_SIZE_BYTES = 256 * 1024 // 256 KB 流式分块

        private const val FORBIDDEN_STEM_CHARS = "<>:\"/\\|?*#%&@\$^+={}[]~;!"
        private val MULTIPLE_UNDERSCORES_REGEX = Regex("_+")

        /**
         * 使用 256 KB 流式分块在后台计算文件的小写十六进制 MD5（绝不将大文件一次读入内存）。
         */
        suspend fun computeStreamingMD5(file: File): String = withContext(Dispatchers.IO) {
            if (!file.exists() || !file.isFile) {
                throw BookImportError.FileNotFound(file.absolutePath)
            }
            val digest = MessageDigest.getInstance("MD5")
            val buffer = ByteArray(MD5_CHUNK_SIZE_BYTES)
            FileInputStream(file).use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read > 0) {
                        digest.update(buffer, 0, read)
                    }
                }
            }
            formatHexDigest(digest.digest())
        }

        /**
         * 同步版 256 KB 分块流式 MD5 计算。
         */
        fun computeStreamingMD5Sync(file: File): String {
            if (!file.exists() || !file.isFile) {
                throw BookImportError.FileNotFound(file.absolutePath)
            }
            val digest = MessageDigest.getInstance("MD5")
            val buffer = ByteArray(MD5_CHUNK_SIZE_BYTES)
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read > 0) {
                        digest.update(buffer, 0, read)
                    }
                }
            }
            return formatHexDigest(digest.digest())
        }

        /**
         * 清洗文件名主干：移除 `<>:"/\|?*#%&@$^+={}[]~;!` 与控制字符，合并连续下划线并安全截断，
         * 确保书籍文件在 Android、macOS 与各类 WebDAV（含坚果云）服务器上正常同步。
         */
        fun sanitizeFileStem(raw: String, maxLength: Int = 40): String {
            val sb = StringBuilder(raw.length)
            for (ch in raw) {
                if (ch in FORBIDDEN_STEM_CHARS || ch.isISOControl() || ch == '\n' || ch == '\r') {
                    sb.append('_')
                } else {
                    sb.append(ch)
                }
            }
            var cleaned = MULTIPLE_UNDERSCORES_REGEX.replace(sb.toString(), "_")
                .trim { it == ' ' || it == '.' || it == '_' }
            if (cleaned.isEmpty()) {
                cleaned = "book"
            }
            val safeMax = maxLength.coerceAtLeast(1)
            if (cleaned.length > safeMax) {
                cleaned = cleaned.take(safeMax).trim { it == ' ' || it == '.' || it == '_' }
            }
            return cleaned.ifEmpty { "book" }
        }

        /**
         * 从 Android SAF [Uri] 解析原始展示文件名（优先查询 `OpenableColumns.DISPLAY_NAME`）。
         */
        fun resolveDisplayName(contentResolver: ContentResolver, uri: Uri): String {
            if (ContentResolver.SCHEME_CONTENT == uri.scheme) {
                runCatching {
                    contentResolver.query(
                        uri,
                        arrayOf(OpenableColumns.DISPLAY_NAME),
                        null,
                        null,
                        null
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0 && !cursor.isNull(idx)) {
                                val name = cursor.getString(idx)?.trim()
                                if (!name.isNullOrEmpty()) return name
                            }
                        }
                    }
                }
            }
            val segment = uri.lastPathSegment
                ?.substringAfterLast('/')
                ?.substringAfterLast(':')
                ?.trim()
            return if (!segment.isNullOrEmpty()) segment else "book_${System.currentTimeMillis()}"
        }

        internal fun detectImageExtension(bytes: ByteArray): String {
            if (bytes.size < 12) return "jpg"
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) return "png"
            if (b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 &&
                (bytes[8].toInt() and 0xFF) == 0x57 &&
                (bytes[9].toInt() and 0xFF) == 0x45 &&
                (bytes[10].toInt() and 0xFF) == 0x42 &&
                (bytes[11].toInt() and 0xFF) == 0x50
            ) {
                return "webp"
            }
            if (b0 == 0x47 && b1 == 0x49 && b2 == 0x46) return "gif"
            return "jpg"
        }

        private fun formatHexDigest(bytes: ByteArray): String {
            val hexChars = "0123456789abcdef"
            val result = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                result[i * 2] = hexChars[v ushr 4]
                result[i * 2 + 1] = hexChars[v and 0x0F]
            }
            return String(result)
        }
    }
}
