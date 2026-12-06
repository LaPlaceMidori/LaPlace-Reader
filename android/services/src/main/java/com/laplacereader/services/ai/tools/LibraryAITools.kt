package com.laplacereader.services.ai.tools

import android.content.ContentValues
import com.laplacereader.core.database.LaPlaceDatabaseHelper
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.Iso8601DateHelper
import com.laplacereader.core.model.NoteType
import com.laplacereader.engine.parser.BookEngineRouter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

// MARK: - 4. Book Content Search (`book_content_search`)

class BookContentSearchTool : NativeAITool {
    override val id: String = "book_content_search"
    override val displayName: String = "书内全文搜索"
    override val description: String =
        "在书库中的指定书籍内进行原生全文搜索（支持 EPUB、PDF、TXT、FB2、MOBI、AZW3）。"

    override val parametersSchemaJson: String = """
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
    """.trimIndent()

    @Serializable
    private data class HitDto(
        val chapterIndex: Int,
        val chapterTitle: String,
        val chapterHref: String,
        val characterOffset: Int,
        val snippet: String,
        val pageIndex: Int? = null
    )

    @Serializable
    private data class Output(
        val bookId: Long,
        val bookTitle: String,
        val query: String,
        val hitCount: Int,
        val hits: List<HitDto>
    )

    override suspend fun execute(
        argumentsJson: String,
        context: AIToolExecutionContext
    ): AIToolExecutionOutput {
        val obj = AIToolJson.parseObject(argumentsJson)
        val bookId = AIToolJson.longArg(obj, "bookId", "book_id")
            ?: throw AIToolError.InvalidInput("缺少必需参数 bookId。")
        val query = AIToolJson.stringArg(obj, "query", "keyword")?.trim().orEmpty()
        if (query.isEmpty()) {
            throw AIToolError.InvalidInput("搜索关键词不能为空。")
        }
        val maxResults = (AIToolJson.intArg(obj, "maxResults", "max_results", "limit") ?: 20)
            .coerceIn(1, 100)

        val active = context.readingContextStore.current()
        val parsedBook = if (active != null && active.book.id == bookId) {
            active.parsedBook
        } else {
            val bookRepo = context.requireBookRepository()
            val storage = context.requireStorage()
            val book = bookRepo.fetch(bookId)?.takeIf { !it.isDeleted }
                ?: throw AIToolError.ResourceNotFound("未找到 ID 为 $bookId 的书籍。")
            val bookFile = book.resolvedFile(storage)
            if (!bookFile.exists()) {
                throw AIToolError.ResourceNotFound("书籍文件尚未下载到本地：《${book.title}》。")
            }
            BookEngineRouter.openBook(bookFile, context.chapterSplitRule)
        }
        val bookTitle = if (active != null && active.book.id == bookId) {
            active.book.title
        } else {
            parsedBook.title
        }

        val hits = BookEngineRouter.search(parsedBook, query, maxResults)
        val dtos = hits.map {
            HitDto(
                chapterIndex = it.chapterIndex,
                chapterTitle = it.chapterTitle,
                chapterHref = it.chapterHref,
                characterOffset = it.characterOffset,
                snippet = it.snippet,
                pageIndex = it.pageIndex
            )
        }
        val output = Output(
            bookId = bookId,
            bookTitle = bookTitle,
            query = query,
            hitCount = dtos.size,
            hits = dtos
        )
        return AIToolExecutionOutput(json = AIToolJson.encodeOutput(output))
    }
}

// MARK: - 5. Bookshelf Lookup (`bookshelf_lookup`)

class BookshelfLookupTool : NativeAITool {
    override val id: String = "bookshelf_lookup"
    override val displayName: String = "书架查询"
    override val description: String =
        "按关键词、分组 ID 或是否包含已删除书籍来查询用户书架上的书籍和分组。"

    override val parametersSchemaJson: String = """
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
    """.trimIndent()

    @Serializable
    private data class GroupDto(
        val id: Long,
        val name: String,
        val parentId: Long? = null
    )

    @Serializable
    private data class BookDto(
        val id: Long,
        val title: String,
        val author: String,
        val format: String,
        val groupId: Long,
        val readingPercentage: Double,
        val rating: Double,
        val isDeleted: Boolean,
        val lastReadTime: String? = null
    )

    @Serializable
    private data class Output(
        val totalMatched: Int,
        val groups: List<GroupDto>,
        val books: List<BookDto>
    )

    override suspend fun execute(
        argumentsJson: String,
        context: AIToolExecutionContext
    ): AIToolExecutionOutput {
        val obj = AIToolJson.parseObject(argumentsJson)
        val query = AIToolJson.stringArg(obj, "query").orEmpty()
        val groupId = AIToolJson.longArg(obj, "groupId", "group_id")
        val includeDeleted = AIToolJson.boolArg(obj, "includeDeleted", "include_deleted") ?: false
        val limit = (AIToolJson.intArg(obj, "limit") ?: 50).coerceIn(1, 200)

        val books = context.requireBookRepository().search(
            query = query,
            groupId = groupId,
            includeDeleted = includeDeleted
        )
        val groups = context.requireGroupRepository().fetchAll(includeDeleted = false)

        val output = Output(
            totalMatched = books.size,
            groups = groups.map { GroupDto(id = it.id, name = it.name, parentId = it.parentId) },
            books = books.take(limit).map {
                BookDto(
                    id = it.id,
                    title = it.title,
                    author = it.author,
                    format = it.format.rawValue,
                    groupId = it.groupId,
                    readingPercentage = it.readingPercentage,
                    rating = it.rating,
                    isDeleted = it.isDeleted,
                    lastReadTime = it.lastReadTime?.let { ts -> Iso8601DateHelper.format(ts) }
                )
            }
        )
        return AIToolExecutionOutput(json = AIToolJson.encodeOutput(output))
    }
}

// MARK: - 6. Bookshelf Organize (`bookshelf_organize`) + Transactional Apply Service

@Serializable
data class BookshelfOrganizePlan(
    val summary: String,
    val groups: List<GroupPlanItem>,
    val ungroupedBooks: List<BookSummary>,
    val cleanupGroupIds: List<Long>
) {
    @Serializable
    data class BookSummary(
        val id: Long,
        val title: String,
        val author: String
    )

    @Serializable
    data class GroupPlanItem(
        val groupId: Long? = null,
        val createNew: Boolean,
        val currentName: String? = null,
        val proposedName: String,
        val books: List<BookSummary>
    ) {
        val stableId: String
            get() = "${if (createNew) "new" else "existing"}_${groupId ?: 0L}_$proposedName"
    }
}

@Serializable
data class BookshelfOrganizeEnvelope(
    val requiresConfirmation: Boolean = true,
    val plan: BookshelfOrganizePlan
)

data class BookshelfOrganizeApplyResult(
    val createdGroupsCount: Int,
    val renamedGroupsCount: Int,
    val movedBooksCount: Int,
    val dissolvedGroupsCount: Int
)

class BookshelfOrganizeTool : NativeAITool {
    override val id: String = "bookshelf_organize"
    override val displayName: String = "书架整理"
    override val description: String =
        "生成书架分组整理方案（新建或重命名分组、移动书籍、解散空分组），需用户确认后才会写入数据库。"

    override val parametersSchemaJson: String = """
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
    """.trimIndent()

    private data class GroupInput(
        val groupId: Long?,
        val name: String?,
        val renameTo: String?,
        val createNew: Boolean?,
        val bookIds: List<Long>
    )

    override suspend fun execute(
        argumentsJson: String,
        context: AIToolExecutionContext
    ): AIToolExecutionOutput {
        val obj = AIToolJson.parseObject(argumentsJson)
        val groupsArr = obj["groups"] as? JsonArray
        val groupInputs = groupsArr?.mapNotNull { elem ->
            val gObj = elem as? JsonObject ?: return@mapNotNull null
            GroupInput(
                groupId = AIToolJson.longArg(gObj, "groupId", "group_id"),
                name = AIToolJson.stringArg(gObj, "name"),
                renameTo = AIToolJson.stringArg(gObj, "renameTo", "rename_to"),
                createNew = AIToolJson.boolArg(gObj, "createNew", "create_new"),
                bookIds = AIToolJson.longListArg(gObj, "bookIds", "book_ids").orEmpty()
            )
        }.orEmpty()

        val ungroupedBookIds = AIToolJson.longListArg(obj, "ungroupedBookIds", "ungrouped_book_ids").orEmpty()
        val cleanupGroupIds = AIToolJson.longListArg(obj, "cleanupGroupIds", "cleanup_group_ids").orEmpty()
        val summaryInput = AIToolJson.stringArg(obj, "summary")?.trim()

        if (groupInputs.isEmpty() && ungroupedBookIds.isEmpty() && cleanupGroupIds.isEmpty()) {
            throw AIToolError.InvalidInput("未提供任何书架整理变更。")
        }

        val seenBookIds = linkedSetOf<Long>()
        for (g in groupInputs) {
            for (bid in g.bookIds) {
                if (!seenBookIds.add(bid)) {
                    throw AIToolError.InvalidInput("书籍 ID $bid 被重复分配到了多个目标分组。")
                }
            }
        }
        for (bid in ungroupedBookIds) {
            if (!seenBookIds.add(bid)) {
                throw AIToolError.InvalidInput("书籍 ID $bid 同时出现在分组和未分组列表中。")
            }
        }

        val bookRepo = context.requireBookRepository()
        val resolvedBooks = mutableMapOf<Long, Book>()
        for (bid in seenBookIds) {
            val book = bookRepo.fetch(bid)?.takeIf { !it.isDeleted }
                ?: throw AIToolError.ResourceNotFound("书籍 ID $bid 不存在或已被删除。")
            resolvedBooks[bid] = book
        }

        val existingGroups = context.requireGroupRepository().fetchAll(includeDeleted = false)
        val groupById = existingGroups.associateBy { it.id }

        val plannedGroups = mutableListOf<BookshelfOrganizePlan.GroupPlanItem>()
        val activeGroupIds = mutableSetOf<Long>()

        for (g in groupInputs) {
            val existing = g.groupId?.let { groupById[it] }
            val isNew = g.createNew ?: (existing == null)
            if (!isNew && existing == null) {
                throw AIToolError.ResourceNotFound("分组 ID ${g.groupId ?: -1} 不存在，如需新建请设置 createNew=true。")
            }
            val targetName = (g.renameTo ?: g.name ?: existing?.name ?: "新建分组").trim()
            if (targetName.isEmpty()) {
                throw AIToolError.InvalidInput("分组名称不能为空。")
            }
            if (!isNew && existing != null) {
                activeGroupIds.add(existing.id)
            }
            val summaries = g.bookIds.mapNotNull { bid ->
                resolvedBooks[bid]?.let { BookshelfOrganizePlan.BookSummary(it.id, it.title, it.author) }
            }
            plannedGroups.add(
                BookshelfOrganizePlan.GroupPlanItem(
                    groupId = if (isNew) null else existing?.id,
                    createNew = isNew,
                    currentName = existing?.name,
                    proposedName = targetName,
                    books = summaries
                )
            )
        }

        val ungrouped = ungroupedBookIds.mapNotNull { bid ->
            resolvedBooks[bid]?.let { BookshelfOrganizePlan.BookSummary(it.id, it.title, it.author) }
        }
        val cleanupIds = cleanupGroupIds
            .filter { it > 0L && it !in activeGroupIds && groupById.containsKey(it) }
            .toSet()
            .sorted()

        val movedTotal = plannedGroups.sumOf { it.books.size } + ungrouped.size
        val summaryText = if (!summaryInput.isNullOrEmpty()) {
            summaryInput
        } else {
            val cleanupNote = if (cleanupIds.isEmpty()) "" else "，并解散 ${cleanupIds.size} 个空分组"
            "整理 $movedTotal 本书至 ${plannedGroups.size} 个分组$cleanupNote。"
        }

        val plan = BookshelfOrganizePlan(
            summary = summaryText,
            groups = plannedGroups,
            ungroupedBooks = ungrouped,
            cleanupGroupIds = cleanupIds
        )
        val envelope = BookshelfOrganizeEnvelope(requiresConfirmation = true, plan = plan)
        return AIToolExecutionOutput(
            json = AIToolJson.encodeOutput(envelope),
            requiresConfirmation = true
        )
    }

    companion object {
        /**
         * Executes a user-confirmed [BookshelfOrganizePlan] atomically inside a SINGLE SQLite transaction.
         */
        suspend fun applyPlan(
            plan: BookshelfOrganizePlan,
            dbHelper: LaPlaceDatabaseHelper
        ): BookshelfOrganizeApplyResult {
            val nowStr = Iso8601DateHelper.nowString()
            return dbHelper.withTransaction { db ->
                var createdCount = 0
                var renamedCount = 0
                var movedCount = 0
                var dissolvedCount = 0

                for (item in plan.groups) {
                    val destinationGroupId: Long = if (item.createNew || item.groupId == null) {
                        val values = ContentValues().apply {
                            put("name", item.proposedName)
                            put("parent_id", 0L)
                            put("is_deleted", 0)
                            put("create_time", nowStr)
                            put("update_time", nowStr)
                        }
                        createdCount++
                        db.insertOrThrow("tb_groups", null, values)
                    } else {
                        val existingId = item.groupId
                        if (existingId != 0L && item.proposedName != item.currentName) {
                            val values = ContentValues().apply {
                                put("name", item.proposedName)
                                put("update_time", nowStr)
                            }
                            db.update("tb_groups", values, "id = ?", arrayOf(existingId.toString()))
                            renamedCount++
                        }
                        existingId
                    }

                    for (book in item.books) {
                        val values = ContentValues().apply {
                            put("group_id", destinationGroupId)
                            put("update_time", nowStr)
                        }
                        db.update("tb_books", values, "id = ?", arrayOf(book.id.toString()))
                        movedCount++
                    }
                }

                for (book in plan.ungroupedBooks) {
                    val values = ContentValues().apply {
                        put("group_id", 0L)
                        put("update_time", nowStr)
                    }
                    db.update("tb_books", values, "id = ?", arrayOf(book.id.toString()))
                    movedCount++
                }

                for (groupId in plan.cleanupGroupIds) {
                    if (groupId <= 0L) continue
                    val moveBooksValues = ContentValues().apply {
                        put("group_id", 0L)
                        put("update_time", nowStr)
                    }
                    db.update("tb_books", moveBooksValues, "group_id = ?", arrayOf(groupId.toString()))

                    val moveChildrenValues = ContentValues().apply {
                        put("parent_id", 0L)
                        put("update_time", nowStr)
                    }
                    db.update("tb_groups", moveChildrenValues, "parent_id = ?", arrayOf(groupId.toString()))

                    val deleteValues = ContentValues().apply {
                        put("is_deleted", 1)
                        put("update_time", nowStr)
                    }
                    db.update("tb_groups", deleteValues, "id = ?", arrayOf(groupId.toString()))
                    dissolvedCount++
                }

                BookshelfOrganizeApplyResult(
                    createdGroupsCount = createdCount,
                    renamedGroupsCount = renamedCount,
                    movedBooksCount = movedCount,
                    dissolvedGroupsCount = dissolvedCount
                )
            }
        }
    }
}

// MARK: - 7. Notes Search (`notes_search`)

class NotesSearchTool : NativeAITool {
    override val id: String = "notes_search"
    override val displayName: String = "笔记搜索"
    override val description: String =
        "在全部书籍或指定书籍中搜索高亮、下划线、书签和读者批注。"

    override val parametersSchemaJson: String = """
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
    """.trimIndent()

    @Serializable
    private data class NoteDto(
        val id: Long,
        val bookId: Long,
        val bookTitle: String? = null,
        val chapter: String,
        val type: String,
        val colorHex: String,
        val content: String,
        val readerNote: String? = null,
        val updateTime: String
    )

    @Serializable
    private data class Output(
        val totalMatched: Int,
        val notes: List<NoteDto>
    )

    override suspend fun execute(
        argumentsJson: String,
        context: AIToolExecutionContext
    ): AIToolExecutionOutput {
        val obj = AIToolJson.parseObject(argumentsJson)
        val query = AIToolJson.stringArg(obj, "query").orEmpty()
        val bookId = AIToolJson.longArg(obj, "bookId", "book_id")
        val parsedTypes = AIToolJson.stringListArg(obj, "types")?.map { NoteType.from(it) }
        val limit = (AIToolJson.intArg(obj, "limit") ?: 40).coerceIn(1, 200)

        val matched = context.requireNoteRepository().search(
            query = query,
            bookId = bookId,
            types = parsedTypes
        )
        val titlesById = context.requireBookRepository()
            .fetchAll(includeDeleted = true)
            .associate { it.id to it.title }

        val output = Output(
            totalMatched = matched.size,
            notes = matched.take(limit).map { note ->
                NoteDto(
                    id = note.id,
                    bookId = note.bookId,
                    bookTitle = titlesById[note.bookId],
                    chapter = note.chapter,
                    type = note.type.rawValue,
                    colorHex = note.colorHex,
                    content = note.content,
                    readerNote = note.readerNote,
                    updateTime = Iso8601DateHelper.format(note.updateTime)
                )
            }
        )
        return AIToolExecutionOutput(json = AIToolJson.encodeOutput(output))
    }
}

// MARK: - 8. Reading History (`reading_history`)

class ReadingHistoryTool : NativeAITool {
    override val id: String = "reading_history"
    override val displayName: String = "阅读记录"
    override val description: String =
        "查询每日阅读时长、累计阅读时长与连续阅读天数，支持按书籍 ID 或日期范围筛选。"

    override val parametersSchemaJson: String = """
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
    """.trimIndent()

    @Serializable
    private data class EntryDto(
        val bookId: Long,
        val bookTitle: String? = null,
        val date: String,
        val seconds: Int
    )

    @Serializable
    private data class Output(
        val totalSeconds: Int,
        val entryCount: Int,
        val currentStreakDays: Int,
        val longestStreakDays: Int,
        val totalReadingDays: Int,
        val entries: List<EntryDto>
    )

    override suspend fun execute(
        argumentsJson: String,
        context: AIToolExecutionContext
    ): AIToolExecutionOutput {
        val obj = AIToolJson.parseObject(argumentsJson)
        val bookId = AIToolJson.longArg(obj, "bookId", "book_id")
        val fromDate = AIToolJson.stringArg(obj, "fromDate", "from_date", "startDate", "start_date")
        val toDate = AIToolJson.stringArg(obj, "toDate", "to_date", "endDate", "end_date")
        val limit = (AIToolJson.intArg(obj, "limit") ?: 60).coerceIn(1, 365)

        val timeRepo = context.requireReadingTimeRepository()
        val records = timeRepo.fetch(startDate = fromDate, endDate = toDate, bookId = bookId)
        val streak = timeRepo.streakInfo()
        val titlesById = context.requireBookRepository()
            .fetchAll(includeDeleted = true)
            .associate { it.id to it.title }

        val output = Output(
            totalSeconds = records.sumOf { it.seconds },
            entryCount = records.size,
            currentStreakDays = streak.currentStreakDays,
            longestStreakDays = streak.longestStreakDays,
            totalReadingDays = streak.totalReadingDays,
            entries = records.take(limit).map {
                EntryDto(
                    bookId = it.bookId,
                    bookTitle = titlesById[it.bookId],
                    date = it.dateString,
                    seconds = it.seconds
                )
            }
        )
        return AIToolExecutionOutput(json = AIToolJson.encodeOutput(output))
    }
}
