import AppKit
import Foundation
import LaPlaceCore

public enum SearchEngineError: Error, LocalizedError, Sendable {
    case emptyName
    case invalidURLTemplate(String)
    case cannotDeleteBuiltin(String)
    case engineNotFound(String)

    public var errorDescription: String? {
        switch self {
        case .emptyName:
            return "搜索引擎名称不能为空。"
        case .invalidURLTemplate(let template):
            return "URL 模板必须以 http:// 或 https:// 开头，且包含 {query} 占位符：\(template)"
        case .cannotDeleteBuiltin(let id):
            return "内置搜索引擎“\(id)”不可删除。"
        case .engineNotFound(let id):
            return "未找到搜索引擎“\(id)”。"
        }
    }
}

/// Manages built-in (Bing, Google, DuckDuckGo, Baidu) and custom `{query}` search engines,
/// URL construction, validation, and external browser launching.
public struct SearchEngineService: Sendable {
    public init() {}

    /// Returns built-in engines followed by user custom engines, deduplicated by ID.
    public func allEngines(customEngines: [SearchEngineConfig]) -> [SearchEngineConfig] {
        var result = SearchEngineConfig.builtins
        var seen = Set(result.map(\.id))
        for engine in customEngines {
            if !seen.contains(engine.id) {
                result.append(engine)
                seen.insert(engine.id)
            }
        }
        return result
    }

    /// Validates a search engine's name and URL template (must be http/https and include `{query}`).
    public func validate(name: String, urlTemplate: String) throws {
        let trimmedName = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedName.isEmpty else {
            throw SearchEngineError.emptyName
        }
        let trimmedURL = urlTemplate.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmedURL.contains("{query}") else {
            throw SearchEngineError.invalidURLTemplate(trimmedURL)
        }
        let sample = trimmedURL.replacingOccurrences(of: "{query}", with: "test")
        guard let url = URL(string: sample),
              let scheme = url.scheme?.lowercased(),
              (scheme == "http" || scheme == "https"),
              url.host != nil else {
            throw SearchEngineError.invalidURLTemplate(trimmedURL)
        }
    }

    /// Creates a validated custom search engine and returns the updated custom engine list.
    public func addCustomEngine(
        name: String,
        urlTemplate: String,
        to customEngines: [SearchEngineConfig]
    ) throws -> (created: SearchEngineConfig, updatedCustomList: [SearchEngineConfig]) {
        try validate(name: name, urlTemplate: urlTemplate)
        let engine = SearchEngineConfig(
            id: "custom_\(UUID().uuidString.prefix(8))",
            name: name.trimmingCharacters(in: .whitespacesAndNewlines),
            urlTemplate: urlTemplate.trimmingCharacters(in: .whitespacesAndNewlines),
            isBuiltin: false
        )
        var list = customEngines
        list.append(engine)
        return (engine, list)
    }

    /// Updates an existing custom search engine and returns the updated custom engine list.
    public func updateCustomEngine(
        id: String,
        name: String,
        urlTemplate: String,
        in customEngines: [SearchEngineConfig]
    ) throws -> [SearchEngineConfig] {
        try validate(name: name, urlTemplate: urlTemplate)
        var list = customEngines
        guard let idx = list.firstIndex(where: { $0.id == id && !$0.isBuiltin }) else {
            throw SearchEngineError.engineNotFound(id)
        }
        list[idx].name = name.trimmingCharacters(in: .whitespacesAndNewlines)
        list[idx].urlTemplate = urlTemplate.trimmingCharacters(in: .whitespacesAndNewlines)
        return list
    }

    /// Deletes a custom search engine (refuses deletion of built-in engines).
    public func deleteCustomEngine(
        id: String,
        from customEngines: [SearchEngineConfig]
    ) throws -> [SearchEngineConfig] {
        if SearchEngineConfig.builtins.contains(where: { $0.id == id }) {
            throw SearchEngineError.cannotDeleteBuiltin(id)
        }
        return customEngines.filter { $0.id != id }
    }

    /// Builds a properly percent-encoded search URL for the selected engine ID (falling back to Bing).
    public func buildSearchURL(
        query: String,
        engineId: String,
        customEngines: [SearchEngineConfig] = []
    ) -> URL? {
        let trimmedQuery = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedQuery.isEmpty else { return nil }
        let engines = allEngines(customEngines: customEngines)
        let engine = engines.first(where: { $0.id == engineId }) ?? SearchEngineConfig.builtins[0]

        var allowed = CharacterSet.urlQueryAllowed
        allowed.remove(charactersIn: "&+=?#/")
        let encoded = trimmedQuery.addingPercentEncoding(withAllowedCharacters: allowed) ?? trimmedQuery
        let finalURLString = engine.urlTemplate.replacingOccurrences(of: "{query}", with: encoded)
        guard let url = URL(string: finalURLString),
              let scheme = url.scheme?.lowercased(),
              (scheme == "http" || scheme == "https") else {
            return nil
        }
        return url
    }

    /// Opens the constructed search URL in the default macOS browser.
    @MainActor
    @discardableResult
    public func openInExternalBrowser(
        query: String,
        engineId: String,
        customEngines: [SearchEngineConfig] = []
    ) -> Bool {
        guard let url = buildSearchURL(query: query, engineId: engineId, customEngines: customEngines) else {
            return false
        }
        return NSWorkspace.shared.open(url)
    }
}
