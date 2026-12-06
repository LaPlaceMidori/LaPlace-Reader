import Foundation

public struct AppStoragePaths: Sendable, Hashable {
    public static let shared = AppStoragePaths()

    public let baseDirectory: URL
    public let cacheDirectory: URL

    public init(baseDirectory: URL? = nil, cacheDirectory: URL? = nil) {
        let fm = FileManager.default
        if let baseDirectory {
            self.baseDirectory = baseDirectory
            self.cacheDirectory = cacheDirectory ?? baseDirectory.appendingPathComponent("cache", isDirectory: true)
        } else {
            let appSupport = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
                ?? URL(fileURLWithPath: NSTemporaryDirectory(), isDirectory: true)
            self.baseDirectory = appSupport.appendingPathComponent("LaPlace Reader", isDirectory: true)

            let caches = fm.urls(for: .cachesDirectory, in: .userDomainMask).first
                ?? self.baseDirectory.appendingPathComponent("cache", isDirectory: true)
            self.cacheDirectory = cacheDirectory ?? caches.appendingPathComponent("com.laplacereader.app", isDirectory: true)
        }
    }

    public var databaseDirectory: URL {
        baseDirectory.appendingPathComponent("databases", isDirectory: true)
    }

    public var databaseFileURL: URL {
        databaseDirectory.appendingPathComponent("laplace.db")
    }

    public var filesDirectory: URL {
        baseDirectory.appendingPathComponent("file", isDirectory: true)
    }

    public var coversDirectory: URL {
        baseDirectory.appendingPathComponent("cover", isDirectory: true)
    }

    public var fontsDirectory: URL {
        baseDirectory.appendingPathComponent("font", isDirectory: true)
    }

    public var backgroundsDirectory: URL {
        baseDirectory.appendingPathComponent("bgimg", isDirectory: true)
    }

    public var certificatesDirectory: URL {
        baseDirectory.appendingPathComponent("certs", isDirectory: true)
    }

    public var backupsDirectory: URL {
        baseDirectory.appendingPathComponent("backups", isDirectory: true)
    }

    public var logsDirectory: URL {
        baseDirectory.appendingPathComponent("logs", isDirectory: true)
    }

    public var logFileURL: URL {
        logsDirectory.appendingPathComponent("laplace.log")
    }

    public var allDirectories: [URL] {
        [
            baseDirectory,
            databaseDirectory,
            filesDirectory,
            coversDirectory,
            fontsDirectory,
            backgroundsDirectory,
            certificatesDirectory,
            backupsDirectory,
            logsDirectory,
            cacheDirectory
        ]
    }

    public func ensureDirectoriesExist() throws {
        let fm = FileManager.default
        for dir in allDirectories {
            try fm.createDirectory(at: dir, withIntermediateDirectories: true)
        }
    }

    public func calculateStorageBreakdown() -> StorageBreakdown {
        StorageBreakdown(
            databaseBytes: Self.directorySize(at: databaseDirectory),
            booksBytes: Self.directorySize(at: filesDirectory),
            coversBytes: Self.directorySize(at: coversDirectory),
            fontsBytes: Self.directorySize(at: fontsDirectory),
            backgroundsBytes: Self.directorySize(at: backgroundsDirectory),
            cacheBytes: Self.directorySize(at: cacheDirectory),
            logsBytes: Self.directorySize(at: logsDirectory)
        )
    }

    public func clearCache() throws {
        let fm = FileManager.default
        guard fm.fileExists(atPath: cacheDirectory.path) else { return }
        let items = try fm.contentsOfDirectory(at: cacheDirectory, includingPropertiesForKeys: nil)
        for item in items {
            try? fm.removeItem(at: item)
        }
    }

    public func listImportedFonts() -> [URL] {
        let fm = FileManager.default
        let exts: Set<String> = ["ttf", "otf", "ttc", "woff", "woff2"]
        let items = (try? fm.contentsOfDirectory(at: fontsDirectory, includingPropertiesForKeys: nil, options: [.skipsHiddenFiles])) ?? []
        return items.filter { exts.contains($0.pathExtension.lowercased()) }.sorted { $0.lastPathComponent < $1.lastPathComponent }
    }

    public func listCustomBackgrounds() -> [URL] {
        let fm = FileManager.default
        let exts: Set<String> = ["png", "jpg", "jpeg", "webp", "heic"]
        let items = (try? fm.contentsOfDirectory(at: backgroundsDirectory, includingPropertiesForKeys: nil, options: [.skipsHiddenFiles])) ?? []
        return items.filter { exts.contains($0.pathExtension.lowercased()) }.sorted { $0.lastPathComponent < $1.lastPathComponent }
    }

    public func listCertificates() -> [URL] {
        let fm = FileManager.default
        let exts: Set<String> = ["pem", "cer", "crt", "der"]
        let items = (try? fm.contentsOfDirectory(at: certificatesDirectory, includingPropertiesForKeys: nil, options: [.skipsHiddenFiles])) ?? []
        return items.filter { exts.contains($0.pathExtension.lowercased()) }.sorted { $0.lastPathComponent < $1.lastPathComponent }
    }

    public static func directorySize(at url: URL) -> Int64 {
        let fm = FileManager.default
        guard fm.fileExists(atPath: url.path) else { return 0 }
        var total: Int64 = 0
        guard let enumerator = fm.enumerator(
            at: url,
            includingPropertiesForKeys: [.fileSizeKey, .isRegularFileKey],
            options: [.skipsHiddenFiles]
        ) else {
            return 0
        }
        for case let fileURL as URL in enumerator {
            guard let values = try? fileURL.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey]),
                  values.isRegularFile == true,
                  let size = values.fileSize else { continue }
            total += Int64(size)
        }
        return total
    }
}
