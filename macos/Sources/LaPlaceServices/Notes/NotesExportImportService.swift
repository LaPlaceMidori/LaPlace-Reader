import Foundation
import LaPlaceCore

public struct NotesExportOutput: Sendable, Equatable {
    public let format: NotesExportFormat
    public let data: Data
    public let text: String
    public let suggestedFilename: String

    public init(format: NotesExportFormat, data: Data, text: String, suggestedFilename: String) {
        self.format = format
        self.data = data
        self.text = text
        self.suggestedFilename = suggestedFilename
    }
}

public struct NotesImportInspection: Sendable, Equatable {
    public let payload: NotesJSONPayload
    public let matchKind: NotesJSONMatchKind
    public let noteCount: Int

    public init(payload: NotesJSONPayload, matchKind: NotesJSONMatchKind, noteCount: Int) {
        self.payload = payload
        self.matchKind = matchKind
        self.noteCount = noteCount
    }
}

public struct NotesImportSummary: Sendable, Equatable {
    public let matchKind: NotesJSONMatchKind
    public let importedCount: Int
    public let updatedCount: Int
    public let skippedOlderCount: Int

    public init(matchKind: NotesJSONMatchKind, importedCount: Int, updatedCount: Int, skippedOlderCount: Int) {
        self.matchKind = matchKind
        self.importedCount = importedCount
        self.updatedCount = updatedCount
        self.skippedOlderCount = skippedOlderCount
    }
}

public enum NotesTransferError: Error, LocalizedError, Sendable {
    case invalidJSON(String)
    case fingerprintMismatch(expectedTitle: String, incomingTitle: String)
    case fuzzyMatchRequiresConfirmation(incomingTitle: String, incomingAuthor: String)

    public var errorDescription: String? {
        switch self {
        case .invalidJSON(let detail):
            return "无效的笔记 JSON 文件：\(detail)"
        case .fingerprintMismatch(let expected, let incoming):
            return "该笔记文件属于《\(incoming)》，与当前书籍《\(expected)》不匹配。"
        case .fuzzyMatchRequiresConfirmation(let title, let author):
            return "文件 MD5 不一致，但书名与作者匹配（《\(title)》/ \(author)），请确认是否执行模糊匹配导入。"
        }
    }
}

/// Exports book notes in all 5 formats (Copy plain text, Markdown with chapter merge, TXT,
/// **UTF-8 with BOM CSV**, and **Anx-compatible Notes JSON v1**) and imports Notes JSON with
/// exact MD5 / fuzzy title+author fingerprint matching and timestamp-aware conflict resolution.
public struct NotesExportImportService: Sendable {
    /// UTF-8 Byte Order Mark (`0xEF, 0xBB, 0xBF`) ensuring Excel opens CJK, Cyrillic, Arabic,
    /// accented Latin, and Emoji CSV files cleanly without Anx Reader's GBK data corruption!
    public static let utf8BOM = Data([0xEF, 0xBB, 0xBF])

    public init() {}

    // MARK: - Export

    public func exportNotes(
        book: Book,
        notes: [BookNote],
        format: NotesExportFormat,
        mergeChapters: Bool = true
    ) throws -> NotesExportOutput {
        let baseName = sanitizeFileStem(book.title.isEmpty ? "notes" : book.title)

        switch format {
        case .copy:
            let text = renderPlainCopy(book: book, notes: notes)
            return NotesExportOutput(
                format: .copy,
                data: Data(text.utf8),
                text: text,
                suggestedFilename: "\(baseName)_notes.txt"
            )

        case .markdown:
            let text = renderMarkdown(book: book, notes: notes, mergeChapters: mergeChapters)
            return NotesExportOutput(
                format: .markdown,
                data: Data(text.utf8),
                text: text,
                suggestedFilename: "\(baseName)_notes.md"
            )

        case .txt:
            let text = renderTXT(book: book, notes: notes, mergeChapters: mergeChapters)
            return NotesExportOutput(
                format: .txt,
                data: Data(text.utf8),
                text: text,
                suggestedFilename: "\(baseName)_notes.txt"
            )

        case .csv:
            let csvText = renderCSV(book: book, notes: notes)
            var data = Self.utf8BOM
            data.append(Data(csvText.utf8))
            return NotesExportOutput(
                format: .csv,
                data: data,
                text: csvText,
                suggestedFilename: "\(baseName)_notes.csv"
            )

        case .json:
            let payload = NotesJSONPayload.build(book: book, notes: notes)
            let data = try payload.encodePrettyJSON()
            let text = String(data: data, encoding: .utf8) ?? ""
            return NotesExportOutput(
                format: .json,
                data: data,
                text: text,
                suggestedFilename: "\(baseName)_notes.json"
            )
        }
    }

    // MARK: - Import (Anx-compatible Notes JSON v1)

    /// Parses a Notes JSON payload and inspects its fingerprint match against `targetBook`.
    public func inspectNotesJSON(data: Data, targetBook: Book) throws -> NotesImportInspection {
        let payload: NotesJSONPayload
        do {
            payload = try NotesJSONPayload.decode(from: data)
        } catch {
            throw NotesTransferError.invalidJSON(error.localizedDescription)
        }
        let matchKind = payload.book.match(against: targetBook)
        return NotesImportInspection(
            payload: payload,
            matchKind: matchKind,
            noteCount: payload.notes.count
        )
    }

    /// Imports Anx-compatible Notes JSON v1 into `targetBook` using timestamp-aware conflict resolution:
    /// - `.exactMd5`: imports directly
    /// - `.fuzzyTitleAuthor`: requires `allowFuzzyMatch == true`
    /// - `.none`: rejects unless `allowMismatchOverride == true`
    /// - Existing notes matching `(bookId, location, type)` are updated only when incoming `updateTime >= existing.updateTime` (unless `forceOverwrite == true`).
    public func importNotesJSON(
        data: Data,
        targetBook: Book,
        noteRepository: NoteRepository,
        allowFuzzyMatch: Bool = false,
        allowMismatchOverride: Bool = false,
        forceOverwrite: Bool = false
    ) async throws -> NotesImportSummary {
        let inspection = try inspectNotesJSON(data: data, targetBook: targetBook)

        switch inspection.matchKind {
        case .exactMd5:
            break
        case .fuzzyTitleAuthor:
            guard allowFuzzyMatch else {
                throw NotesTransferError.fuzzyMatchRequiresConfirmation(
                    incomingTitle: inspection.payload.book.title,
                    incomingAuthor: inspection.payload.book.author
                )
            }
        case .none:
            guard allowMismatchOverride else {
                throw NotesTransferError.fingerprintMismatch(
                    expectedTitle: targetBook.title,
                    incomingTitle: inspection.payload.book.title
                )
            }
        }

        let existingNotes = try await noteRepository.fetchNotes(bookId: targetBook.id)
        var existingByKey: [String: BookNote] = [:]
        for existing in existingNotes {
            let key = "\(existing.location)|\(existing.type.rawValue)"
            existingByKey[key] = existing
        }

        var importedCount = 0
        var updatedCount = 0
        var skippedOlderCount = 0

        for item in inspection.payload.notes {
            let incoming = item.toBookNote(bookId: targetBook.id)
            let key = "\(incoming.location)|\(incoming.type.rawValue)"
            if let existing = existingByKey[key] {
                if forceOverwrite || incoming.updateTime >= existing.updateTime {
                    _ = try await noteRepository.upsertByLocation(incoming, forceOverwrite: true)
                    updatedCount += 1
                } else {
                    skippedOlderCount += 1
                }
            } else {
                let inserted = try await noteRepository.insert(incoming)
                existingByKey[key] = inserted
                importedCount += 1
            }
        }

        return NotesImportSummary(
            matchKind: inspection.matchKind,
            importedCount: importedCount,
            updatedCount: updatedCount,
            skippedOlderCount: skippedOlderCount
        )
    }

    // MARK: - Format Renderers

    private func renderPlainCopy(book: Book, notes: [BookNote]) -> String {
        var lines: [String] = []
        lines.append("\(book.title)\(book.author.isEmpty ? "" : " — \(book.author)")")
        lines.append("")
        for note in notes {
            if !note.chapter.isEmpty {
                lines.append("[\(note.chapter)]")
            }
            lines.append(note.content)
            if let comment = note.readerNote?.trimmingCharacters(in: .whitespacesAndNewlines), !comment.isEmpty {
                lines.append("想法：\(comment)")
            }
            lines.append("")
        }
        return lines.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private func renderMarkdown(book: Book, notes: [BookNote], mergeChapters: Bool) -> String {
        var lines: [String] = []
        lines.append("# \(book.title)")
        if !book.author.isEmpty {
            lines.append("*\(book.author)*")
        }
        lines.append("")

        var lastChapter: String?
        for note in notes {
            let chapterTitle = note.chapter.trimmingCharacters(in: .whitespacesAndNewlines)
            if !chapterTitle.isEmpty {
                if !mergeChapters || chapterTitle != lastChapter {
                    lines.append("## \(chapterTitle)")
                    lines.append("")
                    lastChapter = chapterTitle
                }
            }

            let quotedContent = note.content
                .components(separatedBy: .newlines)
                .map { "> \($0)" }
                .joined(separator: "\n")
            lines.append(quotedContent)
            lines.append("")

            if let comment = note.readerNote?.trimmingCharacters(in: .whitespacesAndNewlines), !comment.isEmpty {
                lines.append("**想法：** \(comment)")
                lines.append("")
            }

            lines.append("<sub>\(note.type.displayName) · \(ISO8601DateHelper.string(from: note.updateTime))</sub>")
            lines.append("")
            lines.append("---")
            lines.append("")
        }
        return lines.joined(separator: "\n")
    }

    private func renderTXT(book: Book, notes: [BookNote], mergeChapters: Bool) -> String {
        var lines: [String] = []
        lines.append(book.title)
        if !book.author.isEmpty {
            lines.append("作者：\(book.author)")
        }
        lines.append(String(repeating: "=", count: 48))
        lines.append("")

        var lastChapter: String?
        for note in notes {
            let chapterTitle = note.chapter.trimmingCharacters(in: .whitespacesAndNewlines)
            if !chapterTitle.isEmpty && (!mergeChapters || chapterTitle != lastChapter) {
                lines.append("[\(chapterTitle)]")
                lines.append(String(repeating: "-", count: 32))
                lastChapter = chapterTitle
            }
            lines.append(note.content)
            if let comment = note.readerNote?.trimmingCharacters(in: .whitespacesAndNewlines), !comment.isEmpty {
                lines.append("  -> \(comment)")
            }
            lines.append("  （\(note.type.displayName) | \(ISO8601DateHelper.string(from: note.updateTime))）")
            lines.append("")
        }
        return lines.joined(separator: "\n")
    }

    private func renderCSV(book: Book, notes: [BookNote]) -> String {
        var rows: [String] = []
        let header = ["书名", "作者", "章节", "摘录内容", "笔记", "类型", "颜色", "位置", "创建时间", "更新时间"]
        rows.append(header.map(csvEscape).joined(separator: ","))

        for note in notes {
            let cols = [
                book.title,
                book.author,
                note.chapter,
                note.content,
                note.readerNote ?? "",
                note.type.displayName,
                note.colorHex,
                note.location,
                ISO8601DateHelper.string(from: note.createTime),
                ISO8601DateHelper.string(from: note.updateTime)
            ]
            rows.append(cols.map(csvEscape).joined(separator: ","))
        }
        return rows.joined(separator: "\r\n") + "\r\n"
    }

    private func csvEscape(_ field: String) -> String {
        let needsQuotes = field.contains(",") || field.contains("\"") || field.contains("\n") || field.contains("\r")
        if !needsQuotes {
            return field
        }
        return "\"" + field.replacingOccurrences(of: "\"", with: "\"\"") + "\""
    }

    private func sanitizeFileStem(_ raw: String) -> String {
        let illegal = CharacterSet(charactersIn: "<>:\"/\\|?*#%&@$^+={}[]~;!")
        let cleaned = raw.components(separatedBy: illegal).joined(separator: "_")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        return cleaned.isEmpty ? "notes" : String(cleaned.prefix(48))
    }
}
