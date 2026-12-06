import Foundation

/// Structured mindmap node used by `mindmap_draw` tool output and rendered natively by `MindmapCanvasView`.
public struct MindmapNode: Codable, Hashable, Sendable, Identifiable {
    public let id: String
    public let label: String
    public let level: Int
    public let children: [MindmapNode]

    public init(id: String, label: String, level: Int = 0, children: [MindmapNode] = []) {
        self.id = id
        self.label = label
        self.level = level
        self.children = children
    }
}

public struct MindmapStats: Codable, Hashable, Sendable {
    public let nodeCount: Int
    public let depth: Int

    public init(nodeCount: Int, depth: Int) {
        self.nodeCount = nodeCount
        self.depth = depth
    }
}

public struct MindmapResult: Codable, Hashable, Sendable {
    public let title: String
    public let outline: String
    public let root: MindmapNode
    public let stats: MindmapStats

    public init(title: String, outline: String, root: MindmapNode, stats: MindmapStats) {
        self.title = title
        self.outline = outline
        self.root = root
        self.stats = stats
    }
}

public enum MindmapParseError: Error, LocalizedError, Sendable {
    case emptyOutline
    case invalidLine(String)

    public var errorDescription: String? {
        switch self {
        case .emptyOutline:
            return "思维导图大纲不能为空。"
        case .invalidLine(let line):
            return "无法解析大纲行：“\(line)”。"
        }
    }
}

/// Parses an indented Markdown bullet/numbered outline into a structured `MindmapResult`.
public struct MindmapOutlineParser: Sendable {
    public init() {}

    private final class MutableNode {
        let id: String
        let label: String
        let level: Int
        var children: [MutableNode] = []

        init(id: String, label: String, level: Int) {
            self.id = id
            self.label = label
            self.level = level
        }

        func freeze() -> MindmapNode {
            MindmapNode(id: id, label: label, level: level, children: children.map { $0.freeze() })
        }
    }

    /// Parses an indented outline where lines start with `-`, `*`, `+`, `•`, or `1.` (or plain indented lines as graceful fallback).
    public func parse(title: String, outline: String) throws -> MindmapResult {
        let rawLines = outline
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
            .components(separatedBy: "\n")
            .map { $0.replacingOccurrences(of: "\\s+$", with: "", options: .regularExpression) }
            .filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }

        guard !rawLines.isEmpty else {
            throw MindmapParseError.emptyOutline
        }

        var counter = 0
        func nextID() -> String {
            defer { counter += 1 }
            return "mindmapNode\(counter)"
        }

        let sanitizedTitle = title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? "思维导图"
            : title.trimmingCharacters(in: .whitespacesAndNewlines)

        let root = MutableNode(id: nextID(), label: sanitizedTitle, level: 0)
        var stack: [(indent: Int, node: MutableNode)] = [(-1, root)]
        var totalNodes = 0
        var maxDepth = 0

        for line in rawLines {
            let expanded = line.replacingOccurrences(of: "\t", with: "  ")
            var indentWidth = 0
            for ch in expanded {
                if ch == " " {
                    indentWidth += 1
                } else {
                    break
                }
            }
            var content = String(expanded.dropFirst(indentWidth))

            // Strip markdown bullet markers (`- `, `* `, `+ `, `• `, `1. `, `1) `)
            if let range = content.range(of: #"^(?:[-*+•]|(?:\d+[.)]))\s+"#, options: .regularExpression) {
                content.removeSubrange(range)
            } else if content.hasPrefix("#") {
                // Also gracefully accept markdown heading outlines (`# `, `## `)
                let hashCount = content.prefix(while: { $0 == "#" }).count
                let afterHash = content.dropFirst(hashCount).trimmingCharacters(in: .whitespaces)
                if !afterHash.isEmpty {
                    indentWidth = max(0, (hashCount - 1) * 2)
                    content = afterHash
                }
            }

            let label = content.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !label.isEmpty else {
                continue
            }

            while stack.count > 1 && indentWidth <= stack[stack.count - 1].indent {
                stack.removeLast()
            }

            let parent = stack[stack.count - 1].node
            let node = MutableNode(id: nextID(), label: label, level: parent.level + 1)
            parent.children.append(node)
            totalNodes += 1
            if node.level > maxDepth {
                maxDepth = node.level
            }
            stack.append((indentWidth, node))
        }

        guard totalNodes > 0 else {
            throw MindmapParseError.emptyOutline
        }

        return MindmapResult(
            title: sanitizedTitle,
            outline: rawLines.joined(separator: "\n"),
            root: root.freeze(),
            stats: MindmapStats(nodeCount: totalNodes, depth: maxDepth)
        )
    }
}
