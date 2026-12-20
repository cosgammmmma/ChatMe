package app.chatme.core

import java.math.BigDecimal
import java.math.MathContext

/** Pure JVM exact-decimal arithmetic expression engine for SAFE_LOCAL calculator tool. */
object LocalCalculator {
    val DECIMAL_PATTERN = Regex("-?[0-9]{1,16}(\\.[0-9]{1,12})?")
    private val UNSIGNED_DECIMAL = Regex("[0-9]{1,16}(\\.[0-9]{1,12})?")
    private const val MAX_EXPRESSION_LENGTH = 256
    private const val MAX_TOKENS = 128
    private const val MAX_DEPTH = 32
    private const val MAX_RESULT_PRECISION = 64

    data class CalculationPlan(
        val normalizedExpression: String,
        val result: String,
    )

    fun prepareBinary(a: String, op: String, b: String): CalculationPlan {
        require(DECIMAL_PATTERN.matches(a) && DECIMAL_PATTERN.matches(b)) {
            "计算器仅接受整数部分不超过 16 位、小数部分不超过 12 位的十进制字符串"
        }
        val left = a.toBigDecimal()
        val right = b.toBigDecimal()
        require(op in setOf("+", "-", "*", "/") && !(op == "/" && right.signum() == 0)) {
            "运算符无效或除数为零"
        }
        val value = when (op) {
            "+" -> left.add(right)
            "-" -> left.subtract(right)
            "*" -> left.multiply(right)
            "/" -> left.divide(right, MathContext.DECIMAL128)
            else -> error("未知计算方式")
        }
        return CalculationPlan(
            normalizedExpression = "${left.toPlainString()} $op ${right.toPlainString()}",
            result = formatDecimal(value),
        )
    }

    fun prepare(rawExpression: String): CalculationPlan {
        val trimmed = rawExpression.trim()
        require(trimmed.isNotEmpty() && trimmed.length <= MAX_EXPRESSION_LENGTH) {
            "表达式不能为空且长度不能超过 $MAX_EXPRESSION_LENGTH 个字符"
        }
        val normalizedInput = normalizeSymbols(trimmed)
        val tokens = tokenize(normalizedInput)
        require(tokens.isNotEmpty() && tokens.size <= MAX_TOKENS) {
            "表达式过长或为空"
        }
        val parser = Parser(tokens)
        val value = parser.parseExpression(depth = 0)
        require(parser.isAtEnd()) { "表达式包含多余字符或括号不匹配" }
        return CalculationPlan(
            normalizedExpression = formatTokens(tokens),
            result = formatDecimal(value),
        )
    }

    private fun normalizeSymbols(input: String): String = buildString(input.length) {
        for (ch in input) {
            append(
                when (ch) {
                    '＋' -> '+'
                    '－', '−' -> '-'
                    '×', '＊' -> '*'
                    '÷', '／' -> '/'
                    '（' -> '('
                    '）' -> ')'
                    else -> ch
                },
            )
        }
    }

    private sealed interface Token {
        data class Number(val text: String, val value: BigDecimal) : Token
        data class Op(val symbol: Char) : Token
        data object LParen : Token
        data object RParen : Token
    }

    private fun tokenize(input: String): List<Token> {
        val tokens = ArrayList<Token>()
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            when {
                ch.isWhitespace() -> i++
                ch in "+-*/" -> {
                    tokens += Token.Op(ch)
                    i++
                }
                ch == '(' -> {
                    tokens += Token.LParen
                    i++
                }
                ch == ')' -> {
                    tokens += Token.RParen
                    i++
                }
                ch in '0'..'9' -> {
                    val start = i
                    while (i < input.length && (input[i] in '0'..'9' || input[i] == '.')) i++
                    // Reject scientific notation or letters glued to a number (e.g. 1e9, 2x)
                    require(i == input.length || !(input[i].isLetter() || input[i] == '_')) {
                        "不支持科学计数法或非数字字符"
                    }
                    val literal = input.substring(start, i)
                    require(UNSIGNED_DECIMAL.matches(literal)) {
                        "计算器仅接受整数部分不超过 16 位、小数部分不超过 12 位的十进制数字"
                    }
                    tokens += Token.Number(literal, literal.toBigDecimal())
                }
                ch == '.' -> throw IllegalArgumentException("小数不能省略整数部分的 0")
                else -> throw IllegalArgumentException("表达式包含不支持的字符：$ch")
            }
            require(tokens.size <= MAX_TOKENS) { "表达式项数过多" }
        }
        return tokens
    }

    private class Parser(private val tokens: List<Token>) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos >= tokens.size

        fun parseExpression(depth: Int): BigDecimal {
            require(depth <= MAX_DEPTH) { "括号嵌套过深" }
            var left = parseTerm(depth)
            while (!isAtEnd()) {
                val op = (tokens[pos] as? Token.Op)?.symbol
                if (op != '+' && op != '-') break
                pos++
                val right = parseTerm(depth)
                left = checkedOp(left, right, op)
            }
            return left
        }

        private fun parseTerm(depth: Int): BigDecimal {
            var left = parseUnary(depth)
            while (!isAtEnd()) {
                val op = (tokens[pos] as? Token.Op)?.symbol
                if (op != '*' && op != '/') break
                pos++
                val right = parseUnary(depth)
                left = checkedOp(left, right, op)
            }
            return left
        }

        private fun parseUnary(depth: Int): BigDecimal {
            require(depth <= MAX_DEPTH) { "一元运算嵌套过深" }
            val current = tokens.getOrNull(pos)
            if (current is Token.Op && (current.symbol == '+' || current.symbol == '-')) {
                pos++
                val value = parseUnary(depth + 1)
                return if (current.symbol == '-') value.negate() else value
            }
            return parsePrimary(depth)
        }

        private fun parsePrimary(depth: Int): BigDecimal {
            val current = tokens.getOrNull(pos) ?: throw IllegalArgumentException("表达式不完整")
            return when (current) {
                is Token.Number -> {
                    pos++
                    current.value
                }
                Token.LParen -> {
                    pos++
                    val value = parseExpression(depth + 1)
                    require(tokens.getOrNull(pos) === Token.RParen) { "缺少右括号" }
                    pos++
                    value
                }
                else -> throw IllegalArgumentException("表达式语法无效")
            }
        }

        private fun checkedOp(left: BigDecimal, right: BigDecimal, op: Char): BigDecimal {
            val result = when (op) {
                '+' -> left.add(right, MathContext.DECIMAL128)
                '-' -> left.subtract(right, MathContext.DECIMAL128)
                '*' -> left.multiply(right, MathContext.DECIMAL128)
                '/' -> {
                    require(right.signum() != 0) { "除数不能为零" }
                    left.divide(right, MathContext.DECIMAL128)
                }
                else -> error("未知运算符")
            }
            require(result.precision() <= MAX_RESULT_PRECISION && result.scale() in -128..128) {
                "计算结果超出允许精度范围"
            }
            return result
        }
    }

    private fun formatTokens(tokens: List<Token>): String = buildString {
        tokens.forEachIndexed { index, token ->
            val prev = tokens.getOrNull(index - 1)
            when (token) {
                is Token.Number -> {
                    if (prev is Token.Op && !isUnaryOp(tokens, index - 1)) append(' ')
                    append(token.text)
                }
                Token.LParen -> {
                    if (prev is Token.Op && !isUnaryOp(tokens, index - 1)) append(' ')
                    append('(')
                }
                Token.RParen -> append(')')
                is Token.Op -> {
                    if (isUnaryOp(tokens, index)) {
                        if (prev is Token.Op && !isUnaryOp(tokens, index - 1)) append(' ')
                        append(token.symbol)
                    } else {
                        append(' ').append(token.symbol)
                    }
                }
            }
        }
    }

    private fun isUnaryOp(tokens: List<Token>, index: Int): Boolean {
        val tok = tokens.getOrNull(index) as? Token.Op ?: return false
        if (tok.symbol != '+' && tok.symbol != '-') return false
        val prev = tokens.getOrNull(index - 1)
        return prev == null || prev is Token.Op || prev === Token.LParen
    }

    private fun formatDecimal(value: BigDecimal): String {
        if (value.signum() == 0) return "0"
        return value.stripTrailingZeros().toPlainString()
    }
}
