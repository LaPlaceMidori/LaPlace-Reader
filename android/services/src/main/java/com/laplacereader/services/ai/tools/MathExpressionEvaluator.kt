package com.laplacereader.services.ai.tools

import java.util.Locale
import kotlin.math.E
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.cosh
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.math.tanh

sealed class MathEvaluationError(message: String) : Exception(message) {
    data object EmptyExpression : MathEvaluationError("数学表达式不能为空。")
    class InvalidCharacter(val ch: String) : MathEvaluationError("表达式包含无效字符：“$ch”。")
    class UnexpectedToken(val token: String) : MathEvaluationError("意外的符号：“$token”。")
    data object UnexpectedEndOfExpression : MathEvaluationError("表达式意外结束。")
    data object MismatchedParentheses : MathEvaluationError("括号不匹配。")
    class UnknownIdentifier(val name: String) : MathEvaluationError("未知的标识符或函数：“$name”。")
    class InvalidArgumentCount(val functionName: String, val expected: String, val actual: Int) :
        MathEvaluationError("函数“$functionName”需要 $expected 个参数，实际传入 $actual 个。")
    data object DivisionByZero : MathEvaluationError("除数不能为零。")
    class DomainError(val detail: String) : MathEvaluationError("数学定义域错误：$detail")
    data object RecursionDepthExceeded : MathEvaluationError("表达式嵌套深度超出限制。")
    data object NonFiniteResult : MathEvaluationError("计算结果不是有限数值（NaN 或无穷大）。")
}

/**
 * Safe, pure-Kotlin recursive-descent scientific mathematical expression evaluator.
 * Zero JS eval, bounded recursion depth, supports standard arithmetic, parentheses, unary signs,
 * percentages, exponentiation (`^`, `**`), factorials (`!`), implicit multiplication, constants
 * (`pi`, `π`, `e`, `tau`, `phi`), and scientific functions (`sin`, `cos`, `tan`, `asin`, `acos`,
 * `atan`, `atan2`, `sinh`, `cosh`, `tanh`, `sqrt`, `cbrt`, `abs`, `ln`, `log`, `log10`, `log2`,
 * `exp`, `floor`, `ceil`, `round`, `pow`, `min`, `max`, `mod`, `deg`/`degrees`, `rad`/`radians`).
 */
class MathExpressionEvaluator {

    private sealed class Token {
        data class Number(val value: Double) : Token()
        data class Identifier(val name: String) : Token()
        data object Plus : Token()
        data object Minus : Token()
        data object Multiply : Token()
        data object Divide : Token()
        data object Modulo : Token()
        data object Power : Token()
        data object Factorial : Token()
        data object Percent : Token()
        data object LeftParen : Token()
        data object RightParen : Token()
        data object Comma : Token()
    }

    fun evaluate(expression: String): Double {
        val trimmed = expression.trim()
        if (trimmed.isEmpty()) throw MathEvaluationError.EmptyExpression
        if (trimmed.length > 4096) {
            throw MathEvaluationError.DomainError("表达式长度超过最大限制（4096 个字符）。")
        }

        val tokens = tokenize(trimmed)
        val parser = Parser(tokens)
        val result = parser.parseExpression(depth = 0)
        if (!parser.isAtEnd) {
            throw MathEvaluationError.UnexpectedToken(parser.describeCurrentToken())
        }
        if (!result.isFinite()) {
            throw MathEvaluationError.NonFiniteResult
        }
        return if (result == 0.0) 0.0 else result // normalize -0.0
    }

    private fun tokenize(input: String): List<Token> {
        val tokens = mutableListOf<Token>()
        val len = input.length
        var i = 0

        while (i < len) {
            val ch = input[i]
            if (ch.isWhitespace()) {
                i++
                continue
            }

            // Number literal (supports decimals, underscores, and scientific notation like 1.5e-3)
            if (ch.isDigit() || (ch == '.' && i + 1 < len && input[i + 1].isDigit())) {
                val start = i
                var hasDot = false
                while (i < len && (input[i].isDigit() || input[i] == '.' || input[i] == '_')) {
                    if (input[i] == '.') {
                        if (hasDot) break
                        hasDot = true
                    }
                    i++
                }
                if (i < len && (input[i] == 'e' || input[i] == 'E')) {
                    val expStart = i
                    i++
                    if (i < len && (input[i] == '+' || input[i] == '-')) {
                        i++
                    }
                    val digitStart = i
                    while (i < len && input[i].isDigit()) {
                        i++
                    }
                    if (i == digitStart) {
                        // Roll back: e.g. `2e` -> implicit multiplication with Euler's number
                        i = expStart
                    }
                }
                val raw = input.substring(start, i).replace("_", "")
                val value = raw.toDoubleOrNull() ?: throw MathEvaluationError.UnexpectedToken(raw)
                appendWithImplicitMultiplication(tokens, Token.Number(value))
                continue
            }

            // Identifier / Greek pi
            if (ch.isLetter() || ch == '_' || ch == 'π') {
                val start = i
                i++
                while (i < len && (input[i].isLetterOrDigit() || input[i] == '_')) {
                    i++
                }
                val ident = input.substring(start, i)
                appendWithImplicitMultiplication(tokens, Token.Identifier(ident))
                continue
            }

            when (ch) {
                '+' -> {
                    tokens.add(Token.Plus)
                    i++
                }
                '-', '−', '–' -> {
                    tokens.add(Token.Minus)
                    i++
                }
                '*', '×', '·' -> {
                    if (ch == '*' && i + 1 < len && input[i + 1] == '*') {
                        tokens.add(Token.Power)
                        i += 2
                    } else {
                        tokens.add(Token.Multiply)
                        i++
                    }
                }
                '/', '÷' -> {
                    tokens.add(Token.Divide)
                    i++
                }
                '^' -> {
                    tokens.add(Token.Power)
                    i++
                }
                '%' -> {
                    val nextIdx = nextNonWhitespaceIndex(input, i + 1)
                    if (nextIdx != null) {
                        val nextChar = input[nextIdx]
                        if (nextChar.isDigit() || nextChar.isLetter() || nextChar == '(' || nextChar == '.' || nextChar == 'π') {
                            tokens.add(Token.Modulo)
                        } else {
                            tokens.add(Token.Percent)
                        }
                    } else {
                        tokens.add(Token.Percent)
                    }
                    i++
                }
                '!' -> {
                    tokens.add(Token.Factorial)
                    i++
                }
                '(', '[', '{' -> {
                    appendWithImplicitMultiplication(tokens, Token.LeftParen)
                    i++
                }
                ')', ']', '}' -> {
                    tokens.add(Token.RightParen)
                    i++
                }
                ',' -> {
                    tokens.add(Token.Comma)
                    i++
                }
                else -> throw MathEvaluationError.InvalidCharacter(ch.toString())
            }
        }
        return tokens
    }

    private fun nextNonWhitespaceIndex(input: String, start: Int): Int? {
        var idx = start
        while (idx < input.length) {
            if (!input[idx].isWhitespace()) return idx
            idx++
        }
        return null
    }

    private fun appendWithImplicitMultiplication(tokens: MutableList<Token>, newToken: Token) {
        val last = tokens.lastOrNull()
        val needsMultiply = when {
            last is Token.Number && (newToken is Token.Identifier || newToken is Token.LeftParen) -> true
            last is Token.RightParen && (newToken is Token.Number || newToken is Token.Identifier || newToken is Token.LeftParen) -> true
            last is Token.Percent && (newToken is Token.Number || newToken is Token.Identifier || newToken is Token.LeftParen) -> true
            last is Token.Factorial && (newToken is Token.Number || newToken is Token.Identifier || newToken is Token.LeftParen) -> true
            else -> false
        }
        if (needsMultiply) {
            tokens.add(Token.Multiply)
        }
        tokens.add(newToken)
    }

    private class Parser(private val tokens: List<Token>) {
        private var index = 0
        private val maxDepth = 64

        val isAtEnd: Boolean get() = index >= tokens.size

        private fun peek(): Token? = if (index < tokens.size) tokens[index] else null

        private fun advance(): Token? {
            if (index >= tokens.size) return null
            return tokens[index++]
        }

        fun describeCurrentToken(): String = when (val tok = peek()) {
            null -> "EOF"
            is Token.Number -> tok.value.toString()
            is Token.Identifier -> tok.name
            Token.Plus -> "+"
            Token.Minus -> "-"
            Token.Multiply -> "*"
            Token.Divide -> "/"
            Token.Modulo -> "%"
            Token.Power -> "^"
            Token.Factorial -> "!"
            Token.Percent -> "%"
            Token.LeftParen -> "("
            Token.RightParen -> ")"
            Token.Comma -> ","
        }

        fun parseExpression(depth: Int): Double {
            if (depth >= maxDepth) throw MathEvaluationError.RecursionDepthExceeded
            return parseAdditive(depth + 1)
        }

        private fun parseAdditive(depth: Int): Double {
            var left = parseMultiplicative(depth + 1)
            while (true) {
                when (peek()) {
                    Token.Plus -> {
                        advance()
                        left += parseMultiplicative(depth + 1)
                    }
                    Token.Minus -> {
                        advance()
                        left -= parseMultiplicative(depth + 1)
                    }
                    else -> return left
                }
            }
        }

        private fun parseMultiplicative(depth: Int): Double {
            var left = parseUnary(depth + 1)
            while (true) {
                when (peek()) {
                    Token.Multiply -> {
                        advance()
                        left *= parseUnary(depth + 1)
                    }
                    Token.Divide -> {
                        advance()
                        val rhs = parseUnary(depth + 1)
                        if (rhs == 0.0) throw MathEvaluationError.DivisionByZero
                        left /= rhs
                    }
                    Token.Modulo -> {
                        advance()
                        val rhs = parseUnary(depth + 1)
                        if (rhs == 0.0) throw MathEvaluationError.DivisionByZero
                        left %= rhs
                    }
                    else -> return left
                }
            }
        }

        private fun parseUnary(depth: Int): Double {
            if (depth >= maxDepth) throw MathEvaluationError.RecursionDepthExceeded
            return when (peek()) {
                Token.Plus -> {
                    advance()
                    parseUnary(depth + 1)
                }
                Token.Minus -> {
                    advance()
                    -parseUnary(depth + 1)
                }
                else -> parsePower(depth + 1)
            }
        }

        private fun parsePower(depth: Int): Double {
            val base = parsePostfix(depth + 1)
            if (peek() == Token.Power) {
                advance()
                val exponent = parseUnary(depth + 1)
                val value = base.pow(exponent)
                if (!value.isFinite()) throw MathEvaluationError.NonFiniteResult
                return value
            }
            return base
        }

        private fun parsePostfix(depth: Int): Double {
            var value = parsePrimary(depth + 1)
            while (true) {
                when (peek()) {
                    Token.Factorial -> {
                        advance()
                        value = computeFactorial(value)
                    }
                    Token.Percent -> {
                        advance()
                        value /= 100.0
                    }
                    else -> return value
                }
            }
        }

        private fun parsePrimary(depth: Int): Double {
            if (depth >= maxDepth) throw MathEvaluationError.RecursionDepthExceeded
            val tok = advance() ?: throw MathEvaluationError.UnexpectedEndOfExpression

            return when (tok) {
                is Token.Number -> tok.value
                Token.LeftParen -> {
                    val inner = parseExpression(depth + 1)
                    if (advance() != Token.RightParen) {
                        throw MathEvaluationError.MismatchedParentheses
                    }
                    inner
                }
                is Token.Identifier -> {
                    val lower = tok.name.lowercase(Locale.ROOT)
                    if (peek() == Token.LeftParen) {
                        advance()
                        val args = mutableListOf<Double>()
                        if (peek() != Token.RightParen) {
                            while (true) {
                                args.add(parseExpression(depth + 1))
                                if (peek() == Token.Comma) {
                                    advance()
                                } else {
                                    break
                                }
                            }
                        }
                        if (advance() != Token.RightParen) {
                            throw MathEvaluationError.MismatchedParentheses
                        }
                        evaluateFunction(lower, args)
                    } else {
                        when (lower) {
                            "pi", "π" -> PI
                            "e" -> E
                            "tau" -> PI * 2.0
                            "phi" -> (1.0 + sqrt(5.0)) / 2.0
                            else -> throw MathEvaluationError.UnknownIdentifier(tok.name)
                        }
                    }
                }
                else -> throw MathEvaluationError.UnexpectedToken(tok.toString())
            }
        }

        private fun computeFactorial(n: Double): Double {
            if (n < 0.0 || n > 170.0 || floor(n) != n) {
                throw MathEvaluationError.DomainError("阶乘要求参数为不超过 170 的非负整数。")
            }
            val intN = n.toInt()
            if (intN <= 1) return 1.0
            var acc = 1.0
            for (k in 2..intN) {
                acc *= k.toDouble()
            }
            return acc
        }

        private fun evaluateFunction(name: String, args: List<Double>): Double {
            fun requireCount(count: Int) {
                if (args.size != count) {
                    throw MathEvaluationError.InvalidArgumentCount(name, count.toString(), args.size)
                }
            }

            return when (name) {
                "sin" -> { requireCount(1); sin(args[0]) }
                "cos" -> { requireCount(1); cos(args[0]) }
                "tan" -> { requireCount(1); tan(args[0]) }
                "asin" -> {
                    requireCount(1)
                    if (args[0] < -1.0 || args[0] > 1.0) throw MathEvaluationError.DomainError("asin 的定义域为 [-1, 1]。")
                    asin(args[0])
                }
                "acos" -> {
                    requireCount(1)
                    if (args[0] < -1.0 || args[0] > 1.0) throw MathEvaluationError.DomainError("acos 的定义域为 [-1, 1]。")
                    acos(args[0])
                }
                "atan" -> { requireCount(1); atan(args[0]) }
                "atan2" -> { requireCount(2); atan2(args[0], args[1]) }
                "sinh" -> { requireCount(1); sinh(args[0]) }
                "cosh" -> { requireCount(1); cosh(args[0]) }
                "tanh" -> { requireCount(1); tanh(args[0]) }
                "sqrt" -> {
                    requireCount(1)
                    if (args[0] < 0.0) throw MathEvaluationError.DomainError("sqrt 要求参数为非负数。")
                    sqrt(args[0])
                }
                "cbrt" -> { requireCount(1); cbrt(args[0]) }
                "abs" -> { requireCount(1); abs(args[0]) }
                "ln" -> {
                    requireCount(1)
                    if (args[0] <= 0.0) throw MathEvaluationError.DomainError("ln 要求参数为正数。")
                    ln(args[0])
                }
                "log", "log10" -> {
                    if (args.size == 1) {
                        if (args[0] <= 0.0) throw MathEvaluationError.DomainError("log 要求参数为正数。")
                        log10(args[0])
                    } else if (args.size == 2 && name == "log") {
                        if (args[0] <= 0.0 || args[1] <= 0.0 || args[1] == 1.0) {
                            throw MathEvaluationError.DomainError("log(x, base) 要求 x > 0、base > 0 且 base != 1。")
                        }
                        ln(args[0]) / ln(args[1])
                    } else {
                        throw MathEvaluationError.InvalidArgumentCount(
                            name,
                            if (name == "log") "1 或 2" else "1",
                            args.size
                        )
                    }
                }
                "log2" -> {
                    requireCount(1)
                    if (args[0] <= 0.0) throw MathEvaluationError.DomainError("log2 要求参数为正数。")
                    log2(args[0])
                }
                "exp" -> { requireCount(1); exp(args[0]) }
                "floor" -> { requireCount(1); floor(args[0]) }
                "ceil" -> { requireCount(1); ceil(args[0]) }
                "round" -> { requireCount(1); round(args[0]) }
                "pow" -> { requireCount(2); args[0].pow(args[1]) }
                "mod" -> {
                    requireCount(2)
                    if (args[1] == 0.0) throw MathEvaluationError.DivisionByZero
                    args[0] % args[1]
                }
                "min" -> {
                    if (args.isEmpty()) throw MathEvaluationError.InvalidArgumentCount(name, "至少 1", 0)
                    args.min()
                }
                "max" -> {
                    if (args.isEmpty()) throw MathEvaluationError.InvalidArgumentCount(name, "至少 1", 0)
                    args.max()
                }
                "deg", "degrees" -> { requireCount(1); args[0] * 180.0 / PI }
                "rad", "radians" -> { requireCount(1); args[0] * PI / 180.0 }
                else -> throw MathEvaluationError.UnknownIdentifier(name)
            }
        }
    }

    companion object {
        /**
         * Formats a computed Double cleanly (e.g., `4.0` -> `"4"`, `3.14159265` -> `"3.14159265"`).
         */
        fun formatResult(value: Double): String {
            if (value.isNaN() || value.isInfinite()) return value.toString()
            val rounded = round(value)
            if (abs(value - rounded) < 1e-12 && abs(value) < 1e15) {
                return rounded.toLong().toString()
            }
            val raw = String.format(Locale.US, "%.12g", value)
            return if (raw.contains('.') && !raw.contains('e') && !raw.contains('E')) {
                raw.trimEnd('0').trimEnd('.')
            } else {
                raw
            }
        }
    }
}
