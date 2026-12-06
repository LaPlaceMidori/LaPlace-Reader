import CryptoKit
import Foundation
import LaPlaceCore
import LaPlaceEngine

public struct BookImportCandidate: Identifiable, Hashable, Sendable {
    public let id: UUID
    public let sourceURL: URL
    public let fileName: String
    public let format: BookFormat?
    public let fileSize: Int64
    public let md5: String?
    public let existingDuplicate: Book?
    public let errorMessage: String?

    public var isSupported: Bool { format != nil && errorMessage == nil }
    public var isDuplicate: Bool { existingDuplicate != nil }

    public init(
        id: UUID = UUID(),
        sourceURL: URL,
        fileName: String,
        format: BookFormat?,
        fileSize: Int64,
        md5: String?,
        existingDuplicate: Book? = nil,
        errorMessage: String? = nil
    ) {
        self.id = id
        self.sourceURL = sourceURL
        self.fileName = fileName
        self.format = format
        self.fileSize = fileSize
        self.md5 = md5
        self.existingDuplicate = existingDuplicate
        self.errorMessage = errorMessage
    }
}

public struct BookImportReport: Sendable {
    public let importedBooks: [Book]
    public let skippedDuplicates: [URL]
    public let failures: [(url: URL, reason: String)]

    public init(
        importedBooks: [Book] = [],
        skippedDuplicates: [URL] = [],
        failures: [(url: URL, reason: String)] = []
    ) {
        self.importedBooks = importedBooks
        self.skippedDuplicates = skippedDuplicates
        self.failures = failures
    }
}

public struct BatchMD5Result: Sendable, Equatable {
    public let updatedCount: Int
    public let skippedAlreadyHasMD5: Int
    public let missingFileCount: Int
    public let failedCount: Int
}

public enum BookImportError: Error, LocalizedError, Sendable {
    case fileNotFound(String)
    case unsupportedFormat(String)
    case duplicateBook(existingTitle: String)
    case failedToCopyFile(String)

    public var errorDescription: String? {
        switch self {
        case .fileNotFound(let path):
            return "未找到文件：\(path)"
        case .unsupportedFormat(let ext):
            return "不支持的电子书格式：\(ext)"
        case .duplicateBook(let title):
            return "该书籍已在书库中：《\(title)》。"
        case .failedToCopyFile(let detail):
            return "导入书籍文件失败：\(detail)"
        }
    }
}

/// Native book import service with streaming 256 KB MD5 hashing (zero OOM!), duplicate detection,
/// WebDAV/Nutstore-safe filename sanitization, native metadata/cover extraction via `BookEngineRouter`,
/// safe book-file replacement, and SQLite persistence.
public struct BookImportService: Sendable {
    public static let md5ChunkSizeBytes = 256 * 1024 // 256 KB streaming chunks

    private let database: DatabaseManager
    private let bookRepository: BookRepository
    private let storage: AppStoragePaths
    private let engineRouter: BookEngineRouter

    public init(
        database: DatabaseManager,
        storage: AppStoragePaths = .shared,
        engineRouter: BookEngineRouter = BookEngineRouter()
    ) {
        self.database = database
        self.bookRepository = BookRepository(db: database)
        self.storage = storage
        self.engineRouter = engineRouter
    }

    // MARK: - Streaming MD5 (256 KB Chunks — Zero OOM!)

    /// Computes lowercase hex MD5 of any file using 256 KB streaming chunks via `CryptoKit.Insecure.MD5`.
    /// Fixes Anx Reader's `readAsBytes()` full-file OOM & main-thread hang.
    public static func computeStreamingMD5(of fileURL: URL) async throws -> String {
        try await Task.detached(priority: .utility) {
            try computeStreamingMD5Sync(of: fileURL)
        }.value
    }

    public static func computeStreamingMD5Sync(of fileURL: URL) throws -> String {
        guard FileManager.default.fileExists(atPath: fileURL.path) else {
            throw BookImportError.fileNotFound(fileURL.path)
        }
        let handle = try FileHandle(forReadingFrom: fileURL)
        defer { try? handle.close() }

        var hasher = Insecure.MD5()
        while true {
            try Task.checkCancellation()
            guard let chunk = try handle.read(upToCount: md5ChunkSizeBytes), !chunk.isEmpty else {
                break
            }
            hasher.update(data: chunk)
        }
        let digest = hasher.finalize()
        return digest.map { String(format: "%02x", $0) }.joined()
    }

    // MARK: - Filename Sanitization (Anx #989 Nutstore/WebDAV Safe)

    /// Strips special characters `<>:"/\|?*#%&@$^+={}[]~;!` and control chars, truncates safely,
    /// and ensures non-empty stems so files sync cleanly across macOS and all WebDAV servers.
    public static func sanitizeFileStem(_ raw: String, maxLength: Int = 40) -> String {
        let forbidden = CharacterSet(charactersIn: "<>:\"/\\|?*#%&@$^+={}[]~;!")
            .union(.controlCharacters)
            .union(.newlines)
        var cleaned = raw.components(separatedBy: forbidden).joined(separator: "_")
        cleaned = cleaned.replacingOccurrences(of: #"_+"#, with: "_", options: .regularExpression)
        cleaned = cleaned.trimmingCharacters(in: CharacterSet(charactersIn: " ._"))
        if cleaned.isEmpty {
            cleaned = "book"
        }
        if cleaned.count > maxLength {
            cleaned = String(cleaned.prefix(maxLength)).trimmingCharacters(in: CharacterSet(charactersIn: " ._"))
        }
        return cleaned.isEmpty ? "book" : cleaned
    }

    // MARK: - Pre-Import Inspection (Duplicate Check)

    /// Scans selected URLs, detects format, streams MD5, and checks for existing duplicates in SQLite.
    public func inspectFiles(at urls: [URL]) async -> [BookImportCandidate] {
        var candidates: [BookImportCandidate] = []
        candidates.reserveCapacity(urls.count)

        let fm = FileManager.default
        for url in urls {
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }

            let fileName = url.lastPathComponent
            guard fm.fileExists(atPath: url.path) else {
                candidates.append(BookImportCandidate(
                    sourceURL: url,
                    fileName: fileName,
                    format: nil,
                    fileSize: 0,
                    md5: nil,
                    errorMessage: "文件不存在。"
                ))
                continue
            }

            let format = try? BookEngineRouter.resolveFormat(for: url)
            let fileSize = ((try? fm.attributesOfItem(atPath: url.path)[.size]) as? NSNumber)?.int64Value ?? 0

            guard let format else {
                candidates.append(BookImportCandidate(
                    sourceURL: url,
                    fileName: fileName,
                    format: nil,
                    fileSize: fileSize,
                    md5: nil,
                    errorMessage: "不支持的格式：.\(url.pathExtension)"
                ))
                continue
            }

            do {
                let md5 = try await Self.computeStreamingMD5(of: url)
                let duplicate = try await bookRepository.fetchByMD5(md5, includeDeleted: false)
                candidates.append(BookImportCandidate(
                    sourceURL: url,
                    fileName: fileName,
                    format: format,
                    fileSize: fileSize,
                    md5: md5,
                    existingDuplicate: duplicate
                ))
            } catch {
                candidates.append(BookImportCandidate(
                    sourceURL: url,
                    fileName: fileName,
                    format: format,
                    fileSize: fileSize,
                    md5: nil,
                    errorMessage: error.localizedDescription
                ))
            }
        }
        return candidates
    }

    // MARK: - Import Single & Batch Books

    /// Imports a single book file: extracts metadata & cover via `BookEngineRouter`, copies file
    /// to `storage.filesDirectory` with a safe sanitized filename, writes cover to `storage.coversDirectory`,
    /// and inserts the `Book` record into SQLite.
    public func importBook(
        from sourceURL: URL,
        skipIfDuplicate: Bool = true,
        targetGroupId: Int64 = 0
    ) async throws -> Book {
        let scoped = sourceURL.startAccessingSecurityScopedResource()
        defer { if scoped { sourceURL.stopAccessingSecurityScopedResource() } }

        let fm = FileManager.default
        guard fm.fileExists(atPath: sourceURL.path) else {
            throw BookImportError.fileNotFound(sourceURL.path)
        }
        try storage.ensureDirectoriesExist()

        let format = try BookEngineRouter.resolveFormat(for: sourceURL)
        let md5 = try await Self.computeStreamingMD5(of: sourceURL)

        if skipIfDuplicate, let existing = try await bookRepository.fetchByMD5(md5, includeDeleted: false) {
            throw BookImportError.duplicateBook(existingTitle: existing.title)
        }

        let attrs = try fm.attributesOfItem(atPath: sourceURL.path)
        let fileSize = (attrs[.size] as? NSNumber)?.int64Value ?? 0

        // Extract metadata and cover natively in Swift via BookEngineRouter (zero headless WebView!)
        let metadata: BookMetadata
        do {
            metadata = try await engineRouter.extractMetadata(at: sourceURL)
        } catch {
            // Fallback to filename metadata if parser had trouble reading cover/header
            let stem = sourceURL.deletingPathExtension().lastPathComponent
            metadata = BookMetadata(title: stem.isEmpty ? "未命名书籍" : stem, format: format)
        }

        let timestamp = Int64(Date().timeIntervalSince1970 * 1000)
        let stem = Self.sanitizeFileStem(metadata.title.isEmpty ? sourceURL.deletingPathExtension().lastPathComponent : metadata.title)
        let ext = sourceURL.lastPathComponent.lowercased().hasSuffix(".fb2.zip") ? "fb2.zip" : format.fileExtension
        let safeBookFilename = "\(stem)_\(timestamp).\(ext)"
        let destinationFileURL = storage.filesDirectory.appendingPathComponent(safeBookFilename)

        do {
            try fm.copyItem(at: sourceURL, to: destinationFileURL)
        } catch {
            throw BookImportError.failedToCopyFile(error.localizedDescription)
        }

        var coverRelativePath = ""
        if let coverData = metadata.coverImageData, !coverData.isEmpty {
            let coverExt = Self.detectImageExtension(coverData)
            let safeCoverFilename = "\(stem)_\(timestamp).\(coverExt)"
            let coverURL = storage.coversDirectory.appendingPathComponent(safeCoverFilename)
            if (try? coverData.write(to: coverURL, options: .atomic)) != nil {
                coverRelativePath = "cover/\(safeCoverFilename)"
            }
        }

        let newBook = Book(
            title: metadata.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                ? sourceURL.deletingPathExtension().lastPathComponent
                : metadata.title.trimmingCharacters(in: .whitespacesAndNewlines),
            author: metadata.author.trimmingCharacters(in: .whitespacesAndNewlines),
            description: metadata.description.trimmingCharacters(in: .whitespacesAndNewlines),
            filePath: "file/\(safeBookFilename)",
            coverPath: coverRelativePath,
            format: format,
            groupId: targetGroupId,
            fileMd5: md5,
            fileSize: fileSize,
            isDeleted: false,
            createTime: Date(),
            updateTime: Date()
        )

        do {
            return try await bookRepository.insert(newBook)
        } catch {
            // Roll back copied files if DB insert fails
            try? fm.removeItem(at: destinationFileURL)
            if !coverRelativePath.isEmpty {
                let coverURL = newBook.resolvedCoverURL(storage: storage)
                if let coverURL { try? fm.removeItem(at: coverURL) }
            }
            throw error
        }
    }

    /// Imports multiple book files sequentially with progress reporting.
    public func importBooks(
        from urls: [URL],
        skipDuplicates: Bool = true,
        targetGroupId: Int64 = 0,
        onProgress: (@Sendable (Int, Int, String) -> Void)? = nil
    ) async -> BookImportReport {
        var imported: [Book] = []
        var skipped: [URL] = []
        var failures: [(URL, String)] = []

        for (idx, url) in urls.enumerated() {
            onProgress?(idx, urls.count, url.lastPathComponent)
            do {
                let book = try await importBook(
                    from: url,
                    skipIfDuplicate: skipDuplicates,
                    targetGroupId: targetGroupId
                )
                imported.append(book)
            } catch BookImportError.duplicateBook {
                skipped.append(url)
            } catch {
                failures.append((url, error.localizedDescription))
            }
        }
        onProgress?(urls.count, urls.count, "完成")
        return BookImportReport(importedBooks: imported, skippedDuplicates: skipped, failures: failures)
    }

    /// Safely replaces an existing book's underlying file (updating MD5, size, format, and cleaning up old file)
    /// WITHOUT creating duplicate DB rows or deleting the book record (fixes Anx's destructive `resetBookCover` bug!).
    public func replaceBookFile(for book: Book, with newSourceURL: URL) async throws -> Book {
        let scoped = newSourceURL.startAccessingSecurityScopedResource()
        defer { if scoped { newSourceURL.stopAccessingSecurityScopedResource() } }

        let fm = FileManager.default
        guard fm.fileExists(atPath: newSourceURL.path) else {
            throw BookImportError.fileNotFound(newSourceURL.path)
        }
        try storage.ensureDirectoriesExist()

        let format = try BookEngineRouter.resolveFormat(for: newSourceURL)
        let md5 = try await Self.computeStreamingMD5(of: newSourceURL)
        let attrs = try fm.attributesOfItem(atPath: newSourceURL.path)
        let fileSize = (attrs[.size] as? NSNumber)?.int64Value ?? 0

        let timestamp = Int64(Date().timeIntervalSince1970 * 1000)
        let stem = Self.sanitizeFileStem(book.title)
        let ext = newSourceURL.lastPathComponent.lowercased().hasSuffix(".fb2.zip") ? "fb2.zip" : format.fileExtension
        let newFileName = "\(stem)_\(timestamp).\(ext)"
        let newFileURL = storage.filesDirectory.appendingPathComponent(newFileName)

        try fm.copyItem(at: newSourceURL, to: newFileURL)

        let oldFileURL = book.resolvedFileURL(storage: storage)
        var updated = book
        updated.filePath = "file/\(newFileName)"
        updated.format = format
        updated.fileMd5 = md5
        updated.fileSize = fileSize
        updated.updateTime = Date()

        do {
            try await bookRepository.update(updated)
            if oldFileURL.path != newFileURL.path, fm.fileExists(atPath: oldFileURL.path) {
                try? fm.removeItem(at: oldFileURL)
            }
            return updated
        } catch {
            try? fm.removeItem(at: newFileURL)
            throw error
        }
    }

    /// Batch-calculates missing MD5 hashes for all non-deleted books whose local files exist (Diagnostics tool).
    public func recalculateMissingMD5s(
        recalculateAll: Bool = false,
        onProgress: (@Sendable (Int, Int) -> Void)? = nil
    ) async throws -> BatchMD5Result {
        let books = try await bookRepository.fetchAll(includeDeleted: false)
        let fm = FileManager.default
        var updated = 0
        var skipped = 0
        var missing = 0
        var failed = 0

        for (idx, var book) in books.enumerated() {
            try Task.checkCancellation()
            onProgress?(idx, books.count)

            if !recalculateAll, let existing = book.fileMd5, !existing.isEmpty {
                skipped += 1
                continue
            }

            let fileURL = book.resolvedFileURL(storage: storage)
            guard fm.fileExists(atPath: fileURL.path) else {
                missing += 1
                continue
            }

            do {
                let md5 = try await Self.computeStreamingMD5(of: fileURL)
                let size = ((try? fm.attributesOfItem(atPath: fileURL.path)[.size]) as? NSNumber)?.int64Value ?? book.fileSize
                book.fileMd5 = md5
                book.fileSize = size
                try await bookRepository.update(book)
                updated += 1
            } catch {
                failed += 1
            }
        }

        onProgress?(books.count, books.count)
        return BatchMD5Result(
            updatedCount: updated,
            skippedAlreadyHasMD5: skipped,
            missingFileCount: missing,
            failedCount: failed
        )
    }

    private static func detectImageExtension(_ data: Data) -> String {
        guard data.count >= 12 else { return "jpg" }
        let bytes = [UInt8](data.prefix(12))
        if bytes[0] == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4E && bytes[3] == 0x47 {
            return "png"
        }
        if bytes[0] == 0x52 && bytes[1] == 0x49 && bytes[2] == 0x46 && bytes[3] == 0x46 &&
           bytes[8] == 0x57 && bytes[9] == 0x45 && bytes[10] == 0x42 && bytes[11] == 0x50 {
            return "webp"
        }
        if bytes[0] == 0x47 && bytes[1] == 0x49 && bytes[2] == 0x46 {
            return "gif"
        }
        return "jpg"
    }
}
