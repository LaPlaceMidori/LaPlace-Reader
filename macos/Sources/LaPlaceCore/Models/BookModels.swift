import Foundation

public enum BookFormat: String, Codable, CaseIterable, Hashable, Sendable {
    case epub
    case pdf
    case txt
    case fb2
    case mobi
    case azw3
    case cbz

    public var fileExtension: String { rawValue }

    public var displayName: String {
        switch self {
        case .epub: return "EPUB"
        case .pdf: return "PDF"
        case .txt: return "TXT"
        case .fb2: return "FB2"
        case .mobi: return "MOBI"
        case .azw3: return "AZW3"
        case .cbz: return "CBZ"
        }
    }

    public var isFixedLayout: Bool {
        self == .pdf || self == .cbz
    }

    public static let supportedExtensions: [String] = [
        "epub", "pdf", "txt", "fb2", "mobi", "azw3", "cbz"
    ]

    public static func from(fileExtension ext: String) -> BookFormat? {
        let normalized = ext.trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
            .trimmingCharacters(in: CharacterSet(charactersIn: "."))
        switch normalized {
        case "epub": return .epub
        case "pdf": return .pdf
        case "txt", "text": return .txt
        case "fb2", "fbz": return .fb2
        case "mobi", "prc": return .mobi
        case "azw3", "azw", "kf8": return .azw3
        case "cbz": return .cbz
        default: return nil
        }
    }

    public static func from(url: URL) -> BookFormat? {
        let lowerName = url.lastPathComponent.lowercased()
        if lowerName.hasSuffix(".fb2.zip") {
            return .fb2
        }
        return from(fileExtension: url.pathExtension)
    }
}

public enum ReadingStatusFilter: String, Codable, CaseIterable, Hashable, Sendable {
    case all
    case reading
    case finished
    case unread

    public var displayName: String {
        switch self {
        case .all: return "全部"
        case .reading: return "阅读中"
        case .finished: return "已读完"
        case .unread: return "未开始"
        }
    }
}

public enum BookSortField: String, Codable, CaseIterable, Hashable, Sendable {
    case title
    case author
    case lastReadTime
    case readingPercentage
    case createTime
    case rating

    public var displayName: String {
        switch self {
        case .title: return "书名"
        case .author: return "作者"
        case .lastReadTime: return "最近阅读"
        case .readingPercentage: return "阅读进度"
        case .createTime: return "导入时间"
        case .rating: return "评分"
        }
    }
}

public enum SortOrder: String, Codable, CaseIterable, Hashable, Sendable {
    case ascending
    case descending

    public var displayName: String {
        switch self {
        case .ascending: return "升序"
        case .descending: return "降序"
        }
    }
}

public struct Book: Identifiable, Codable, Hashable, Sendable {
    public var id: Int64
    public var title: String
    public var author: String
    public var description: String
    public var filePath: String
    public var coverPath: String
    public var format: BookFormat
    public var lastReadPosition: String
    public var readingPercentage: Double
    public var rating: Double
    public var groupId: Int64
    public var fileMd5: String?
    public var fileSize: Int64
    public var isDeleted: Bool
    public var createTime: Date
    public var updateTime: Date
    public var lastReadTime: Date?

    public init(
        id: Int64 = 0,
        title: String,
        author: String = "",
        description: String = "",
        filePath: String,
        coverPath: String = "",
        format: BookFormat = .epub,
        lastReadPosition: String = "",
        readingPercentage: Double = 0.0,
        rating: Double = 0.0,
        groupId: Int64 = 0,
        fileMd5: String? = nil,
        fileSize: Int64 = 0,
        isDeleted: Bool = false,
        createTime: Date = Date(),
        updateTime: Date = Date(),
        lastReadTime: Date? = nil
    ) {
        self.id = id
        self.title = title
        self.author = author
        self.description = description
        self.filePath = filePath
        self.coverPath = coverPath
        self.format = format
        self.lastReadPosition = lastReadPosition
        self.readingPercentage = min(max(readingPercentage, 0.0), 1.0)
        self.rating = min(max(rating, 0.0), 5.0)
        self.groupId = groupId
        self.fileMd5 = fileMd5
        self.fileSize = fileSize
        self.isDeleted = isDeleted
        self.createTime = createTime
        self.updateTime = updateTime
        self.lastReadTime = lastReadTime
    }

    public var isFinished: Bool {
        readingPercentage >= 0.99
    }

    public var isUnread: Bool {
        readingPercentage <= 0.001 && lastReadTime == nil
    }

    public var isReading: Bool {
        !isFinished && !isUnread
    }

    public func resolvedFileURL(storage: AppStoragePaths = .shared) -> URL {
        if filePath.hasPrefix("/") {
            return URL(fileURLWithPath: filePath)
        }
        let cleaned = filePath.hasPrefix("file/") ? String(filePath.dropFirst(5)) : filePath
        return storage.filesDirectory.appendingPathComponent(cleaned)
    }

    public func resolvedCoverURL(storage: AppStoragePaths = .shared) -> URL? {
        guard !coverPath.isEmpty else { return nil }
        if coverPath.hasPrefix("/") {
            return URL(fileURLWithPath: coverPath)
        }
        let cleaned = coverPath.hasPrefix("cover/") ? String(coverPath.dropFirst(6)) : coverPath
        return storage.coversDirectory.appendingPathComponent(cleaned)
    }
}

public struct BookGroup: Identifiable, Codable, Hashable, Sendable {
    public var id: Int64
    public var name: String
    public var parentId: Int64?
    public var isDeleted: Bool
    public var createTime: Date
    public var updateTime: Date

    public init(
        id: Int64 = 0,
        name: String,
        parentId: Int64? = 0,
        isDeleted: Bool = false,
        createTime: Date = Date(),
        updateTime: Date = Date()
    ) {
        self.id = id
        self.name = name
        self.parentId = parentId
        self.isDeleted = isDeleted
        self.createTime = createTime
        self.updateTime = updateTime
    }
}

public struct BookTag: Identifiable, Codable, Hashable, Sendable {
    public var id: Int64
    public var name: String
    public var colorRGB: Int

    public init(id: Int64 = 0, name: String, colorRGB: Int = 0x4A90E2) {
        self.id = id
        self.name = name
        self.colorRGB = colorRGB & 0x00FFFFFF
    }

    public var colorHex: String {
        String(format: "#%06X", colorRGB & 0x00FFFFFF)
    }

    public static func rgb(fromHex hex: String) -> Int? {
        let trimmed = hex.trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "#", with: "")
            .replacingOccurrences(of: "0x", with: "")
            .replacingOccurrences(of: "0X", with: "")
        guard let value = Int(trimmed, radix: 16) else { return nil }
        return value & 0x00FFFFFF
    }
}

public struct BookTagRelation: Codable, Hashable, Sendable {
    public var bookId: Int64
    public var tagId: Int64

    public init(bookId: Int64, tagId: Int64) {
        self.bookId = bookId
        self.tagId = tagId
    }
}

public struct BookMetadata: Codable, Hashable, Sendable {
    public var title: String
    public var author: String
    public var description: String
    public var language: String?
    public var format: BookFormat
    public var coverImageData: Data?

    public init(
        title: String,
        author: String = "",
        description: String = "",
        language: String? = nil,
        format: BookFormat,
        coverImageData: Data? = nil
    ) {
        self.title = title
        self.author = author
        self.description = description
        self.language = language
        self.format = format
        self.coverImageData = coverImageData
    }
}
