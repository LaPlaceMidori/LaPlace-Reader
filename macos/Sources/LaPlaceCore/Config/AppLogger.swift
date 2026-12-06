import Foundation
import os

public enum LogLevel: String, Codable, CaseIterable, Hashable, Sendable, Comparable {
    case debug
    case info
    case warning
    case error

    public var displayName: String {
        switch self {
        case .debug: return "调试"
        case .info: return "信息"
        case .warning: return "警告"
        case .error: return "错误"
        }
    }

    private var rank: Int {
        switch self {
        case .debug: return 0
        case .info: return 1
        case .warning: return 2
        case .error: return 3
        }
    }

    public static func < (lhs: LogLevel, rhs: LogLevel) -> Bool {
        lhs.rank < rhs.rank
    }
}

public struct LogEntry: Identifiable, Codable, Hashable, Sendable {
    public var id: UUID
    public var timestamp: Date
    public var level: LogLevel
    public var category: String
    public var message: String

    public init(
        id: UUID = UUID(),
        timestamp: Date = Date(),
        level: LogLevel,
        category: String,
        message: String
    ) {
        self.id = id
        self.timestamp = timestamp
        self.level = level
        self.category = category
        self.message = message
    }

    public var formattedLine: String {
        let ts = ISO8601DateHelper.string(from: timestamp)
        return "[\(ts)] [\(level.rawValue.uppercased())] [\(category)] \(message)"
    }
}

/// Async, thread-safe logger with in-memory ring buffer, rotating file output,
/// and I/O failure circuit-breaker (preventing disk-error freezes).
public actor AppLogger {
    public static let shared = AppLogger()

    private let logFileURL: URL
    private let maxRingCount: Int
    private let maxFileBytes: UInt64
    private let maxRotations: Int
    private let osLog = Logger(subsystem: "com.laplacereader.app", category: "App")

    private var entries: [LogEntry] = []
    private var consecutiveWriteFailures = 0
    private var fileWritingDisabled = false

    public init(
        logFileURL: URL = AppStoragePaths.shared.logFileURL,
        maxRingCount: Int = 1000,
        maxFileBytes: UInt64 = 5 * 1024 * 1024,
        maxRotations: Int = 2
    ) {
        self.logFileURL = logFileURL
        self.maxRingCount = maxRingCount
        self.maxFileBytes = maxFileBytes
        self.maxRotations = maxRotations
    }

    public func log(_ level: LogLevel, category: String = "常规", _ message: String) {
        let entry = LogEntry(level: level, category: category, message: message)
        entries.append(entry)
        if entries.count > maxRingCount {
            entries.removeFirst(entries.count - maxRingCount)
        }

        switch level {
        case .debug: osLog.debug("[\(category, privacy: .public)] \(message, privacy: .public)")
        case .info: osLog.info("[\(category, privacy: .public)] \(message, privacy: .public)")
        case .warning: osLog.warning("[\(category, privacy: .public)] \(message, privacy: .public)")
        case .error: osLog.error("[\(category, privacy: .public)] \(message, privacy: .public)")
        }

        appendToFileIfHealthy(entry.formattedLine + "\n")
    }

    public func debug(_ message: String, category: String = "常规") {
        log(.debug, category: category, message)
    }

    public func info(_ message: String, category: String = "常规") {
        log(.info, category: category, message)
    }

    public func warning(_ message: String, category: String = "常规") {
        log(.warning, category: category, message)
    }

    public func error(_ message: String, category: String = "常规") {
        log(.error, category: category, message)
    }

    public func recentEntries(minimumLevel: LogLevel = .debug, query: String = "") -> [LogEntry] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return entries.filter { entry in
            guard entry.level >= minimumLevel else { return false }
            if trimmed.isEmpty { return true }
            return entry.message.lowercased().contains(trimmed)
                || entry.category.lowercased().contains(trimmed)
        }
    }

    public func exportLogsText() -> String {
        if let fileText = try? String(contentsOf: logFileURL, encoding: .utf8), !fileText.isEmpty {
            return fileText
        }
        return entries.map(\.formattedLine).joined(separator: "\n")
    }

    public func clearLogs() {
        entries.removeAll()
        consecutiveWriteFailures = 0
        fileWritingDisabled = false
        let fm = FileManager.default
        try? fm.removeItem(at: logFileURL)
        for i in 1...maxRotations {
            let rotated = URL(fileURLWithPath: logFileURL.path + ".\(i)")
            try? fm.removeItem(at: rotated)
        }
    }

    public func isFileCircuitOpen() -> Bool {
        fileWritingDisabled
    }

    // MARK: - Non-isolated fire-and-forget helpers

    public nonisolated static func info(_ message: String, category: String = "常规") {
        Task { await AppLogger.shared.info(message, category: category) }
    }

    public nonisolated static func warning(_ message: String, category: String = "常规") {
        Task { await AppLogger.shared.warning(message, category: category) }
    }

    public nonisolated static func error(_ message: String, category: String = "常规") {
        Task { await AppLogger.shared.error(message, category: category) }
    }

    public nonisolated static func debug(_ message: String, category: String = "常规") {
        Task { await AppLogger.shared.debug(message, category: category) }
    }

    // MARK: - File I/O with Rotation & Circuit Breaker

    private func appendToFileIfHealthy(_ line: String) {
        guard !fileWritingDisabled, let data = line.data(using: .utf8) else { return }
        do {
            let fm = FileManager.default
            let dir = logFileURL.deletingLastPathComponent()
            if !fm.fileExists(atPath: dir.path) {
                try fm.createDirectory(at: dir, withIntermediateDirectories: true)
            }
            if !fm.fileExists(atPath: logFileURL.path) {
                fm.createFile(atPath: logFileURL.path, contents: nil)
            }

            if let attrs = try? fm.attributesOfItem(atPath: logFileURL.path),
               let size = (attrs[.size] as? NSNumber)?.uint64Value,
               size >= maxFileBytes {
                rotateLogs()
                fm.createFile(atPath: logFileURL.path, contents: nil)
            }

            let handle = try FileHandle(forWritingTo: logFileURL)
            defer { try? handle.close() }
            try handle.seekToEnd()
            try handle.write(contentsOf: data)
            consecutiveWriteFailures = 0
        } catch {
            consecutiveWriteFailures += 1
            if consecutiveWriteFailures >= 3 {
                fileWritingDisabled = true
            }
        }
    }

    private func rotateLogs() {
        let fm = FileManager.default
        guard maxRotations > 0 else {
            try? fm.removeItem(at: logFileURL)
            return
        }
        let oldest = URL(fileURLWithPath: logFileURL.path + ".\(maxRotations)")
        try? fm.removeItem(at: oldest)
        if maxRotations > 1 {
            for idx in stride(from: maxRotations - 1, through: 1, by: -1) {
                let src = URL(fileURLWithPath: logFileURL.path + ".\(idx)")
                let dst = URL(fileURLWithPath: logFileURL.path + ".\(idx + 1)")
                if fm.fileExists(atPath: src.path) {
                    try? fm.moveItem(at: src, to: dst)
                }
            }
        }
        let firstRotated = URL(fileURLWithPath: logFileURL.path + ".1")
        if fm.fileExists(atPath: logFileURL.path) {
            try? fm.moveItem(at: logFileURL, to: firstRotated)
        }
    }
}
