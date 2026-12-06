import Foundation
import LaPlaceCore
import LaPlaceEngine

// MARK: - 9. Current Reading Metadata (`current_reading_metadata`)

public struct CurrentReadingMetadataTool: NativeAITool {
    public let id = "current_reading_metadata"
    public let displayName = "当前书籍信息"
    public let description = "获取阅读器中当前打开书籍的元数据与阅读进度。"

    public let parametersSchemaJSON = """
    {
      "type": "object",
      "properties": {}
    }
    """

    private struct Output: Encodable {
        let bookId: Int64
        let title: String
        let author: String
        let description: String
        let format: String
        let language: String?
        let currentChapterIndex: Int
        let currentChapterTitle: String
        let currentChapterHref: String
        let totalChapters: Int
        let readingPercentage: Double
        let rating: Double
    }

    public init() {}

    public func execute(argumentsJSON: String, context: AIToolExecutionContext) async throws -> AIToolExecutionOutput {
        guard let snapshot = await context.readingContextStore.current() else {
            throw AIToolError.noActiveBook
        }
        let chapter = snapshot.parsedBook.chapter(at: snapshot.currentChapterIndex)
        let output = Output(
            bookId: snapshot.book.id,
            title: snapshot.book.title,
            author: snapshot.book.author,
            description: snapshot.book.description,
            format: snapshot.book.format.rawValue,
            language: snapshot.parsedBook.language,
            currentChapterIndex: snapshot.currentChapterIndex,
            currentChapterTitle: chapter?.title ?? "",
            currentChapterHref: chapter?.href ?? "",
            totalChapters: snapshot.parsedBook.chapters.count,
            readingPercentage: snapshot.readingPercentage,
            rating: snapshot.book.rating
        )
        return AIToolExecutionOutput(json: try AIToolJSON.encodeOutput(output))
    }
}

// MARK: - 10. Current Book TOC (`current_book_toc`)

public struct CurrentBookTOCTool: NativeAITool {
    public let id = "current_book_toc"
    public let displayName = "当前书籍目录"
    public let description = "获取当前打开书籍的层级目录结构（标题、链接 href 及章节索引）。"

    public let parametersSchemaJSON = """
    {
      "type": "object",
      "properties": {}
    }
    """

    private struct TOCEntryDTO: Encodable {
        let title: String
        let href: String
        let chapterIndex: Int
        let level: Int
        let children: [TOCEntryDTO]

        init(item: BookTOCItem) {
            self.title = item.title
            self.href = item.href
            self.chapterIndex = item.chapterIndex
            self.level = item.level
            self.children = item.children.map(TOCEntryDTO.init)
        }
    }

    private struct Output: Encodable {
        let bookId: Int64
        let title: String
        let currentChapterIndex: Int
        let totalChapters: Int
        let toc: [TOCEntryDTO]
    }

    public init() {}

    public func execute(argumentsJSON: String, context: AIToolExecutionContext) async throws -> AIToolExecutionOutput {
        guard let snapshot = await context.readingContextStore.current() else {
            throw AIToolError.noActiveBook
        }
        let items: [TOCEntryDTO]
        if !snapshot.parsedBook.toc.isEmpty {
            items = snapshot.parsedBook.toc.map(TOCEntryDTO.init)
        } else {
            items = snapshot.parsedBook.chapters.map { ch in
                TOCEntryDTO(item: BookTOCItem(title: ch.title, href: ch.href, chapterIndex: ch.index, level: 0))
            }
        }
        let output = Output(
            bookId: snapshot.book.id,
            title: snapshot.book.title,
            currentChapterIndex: snapshot.currentChapterIndex,
            totalChapters: snapshot.parsedBook.chapters.count,
            toc: items
        )
        return AIToolExecutionOutput(json: try AIToolJSON.encodeOutput(output))
    }
}

// MARK: - 11. Current Chapter Content (`current_chapter_content`)

public struct CurrentChapterContentTool: NativeAITool {
    public static let defaultMaxCharacters = 8000
    public static let minCharacters = 500
    public static let hardMaxCharacters = 24_000

    public let id = "current_chapter_content"
    public let displayName = "当前章节内容"
    public let description = "读取阅读器当前打开章节的纯文本内容（默认限制 8000 字，最大 24000 字）。"

    public let parametersSchemaJSON = """
    {
      "type": "object",
      "properties": {
        "maxCharacters": {
          "type": "integer",
          "description": "最多返回的字符数（默认 8000，范围 500–24000）。"
        }
      }
    }
    """

    private struct Input: Decodable {
        let maxCharacters: Int?

        enum CodingKeys: String, CodingKey {
            case maxCharacters
            case max_characters
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            let camel = try c.decodeIfPresent(Int.self, forKey: .maxCharacters)
            let snake = try c.decodeIfPresent(Int.self, forKey: .max_characters)
            self.maxCharacters = camel ?? snake
        }
    }

    private struct Output: Encodable {
        let bookId: Int64
        let bookTitle: String
        let chapterIndex: Int
        let chapterTitle: String
        let href: String
        let totalCharacters: Int
        let truncated: Bool
        let content: String
    }

    public init() {}

    public func execute(argumentsJSON: String, context: AIToolExecutionContext) async throws -> AIToolExecutionOutput {
        guard let snapshot = await context.readingContextStore.current() else {
            throw AIToolError.noActiveBook
        }
        let input = try AIToolJSON.decodeInput(Input.self, from: argumentsJSON)
        let cap = min(max(input.maxCharacters ?? Self.defaultMaxCharacters, Self.minCharacters), Self.hardMaxCharacters)

        guard let chapter = snapshot.parsedBook.chapter(at: snapshot.currentChapterIndex) else {
            throw AIToolError.resourceNotFound("索引为 \(snapshot.currentChapterIndex) 的章节不存在。")
        }

        let fullText = chapter.plainText
        let truncated = fullText.count > cap
        let content = truncated ? String(fullText.prefix(cap)) : fullText

        let output = Output(
            bookId: snapshot.book.id,
            bookTitle: snapshot.book.title,
            chapterIndex: chapter.index,
            chapterTitle: chapter.title,
            href: chapter.href,
            totalCharacters: fullText.count,
            truncated: truncated,
            content: content
        )
        return AIToolExecutionOutput(json: try AIToolJSON.encodeOutput(output))
    }
}

// MARK: - 12. Chapter Content By Href (`chapter_content_by_href`)

public struct ChapterContentByHrefTool: NativeAITool {
    public static let defaultMaxCharacters = 8000
    public static let minCharacters = 500
    public static let hardMaxCharacters = 24_000

    public let id = "chapter_content_by_href"
    public let displayName = "按链接读取章节"
    public let description = "根据目录链接 href 或章节索引读取当前打开书籍中指定章节的纯文本内容。"

    public let parametersSchemaJSON = """
    {
      "type": "object",
      "required": ["href"],
      "properties": {
        "href": {
          "type": "string",
          "description": "从 current_book_toc 获取的章节 href（或数字章节索引字符串）。"
        },
        "maxCharacters": {
          "type": "integer",
          "description": "最多返回的字符数（默认 8000，范围 500–24000）。"
        }
      }
    }
    """

    private struct Input: Decodable {
        let href: String
        let maxCharacters: Int?

        enum CodingKeys: String, CodingKey {
            case href
            case maxCharacters
            case max_characters
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            self.href = try c.decode(String.self, forKey: .href)
            let camel = try c.decodeIfPresent(Int.self, forKey: .maxCharacters)
            let snake = try c.decodeIfPresent(Int.self, forKey: .max_characters)
            self.maxCharacters = camel ?? snake
        }
    }

    private struct Output: Encodable {
        let bookId: Int64
        let chapterIndex: Int
        let chapterTitle: String
        let href: String
        let totalCharacters: Int
        let truncated: Bool
        let content: String
    }

    public init() {}

    public func execute(argumentsJSON: String, context: AIToolExecutionContext) async throws -> AIToolExecutionOutput {
        guard let snapshot = await context.readingContextStore.current() else {
            throw AIToolError.noActiveBook
        }
        let input = try AIToolJSON.decodeInput(Input.self, from: argumentsJSON)
        let cap = min(max(input.maxCharacters ?? Self.defaultMaxCharacters, Self.minCharacters), Self.hardMaxCharacters)

        let trimmedHref = input.href.trimmingCharacters(in: .whitespacesAndNewlines)
        let chapter: BookChapter?
        if let byHref = snapshot.parsedBook.chapter(forHref: trimmedHref) {
            chapter = byHref
        } else if let idx = Int(trimmedHref) {
            chapter = snapshot.parsedBook.chapter(at: idx)
        } else {
            chapter = snapshot.parsedBook.chapters.first {
                $0.title.localizedCaseInsensitiveCompare(trimmedHref) == .orderedSame
            }
        }

        guard let resolved = chapter else {
            throw AIToolError.resourceNotFound("未找到与 href“\(trimmedHref)”匹配的章节。")
        }

        let fullText = resolved.plainText
        let truncated = fullText.count > cap
        let content = truncated ? String(fullText.prefix(cap)) : fullText

        let output = Output(
            bookId: snapshot.book.id,
            chapterIndex: resolved.index,
            chapterTitle: resolved.title,
            href: resolved.href,
            totalCharacters: fullText.count,
            truncated: truncated,
            content: content
        )
        return AIToolExecutionOutput(json: try AIToolJSON.encodeOutput(output))
    }
}
