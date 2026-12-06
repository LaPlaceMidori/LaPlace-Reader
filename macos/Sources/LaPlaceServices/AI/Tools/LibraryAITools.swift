import Foundation
import LaPlaceCore
import LaPlaceEngine

// MARK: - 4. Book Content Search (`book_content_search`)

public struct BookContentSearchTool: NativeAITool {
    public let id = "book_content_search"
    public let displayName = "书内全文搜索"
    public let description = "在书库中的指定书籍内进行原生全文搜索（支持 EPUB、PDF、TXT、FB2、MOBI、AZW3）。"

    public let parametersSchemaJSON = """
    {
      "type": "object",
      "required": ["bookId", "query"],
      "properties": {
        "bookId": {
          "type": "integer",
          "description": "要搜索的书籍 ID。"
        },
        "query": {
          "type": "string",
          "description": "要检索的关键词或短语。"
        },
        "maxResults": {
          "type": "integer",
          "description": "最多返回的匹配片段数量（默认 20，最大 100）。"
        }
      }
    }
    """

    private struct Input: Decodable {
        let bookId: Int64
        let query: String
        let maxResults: Int

        enum CodingKeys: String, CodingKey {
            case bookId, book_id
            case query, keyword
            case maxResults, max_results, limit
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            if let bid = try c.decodeIfPresent(Int64.self, forKey: .bookId) ?? c.decodeIfPresent(Int64.self, forKey: .book_id) {
                self.bookId = bid
            } else {
                throw DecodingError.keyNotFound(CodingKeys.bookId, .init(codingPath: c.codingPath, debugDescription: "Missing bookId"))
            }
            if let q = try c.decodeIfPresent(String.self, forKey: .query) ?? c.decodeIfPresent(String.self, forKey: .keyword) {
                self.query = q
            } else {
                throw DecodingError.keyNotFound(CodingKeys.query, .init(codingPath: c.codingPath, debugDescription: "Missing query"))
            }
            let rawMax = try c.decodeIfPresent(Int.self, forKey: .maxResults)
                ?? c.decodeIfPresent(Int.self, forKey: .max_results)
                ?? c.decodeIfPresent(Int.self, forKey: .limit)
                ?? 20
            self.maxResults = min(max(rawMax, 1), 100)
        }
    }

    private struct HitDTO: Encodable {
        let chapterIndex: Int
        let chapterTitle: String
        let chapterHref: String
        let characterOffset: Int
        let snippet: String
        let pageIndex: Int?
    }

    private struct Output: Encodable {
        let bookId: Int64
        let bookTitle: String
        let query: String
        let hitCount: Int
        let hits: [HitDTO]
    }

    private let router = BookEngineRouter()

    public init() {}

    public func execute(argumentsJSON: String, context: AIToolExecutionContext) async throws -> AIToolExecutionOutput {
        let input = try AIToolJSON.decodeInput(Input.self, from: argumentsJSON)
        let query = input.query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty else {
            throw AIToolError.invalidInput("搜索关键词不能为空。")
        }

        // Reuse active parsed book in memory if searching the currently open book!
        let parsedBook: ParsedBook
        let bookTitle: String
        if let active = await context.readingContextStore.current(), active.book.id == input.bookId {
            parsedBook = active.parsedBook
            bookTitle = active.book.title
        } else {
            guard let book = try await context.bookRepository.fetch(id: input.bookId), !book.isDeleted else {
                throw AIToolError.resourceNotFound("未找到 ID 为 \(input.bookId) 的书籍。")
            }
            let fileURL = book.resolvedFileURL(storage: context.storage)
            guard FileManager.default.fileExists(atPath: fileURL.path) else {
                throw AIToolError.resourceNotFound("书籍文件尚未下载到本地：《\(book.title)》。")
            }
            parsedBook = try await router.openBook(at: fileURL, chapterSplitRule: context.chapterSplitRule)
            bookTitle = book.title
        }

        let hits = router.searchBook(parsedBook, query: query, maxResults: input.maxResults)
        let dtos = hits.map {
            HitDTO(
                chapterIndex: $0.chapterIndex,
                chapterTitle: $0.chapterTitle,
                chapterHref: $0.chapterHref,
                characterOffset: $0.characterOffset,
                snippet: $0.snippet,
                pageIndex: $0.pageIndex
            )
        }

        let output = Output(
            bookId: input.bookId,
            bookTitle: bookTitle,
            query: query,
            hitCount: dtos.count,
            hits: dtos
        )
        return AIToolExecutionOutput(json: try AIToolJSON.encodeOutput(output))
    }
}

// MARK: - 5. Bookshelf Lookup (`bookshelf_lookup`)

public struct BookshelfLookupTool: NativeAITool {
    public let id = "bookshelf_lookup"
    public let displayName = "书架查询"
    public let description = "按关键词、分组 ID 或是否包含已删除书籍来查询用户书架上的书籍和分组。"

    public let parametersSchemaJSON = """
    {
      "type": "object",
      "properties": {
        "query": {
          "type": "string",
          "description": "可选的搜索关键词，用于匹配书名、作者或简介。"
        },
        "groupId": {
          "type": "integer",
          "description": "可选的分组 ID 过滤条件（0 表示未分组根目录）。"
        },
        "includeDeleted": {
          "type": "boolean",
          "description": "是否包含已软删除的书籍（默认为 false）。"
        },
        "limit": {
          "type": "integer",
          "description": "最多返回的书籍数量（默认 50，最大 200）。"
        }
      }
    }
    """

    private struct Input: Decodable {
        let query: String
        let groupId: Int64?
        let includeDeleted: Bool
        let limit: Int

        enum CodingKeys: String, CodingKey {
            case query
            case groupId, group_id
            case includeDeleted, include_deleted
            case limit
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            self.query = (try c.decodeIfPresent(String.self, forKey: .query)) ?? ""
            self.groupId = try c.decodeIfPresent(Int64.self, forKey: .groupId)
                ?? c.decodeIfPresent(Int64.self, forKey: .group_id)
            self.includeDeleted = try c.decodeIfPresent(Bool.self, forKey: .includeDeleted)
                ?? c.decodeIfPresent(Bool.self, forKey: .include_deleted)
                ?? false
            let rawLimit = try c.decodeIfPresent(Int.self, forKey: .limit) ?? 50
            self.limit = min(max(rawLimit, 1), 200)
        }
    }

    private struct GroupDTO: Encodable {
        let id: Int64
        let name: String
        let parentId: Int64?
    }

    private struct BookDTO: Encodable {
        let id: Int64
        let title: String
        let author: String
        let format: String
        let groupId: Int64
        let readingPercentage: Double
        let rating: Double
        let isDeleted: Bool
        let lastReadTime: Date?
    }

    private struct Output: Encodable {
        let totalMatched: Int
        let groups: [GroupDTO]
        let books: [BookDTO]
    }

    public init() {}

    public func execute(argumentsJSON: String, context: AIToolExecutionContext) async throws -> AIToolExecutionOutput {
        let input = try AIToolJSON.decodeInput(Input.self, from: argumentsJSON)
        let books = try await context.bookRepository.search(
            query: input.query,
            groupId: input.groupId,
            includeDeleted: input.includeDeleted
        )
        let groups = try await context.groupRepository.fetchAll(includeDeleted: false)

        let limitedBooks = Array(books.prefix(input.limit)).map {
            BookDTO(
                id: $0.id,
                title: $0.title,
                author: $0.author,
                format: $0.format.rawValue,
                groupId: $0.groupId,
                readingPercentage: $0.readingPercentage,
                rating: $0.rating,
                isDeleted: $0.isDeleted,
                lastReadTime: $0.lastReadTime
            )
        }
        let groupDTOs = groups.map { GroupDTO(id: $0.id, name: $0.name, parentId: $0.parentId) }

        let output = Output(totalMatched: books.count, groups: groupDTOs, books: limitedBooks)
        return AIToolExecutionOutput(json: try AIToolJSON.encodeOutput(output))
    }
}

// MARK: - 6. Bookshelf Organize (`bookshelf_organize`) + Transactional Apply Service

public struct BookshelfOrganizePlan: Codable, Hashable, Sendable {
    public struct BookSummary: Codable, Hashable, Sendable {
        public let id: Int64
        public let title: String
        public let author: String

        public init(id: Int64, title: String, author: String) {
            self.id = id
            self.title = title
            self.author = author
        }
    }

    public struct GroupPlanItem: Codable, Hashable, Sendable, Identifiable {
        public var id: String { "\(createNew ? "new" : "existing")_\(groupId ?? 0)_\(proposedName)" }
        public let groupId: Int64?
        public let createNew: Bool
        public let currentName: String?
        public let proposedName: String
        public let books: [BookSummary]

        public init(
            groupId: Int64?,
            createNew: Bool,
            currentName: String?,
            proposedName: String,
            books: [BookSummary]
        ) {
            self.groupId = groupId
            self.createNew = createNew
            self.currentName = currentName
            self.proposedName = proposedName
            self.books = books
        }
    }

    public let summary: String
    public let groups: [GroupPlanItem]
    public let ungroupedBooks: [BookSummary]
    public let cleanupGroupIds: [Int64]

    public init(
        summary: String,
        groups: [GroupPlanItem],
        ungroupedBooks: [BookSummary],
        cleanupGroupIds: [Int64]
    ) {
        self.summary = summary
        self.groups = groups
        self.ungroupedBooks = ungroupedBooks
        self.cleanupGroupIds = cleanupGroupIds
    }
}

public struct BookshelfOrganizeEnvelope: Codable, Hashable, Sendable {
    public let requiresConfirmation: Bool
    public let plan: BookshelfOrganizePlan

    public init(requiresConfirmation: Bool = true, plan: BookshelfOrganizePlan) {
        self.requiresConfirmation = requiresConfirmation
        self.plan = plan
    }
}

public struct BookshelfOrganizeApplyResult: Sendable, Equatable {
    public let createdGroupsCount: Int
    public let renamedGroupsCount: Int
    public let movedBooksCount: Int
    public let dissolvedGroupsCount: Int
}

public struct BookshelfOrganizeTool: NativeAITool {
    public let id = "bookshelf_organize"
    public let displayName = "书架整理"
    public let description = "生成书架分组整理方案（新建或重命名分组、移动书籍、解散空分组），需用户确认后才会写入数据库。"

    public let parametersSchemaJSON = """
    {
      "type": "object",
      "properties": {
        "groups": {
          "type": "array",
          "description": "目标分组及要归入该分组的书籍 ID 列表。",
          "items": {
            "type": "object",
            "required": ["bookIds"],
            "properties": {
              "groupId": {
                "type": "integer",
                "description": "已有分组 ID（新建分组时可省略或设 createNew=true）。"
              },
              "name": {
                "type": "string",
                "description": "分组名称（新建分组时必填）。"
              },
              "renameTo": {
                "type": "string",
                "description": "可选，将已有分组重命名为此名称。"
              },
              "createNew": {
                "type": "boolean",
                "description": "设为 true 表示新建分组。"
              },
              "bookIds": {
                "type": "array",
                "items": { "type": "integer" },
                "description": "归入该分组的书籍 ID 列表。"
              }
            }
          }
        },
        "ungroupedBookIds": {
          "type": "array",
          "items": { "type": "integer" },
          "description": "移回根目录（取消分组）的书籍 ID 列表。"
        },
        "cleanupGroupIds": {
          "type": "array",
          "items": { "type": "integer" },
          "description": "移动书籍后需要解散/删除的分组 ID 列表。"
        },
        "summary": {
          "type": "string",
          "description": "简短易懂的整理方案说明（简体中文）。"
        }
      }
    }
    """

    private struct GroupInput: Decodable {
        let groupId: Int64?
        let name: String?
        let renameTo: String?
        let createNew: Bool?
        let bookIds: [Int64]

        enum CodingKeys: String, CodingKey {
            case groupId, group_id
            case name
            case renameTo, rename_to
            case createNew, create_new
            case bookIds, book_ids
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            self.groupId = try c.decodeIfPresent(Int64.self, forKey: .groupId)
                ?? c.decodeIfPresent(Int64.self, forKey: .group_id)
            self.name = try c.decodeIfPresent(String.self, forKey: .name)
            self.renameTo = try c.decodeIfPresent(String.self, forKey: .renameTo)
                ?? c.decodeIfPresent(String.self, forKey: .rename_to)
            self.createNew = try c.decodeIfPresent(Bool.self, forKey: .createNew)
                ?? c.decodeIfPresent(Bool.self, forKey: .create_new)
            self.bookIds = try c.decodeIfPresent([Int64].self, forKey: .bookIds)
                ?? c.decodeIfPresent([Int64].self, forKey: .book_ids)
                ?? []
        }
    }

    private struct Input: Decodable {
        let groups: [GroupInput]
        let ungroupedBookIds: [Int64]
        let cleanupGroupIds: [Int64]
        let summary: String?

        enum CodingKeys: String, CodingKey {
            case groups
            case ungroupedBookIds, ungrouped_book_ids
            case cleanupGroupIds, cleanup_group_ids
            case summary
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            self.groups = try c.decodeIfPresent([GroupInput].self, forKey: .groups) ?? []
            self.ungroupedBookIds = try c.decodeIfPresent([Int64].self, forKey: .ungroupedBookIds)
                ?? c.decodeIfPresent([Int64].self, forKey: .ungrouped_book_ids)
                ?? []
            self.cleanupGroupIds = try c.decodeIfPresent([Int64].self, forKey: .cleanupGroupIds)
                ?? c.decodeIfPresent([Int64].self, forKey: .cleanup_group_ids)
                ?? []
            self.summary = try c.decodeIfPresent(String.self, forKey: .summary)
        }
    }

    public init() {}

    public func execute(argumentsJSON: String, context: AIToolExecutionContext) async throws -> AIToolExecutionOutput {
        let input = try AIToolJSON.decodeInput(Input.self, from: argumentsJSON)
        guard !input.groups.isEmpty || !input.ungroupedBookIds.isEmpty || !input.cleanupGroupIds.isEmpty else {
            throw AIToolError.invalidInput("未提供任何书架整理变更。")
        }

        // Validate no duplicate book assignments across groups & ungrouped list
        var seenBookIds: Set<Int64> = []
        for g in input.groups {
            for bid in g.bookIds {
                if !seenBookIds.insert(bid).inserted {
                    throw AIToolError.invalidInput("书籍 ID \(bid) 被重复分配到了多个目标分组。")
                }
            }
        }
        for bid in input.ungroupedBookIds {
            if !seenBookIds.insert(bid).inserted {
                throw AIToolError.invalidInput("书籍 ID \(bid) 同时出现在分组和未分组列表中。")
            }
        }

        // Resolve all referenced books
        var resolvedBooks: [Int64: Book] = [:]
        for bid in seenBookIds {
            guard let book = try await context.bookRepository.fetch(id: bid), !book.isDeleted else {
                throw AIToolError.resourceNotFound("书籍 ID \(bid) 不存在或已被删除。")
            }
            resolvedBooks[bid] = book
        }

        let existingGroups = try await context.groupRepository.fetchAll(includeDeleted: false)
        let groupById = Dictionary(uniqueKeysWithValues: existingGroups.map { ($0.id, $0) })

        var plannedGroups: [BookshelfOrganizePlan.GroupPlanItem] = []
        var activeGroupIds: Set<Int64> = []

        for g in input.groups {
            let existing = g.groupId.flatMap { groupById[$0] }
            let isNew = g.createNew ?? (existing == nil)

            if !isNew && existing == nil {
                throw AIToolError.resourceNotFound("分组 ID \(g.groupId ?? -1) 不存在，如需新建请设置 createNew=true。")
            }

            let targetName = (g.renameTo ?? g.name ?? existing?.name ?? "新建分组")
                .trimmingCharacters(in: .whitespacesAndNewlines)
            guard !targetName.isEmpty else {
                throw AIToolError.invalidInput("分组名称不能为空。")
            }

            if let eid = existing?.id, !isNew {
                activeGroupIds.insert(eid)
            }

            let bookSummaries = g.bookIds.compactMap { bid -> BookshelfOrganizePlan.BookSummary? in
                guard let b = resolvedBooks[bid] else { return nil }
                return BookshelfOrganizePlan.BookSummary(id: b.id, title: b.title, author: b.author)
            }

            plannedGroups.append(BookshelfOrganizePlan.GroupPlanItem(
                groupId: isNew ? nil : existing?.id,
                createNew: isNew,
                currentName: existing?.name,
                proposedName: targetName,
                books: bookSummaries
            ))
        }

        let ungrouped = input.ungroupedBookIds.compactMap { bid -> BookshelfOrganizePlan.BookSummary? in
            guard let b = resolvedBooks[bid] else { return nil }
            return BookshelfOrganizePlan.BookSummary(id: b.id, title: b.title, author: b.author)
        }

        let cleanupIds = Array(Set(input.cleanupGroupIds.filter { $0 > 0 && !activeGroupIds.contains($0) && groupById[$0] != nil })).sorted()

        let movedTotal = plannedGroups.reduce(0) { $0 + $1.books.count } + ungrouped.count
        let summaryText = (input.summary?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false)
            ? input.summary!.trimmingCharacters(in: .whitespacesAndNewlines)
            : "整理 \(movedTotal) 本书至 \(plannedGroups.count) 个分组\(cleanupIds.isEmpty ? "" : "，并解散 \(cleanupIds.count) 个空分组")。"

        let plan = BookshelfOrganizePlan(
            summary: summaryText,
            groups: plannedGroups,
            ungroupedBooks: ungrouped,
            cleanupGroupIds: cleanupIds
        )
        let envelope = BookshelfOrganizeEnvelope(requiresConfirmation: true, plan: plan)
        return AIToolExecutionOutput(
            json: try AIToolJSON.encodeOutput(envelope),
            requiresConfirmation: true
        )
    }

    /// Executes a user-confirmed `BookshelfOrganizePlan` atomically inside a SINGLE SQLite transaction!
    /// Fixes Anx Reader's non-transactional `applyPlan` bug where partial failures left the bookshelf corrupted.
    public static func applyPlan(
        _ plan: BookshelfOrganizePlan,
        database: DatabaseManager
    ) async throws -> BookshelfOrganizeApplyResult {
        let now = Date()
        return try await database.inTransaction { conn in
            var createdCount = 0
            var renamedCount = 0
            var movedCount = 0
            var dissolvedCount = 0

            for item in plan.groups {
                let destinationGroupId: Int64
                if item.createNew || item.groupId == nil {
                    destinationGroupId = try conn.insert(
                        """
                        INSERT INTO tb_groups (name, parent_id, is_deleted, create_time, update_time)
                        VALUES (?, 0, 0, ?, ?);
                        """,
                        arguments: [.text(item.proposedName), .from(now), .from(now)]
                    )
                    createdCount += 1
                } else if let existingId = item.groupId {
                    destinationGroupId = existingId
                    if existingId != 0 && item.proposedName != item.currentName {
                        try conn.execute(
                            "UPDATE tb_groups SET name = ?, update_time = ? WHERE id = ?;",
                            arguments: [.text(item.proposedName), .from(now), .integer(existingId)]
                        )
                        renamedCount += 1
                    }
                } else {
                    continue
                }

                for book in item.books {
                    try conn.execute(
                        "UPDATE tb_books SET group_id = ?, update_time = ? WHERE id = ?;",
                        arguments: [.integer(destinationGroupId), .from(now), .integer(book.id)]
                    )
                    movedCount += 1
                }
            }

            for book in plan.ungroupedBooks {
                try conn.execute(
                    "UPDATE tb_books SET group_id = 0, update_time = ? WHERE id = ?;",
                    arguments: [.from(now), .integer(book.id)]
                )
                movedCount += 1
            }

            for groupId in plan.cleanupGroupIds where groupId > 0 {
                // Move any remaining books & child folders to root before soft-deleting folder
                try conn.execute(
                    "UPDATE tb_books SET group_id = 0, update_time = ? WHERE group_id = ?;",
                    arguments: [.from(now), .integer(groupId)]
                )
                try conn.execute(
                    "UPDATE tb_groups SET parent_id = 0, update_time = ? WHERE parent_id = ?;",
                    arguments: [.from(now), .integer(groupId)]
                )
                try conn.execute(
                    "UPDATE tb_groups SET is_deleted = 1, update_time = ? WHERE id = ?;",
                    arguments: [.from(now), .integer(groupId)]
                )
                dissolvedCount += 1
            }

            return BookshelfOrganizeApplyResult(
                createdGroupsCount: createdCount,
                renamedGroupsCount: renamedCount,
                movedBooksCount: movedCount,
                dissolvedGroupsCount: dissolvedCount
            )
        }
    }
}

// MARK: - 7. Notes Search (`notes_search`)

public struct NotesSearchTool: NativeAITool {
    public let id = "notes_search"
    public let displayName = "笔记搜索"
    public let description = "在全部书籍或指定书籍中搜索高亮、下划线、书签和读者批注。"

    public let parametersSchemaJSON = """
    {
      "type": "object",
      "properties": {
        "query": {
          "type": "string",
          "description": "可选的搜索文本，匹配摘录内容、章节标题或读者想法。"
        },
        "bookId": {
          "type": "integer",
          "description": "可选，限定搜索的书籍 ID。"
        },
        "types": {
          "type": "array",
          "items": { "type": "string" },
          "description": "可选的笔记类型过滤：highlight、underline、wave、bookmark。"
        },
        "limit": {
          "type": "integer",
          "description": "最多返回的笔记数量（默认 40，最大 200）。"
        }
      }
    }
    """

    private struct Input: Decodable {
        let query: String
        let bookId: Int64?
        let types: [String]?
        let limit: Int

        enum CodingKeys: String, CodingKey {
            case query
            case bookId, book_id
            case types
            case limit
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            self.query = try c.decodeIfPresent(String.self, forKey: .query) ?? ""
            self.bookId = try c.decodeIfPresent(Int64.self, forKey: .bookId)
                ?? c.decodeIfPresent(Int64.self, forKey: .book_id)
            self.types = try c.decodeIfPresent([String].self, forKey: .types)
            let rawLimit = try c.decodeIfPresent(Int.self, forKey: .limit) ?? 40
            self.limit = min(max(rawLimit, 1), 200)
        }
    }

    private struct NoteDTO: Encodable {
        let id: Int64
        let bookId: Int64
        let bookTitle: String?
        let chapter: String
        let type: String
        let colorHex: String
        let content: String
        let readerNote: String?
        let updateTime: Date
    }

    private struct Output: Encodable {
        let totalMatched: Int
        let notes: [NoteDTO]
    }

    public init() {}

    public func execute(argumentsJSON: String, context: AIToolExecutionContext) async throws -> AIToolExecutionOutput {
        let input = try AIToolJSON.decodeInput(Input.self, from: argumentsJSON)
        let parsedTypes = input.types?.map { BookNoteType.from($0) }
        let matched = try await context.noteRepository.search(
            query: input.query,
            bookId: input.bookId,
            types: parsedTypes
        )

        let books = try await context.bookRepository.fetchAll(includeDeleted: true)
        let titlesById = Dictionary(uniqueKeysWithValues: books.map { ($0.id, $0.title) })

        let limited = Array(matched.prefix(input.limit)).map { note in
            NoteDTO(
                id: note.id,
                bookId: note.bookId,
                bookTitle: titlesById[note.bookId],
                chapter: note.chapter,
                type: note.type.rawValue,
                colorHex: note.colorHex,
                content: note.content,
                readerNote: note.readerNote,
                updateTime: note.updateTime
            )
        }

        let output = Output(totalMatched: matched.count, notes: limited)
        return AIToolExecutionOutput(json: try AIToolJSON.encodeOutput(output))
    }
}

// MARK: - 8. Reading History (`reading_history`)

public struct ReadingHistoryTool: NativeAITool {
    public let id = "reading_history"
    public let displayName = "阅读记录"
    public let description = "查询每日阅读时长、累计阅读时长与连续阅读天数，支持按书籍 ID 或日期范围筛选。"

    public let parametersSchemaJSON = """
    {
      "type": "object",
      "properties": {
        "bookId": {
          "type": "integer",
          "description": "可选，查询单本书籍的阅读历史。"
        },
        "fromDate": {
          "type": "string",
          "description": "可选，起始日期（含），格式为 YYYY-MM-DD。"
        },
        "toDate": {
          "type": "string",
          "description": "可选，结束日期（含），格式为 YYYY-MM-DD。"
        },
        "limit": {
          "type": "integer",
          "description": "最多返回的每日记录条数（默认 60，最大 365）。"
        }
      }
    }
    """

    private struct Input: Decodable {
        let bookId: Int64?
        let fromDate: String?
        let toDate: String?
        let limit: Int

        enum CodingKeys: String, CodingKey {
            case bookId, book_id
            case fromDate, from_date, startDate, start_date
            case toDate, to_date, endDate, end_date
            case limit
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            self.bookId = try c.decodeIfPresent(Int64.self, forKey: .bookId)
                ?? c.decodeIfPresent(Int64.self, forKey: .book_id)
            self.fromDate = try c.decodeIfPresent(String.self, forKey: .fromDate)
                ?? c.decodeIfPresent(String.self, forKey: .from_date)
                ?? c.decodeIfPresent(String.self, forKey: .startDate)
                ?? c.decodeIfPresent(String.self, forKey: .start_date)
            self.toDate = try c.decodeIfPresent(String.self, forKey: .toDate)
                ?? c.decodeIfPresent(String.self, forKey: .to_date)
                ?? c.decodeIfPresent(String.self, forKey: .endDate)
                ?? c.decodeIfPresent(String.self, forKey: .end_date)
            let rawLimit = try c.decodeIfPresent(Int.self, forKey: .limit) ?? 60
            self.limit = min(max(rawLimit, 1), 365)
        }
    }

    private struct EntryDTO: Encodable {
        let bookId: Int64
        let bookTitle: String?
        let date: String
        let seconds: Int
    }

    private struct Output: Encodable {
        let totalSeconds: Int
        let entryCount: Int
        let currentStreakDays: Int
        let longestStreakDays: Int
        let totalReadingDays: Int
        let entries: [EntryDTO]
    }

    public init() {}

    public func execute(argumentsJSON: String, context: AIToolExecutionContext) async throws -> AIToolExecutionOutput {
        let input = try AIToolJSON.decodeInput(Input.self, from: argumentsJSON)
        let records = try await context.readingTimeRepository.fetch(
            from: input.fromDate,
            to: input.toDate,
            bookId: input.bookId
        )
        let streak = try await context.readingTimeRepository.streakInfo()
        let books = try await context.bookRepository.fetchAll(includeDeleted: true)
        let titlesById = Dictionary(uniqueKeysWithValues: books.map { ($0.id, $0.title) })

        let totalSec = records.reduce(0) { $0 + $1.seconds }
        let entries = Array(records.prefix(input.limit)).map {
            EntryDTO(
                bookId: $0.bookId,
                bookTitle: titlesById[$0.bookId],
                date: $0.dateString,
                seconds: $0.seconds
            )
        }

        let output = Output(
            totalSeconds: totalSec,
            entryCount: records.count,
            currentStreakDays: streak.currentStreakDays,
            longestStreakDays: streak.longestStreakDays,
            totalReadingDays: streak.totalReadingDays,
            entries: entries
        )
        return AIToolExecutionOutput(json: try AIToolJSON.encodeOutput(output))
    }
}
