import Foundation

public enum TranslateProviderKind: String, Codable, CaseIterable, Hashable, Sendable {
    case ai
    case deepl
    case google
    case azure
    case appleNative

    public var displayName: String {
        switch self {
        case .ai: return "AI 翻译"
        case .deepl: return "DeepL"
        case .google: return "谷歌翻译"
        case .azure: return "微软 Azure 翻译"
        case .appleNative: return "系统词典"
        }
    }
}

public enum TranslationDisplayMode: String, Codable, CaseIterable, Hashable, Sendable {
    case off
    case translationOnly
    case originalOnly
    case bilingual

    public var displayName: String {
        switch self {
        case .off: return "关闭"
        case .translationOnly: return "仅译文"
        case .originalOnly: return "仅原文"
        case .bilingual: return "双语对照"
        }
    }
}

public enum TranslationLanguage: String, Codable, CaseIterable, Hashable, Sendable {
    case auto = "auto"
    case english = "en"
    case simplifiedChinese = "zh-CN"
    case traditionalChinese = "zh-TW"
    case arabic = "ar"
    case bulgarian = "bg"
    case catalan = "ca"
    case crimeanTatarLatin = "crh-Latn"
    case crimeanTatarCyrillic = "crh"
    case croatian = "hr"
    case czech = "cs"
    case danish = "da"
    case dutch = "nl"
    case finnish = "fi"
    case french = "fr"
    case german = "de"
    case greek = "el"
    case hindi = "hi"
    case hungarian = "hu"
    case indonesian = "id"
    case italian = "it"
    case japanese = "ja"
    case korean = "ko"
    case malay = "ms"
    case maltese = "mt"
    case norwegian = "nb"
    case polish = "pl"
    case portuguese = "pt"
    case romanian = "ro"
    case russian = "ru"
    case slovak = "sk"
    case slovenian = "sl"
    case spanish = "es"
    case swedish = "sv"
    case tamil = "ta"
    case telugu = "te"
    case thai = "th"
    case turkish = "tr"
    case ukrainian = "uk"
    case vietnamese = "vi"

    public var code: String { rawValue }

    public var displayName: String {
        switch self {
        case .auto: return "自动检测"
        case .english: return "英语"
        case .simplifiedChinese: return "简体中文"
        case .traditionalChinese: return "繁体中文"
        case .arabic: return "阿拉伯语"
        case .bulgarian: return "保加利亚语"
        case .catalan: return "加泰罗尼亚语"
        case .crimeanTatarLatin: return "克里米亚鞑靼语（拉丁）"
        case .crimeanTatarCyrillic: return "克里米亚鞑靼语（西里尔）"
        case .croatian: return "克罗地亚语"
        case .czech: return "捷克语"
        case .danish: return "丹麦语"
        case .dutch: return "荷兰语"
        case .finnish: return "芬兰语"
        case .french: return "法语"
        case .german: return "德语"
        case .greek: return "希腊语"
        case .hindi: return "印地语"
        case .hungarian: return "匈牙利语"
        case .indonesian: return "印度尼西亚语"
        case .italian: return "意大利语"
        case .japanese: return "日语"
        case .korean: return "韩语"
        case .malay: return "马来语"
        case .maltese: return "马耳他语"
        case .norwegian: return "挪威语"
        case .polish: return "波兰语"
        case .portuguese: return "葡萄牙语"
        case .romanian: return "罗马尼亚语"
        case .russian: return "俄语"
        case .slovak: return "斯洛伐克语"
        case .slovenian: return "斯洛文尼亚语"
        case .spanish: return "西班牙语"
        case .swedish: return "瑞典语"
        case .tamil: return "泰米尔语"
        case .telugu: return "泰卢固语"
        case .thai: return "泰语"
        case .turkish: return "土耳其语"
        case .ukrainian: return "乌克兰语"
        case .vietnamese: return "越南语"
        }
    }

    public var nativeName: String {
        displayName
    }

    public static func from(code: String) -> TranslationLanguage {
        let lower = code.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if lower == "auto" { return .auto }
        return Self.allCases.first { $0.rawValue.lowercased() == lower } ?? .english
    }
}

public enum SearchDisplayMode: String, Codable, CaseIterable, Hashable, Sendable {
    case popup
    case inAppBrowser
    case externalBrowser

    public var displayName: String {
        switch self {
        case .popup: return "应用内弹窗"
        case .inAppBrowser: return "应用内浏览"
        case .externalBrowser: return "外部浏览器"
        }
    }
}

public struct SearchEngineConfig: Identifiable, Codable, Hashable, Sendable {
    public var id: String
    public var name: String
    public var urlTemplate: String
    public var isBuiltin: Bool

    public init(
        id: String = UUID().uuidString,
        name: String,
        urlTemplate: String,
        isBuiltin: Bool = false
    ) {
        self.id = id
        self.name = name
        self.urlTemplate = urlTemplate
        self.isBuiltin = isBuiltin
    }

    public func buildURL(for query: String) -> URL? {
        let encoded = query.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? query
        let finalString = urlTemplate.replacingOccurrences(of: "{query}", with: encoded)
        guard let url = URL(string: finalString),
              let scheme = url.scheme?.lowercased(),
              scheme == "http" || scheme == "https" else {
            return nil
        }
        return url
    }

    public static let builtins: [SearchEngineConfig] = [
        SearchEngineConfig(
            id: "bing",
            name: "必应",
            urlTemplate: "https://www.bing.com/search?q={query}",
            isBuiltin: true
        ),
        SearchEngineConfig(
            id: "google",
            name: "谷歌",
            urlTemplate: "https://www.google.com/search?q={query}",
            isBuiltin: true
        ),
        SearchEngineConfig(
            id: "duckduckgo",
            name: "DuckDuckGo",
            urlTemplate: "https://duckduckgo.com/?q={query}",
            isBuiltin: true
        ),
        SearchEngineConfig(
            id: "baidu",
            name: "百度",
            urlTemplate: "https://www.baidu.com/s?wd={query}",
            isBuiltin: true
        )
    ]
}

public struct ChapterSplitRule: Identifiable, Codable, Hashable, Sendable {
    public var id: String
    public var name: String
    public var pattern: String
    public var samples: [String]
    public var isBuiltin: Bool
    public var caseSensitive: Bool
    public var multiLine: Bool

    public static let defaultRuleId = "default_chapter_rule"

    public init(
        id: String = UUID().uuidString,
        name: String,
        pattern: String,
        samples: [String] = [],
        isBuiltin: Bool = false,
        caseSensitive: Bool = false,
        multiLine: Bool = true
    ) {
        self.id = id
        self.name = name
        self.pattern = pattern
        self.samples = samples
        self.isBuiltin = isBuiltin
        self.caseSensitive = caseSensitive
        self.multiLine = multiLine
    }

    public func makeRegex() throws -> NSRegularExpression {
        var options: NSRegularExpression.Options = []
        if !caseSensitive { options.insert(.caseInsensitive) }
        if multiLine { options.insert(.anchorsMatchLines) }
        return try NSRegularExpression(pattern: pattern, options: options)
    }

    public static let builtinPresets: [ChapterSplitRule] = [
        ChapterSplitRule(
            id: defaultRuleId,
            name: "默认（中英文混合）",
            pattern: #"^(?:(.+[ 　]+)|())(第[一二三四五六七八九十零〇百千万两0123456789]+[章卷节回]|卷[一二三四五六七八九十零〇百千万两0123456789]+|chap(?:ter)\.?|vol(?:ume)?\.?|book|bk)(?:[ 　]+(?:\S.*)?)?[ 　]*$"#,
            samples: [
                "第一章 起始之地",
                "第十二卷 风云再起",
                "Chapter 12: The Journey",
                "chap 3. another life",
                "Book 1 - Dawn of Era",
                "Vol.2 A new world"
            ],
            isBuiltin: true,
            caseSensitive: false,
            multiLine: true
        ),
        ChapterSplitRule(
            id: "volume_colon_chapter",
            name: "分卷冒号（卷名 : 章节名）",
            pattern: #"^[^ \t\u3000\r\n：:][^：\r\n:]{0,36}[ \t\u3000]+[：:][ \t\u3000]+\S.*$"#,
            samples: [
                "暖场 : 1.那个布里塔尼亚人",
                "第一卷 : 第1章 起始",
                "番外 : 游泳健身了解一下"
            ],
            isBuiltin: true,
            caseSensitive: false,
            multiLine: true
        ),
        ChapterSplitRule(
            id: "cn_only_numeric",
            name: "中文（第X章）",
            pattern: #"^\s*第[一二三四五六七八九十零〇百千万两0123456789]+章(?:[ ：:.-].*)?$"#,
            samples: [
                "第一章 少年出山",
                "第二十章 ：终极之战",
                "第3章- 遗失的记忆"
            ],
            isBuiltin: true,
            caseSensitive: false,
            multiLine: true
        ),
        ChapterSplitRule(
            id: "en_chapter_number",
            name: "英文（Chapter N）",
            pattern: #"^\s*chapter\s+\d+(?:[ .:-].*)?$"#,
            samples: [
                "Chapter 1: Beginning",
                "chapter 23 - A twist",
                "CHAPTER 99. Finale"
            ],
            isBuiltin: true,
            caseSensitive: false,
            multiLine: true
        ),
        ChapterSplitRule(
            id: "en_volume_number",
            name: "英文（Volume / Book）",
            pattern: #"^\s*(volume|book)\s+\d+(?:[ .:-].*)?$"#,
            samples: [
                "Volume 1: Arrival",
                "Book 2 - Secrets",
                "volume 03 introduction"
            ],
            isBuiltin: true,
            caseSensitive: false,
            multiLine: true
        )
    ]

    public static var defaultRule: ChapterSplitRule {
        builtinPresets[0]
    }
}
