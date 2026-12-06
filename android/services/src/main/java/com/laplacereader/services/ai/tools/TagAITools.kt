package com.laplacereader.services.ai.tools

import android.content.ContentValues
import com.laplacereader.core.database.LaPlaceDatabaseHelper
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookTag
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.util.Locale

// MARK: - 13. Tags List (`tags_list`)

class TagsListTool : NativeAITool {
    override val id: String = "tags_list"
    override val displayName: String = "标签列表"
    override val description: String =
        "列出书库中所有标签及其 ID、颜色（RGB 与十六进制）和关联书籍数量。"

    override val parametersSchemaJson: String = """
    {
      "type": "object",
      "properties": {
        "query": {
          "type": "string",
          "description": "可选，按标签名称不区分大小写进行模糊筛选。"
        }
      }
    }
    """.trimIndent()

    @Serializable
    private data class TagDto(
        val id: Long,
        val name: String,
        val colorRGB: Int,
        val colorHex: String,
        val bookCount: Int
    )

    @Serializable
    private data class Output(
        val totalCount: Int,
        val tags: List<TagDto>
    )

    override suspend fun execute(
        argumentsJson: String,
        context: AIToolExecutionContext
    ): AIToolExecutionOutput {
        val obj = AIToolJson.parseObject(argumentsJson)
        val query = AIToolJson.stringArg(obj, "query")?.trim().orEmpty()
        val tagRepo = context.requireTagRepository()
        val tags = if (query.isEmpty()) tagRepo.fetchAll() else tagRepo.search(query)

        val dtos = tags.map { tag ->
            val bookIds = tagRepo.fetchBookIdsForTag(tag.id)
            TagDto(
                id = tag.id,
                name = tag.name,
                colorRGB = tag.sanitizedColorRGB,
                colorHex = tag.colorHex,
                bookCount = bookIds.size
            )
        }
        return AIToolExecutionOutput(json = AIToolJson.encodeOutput(Output(dtos.size, dtos)))
    }
}

// MARK: - 14. Books Tags List (`books_tags_list`)

class BooksTagsListTool : NativeAITool {
    override val id: String = "books_tags_list"
    override val displayName: String = "书籍标签查询"
    override val description: String =
        "列出书籍及其关联的标签。当未提供 bookIds 或为空时，返回全部未删除书籍的标签。"

    override val parametersSchemaJson: String = """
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
    """.trimIndent()

    @Serializable
    private data class TagRefDto(
        val id: Long,
        val name: String,
        val colorHex: String
    )

    @Serializable
    private data class BookTagsDto(
        val bookId: Long,
        val title: String,
        val author: String,
        val tags: List<TagRefDto>
    )

    @Serializable
    private data class Output(
        val totalBooks: Int,
        val books: List<BookTagsDto>
    )

    override suspend fun execute(
        argumentsJson: String,
        context: AIToolExecutionContext
    ): AIToolExecutionOutput {
        val obj = AIToolJson.parseObject(argumentsJson)
        val requestedIds = AIToolJson.longListArg(obj, "bookIds", "book_ids")
            ?.filter { it > 0L }
            .orEmpty()

        val bookRepo = context.requireBookRepository()
        val tagRepo = context.requireTagRepository()

        val targetBooks: List<Book>
        val tagMap: Map<Long, List<BookTag>>
        if (requestedIds.isEmpty()) {
            targetBooks = bookRepo.fetchAll(includeDeleted = false)
            tagMap = tagRepo.fetchBookIdToTagsMap(bookIds = null)
        } else {
            val found = mutableListOf<Book>()
            for (id in requestedIds) {
                bookRepo.fetch(id)?.takeIf { !it.isDeleted }?.let { found.add(it) }
            }
            targetBooks = found
            tagMap = tagRepo.fetchBookIdToTagsMap(bookIds = found.map { it.id })
        }

        val entries = targetBooks.map { book ->
            val tags = tagMap[book.id].orEmpty().map {
                TagRefDto(id = it.id, name = it.name, colorHex = it.colorHex)
            }
            BookTagsDto(
                bookId = book.id,
                title = book.title,
                author = book.author,
                tags = tags
            )
        }
        return AIToolExecutionOutput(json = AIToolJson.encodeOutput(Output(entries.size, entries)))
    }
}

// MARK: - 15. Apply Book Tags (`apply_book_tags`) + Transactional Apply Service

@Serializable
data class ApplyBookTagsPlan(
    val createTags: List<TagDraft>,
    val updateTags: List<TagUpdateDraft>,
    val mergeTags: List<TagMergeDraft>,
    val books: List<BookTagAssignment>,
    val conflicts: List<ConflictItem>
) {
    @Serializable
    data class TagDraft(
        val name: String,
        val colorRGB: Int,
        val colorHex: String = AIToolJson.formatRgbHex(colorRGB)
    )

    @Serializable
    data class TagUpdateDraft(
        val id: Long,
        val name: String? = null,
        val colorRGB: Int? = null,
        val colorHex: String? = colorRGB?.let { AIToolJson.formatRgbHex(it) }
    )

    @Serializable
    data class TagMergeDraft(
        val sourceId: Long,
        val targetId: Long
    )

    @Serializable
    data class BookTagAssignment(
        val bookId: Long,
        val bookTitle: String,
        val finalTags: List<TagDraft>,
        val addedTags: List<String>,
        val removedTags: List<String>
    )

    @Serializable
    data class ConflictItem(
        val type: String,
        val message: String
    )
}

@Serializable
data class ApplyBookTagsEnvelope(
    val requiresConfirmation: Boolean = true,
    val plan: ApplyBookTagsPlan
)

data class ApplyBookTagsResult(
    val createdTagsCount: Int,
    val updatedTagsCount: Int,
    val mergedTagsCount: Int,
    val updatedBooksCount: Int
)

class ApplyBookTagsTool : NativeAITool {
    override val id: String = "apply_book_tags"
    override val displayName: String = "应用书籍标签"
    override val description: String =
        "生成新建/更新标签以及为书籍分配标签的方案，需用户明确确认后才会写入数据库。"

    override val parametersSchemaJson: String = """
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
    """.trimIndent()

    private data class BookRequestInput(
        val bookId: Long,
        val bookTitle: String?,
        val tags: List<String>
    )

    private data class CreateTagInput(
        val name: String,
        val rgb: Int?
    )

    private data class UpdateTagInput(
        val id: Long,
        val name: String?,
        val rgb: Int?
    )

    override suspend fun execute(
        argumentsJson: String,
        context: AIToolExecutionContext
    ): AIToolExecutionOutput {
        val obj = AIToolJson.parseObject(argumentsJson)

        val createTagInputs = ((obj["createTags"] ?: obj["create_tags"]) as? JsonArray)?.mapNotNull { elem ->
            val item = elem as? JsonObject ?: return@mapNotNull null
            val name = AIToolJson.stringArg(item, "name") ?: return@mapNotNull null
            val rgb = AIToolJson.parseFlexibleRgb(item["rgb"] ?: item["colorRGB"] ?: item["color"])
            CreateTagInput(name = name, rgb = rgb)
        }.orEmpty()

        val updateTagInputs = ((obj["updateTags"] ?: obj["update_tags"]) as? JsonArray)?.mapNotNull { elem ->
            val item = elem as? JsonObject ?: return@mapNotNull null
            val id = AIToolJson.longArg(item, "id") ?: return@mapNotNull null
            val name = AIToolJson.stringArg(item, "name")
            val rgb = AIToolJson.parseFlexibleRgb(item["rgb"] ?: item["colorRGB"] ?: item["color"])
            UpdateTagInput(id = id, name = name, rgb = rgb)
        }.orEmpty()

        val bookInputs = (obj["books"] as? JsonArray)?.map { elem ->
            val item = elem as? JsonObject
                ?: throw AIToolError.InvalidInput("books 数组元素必须是 JSON 对象。")
            val bookId = AIToolJson.longArg(item, "bookId", "book_id")
                ?: throw AIToolError.InvalidInput("books 元素缺少 bookId。")
            BookRequestInput(
                bookId = bookId,
                bookTitle = AIToolJson.stringArg(item, "bookTitle", "book_title"),
                tags = AIToolJson.stringListArg(item, "tags").orEmpty()
            )
        }.orEmpty()

        val tagRepo = context.requireTagRepository()
        val bookRepo = context.requireBookRepository()

        val existingTags = tagRepo.fetchAll()
        val existingByLowerName = existingTags.associateBy { it.name.lowercase(Locale.ROOT) }
        val existingById = existingTags.associateBy { it.id }

        val createMap = linkedMapOf<String, ApplyBookTagsPlan.TagDraft>()
        val updatePlans = mutableListOf<ApplyBookTagsPlan.TagUpdateDraft>()
        val mergePlans = mutableListOf<ApplyBookTagsPlan.TagMergeDraft>()
        val bookPlans = mutableListOf<ApplyBookTagsPlan.BookTagAssignment>()
        val conflicts = mutableListOf<ApplyBookTagsPlan.ConflictItem>()

        // 1. Plan tag updates & potential merges
        for (upd in updateTagInputs) {
            val existing = existingById[upd.id]
            if (existing == null) {
                conflicts.add(ApplyBookTagsPlan.ConflictItem("missing_tag", "未找到 ID 为 ${upd.id} 的标签。"))
                continue
            }
            val trimmedName = upd.name?.trim()
            var targetId = existing.id
            if (!trimmedName.isNullOrEmpty()) {
                val collision = existingByLowerName[trimmedName.lowercase(Locale.ROOT)]
                if (collision != null && collision.id != existing.id) {
                    mergePlans.add(ApplyBookTagsPlan.TagMergeDraft(sourceId = existing.id, targetId = collision.id))
                    targetId = collision.id
                }
            }
            updatePlans.add(
                ApplyBookTagsPlan.TagUpdateDraft(
                    id = targetId,
                    name = trimmedName?.takeIf { it.isNotEmpty() },
                    colorRGB = upd.rgb?.let { it and 0x00FFFFFF }
                )
            )
        }

        // 2. Plan explicit tag creations
        for (create in createTagInputs) {
            val trimmedName = create.name.trim()
            if (trimmedName.isEmpty()) continue
            val color = (create.rgb ?: AIToolJson.deterministicTagColorRgb(trimmedName)) and 0x00FFFFFF
            createMap[trimmedName.lowercase(Locale.ROOT)] =
                ApplyBookTagsPlan.TagDraft(name = trimmedName, colorRGB = color)
        }

        // 3. Plan per-book tag assignments
        for (bookReq in bookInputs) {
            val foundBook = bookRepo.fetch(bookReq.bookId)?.takeIf { !it.isDeleted }
            if (foundBook == null) {
                conflicts.add(
                    ApplyBookTagsPlan.ConflictItem(
                        type = "missing_book",
                        message = "未找到 ID 为 ${bookReq.bookId}（${bookReq.bookTitle ?: "未知书名"}）的书籍或已被删除。"
                    )
                )
                continue
            }

            val seenLower = linkedSetOf<String>()
            val desiredNames = mutableListOf<String>()
            for (rawTag in bookReq.tags) {
                val clean = rawTag.trim()
                if (clean.isEmpty()) continue
                val lower = clean.lowercase(Locale.ROOT)
                if (seenLower.add(lower)) {
                    desiredNames.add(clean)
                }
            }

            val currentTags = tagRepo.fetchTagsForBook(foundBook.id)
            val currentLowerSet = currentTags.map { it.name.lowercase(Locale.ROOT) }.toSet()

            for (name in desiredNames) {
                val lower = name.lowercase(Locale.ROOT)
                if (!existingByLowerName.containsKey(lower) && !createMap.containsKey(lower)) {
                    val color = AIToolJson.deterministicTagColorRgb(name)
                    createMap[lower] = ApplyBookTagsPlan.TagDraft(name = name, colorRGB = color)
                }
            }

            val added = desiredNames.filter { it.lowercase(Locale.ROOT) !in currentLowerSet }
            val removed = currentTags.filter { it.name.lowercase(Locale.ROOT) !in seenLower }.map { it.name }
            val finalTagDrafts = desiredNames.map { name ->
                val lower = name.lowercase(Locale.ROOT)
                val color = createMap[lower]?.colorRGB
                    ?: existingByLowerName[lower]?.sanitizedColorRGB
                    ?: AIToolJson.deterministicTagColorRgb(name)
                ApplyBookTagsPlan.TagDraft(name = name, colorRGB = color)
            }

            bookPlans.add(
                ApplyBookTagsPlan.BookTagAssignment(
                    bookId = foundBook.id,
                    bookTitle = foundBook.title,
                    finalTags = finalTagDrafts,
                    addedTags = added,
                    removedTags = removed
                )
            )
        }

        val plan = ApplyBookTagsPlan(
            createTags = createMap.values.sortedBy { it.name.lowercase(Locale.ROOT) },
            updateTags = updatePlans,
            mergeTags = mergePlans,
            books = bookPlans,
            conflicts = conflicts
        )
        val envelope = ApplyBookTagsEnvelope(requiresConfirmation = true, plan = plan)
        return AIToolExecutionOutput(
            json = AIToolJson.encodeOutput(envelope),
            requiresConfirmation = true
        )
    }

    companion object {
        /**
         * Atomically applies an [ApplyBookTagsPlan] inside a SINGLE SQLite transaction.
         */
        suspend fun applyPlan(
            plan: ApplyBookTagsPlan,
            dbHelper: LaPlaceDatabaseHelper
        ): ApplyBookTagsResult = dbHelper.withTransaction { db ->
            var createdCount = 0
            var updatedCount = 0
            var mergedCount = 0
            var updatedBooksCount = 0

            // 1. Merge colliding tags first
            for (merge in plan.mergeTags) {
                if (merge.sourceId == merge.targetId) continue
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO tb_book_tags (book_id, tag_id)
                    SELECT book_id, ? FROM tb_book_tags WHERE tag_id = ?;
                    """.trimIndent(),
                    arrayOf(merge.targetId, merge.sourceId)
                )
                db.delete("tb_book_tags", "tag_id = ?", arrayOf(merge.sourceId.toString()))
                db.delete("tb_tags", "id = ?", arrayOf(merge.sourceId.toString()))
                mergedCount++
            }

            // 2. Update existing tags
            for (upd in plan.updateTags) {
                val values = ContentValues()
                if (!upd.name.isNullOrEmpty()) values.put("name", upd.name)
                if (upd.colorRGB != null) values.put("color_rgb", upd.colorRGB and 0x00FFFFFF)
                if (values.size() > 0) {
                    db.update("tb_tags", values, "id = ?", arrayOf(upd.id.toString()))
                    updatedCount++
                }
            }

            // 3. Create new tags (upsert case-insensitively)
            for (draft in plan.createTags) {
                val existingId = db.rawQuery(
                    "SELECT id FROM tb_tags WHERE name = ? COLLATE NOCASE LIMIT 1;",
                    arrayOf(draft.name)
                ).use { c -> if (c.moveToFirst()) c.getLong(0) else null }

                val color = draft.colorRGB and 0x00FFFFFF
                if (existingId != null) {
                    val values = ContentValues().apply { put("color_rgb", color) }
                    db.update("tb_tags", values, "id = ?", arrayOf(existingId.toString()))
                } else {
                    val values = ContentValues().apply {
                        put("name", draft.name)
                        put("color_rgb", color)
                    }
                    db.insertOrThrow("tb_tags", null, values)
                    createdCount++
                }
            }

            // 4. Replace each book's tag assignments cleanly
            for (bookPlan in plan.books) {
                db.delete("tb_book_tags", "book_id = ?", arrayOf(bookPlan.bookId.toString()))
                for (tagDraft in bookPlan.finalTags) {
                    val existingId = db.rawQuery(
                        "SELECT id FROM tb_tags WHERE name = ? COLLATE NOCASE LIMIT 1;",
                        arrayOf(tagDraft.name)
                    ).use { c -> if (c.moveToFirst()) c.getLong(0) else null }

                    val tagId = existingId ?: run {
                        val values = ContentValues().apply {
                            put("name", tagDraft.name)
                            put("color_rgb", tagDraft.colorRGB and 0x00FFFFFF)
                        }
                        createdCount++
                        db.insertOrThrow("tb_tags", null, values)
                    }
                    db.execSQL(
                        "INSERT OR IGNORE INTO tb_book_tags (book_id, tag_id) VALUES (?, ?);",
                        arrayOf(bookPlan.bookId, tagId)
                    )
                }
                updatedBooksCount++
            }

            ApplyBookTagsResult(
                createdTagsCount = createdCount,
                updatedTagsCount = updatedCount,
                mergedTagsCount = mergedCount,
                updatedBooksCount = updatedBooksCount
            )
        }
    }
}
