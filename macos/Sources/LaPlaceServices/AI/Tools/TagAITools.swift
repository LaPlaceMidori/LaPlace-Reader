import Foundation
import LaPlaceCore

// MARK: - 13. Tags List (`tags_list`)

public struct TagsListTool: NativeAITool {
    public let id = "tags_list"
    public let displayName = "标签列表"
    public let description = "列出书库中所有标签及其 ID、颜色（RGB 与十六进制）和关联书籍数量。"

    public let parametersSchemaJSON = """
    {
      "type": "object",
      "properties": {
        "query": {
          "type": "string",
          "description": "可选，按标签名称不区分大小写进行模糊筛选。"
        }
      }
    }
    """

    private struct Input: Decodable {
        let query: String?
    }

    private struct TagDTO: Encodable {
        let id: Int64
        let name: String
        let colorRGB: Int
        let colorHex: String
        let bookCount: Int
    }

    private struct Output: Encodable {
        let totalCount: Int
        let tags: [TagDTO]
    }

    public init() {}

    public func execute(argumentsJSON: String, context: AIToolExecutionContext) async throws -> AIToolExecutionOutput {
        let input = try AIToolJSON.decodeInput(Input.self, from: argumentsJSON)
        let trimmedQuery = input.query?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let tags: [BookTag]
        if trimmedQuery.isEmpty {
            tags = try await context.tagRepository.fetchAll()
        } else {
            tags = try await context.tagRepository.search(query: trimmedQuery)
        }

        var dtos: [TagDTO] = []
        dtos.reserveCapacity(tags.count)
        for tag in tags {
            let bookIds = try await context.tagRepository.fetchBookIds(forTagId: tag.id)
            dtos.append(TagDTO(
                id: tag.id,
                name: tag.name,
                colorRGB: tag.colorRGB,
                colorHex: tag.colorHex,
                bookCount: bookIds.count
            ))
        }

        let output = Output(totalCount: dtos.count, tags: dtos)
        return AIToolExecutionOutput(json: try AIToolJSON.encodeOutput(output))
    }
}

// MARK: - 14. Books Tags List (`books_tags_list`)

public struct BooksTagsListTool: NativeAITool {
    public let id = "books_tags_list"
    public let displayName = "书籍标签查询"
    public let description = "列出书籍及其关联的标签。当未提供 bookIds 或为空时，返回全部未删除书籍的标签。"

    public let parametersSchemaJSON = """
    {
      "type": "object",
      "properties": {
        "bookIds": {
          "type": "array",
          "items": { "type": "integer" },
          "description": "可选，指定要查询的书籍 ID 列表；省略或传空数组将查询全部书籍。"
        }
      }
    }
    """

    private struct Input: Decodable {
        let bookIds: [Int64]?

        enum CodingKeys: String, CodingKey {
            case bookIds
            case book_ids
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            let camel = try c.decodeIfPresent([Int64].self, forKey: .bookIds)
            let snake = try c.decodeIfPresent([Int64].self, forKey: .book_ids)
            self.bookIds = camel ?? snake
        }
    }

    private struct TagRefDTO: Encodable {
        let id: Int64
        let name: String
        let colorHex: String
    }

    private struct BookTagsDTO: Encodable {
        let bookId: Int64
        let title: String
        let author: String
        let tags: [TagRefDTO]
    }

    private struct Output: Encodable {
        let totalBooks: Int
        let books: [BookTagsDTO]
    }

    public init() {}

    public func execute(argumentsJSON: String, context: AIToolExecutionContext) async throws -> AIToolExecutionOutput {
        let input = try AIToolJSON.decodeInput(Input.self, from: argumentsJSON)
        let requestedIds: [Int64] = (input.bookIds ?? []).filter { $0 > 0 }

        // FIX: When `bookIds` is omitted or empty, properly fetch ALL non-deleted books!
        let targetBooks: [Book]
        let tagMap: [Int64: [BookTag]]
        if requestedIds.isEmpty {
            targetBooks = try await context.bookRepository.fetchAll(includeDeleted: false)
            tagMap = try await context.tagRepository.fetchBookIdToTagsMap(bookIds: nil)
        } else {
            var found: [Book] = []
            for id in requestedIds {
                if let book = try await context.bookRepository.fetch(id: id), !book.isDeleted {
                    found.append(book)
                }
            }
            targetBooks = found
            tagMap = try await context.tagRepository.fetchBookIdToTagsMap(bookIds: found.map(\.id))
        }

        let entries = targetBooks.map { book -> BookTagsDTO in
            let tags = (tagMap[book.id] ?? []).map {
                TagRefDTO(id: $0.id, name: $0.name, colorHex: $0.colorHex)
            }
            return BookTagsDTO(bookId: book.id, title: book.title, author: book.author, tags: tags)
        }

        let output = Output(totalBooks: entries.count, books: entries)
        return AIToolExecutionOutput(json: try AIToolJSON.encodeOutput(output))
    }
}

// MARK: - 15. Apply Book Tags (`apply_book_tags`) + Transactional Apply Service

public struct ApplyBookTagsPlan: Codable, Hashable, Sendable {
    public struct TagDraft: Codable, Hashable, Sendable {
        public let name: String
        public let colorRGB: Int
        public let colorHex: String

        public init(name: String, colorRGB: Int) {
            self.name = name
            self.colorRGB = colorRGB & 0x00FFFFFF
            self.colorHex = String(format: "#%06X", colorRGB & 0x00FFFFFF)
        }
    }

    public struct TagUpdateDraft: Codable, Hashable, Sendable {
        public let id: Int64
        public let name: String?
        public let colorRGB: Int?
        public let colorHex: String?

        public init(id: Int64, name: String?, colorRGB: Int?) {
            self.id = id
            self.name = name
            self.colorRGB = colorRGB.map { $0 & 0x00FFFFFF }
            self.colorHex = colorRGB.map { String(format: "#%06X", $0 & 0x00FFFFFF) }
        }
    }

    public struct TagMergeDraft: Codable, Hashable, Sendable {
        public let sourceId: Int64
        public let targetId: Int64

        public init(sourceId: Int64, targetId: Int64) {
            self.sourceId = sourceId
            self.targetId = targetId
        }
    }

    public struct BookTagAssignment: Codable, Hashable, Sendable {
        public let bookId: Int64
        public let bookTitle: String
        public let finalTags: [TagDraft]
        public let addedTags: [String]
        public let removedTags: [String]

        public init(
            bookId: Int64,
            bookTitle: String,
            finalTags: [TagDraft],
            addedTags: [String],
            removedTags: [String]
        ) {
            self.bookId = bookId
            self.bookTitle = bookTitle
            self.finalTags = finalTags
            self.addedTags = addedTags
            self.removedTags = removedTags
        }
    }

    public struct ConflictItem: Codable, Hashable, Sendable {
        public let type: String
        public let message: String

        public init(type: String, message: String) {
            self.type = type
            self.message = message
        }
    }

    public let createTags: [TagDraft]
    public let updateTags: [TagUpdateDraft]
    public let mergeTags: [TagMergeDraft]
    public let books: [BookTagAssignment]
    public let conflicts: [ConflictItem]

    public init(
        createTags: [TagDraft],
        updateTags: [TagUpdateDraft],
        mergeTags: [TagMergeDraft],
        books: [BookTagAssignment],
        conflicts: [ConflictItem]
    ) {
        self.createTags = createTags
        self.updateTags = updateTags
        self.mergeTags = mergeTags
        self.books = books
        self.conflicts = conflicts
    }
}

public struct ApplyBookTagsEnvelope: Codable, Hashable, Sendable {
    public let requiresConfirmation: Bool
    public let plan: ApplyBookTagsPlan

    public init(requiresConfirmation: Bool = true, plan: ApplyBookTagsPlan) {
        self.requiresConfirmation = requiresConfirmation
        self.plan = plan
    }
}

public struct ApplyBookTagsResult: Sendable, Equatable {
    public let createdTagsCount: Int
    public let updatedTagsCount: Int
    public let mergedTagsCount: Int
    public let updatedBooksCount: Int
}

public struct ApplyBookTagsTool: NativeAITool {
    public let id = "apply_book_tags"
    public let displayName = "应用书籍标签"
    public let description = "生成新建/更新标签以及为书籍分配标签的方案，需用户明确确认后才会写入数据库。"

    public let parametersSchemaJSON = """
    {
      "type": "object",
      "properties": {
        "books": {
          "type": "array",
          "items": {
            "type": "object",
            "required": ["bookId", "tags"],
            "properties": {
              "bookId": { "type": "integer" },
              "bookTitle": { "type": "string" },
              "tags": {
                "type": "array",
                "items": { "type": "string" },
                "description": "要为该书籍设置的最终标签名称列表。"
              }
            }
          }
        },
        "createTags": {
          "type": "array",
          "items": {
            "type": "object",
            "required": ["name"],
            "properties": {
              "name": { "type": "string" },
              "rgb": {
                "type": "string",
                "description": "十六进制 RGB 颜色字符串（例如 '#33AA77' 或 '0x33AA77'）。"
              }
            }
          }
        },
        "updateTags": {
          "type": "array",
          "items": {
            "type": "object",
            "required": ["id"],
            "properties": {
              "id": { "type": "integer" },
              "name": { "type": "string" },
              "rgb": {
                "type": "string",
                "description": "十六进制 RGB 颜色字符串（例如 '#33AA77' 或 '0x33AA77'）。"
              }
            }
          }
        }
      }
    }
    """

    private struct BookRequestInput: Decodable {
        let bookId: Int64
        let bookTitle: String?
        let tags: [String]

        enum CodingKeys: String, CodingKey {
            case bookId, book_id, bookTitle, book_title, tags
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            if let bid = try c.decodeIfPresent(Int64.self, forKey: .bookId) {
                self.bookId = bid
            } else if let snake = try c.decodeIfPresent(Int64.self, forKey: .book_id) {
                self.bookId = snake
            } else {
                throw DecodingError.keyNotFound(CodingKeys.bookId, .init(codingPath: c.codingPath, debugDescription: "Missing bookId"))
            }
            self.bookTitle = try c.decodeIfPresent(String.self, forKey: .bookTitle)
                ?? c.decodeIfPresent(String.self, forKey: .book_title)
            self.tags = try c.decodeIfPresent([String].self, forKey: .tags) ?? []
        }
    }

    private struct CreateTagInput: Decodable {
        let name: String
        let rgb: FlexibleRGBColor?
    }

    private struct UpdateTagInput: Decodable {
        let id: Int64
        let name: String?
        let rgb: FlexibleRGBColor?
    }

    private struct Input: Decodable {
        let books: [BookRequestInput]
        let createTags: [CreateTagInput]
        let updateTags: [UpdateTagInput]

        enum CodingKeys: String, CodingKey {
            case books
            case createTags, create_tags
            case updateTags, update_tags
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            self.books = try c.decodeIfPresent([BookRequestInput].self, forKey: .books) ?? []
            self.createTags = try c.decodeIfPresent([CreateTagInput].self, forKey: .createTags)
                ?? c.decodeIfPresent([CreateTagInput].self, forKey: .create_tags)
                ?? []
            self.updateTags = try c.decodeIfPresent([UpdateTagInput].self, forKey: .updateTags)
                ?? c.decodeIfPresent([UpdateTagInput].self, forKey: .update_tags)
                ?? []
        }
    }

    public init() {}

    public func execute(argumentsJSON: String, context: AIToolExecutionContext) async throws -> AIToolExecutionOutput {
        let input = try AIToolJSON.decodeInput(Input.self, from: argumentsJSON)

        let existingTags = try await context.tagRepository.fetchAll()
        var existingByLowerName: [String: BookTag] = [:]
        var existingById: [Int64: BookTag] = [:]
        for tag in existingTags {
            existingByLowerName[tag.name.lowercased()] = tag
            existingById[tag.id] = tag
        }

        var createMap: [String: ApplyBookTagsPlan.TagDraft] = [:]
        var updatePlans: [ApplyBookTagsPlan.TagUpdateDraft] = []
        var mergePlans: [ApplyBookTagsPlan.TagMergeDraft] = []
        var bookPlans: [ApplyBookTagsPlan.BookTagAssignment] = []
        var conflicts: [ApplyBookTagsPlan.ConflictItem] = []

        // 1. Plan tag updates & potential merges
        for upd in input.updateTags {
            guard let existing = existingById[upd.id] else {
                conflicts.append(.init(type: "missing_tag", message: "未找到 ID 为 \(upd.id) 的标签。"))
                continue
            }
            let trimmedName = upd.name?.trimmingCharacters(in: .whitespacesAndNewlines)
            var targetId = existing.id
            if let trimmedName, !trimmedName.isEmpty,
               let collision = existingByLowerName[trimmedName.lowercased()],
               collision.id != existing.id {
                mergePlans.append(.init(sourceId: existing.id, targetId: collision.id))
                targetId = collision.id
            }
            updatePlans.append(.init(
                id: targetId,
                name: (trimmedName?.isEmpty == false) ? trimmedName : nil,
                colorRGB: upd.rgb?.rgb
            ))
        }

        // 2. Plan explicit tag creations
        for create in input.createTags {
            let trimmedName = create.name.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmedName.isEmpty else { continue }
            let color = create.rgb?.rgb ?? AIToolJSON.deterministicTagColorRGB(for: trimmedName)
            createMap[trimmedName.lowercased()] = ApplyBookTagsPlan.TagDraft(name: trimmedName, colorRGB: color)
        }

        // 3. Plan per-book tag assignments
        for bookReq in input.books {
            guard let foundBook = try await context.bookRepository.fetch(id: bookReq.bookId),
                  !foundBook.isDeleted else {
                conflicts.append(.init(
                    type: "missing_book",
                    message: "未找到 ID 为 \(bookReq.bookId)（\(bookReq.bookTitle ?? "未知书名")）的书籍或已被删除。"
                ))
                continue
            }

            var seenLower: Set<String> = []
            var desiredNames: [String] = []
            for rawTag in bookReq.tags {
                let clean = rawTag.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !clean.isEmpty else { continue }
                let lower = clean.lowercased()
                if !seenLower.contains(lower) {
                    seenLower.insert(lower)
                    desiredNames.append(clean)
                }
            }

            let currentTags = try await context.tagRepository.fetchTags(forBookId: foundBook.id)
            let currentLowerSet = Set(currentTags.map { $0.name.lowercased() })

            for name in desiredNames {
                let lower = name.lowercased()
                if existingByLowerName[lower] == nil && createMap[lower] == nil {
                    let color = AIToolJSON.deterministicTagColorRGB(for: name)
                    createMap[lower] = ApplyBookTagsPlan.TagDraft(name: name, colorRGB: color)
                }
            }

            let added = desiredNames.filter { !currentLowerSet.contains($0.lowercased()) }
            let removed = currentTags.filter { !seenLower.contains($0.name.lowercased()) }.map(\.name)
            let finalTagDrafts = desiredNames.map { name -> ApplyBookTagsPlan.TagDraft in
                let lower = name.lowercased()
                let color = createMap[lower]?.colorRGB
                    ?? existingByLowerName[lower]?.colorRGB
                    ?? AIToolJSON.deterministicTagColorRGB(for: name)
                return ApplyBookTagsPlan.TagDraft(name: name, colorRGB: color)
            }

            bookPlans.append(ApplyBookTagsPlan.BookTagAssignment(
                bookId: foundBook.id,
                bookTitle: foundBook.title,
                finalTags: finalTagDrafts,
                addedTags: added,
                removedTags: removed
            ))
        }

        let plan = ApplyBookTagsPlan(
            createTags: createMap.values.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending },
            updateTags: updatePlans,
            mergeTags: mergePlans,
            books: bookPlans,
            conflicts: conflicts
        )

        let envelope = ApplyBookTagsEnvelope(requiresConfirmation: true, plan: plan)
        return AIToolExecutionOutput(
            json: try AIToolJSON.encodeOutput(envelope),
            requiresConfirmation: true
        )
    }

    /// Atomically applies an `ApplyBookTagsPlan` inside a SINGLE SQLite transaction!
    public static func applyPlan(
        _ plan: ApplyBookTagsPlan,
        database: DatabaseManager
    ) async throws -> ApplyBookTagsResult {
        try await database.inTransaction { conn in
            var createdCount = 0
            var updatedCount = 0
            var mergedCount = 0
            var updatedBooksCount = 0

            // 1. Merge colliding tags first
            for merge in plan.mergeTags where merge.sourceId != merge.targetId {
                try conn.execute(
                    """
                    INSERT OR IGNORE INTO tb_book_tags (book_id, tag_id)
                    SELECT book_id, ? FROM tb_book_tags WHERE tag_id = ?;
                    """,
                    arguments: [.integer(merge.targetId), .integer(merge.sourceId)]
                )
                try conn.execute(
                    "DELETE FROM tb_book_tags WHERE tag_id = ?;",
                    arguments: [.integer(merge.sourceId)]
                )
                try conn.execute(
                    "DELETE FROM tb_tags WHERE id = ?;",
                    arguments: [.integer(merge.sourceId)]
                )
                mergedCount += 1
            }

            // 2. Update existing tags
            for upd in plan.updateTags {
                var sets: [String] = []
                var args: [SQLiteValue] = []
                if let name = upd.name, !name.isEmpty {
                    sets.append("name = ?")
                    args.append(.text(name))
                }
                if let color = upd.colorRGB {
                    sets.append("color_rgb = ?")
                    args.append(.integer(Int64(color & 0x00FFFFFF)))
                }
                if !sets.isEmpty {
                    args.append(.integer(upd.id))
                    try conn.execute(
                        "UPDATE tb_tags SET \(sets.joined(separator: ", ")) WHERE id = ?;",
                        arguments: args
                    )
                    updatedCount += 1
                }
            }

            // 3. Create new tags (upsert by name case-insensitively)
            for draft in plan.createTags {
                let existing = try conn.queryOne(
                    "SELECT id FROM tb_tags WHERE name = ? COLLATE NOCASE LIMIT 1;",
                    arguments: [.text(draft.name)]
                )
                if let existingId = existing?.int64("id") {
                    try conn.execute(
                        "UPDATE tb_tags SET color_rgb = ? WHERE id = ?;",
                        arguments: [.integer(Int64(draft.colorRGB & 0x00FFFFFF)), .integer(existingId)]
                    )
                } else {
                    _ = try conn.insert(
                        "INSERT INTO tb_tags (name, color_rgb) VALUES (?, ?);",
                        arguments: [.text(draft.name), .integer(Int64(draft.colorRGB & 0x00FFFFFF))]
                    )
                    createdCount += 1
                }
            }

            // 4. Replace each book's tag assignments cleanly
            for bookPlan in plan.books {
                try conn.execute(
                    "DELETE FROM tb_book_tags WHERE book_id = ?;",
                    arguments: [.integer(bookPlan.bookId)]
                )
                for tagDraft in bookPlan.finalTags {
                    let row = try conn.queryOne(
                        "SELECT id FROM tb_tags WHERE name = ? COLLATE NOCASE LIMIT 1;",
                        arguments: [.text(tagDraft.name)]
                    )
                    let tagId: Int64
                    if let existingId = row?.int64("id") {
                        tagId = existingId
                    } else {
                        tagId = try conn.insert(
                            "INSERT INTO tb_tags (name, color_rgb) VALUES (?, ?);",
                            arguments: [.text(tagDraft.name), .integer(Int64(tagDraft.colorRGB & 0x00FFFFFF))]
                        )
                        createdCount += 1
                    }
                    try conn.execute(
                        "INSERT OR IGNORE INTO tb_book_tags (book_id, tag_id) VALUES (?, ?);",
                        arguments: [.integer(bookPlan.bookId), .integer(tagId)]
                    )
                }
                updatedBooksCount += 1
            }

            return ApplyBookTagsResult(
                createdTagsCount: createdCount,
                updatedTagsCount: updatedCount,
                mergedTagsCount: mergedCount,
                updatedBooksCount: updatedBooksCount
            )
        }
    }
}
