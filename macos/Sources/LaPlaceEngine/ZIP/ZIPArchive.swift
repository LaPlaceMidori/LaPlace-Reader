import Foundation
import zlib

// MARK: - ZIP Errors & Types

public enum ZIPError: Error, LocalizedError, Sendable, Equatable {
    case fileNotFound(String)
    case invalidArchive(String)
    case entryNotFound(String)
    case unsupportedCompression(UInt16)
    case decompressionFailed(Int32)
    case compressionFailed(Int32)
    case crcMismatch(path: String, expected: UInt32, actual: UInt32)
    case ioError(String)

    public var errorDescription: String? {
        switch self {
        case .fileNotFound(let path):
            return "未找到 ZIP 文件：\(path)"
        case .invalidArchive(let reason):
            return "无效的 ZIP 压缩包：\(reason)"
        case .entryNotFound(let path):
            return "未在 ZIP 中找到条目：\(path)"
        case .unsupportedCompression(let method):
            return "不支持的 ZIP 压缩方式：\(method)"
        case .decompressionFailed(let code):
            return "ZIP 解压失败（zlib 错误码 \(code)）"
        case .compressionFailed(let code):
            return "ZIP 压缩失败（zlib 错误码 \(code)）"
        case .crcMismatch(let path, let expected, let actual):
            return String(format: "ZIP 条目 %@ 的 CRC 校验失败（期望 0x%08X，实际 0x%08X）", path, expected, actual)
        case .ioError(let message):
            return "ZIP 读写错误：\(message)"
        }
    }
}

public enum ZIPCompressionMethod: UInt16, Sendable, Hashable {
    case stored = 0
    case deflated = 8
}

public struct ZIPEntry: Sendable, Hashable {
    public let path: String
    public let compressionMethod: UInt16
    public let crc32: UInt32
    public let compressedSize: UInt64
    public let uncompressedSize: UInt64
    public let localHeaderOffset: UInt64
    public let isDirectory: Bool
    public let generalPurposeFlags: UInt16
    public let modTime: UInt16
    public let modDate: UInt16

    public init(
        path: String,
        compressionMethod: UInt16,
        crc32: UInt32,
        compressedSize: UInt64,
        uncompressedSize: UInt64,
        localHeaderOffset: UInt64,
        isDirectory: Bool,
        generalPurposeFlags: UInt16 = 0,
        modTime: UInt16 = 0,
        modDate: UInt16 = 0
    ) {
        self.path = path
        self.compressionMethod = compressionMethod
        self.crc32 = crc32
        self.compressedSize = compressedSize
        self.uncompressedSize = uncompressedSize
        self.localHeaderOffset = localHeaderOffset
        self.isDirectory = isDirectory
        self.generalPurposeFlags = generalPurposeFlags
        self.modTime = modTime
        self.modDate = modDate
    }
}

// MARK: - Pure-Swift ZIP Archive Reader

/// Pure-Swift ZIP reader supporting STORED (0) and DEFLATE (8) via system `zlib`,
/// including ZIP64 headers and in-memory random access entry extraction.
public final class ZIPArchive: @unchecked Sendable {
    private static let localFileHeaderSignature: UInt32 = 0x04034B50
    private static let centralDirectorySignature: UInt32 = 0x02014B50
    private static let endOfCentralDirectorySignature: UInt32 = 0x06054B50
    private static let zip64EOCDSignature: UInt32 = 0x06064B50
    private static let zip64LocatorSignature: UInt32 = 0x07064B50

    private let data: Data
    public let entries: [ZIPEntry]
    private let entryByExactPath: [String: ZIPEntry]
    private let entryByNormalizedPath: [String: ZIPEntry]
    private let entryByLowercasedPath: [String: ZIPEntry]

    public var entryPaths: [String] {
        entries.map(\.path)
    }

    public convenience init(url: URL) throws {
        guard FileManager.default.fileExists(atPath: url.path) else {
            throw ZIPError.fileNotFound(url.path)
        }
        let fileData: Data
        do {
            fileData = try Data(contentsOf: url, options: [.mappedIfSafe])
        } catch {
            throw ZIPError.ioError(error.localizedDescription)
        }
        try self.init(data: fileData)
    }

    public init(data: Data) throws {
        guard data.count >= 22 else {
            throw ZIPError.invalidArchive("压缩包过小（\(data.count) 字节）")
        }
        self.data = data

        let eocdOffset = try Self.findEOCDOffset(in: data)
        let entryCount16 = Self.readUInt16(data, at: eocdOffset + 10)
        let cdSize32 = Self.readUInt32(data, at: eocdOffset + 12)
        let cdOffset32 = Self.readUInt32(data, at: eocdOffset + 16)

        var totalEntries = UInt64(entryCount16)
        var centralDirSize = UInt64(cdSize32)
        var centralDirOffset = UInt64(cdOffset32)

        // Check ZIP64 End of Central Directory Locator if values are sentinel 0xFFFF / 0xFFFFFFFF
        if entryCount16 == 0xFFFF || cdSize32 == 0xFFFFFFFF || cdOffset32 == 0xFFFFFFFF {
            if eocdOffset >= 20 {
                let locatorOffset = eocdOffset - 20
                if Self.readUInt32(data, at: locatorOffset) == Self.zip64LocatorSignature {
                    let zip64EOCDOffset = Self.readUInt64(data, at: locatorOffset + 8)
                    if zip64EOCDOffset + 56 <= UInt64(data.count),
                       Self.readUInt32(data, at: Int(zip64EOCDOffset)) == Self.zip64EOCDSignature {
                        let base = Int(zip64EOCDOffset)
                        totalEntries = Self.readUInt64(data, at: base + 32)
                        centralDirSize = Self.readUInt64(data, at: base + 40)
                        centralDirOffset = Self.readUInt64(data, at: base + 48)
                    }
                }
            }
        }

        guard centralDirOffset <= UInt64(data.count),
              centralDirOffset + centralDirSize <= UInt64(data.count) else {
            throw ZIPError.invalidArchive("中央目录范围超出压缩包大小")
        }

        var parsedEntries: [ZIPEntry] = []
        parsedEntries.reserveCapacity(Int(min(totalEntries, 100_000)))

        var cursor = Int(centralDirOffset)
        let cdEnd = Int(centralDirOffset + centralDirSize)

        while cursor + 46 <= cdEnd {
            let sig = Self.readUInt32(data, at: cursor)
            guard sig == Self.centralDirectorySignature else {
                break
            }
            let flags = Self.readUInt16(data, at: cursor + 8)
            let method = Self.readUInt16(data, at: cursor + 10)
            let modTime = Self.readUInt16(data, at: cursor + 12)
            let modDate = Self.readUInt16(data, at: cursor + 14)
            let crc = Self.readUInt32(data, at: cursor + 16)
            var compSize = UInt64(Self.readUInt32(data, at: cursor + 20))
            var uncompSize = UInt64(Self.readUInt32(data, at: cursor + 24))
            let nameLen = Int(Self.readUInt16(data, at: cursor + 28))
            let extraLen = Int(Self.readUInt16(data, at: cursor + 30))
            let commentLen = Int(Self.readUInt16(data, at: cursor + 32))
            var localOffset = UInt64(Self.readUInt32(data, at: cursor + 42))

            let nameStart = cursor + 46
            let nameEnd = nameStart + nameLen
            let extraStart = nameEnd
            let extraEnd = extraStart + extraLen
            let nextRecord = extraEnd + commentLen

            guard nextRecord <= data.count else {
                throw ZIPError.invalidArchive("中央目录条目被截断")
            }

            let nameSlice = data.subdata(in: nameStart..<nameEnd)
            let path = Self.decodeFilename(nameSlice, flags: flags)

            // Parse ZIP64 extra field (header ID 0x0001) if needed
            if compSize == 0xFFFFFFFF || uncompSize == 0xFFFFFFFF || localOffset == 0xFFFFFFFF {
                Self.parseZIP64ExtraField(
                    in: data,
                    range: extraStart..<extraEnd,
                    uncompressedSize: &uncompSize,
                    compressedSize: &compSize,
                    localHeaderOffset: &localOffset
                )
            }

            let entry = ZIPEntry(
                path: path,
                compressionMethod: method,
                crc32: crc,
                compressedSize: compSize,
                uncompressedSize: uncompSize,
                localHeaderOffset: localOffset,
                isDirectory: path.hasSuffix("/"),
                generalPurposeFlags: flags,
                modTime: modTime,
                modDate: modDate
            )
            parsedEntries.append(entry)
            cursor = nextRecord
        }

        self.entries = parsedEntries

        var exact: [String: ZIPEntry] = [:]
        var normalized: [String: ZIPEntry] = [:]
        var lowercased: [String: ZIPEntry] = [:]
        exact.reserveCapacity(parsedEntries.count)
        normalized.reserveCapacity(parsedEntries.count)
        lowercased.reserveCapacity(parsedEntries.count)

        for entry in parsedEntries {
            exact[entry.path] = entry
            let norm = Self.normalizePath(entry.path)
            normalized[norm] = entry
            lowercased[norm.lowercased()] = entry
        }

        self.entryByExactPath = exact
        self.entryByNormalizedPath = normalized
        self.entryByLowercasedPath = lowercased
    }

    /// Look up an entry by path, handling leading slashes, relative `./`, percent encoding, and case fallback.
    public func entry(forPath path: String) -> ZIPEntry? {
        if let exact = entryByExactPath[path] {
            return exact
        }
        let norm = Self.normalizePath(path)
        if let found = entryByNormalizedPath[norm] {
            return found
        }
        if let decoded = norm.removingPercentEncoding {
            let decodedNorm = Self.normalizePath(decoded)
            if let found = entryByNormalizedPath[decodedNorm] {
                return found
            }
            if let found = entryByLowercasedPath[decodedNorm.lowercased()] {
                return found
            }
        }
        return entryByLowercasedPath[norm.lowercased()]
    }

    public func contains(_ path: String) -> Bool {
        entry(forPath: path) != nil
    }

    /// Extract an entry by path into memory.
    public func extract(_ path: String, verifyCRC: Bool = true) throws -> Data {
        guard let entry = entry(forPath: path) else {
            throw ZIPError.entryNotFound(path)
        }
        return try extract(entry, verifyCRC: verifyCRC)
    }

    /// Extract a specific `ZIPEntry` into memory.
    public func extract(_ entry: ZIPEntry, verifyCRC: Bool = true) throws -> Data {
        if entry.isDirectory && entry.uncompressedSize == 0 {
            return Data()
        }
        let localOffset = Int(entry.localHeaderOffset)
        guard localOffset + 30 <= data.count else {
            throw ZIPError.invalidArchive("条目 \(entry.path) 的本地文件头越界")
        }
        guard Self.readUInt32(data, at: localOffset) == Self.localFileHeaderSignature else {
            throw ZIPError.invalidArchive("条目 \(entry.path) 的本地文件头签名无效")
        }

        let localNameLen = Int(Self.readUInt16(data, at: localOffset + 26))
        let localExtraLen = Int(Self.readUInt16(data, at: localOffset + 28))
        let payloadStart = localOffset + 30 + localNameLen + localExtraLen
        let payloadLength = Int(entry.compressedSize)
        let payloadEnd = payloadStart + payloadLength

        guard payloadStart >= 0, payloadEnd <= data.count else {
            throw ZIPError.invalidArchive("条目 \(entry.path) 的压缩数据越界")
        }

        let compressedSlice = data.subdata(in: payloadStart..<payloadEnd)
        let output: Data

        switch entry.compressionMethod {
        case ZIPCompressionMethod.stored.rawValue:
            output = compressedSlice
        case ZIPCompressionMethod.deflated.rawValue:
            output = try Self.inflateRaw(compressedSlice, expectedSize: Int(entry.uncompressedSize))
        default:
            throw ZIPError.unsupportedCompression(entry.compressionMethod)
        }

        if verifyCRC && entry.crc32 != 0 {
            let computed = Self.computeCRC32(output)
            if computed != entry.crc32 {
                throw ZIPError.crcMismatch(path: entry.path, expected: entry.crc32, actual: computed)
            }
        }

        return output
    }

    /// Extract all non-directory entries into a destination directory, defending against Zip-Slip path traversal.
    public func extractAll(to destinationDirectory: URL, verifyCRC: Bool = true) throws {
        let fm = FileManager.default
        let canonicalDest = destinationDirectory.standardizedFileURL.path
        try fm.createDirectory(at: destinationDirectory, withIntermediateDirectories: true)

        for entry in entries {
            let cleanRelative = Self.normalizePath(entry.path)
            if cleanRelative.isEmpty || cleanRelative.contains("..") {
                continue
            }
            let targetURL = destinationDirectory.appendingPathComponent(cleanRelative).standardizedFileURL
            guard targetURL.path.hasPrefix(canonicalDest + "/") || targetURL.path == canonicalDest else {
                continue
            }
            if entry.isDirectory {
                try fm.createDirectory(at: targetURL, withIntermediateDirectories: true)
            } else {
                try fm.createDirectory(at: targetURL.deletingLastPathComponent(), withIntermediateDirectories: true)
                let content = try extract(entry, verifyCRC: verifyCRC)
                try content.write(to: targetURL, options: .atomic)
            }
        }
    }

    // MARK: - Static Convenience Writers

    public struct WritableEntry: Sendable {
        public let path: String
        public let data: Data
        public let compression: ZIPCompressionMethod

        public init(path: String, data: Data, compression: ZIPCompressionMethod = .deflated) {
            self.path = path
            self.data = data
            self.compression = compression
        }
    }

    public static func createArchiveData(entries: [WritableEntry]) throws -> Data {
        var writer = ZIPWriter()
        for entry in entries {
            try writer.addEntry(path: entry.path, data: entry.data, compression: entry.compression)
        }
        return writer.finalizeData()
    }

    public static func createArchive(entries: [WritableEntry], to destinationURL: URL) throws {
        let archiveData = try createArchiveData(entries: entries)
        try FileManager.default.createDirectory(
            at: destinationURL.deletingLastPathComponent(),
            withIntermediateDirectories: true
        )
        try archiveData.write(to: destinationURL, options: .atomic)
    }

    // MARK: - Zlib Helpers

    public static func computeCRC32(_ data: Data) -> UInt32 {
        if data.isEmpty { return 0 }
        return data.withUnsafeBytes { rawBuffer -> UInt32 in
            guard let base = rawBuffer.bindMemory(to: Bytef.self).baseAddress else { return 0 }
            let initial = zlib.crc32(0, nil, 0)
            var crc = initial
            var offset = 0
            let total = data.count
            while offset < total {
                let chunk = min(total - offset, Int(UInt32.max))
                crc = zlib.crc32(crc, base.advanced(by: offset), uInt(chunk))
                offset += chunk
            }
            return UInt32(truncatingIfNeeded: crc)
        }
    }

    public static func inflateRaw(_ compressed: Data, expectedSize: Int = 0) throws -> Data {
        if compressed.isEmpty {
            return Data()
        }

        var stream = z_stream()
        let initStatus = inflateInit2_(
            &stream,
            -MAX_WBITS,
            ZLIB_VERSION,
            Int32(MemoryLayout<z_stream>.size)
        )
        guard initStatus == Z_OK else {
            throw ZIPError.decompressionFailed(initStatus)
        }
        defer { inflateEnd(&stream) }

        let chunkSize = max(16384, min(expectedSize > 0 ? expectedSize + 64 : 65536, 1_048_576))
        var output = Data()
        if expectedSize > 0 && expectedSize < 64 * 1024 * 1024 {
            output.reserveCapacity(expectedSize)
        }

        var buffer = [UInt8](repeating: 0, count: chunkSize)

        let status: Int32 = compressed.withUnsafeBytes { rawIn in
            guard let inBase = rawIn.bindMemory(to: Bytef.self).baseAddress else {
                return Z_DATA_ERROR
            }
            stream.next_in = UnsafeMutablePointer(mutating: inBase)
            stream.avail_in = uInt(compressed.count)

            while true {
                let stepStatus: Int32 = buffer.withUnsafeMutableBytes { rawOut in
                    guard let outBase = rawOut.bindMemory(to: Bytef.self).baseAddress else {
                        return Z_BUF_ERROR
                    }
                    stream.next_out = outBase
                    stream.avail_out = uInt(chunkSize)
                    return inflate(&stream, Z_NO_FLUSH)
                }

                let produced = chunkSize - Int(stream.avail_out)
                if produced > 0 {
                    output.append(buffer, count: produced)
                }

                if stepStatus == Z_STREAM_END {
                    return Z_STREAM_END
                }
                if stepStatus != Z_OK {
                    if stepStatus == Z_BUF_ERROR && stream.avail_in == 0 {
                        return Z_STREAM_END
                    }
                    return stepStatus
                }
                if stream.avail_in == 0 && produced == 0 {
                    return Z_STREAM_END
                }
            }
        }

        guard status == Z_STREAM_END || status == Z_OK else {
            throw ZIPError.decompressionFailed(status)
        }
        return output
    }

    public static func deflateRaw(_ uncompressed: Data, level: Int32 = Z_DEFAULT_COMPRESSION) throws -> Data {
        if uncompressed.isEmpty {
            // Valid empty raw deflate stream (two bytes: 0x03, 0x00)
            return Data([0x03, 0x00])
        }

        var stream = z_stream()
        let initStatus = deflateInit2_(
            &stream,
            level,
            Z_DEFLATED,
            -MAX_WBITS,
            8,
            Z_DEFAULT_STRATEGY,
            ZLIB_VERSION,
            Int32(MemoryLayout<z_stream>.size)
        )
        guard initStatus == Z_OK else {
            throw ZIPError.compressionFailed(initStatus)
        }
        defer { deflateEnd(&stream) }

        let chunkSize = max(16384, min(uncompressed.count, 262_144))
        var output = Data()
        output.reserveCapacity(max(64, uncompressed.count / 2))
        var buffer = [UInt8](repeating: 0, count: chunkSize)

        let status: Int32 = uncompressed.withUnsafeBytes { rawIn in
            guard let inBase = rawIn.bindMemory(to: Bytef.self).baseAddress else {
                return Z_DATA_ERROR
            }
            stream.next_in = UnsafeMutablePointer(mutating: inBase)
            stream.avail_in = uInt(uncompressed.count)

            while true {
                let stepStatus: Int32 = buffer.withUnsafeMutableBytes { rawOut in
                    guard let outBase = rawOut.bindMemory(to: Bytef.self).baseAddress else {
                        return Z_BUF_ERROR
                    }
                    stream.next_out = outBase
                    stream.avail_out = uInt(chunkSize)
                    return deflate(&stream, Z_FINISH)
                }

                let produced = chunkSize - Int(stream.avail_out)
                if produced > 0 {
                    output.append(buffer, count: produced)
                }

                if stepStatus == Z_STREAM_END {
                    return Z_STREAM_END
                }
                if stepStatus != Z_OK {
                    return stepStatus
                }
            }
        }

        guard status == Z_STREAM_END else {
            throw ZIPError.compressionFailed(status)
        }
        return output
    }

    // MARK: - Internal Parsing Helpers

    private static func findEOCDOffset(in data: Data) throws -> Int {
        let minOffset = max(0, data.count - 65535 - 22)
        var offset = data.count - 22
        while offset >= minOffset {
            if readUInt32(data, at: offset) == endOfCentralDirectorySignature {
                let commentLen = Int(readUInt16(data, at: offset + 20))
                if offset + 22 + commentLen == data.count {
                    return offset
                }
            }
            offset -= 1
        }
        // Lenient fallback if trailing bytes exist after EOCD
        offset = data.count - 22
        while offset >= minOffset {
            if readUInt32(data, at: offset) == endOfCentralDirectorySignature {
                return offset
            }
            offset -= 1
        }
        throw ZIPError.invalidArchive("未找到中央目录结束记录 (EOCD)")
    }

    private static func parseZIP64ExtraField(
        in data: Data,
        range: Range<Int>,
        uncompressedSize: inout UInt64,
        compressedSize: inout UInt64,
        localHeaderOffset: inout UInt64
    ) {
        var pos = range.lowerBound
        while pos + 4 <= range.upperBound {
            let headerID = readUInt16(data, at: pos)
            let fieldSize = Int(readUInt16(data, at: pos + 2))
            let fieldStart = pos + 4
            let fieldEnd = fieldStart + fieldSize
            guard fieldEnd <= range.upperBound else { break }

            if headerID == 0x0001 {
                var p = fieldStart
                if uncompressedSize == 0xFFFFFFFF && p + 8 <= fieldEnd {
                    uncompressedSize = readUInt64(data, at: p)
                    p += 8
                }
                if compressedSize == 0xFFFFFFFF && p + 8 <= fieldEnd {
                    compressedSize = readUInt64(data, at: p)
                    p += 8
                }
                if localHeaderOffset == 0xFFFFFFFF && p + 8 <= fieldEnd {
                    localHeaderOffset = readUInt64(data, at: p)
                    p += 8
                }
                return
            }
            pos = fieldEnd
        }
    }

    private static func decodeFilename(_ bytes: Data, flags: UInt16) -> String {
        let isUTF8 = (flags & 0x0800) != 0
        if isUTF8, let utf8 = String(data: bytes, encoding: .utf8) {
            return utf8
        }
        if let utf8 = String(data: bytes, encoding: .utf8) {
            return utf8
        }
        // Fallback to GB18030 for legacy Chinese ZIP archives, then Latin-1
        let gbEncoding = String.Encoding(
            rawValue: CFStringConvertEncodingToNSStringEncoding(
                CFStringEncoding(CFStringEncodings.GB_18030_2000.rawValue)
            )
        )
        if let gb = String(data: bytes, encoding: gbEncoding) {
            return gb
        }
        return String(data: bytes, encoding: .isoLatin1) ?? ""
    }

    public static func normalizePath(_ path: String) -> String {
        var p = path.replacingOccurrences(of: "\\", with: "/")
        while p.hasPrefix("/") {
            p.removeFirst()
        }
        var components: [String] = []
        for part in p.split(separator: "/", omittingEmptySubsequences: true) {
            if part == "." {
                continue
            } else if part == ".." {
                if !components.isEmpty {
                    components.removeLast()
                }
            } else {
                components.append(String(part))
            }
        }
        let joined = components.joined(separator: "/")
        return path.hasSuffix("/") && !joined.isEmpty ? joined + "/" : joined
    }

    @inline(__always)
    private static func readUInt16(_ data: Data, at offset: Int) -> UInt16 {
        let b0 = UInt16(data[data.startIndex + offset])
        let b1 = UInt16(data[data.startIndex + offset + 1])
        return b0 | (b1 << 8)
    }

    @inline(__always)
    private static func readUInt32(_ data: Data, at offset: Int) -> UInt32 {
        let b0 = UInt32(data[data.startIndex + offset])
        let b1 = UInt32(data[data.startIndex + offset + 1])
        let b2 = UInt32(data[data.startIndex + offset + 2])
        let b3 = UInt32(data[data.startIndex + offset + 3])
        return b0 | (b1 << 8) | (b2 << 16) | (b3 << 24)
    }

    @inline(__always)
    private static func readUInt64(_ data: Data, at offset: Int) -> UInt64 {
        let lo = UInt64(readUInt32(data, at: offset))
        let hi = UInt64(readUInt32(data, at: offset + 4))
        return lo | (hi << 32)
    }
}

// MARK: - Pure-Swift ZIP Writer

/// Pure-Swift ZIP & EPUB archive writer.
/// Preserves exact entry ordering and writes `.stored` entries with zero extra fields
/// so an uncompressed `mimetype` first entry satisfies the EPUB OCF specification.
public struct ZIPWriter: Sendable {
    private struct CentralRecord: Sendable {
        let pathBytes: Data
        let flags: UInt16
        let method: UInt16
        let modTime: UInt16
        let modDate: UInt16
        let crc: UInt32
        let compressedSize: UInt32
        let uncompressedSize: UInt32
        let localHeaderOffset: UInt32
    }

    private var body = Data()
    private var records: [CentralRecord] = []

    public init() {}

    /// Add an entry in memory. For EPUB creation, call this first with
    /// `path: "mimetype"`, `data: Data("application/epub+zip".utf8)`, `compression: .stored`.
    public mutating func addEntry(
        path: String,
        data: Data,
        compression: ZIPCompressionMethod = .deflated,
        modificationDate: Date = Date()
    ) throws {
        let normalized = ZIPArchive.normalizePath(path)
        let pathBytes = Data(normalized.utf8)
        let crc = ZIPArchive.computeCRC32(data)
        let (dosTime, dosDate) = Self.dosDateTime(from: modificationDate)

        let payload: Data
        let effectiveMethod: ZIPCompressionMethod
        switch compression {
        case .stored:
            payload = data
            effectiveMethod = .stored
        case .deflated:
            payload = try ZIPArchive.deflateRaw(data)
            effectiveMethod = .deflated
        }

        // Only set UTF-8 flag (0x0800) if path contains non-ASCII; keeping flags=0 for ASCII `mimetype`
        let isASCII = normalized.utf8.allSatisfy { $0 < 0x80 }
        let flags: UInt16 = isASCII ? 0 : 0x0800
        let localOffset = UInt32(body.count)

        // Local File Header (30 bytes + filename)
        appendUInt32(0x04034B50, to: &body)
        appendUInt16(20, to: &body)                         // version needed to extract (2.0)
        appendUInt16(flags, to: &body)                      // general purpose bit flag
        appendUInt16(effectiveMethod.rawValue, to: &body)   // compression method
        appendUInt16(dosTime, to: &body)                    // last mod file time
        appendUInt16(dosDate, to: &body)                    // last mod file date
        appendUInt32(crc, to: &body)                        // crc-32
        appendUInt32(UInt32(payload.count), to: &body)      // compressed size
        appendUInt32(UInt32(data.count), to: &body)         // uncompressed size
        appendUInt16(UInt16(pathBytes.count), to: &body)    // file name length
        appendUInt16(0, to: &body)                          // extra field length (0 for EPUB spec compliance)
        body.append(pathBytes)
        body.append(payload)

        records.append(CentralRecord(
            pathBytes: pathBytes,
            flags: flags,
            method: effectiveMethod.rawValue,
            modTime: dosTime,
            modDate: dosDate,
            crc: crc,
            compressedSize: UInt32(payload.count),
            uncompressedSize: UInt32(data.count),
            localHeaderOffset: localOffset
        ))
    }

    public mutating func addFile(
        path: String,
        fileURL: URL,
        compression: ZIPCompressionMethod = .deflated
    ) throws {
        let data = try Data(contentsOf: fileURL)
        let modDate = (try? FileManager.default.attributesOfItem(atPath: fileURL.path)[.modificationDate] as? Date) ?? Date()
        try addEntry(path: path, data: data, compression: compression, modificationDate: modDate)
    }

    /// Finalize the archive and return the complete ZIP binary `Data`.
    public func finalizeData() -> Data {
        var result = body
        let centralDirOffset = UInt32(result.count)

        for rec in records {
            appendUInt32(0x02014B50, to: &result)           // central file header signature
            appendUInt16(20, to: &result)                   // version made by
            appendUInt16(20, to: &result)                   // version needed
            appendUInt16(rec.flags, to: &result)            // general purpose bit flag
            appendUInt16(rec.method, to: &result)           // compression method
            appendUInt16(rec.modTime, to: &result)          // mod time
            appendUInt16(rec.modDate, to: &result)          // mod date
            appendUInt32(rec.crc, to: &result)              // crc-32
            appendUInt32(rec.compressedSize, to: &result)   // compressed size
            appendUInt32(rec.uncompressedSize, to: &result) // uncompressed size
            appendUInt16(UInt16(rec.pathBytes.count), to: &result) // file name length
            appendUInt16(0, to: &result)                    // extra field length
            appendUInt16(0, to: &result)                    // file comment length
            appendUInt16(0, to: &result)                    // disk number start
            appendUInt16(0, to: &result)                    // internal file attributes
            appendUInt32(0, to: &result)                    // external file attributes
            appendUInt32(rec.localHeaderOffset, to: &result)
            result.append(rec.pathBytes)
        }

        let centralDirSize = UInt32(result.count) - centralDirOffset
        let count = UInt16(min(records.count, Int(UInt16.max)))

        // End of Central Directory Record (22 bytes)
        appendUInt32(0x06054B50, to: &result)
        appendUInt16(0, to: &result)                        // disk number
        appendUInt16(0, to: &result)                        // disk with central dir
        appendUInt16(count, to: &result)                    // entries on this disk
        appendUInt16(count, to: &result)                    // total entries
        appendUInt32(centralDirSize, to: &result)           // size of central dir
        appendUInt32(centralDirOffset, to: &result)         // offset of central dir
        appendUInt16(0, to: &result)                        // comment length

        return result
    }

    public func write(to destinationURL: URL) throws {
        let data = finalizeData()
        try FileManager.default.createDirectory(
            at: destinationURL.deletingLastPathComponent(),
            withIntermediateDirectories: true
        )
        try data.write(to: destinationURL, options: .atomic)
    }

    private func appendUInt16(_ value: UInt16, to data: inout Data) {
        var le = value.littleEndian
        withUnsafeBytes(of: &le) { data.append(contentsOf: $0) }
    }

    private func appendUInt32(_ value: UInt32, to data: inout Data) {
        var le = value.littleEndian
        withUnsafeBytes(of: &le) { data.append(contentsOf: $0) }
    }

    private static func dosDateTime(from date: Date) -> (UInt16, UInt16) {
        let cal = Calendar(identifier: .gregorian)
        let comps = cal.dateComponents([.year, .month, .day, .hour, .minute, .second], from: date)
        let year = max(1980, min(2107, comps.year ?? 2026)) - 1980
        let month = max(1, min(12, comps.month ?? 1))
        let day = max(1, min(31, comps.day ?? 1))
        let hour = max(0, min(23, comps.hour ?? 0))
        let minute = max(0, min(59, comps.minute ?? 0))
        let second = max(0, min(59, comps.second ?? 0)) / 2

        let dosDate = UInt16((year << 9) | (month << 5) | day)
        let dosTime = UInt16((hour << 11) | (minute << 5) | second)
        return (dosTime, dosDate)
    }
}
