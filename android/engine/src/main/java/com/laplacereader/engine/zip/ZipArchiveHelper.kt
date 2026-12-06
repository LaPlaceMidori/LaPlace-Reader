package com.laplacereader.engine.zip

import com.laplacereader.engine.model.BookEngineError
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class ZipEntryMeta(
    val path: String,
    val normalizedPath: String,
    val size: Long,
    val compressedSize: Long,
    val isDirectory: Boolean
)

/**
 * Pure JVM/Android [ZipFile] wrapper with strict Zip-Slip protection,
 * GB18030/UTF-8 filename fallback, case-insensitive lookup, and relative path resolution.
 */
class ZipArchiveHelper private constructor(
    private val zipFile: ZipFile,
    val sourceFile: File
) : Closeable {

    val entries: List<ZipEntryMeta>
    val entryPaths: List<String>
    private val entryByExactPath: Map<String, ZipEntry>
    private val entryByNormalizedPath: Map<String, ZipEntry>
    private val entryByLowercasedPath: Map<String, ZipEntry>

    init {
        val metaList = mutableListOf<ZipEntryMeta>()
        val exact = LinkedHashMap<String, ZipEntry>()
        val normalized = LinkedHashMap<String, ZipEntry>()
        val lowercased = LinkedHashMap<String, ZipEntry>()

        val enumeration = zipFile.entries()
        while (enumeration.hasMoreElements()) {
            val entry = enumeration.nextElement()
            val rawName = entry.name
            if (!isSafeEntryPath(rawName)) {
                // Strictly ignore zip-slip traversal paths
                continue
            }
            val norm = normalizePath(rawName)
            metaList.add(
                ZipEntryMeta(
                    path = rawName,
                    normalizedPath = norm,
                    size = entry.size,
                    compressedSize = entry.compressedSize,
                    isDirectory = entry.isDirectory || rawName.endsWith("/")
                )
            )
            exact[rawName] = entry
            normalized.putIfAbsent(norm, entry)
            lowercased.putIfAbsent(norm.lowercase(Locale.ROOT), entry)
        }

        entries = metaList
        entryPaths = metaList.map { it.path }
        entryByExactPath = exact
        entryByNormalizedPath = normalized
        entryByLowercasedPath = lowercased
    }

    /** Look up an entry by path with normalized, percent-decoded, and case-insensitive fallbacks. */
    fun findEntry(path: String): ZipEntry? {
        entryByExactPath[path]?.let { return it }

        val norm = normalizePath(path)
        entryByNormalizedPath[norm]?.let { return it }

        val decoded = safePercentDecode(norm)
        if (decoded != norm) {
            val decodedNorm = normalizePath(decoded)
            entryByNormalizedPath[decodedNorm]?.let { return it }
            entryByLowercasedPath[decodedNorm.lowercase(Locale.ROOT)]?.let { return it }
        }

        return entryByLowercasedPath[norm.lowercase(Locale.ROOT)]
    }

    fun contains(path: String): Boolean = findEntry(path) != null

    /** Read an entry's raw bytes, returning `null` if missing or unreadable. */
    fun readEntry(path: String): ByteArray? {
        val entry = findEntry(path) ?: return null
        return readEntry(entry)
    }

    /** Read a specific [ZipEntry]'s bytes. */
    fun readEntry(entry: ZipEntry): ByteArray {
        if (entry.isDirectory) return ByteArray(0)
        return zipFile.getInputStream(entry).use { it.readBytes() }
    }

    /** Read an entry's raw bytes, throwing [BookEngineError.InvalidArchive] if missing. */
    fun readEntryOrThrow(path: String): ByteArray {
        val entry = findEntry(path) ?: throw BookEngineError.InvalidArchive("未在压缩包中找到条目：$path")
        return try {
            readEntry(entry)
        } catch (t: Throwable) {
            throw BookEngineError.InvalidArchive("读取压缩包条目失败 ($path): ${t.message}", t)
        }
    }

    fun readTextEntry(path: String, charset: Charset = StandardCharsets.UTF_8): String? {
        val bytes = readEntry(path) ?: return null
        return String(bytes, charset)
    }

    /** Image extraction convenience helper (returns `null` if missing or empty). */
    fun extractImage(path: String): ByteArray? {
        val bytes = readEntry(path) ?: return null
        return if (bytes.isNotEmpty()) bytes else null
    }

    /**
     * Extract all entries safely into [destinationDir], strictly blocking Zip-Slip traversal attacks.
     */
    fun extractAllSafely(destinationDir: File) {
        if (!destinationDir.exists()) {
            destinationDir.mkdirs()
        }
        val destCanonical = destinationDir.canonicalPath
        for (meta in entries) {
            if (!isSafeEntryPath(meta.path)) continue
            val target = safeTargetFile(destinationDir, meta.normalizedPath, destCanonical) ?: continue
            if (meta.isDirectory) {
                target.mkdirs()
            } else {
                target.parentFile?.mkdirs()
                val entry = entryByExactPath[meta.path] ?: continue
                zipFile.getInputStream(entry).use { input ->
                    FileOutputStream(target).use { output ->
                        input.copyTo(output)
                    }
                }
            }
        }
    }

    /**
     * Extract selected entries safely into [targetDir] (e.g. embedded fonts) and return extracted files.
     */
    fun extractSelectedSafely(entryPathsToExtract: List<String>, targetDir: File): List<File> {
        if (entryPathsToExtract.isEmpty()) return emptyList()
        if (!targetDir.exists()) targetDir.mkdirs()
        val destCanonical = targetDir.canonicalPath
        val extracted = mutableListOf<File>()
        for (rawPath in entryPathsToExtract) {
            val entry = findEntry(rawPath) ?: continue
            if (entry.isDirectory) continue
            val safeName = normalizePath(entry.name)
            if (!isSafeEntryPath(safeName) || safeName.isEmpty()) continue
            val target = safeTargetFile(targetDir, safeName, destCanonical) ?: continue
            target.parentFile?.mkdirs()
            runCatching {
                zipFile.getInputStream(entry).use { input ->
                    FileOutputStream(target).use { output ->
                        input.copyTo(output)
                    }
                }
                extracted.add(target)
            }
        }
        return extracted
    }

    override fun close() {
        runCatching { zipFile.close() }
    }

    companion object {
        /**
         * Open a ZIP archive with automatic UTF-8 → GB18030 → ISO-8859-1 filename encoding fallback.
         */
        fun open(file: File): ZipArchiveHelper {
            if (!file.exists()) {
                throw BookEngineError.FileNotFound(file.absolutePath)
            }
            val charsets = buildList {
                add(StandardCharsets.UTF_8)
                runCatching { Charset.forName("GB18030") }.getOrNull()?.let { add(it) }
                add(StandardCharsets.ISO_8859_1)
            }
            var lastError: Throwable? = null
            for (cs in charsets) {
                try {
                    val zf = ZipFile(file, cs)
                    // Touch entry enumeration to trigger malformed-charset detection early
                    val e = zf.entries()
                    while (e.hasMoreElements()) {
                        e.nextElement()
                    }
                    return ZipArchiveHelper(zf, file)
                } catch (t: IllegalArgumentException) {
                    // Malformed entry name for this charset; try next charset
                    lastError = t
                } catch (t: Throwable) {
                    throw BookEngineError.InvalidArchive("无法打开 ZIP 文件 (${file.name}): ${t.message}", t)
                }
            }
            throw BookEngineError.InvalidArchive(
                "无法解析 ZIP 文件名编码 (${file.name}): ${lastError?.message}",
                lastError
            )
        }

        /**
         * Strict Zip-Slip guard: rejects absolute paths, null bytes, Windows drive prefixes,
         * and any `..` traversal component that would escape the archive root.
         */
        fun isSafeEntryPath(rawPath: String): Boolean {
            if (rawPath.isEmpty()) return false
            if (rawPath.indexOf('\u0000') >= 0) return false
            val unified = rawPath.replace('\\', '/')
            if (unified.startsWith("/")) return false
            // Windows drive letter (e.g. C:/foo)
            if (unified.length >= 2 && unified[1] == ':' && unified[0].isLetter()) return false
            var depth = 0
            for (part in unified.split('/')) {
                if (part.isEmpty() || part == ".") continue
                if (part == "..") {
                    depth -= 1
                    if (depth < 0) return false
                } else {
                    depth += 1
                }
            }
            return true
        }

        /**
         * Resolve a candidate output file under [destinationDir] and verify canonical containment.
         */
        fun safeTargetFile(
            destinationDir: File,
            relativePath: String,
            canonicalDestPath: String = destinationDir.canonicalPath
        ): File? {
            if (!isSafeEntryPath(relativePath)) return null
            val norm = normalizePath(relativePath).trimEnd('/')
            if (norm.isEmpty()) return null
            val candidate = File(destinationDir, norm)
            val canonicalTarget = runCatching { candidate.canonicalPath }.getOrNull() ?: return null
            val prefix = if (canonicalDestPath.endsWith(File.separator)) {
                canonicalDestPath
            } else {
                canonicalDestPath + File.separator
            }
            return if (canonicalTarget.startsWith(prefix)) candidate else null
        }

        /**
         * Normalize an archive path: converts `\` to `/`, strips leading `/`, collapses `.` and `..`.
         */
        fun normalizePath(path: String): String {
            var p = path.replace('\\', '/')
            while (p.startsWith("/")) {
                p = p.substring(1)
            }
            val trailingSlash = path.endsWith("/")
            val components = mutableListOf<String>()
            for (part in p.split('/')) {
                when {
                    part.isEmpty() || part == "." -> continue
                    part == ".." -> {
                        if (components.isNotEmpty()) {
                            components.removeAt(components.lastIndex)
                        }
                    }
                    else -> components.add(part)
                }
            }
            val joined = components.joinToString("/")
            return if (trailingSlash && joined.isNotEmpty()) "$joined/" else joined
        }

        /** Directory prefix of a path without trailing slash (e.g. `"OEBPS/Text/ch1.xhtml"` → `"OEBPS/Text"`). */
        fun directoryPrefix(path: String): String {
            val norm = normalizePath(path).trimEnd('/')
            val idx = norm.lastIndexOf('/')
            return if (idx >= 0) norm.substring(0, idx) else ""
        }

        /**
         * Resolve a relative `href` (from an OPF, NCX, XHTML, or CSS `@import`) against [basePath].
         * Strips `#fragment` and `?query` and decodes percent-escapes.
         */
        fun resolveRelativePath(basePath: String, href: String): String {
            var cleaned = href.trim()
            val hashIdx = cleaned.indexOf('#')
            if (hashIdx >= 0) cleaned = cleaned.substring(0, hashIdx)
            val queryIdx = cleaned.indexOf('?')
            if (queryIdx >= 0) cleaned = cleaned.substring(0, queryIdx)
            cleaned = safePercentDecode(cleaned).trim()
            if (cleaned.isEmpty()) return normalizePath(basePath)
            if (cleaned.startsWith("/")) return normalizePath(cleaned)

            val baseDir = directoryPrefix(basePath)
            return if (baseDir.isEmpty()) {
                normalizePath(cleaned)
            } else {
                normalizePath("$baseDir/$cleaned")
            }
        }

        fun safePercentDecode(input: String): String {
            if (!input.contains('%')) return input
            return try {
                URLDecoder.decode(input.replace("+", "%2B"), StandardCharsets.UTF_8.name())
            } catch (_: Throwable) {
                input
            }
        }
    }
}

/**
 * Pure JVM/Android ZIP & EPUB archive writer.
 * Supports EPUB-compliant uncompressed `STORED` entries (with CRC32 + exact size + zero extra fields)
 * as well as standard `DEFLATED` entries.
 */
class ZipArchiveWriter {
    private data class PendingEntry(
        val path: String,
        val bytes: ByteArray,
        val stored: Boolean
    )

    private val entries = mutableListOf<PendingEntry>()

    fun addStoredEntry(path: String, bytes: ByteArray) {
        entries.add(PendingEntry(ZipArchiveHelper.normalizePath(path), bytes, stored = true))
    }

    fun addDeflatedEntry(path: String, bytes: ByteArray) {
        entries.add(PendingEntry(ZipArchiveHelper.normalizePath(path), bytes, stored = false))
    }

    fun toByteArray(): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            writeEntries(zos)
        }
        return baos.toByteArray()
    }

    fun writeToFile(destination: File) {
        destination.parentFile?.mkdirs()
        val tempFile = File(destination.parentFile, ".${destination.name}.tmp")
        try {
            FileOutputStream(tempFile).use { fos ->
                ZipOutputStream(fos).use { zos ->
                    writeEntries(zos)
                }
            }
            if (destination.exists()) {
                destination.delete()
            }
            if (!tempFile.renameTo(destination)) {
                tempFile.copyTo(destination, overwrite = true)
                tempFile.delete()
            }
        } catch (t: Throwable) {
            tempFile.delete()
            throw BookEngineError.ExportFailed("写入 ZIP 文件失败：${t.message}", t)
        }
    }

    private fun writeEntries(zos: ZipOutputStream) {
        for (item in entries) {
            val entry = ZipEntry(item.path)
            if (item.stored) {
                entry.method = ZipEntry.STORED
                entry.size = item.bytes.size.toLong()
                entry.compressedSize = item.bytes.size.toLong()
                val crc = CRC32()
                crc.update(item.bytes)
                entry.crc = crc.value
                entry.extra = null
            } else {
                entry.method = ZipEntry.DEFLATED
            }
            zos.putNextEntry(entry)
            zos.write(item.bytes)
            zos.closeEntry()
        }
    }
}
