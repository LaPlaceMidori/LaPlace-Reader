package com.laplacereader.core.config

import android.util.Log
import com.laplacereader.core.model.Iso8601DateHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID

@Serializable
enum class LogLevel(val rawValue: String, val displayName: String, val rank: Int) {
    @SerialName("debug")
    DEBUG("debug", "调试", 0),

    @SerialName("info")
    INFO("info", "信息", 1),

    @SerialName("warning")
    WARNING("warning", "警告", 2),

    @SerialName("error")
    ERROR("error", "错误", 3);

    fun isAtLeast(other: LogLevel): Boolean = this.rank >= other.rank
}

@Serializable
data class LogEntry(
    val id: String = UUID.randomUUID().toString(),
    val timestamp: Long = System.currentTimeMillis(),
    val level: LogLevel,
    val category: String,
    val message: String
) {
    val formattedLine: String
        get() = "[${Iso8601DateHelper.format(timestamp)}] [${level.rawValue.uppercase()}] [$category] $message"
}

/**
 * Thread-safe diagnostic logger with an in-memory ring buffer, reactive StateFlow feed for
 * Diagnostics UI, rotating file output, and an I/O circuit-breaker preventing disk-error stalls.
 */
class AppLogger(
    private val logFile: File? = null,
    private val maxRingCount: Int = 1000,
    private val maxFileBytes: Long = 5L * 1024L * 1024L,
    private val maxRotations: Int = 2,
    private val logTag: String = "LaPlaceReader"
) {
    private val lock = Any()
    private val ringBuffer = ArrayDeque<LogEntry>(maxRingCount.coerceAtMost(256))
    private var consecutiveWriteFailures = 0
    @Volatile
    private var fileWritingDisabled = false

    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    fun log(level: LogLevel, message: String, category: String = "常规") {
        val entry = LogEntry(level = level, category = category, message = message)
        synchronized(lock) {
            ringBuffer.addLast(entry)
            while (ringBuffer.size > maxRingCount) {
                ringBuffer.removeFirst()
            }
            _entries.value = ringBuffer.toList()
            appendToFileIfHealthy(entry.formattedLine + "\n")
        }
        forwardToLogcat(level, category, message)
    }

    fun debug(message: String, category: String = "常规") = log(LogLevel.DEBUG, message, category)
    fun info(message: String, category: String = "常规") = log(LogLevel.INFO, message, category)
    fun warning(message: String, category: String = "常规") = log(LogLevel.WARNING, message, category)
    fun error(message: String, category: String = "常规") = log(LogLevel.ERROR, message, category)

    fun recentEntries(minimumLevel: LogLevel = LogLevel.DEBUG, query: String = ""): List<LogEntry> {
        val trimmed = query.trim().lowercase()
        val snapshot = synchronized(lock) { ringBuffer.toList() }
        return snapshot.filter { entry ->
            if (!entry.level.isAtLeast(minimumLevel)) return@filter false
            if (trimmed.isEmpty()) return@filter true
            entry.message.lowercase().contains(trimmed) || entry.category.lowercase().contains(trimmed)
        }
    }

    fun exportLogsText(): String {
        val file = logFile
        if (file != null && file.exists()) {
            val fileText = runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull()
            if (!fileText.isNullOrEmpty()) return fileText
        }
        return synchronized(lock) {
            ringBuffer.joinToString("\n") { it.formattedLine }
        }
    }

    fun clearLogs() {
        synchronized(lock) {
            ringBuffer.clear()
            _entries.value = emptyList()
            consecutiveWriteFailures = 0
            fileWritingDisabled = false
            val file = logFile ?: return
            runCatching { file.delete() }
            for (i in 1..maxRotations) {
                runCatching { File("${file.absolutePath}.$i").delete() }
            }
        }
    }

    fun isFileCircuitOpen(): Boolean = fileWritingDisabled

    private fun appendToFileIfHealthy(line: String) {
        val file = logFile ?: return
        if (fileWritingDisabled) return
        try {
            file.parentFile?.mkdirs()
            if (file.exists() && file.length() >= maxFileBytes) {
                rotateLogs(file)
            }
            FileOutputStream(file, true).use { fos ->
                fos.write(line.toByteArray(StandardCharsets.UTF_8))
                fos.flush()
            }
            consecutiveWriteFailures = 0
        } catch (_: Throwable) {
            consecutiveWriteFailures++
            if (consecutiveWriteFailures >= 3) {
                fileWritingDisabled = true
            }
        }
    }

    private fun rotateLogs(file: File) {
        if (maxRotations <= 0) {
            runCatching { file.delete() }
            return
        }
        runCatching { File("${file.absolutePath}.$maxRotations").delete() }
        for (idx in (maxRotations - 1) downTo 1) {
            val src = File("${file.absolutePath}.$idx")
            val dst = File("${file.absolutePath}.${idx + 1}")
            if (src.exists()) {
                runCatching { src.renameTo(dst) }
            }
        }
        if (file.exists()) {
            runCatching { file.renameTo(File("${file.absolutePath}.1")) }
        }
    }

    private fun forwardToLogcat(level: LogLevel, category: String, message: String) {
        runCatching {
            val formatted = "[$category] $message"
            when (level) {
                LogLevel.DEBUG -> Log.d(logTag, formatted)
                LogLevel.INFO -> Log.i(logTag, formatted)
                LogLevel.WARNING -> Log.w(logTag, formatted)
                LogLevel.ERROR -> Log.e(logTag, formatted)
            }
        }
    }

    companion object {
        @Volatile
        private var defaultInstance: AppLogger = AppLogger()

        fun shared(): AppLogger = defaultInstance

        fun initialize(storage: AppStoragePaths): AppLogger {
            val logger = AppLogger(logFile = storage.logFile)
            defaultInstance = logger
            return logger
        }

        fun debug(message: String, category: String = "常规") = defaultInstance.debug(message, category)
        fun info(message: String, category: String = "常规") = defaultInstance.info(message, category)
        fun warning(message: String, category: String = "常规") = defaultInstance.warning(message, category)
        fun error(message: String, category: String = "常规") = defaultInstance.error(message, category)
    }
}
