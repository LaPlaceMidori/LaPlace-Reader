package com.laplacereader.services.ai.tools

import com.laplacereader.core.model.Iso8601DateHelper
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// MARK: - 1. Calculator Tool (`calculator`)

class CalculatorTool : NativeAITool {
    override val id: String = "calculator"
    override val displayName: String = "计算器"
    override val description: String =
        "安全计算数学表达式，支持四则运算、乘方、开方、三角函数、对数、阶乘、百分比及圆周率 pi 和自然常数 e。"

    override val parametersSchemaJson: String = """
    {
      "type": "object",
      "required": ["expression"],
      "properties": {
        "expression": {
          "type": "string",
          "description": "需要计算的数学表达式，例如 '(12 + 8) * sqrt(16) / 2'。"
        }
      }
    }
    """.trimIndent()

    @Serializable
    private data class Output(
        val expression: String,
        val result: Double,
        val formatted: String
    )

    private val evaluator = MathExpressionEvaluator()

    override suspend fun execute(
        argumentsJson: String,
        context: AIToolExecutionContext
    ): AIToolExecutionOutput {
        val obj = AIToolJson.parseObject(argumentsJson)
        val expression = AIToolJson.stringArg(obj, "expression", "expr")
            ?: throw AIToolError.InvalidInput("缺少必需参数 expression。")
        val value = evaluator.evaluate(expression)
        val output = Output(
            expression = expression,
            result = value,
            formatted = MathExpressionEvaluator.formatResult(value)
        )
        return AIToolExecutionOutput(json = AIToolJson.encodeOutput(output))
    }
}

// MARK: - 2. Current Time Tool (`current_time`)

class CurrentTimeTool : NativeAITool {
    override val id: String = "current_time"
    override val displayName: String = "当前时间"
    override val description: String =
        "返回用户当前的本地日期、时间、星期、ISO-8601 时间戳以及可选的时区信息。"

    override val parametersSchemaJson: String = """
    {
      "type": "object",
      "properties": {
        "includeTimezone": {
          "type": "boolean",
          "description": "是否包含时区标识和 UTC 偏移量（默认为 true）。"
        }
      }
    }
    """.trimIndent()

    @Serializable
    private data class Output(
        val iso8601: String,
        val localDate: String,
        val localTime: String,
        val weekday: String,
        val unixTimestamp: Long,
        val timezoneIdentifier: String? = null,
        val timezoneOffsetSeconds: Int? = null
    )

    override suspend fun execute(
        argumentsJson: String,
        context: AIToolExecutionContext
    ): AIToolExecutionOutput {
        val obj = AIToolJson.parseObject(argumentsJson)
        val includeTimezone = AIToolJson.boolArg(obj, "includeTimezone", "include_timezone") ?: true

        val nowMillis = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val zoned = Instant.ofEpochMilli(nowMillis).atZone(zone)

        val dateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
        val timeFmt = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)
        val weekdayFmt = DateTimeFormatter.ofPattern("EEEE", Locale.SIMPLIFIED_CHINESE)

        val output = Output(
            iso8601 = Iso8601DateHelper.format(nowMillis),
            localDate = zoned.format(dateFmt),
            localTime = zoned.format(timeFmt),
            weekday = zoned.format(weekdayFmt),
            unixTimestamp = nowMillis / 1000L,
            timezoneIdentifier = if (includeTimezone) zone.id else null,
            timezoneOffsetSeconds = if (includeTimezone) zoned.offset.totalSeconds else null
        )
        return AIToolExecutionOutput(json = AIToolJson.encodeOutput(output))
    }
}

// MARK: - 3. Mindmap Draw Tool (`mindmap_draw`)

class MindmapDrawTool : NativeAITool {
    override val id: String = "mindmap_draw"
    override val displayName: String = "思维导图"
    override val description: String =
        "将缩进格式的 Markdown 无序列表大纲转换为结构化思维导图树，并在应用内可视化渲染。"

    override val parametersSchemaJson: String = """
    {
      "type": "object",
      "required": ["title", "hierarchicalList"],
      "properties": {
        "title": {
          "type": "string",
          "description": "思维导图的中心根节点标题。"
        },
        "hierarchicalList": {
          "type": "string",
          "description": "使用缩进空格表示层级的 Markdown 列表（例如 '- 主分支\\n  - 子节点'）。"
        }
      }
    }
    """.trimIndent()

    private val parser = MindmapOutlineParser()

    override suspend fun execute(
        argumentsJson: String,
        context: AIToolExecutionContext
    ): AIToolExecutionOutput {
        val obj = AIToolJson.parseObject(argumentsJson)
        val title = AIToolJson.stringArg(obj, "title") ?: "思维导图"
        val outline = AIToolJson.stringArg(obj, "hierarchicalList", "hierarchical_list", "outline")
            ?: throw AIToolError.InvalidInput("缺少必需参数 hierarchicalList。")
        val result = parser.parse(title = title, outline = outline)
        return AIToolExecutionOutput(json = AIToolJson.encodeOutput(result))
    }
}
