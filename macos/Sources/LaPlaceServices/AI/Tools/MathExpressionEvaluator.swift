import Foundation

/// Safe, pure-Swift recursive-descent mathematical expression evaluator.
/// Zero `eval`, zero `NSExpression` crashes, bounded recursion depth, supports standard arithmetic,
/// parentheses, unary signs, percentages, exponentiation (`^`), factorials (`!`),
/// constants (`pi`, `π`, `e`, `tau`, `phi`), and scientific functions (`sin`, `cos`, `tan`,
/// `asin`, `acos`, `atan`, `sinh`, `cosh`, `tanh`, `sqrt`, `cbrt`, `abs`, `ln`, `log`, `log10`,
/// `log2`, `exp`, `floor`, `ceil`, `round`, `pow`, `min`, `max`, `mod`).
public enum MathEvaluationError: Error, LocalizedError, Sendable, Equatable {
    case emptyExpression
    case invalidCharacter(String)
    case unexpectedToken(String)
    case unexpectedEndOfExpression
    case mismatchedParentheses
    case unknownIdentifier(String)
    case invalidArgumentCount(function: String, expected: String, actual: Int)
    case divisionByZero
    case domainError(String)
    case recursionDepthExceeded
    case nonFiniteResult

    public var errorDescription: String? {
        switch self {
        case .emptyExpression:
            return "数学表达式不能为空。"
        case .invalidCharacter(let ch):
            return "表达式包含无效字符：“\(ch)”。"
        case .unexpectedToken(let tok):
            return "意外的符号：“\(tok)”。"
        case .unexpectedEndOfExpression:
            return "表达式意外结束。"
        case .mismatchedParentheses:
            return "括号不匹配。"
        case .unknownIdentifier(let name):
            return "未知的标识符或函数：“\(name)”。"
        case .invalidArgumentCount(let fn, let expected, let actual):
            return "函数“\(fn)”需要 \(expected) 个参数，实际传入 \(actual) 个。"
        case .divisionByZero:
            return "除数不能为零。"
        case .domainError(let detail):
            return "数学定义域错误：\(detail)"
        case .recursionDepthExceeded:
            return "表达式嵌套深度超出限制。"
        case .nonFiniteResult:
            return "计算结果不是有限数值（NaN 或无穷大）。"
        }
    }
}

public struct MathExpressionEvaluator: Sendable {
    public init() {}

    private enum Token: Equatable {
        case number(Double)
        case identifier(String)
        case plus
        case minus
        case multiply
        case divide
        case modulo
        case power
        case factorial
        case percent
        case leftParen
        case rightParen
        case comma
    }

    public func evaluate(_ expression: String) throws -> Double {
        let trimmed = expression.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            throw MathEvaluationError.emptyExpression
        }
        guard trimmed.count <= 4096 else {
            throw MathEvaluationError.domainError("表达式长度超过最大限制（4096 个字符）。")
        }

        let tokens = try tokenize(trimmed)
        var parser = Parser(tokens: tokens)
        let result = try parser.parseExpression(depth: 0)
        guard parser.isAtEnd else {
            throw MathEvaluationError.unexpectedToken(parser.describeCurrentToken())
        }
        guard result.isFinite else {
            throw MathEvaluationError.nonFiniteResult
        }
        return result == 0 ? 0 : result // avoid -0.0
    }

    /// Formats a computed Double cleanly (e.g., `4.0` -> `"4"`, `3.14159265` -> `"3.14159265"`).
    public static func formatResult(_ value: Double) -> String {
        if value.isNaN || value.isInfinite {
            return String(value)
        }
        let rounded = value.rounded()
        if abs(value - rounded) < 1e-12 && abs(value) < 1e15 {
            return String(Int64(rounded))
        }
        let formatted = String(format: "%.12g", value)
        return formatted
    }

    // MARK: - Tokenizer

    private func tokenize(_ input: String) throws -> [Token] {
        var tokens: [Token] = []
        let chars = Array(input)
        var i = 0

        while i < chars.count {
            let ch = chars[i]

            if ch.isWhitespace {
                i += 1
                continue
            }

            // Number literal (supports decimals and scientific notation like 1.5e-3)
            if ch.isNumber || (ch == "." && i + 1 < chars.count && chars[i + 1].isNumber) {
                let start = i
                var hasDot = false
                while i < chars.count && (chars[i].isNumber || chars[i] == "." || chars[i] == "_") {
                    if chars[i] == "." {
                        if hasDot { break }
                        hasDot = true
                    }
                    i += 1
                }
                if i < chars.count && (chars[i] == "e" || chars[i] == "E") {
                    let expStart = i
                    i += 1
                    if i < chars.count && (chars[i] == "+" || chars[i] == "-") {
                        i += 1
                    }
                    let digitStart = i
                    while i < chars.count && chars[i].isNumber {
                        i += 1
                    }
                    if i == digitStart {
                        // Roll back: not scientific notation (e.g., `2e` -> implicit multiplication with Euler's number)
                        i = expStart
                    }
                }
                let raw = String(chars[start..<i]).replacingOccurrences(of: "_", with: "")
                guard let value = Double(raw) else {
                    throw MathEvaluationError.unexpectedToken(raw)
                }
                appendWithImplicitMultiplication(&tokens, newToken: .number(value))
                continue
            }

            // Identifier / Greek pi
            if ch.isLetter || ch == "_" || ch == "π" {
                let start = i
                i += 1
                while i < chars.count && (chars[i].isLetter || chars[i].isNumber || chars[i] == "_") {
                    i += 1
                }
                let ident = String(chars[start..<i])
                appendWithImplicitMultiplication(&tokens, newToken: .identifier(ident))
                continue
            }

            switch ch {
            case "+":
                tokens.append(.plus)
                i += 1
            case "-", "−", "–":
                tokens.append(.minus)
                i += 1
            case "*", "×", "·":
                if ch == "*" && i + 1 < chars.count && chars[i + 1] == "*" {
                    tokens.append(.power)
                    i += 2
                } else {
                    tokens.append(.multiply)
                    i += 1
                }
            case "/", "÷":
                tokens.append(.divide)
                i += 1
            case "^":
                tokens.append(.power)
                i += 1
            case "%":
                // Treat `%` as postfix percentage if followed by end, operator, comma, or `)`,
                // otherwise modulo operator.
                let nextIndex = nextNonWhitespaceIndex(in: chars, from: i + 1)
                if let nextIndex {
                    let nextChar = chars[nextIndex]
                    if nextChar.isNumber || nextChar.isLetter || nextChar == "(" || nextChar == "." || nextChar == "π" {
                        tokens.append(.modulo)
                    } else {
                        tokens.append(.percent)
                    }
                } else {
                    tokens.append(.percent)
                }
                i += 1
            case "!":
                tokens.append(.factorial)
                i += 1
            case "(", "[", "{":
                appendWithImplicitMultiplication(&tokens, newToken: .leftParen)
                i += 1
            case ")", "]", "}":
                tokens.append(.rightParen)
                i += 1
            case ",":
                tokens.append(.comma)
                i += 1
            default:
                throw MathEvaluationError.invalidCharacter(String(ch))
            }
        }
        return tokens
    }

    private func nextNonWhitespaceIndex(in chars: [Character], from start: Int) -> Int? {
        var idx = start
        while idx < chars.count {
            if !chars[idx].isWhitespace { return idx }
            idx += 1
        }
        return nil
    }

    private func appendWithImplicitMultiplication(_ tokens: inout [Token], newToken: Token) {
        if let last = tokens.last {
            switch (last, newToken) {
            case (.number, .identifier), (.number, .leftParen),
                 (.rightParen, .number), (.rightParen, .identifier), (.rightParen, .leftParen),
                 (.percent, .leftParen), (.percent, .number), (.percent, .identifier),
                 (.factorial, .leftParen), (.factorial, .number), (.factorial, .identifier):
                tokens.append(.multiply)
            default:
                break
            }
        }
        tokens.append(newToken)
    }

    // MARK: - Recursive Descent Parser

    private struct Parser {
        let tokens: [Token]
        var index: Int = 0
        private let maxDepth = 64

        var isAtEnd: Bool { index >= tokens.count }

        func peek() -> Token? {
            index < tokens.count ? tokens[index] : nil
        }

        mutating func advance() -> Token? {
            guard index < tokens.count else { return nil }
            let tok = tokens[index]
            index += 1
            return tok
        }

        func describeCurrentToken() -> String {
            guard let tok = peek() else { return "EOF" }
            switch tok {
            case .number(let n): return String(n)
            case .identifier(let s): return s
            case .plus: return "+"
            case .minus: return "-"
            case .multiply: return "*"
            case .divide: return "/"
            case .modulo: return "%"
            case .power: return "^"
            case .factorial: return "!"
            case .percent: return "%"
            case .leftParen: return "("
            case .rightParen: return ")"
            case .comma: return ","
            }
        }

        mutating func parseExpression(depth: Int) throws -> Double {
            guard depth < maxDepth else { throw MathEvaluationError.recursionDepthExceeded }
            return try parseAdditive(depth: depth + 1)
        }

        private mutating func parseAdditive(depth: Int) throws -> Double {
            var left = try parseMultiplicative(depth: depth + 1)
            while let tok = peek() {
                switch tok {
                case .plus:
                    _ = advance()
                    left += try parseMultiplicative(depth: depth + 1)
                case .minus:
                    _ = advance()
                    left -= try parseMultiplicative(depth: depth + 1)
                default:
                    return left
                }
            }
            return left
        }

        private mutating func parseMultiplicative(depth: Int) throws -> Double {
            var left = try parseUnary(depth: depth + 1)
            while let tok = peek() {
                switch tok {
                case .multiply:
                    _ = advance()
                    left *= try parseUnary(depth: depth + 1)
                case .divide:
                    _ = advance()
                    let rhs = try parseUnary(depth: depth + 1)
                    if rhs == 0 { throw MathEvaluationError.divisionByZero }
                    left /= rhs
                case .modulo:
                    _ = advance()
                    let rhs = try parseUnary(depth: depth + 1)
                    if rhs == 0 { throw MathEvaluationError.divisionByZero }
                    left = left.truncatingRemainder(dividingBy: rhs)
                default:
                    return left
                }
            }
            return left
        }

        private mutating func parseUnary(depth: Int) throws -> Double {
            guard depth < maxDepth else { throw MathEvaluationError.recursionDepthExceeded }
            if let tok = peek() {
                switch tok {
                case .plus:
                    _ = advance()
                    return try parseUnary(depth: depth + 1)
                case .minus:
                    _ = advance()
                    return -(try parseUnary(depth: depth + 1))
                default:
                    break
                }
            }
            return try parsePower(depth: depth + 1)
        }

        private mutating func parsePower(depth: Int) throws -> Double {
            let base = try parsePostfix(depth: depth + 1)
            if peek() == .power {
                _ = advance()
                // Right-associative: 2^3^2 = 2^(3^2) = 512; unary allowed in exponent: 2^-3
                let exponent = try parseUnary(depth: depth + 1)
                let val = pow(base, exponent)
                guard val.isFinite else { throw MathEvaluationError.nonFiniteResult }
                return val
            }
            return base
        }

        private mutating func parsePostfix(depth: Int) throws -> Double {
            var value = try parsePrimary(depth: depth + 1)
            while let tok = peek() {
                switch tok {
                case .factorial:
                    _ = advance()
                    value = try computeFactorial(value)
                case .percent:
                    _ = advance()
                    value /= 100.0
                default:
                    return value
                }
            }
            return value
        }

        private mutating func parsePrimary(depth: Int) throws -> Double {
            guard depth < maxDepth else { throw MathEvaluationError.recursionDepthExceeded }
            guard let tok = advance() else {
                throw MathEvaluationError.unexpectedEndOfExpression
            }

            switch tok {
            case .number(let n):
                return n

            case .leftParen:
                let inner = try parseExpression(depth: depth + 1)
                guard advance() == .rightParen else {
                    throw MathEvaluationError.mismatchedParentheses
                }
                return inner

            case .identifier(let rawName):
                let name = rawName.lowercased()
                if peek() == .leftParen {
                    _ = advance() // consume '('
                    var args: [Double] = []
                    if peek() != .rightParen {
                        while true {
                            args.append(try parseExpression(depth: depth + 1))
                            if peek() == .comma {
                                _ = advance()
                            } else {
                                break
                            }
                        }
                    }
                    guard advance() == .rightParen else {
                        throw MathEvaluationError.mismatchedParentheses
                    }
                    return try evaluateFunction(name, args: args)
                }

                // Constants
                switch name {
                case "pi", "π": return Double.pi
                case "e": return M_E
                case "tau": return Double.pi * 2.0
                case "phi": return (1.0 + sqrt(5.0)) / 2.0
                default:
                    throw MathEvaluationError.unknownIdentifier(rawName)
                }

            default:
                throw MathEvaluationError.unexpectedToken(String(describing: tok))
            }
        }

        private func computeFactorial(_ n: Double) throws -> Double {
            guard n >= 0, n <= 170, floor(n) == n else {
                throw MathEvaluationError.domainError("阶乘要求参数为不超过 170 的非负整数。")
            }
            let intN = Int(n)
            if intN <= 1 { return 1.0 }
            var acc = 1.0
            for k in 2...intN {
                acc *= Double(k)
            }
            return acc
        }

        private func evaluateFunction(_ name: String, args: [Double]) throws -> Double {
            func requireCount(_ count: Int) throws {
                guard args.count == count else {
                    throw MathEvaluationError.invalidArgumentCount(function: name, expected: "\(count)", actual: args.count)
                }
            }

            switch name {
            case "sin": try requireCount(1); return sin(args[0])
            case "cos": try requireCount(1); return cos(args[0])
            case "tan": try requireCount(1); return tan(args[0])
            case "asin":
                try requireCount(1)
                guard (-1.0...1.0).contains(args[0]) else { throw MathEvaluationError.domainError("asin 的定义域为 [-1, 1]。") }
                return asin(args[0])
            case "acos":
                try requireCount(1)
                guard (-1.0...1.0).contains(args[0]) else { throw MathEvaluationError.domainError("acos 的定义域为 [-1, 1]。") }
                return acos(args[0])
            case "atan": try requireCount(1); return atan(args[0])
            case "atan2": try requireCount(2); return atan2(args[0], args[1])
            case "sinh": try requireCount(1); return sinh(args[0])
            case "cosh": try requireCount(1); return cosh(args[0])
            case "tanh": try requireCount(1); return tanh(args[0])
            case "sqrt":
                try requireCount(1)
                guard args[0] >= 0 else { throw MathEvaluationError.domainError("sqrt 要求参数为非负数。") }
                return sqrt(args[0])
            case "cbrt": try requireCount(1); return cbrt(args[0])
            case "abs": try requireCount(1); return abs(args[0])
            case "ln":
                try requireCount(1)
                guard args[0] > 0 else { throw MathEvaluationError.domainError("ln 要求参数为正数。") }
                return log(args[0])
            case "log", "log10":
                if args.count == 1 {
                    guard args[0] > 0 else { throw MathEvaluationError.domainError("log 要求参数为正数。") }
                    return log10(args[0])
                } else if args.count == 2 && name == "log" {
                    guard args[0] > 0, args[1] > 0, args[1] != 1 else {
                        throw MathEvaluationError.domainError("log(x, base) 要求 x > 0、base > 0 且 base != 1。")
                    }
                    return log(args[0]) / log(args[1])
                } else {
                    throw MathEvaluationError.invalidArgumentCount(function: name, expected: name == "log" ? "1 或 2" : "1", actual: args.count)
                }
            case "log2":
                try requireCount(1)
                guard args[0] > 0 else { throw MathEvaluationError.domainError("log2 要求参数为正数。") }
                return log2(args[0])
            case "exp": try requireCount(1); return exp(args[0])
            case "floor": try requireCount(1); return floor(args[0])
            case "ceil": try requireCount(1); return ceil(args[0])
            case "round": try requireCount(1); return round(args[0])
            case "pow": try requireCount(2); return pow(args[0], args[1])
            case "mod":
                try requireCount(2)
                if args[1] == 0 { throw MathEvaluationError.divisionByZero }
                return args[0].truncatingRemainder(dividingBy: args[1])
            case "min":
                guard !args.isEmpty else {
                    throw MathEvaluationError.invalidArgumentCount(function: name, expected: "至少 1", actual: 0)
                }
                return args.min()!
            case "max":
                guard !args.isEmpty else {
                    throw MathEvaluationError.invalidArgumentCount(function: name, expected: "至少 1", actual: 0)
                }
                return args.max()!
            case "deg", "degrees":
                try requireCount(1); return args[0] * 180.0 / Double.pi
            case "rad", "radians":
                try requireCount(1); return args[0] * Double.pi / 180.0
            default:
                throw MathEvaluationError.unknownIdentifier(name)
            }
        }
    }
}
