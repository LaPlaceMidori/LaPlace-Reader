package com.laplacereader.services.importexport

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.config.PreferencesBackupSnapshot
import com.laplacereader.core.database.LaPlaceDatabaseHelper
import com.laplacereader.core.security.InMemorySecretStore
import com.laplacereader.core.security.SecretStore
import com.laplacereader.engine.zip.ZipArchiveHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * 书库完整备份清单（保存于 ZIP 内的 `manifest.json`）。
 */
@Serializable
data class LibraryBackupManifest(
    val version: Int = 1,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val appName: String = "LaPlace Reader",
    val includesSecrets: Boolean = false,
    val fileCount: Int
)

/**
 * 书库备份导出结果。
 */
data class LibraryBackupExportResult(
    val archiveFile: File,
    val manifest: LibraryBackupManifest,
    val archiveSizeBytes: Long
)

/**
 * 书库备份恢复结果。
 */
data class LibraryBackupImportResult(
    val manifest: LibraryBackupManifest?,
    val restoredFilesCount: Int,
    val restoredPreferences: PreferencesBackupSnapshot?
)

/**
 * 书库备份与恢复错误（纯简体中文用户提示）。
 */
sealed class LibraryBackupError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    data object MissingDatabaseInArchive :
        LibraryBackupError("备份 ZIP 压缩包中未包含有效的 LaPlace 阅读数据库。")

    class UnsafeArchivePath(val path: String) :
        LibraryBackupError("检测到不安全的路径穿越条目，已拒绝该备份压缩包：$path")

    class InvalidArchive(val detail: String, cause: Throwable? = null) :
        LibraryBackupError("无效的书库备份压缩包：$detail", cause)

    class IoError(val detail: String, cause: Throwable? = null) :
        LibraryBackupError("书库备份读写失败：$detail", cause)
}

/**
 * 全书库流式 ZIP 备份与安全原子恢复服务：
 * 1. 通过 [LaPlaceDatabaseHelper.prepareConsistentSnapshot] 写入单一 `databases/laplace.db` 快照（绝不重复打包或包含脏 `-wal`/`-shm` 文件）；
 * 2. 流式写入 `file/`、`cover/`、`font/`、`bgimg/`、`preferences.json`、`manifest.json`，零大内存占用；
 * 3. 默认严格排除所有敏感凭据（API Key、WebDAV 密码），仅在用户显式勾选 `includeSecretsOptIn = true` 时导出；
 * 4. 恢复前强制扫描全部 ZIP 条目拦截 Zip-Slip 路径穿越，并先校验 SQLite 完整性后再执行原子数据库替换。
 */
class LibraryBackupService(
    private val dbHelper: LaPlaceDatabaseHelper,
    private val storage: AppStoragePaths,
    private val secretStore: SecretStore = InMemorySecretStore()
) {

    /**
     * 将完整书库流式导出为 ZIP 备份文件。
     */
    suspend fun exportLibraryBackup(
        destinationFile: File,
        preferencesSnapshot: PreferencesBackupSnapshot? = null,
        includeSecretsOptIn: Boolean = false,
        secretKeysToInclude: List<String> = emptyList()
    ): LibraryBackupExportResult {
        storage.ensureDirectoriesExist()
        val tempSnapshot = File(storage.cacheDirectory, "backup_snapshot_${UUID.randomUUID()}.db")
        val parentDir = destinationFile.parentFile ?: storage.backupsDirectory
        if (!parentDir.exists()) parentDir.mkdirs()
        val tempArchive = File(parentDir, ".${destinationFile.name}.${UUID.randomUUID()}.tmp")

        try {
            // 1. 生成一致性单文件 SQLite 快照
            dbHelper.prepareConsistentSnapshot(tempSnapshot)

            val manifest = withContext(Dispatchers.IO) {
                var entryCount = 0
                FileOutputStream(tempArchive).use { fos ->
                    BufferedOutputStream(fos, STREAM_BUFFER_BYTES).use { bos ->
                        ZipOutputStream(bos).use { zos ->
                            // 写入数据库快照
                            streamFileToZip(zos, "databases/laplace.db", tempSnapshot, stored = false)
                            entryCount += 1

                            // 2. 流式打包媒体目录（跳过隐藏文件、日志与缓存）
                            val directoryMappings = listOf(
                                "file" to storage.filesDirectory,
                                "cover" to storage.coversDirectory,
                                "font" to storage.fontsDirectory,
                                "bgimg" to storage.backgroundsDirectory
                            )
                            for ((prefix, dir) in directoryMappings) {
                                if (!dir.exists() || !dir.isDirectory) continue
                                val items = dir.listFiles()
                                    ?.filter { it.isFile && !it.name.startsWith(".") }
                                    ?.sortedBy { it.name }
                                    .orEmpty()
                                for (item in items) {
                                    currentCoroutineContext().ensureActive()
                                    val archivePath = "$prefix/${item.name}"
                                    val ext = item.extension.lowercase(Locale.ROOT)
                                    val useStored = ext in PRECOMPRESSED_EXTENSIONS
                                    streamFileToZip(zos, archivePath, item, stored = useStored)
                                    entryCount += 1
                                }
                            }

                            // 3. 非敏感偏好设置快照
                            if (preferencesSnapshot != null) {
                                val prefBytes = backupJson.encodeToString(preferencesSnapshot)
                                    .toByteArray(StandardCharsets.UTF_8)
                                writeBytesToZip(zos, "preferences.json", prefBytes)
                                entryCount += 1
                            }

                            // 4. 仅在用户显式确认时导出凭据（默认关闭！）
                            var actuallyIncludedSecrets = false
                            if (includeSecretsOptIn && secretKeysToInclude.isNotEmpty()) {
                                val exportedSecrets = LinkedHashMap<String, String>()
                                for (key in secretKeysToInclude.sorted()) {
                                    val value = runCatching { secretStore.getString(key) }.getOrNull()
                                    if (!value.isNullOrEmpty()) {
                                        exportedSecrets[key] = value
                                    }
                                }
                                if (exportedSecrets.isNotEmpty()) {
                                    val secretBytes = backupJson.encodeToString<Map<String, String>>(exportedSecrets)
                                        .toByteArray(StandardCharsets.UTF_8)
                                    writeBytesToZip(zos, "secrets_opt_in.json", secretBytes)
                                    entryCount += 1
                                    actuallyIncludedSecrets = true
                                }
                            }

                            // 5. 写入 manifest.json
                            val builtManifest = LibraryBackupManifest(
                                version = 1,
                                createdAtMillis = System.currentTimeMillis(),
                                appName = "LaPlace Reader",
                                includesSecrets = actuallyIncludedSecrets,
                                fileCount = entryCount
                            )
                            val manifestBytes = backupJson.encodeToString(builtManifest)
                                .toByteArray(StandardCharsets.UTF_8)
                            writeBytesToZip(zos, "manifest.json", manifestBytes)
                            zos.flush()
                            builtManifest
                        }
                    }
                }
            }

            withContext(Dispatchers.IO) {
                if (destinationFile.exists() && !destinationFile.delete()) {
                    tempArchive.copyTo(destinationFile, overwrite = true)
                    tempArchive.delete()
                } else if (!tempArchive.renameTo(destinationFile)) {
                    tempArchive.copyTo(destinationFile, overwrite = true)
                    tempArchive.delete()
                }
            }

            return LibraryBackupExportResult(
                archiveFile = destinationFile,
                manifest = manifest,
                archiveSizeBytes = destinationFile.length()
            )
        } catch (ce: CancellationException) {
            runCatching { tempArchive.delete() }
            throw ce
        } catch (err: LibraryBackupError) {
            runCatching { tempArchive.delete() }
            throw err
        } catch (t: Throwable) {
            runCatching { tempArchive.delete() }
            throw LibraryBackupError.IoError(t.message ?: t.javaClass.simpleName, t)
        } finally {
            runCatching { tempSnapshot.delete() }
        }
    }

    /**
     * 安全原子恢复书库 ZIP 备份：
     * - 先逐一扫描全部原始条目严格拦截 Zip-Slip 路径穿越；
     * - 提取数据库至暂存区并通过 [LaPlaceDatabaseHelper.integrityCheck] 后，再原子替换活动数据库（自动备份原库）；
     * - 恢复书籍、封面、字体、背景图片以及偏好设置快照。
     */
    suspend fun importLibraryBackup(
        archiveFile: File,
        restoreOptInSecrets: Boolean = false
    ): LibraryBackupImportResult {
        if (!archiveFile.exists() || !archiveFile.isFile) {
            throw LibraryBackupError.InvalidArchive("备份文件不存在：${archiveFile.absolutePath}")
        }
        storage.ensureDirectoriesExist()

        // 1. 严格扫描原始 ZIP 目录项，发现任何路径穿越条目立即拒绝，绝不静默跳过
        withContext(Dispatchers.IO) {
            validateAllRawZipEntryPaths(archiveFile)
        }

        val archive = try {
            withContext(Dispatchers.IO) { ZipArchiveHelper.open(archiveFile) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            throw LibraryBackupError.InvalidArchive(t.message ?: t.javaClass.simpleName, t)
        }

        val stagingDbFile = File(storage.cacheDirectory, "restore_staging_${UUID.randomUUID()}.db")
        try {
            archive.use { zip ->
                val dbEntryPath = when {
                    zip.contains("databases/laplace.db") -> "databases/laplace.db"
                    else -> zip.entries
                        .firstOrNull { !it.isDirectory && it.normalizedPath.lowercase(Locale.ROOT).endsWith(".db") }
                        ?.path
                } ?: throw LibraryBackupError.MissingDatabaseInArchive

                withContext(Dispatchers.IO) {
                    val dbBytes = zip.readEntryOrThrow(dbEntryPath)
                    writeBytesAtomically(stagingDbFile, dbBytes)
                    LaPlaceDatabaseHelper.integrityCheck(stagingDbFile)
                }

                // 在校验完全通过后，原子替换活动数据库（自动备份当前库）
                dbHelper.atomicReplaceDatabase(
                    verifiedFile = stagingDbFile,
                    backupDirectory = storage.backupsDirectory
                )

                var restoredCount = 1
                val manifest: LibraryBackupManifest? = zip.readTextEntry("manifest.json")?.let { raw ->
                    runCatching { backupJson.decodeFromString<LibraryBackupManifest>(raw) }.getOrNull()
                }
                val prefsSnapshot: PreferencesBackupSnapshot? = zip.readTextEntry("preferences.json")?.let { raw ->
                    runCatching { backupJson.decodeFromString<PreferencesBackupSnapshot>(raw) }.getOrNull()
                }

                val targetDirs = mapOf(
                    "file" to storage.filesDirectory,
                    "cover" to storage.coversDirectory,
                    "font" to storage.fontsDirectory,
                    "bgimg" to storage.backgroundsDirectory
                )

                withContext(Dispatchers.IO) {
                    for (meta in zip.entries) {
                        currentCoroutineContext().ensureActive()
                        if (meta.isDirectory) continue
                        val normalized = meta.normalizedPath
                        val slashIdx = normalized.indexOf('/')
                        if (slashIdx <= 0 || slashIdx >= normalized.lastIndex) continue
                        val prefix = normalized.substring(0, slashIdx)
                        val targetDir = targetDirs[prefix] ?: continue
                        val relativeLeaf = normalized.substring(slashIdx + 1)
                        val fileName = File(relativeLeaf).name
                        if (fileName.isEmpty() || fileName == "." || fileName == "..") continue

                        if (!targetDir.exists()) targetDir.mkdirs()
                        val safeDest = ZipArchiveHelper.safeTargetFile(targetDir, fileName)
                            ?: throw LibraryBackupError.UnsafeArchivePath(meta.path)
                        val bytes = zip.readEntryOrThrow(meta.path)
                        writeBytesAtomically(safeDest, bytes)
                        restoredCount += 1
                    }

                    if (restoreOptInSecrets) {
                        val rawSecrets = zip.readTextEntry("secrets_opt_in.json")
                        if (!rawSecrets.isNullOrBlank()) {
                            val secretMap = runCatching {
                                backupJson.decodeFromString<Map<String, String>>(rawSecrets)
                            }.getOrNull()
                            secretMap?.forEach { (k, v) ->
                                if (k.isNotBlank() && v.isNotEmpty()) {
                                    runCatching { secretStore.setString(k, v) }
                                }
                            }
                        }
                    }
                }

                return LibraryBackupImportResult(
                    manifest = manifest,
                    restoredFilesCount = restoredCount,
                    restoredPreferences = prefsSnapshot
                )
            }
        } finally {
            runCatching { stagingDbFile.delete() }
        }
    }

    // MARK: - Android SAF Uri 备份与恢复封装

    /**
     * 将完整书库备份导出到 Android SAF [destinationUri]。
     */
    suspend fun exportLibraryBackupToUri(
        context: Context,
        destinationUri: Uri,
        preferencesSnapshot: PreferencesBackupSnapshot? = null,
        includeSecretsOptIn: Boolean = false,
        secretKeysToInclude: List<String> = emptyList()
    ): LibraryBackupExportResult {
        storage.ensureDirectoriesExist()
        val tempZip = File(storage.cacheDirectory, "saf_backup_export_${UUID.randomUUID()}.zip")
        try {
            val exportResult = exportLibraryBackup(
                destinationFile = tempZip,
                preferencesSnapshot = preferencesSnapshot,
                includeSecretsOptIn = includeSecretsOptIn,
                secretKeysToInclude = secretKeysToInclude
            )
            withContext(Dispatchers.IO) {
                val outStream = if (ContentResolver.SCHEME_FILE == destinationUri.scheme && !destinationUri.path.isNullOrEmpty()) {
                    val outFile = File(destinationUri.path!!)
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile)
                } else {
                    context.contentResolver.openOutputStream(destinationUri)
                        ?: throw LibraryBackupError.IoError("无法打开目标写入地址：$destinationUri")
                }
                outStream.use { output ->
                    FileInputStream(tempZip).use { input ->
                        val buffer = ByteArray(STREAM_BUFFER_BYTES)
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
            return exportResult
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: LibraryBackupError) {
            throw err
        } catch (t: Throwable) {
            throw LibraryBackupError.IoError(t.message ?: t.javaClass.simpleName, t)
        } finally {
            runCatching { tempZip.delete() }
        }
    }

    /**
     * 从 Android SAF [sourceUri] 流式读取备份 ZIP 并执行安全原子恢复。
     */
    suspend fun importLibraryBackupFromUri(
        context: Context,
        sourceUri: Uri,
        restoreOptInSecrets: Boolean = false
    ): LibraryBackupImportResult {
        storage.ensureDirectoriesExist()
        val tempZip = File(storage.cacheDirectory, "saf_backup_import_${UUID.randomUUID()}.zip")
        try {
            withContext(Dispatchers.IO) {
                val inStream = if (ContentResolver.SCHEME_FILE == sourceUri.scheme && !sourceUri.path.isNullOrEmpty()) {
                    FileInputStream(File(sourceUri.path!!))
                } else {
                    context.contentResolver.openInputStream(sourceUri)
                        ?: throw LibraryBackupError.IoError("无法读取备份文件：$sourceUri")
                }
                inStream.use { input ->
                    FileOutputStream(tempZip).use { output ->
                        val buffer = ByteArray(STREAM_BUFFER_BYTES)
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
            return importLibraryBackup(
                archiveFile = tempZip,
                restoreOptInSecrets = restoreOptInSecrets
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: LibraryBackupError) {
            throw err
        } catch (t: Throwable) {
            throw LibraryBackupError.IoError(t.message ?: t.javaClass.simpleName, t)
        } finally {
            runCatching { tempZip.delete() }
        }
    }

    // MARK: - 内部流式 ZIP 与安全校验工具

    private fun validateAllRawZipEntryPaths(archiveFile: File) {
        val charsets = buildList {
            add(StandardCharsets.UTF_8)
            runCatching { Charset.forName("GB18030") }.getOrNull()?.let { add(it) }
            add(StandardCharsets.ISO_8859_1)
        }
        var lastCharsetError: Throwable? = null
        for (cs in charsets) {
            try {
                ZipFile(archiveFile, cs).use { zf ->
                    val entries = zf.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        val rawName = entry.name
                        val unified = rawName.replace('\\', '/')
                        val hasTraversalSegment = unified.split('/').any { it == ".." }
                        if (!ZipArchiveHelper.isSafeEntryPath(rawName) ||
                            unified.startsWith("/") ||
                            hasTraversalSegment
                        ) {
                            throw LibraryBackupError.UnsafeArchivePath(rawName)
                        }
                    }
                }
                return
            } catch (unsafe: LibraryBackupError.UnsafeArchivePath) {
                throw unsafe
            } catch (e: IllegalArgumentException) {
                lastCharsetError = e
            } catch (t: Throwable) {
                throw LibraryBackupError.InvalidArchive(t.message ?: t.javaClass.simpleName, t)
            }
        }
        throw LibraryBackupError.InvalidArchive(
            lastCharsetError?.message ?: "无法解析压缩包文件名编码",
            lastCharsetError
        )
    }

    private fun streamFileToZip(
        zos: ZipOutputStream,
        archivePath: String,
        sourceFile: File,
        stored: Boolean
    ) {
        val normalizedPath = ZipArchiveHelper.normalizePath(archivePath)
        val entry = ZipEntry(normalizedPath)
        if (stored) {
            val fileSize = sourceFile.length()
            val crcValue = computeStreamingCrc32(sourceFile)
            entry.method = ZipEntry.STORED
            entry.size = fileSize
            entry.compressedSize = fileSize
            entry.crc = crcValue
        } else {
            entry.method = ZipEntry.DEFLATED
        }
        zos.putNextEntry(entry)
        FileInputStream(sourceFile).use { input ->
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) zos.write(buffer, 0, read)
            }
        }
        zos.closeEntry()
    }

    private fun writeBytesToZip(zos: ZipOutputStream, archivePath: String, bytes: ByteArray) {
        val entry = ZipEntry(ZipArchiveHelper.normalizePath(archivePath)).apply {
            method = ZipEntry.DEFLATED
        }
        zos.putNextEntry(entry)
        zos.write(bytes)
        zos.closeEntry()
    }

    private fun computeStreamingCrc32(file: File): Long {
        val crc = CRC32()
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) crc.update(buffer, 0, read)
            }
        }
        return crc.value
    }

    private fun writeBytesAtomically(destination: File, bytes: ByteArray) {
        destination.parentFile?.mkdirs()
        val tempFile = File(destination.parentFile, ".${destination.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(tempFile).use { fos ->
                fos.write(bytes)
                fos.flush()
            }
            if (destination.exists() && !destination.delete()) {
                tempFile.copyTo(destination, overwrite = true)
                tempFile.delete()
            } else if (!tempFile.renameTo(destination)) {
                tempFile.copyTo(destination, overwrite = true)
                tempFile.delete()
            }
        } catch (t: Throwable) {
            runCatching { tempFile.delete() }
            throw t
        }
    }

    companion object {
        private const val STREAM_BUFFER_BYTES = 64 * 1024
        private val PRECOMPRESSED_EXTENSIONS = setOf("epub", "cbz", "jpg", "jpeg", "png", "webp", "zip")

        private val backupJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = true
        }
    }
}
