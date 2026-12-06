import Foundation

public enum AIProtocol: String, Codable, CaseIterable, Hashable, Sendable {
    case openai
    case claude
    case gemini

    public var displayName: String {
        switch self {
        case .openai: return "OpenAI 兼容"
        case .claude: return "Anthropic Claude"
        case .gemini: return "Google Gemini"
        }
    }
}

public enum AIReasoningEffort: String, Codable, CaseIterable, Hashable, Sendable {
    case auto
    case low
    case medium
    case high

    public var displayName: String {
        switch self {
        case .auto: return "自动"
        case .low: return "低"
        case .medium: return "中"
        case .high: return "高"
        }
    }
}

public enum AIChatDisplayMode: String, Codable, CaseIterable, Hashable, Sendable {
    case adaptive
    case split
    case popover

    public var displayName: String {
        switch self {
        case .adaptive: return "自适应"
        case .split: return "分栏"
        case .popover: return "浮窗"
        }
    }
}

public enum AIPanelPosition: String, Codable, CaseIterable, Hashable, Sendable {
    case right
    case bottom

    public var displayName: String {
        switch self {
        case .right: return "右侧"
        case .bottom: return "底部"
        }
    }
}

public struct AIApiKey: Identifiable, Codable, Hashable, Sendable {
    public var id: String
    public var label: String
    public var keyRef: String
    public var key: String?
    public var enabled: Bool

    public init(
        id: String = UUID().uuidString,
        label: String = "默认密钥",
        keyRef: String = "",
        key: String? = nil,
        enabled: Bool = true
    ) {
        self.id = id
        self.label = label
        self.keyRef = keyRef.isEmpty ? "ai.key.\(id)" : keyRef
        self.key = key
        self.enabled = enabled
    }

    public func resolvedSecret(using keychain: KeychainStore = .shared) -> String? {
        if let inline = key?.trimmingCharacters(in: .whitespacesAndNewlines), !inline.isEmpty {
            return inline
        }
        guard !keyRef.isEmpty else { return nil }
        let stored = try? keychain.getString(forKey: keyRef)?.trimmingCharacters(in: .whitespacesAndNewlines)
        return (stored?.isEmpty == false) ? stored : nil
    }
}

public struct AIProviderConfig: Identifiable, Codable, Hashable, Sendable {
    public var id: String
    public var title: String
    public var protocolType: AIProtocol
    public var baseURL: String
    public var model: String
    public var enabled: Bool
    public var isBuiltin: Bool
    public var reasoningEffort: AIReasoningEffort
    public var keyIndex: Int
    public var keys: [AIApiKey]
    public var isDefault: Bool

    public init(
        id: String = UUID().uuidString,
        title: String,
        protocolType: AIProtocol = .openai,
        baseURL: String,
        model: String,
        enabled: Bool = true,
        isBuiltin: Bool = false,
        reasoningEffort: AIReasoningEffort = .auto,
        keyIndex: Int = 0,
        keys: [AIApiKey] = [],
        isDefault: Bool = false
    ) {
        self.id = id
        self.title = title
        self.protocolType = protocolType
        self.baseURL = baseURL
        self.model = model
        self.enabled = enabled
        self.isBuiltin = isBuiltin
        self.reasoningEffort = reasoningEffort
        self.keyIndex = max(0, keyIndex)
        self.keys = keys
        self.isDefault = isDefault
    }

    public static let builtinPresets: [AIProviderConfig] = [
        AIProviderConfig(
            id: "openai",
            title: "OpenAI",
            protocolType: .openai,
            baseURL: "https://api.openai.com/v1",
            model: "gpt-4o-mini",
            enabled: true,
            isBuiltin: true,
            reasoningEffort: .auto,
            keyIndex: 0,
            keys: [],
            isDefault: true
        ),
        AIProviderConfig(
            id: "claude",
            title: "Claude",
            protocolType: .claude,
            baseURL: "https://api.anthropic.com/v1",
            model: "claude-sonnet-4-20250514",
            enabled: true,
            isBuiltin: true,
            reasoningEffort: .auto,
            keyIndex: 0,
            keys: [],
            isDefault: false
        ),
        AIProviderConfig(
            id: "gemini",
            title: "Gemini",
            protocolType: .gemini,
            baseURL: "https://generativelanguage.googleapis.com/v1beta",
            model: "gemini-2.5-flash",
            enabled: true,
            isBuiltin: true,
            reasoningEffort: .auto,
            keyIndex: 0,
            keys: [],
            isDefault: false
        ),
        AIProviderConfig(
            id: "deepseek",
            title: "DeepSeek",
            protocolType: .openai,
            baseURL: "https://api.deepseek.com/v1",
            model: "deepseek-chat",
            enabled: true,
            isBuiltin: true,
            reasoningEffort: .auto,
            keyIndex: 0,
            keys: [],
            isDefault: false
        ),
        AIProviderConfig(
            id: "openrouter",
            title: "OpenRouter",
            protocolType: .openai,
            baseURL: "https://openrouter.ai/api/v1",
            model: "openai/gpt-4o-mini",
            enabled: true,
            isBuiltin: true,
            reasoningEffort: .auto,
            keyIndex: 0,
            keys: [],
            isDefault: false
        ),
        AIProviderConfig(
            id: "requesty",
            title: "Requesty",
            protocolType: .openai,
            baseURL: "https://router.requesty.ai/v1",
            model: "openai/gpt-4o-mini",
            enabled: true,
            isBuiltin: true,
            reasoningEffort: .auto,
            keyIndex: 0,
            keys: [],
            isDefault: false
        ),
        AIProviderConfig(
            id: "dashscope",
            title: "通义千问",
            protocolType: .openai,
            baseURL: "https://dashscope.aliyuncs.com/compatible-mode/v1",
            model: "qwen-plus",
            enabled: true,
            isBuiltin: true,
            reasoningEffort: .auto,
            keyIndex: 0,
            keys: [],
            isDefault: false
        ),
        AIProviderConfig(
            id: "ollama",
            title: "Ollama（本地）",
            protocolType: .openai,
            baseURL: "http://127.0.0.1:11434/v1",
            model: "qwen2.5:7b",
            enabled: true,
            isBuiltin: true,
            reasoningEffort: .auto,
            keyIndex: 0,
            keys: [],
            isDefault: false
        )
    ]
}

public enum AIMessageRole: String, Codable, CaseIterable, Hashable, Sendable {
    case system
    case user
    case assistant
    case tool
}

public enum AIToolStepStatus: String, Codable, CaseIterable, Hashable, Sendable {
    case running
    case success
    case failed
    case pendingConfirmation
    case applied
    case cancelled

    public var displayName: String {
        switch self {
        case .running: return "执行中"
        case .success: return "已完成"
        case .failed: return "失败"
        case .pendingConfirmation: return "待确认"
        case .applied: return "已应用"
        case .cancelled: return "已取消"
        }
    }
}

public struct AIToolStep: Identifiable, Codable, Hashable, Sendable {
    public var id: String
    public var toolName: String
    public var status: AIToolStepStatus
    public var inputJSON: String
    public var outputJSON: String?
    public var errorMessage: String?

    public init(
        id: String = UUID().uuidString,
        toolName: String,
        status: AIToolStepStatus = .running,
        inputJSON: String = "{}",
        outputJSON: String? = nil,
        errorMessage: String? = nil
    ) {
        self.id = id
        self.toolName = toolName
        self.status = status
        self.inputJSON = inputJSON
        self.outputJSON = outputJSON
        self.errorMessage = errorMessage
    }
}

public struct AIMessage: Identifiable, Codable, Hashable, Sendable {
    public var id: String
    public var conversationId: String
    public var role: AIMessageRole
    public var content: String
    public var reasoningContent: String?
    public var toolSteps: [AIToolStep]
    public var timestamp: Date

    public init(
        id: String = UUID().uuidString,
        conversationId: String = "",
        role: AIMessageRole,
        content: String,
        reasoningContent: String? = nil,
        toolSteps: [AIToolStep] = [],
        timestamp: Date = Date()
    ) {
        self.id = id
        self.conversationId = conversationId
        self.role = role
        self.content = content
        self.reasoningContent = reasoningContent
        self.toolSteps = toolSteps
        self.timestamp = timestamp
    }
}

public struct AIConversation: Identifiable, Codable, Hashable, Sendable {
    public var id: String
    public var title: String
    public var bookId: Int64?
    public var providerId: String
    public var model: String
    public var createTime: Date
    public var updateTime: Date
    public var messages: [AIMessage]

    public init(
        id: String = UUID().uuidString,
        title: String = "新对话",
        bookId: Int64? = nil,
        providerId: String = "",
        model: String = "",
        createTime: Date = Date(),
        updateTime: Date = Date(),
        messages: [AIMessage] = []
    ) {
        self.id = id
        self.title = title
        self.bookId = bookId
        self.providerId = providerId
        self.model = model
        self.createTime = createTime
        self.updateTime = updateTime
        self.messages = messages
    }
}

public struct UserPrompt: Identifiable, Codable, Hashable, Sendable {
    public var id: String
    public var name: String
    public var content: String
    public var enabled: Bool
    public var order: Int
    public var createTime: Date
    public var updateTime: Date

    public init(
        id: String = UUID().uuidString,
        name: String,
        content: String,
        enabled: Bool = true,
        order: Int = 0,
        createTime: Date = Date(),
        updateTime: Date = Date()
    ) {
        self.id = id
        self.name = name
        self.content = content
        self.enabled = enabled
        self.order = order
        self.createTime = createTime
        self.updateTime = updateTime
    }
}

public enum BuiltInPromptKind: String, Codable, CaseIterable, Hashable, Sendable {
    case test
    case summaryTheChapter
    case summaryTheBook
    case summaryThePreviousContent
    case translate
    case fullTextTranslate
    case mindmap

    public var displayName: String {
        switch self {
        case .test: return "连接测试"
        case .summaryTheChapter: return "总结本章"
        case .summaryTheBook: return "总结全书"
        case .summaryThePreviousContent: return "前情回顾"
        case .translate: return "划词翻译与解析"
        case .fullTextTranslate: return "全文翻译"
        case .mindmap: return "生成思维导图"
        }
    }

    public var defaultPrompt: String {
        switch self {
        case .test:
            return """
            请用简体中文写一段简短、友好的自我介绍，以确认 AI 服务连接正常。
            """
        case .summaryTheChapter:
            return """
            请用简体中文总结当前章节内容，并遵循以下要求：
            - 篇幅：8 至 10 句完整通顺的中文表述。
            - 结构：分为三段，依次概括「主要情节 / 核心内容」「关键人物 / 关键概念」「主题与思想」。
            - 风格：避免使用“本章讲述了……”等套话。
            - 视角：保持文学与思想分析视角，而不只是简单复述。
            """
        case .summaryTheBook:
            return """
            请用简体中文生成本书的内容概览：
            【要求】
            - 核心冲突或核心论点（用 » 符号标出）
            - 3 位核心人物及其动机（或 3 个核心观点及其依据）
            - 3 至 5 个主题关键词
            - 避免剧透最终结局
            """
        case .summaryThePreviousContent:
            return """
            我隔了一段时间重新继续阅读这本书，请用简体中文帮我快速回顾此前的情节与核心信息，便于顺畅续读：
            【要求】
            - 3 至 5 句话，简明扼要
            - 避免逐字照搬原文，提炼核心脉络

            【前文内容】
            {{previous_content}}
            """
        case .fullTextTranslate:
            return """
            你是一名专业译者。请将以下文本准确、流畅地翻译为 {{to_locale}}。

            源语言：{{from_locale}}
            原文：{{text}}

            要求：
            - 仅输出译文正文，不要包含任何其他内容。
            - 不要添加解释、注释、评论或原文。
            - 保留原文段落结构与格式。
            - 保持原文语气与文风。
            """
        case .translate:
            return """
            你是 LaPlace 阅读的“翻译与精读解析”专家，请使用 {{to_locale}} 给出准确、清晰的解答。

            输入信息：
            - 原文：{{text}}
            - 源语言提示：{{from_locale}}
            - 阅读上下文（可能为空）：{{contextText}}

            请按以下两部分作答：
            1. 语境速解：结合上下文给出精准译文或核心含义。
            2. 深度解析：若为同语言则给出词义与用法辨析；若为跨语言则给出流畅译文、关键词汇注解，并补充一条相关文化或背景说明。
            """
        case .mindmap:
            return """
            你是 LaPlace 阅读的思维导图架构师。请分析用户当前的阅读内容或需求，并调用 `mindmap_draw` 工具生成结构清晰的层次化思维导图。

            ## 目标
            - 提炼中心主题或核心议题
            - 梳理 4 至 7 个一级分支，涵盖情节脉络、人物关系、核心概念或论证结构
            - 为每个分支提供简洁的二级子节点（每个节点尽量不超过 12 个字）
            - 突出逻辑与关联，避免冗长堆砌

            ## 工具使用规范
            - 请先调用 `mindmap_draw` 工具，再输出文字总结
            - 工具参数：
              - `title`：简洁的导图标题（简体中文）
              - `hierarchicalList`：使用缩进 Markdown 无序列表表示层级（例如 `- 一级分支`、`  - 二级节点`）
            - 所有节点标签均使用简体中文

            ## 回复格式
            调用工具后，请用 3 句简洁的简体中文总结该导图：
            1. 导图的整体结构框架
            2. 最关键的分支与核心脉络
            3. 所揭示的重要洞察或张力
            """
        }
    }
}

public struct QuickPromptChip: Identifiable, Codable, Hashable, Sendable {
    public var id: String
    public var title: String
    public var promptText: String
    public var isUserPrompt: Bool
    public var builtInKind: BuiltInPromptKind?

    public init(
        id: String = UUID().uuidString,
        title: String,
        promptText: String,
        isUserPrompt: Bool = false,
        builtInKind: BuiltInPromptKind? = nil
    ) {
        self.id = id
        self.title = title
        self.promptText = promptText
        self.isUserPrompt = isUserPrompt
        self.builtInKind = builtInKind
    }
}
