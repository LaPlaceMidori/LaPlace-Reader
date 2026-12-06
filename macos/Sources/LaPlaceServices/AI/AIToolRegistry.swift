import Foundation
import LaPlaceCore
import LaPlaceEngine

// MARK: - Active Reading Context Snapshot (Bridged from ReaderWindowView)

/// Snapshot of the currently active reading session provided to reader-scoped AI tools
/// (`current_reading_metadata`, `current_book_toc`, `current_chapter_content`, `chapter_content_by_href`).
public struct AIActiveReadingSnapshot: Sendable {
    public let book: Book
    public let parsedBook: ParsedBook
    public let currentChapterIndex: Int
    public let readingPercentage: Double

    public init(
        book: Book,
        parsedBook: ParsedBook,
        currentChapterIndex: Int,
        readingPercentage: Double
    ) {
        self.book = book
        self.parsedBook = parsedBook
        self.currentChapterIndex = max(0, currentChapterIndex)
        self.readingPercentage = min(max(readingPercentage, 0.0), 1.0)
    }
}

/// Thread-safe holder allowing active reader windows (`@ui-reader`) to register/update
/// the currently focused book context for AI tools without tight UI coupling.
public actor AIReadingContextStore {
    private var activeSnapshot: AIActiveReadingSnapshot?

    public init(initialSnapshot: AIActiveReadingSnapshot? = nil) {
        self.activeSnapshot = initialSnapshot
    }

    public func setActive(_ snapshot: AIActiveReadingSnapshot?) {
        self.activeSnapshot = snapshot
    }

    public func current() -> AIActiveReadingSnapshot? {
        activeSnapshot
    }
}

// MARK: - Tool Execution Context & Protocol

public struct AIToolExecutionContext: Sendable {
    public let database: DatabaseManager
    public let bookRepository: BookRepository
    public let noteRepository: NoteRepository
    public let readingTimeRepository: ReadingTimeRepository
    public let groupRepository: GroupRepository
    public let tagRepository: TagRepository
    public let storage: AppStoragePaths
    public let readingContextStore: AIReadingContextStore
    public let chapterSplitRule: ChapterSplitRule?

    public init(
        database: DatabaseManager,
        storage: AppStoragePaths = .shared,
        readingContextStore: AIReadingContextStore = AIReadingContextStore(),
        chapterSplitRule: ChapterSplitRule? = nil
    ) {
        self.database = database
        self.bookRepository = BookRepository(db: database)
        self.noteRepository = NoteRepository(db: database)
        self.readingTimeRepository = ReadingTimeRepository(db: database)
        self.groupRepository = GroupRepository(db: database)
        self.tagRepository = TagRepository(db: database)
        self.storage = storage
        self.readingContextStore = readingContextStore
        self.chapterSplitRule = chapterSplitRule
    }
}

public struct AIToolExecutionOutput: Sendable, Equatable {
    public let json: String
    public let requiresConfirmation: Bool

    public init(json: String, requiresConfirmation: Bool = false) {
        self.json = json
        self.requiresConfirmation = requiresConfirmation
    }
}

public enum AIToolError: Error, LocalizedError, Sendable {
    case unknownTool(String)
    case invalidInput(String)
    case noActiveBook
    case resourceNotFound(String)
    case executionFailed(String)

    public var errorDescription: String? {
        switch self {
        case .unknownTool(let name):
            return "未知的 AI 工具：“\(name)”。"
        case .invalidInput(let detail):
            return "工具参数无效：\(detail)"
        case .noActiveBook:
            return "阅读器当前未打开任何书籍。"
        case .resourceNotFound(let detail):
            return "未找到目标资源：\(detail)"
        case .executionFailed(let detail):
            return "工具执行失败：\(detail)"
        }
    }
}

/// Core protocol implemented by all 15 native Swift AI tools.
public protocol NativeAITool: Sendable {
    var id: String { get }
    var displayName: String { get }
    var description: String { get }
    var parametersSchemaJSON: String { get }
    func execute(argumentsJSON: String, context: AIToolExecutionContext) async throws -> AIToolExecutionOutput
}

extension NativeAITool {
    public var wireSchema: AIWireToolSchema {
        AIWireToolSchema(name: id, description: description, parametersJSON: parametersSchemaJSON)
    }
}

// MARK: - JSON Helpers for Tools

public enum AIToolJSON {
    public static func decodeInput<T: Decodable>(_ type: T.Type, from json: String) throws -> T {
        let trimmed = json.trimmingCharacters(in: .whitespacesAndNewlines)
        let effective = trimmed.isEmpty ? "{}" : trimmed
        guard let data = effective.data(using: .utf8) else {
            throw AIToolError.invalidInput("参数无法按 UTF-8 编码。")
        }
        do {
            return try JSONDecoder().decode(T.self, from: data)
        } catch {
            throw AIToolError.invalidInput("解析工具参数失败：\(error.localizedDescription)")
        }
    }

    public static func encodeOutput<T: Encodable>(_ value: T) throws -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        encoder.dateEncodingStrategy = .iso8601
        let data = try encoder.encode(value)
        return String(data: data, encoding: .utf8) ?? "{}"
    }

    /// Deterministic color hash (24-bit RGB) for tag names when no explicit RGB color is supplied.
    public static func deterministicTagColorRGB(for name: String) -> Int {
        let palette: [Int] = [
            0x4A90E2, 0x50B83C, 0xE67E22, 0x9B59B6, 0xE74C3C,
            0x1ABC9C, 0xF39C12, 0x3498DB, 0x2ECC71, 0xE84393
        ]
        var hash: UInt64 = 5381
        for byte in name.lowercased().utf8 {
            hash = ((hash << 5) &+ hash) &+ UInt64(byte)
        }
        return palette[Int(hash % UInt64(palette.count))]
    }
}

/// Flexible RGB color value that cleanly decodes BOTH hex strings (`"#33AA77"`, `"0x33AA77"`, `"33AA77"`)
/// AND numeric integers (`0x33AA77`), permanently fixing Anx Reader's `apply_book_tags` `TypeError` crash!
public struct FlexibleRGBColor: Codable, Hashable, Sendable {
    public let rgb: Int

    public init(rgb: Int) {
        self.rgb = rgb & 0x00FFFFFF
    }

    public var hexString: String {
        String(format: "#%06X", rgb & 0x00FFFFFF)
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.singleValueContainer()
        if let intVal = try? container.decode(Int.self) {
            self.rgb = intVal & 0x00FFFFFF
            return
        }
        if let dblVal = try? container.decode(Double.self) {
            self.rgb = Int(dblVal) & 0x00FFFFFF
            return
        }
        if let strVal = try? container.decode(String.self) {
            if let parsed = BookTag.rgb(fromHex: strVal) {
                self.rgb = parsed
                return
            }
            if let decimal = Int(strVal.trimmingCharacters(in: .whitespacesAndNewlines)) {
                self.rgb = decimal & 0x00FFFFFF
                return
            }
            throw DecodingError.dataCorruptedError(in: container, debugDescription: "Invalid RGB color string: '\(strVal)'")
        }
        throw DecodingError.dataCorruptedError(in: container, debugDescription: "Expected RGB integer or hex string")
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(hexString)
    }
}

// MARK: - Complete Registry of All 15 Native AI Tools

/// Central registry providing discovery, schema generation, system-prompt catalog rendering
/// (with real non-empty descriptions!), and execution for all 15 native Swift AI tools.
public struct AIToolRegistry: Sendable {
    public let tools: [any NativeAITool]
    private let toolsById: [String: any NativeAITool]

    public init(tools: [any NativeAITool]? = nil) {
        let resolved: [any NativeAITool] = tools ?? [
            CalculatorTool(),
            CurrentTimeTool(),
            MindmapDrawTool(),
            BookContentSearchTool(),
            BookshelfLookupTool(),
            BookshelfOrganizeTool(),
            NotesSearchTool(),
            ReadingHistoryTool(),
            CurrentReadingMetadataTool(),
            CurrentBookTOCTool(),
            CurrentChapterContentTool(),
            ChapterContentByHrefTool(),
            TagsListTool(),
            BooksTagsListTool(),
            ApplyBookTagsTool()
        ]
        self.tools = resolved
        var map: [String: any NativeAITool] = [:]
        for tool in resolved {
            map[tool.id] = tool
        }
        self.toolsById = map
    }

    public static let shared = AIToolRegistry()

    public var allToolIds: [String] {
        tools.map(\.id)
    }

    public func tool(withId id: String) -> (any NativeAITool)? {
        toolsById[id]
    }

    /// Returns enabled tools filtered by `enabledIds` (preserving canonical order).
    public func enabledTools(enabledIds: Set<String>, includeReaderTools: Bool = true) -> [any NativeAITool] {
        let readerOnlyIds: Set<String> = [
            "current_reading_metadata",
            "current_book_toc",
            "current_chapter_content",
            "chapter_content_by_href"
        ]
        return tools.filter { tool in
            guard enabledIds.contains(tool.id) else { return false }
            if !includeReaderTools && readerOnlyIds.contains(tool.id) {
                return false
            }
            return true
        }
    }

    /// Builds non-empty human-readable tool catalog lines for the system prompt.
    /// Fixes Anx Reader's P1 bug (`langchain_registry.dart:260`) where `l10n: null` rendered all 15 tool descriptions empty!
    public func renderToolCatalogDescription(for activeTools: [any NativeAITool]) -> String {
        guard !activeTools.isEmpty else {
            return "当前未启用任何工具。"
        }
        return activeTools.map { tool in
            "- `\(tool.id)` (\(tool.displayName)): \(tool.description)"
        }.joined(separator: "\n")
    }

    /// Executes a registered tool by ID with JSON arguments and returns its structured output.
    public func execute(
        toolId: String,
        argumentsJSON: String,
        context: AIToolExecutionContext
    ) async throws -> AIToolExecutionOutput {
        guard let tool = toolsById[toolId] else {
            throw AIToolError.unknownTool(toolId)
        }
        return try await tool.execute(argumentsJSON: argumentsJSON, context: context)
    }
}

