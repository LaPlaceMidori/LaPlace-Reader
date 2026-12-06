import AppKit
import Foundation
import ImageIO

/// Thread-safe asynchronous cover image loader & memory cache.
/// Never performs synchronous disk I/O on the main actor / SwiftUI `body`.
public actor CoverImageCache {
    public static let shared = CoverImageCache()

    private let cache: NSCache<NSString, NSImage>
    private var inFlight: [String: Task<NSImage?, Never>] = [:]

    public init() {
        let c = NSCache<NSString, NSImage>()
        c.countLimit = 400
        c.totalCostLimit = 128 * 1024 * 1024
        self.cache = c
    }

    public func image(for url: URL, maxPixelSize: CGFloat = 600) async -> NSImage? {
        let key = "\(url.path)#\(Int(maxPixelSize))"
        if let cached = cache.object(forKey: key as NSString) {
            return cached
        }
        if let existing = inFlight[key] {
            return await existing.value
        }

        let task = Task.detached(priority: .userInitiated) { () -> NSImage? in
            Self.loadDownsampledImage(at: url, maxPixelSize: maxPixelSize)
        }
        inFlight[key] = task
        let result = await task.value
        inFlight[key] = nil

        if let result {
            let cost = Int(result.size.width * result.size.height * 4)
            cache.setObject(result, forKey: key as NSString, cost: max(cost, 1))
        }
        return result
    }

    public func invalidate(url: URL) {
        let prefix = url.path
        for size in [200, 320, 480, 600, 800, 1024] {
            cache.removeObject(forKey: "\(prefix)#\(size)" as NSString)
        }
    }

    public func clearAll() {
        cache.removeAllObjects()
    }

    private static func loadDownsampledImage(at url: URL, maxPixelSize: CGFloat) -> NSImage? {
        guard FileManager.default.fileExists(atPath: url.path) else { return nil }
        let sourceOptions: [CFString: Any] = [
            kCGImageSourceShouldCache: false
        ]
        guard let source = CGImageSourceCreateWithURL(url as CFURL, sourceOptions as CFDictionary) else {
            return NSImage(contentsOf: url)
        }
        let thumbOptions: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixelSize
        ]
        if let cgImage = CGImageSourceCreateThumbnailAtIndex(source, 0, thumbOptions as CFDictionary) {
            return NSImage(cgImage: cgImage, size: NSSize(width: cgImage.width, height: cgImage.height))
        }
        return NSImage(contentsOf: url)
    }
}
