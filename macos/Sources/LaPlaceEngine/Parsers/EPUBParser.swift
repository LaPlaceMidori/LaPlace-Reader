import Foundation
import LaPlaceCore

// MARK: - Native Pure-Swift EPUB 2 & 3 Parser

/// 100% native pure-Swift EPUB 2/3 parser backed by `ZIPArchive`, `XMLParser`, and `HTMLContentParser`.
/// Zero WebView/JavaScript execution — completely immune to EPUB XSS or script execution.
public enum EPUBParser {
    private struct ManifestItem {
        let id: String
        let href: String
        let mediaType: String
        let properties: Set<String>
    }

    private struct OPFPackage {
        var title: String = ""
        var authors: [String] = []
        var description: String = ""
        var language: String?
        var coverMetaId: String?
        var guideCoverHref: String?
        var manifestById: [String: ManifestItem] = [:]
        var manifestItems: [ManifestItem] = []
        var spineIdRefs: [String] = []
        var allSpineIdRefs: [String] = []
        var spineTocId: String?
    }

    // MARK: - Fast Metadata Extraction

    public static func extractMetadata(at url: URL) throws -> BookMetadata {
        let archive = try ZIPArchive(url: url)
        let (opfPath, opf) = try loadOPF(from: archive)
        let opfDir = directoryPrefix(of: opfPath)
        let coverData = extractCoverData(archive: archive, opf: opf, opfDir: opfDir)

        let fallbackTitle = url.deletingPathExtension().lastPathComponent
        let title = opf.title.trimmingCharacters(in: .whitespacesAndNewlines)
        let author = opf.authors
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
            .joined(separator: ", ")

        return BookMetadata(
            title: title.isEmpty ? fallbackTitle : title,
            author: author,
            description: stripHTMLTags(opf.description).trimmingCharacters(in: .whitespacesAndNewlines),
            language: opf.language?.trimmingCharacters(in: .whitespacesAndNewlines),
            format: .epub,
            coverImageData: coverData
        )
    }

    // MARK: - Full EPUB Parse

    public static func open(at url: URL) throws -> ParsedBook {
        let archive = try ZIPArchive(url: url)
        let (opfPath, opf) = try loadOPF(from: archive)
        let opfDir = directoryPrefix(of: opfPath)
        let coverData = extractCoverData(archive: archive, opf: opf, opfDir: opfDir)

        let fallbackTitle = url.deletingPathExtension().lastPathComponent
        let title = opf.title.trimmingCharacters(in: .whitespacesAndNewlines)
        let author = opf.authors
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
            .joined(separator: ", ")

        let metadata = BookMetadata(
            title: title.isEmpty ? fallbackTitle : title,
            author: author,
            description: stripHTMLTags(opf.description).trimmingCharacters(in: .whitespacesAndNewlines),
            language: opf.language?.trimmingCharacters(in: .whitespacesAndNewlines),
            format: .epub,
            coverImageData: coverData
        )

        // Determine ordered spine items (respecting linear="yes" first, falling back to all itemrefs)
        let effectiveSpineRefs = opf.spineIdRefs.isEmpty ? opf.allSpineIdRefs : opf.spineIdRefs
        var spineItems: [ManifestItem] = []
        for idref in effectiveSpineRefs {
            if let item = opf.manifestById[idref] {
                spineItems.append(item)
            }
        }
        // Fallback if spine is empty: pick XHTML/HTML manifest items in order
        if spineItems.isEmpty {
            spineItems = opf.manifestItems.filter {
                $0.mediaType.lowercased().contains("html") ||
                $0.href.lowercased().hasSuffix(".xhtml") ||
                $0.href.lowercased().hasSuffix(".html") ||
                $0.href.lowercased().hasSuffix(".htm")
            }
        }

        // Pre-index OPF CSS manifest items & ZIP CSS entries for fast cached stylesheet resolution
        var cssManifestByBasename: [String: String] = [:]
        for item in opf.manifestItems {
            let lowerType = item.mediaType.lowercased()
            let lowerHref = item.href.lowercased()
            if lowerType.contains("css") || lowerHref.hasSuffix(".css") {
                let fullCSSPath = resolveRelativePath(baseDir: opfDir, href: item.href)
                let baseName = URL(fileURLWithPath: fullCSSPath).lastPathComponent.lowercased()
                if cssManifestByBasename[baseName] == nil {
                    cssManifestByBasename[baseName] = fullCSSPath
                }
            }
        }
        for entry in archive.entries where !entry.isDirectory && entry.path.lowercased().hasSuffix(".css") {
            let baseName = URL(fileURLWithPath: entry.path).lastPathComponent.lowercased()
            if cssManifestByBasename[baseName] == nil {
                cssManifestByBasename[baseName] = ZIPArchive.normalizePath(entry.path)
            }
        }
        var cssCache: [String: String] = [:]

        func loadStylesheet(href: String, baseDir: String) -> (css: String, resolvedPath: String)? {
            let resolved = resolveRelativePath(baseDir: baseDir, href: href)
            let cacheKey = resolved.lowercased()
            if let cached = cssCache[cacheKey] {
                return (cached, resolved)
            }
            if let data = try? archive.extract(resolved, verifyCRC: false) {
                let css = HTMLContentParser.decodeHTMLData(data)
                cssCache[cacheKey] = css
                return (css, resolved)
            }
            // Fallback: match by basename across OPF manifest / archive CSS items
            let targetName = URL(fileURLWithPath: resolved).lastPathComponent.lowercased()
            if let fallbackPath = cssManifestByBasename[targetName] {
                let fbKey = fallbackPath.lowercased()
                if let cached = cssCache[fbKey] {
                    return (cached, fallbackPath)
                }
                if let data = try? archive.extract(fallbackPath, verifyCRC: false) {
                    let css = HTMLContentParser.decodeHTMLData(data)
                    cssCache[fbKey] = css
                    cssCache[cacheKey] = css
                    return (css, fallbackPath)
                }
            }
            return nil
        }

        // Map normalized full archive path (and percent-decoded & basename variants) -> chapter index
        var pathToChapterIndex: [String: Int] = [:]
        var basenameToChapterIndex: [String: Int] = [:]
        var spinePaths: [(item: ManifestItem, fullPath: String)] = []
        for item in spineItems {
            let fullPath = resolveRelativePath(baseDir: opfDir, href: item.href)
            let idx = spinePaths.count
            spinePaths.append((item, fullPath))
            pathToChapterIndex[fullPath.lowercased()] = idx
            let rawItemNorm = ZIPArchive.normalizePath(item.href).lowercased()
            pathToChapterIndex[rawItemNorm] = idx
            if let decItem = item.href.removingPercentEncoding {
                pathToChapterIndex[ZIPArchive.normalizePath(decItem).lowercased()] = idx
            }
            let base = URL(fileURLWithPath: fullPath).lastPathComponent.lowercased()
            if !base.isEmpty && basenameToChapterIndex[base] == nil {
                basenameToChapterIndex[base] = idx
            }
        }

        // Parse TOC first (EPUB 3 Nav -> EPUB 2 NCX) so chapters inherit clean TOC titles
        var toc = parseEPUB3Nav(
            archive: archive,
            opf: opf,
            opfDir: opfDir,
            pathToChapterIndex: pathToChapterIndex,
            basenameToChapterIndex: basenameToChapterIndex
        )
        if toc.isEmpty {
            toc = parseNCX(
                archive: archive,
                opf: opf,
                opfDir: opfDir,
                pathToChapterIndex: pathToChapterIndex,
                basenameToChapterIndex: basenameToChapterIndex
            )
        }

        var tocTitleByChapter: [Int: String] = [:]
        for item in toc.flatMap({ $0.flattened() }) {
            if tocTitleByChapter[item.chapterIndex] == nil && !item.title.isEmpty {
                tocTitleByChapter[item.chapterIndex] = item.title
            }
        }

        // Parse chapters
        var chapters: [BookChapter] = []
        var imageResources: [String: Data] = [:]
        var spineIndexToActualChapterIndex: [Int: Int] = [:]
        chapters.reserveCapacity(spinePaths.count)

        for (spineIdx, entry) in spinePaths.enumerated() {
            let chapterDir = directoryPrefix(of: entry.fullPath)
            let chapterData: Data? = (try? archive.extract(entry.fullPath, verifyCRC: false))
                ?? {
                    let targetName = URL(fileURLWithPath: entry.fullPath).lastPathComponent.lowercased()
                    guard let fallbackEntry = archive.entries.first(where: {
                        !$0.isDirectory && URL(fileURLWithPath: $0.path).lastPathComponent.lowercased() == targetName
                    }) else { return nil }
                    return try? archive.extract(fallbackEntry, verifyCRC: false)
                }()
            guard let chapterData else { continue }

            let parsed = HTMLContentParser.parse(
                data: chapterData,
                stylesheetResolver: { href, importBasePath in
                    let base = importBasePath.map(directoryPrefix(of:)) ?? chapterDir
                    return loadStylesheet(href: href, baseDir: base)
                },
                imageResolver: { src, _ in
                    guard !src.isEmpty else { return nil }
                    if src.lowercased().hasPrefix("data:") {
                        return decodeDataURI(src)
                    }
                    let resolved = resolveRelativePath(baseDir: chapterDir, href: src)
                    if let cached = imageResources[resolved] {
                        return cached
                    }
                    if let extracted = try? archive.extract(resolved, verifyCRC: false) {
                        imageResources[resolved] = extracted
                        return extracted
                    }
                    // Fallback: filename match across archive
                    let targetName = URL(fileURLWithPath: resolved).lastPathComponent.lowercased()
                    if let fallbackEntry = archive.entries.first(where: {
                        !$0.isDirectory && URL(fileURLWithPath: $0.path).lastPathComponent.lowercased() == targetName
                    }), let extracted = try? archive.extract(fallbackEntry, verifyCRC: false) {
                        imageResources[resolved] = extracted
                        return extracted
                    }
                    return nil
                }
            )

            let headingTitle: String? = parsed.blocks.compactMap { block in
                if case .heading(_, let text) = block, !text.isEmpty { return text }
                return nil
            }.first

            let actualIndex = chapters.count
            spineIndexToActualChapterIndex[spineIdx] = actualIndex

            let resolvedTitle = tocTitleByChapter[spineIdx]
                ?? headingTitle
                ?? parsed.title
                ?? "第 \(actualIndex + 1) 章"

            let chapter = BookChapter(
                id: entry.item.id.isEmpty ? "chapter-\(actualIndex)" : entry.item.id,
                index: actualIndex,
                title: resolvedTitle,
                href: entry.fullPath,
                plainText: parsed.plainText,
                blocks: parsed.blocks,
                footnotes: parsed.footnotes,
                blockStyles: parsed.blockStyles,
                anchorBlockIndices: parsed.anchorBlockIndices
            )
            chapters.append(chapter)
        }

        // Remap TOC chapter indices if any spine item was missing from the archive
        if chapters.count != spinePaths.count && !toc.isEmpty {
            toc = remapTOCIndices(toc, mapping: spineIndexToActualChapterIndex, maxIndex: max(0, chapters.count - 1))
        }

        // Fallback TOC from chapters if neither Nav nor NCX had entries
        if toc.isEmpty {
            toc = chapters.map { chapter in
                BookTOCItem(
                    id: "toc-\(chapter.index)",
                    title: chapter.title,
                    href: chapter.href,
                    chapterIndex: chapter.index,
                    level: 0
                )
            }
        }

        // If cover still nil, try first extracted chapter image
        var finalMetadata = metadata
        if finalMetadata.coverImageData == nil {
            outer: for chapter in chapters.prefix(2) {
                for block in chapter.blocks {
                    if case .image(let data, _, _) = block, !data.isEmpty {
                        finalMetadata.coverImageData = data
                        break outer
                    }
                }
            }
        }

        return ParsedBook(
            sourceURL: url,
            metadata: finalMetadata,
            toc: toc,
            chapters: chapters,
            resources: imageResources
        )
    }

    // MARK: - Container & OPF Loading

    private static func loadOPF(from archive: ZIPArchive) throws -> (String, OPFPackage) {
        var opfPath: String?

        if let containerData = try? archive.extract("META-INF/container.xml", verifyCRC: false) {
            let delegate = ContainerXMLDelegate()
            let parser = XMLParser(data: containerData)
            parser.shouldResolveExternalEntities = false
            parser.delegate = delegate
            parser.parse()
            opfPath = delegate.rootfilePath
        }

        if opfPath == nil {
            opfPath = archive.entries.first(where: { $0.path.lowercased().hasSuffix(".opf") })?.path
        }

        guard let resolvedOPFPath = opfPath,
              let opfData = try? archive.extract(resolvedOPFPath, verifyCRC: false) else {
            throw BookEngineError.corruptFile("未找到 EPUB 的 OPF 配置文件")
        }

        let opfDelegate = OPFXMLDelegate()
        let parser = XMLParser(data: sanitizeXMLData(opfData))
        parser.shouldResolveExternalEntities = false
        parser.delegate = opfDelegate
        guard parser.parse() else {
            throw BookEngineError.corruptFile("解析 EPUB OPF XML 失败：\(resolvedOPFPath)")
        }

        return (ZIPArchive.normalizePath(resolvedOPFPath), opfDelegate.package)
    }

    // MARK: - Cover Image Detection

    private static func extractCoverData(archive: ZIPArchive, opf: OPFPackage, opfDir: String) -> Data? {
        // 1. EPUB 3 manifest item with properties="cover-image"
        if let item = opf.manifestItems.first(where: { $0.properties.contains("cover-image") }) {
            let path = resolveRelativePath(baseDir: opfDir, href: item.href)
            if let data = try? archive.extract(path, verifyCRC: false), !data.isEmpty {
                return data
            }
        }

        // 2. EPUB 2 <meta name="cover" content="id"/>
        if let coverId = opf.coverMetaId, !coverId.isEmpty {
            if let item = opf.manifestById[coverId] {
                let path = resolveRelativePath(baseDir: opfDir, href: item.href)
                if item.mediaType.lowercased().hasPrefix("image/") {
                    if let data = try? archive.extract(path, verifyCRC: false), !data.isEmpty {
                        return data
                    }
                } else if item.mediaType.lowercased().contains("html"),
                          let htmlData = try? archive.extract(path, verifyCRC: false) {
                    if let imgData = extractFirstImageFromHTML(htmlData, htmlPath: path, archive: archive) {
                        return imgData
                    }
                }
            }
            // Some malformed EPUBs put the href directly in meta cover content
            let directPath = resolveRelativePath(baseDir: opfDir, href: coverId)
            if let data = try? archive.extract(directPath, verifyCRC: false), isLikelyImageData(data) {
                return data
            }
        }

        // 3. Manifest image item whose id or href contains "cover"
        if let item = opf.manifestItems.first(where: {
            $0.mediaType.lowercased().hasPrefix("image/") &&
            ($0.id.lowercased().contains("cover") || $0.href.lowercased().contains("cover"))
        }) {
            let path = resolveRelativePath(baseDir: opfDir, href: item.href)
            if let data = try? archive.extract(path, verifyCRC: false), !data.isEmpty {
                return data
            }
        }

        // 4. EPUB 2 <guide><reference type="cover" href="..."/>
        if let guideHref = opf.guideCoverHref, !guideHref.isEmpty {
            let guidePath = resolveRelativePath(baseDir: opfDir, href: guideHref)
            if let guideData = try? archive.extract(guidePath, verifyCRC: false) {
                if isLikelyImageData(guideData) {
                    return guideData
                }
                if let imgData = extractFirstImageFromHTML(guideData, htmlPath: guidePath, archive: archive) {
                    return imgData
                }
            }
        }

        // 5. First spine XHTML page if it contains an image (including <svg><image xlink:href="..."/>)
        if let firstId = (opf.spineIdRefs.first ?? opf.allSpineIdRefs.first), let firstItem = opf.manifestById[firstId] {
            let firstPath = resolveRelativePath(baseDir: opfDir, href: firstItem.href)
            if let htmlData = try? archive.extract(firstPath, verifyCRC: false),
               let imgData = extractFirstImageFromHTML(htmlData, htmlPath: firstPath, archive: archive) {
                return imgData
            }
        }

        return nil
    }

    private static func extractFirstImageFromHTML(_ htmlData: Data, htmlPath: String, archive: ZIPArchive) -> Data? {
        let baseDir = directoryPrefix(of: htmlPath)
        var captured: Data?
        _ = HTMLContentParser.parse(data: htmlData) { src, _ in
            guard captured == nil, !src.isEmpty else { return nil }
            if src.lowercased().hasPrefix("data:"), let decoded = decodeDataURI(src), !decoded.isEmpty {
                captured = decoded
                return decoded
            }
            let resolved = resolveRelativePath(baseDir: baseDir, href: src)
            if let data = try? archive.extract(resolved, verifyCRC: false), !data.isEmpty {
                captured = data
                return data
            }
            let targetName = URL(fileURLWithPath: resolved).lastPathComponent.lowercased()
            if let fallbackEntry = archive.entries.first(where: {
                !$0.isDirectory && URL(fileURLWithPath: $0.path).lastPathComponent.lowercased() == targetName
            }), let data = try? archive.extract(fallbackEntry, verifyCRC: false), !data.isEmpty {
                captured = data
                return data
            }
            return nil
        }
        return captured
    }

    private static func isLikelyImageData(_ data: Data) -> Bool {
        guard data.count >= 4 else { return false }
        let b = [UInt8](data.prefix(4))
        // JPEG (FF D8), PNG (89 50 4E 47), GIF (47 49 46), WEBP (52 49 46 46)
        return (b[0] == 0xFF && b[1] == 0xD8) ||
               (b[0] == 0x89 && b[1] == 0x50 && b[2] == 0x4E && b[3] == 0x47) ||
               (b[0] == 0x47 && b[1] == 0x49 && b[2] == 0x46) ||
               (b[0] == 0x52 && b[1] == 0x49 && b[2] == 0x46 && b[3] == 0x46)
    }

    // MARK: - EPUB 3 Nav TOC Parser

    private static func parseEPUB3Nav(
        archive: ZIPArchive,
        opf: OPFPackage,
        opfDir: String,
        pathToChapterIndex: [String: Int],
        basenameToChapterIndex: [String: Int]
    ) -> [BookTOCItem] {
        guard let navItem = opf.manifestItems.first(where: { $0.properties.contains("nav") }) else {
            return []
        }
        let navPath = resolveRelativePath(baseDir: opfDir, href: navItem.href)
        guard let rawNavData = try? archive.extract(navPath, verifyCRC: false) else {
            return []
        }
        let navData = sanitizeXMLData(rawNavData)
        let navDir = directoryPrefix(of: navPath)
        let delegate = EPUB3NavXMLDelegate(
            navDir: navDir,
            pathToChapterIndex: pathToChapterIndex,
            basenameToChapterIndex: basenameToChapterIndex
        )
        let parser = XMLParser(data: navData)
        parser.shouldResolveExternalEntities = false
        parser.delegate = delegate
        parser.parse()
        return delegate.rootItems
    }

    // MARK: - EPUB 2 NCX TOC Parser

    private static func parseNCX(
        archive: ZIPArchive,
        opf: OPFPackage,
        opfDir: String,
        pathToChapterIndex: [String: Int],
        basenameToChapterIndex: [String: Int]
    ) -> [BookTOCItem] {
        let ncxItem = opf.spineTocId.flatMap { opf.manifestById[$0] }
            ?? opf.manifestItems.first(where: { $0.mediaType.lowercased() == "application/x-dtbncx+xml" || $0.href.lowercased().hasSuffix(".ncx") })

        guard let item = ncxItem else { return [] }
        let ncxPath = resolveRelativePath(baseDir: opfDir, href: item.href)
        guard let rawNCXData = try? archive.extract(ncxPath, verifyCRC: false) else {
            return []
        }
        let ncxData = sanitizeXMLData(rawNCXData)
        let ncxDir = directoryPrefix(of: ncxPath)
        let delegate = NCXXMLDelegate(
            ncxDir: ncxDir,
            pathToChapterIndex: pathToChapterIndex,
            basenameToChapterIndex: basenameToChapterIndex
        )
        let parser = XMLParser(data: ncxData)
        parser.shouldResolveExternalEntities = false
        parser.delegate = delegate
        parser.parse()
        return delegate.rootItems
    }

    private static func lookupChapterIndex(
        resolvedPath: String,
        pathToChapterIndex: [String: Int],
        basenameToChapterIndex: [String: Int]
    ) -> Int {
        let key = resolvedPath.lowercased()
        if let hit = pathToChapterIndex[key] { return hit }
        let base = URL(fileURLWithPath: resolvedPath).lastPathComponent.lowercased()
        if let hit = basenameToChapterIndex[base] { return hit }
        return 0
    }

    private static func remapTOCIndices(
        _ items: [BookTOCItem],
        mapping: [Int: Int],
        maxIndex: Int
    ) -> [BookTOCItem] {
        items.map { item in
            let mapped = mapping[item.chapterIndex] ?? min(item.chapterIndex, maxIndex)
            return BookTOCItem(
                id: item.id,
                title: item.title,
                href: item.href,
                chapterIndex: mapped,
                pageIndex: item.pageIndex,
                level: item.level,
                children: remapTOCIndices(item.children, mapping: mapping, maxIndex: maxIndex)
            )
        }
    }

    // MARK: - Path & URI Helpers

    static func directoryPrefix(of path: String) -> String {
        let norm = ZIPArchive.normalizePath(path)
        guard let idx = norm.lastIndex(of: "/") else { return "" }
        return String(norm[..<idx])
    }

    static func resolveRelativePath(baseDir: String, href: String) -> String {
        let withoutFragment = href.split(separator: "#", maxSplits: 1).first.map(String.init) ?? href
        let decoded = withoutFragment.removingPercentEncoding ?? withoutFragment
        if decoded.hasPrefix("/") {
            return ZIPArchive.normalizePath(decoded)
        }
        if baseDir.isEmpty {
            return ZIPArchive.normalizePath(decoded)
        }
        return ZIPArchive.normalizePath(baseDir + "/" + decoded)
    }

    private static func decodeDataURI(_ uri: String) -> Data? {
        guard let comma = uri.firstIndex(of: ",") else { return nil }
        let meta = uri[..<comma].lowercased()
        let payload = String(uri[uri.index(after: comma)...])
        if meta.contains(";base64") {
            return Data(base64Encoded: payload, options: [.ignoreUnknownCharacters])
        }
        return payload.removingPercentEncoding?.data(using: .utf8)
    }

    private static func sanitizeXMLData(_ data: Data) -> Data {
        var raw = HTMLContentParser.decodeHTMLData(data)
        if let regex = try? NSRegularExpression(pattern: #"(<\?xml[^>]*encoding\s*=\s*['"])[^'"]+(['"])"#, options: [.caseInsensitive]) {
            raw = regex.stringByReplacingMatches(in: raw, range: NSRange(raw.startIndex..., in: raw), withTemplate: "$1UTF-8$2")
        }
        let cleaned = HTMLContentParser.sanitizeXHTMLForXMLParser(raw)
        return cleaned.data(using: .utf8) ?? data
    }

    private static func stripHTMLTags(_ input: String) -> String {
        guard input.contains("<") else { return HTMLContentParser.decodeHTMLEntities(input) }
        let stripped = input.replacingOccurrences(of: #"<[^>]+>"#, with: " ", options: .regularExpression)
        return HTMLContentParser.decodeHTMLEntities(stripped)
            .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
    }

    // MARK: - XMLParser Delegates

    private final class ContainerXMLDelegate: NSObject, XMLParserDelegate {
        var rootfilePath: String?

        func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName qName: String?, attributes attributeDict: [String: String] = [:]) {
            let local = elementName.split(separator: ":").last.map(String.init)?.lowercased() ?? elementName.lowercased()
            if local == "rootfile", rootfilePath == nil {
                if let path = attributeDict["full-path"], !path.isEmpty {
                    rootfilePath = path
                }
            }
        }
    }

    private final class OPFXMLDelegate: NSObject, XMLParserDelegate {
        var package = OPFPackage()
        private var currentElement = ""
        private var textBuffer = ""
        private var inMetadata = false
        private var currentMetaProperty: String?

        func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName qName: String?, attributes attributeDict: [String: String] = [:]) {
            let local = elementName.split(separator: ":").last.map(String.init)?.lowercased() ?? elementName.lowercased()
            currentElement = local
            textBuffer = ""

            switch local {
            case "metadata":
                inMetadata = true
            case "meta":
                if inMetadata {
                    if let name = attributeDict["name"]?.lowercased(), name == "cover",
                       let content = attributeDict["content"], !content.isEmpty {
                        package.coverMetaId = content
                    }
                    currentMetaProperty = attributeDict["property"]?.lowercased()
                }
            case "item":
                if let id = attributeDict["id"], let href = attributeDict["href"] {
                    let mediaType = attributeDict["media-type"] ?? ""
                    let props = Set((attributeDict["properties"] ?? "").split(separator: " ").map { String($0).lowercased() })
                    let item = ManifestItem(id: id, href: href, mediaType: mediaType, properties: props)
                    package.manifestById[id] = item
                    package.manifestItems.append(item)
                }
            case "spine":
                if let toc = attributeDict["toc"], !toc.isEmpty {
                    package.spineTocId = toc
                }
            case "itemref":
                if let idref = attributeDict["idref"], !idref.isEmpty {
                    package.allSpineIdRefs.append(idref)
                    let linear = attributeDict["linear"]?.lowercased()
                    if linear != "no" {
                        package.spineIdRefs.append(idref)
                    }
                }
            case "reference":
                if let type = attributeDict["type"]?.lowercased(), type == "cover",
                   let href = attributeDict["href"], !href.isEmpty, package.guideCoverHref == nil {
                    package.guideCoverHref = href
                }
            default:
                break
            }
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) {
            textBuffer.append(string)
        }

        func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) {
            let local = elementName.split(separator: ":").last.map(String.init)?.lowercased() ?? elementName.lowercased()
            let trimmed = textBuffer.trimmingCharacters(in: .whitespacesAndNewlines)

            if inMetadata {
                switch local {
                case "title":
                    if package.title.isEmpty && !trimmed.isEmpty {
                        package.title = trimmed
                    }
                case "creator":
                    if !trimmed.isEmpty {
                        package.authors.append(trimmed)
                    }
                case "description":
                    if package.description.isEmpty && !trimmed.isEmpty {
                        package.description = trimmed
                    }
                case "language":
                    if package.language == nil && !trimmed.isEmpty {
                        package.language = trimmed
                    }
                case "meta":
                    if let prop = currentMetaProperty, !trimmed.isEmpty {
                        if prop == "dcterms:title" && package.title.isEmpty {
                            package.title = trimmed
                        }
                    }
                    currentMetaProperty = nil
                case "metadata":
                    inMetadata = false
                default:
                    break
                }
            }
            textBuffer = ""
        }
    }

    private final class EPUB3NavXMLDelegate: NSObject, XMLParserDelegate {
        private let navDir: String
        private let pathToChapterIndex: [String: Int]
        private let basenameToChapterIndex: [String: Int]
        var rootItems: [BookTOCItem] = []

        private var inTocNav = false
        private var navDepth = 0
        private var foundTocNav = false

        private final class MutableNode {
            var title = ""
            var href = ""
            var chapterIndex = 0
            var level = 0
            var children: [MutableNode] = []

            func freeze(counter: inout Int) -> BookTOCItem {
                counter += 1
                let id = "nav-\(counter)"
                return BookTOCItem(
                    id: id,
                    title: title,
                    href: href,
                    chapterIndex: chapterIndex,
                    level: level,
                    children: children.map { $0.freeze(counter: &counter) }
                )
            }
        }

        private var rootNodes: [MutableNode] = []
        private var stack: [MutableNode] = []
        private var inAnchor = false
        private var inStandaloneSpan = false
        private var anchorBuffer = ""
        private var currentHref = ""

        init(navDir: String, pathToChapterIndex: [String: Int], basenameToChapterIndex: [String: Int]) {
            self.navDir = navDir
            self.pathToChapterIndex = pathToChapterIndex
            self.basenameToChapterIndex = basenameToChapterIndex
        }

        func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName qName: String?, attributes attributeDict: [String: String] = [:]) {
            let local = elementName.split(separator: ":").last.map(String.init)?.lowercased() ?? elementName.lowercased()

            if local == "nav" {
                if !foundTocNav {
                    let epubType = (attributeDict["epub:type"] ?? attributeDict["type"] ?? "").lowercased()
                    let role = (attributeDict["role"] ?? "").lowercased()
                    if epubType.contains("toc") || role == "doc-toc" {
                        inTocNav = true
                        foundTocNav = true
                        navDepth = 1
                    }
                } else if inTocNav {
                    navDepth += 1
                }
                return
            }

            guard inTocNav else { return }

            if local == "li" {
                let node = MutableNode()
                node.level = stack.count
                if let parent = stack.last {
                    parent.children.append(node)
                } else {
                    rootNodes.append(node)
                }
                stack.append(node)
            } else if local == "a", !stack.isEmpty {
                inAnchor = true
                inStandaloneSpan = false
                anchorBuffer = ""
                currentHref = attributeDict["href"] ?? ""
            } else if local == "span", !stack.isEmpty, !inAnchor, stack.last?.title.isEmpty == true {
                inStandaloneSpan = true
                anchorBuffer = ""
                currentHref = ""
            }
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) {
            if inTocNav && (inAnchor || inStandaloneSpan) {
                anchorBuffer.append(string)
            }
        }

        func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) {
            let local = elementName.split(separator: ":").last.map(String.init)?.lowercased() ?? elementName.lowercased()

            if local == "nav" && inTocNav {
                navDepth -= 1
                if navDepth <= 0 {
                    inTocNav = false
                    var counter = 0
                    rootItems = rootNodes
                        .filter { !$0.title.isEmpty || !$0.children.isEmpty }
                        .map { $0.freeze(counter: &counter) }
                }
                return
            }

            guard inTocNav else { return }

            if (local == "a" && inAnchor) || (local == "span" && inStandaloneSpan) {
                if local == "a" { inAnchor = false }
                if local == "span" { inStandaloneSpan = false }
                if let node = stack.last, node.title.isEmpty {
                    node.title = anchorBuffer.replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
                        .trimmingCharacters(in: .whitespacesAndNewlines)
                    let resolved = EPUBParser.resolveRelativePath(baseDir: navDir, href: currentHref)
                    node.href = resolved
                    node.chapterIndex = EPUBParser.lookupChapterIndex(
                        resolvedPath: resolved,
                        pathToChapterIndex: pathToChapterIndex,
                        basenameToChapterIndex: basenameToChapterIndex
                    )
                }
                anchorBuffer = ""
            } else if local == "li" {
                if !stack.isEmpty { stack.removeLast() }
            }
        }
    }

    private final class NCXXMLDelegate: NSObject, XMLParserDelegate {
        private let ncxDir: String
        private let pathToChapterIndex: [String: Int]
        private let basenameToChapterIndex: [String: Int]
        var rootItems: [BookTOCItem] = []

        private final class MutablePoint {
            var id = ""
            var title = ""
            var href = ""
            var chapterIndex = 0
            var level = 0
            var children: [MutablePoint] = []

            func freeze(counter: inout Int) -> BookTOCItem {
                counter += 1
                return BookTOCItem(
                    id: id.isEmpty ? "ncx-\(counter)" : id,
                    title: title,
                    href: href,
                    chapterIndex: chapterIndex,
                    level: level,
                    children: children.map { $0.freeze(counter: &counter) }
                )
            }
        }

        private var rootPoints: [MutablePoint] = []
        private var stack: [MutablePoint] = []
        private var inText = false
        private var textBuffer = ""

        init(ncxDir: String, pathToChapterIndex: [String: Int], basenameToChapterIndex: [String: Int]) {
            self.ncxDir = ncxDir
            self.pathToChapterIndex = pathToChapterIndex
            self.basenameToChapterIndex = basenameToChapterIndex
        }

        func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName qName: String?, attributes attributeDict: [String: String] = [:]) {
            let local = elementName.split(separator: ":").last.map(String.init)?.lowercased() ?? elementName.lowercased()
            switch local {
            case "navpoint":
                let point = MutablePoint()
                point.id = attributeDict["id"] ?? ""
                point.level = stack.count
                if let parent = stack.last {
                    parent.children.append(point)
                } else {
                    rootPoints.append(point)
                }
                stack.append(point)
            case "text":
                if !stack.isEmpty {
                    inText = true
                    textBuffer = ""
                }
            case "content":
                if let current = stack.last, let src = attributeDict["src"] {
                    let resolved = EPUBParser.resolveRelativePath(baseDir: ncxDir, href: src)
                    current.href = resolved
                    current.chapterIndex = EPUBParser.lookupChapterIndex(
                        resolvedPath: resolved,
                        pathToChapterIndex: pathToChapterIndex,
                        basenameToChapterIndex: basenameToChapterIndex
                    )
                }
            default:
                break
            }
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) {
            if inText { textBuffer.append(string) }
        }

        func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) {
            let local = elementName.split(separator: ":").last.map(String.init)?.lowercased() ?? elementName.lowercased()
            switch local {
            case "text":
                if inText, let current = stack.last, current.title.isEmpty {
                    current.title = textBuffer.replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
                        .trimmingCharacters(in: .whitespacesAndNewlines)
                }
                inText = false
                textBuffer = ""
            case "navpoint":
                if !stack.isEmpty { stack.removeLast() }
            case "navmap":
                var counter = 0
                rootItems = rootPoints.map { $0.freeze(counter: &counter) }
            default:
                break
            }
        }
    }
}
