import Foundation
import LaPlaceCore

// MARK: - 1. Calculator Tool (`calculator`)

public struct CalculatorTool: NativeAITool {
    public let id = "calculator"
    public let displayName = "计算器"
    public let description = "安全计算数学表达式，支持四则运算、乘方、开方、三角函数、对数、阶乘、百分比及圆周率 pi 和自然常数 e。"

    public let parametersSchemaJSON = """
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
    """

    private struct Input: Decodable {
        let expression: String
    }

    private struct Output: Encodable {
        let expression: String
        let result: Double
        let formatted: String
    }

    private let evaluator = MathExpressionEvaluator()

    public init() {}

    public func execute(argumentsJSON: String, context: AIToolExecutionContext) async throws -> AIToolExecutionOutput {
        let input = try AIToolJSON.decodeInput(Input.self, from: argumentsJSON)
        let value = try evaluator.evaluate(input.expression)
        let output = Output(
            expression: input.expression,
            result: value,
            formatted: MathExpressionEvaluator.formatResult(value)
        )
        return AIToolExecutionOutput(json: try AIToolJSON.encodeOutput(output))
    }
}

// MARK: - 2. Current Time Tool (`current_time`)

public struct CurrentTimeTool: NativeAITool {
    public let id = "current_time"
    public let displayName = "当前时间"
    public let description = "返回用户当前的本地日期、时间、星期、ISO-8601 时间戳以及可选的时区信息。"

    public let parametersSchemaJSON = """
    {
      "type": "object",
      "properties": {
        "includeTimezone": {
          "type": "boolean",
          "description": "是否包含时区标识和 UTC 偏移量（默认为 true）。"
        }
      }
    }
    """

    private struct Input: Decodable {
        let includeTimezone: Bool

        enum CodingKeys: String, CodingKey {
            case includeTimezone
            case include_timezone
        }

        init(from decoder: Decoder) throws {
            let container = try decoder.container(keyedBy: CodingKeys.self)
            let camel = try container.decodeIfPresent(Bool.self, forKey: .includeTimezone)
            let snake = try container.decodeIfPresent(Bool.self, forKey: .include_timezone)
            self.includeTimezone = camel ?? snake ?? true
        }
    }

    private struct Output: Encodable {
        let iso8601: String
        let localDate: String
        let localTime: String
        let weekday: String
        let unixTimestamp: Int64
        let timezoneIdentifier: String?
        let timezoneOffsetSeconds: Int?
    }

    public init() {}

    public func execute(argumentsJSON: String, context: AIToolExecutionContext) async throws -> AIToolExecutionOutput {
        let input = try AIToolJSON.decodeInput(Input.self, from: argumentsJSON)
        let now = Date()
        let tz = TimeZone.current

        let dateFmt = DateFormatter()
        dateFmt.locale = Locale(identifier: "en_US_POSIX")
        dateFmt.timeZone = tz
        dateFmt.dateFormat = "yyyy-MM-dd"

        let timeFmt = DateFormatter()
        timeFmt.locale = Locale(identifier: "en_US_POSIX")
        timeFmt.timeZone = tz
        timeFmt.dateFormat = "HH:mm:ss"

        let weekdayFmt = DateFormatter()
        weekdayFmt.locale = Locale(identifier: "zh_CN")
        weekdayFmt.timeZone = tz
        weekdayFmt.dateFormat = "EEEE"

        let output = Output(
            iso8601: ISO8601DateHelper.string(from: now),
            localDate: dateFmt.string(from: now),
            localTime: timeFmt.string(from: now),
            weekday: weekdayFmt.string(from: now),
            unixTimestamp: Int64(now.timeIntervalSince1970),
            timezoneIdentifier: input.includeTimezone ? tz.identifier : nil,
            timezoneOffsetSeconds: input.includeTimezone ? tz.secondsFromGMT(for: now) : nil
        )
        return AIToolExecutionOutput(json: try AIToolJSON.encodeOutput(output))
    }
}

// MARK: - 3. Mindmap Draw Tool (`mindmap_draw`)

public struct MindmapDrawTool: NativeAITool {
    public let id = "mindmap_draw"
    public let displayName = "思维导图"
    public let description = "将缩进格式的 Markdown 无序列表大纲转换为结构化思维导图树，并在应用内可视化渲染。"

    public let parametersSchemaJSON = """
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
    """

    private struct Input: Decodable {
        let title: String
        let hierarchicalList: String

        enum CodingKeys: String, CodingKey {
            case title
            case hierarchicalList
            case hierarchical_list
            case outline
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            self.title = try c.decodeIfPresent(String.self, forKey: .title) ?? "思维导图"
            if let list = try c.decodeIfPresent(String.self, forKey: .hierarchicalList) {
                self.hierarchicalList = list
            } else if let snake = try c.decodeIfPresent(String.self, forKey: .hierarchical_list) {
                self.hierarchicalList = snake
            } else if let outline = try c.decodeIfPresent(String.self, forKey: .outline) {
                self.hierarchicalList = outline
            } else {
                throw DecodingError.keyNotFound(
                    CodingKeys.hierarchicalList,
                    DecodingError.Context(codingPath: c.codingPath, debugDescription: "Missing 'hierarchicalList'")
                )
            }
        }
    }

    private let parser = MindmapOutlineParser()

    public init() {}

    public func execute(argumentsJSON: String, context: AIToolExecutionContext) async throws -> AIToolExecutionOutput {
        let input = try AIToolJSON.decodeInput(Input.self, from: argumentsJSON)
        let result = try parser.parse(title: input.title, outline: input.hierarchicalList)
        return AIToolExecutionOutput(json: try AIToolJSON.encodeOutput(result))
    }
}
