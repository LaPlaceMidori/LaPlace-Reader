package com.laplacereader.core.model

import com.laplacereader.core.security.SecretStore
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class AIProtocol(val rawValue: String, val displayName: String) {
    @SerialName("openai")
    OPENAI("openai", "OpenAI 兼容"),

    @SerialName("claude")
    CLAUDE("claude", "Anthropic Claude"),

    @SerialName("gemini")
    GEMINI("gemini", "Google Gemini");

    companion object {
        fun fromRawValue(raw: String): AIProtocol =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: OPENAI
    }
}

@Serializable
enum class AIReasoningEffort(val rawValue: String, val displayName: String) {
    @SerialName("auto")
    AUTO("auto", "自动"),

    @SerialName("low")
    LOW("low", "低"),

    @SerialName("medium")
    MEDIUM("medium", "中"),

    @SerialName("high")
    HIGH("high", "高");

    companion object {
        fun fromRawValue(raw: String): AIReasoningEffort =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: AUTO
    }
}

@Serializable
enum class AIChatDisplayMode(val rawValue: String, val displayName: String) {
    @SerialName("adaptive")
    ADAPTIVE("adaptive", "自适应"),

    @SerialName("split")
    SPLIT("split", "分栏"),

    @SerialName("popover")
    POPOVER("popover", "浮窗");

    companion object {
        fun fromRawValue(raw: String): AIChatDisplayMode =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: ADAPTIVE
    }
}

@Serializable
enum class AIPanelPosition(val rawValue: String, val displayName: String) {
    @SerialName("right")
    RIGHT("right", "右侧"),

    @SerialName("bottom")
    BOTTOM("bottom", "底部");

    companion object {
        fun fromRawValue(raw: String): AIPanelPosition =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: BOTTOM
    }
}

@Serializable
data class AIAPIKeyEntry(
    val id: String = UUID.randomUUID().toString(),
    val label: String = "默认密钥",
    val keyRef: String = "",
    val key: String? = null,
    val enabled: Boolean = true
) {
    val effectiveKeyRef: String
        get() = keyRef.ifBlank { "ai.key.$id" }

    fun resolvedSecret(secretStore: SecretStore): String? {
        val inline = key?.trim()
        if (!inline.isNullOrEmpty()) return inline
        val ref = effectiveKeyRef
        if (ref.isBlank()) return null
        val stored = runCatching { secretStore.getString(ref)?.trim() }.getOrNull()
        return stored?.takeIf { it.isNotEmpty() }
    }
}

typealias AIApiKey = AIAPIKeyEntry

@Serializable
data class AIProviderConfig(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val protocolType: AIProtocol = AIProtocol.OPENAI,
    val baseURL: String,
    val model: String,
    val enabled: Boolean = true,
    val isBuiltin: Boolean = false,
    val reasoningEffort: AIReasoningEffort = AIReasoningEffort.AUTO,
    val keyIndex: Int = 0,
    val keys: List<AIAPIKeyEntry> = emptyList(),
    val isDefault: Boolean = false
) {
    companion object {
        val builtinPresets: List<AIProviderConfig> = listOf(
            AIProviderConfig(
                id = "openai",
                title = "OpenAI",
                protocolType = AIProtocol.OPENAI,
                baseURL = "https://api.openai.com/v1",
                model = "gpt-4o-mini",
                enabled = true,
                isBuiltin = true,
                reasoningEffort = AIReasoningEffort.AUTO,
                keyIndex = 0,
                keys = emptyList(),
                isDefault = true
            ),
            AIProviderConfig(
                id = "claude",
                title = "Claude",
                protocolType = AIProtocol.CLAUDE,
                baseURL = "https://api.anthropic.com/v1",
                model = "claude-sonnet-4-20250514",
                enabled = true,
                isBuiltin = true,
                reasoningEffort = AIReasoningEffort.AUTO,
                keyIndex = 0,
                keys = emptyList(),
                isDefault = false
            ),
            AIProviderConfig(
                id = "gemini",
                title = "Gemini",
                protocolType = AIProtocol.GEMINI,
                baseURL = "https://generativelanguage.googleapis.com/v1beta",
                model = "gemini-2.5-flash",
                enabled = true,
                isBuiltin = true,
                reasoningEffort = AIReasoningEffort.AUTO,
                keyIndex = 0,
                keys = emptyList(),
                isDefault = false
            ),
            AIProviderConfig(
                id = "deepseek",
                title = "DeepSeek",
                protocolType = AIProtocol.OPENAI,
                baseURL = "https://api.deepseek.com/v1",
                model = "deepseek-chat",
                enabled = true,
                isBuiltin = true,
                reasoningEffort = AIReasoningEffort.AUTO,
                keyIndex = 0,
                keys = emptyList(),
                isDefault = false
            ),
            AIProviderConfig(
                id = "openrouter",
                title = "OpenRouter",
                protocolType = AIProtocol.OPENAI,
                baseURL = "https://openrouter.ai/api/v1",
                model = "openai/gpt-4o-mini",
                enabled = true,
                isBuiltin = true,
                reasoningEffort = AIReasoningEffort.AUTO,
                keyIndex = 0,
                keys = emptyList(),
                isDefault = false
            ),
            AIProviderConfig(
                id = "requesty",
                title = "Requesty",
                protocolType = AIProtocol.OPENAI,
                baseURL = "https://router.requesty.ai/v1",
                model = "openai/gpt-4o-mini",
                enabled = true,
                isBuiltin = true,
                reasoningEffort = AIReasoningEffort.AUTO,
                keyIndex = 0,
                keys = emptyList(),
                isDefault = false
            ),
            AIProviderConfig(
                id = "dashscope",
                title = "通义千问",
                protocolType = AIProtocol.OPENAI,
                baseURL = "https://dashscope.aliyuncs.com/compatible-mode/v1",
                model = "qwen-plus",
                enabled = true,
                isBuiltin = true,
                reasoningEffort = AIReasoningEffort.AUTO,
                keyIndex = 0,
                keys = emptyList(),
                isDefault = false
            ),
            AIProviderConfig(
                id = "ollama",
                title = "Ollama（本地）",
                protocolType = AIProtocol.OPENAI,
                baseURL = "http://127.0.0.1:11434/v1",
                model = "qwen2.5:7b",
                enabled = true,
                isBuiltin = true,
                reasoningEffort = AIReasoningEffort.AUTO,
                keyIndex = 0,
                keys = emptyList(),
                isDefault = false
            )
        )
    }
}

@Serializable
enum class AIMessageRole(val rawValue: String) {
    @SerialName("system")
    SYSTEM("system"),

    @SerialName("user")
    USER("user"),

    @SerialName("assistant")
    ASSISTANT("assistant"),

    @SerialName("tool")
    TOOL("tool");

    companion object {
        fun fromRawValue(raw: String): AIMessageRole =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: ASSISTANT
    }
}

@Serializable
enum class AIToolCallStatus(val rawValue: String, val displayName: String) {
    @SerialName("running")
    RUNNING("running", "执行中"),

    @SerialName("success")
    SUCCESS("success", "已完成"),

    @SerialName("failed")
    FAILED("failed", "失败"),

    @SerialName("pendingConfirmation")
    PENDING_CONFIRMATION("pendingConfirmation", "待确认"),

    @SerialName("applied")
    APPLIED("applied", "已应用"),

    @SerialName("cancelled")
    CANCELLED("cancelled", "已取消");

    companion object {
        fun fromRawValue(raw: String): AIToolCallStatus =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: RUNNING
    }
}

typealias AIToolStepStatus = AIToolCallStatus

@Serializable
data class AIToolCall(
    val id: String = UUID.randomUUID().toString(),
    val toolName: String,
    val status: AIToolCallStatus = AIToolCallStatus.RUNNING,
    @SerialName("inputJSON")
    val inputJson: String = "{}",
    @SerialName("outputJSON")
    val outputJson: String? = null,
    val errorMessage: String? = null
)

typealias AIToolStep = AIToolCall

@Serializable
data class AIChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val conversationId: String = "",
    val role: AIMessageRole,
    val content: String,
    val reasoningContent: String? = null,
    @SerialName("toolSteps")
    val toolCalls: List<AIToolCall> = emptyList(),
    val timestamp: Long = System.currentTimeMillis()
)

typealias AIMessage = AIChatMessage

@Serializable
data class AIChatConversation(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "新对话",
    val bookId: Long? = null,
    val providerId: String = "",
    val model: String = "",
    val createTime: Long = System.currentTimeMillis(),
    val updateTime: Long = System.currentTimeMillis(),
    val messages: List<AIChatMessage> = emptyList()
)

typealias AIConversation = AIChatConversation

@Serializable
data class AICustomPrompt(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val content: String,
    val enabled: Boolean = true,
    val order: Int = 0,
    val createTime: Long = System.currentTimeMillis(),
    val updateTime: Long = System.currentTimeMillis()
)

typealias UserPrompt = AICustomPrompt

@Serializable
enum class BuiltInPromptKind(val rawValue: String, val displayName: String) {
    @SerialName("test")
    TEST("test", "连接测试"),

    @SerialName("summaryTheChapter")
    SUMMARY_THE_CHAPTER("summaryTheChapter", "总结本章"),

    @SerialName("summaryTheBook")
    SUMMARY_THE_BOOK("summaryTheBook", "总结全书"),

    @SerialName("summaryThePreviousContent")
    SUMMARY_THE_PREVIOUS_CONTENT("summaryThePreviousContent", "前情回顾"),

    @SerialName("translate")
    TRANSLATE("translate", "划词翻译与解析"),

    @SerialName("fullTextTranslate")
    FULL_TEXT_TRANSLATE("fullTextTranslate", "全文翻译"),

    @SerialName("mindmap")
    MINDMAP("mindmap", "生成思维导图");

    val defaultPrompt: String
        get() = when (this) {
            TEST -> "请用简体中文写一段简短、友好的自我介绍，以确认 AI 服务连接正常。"
            SUMMARY_THE_CHAPTER -> """
                请用简体中文总结当前章节内容，并遵循以下要求：
                - 篇幅：8 至 10 句完整通顺的中文表述。
                - 结构：分为三段，依次概括「主要情节 / 核心内容」「关键人物 / 关键概念」「主题与思想」。
                - 风格：避免使用“本章讲述了……”等套话。
                - 视角：保持文学与思想分析视角，而不只是简单复述。
            """.trimIndent()
            SUMMARY_THE_BOOK -> """
                请用简体中文生成本书的内容概览：
                【要求】
                - 核心冲突或核心论点（用 » 符号标出）
                - 3 位核心人物及其动机（或 3 个核心观点及其依据）
                - 3 至 5 个主题关键词
                - 避免剧透最终结局
            """.trimIndent()
            SUMMARY_THE_PREVIOUS_CONTENT -> """
                我隔了一段时间重新继续阅读这本书，请用简体中文帮我快速回顾此前的情节与核心信息，便于顺畅续读：
                【要求】
                - 3 至 5 句话，简明扼要
                - 避免逐字照搬原文，提炼核心脉络

                【前文内容】
                {{previous_content}}
            """.trimIndent()
            FULL_TEXT_TRANSLATE -> """
                你是一名专业译者。请将以下文本准确、流畅地翻译为 {{to_locale}}。

                源语言：{{from_locale}}
                原文：{{text}}

                要求：
                - 仅输出译文正文，不要包含任何其他内容。
                - 不要添加解释、注释、评论或原文。
                - 保留原文段落结构与格式。
                - 保持原文语气与文风。
            """.trimIndent()
            TRANSLATE -> """
                你是 LaPlace 阅读的“翻译与精读解析”专家，请使用 {{to_locale}} 给出准确、清晰的解答。

                输入信息：
                - 原文：{{text}}
                - 源语言提示：{{from_locale}}
                - 阅读上下文（可能为空）：{{contextText}}

                请按以下两部分作答：
                1. 语境速解：结合上下文给出精准译文或核心含义。
                2. 深度解析：若为同语言则给出词义与用法辨析；若为跨语言则给出流畅译文、关键词汇注解，并补充一条相关文化或背景说明。
            """.trimIndent()
            MINDMAP -> """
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
            """.trimIndent()
        }

    companion object {
        fun fromRawValue(raw: String): BuiltInPromptKind? =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) }
    }
}

@Serializable
data class AIQuickPrompt(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val promptText: String,
    val isUserPrompt: Boolean = false,
    val builtInKind: BuiltInPromptKind? = null
)

typealias QuickPromptChip = AIQuickPrompt
