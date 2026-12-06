import Foundation

public enum BookNoteType: String, Codable, CaseIterable, Hashable, Sendable {
    case highlight
    case underline
    case wave
    case bookmark

    public var displayName: String {
        switch self {
        case .highlight: return "高亮"
        case .underline: return "下划线"
        case .wave: return "波浪线"
        case .bookmark: return "书签"
        }
    }

    public static func from(_ raw: String) -> BookNoteType {
        BookNoteType(rawValue: raw.lowercased()) ?? .highlight
    }
}

public struct BookNote: Identifiable, Codable, Hashable, Sendable {
    public var id: Int64
    public var bookId: Int64
    public var content: String
    public var location: String
    public var chapter: String
    public var type: BookNoteType
    public var colorHex: String
    public var readerNote: String?
    public var createTime: Date
    public var updateTime: Date

    public static let defaultColors: [String] = [
        "FFD54F", // Amber yellow
        "81C784", // Soft green
        "64B5F6", // Sky blue
        "E57373", // Coral red
        "BA68C8"  // Lavender purple
    ]

    public init(
        id: Int64 = 0,
        bookId: Int64,
        content: String,
        location: String,
        chapter: String = "",
        type: BookNoteType = .highlight,
        colorHex: String = "FFD54F",
        readerNote: String? = nil,
        createTime: Date = Date(),
        updateTime: Date = Date()
    ) {
        self.id = id
        self.bookId = bookId
        self.content = content
        self.location = location
        self.chapter = chapter
        self.type = type
        self.colorHex = Self.normalizeColorHex(colorHex, for: type)
        self.readerNote = readerNote
        self.createTime = createTime
        self.updateTime = updateTime
    }

    public static func normalizeColorHex(_ raw: String, for type: BookNoteType) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if type == .bookmark && Double(trimmed) != nil {
            return trimmed
        }
        let cleaned = trimmed.hasPrefix("#") ? String(trimmed.dropFirst()) : trimmed
        if cleaned.count == 8 {
            return String(cleaned.suffix(6)).uppercased()
        }
        return cleaned.isEmpty ? "FFD54F" : cleaned.uppercased()
    }
}

public struct ReadingTime: Identifiable, Codable, Hashable, Sendable {
    public var id: Int64
    public var bookId: Int64
    public var dateString: String
    public var seconds: Int

    public init(
        id: Int64 = 0,
        bookId: Int64,
        dateString: String,
        seconds: Int
    ) {
        self.id = id
        self.bookId = bookId
        self.dateString = dateString
        self.seconds = max(0, seconds)
    }

    public static func dateString(for date: Date = Date(), calendar: Calendar = .current) -> String {
        let components = calendar.dateComponents([.year, .month, .day], from: date)
        let y = components.year ?? 1970
        let m = components.month ?? 1
        let d = components.day ?? 1
        return String(format: "%04d-%02d-%02d", y, m, d)
    }

    public static func parseDate(_ dateString: String, calendar: Calendar = .current) -> Date? {
        let parts = dateString.split(separator: "-")
        guard parts.count == 3,
              let y = Int(parts[0]),
              let m = Int(parts[1]),
              let d = Int(parts[2]) else {
            return nil
        }
        var comps = DateComponents()
        comps.year = y
        comps.month = m
        comps.day = d
        return calendar.date(from: comps)
    }
}

public enum NotesSortField: String, Codable, CaseIterable, Hashable, Sendable {
    case createTime
    case updateTime
    case location

    public var displayName: String {
        switch self {
        case .createTime: return "创建时间"
        case .updateTime: return "更新时间"
        case .location: return "书中位置"
        }
    }
}

public enum NotesExportFormat: String, Codable, CaseIterable, Hashable, Sendable {
    case copy
    case markdown
    case txt
    case csv
    case json

    public var displayName: String {
        switch self {
        case .copy: return "复制文本"
        case .markdown: return "Markdown"
        case .txt: return "纯文本 (TXT)"
        case .csv: return "表格 (CSV)"
        case .json: return "JSON"
        }
    }
}
