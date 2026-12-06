package com.laplacereader.services.ai.tools

import kotlinx.serialization.Serializable

/**
 * Structured mindmap node used by `mindmap_draw` tool output and rendered natively in Compose.
 */
@Serializable
data class MindmapNode(
    val id: String,
    val label: String,
    val level: Int = 0,
    val children: List<MindmapNode> = emptyList()
)

@Serializable
data class MindmapStats(
    val nodeCount: Int,
    val depth: Int
)

@Serializable
data class MindmapResult(
    val title: String,
    val outline: String,
    val root: MindmapNode,
    val stats: MindmapStats
)

sealed class MindmapParseError(message: String) : Exception(message) {
    data object EmptyOutline : MindmapParseError("思维导图大纲不能为空。")
    class InvalidLine(line: String) : MindmapParseError("无法解析大纲行：“$line”。")
}

/**
 * Parses an indented Markdown bullet/numbered/heading outline into a structured [MindmapResult].
 */
class MindmapOutlineParser {

    private class MutableNode(
        val id: String,
        val label: String,
        val level: Int,
        val children: MutableList<MutableNode> = mutableListOf()
    ) {
        fun freeze(): MindmapNode = MindmapNode(
            id = id,
            label = label,
            level = level,
            children = children.map { it.freeze() }
        )
    }

    fun parse(title: String, outline: String): MindmapResult {
        val rawLines = outline
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .split("\n")
            .map { it.trimEnd() }
            .filter { it.trim().isNotEmpty() }

        if (rawLines.isEmpty()) {
            throw MindmapParseError.EmptyOutline
        }

        var counter = 0
        fun nextId(): String = "mindmapNode${counter++}"

        val sanitizedTitle = title.trim().ifEmpty { "思维导图" }
        val root = MutableNode(id = nextId(), label = sanitizedTitle, level = 0)
        val stack = ArrayDeque<Pair<Int, MutableNode>>()
        stack.addLast(-1 to root)

        var totalNodes = 0
        var maxDepth = 0

        for (line in rawLines) {
            val expanded = line.replace("\t", "  ")
            var indentWidth = 0
            while (indentWidth < expanded.length && expanded[indentWidth] == ' ') {
                indentWidth++
            }
            var content = expanded.substring(indentWidth)

            val bulletMatch = BULLET_REGEX.find(content)
            if (bulletMatch != null) {
                content = content.substring(bulletMatch.range.last + 1)
            } else if (content.startsWith("#")) {
                val hashCount = content.takeWhile { it == '#' }.length
                val afterHash = content.substring(hashCount).trim()
                if (afterHash.isNotEmpty()) {
                    indentWidth = ((hashCount - 1) * 2).coerceAtLeast(0)
                    content = afterHash
                }
            }

            val label = content.trim()
            if (label.isEmpty()) continue

            while (stack.size > 1 && indentWidth <= stack.last().first) {
                stack.removeLast()
            }

            val parent = stack.last().second
            val node = MutableNode(id = nextId(), label = label, level = parent.level + 1)
            parent.children.add(node)
            totalNodes++
            if (node.level > maxDepth) {
                maxDepth = node.level
            }
            stack.addLast(indentWidth to node)
        }

        if (totalNodes == 0) {
            throw MindmapParseError.EmptyOutline
        }

        return MindmapResult(
            title = sanitizedTitle,
            outline = rawLines.joinToString("\n"),
            root = root.freeze(),
            stats = MindmapStats(nodeCount = totalNodes, depth = maxDepth)
        )
    }

    companion object {
        private val BULLET_REGEX = Regex("""^(?:[-*+•]|(?:\d+[.)]))\s+""")
    }
}
