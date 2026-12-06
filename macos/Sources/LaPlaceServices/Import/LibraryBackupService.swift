import Foundation
import LaPlaceCore
import LaPlaceEngine

public struct LibraryBackupManifest: Codable, Hashable, Sendable {
    public let version: Int
    public let createdAt: Date
    public let appName: String
    public let includesSecrets: Bool
    public let fileCount: Int

    public init(
        version: Int = 1,
        createdAt: Date = Date(),
        appName: String = "LaPlace Reader",
        includesSecrets: Bool = false,
        fileCount: Int
    ) {
        self.version = version
        self.createdAt = createdAt
        self.appName = appName
        self.includesSecrets = includesSecrets
        self.fileCount = fileCount
    }
}

public struct LibraryBackupExportResult: Sendable, Equatable {
    public let archiveURL: URL
    public let manifest: LibraryBackupManifest
    public let archiveSizeBytes: Int64

    public init(archiveURL: URL, manifest: LibraryBackupManifest, archiveSizeBytes: Int64) {
        self.archiveURL = archiveURL
        self.manifest = manifest
        self.archiveSizeBytes = archiveSizeBytes
    }
}

public struct LibraryBackupImportResult: Sendable {
    public let manifest: LibraryBackupManifest?
    public let restoredFilesCount: Int
    public let restoredPreferences: PreferencesBackupSnapshot?

    public init(
        manifest: LibraryBackupManifest?,
        restoredFilesCount: Int,
        restoredPreferences: PreferencesBackupSnapshot?
    ) {
        self.manifest = manifest
        self.restoredFilesCount = restoredFilesCount
        self.restoredPreferences = restoredPreferences
    }
}

public enum LibraryBackupError: Error, LocalizedError, Sendable {
    case missingDatabaseInArchive
    case unsafeArchivePath(String)
    case invalidArchive(String)

    public var errorDescription: String? {
        switch self {
        case .missingDatabaseInArchive:
            return "备份 ZIP 压缩包中未包含有效的 LaPlace 阅读数据库。"
        case .unsafeArchivePath(let path):
            return "检测到不安全的路径穿越条目，已拒绝该备份压缩包：\(path)"
        case .invalidArchive(let detail):
            return "无效的书库备份压缩包：\(detail)"
        }
    }
}

/// Full-library ZIP backup & restore service powered by `LaPlaceEngine.ZIPArchive` / `ZIPWriter`.
///
/// Fixes two Anx Reader P0/P1 audit issues:
/// 1. **Never doubles the `databases/` directory** (writes a single consistent `VACUUM INTO` snapshot at `databases/laplace.db`, excluding stale `-wal`/`-shm` files!).
/// 2. **Excludes Keychain secrets by default** (never dumps API keys or WebDAV passwords into plaintext ZIPs!).
///    An explicit `includeSecretsOptIn` parameter exists ONLY if the user explicitly confirms a warning in UI.
public struct LibraryBackupService: Sendable {
    private let database: DatabaseManager
    private let storage: AppStoragePaths
    private let keychain: KeychainStore

    public init(
        database: DatabaseManager,
        storage: AppStoragePaths = .shared,
        keychain: KeychainStore = .shared
    ) {
        self.database = database
        self.storage = storage
        self.keychain = keychain
    }

    /// Exports the library (DB snapshot, books, covers, fonts, backgrounds, and non-secret preferences) to a ZIP archive.
    /// Secrets are NEVER included unless `includeSecretsOptIn == true` (explicit user opt-in with security warning).
    public func exportLibraryBackup(
        to destinationURL: URL,
        preferencesSnapshot: PreferencesBackupSnapshot? = nil,
        includeSecretsOptIn: Bool = false,
        secretKeysToInclude: [String] = []
    ) async throws -> LibraryBackupExportResult {
        try storage.ensureDirectoriesExist()
        var writer = ZIPWriter()
        var entryCount = 0

        // 1. Consistent single-file SQLite snapshot (zero duplication of databases/ folder!)
        let tempSnapshotURL = storage.cacheDirectory.appendingPathComponent("backup_snapshot_\(UUID().uuidString).db")
        defer { try? FileManager.default.removeItem(at: tempSnapshotURL) }
        try await database.prepareConsistentSnapshot(to: tempSnapshotURL)
        try writer.addFile(path: "databases/laplace.db", fileURL: tempSnapshotURL, compression: .deflated)
        entryCount += 1

        // 2. Media & asset directories (books, covers, fonts, backgrounds) — never include `.laplace_secrets.json` or `logs/` or `cache/`!
        let directoryMappings: [(archivePrefix: String, localDir: URL)] = [
            ("file", storage.filesDirectory),
            ("cover", storage.coversDirectory),
            ("font", storage.fontsDirectory),
            ("bgimg", storage.backgroundsDirectory)
        ]

        let fm = FileManager.default
        for (prefix, dirURL) in directoryMappings {
            guard fm.fileExists(atPath: dirURL.path) else { continue }
            let items = (try? fm.contentsOfDirectory(
                at: dirURL,
                includingPropertiesForKeys: [.isRegularFileKey],
                options: [.skipsHiddenFiles]
            )) ?? []
            for itemURL in items.sorted(by: { $0.lastPathComponent < $1.lastPathComponent }) {
                let isRegular = (try? itemURL.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile) ?? false
                guard isRegular else { continue }
                let archivePath = "\(prefix)/\(itemURL.lastPathComponent)"
                // Skip re-compressing already-compressed formats for speed
                let ext = itemURL.pathExtension.lowercased()
                let compression: ZIPCompressionMethod = ["epub", "cbz", "jpg", "jpeg", "png", "webp", "zip"].contains(ext)
                    ? .stored
                    : .deflated
                try writer.addFile(path: archivePath, fileURL: itemURL, compression: compression)
                entryCount += 1
            }
        }

        // 3. Non-secret preferences snapshot (no API keys or passwords!)
        if let preferencesSnapshot {
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
            let prefData = try encoder.encode(preferencesSnapshot)
            try writer.addEntry(path: "preferences.json", data: prefData, compression: .deflated)
            entryCount += 1
        }

        // 4. Optional explicit opt-in secret export (OFF by default!)
        var actuallyIncludedSecrets = false
        if includeSecretsOptIn && !secretKeysToInclude.isEmpty {
            var exportedSecrets: [String: String] = [:]
            for key in secretKeysToInclude {
                if let secret = try? keychain.getString(forKey: key), !secret.isEmpty {
                    exportedSecrets[key] = secret
                }
            }
            if !exportedSecrets.isEmpty {
                let secretData = try JSONSerialization.data(withJSONObject: exportedSecrets, options: [.prettyPrinted, .sortedKeys])
                try writer.addEntry(path: "secrets_opt_in.json", data: secretData, compression: .deflated)
                entryCount += 1
                actuallyIncludedSecrets = true
            }
        }

        // 5. Manifest
        let manifest = LibraryBackupManifest(
            version: 1,
            createdAt: Date(),
            appName: "LaPlace Reader",
            includesSecrets: actuallyIncludedSecrets,
            fileCount: entryCount
        )
        let manifestEncoder = JSONEncoder()
        manifestEncoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        let manifestData = try manifestEncoder.encode(manifest)
        try writer.addEntry(path: "manifest.json", data: manifestData, compression: .deflated)

        try writer.write(to: destinationURL)
        let attrs = try fm.attributesOfItem(atPath: destinationURL.path)
        let archiveSize = (attrs[.size] as? NSNumber)?.int64Value ?? 0

        return LibraryBackupExportResult(
            archiveURL: destinationURL,
            manifest: manifest,
            archiveSizeBytes: archiveSize
        )
    }

    /// Restores a full library ZIP archive safely:
    /// - Validates every entry path against path traversal (`..` / absolute paths)
    /// - Verifies SQLite integrity BEFORE replacing the active database (auto-backing up current DB!)
    /// - Restores books, covers, fonts, backgrounds, and returns decoded non-secret preferences snapshot.
    public func importLibraryBackup(
        from archiveURL: URL,
        restoreOptInSecrets: Bool = false
    ) async throws -> LibraryBackupImportResult {
        try storage.ensureDirectoriesExist()
        let archive: ZIPArchive
        do {
            archive = try ZIPArchive(url: archiveURL)
        } catch {
            throw LibraryBackupError.invalidArchive(error.localizedDescription)
        }

        // Security check: reject any suspicious path traversal entry
        for entry in archive.entries {
            if entry.path.hasPrefix("/") || entry.path.contains("..") {
                throw LibraryBackupError.unsafeArchivePath(entry.path)
            }
        }

        // Locate SQLite database inside archive
        guard let dbEntry = archive.entry(forPath: "databases/laplace.db")
                ?? archive.entries.first(where: { !$0.isDirectory && $0.path.hasSuffix(".db") }) else {
            throw LibraryBackupError.missingDatabaseInArchive
        }

        let stagingDBURL = storage.cacheDirectory.appendingPathComponent("restore_staging_\(UUID().uuidString).db")
        defer { try? FileManager.default.removeItem(at: stagingDBURL) }
        let dbData = try archive.extract(dbEntry)
        try dbData.write(to: stagingDBURL, options: .atomic)

        // Verify integrity BEFORE mutating active DB or local files
        _ = try DatabaseManager.integrityCheck(at: stagingDBURL)
        try await database.atomicReplaceDatabase(with: stagingDBURL, backupDirectory: storage.backupsDirectory)

        var restoredCount = 1
        var manifest: LibraryBackupManifest?
        var prefsSnapshot: PreferencesBackupSnapshot?

        if let manifestEntry = archive.entry(forPath: "manifest.json"),
           let data = try? archive.extract(manifestEntry) {
            manifest = try? JSONDecoder().decode(LibraryBackupManifest.self, from: data)
        }

        if let prefEntry = archive.entry(forPath: "preferences.json"),
           let data = try? archive.extract(prefEntry) {
            prefsSnapshot = try? JSONDecoder().decode(PreferencesBackupSnapshot.self, from: data)
        }

        let targetDirs: [String: URL] = [
            "file": storage.filesDirectory,
            "cover": storage.coversDirectory,
            "font": storage.fontsDirectory,
            "bgimg": storage.backgroundsDirectory
        ]

        let fm = FileManager.default
        for entry in archive.entries where !entry.isDirectory {
            let parts = entry.path.split(separator: "/", maxSplits: 1).map(String.init)
            guard parts.count == 2,
                  let targetDir = targetDirs[parts[0]] else {
                continue
            }
            let fileName = (parts[1] as NSString).lastPathComponent
            guard !fileName.isEmpty, fileName != ".", fileName != ".." else { continue }
            try fm.createDirectory(at: targetDir, withIntermediateDirectories: true)
            let destURL = targetDir.appendingPathComponent(fileName)
            let data = try archive.extract(entry)
            try data.write(to: destURL, options: .atomic)
            restoredCount += 1
        }

        if restoreOptInSecrets,
           let secretsEntry = archive.entry(forPath: "secrets_opt_in.json"),
           let data = try? archive.extract(secretsEntry),
           let dict = try? JSONSerialization.jsonObject(with: data) as? [String: String] {
            for (k, v) in dict where !v.isEmpty {
                try? keychain.setString(v, forKey: k)
            }
        }

        return LibraryBackupImportResult(
            manifest: manifest,
            restoredFilesCount: restoredCount,
            restoredPreferences: prefsSnapshot
        )
    }
}
