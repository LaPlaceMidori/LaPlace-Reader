package com.laplacereader.services.ai.tools

import com.laplacereader.engine.model.BookTOCItem
import kotlinx.serialization.Serializable

// MARK: - 9. Current Reading Metadata (`current_reading_metadata`)

class CurrentReadingMetadataTool : NativeAITool {
    override val id: String = "current_reading_metadata"
    override val displayName: String = "当前书籍信息"
    override val description: String = "获取阅读器中当前打开书籍的元数据与阅读进度。"

    override val parametersSchemaJson: String = """
    {
      "type": "object",
      "properties": {}
    }
    """.trimIndent()

    @Serializable
    private data class Output(
        val bookId: Long,
        val title: String,
        val author: String,
        val description: String,
        val format: String,
        val language: String? = null,
        val currentChapterIndex: Int,
        val currentChapterTitle: String,
        val currentChapterHref: String,
        val totalChapters: Int,
        val readingPercentage: Double,
        val rating: Double
    )

    override suspend fun execute(
        argumentsJson: String,
        context: AIToolExecutionContext
    ): AIToolExecutionOutput {
        val snapshot = context.readingContextStore.current() ?: throw AIToolError.NoActiveBook
        val chapter = snapshot.parsedBook.chapter(snapshot.safeChapterIndex)
        val output = Output(
            bookId = snapshot.book.id,
            title = snapshot.book.title,
            author = snapshot.book.author,
            description = snapshot.book.description,
            format = snapshot.book.format.rawValue,
            language = snapshot.parsedBook.language,
            currentChapterIndex = snapshot.safeChapterIndex,
            currentChapterTitle = chapter?.title.orEmpty(),
            currentChapterHref = chapter?.href.orEmpty(),
            totalChapters = snapshot.parsedBook.chapters.size,
            readingPercentage = snapshot.clampedReadingPercentage,
            rating = snapshot.book.rating
        )
        return AIToolExecutionOutput(json = AIToolJson.encodeOutput(output))
    }
}

// MARK: - 10. Current Book TOC (`current_book_toc`)

class CurrentBookTOCTool : NativeAITool {
    override val id: String = "current_book_toc"
    override val displayName: String = "当前书籍目录"
    override val description: String =
        "获取当前打开书籍的层级目录结构（标题、链接 href 及章节索引）。"

    override val parametersSchemaJson: String = """
    {
      "type": "object",
      "properties": {}
    }
    """.trimIndent()

    @Serializable
    private data class TocEntryDto(
        val title: String,
        val href: String,
        val chapterIndex: Int,
        val level: Int,
        val children: List<TocEntryDto> = emptyList()
    ) {
        companion object {
            fun from(item: BookTOCItem): TocEntryDto = TocEntryDto(
                title = item.title,
                href = item.href,
                chapterIndex = item.chapterIndex,
                level = item.level,
                children = item.children.map { from(it) }
            )
        }
    }

    @Serializable
    private data class Output(
        val bookId: Long,
        val title: String,
        val currentChapterIndex: Int,
        val totalChapters: Int,
        val toc: List<TocEntryDto>
    )

    override suspend fun execute(
        argumentsJson: String,
        context: AIToolExecutionContext
    ): AIToolExecutionOutput {
        val snapshot = context.readingContextStore.current() ?: throw AIToolError.NoActiveBook
        val items = if (snapshot.parsedBook.toc.isNotEmpty()) {
            snapshot.parsedBook.toc.map { TocEntryDto.from(it) }
        } else {
            snapshot.parsedBook.chapters.map { ch ->
                TocEntryDto(
                    title = ch.title,
                    href = ch.href,
                    chapterIndex = ch.index,
                    level = 0
                )
            }
        }
        val output = Output(
            bookId = snapshot.book.id,
            title = snapshot.book.title,
            currentChapterIndex = snapshot.safeChapterIndex,
            totalChapters = snapshot.parsedBook.chapters.size,
            toc = items
        )
        return AIToolExecutionOutput(json = AIToolJson.encodeOutput(output))
    }
}

// MARK: - 11. Current Chapter Content (`current_chapter_content`)

class CurrentChapterContentTool : NativeAITool {
    override val id: String = "current_chapter_content"
    override val displayName: String = "当前章节内容"
    override val description: String =
        "读取阅读器当前打开章节的纯文本内容（默认限制 8000 字，最大 24000 字）。"

    override val parametersSchemaJson: String = """
    {
      "type": "object",
      "properties": {
        "maxCharacters": {
          "type": "integer",
          "description": "最多返回的字符数（默认 8000，范围 500–24000）。"
        }
      }
    }
    """.trimIndent()

    @Serializable
    private data class Output(
        val bookId: Long,
        val bookTitle: String,
        val chapterIndex: Int,
        val chapterTitle: String,
        val href: String,
        val totalCharacters: Int,
        val truncated: Boolean,
        val content: String
    )

    override suspend fun execute(
        argumentsJson: String,
        context: AIToolExecutionContext
    ): AIToolExecutionOutput {
        val snapshot = context.readingContextStore.current() ?: throw AIToolError.NoActiveBook
        val obj = AIToolJson.parseObject(argumentsJson)
        val cap = (AIToolJson.intArg(obj, "maxCharacters", "max_characters") ?: DEFAULT_MAX_CHARACTERS)
            .coerceIn(MIN_CHARACTERS, HARD_MAX_CHARACTERS)

        val chapter = snapshot.parsedBook.chapter(snapshot.safeChapterIndex)
            ?: throw AIToolError.ResourceNotFound("索引为 ${snapshot.safeChapterIndex} 的章节不存在。")

        val fullText = chapter.plainText
        val truncated = fullText.length > cap
        val content = if (truncated) fullText.take(cap) else fullText

        val output = Output(
            bookId = snapshot.book.id,
            bookTitle = snapshot.book.title,
            chapterIndex = chapter.index,
            chapterTitle = chapter.title,
            href = chapter.href,
            totalCharacters = fullText.length,
            truncated = truncated,
            content = content
        )
        return AIToolExecutionOutput(json = AIToolJson.encodeOutput(output))
    }

    companion object {
        const val DEFAULT_MAX_CHARACTERS = 8_000
        const val MIN_CHARACTERS = 500
        const val HARD_MAX_CHARACTERS = 24_000
    }
}

// MARK: - 12. Chapter Content By Href (`chapter_content_by_href`)

class ChapterContentByHrefTool : NativeAITool {
    override val id: String = "chapter_content_by_href"
    override val displayName: String = "按链接读取章节"
    override val description: String =
        "根据目录链接 href 或章节索引读取当前打开书籍中指定章节的纯文本内容。"

    override val parametersSchemaJson: String = """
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
    """.trimIndent()

    @Serializable
    private data class Output(
        val bookId: Long,
        val chapterIndex: Int,
        val chapterTitle: String,
        val href: String,
        val totalCharacters: Int,
        val truncated: Boolean,
        val content: String
    )

    override suspend fun execute(
        argumentsJson: String,
        context: AIToolExecutionContext
    ): AIToolExecutionOutput {
        val snapshot = context.readingContextStore.current() ?: throw AIToolError.NoActiveBook
        val obj = AIToolJson.parseObject(argumentsJson)
        val href = AIToolJson.stringArg(obj, "href")?.trim()
            ?: throw AIToolError.InvalidInput("缺少必需参数 href。")
        val cap = (AIToolJson.intArg(obj, "maxCharacters", "max_characters") ?: DEFAULT_MAX_CHARACTERS)
            .coerceIn(MIN_CHARACTERS, HARD_MAX_CHARACTERS)

        val resolved = snapshot.parsedBook.chapter(href)
            ?: href.toIntOrNull()?.let { snapshot.parsedBook.chapter(it) }
            ?: snapshot.parsedBook.chapters.firstOrNull { it.title.equals(href, ignoreCase = true) }
            ?: throw AIToolError.ResourceNotFound("未找到与 href“$href”匹配的章节。")

        val fullText = resolved.plainText
        val truncated = fullText.length > cap
        val content = if (truncated) fullText.take(cap) else fullText

        val output = Output(
            bookId = snapshot.book.id,
            chapterIndex = resolved.index,
            chapterTitle = resolved.title,
            href = resolved.href,
            totalCharacters = fullText.length,
            truncated = truncated,
            content = content
        )
        return AIToolExecutionOutput(json = AIToolJson.encodeOutput(output))
    }

    companion object {
        const val DEFAULT_MAX_CHARACTERS = 8_000
        const val MIN_CHARACTERS = 500
        const val HARD_MAX_CHARACTERS = 24_000
    }
}
