import Foundation

public enum DashboardTileKind: String, Codable, CaseIterable, Hashable, Sendable {
    case totalTime
    case libraryTotals
    case periodSummary
    case booksTotal
    case readingDaysTotal
    case notesTotal
    case readingStreak
    case randomHighlight
    case readingDurationLast7
    case readingDurationLast30
    case completionProgress
    case topBook
    case continueReading

    public static let defaultEnabled: [DashboardTileKind] = [
        .periodSummary,
        .booksTotal,
        .readingDaysTotal,
        .readingStreak,
        .randomHighlight,
        .readingDurationLast7,
        .readingDurationLast30,
        .completionProgress,
        .topBook
    ]

    public var displayName: String {
        switch self {
        case .totalTime: return "累计阅读时长"
        case .libraryTotals: return "书库概览"
        case .periodSummary: return "周期对比"
        case .booksTotal: return "藏书总数"
        case .readingDaysTotal: return "阅读天数"
        case .notesTotal: return "笔记批注"
        case .readingStreak: return "连续阅读"
        case .randomHighlight: return "随机书摘"
        case .readingDurationLast7: return "近 7 天趋势"
        case .readingDurationLast30: return "近 30 天趋势"
        case .completionProgress: return "完读进度"
        case .topBook: return "阅读最久"
        case .continueReading: return "继续阅读"
        }
    }
}

public enum ChartPeriodMode: String, Codable, CaseIterable, Hashable, Sendable {
    case week
    case month
    case year
    case heatmap

    public var displayName: String {
        switch self {
        case .week: return "周"
        case .month: return "月"
        case .year: return "年"
        case .heatmap: return "热力图"
        }
    }
}

public struct ReadingStreakInfo: Codable, Hashable, Sendable {
    public var currentStreakDays: Int
    public var longestStreakDays: Int
    public var totalReadingDays: Int
    public var lastReadDateString: String?

    public init(
        currentStreakDays: Int = 0,
        longestStreakDays: Int = 0,
        totalReadingDays: Int = 0,
        lastReadDateString: String? = nil
    ) {
        self.currentStreakDays = currentStreakDays
        self.longestStreakDays = longestStreakDays
        self.totalReadingDays = totalReadingDays
        self.lastReadDateString = lastReadDateString
    }
}

public struct StorageBreakdown: Codable, Hashable, Sendable {
    public var databaseBytes: Int64
    public var booksBytes: Int64
    public var coversBytes: Int64
    public var fontsBytes: Int64
    public var backgroundsBytes: Int64
    public var cacheBytes: Int64
    public var logsBytes: Int64

    public var totalBytes: Int64 {
        databaseBytes + booksBytes + coversBytes + fontsBytes + backgroundsBytes + cacheBytes + logsBytes
    }

    public init(
        databaseBytes: Int64 = 0,
        booksBytes: Int64 = 0,
        coversBytes: Int64 = 0,
        fontsBytes: Int64 = 0,
        backgroundsBytes: Int64 = 0,
        cacheBytes: Int64 = 0,
        logsBytes: Int64 = 0
    ) {
        self.databaseBytes = databaseBytes
        self.booksBytes = booksBytes
        self.coversBytes = coversBytes
        self.fontsBytes = fontsBytes
        self.backgroundsBytes = backgroundsBytes
        self.cacheBytes = cacheBytes
        self.logsBytes = logsBytes
    }
}

public struct BookReadingSummary: Identifiable, Codable, Hashable, Sendable {
    public var id: Int64 { book.id }
    public var book: Book
    public var totalSeconds: Int
    public var noteCount: Int

    public init(book: Book, totalSeconds: Int = 0, noteCount: Int = 0) {
        self.book = book
        self.totalSeconds = totalSeconds
        self.noteCount = noteCount
    }
}

public struct DailyReadingTotal: Identifiable, Codable, Hashable, Sendable {
    public var id: String { dateString }
    public var dateString: String
    public var seconds: Int

    public init(dateString: String, seconds: Int) {
        self.dateString = dateString
        self.seconds = seconds
    }
}
