package com.laplacereader.core.config

import android.content.Context
import com.laplacereader.core.model.StorageBreakdown
import java.io.File

/**
 * Manages internal application directories for books, covers, fonts, backgrounds,
 * cache, backups, certificates, logs, and SQLite database files.
 */
data class AppStoragePaths(
    val baseDirectory: File,
    val cacheDirectory: File = File(baseDirectory, "cache")
) {
    val databaseDirectory: File
        get() = File(baseDirectory, "databases")

    val databaseFile: File
        get() = File(databaseDirectory, "laplace.db")

    val filesDirectory: File
        get() = File(baseDirectory, "files")

    val coversDirectory: File
        get() = File(baseDirectory, "covers")

    val fontsDirectory: File
        get() = File(baseDirectory, "fonts")

    val backgroundsDirectory: File
        get() = File(baseDirectory, "backgrounds")

    val certificatesDirectory: File
        get() = File(baseDirectory, "certs")

    val backupsDirectory: File
        get() = File(baseDirectory, "backups")

    val logsDirectory: File
        get() = File(baseDirectory, "logs")

    val logFile: File
        get() = File(logsDirectory, "laplace.log")

    val allDirectories: List<File>
        get() = listOf(
            baseDirectory,
            databaseDirectory,
            filesDirectory,
            coversDirectory,
            fontsDirectory,
            backgroundsDirectory,
            certificatesDirectory,
            backupsDirectory,
            logsDirectory,
            cacheDirectory
        )

    fun ensureDirectoriesExist() {
        allDirectories.forEach { dir ->
            if (!dir.exists()) {
                dir.mkdirs()
            }
        }
    }

    fun calculateStorageBreakdown(): StorageBreakdown = StorageBreakdown(
        databaseBytes = directorySize(databaseDirectory),
        booksBytes = directorySize(filesDirectory),
        coversBytes = directorySize(coversDirectory),
        fontsBytes = directorySize(fontsDirectory),
        backgroundsBytes = directorySize(backgroundsDirectory),
        cacheBytes = directorySize(cacheDirectory),
        logsBytes = directorySize(logsDirectory)
    )

    fun clearCache() {
        if (!cacheDirectory.exists()) return
        cacheDirectory.listFiles()?.forEach { child ->
            runCatching { child.deleteRecursively() }
        }
    }

    fun listImportedFonts(): List<File> =
        listFilesWithExtensions(fontsDirectory, setOf("ttf", "otf", "ttc", "woff", "woff2"))

    fun listCustomBackgrounds(): List<File> =
        listFilesWithExtensions(backgroundsDirectory, setOf("png", "jpg", "jpeg", "webp", "heic"))

    fun listCertificates(): List<File> =
        listFilesWithExtensions(certificatesDirectory, setOf("pem", "cer", "crt", "der"))

    private fun listFilesWithExtensions(directory: File, extensions: Set<String>): List<File> {
        if (!directory.exists()) return emptyList()
        return directory.listFiles()
            ?.filter { it.isFile && !it.name.startsWith(".") && extensions.contains(it.extension.lowercase()) }
            ?.sortedBy { it.name.lowercase() }
            .orEmpty()
    }

    companion object {
        fun fromContext(context: Context): AppStoragePaths {
            val appContext = context.applicationContext ?: context
            return AppStoragePaths(
                baseDirectory = File(appContext.filesDir, "laplace"),
                cacheDirectory = File(appContext.cacheDir, "laplace")
            )
        }

        fun directorySize(directory: File): Long {
            if (!directory.exists()) return 0L
            if (directory.isFile) return directory.length()
            var total = 0L
            directory.walkTopDown().forEach { file ->
                if (file.isFile && !file.name.startsWith(".")) {
                    total += file.length()
                }
            }
            return total
        }
    }
}
