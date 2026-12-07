package io.github.mrlarkyy.exposedshift.testing

import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode

private const val MAX_NUMBER_CHARS = 64
private const val MAX_NUMBER_SCALE = 400
private const val HEX_RADIX = 16
private const val REAL_DIGITS = 15
private const val MIN_REAL_EXPONENT = -4
private const val MAX_HEX_DIGITS = 16

/**
 * Turns the text of a SQLite column default, as `PRAGMA table_info` reports it or as Exposed renders it, into a
 * [SqliteDefault]. Text that does not parse becomes [SqliteDefault.Opaque]; nothing here throws on any input, and the
 * work is linear in the length of the text.
 */
internal object SqliteDefaultText {
    private enum class Kind { STRING, NUMBER, BLOB, WORD, SYMBOL }

    private class Token(
        val kind: Kind,
        val text: String,
        val canonical: String,
        val number: BigDecimal? = null,
    ) {
        fun isSymbol(symbol: String): Boolean = kind == Kind.SYMBOL && text == symbol
    }

    private class Quoted(
        val content: String,
        val end: Int,
    )

    /** The canonical form of [text]; null, empty and `NULL` are [SqliteDefault.Absent]. */
    fun canonical(text: String?): SqliteDefault {
        val trimmed = text?.trim().orEmpty()
        if (trimmed.isEmpty()) return SqliteDefault.Absent
        val tokens = tokenize(trimmed) ?: return SqliteDefault.Opaque(trimmed)
        val inner = stripOuterParentheses(tokens)
        if (inner.isEmpty()) return SqliteDefault.Opaque(trimmed)
        return classify(inner)
    }

    /**
     * The number SQLite takes from [text] stored in a column with numeric affinity: plain decimal text with an attached
     * sign, no hex digits, outer spaces allowed; anything else stays text there, so this returns null for it.
     */
    fun numberOrNull(text: String): BigDecimal? {
        val trimmed = text.trim { it == ' ' || it == '\t' || it == '\n' || it == '\u000b' || it == '\u000c' || it == '\r' }
        if (trimmed.isEmpty() || trimmed.length > MAX_NUMBER_CHARS) return null
        if (!trimmed.all { it.isAsciiDigit() || it == '.' || it == '+' || it == '-' || it == 'e' || it == 'E' }) return null
        return trimmed.toBigDecimalOrNull()?.takeIf { it.scale() in -MAX_NUMBER_SCALE..MAX_NUMBER_SCALE }
    }

    private fun classify(tokens: List<Token>): SqliteDefault {
        signedNumber(tokens)?.let { return it }
        if (tokens.size > 1) return SqliteDefault.Expression(tokens.map { it.canonical })
        val token = tokens[0]
        return when (token.kind) {
            Kind.STRING -> SqliteDefault.Text(token.text)
            Kind.NUMBER -> numberOf(false, token)
            Kind.BLOB -> SqliteDefault.Blob(token.text)
            Kind.WORD -> word(token)
            Kind.SYMBOL -> SqliteDefault.Expression(listOf(token.canonical))
        }
    }

    private fun word(token: Token): SqliteDefault =
        when (val upper = token.canonical) {
            "NULL" -> SqliteDefault.Absent
            "TRUE" -> SqliteDefault.Number(BigDecimal.ONE, "1", "1")
            "FALSE" -> SqliteDefault.Number(BigDecimal.ZERO, "0", "0")
            "CURRENT_TIMESTAMP", "CURRENT_DATE", "CURRENT_TIME" -> SqliteDefault.Keyword(upper)
            else -> SqliteDefault.Text(token.text)
        }

    private fun signedNumber(tokens: List<Token>): SqliteDefault.Number? {
        val token = tokens.lastOrNull()?.takeIf { it.kind == Kind.NUMBER } ?: return null
        return when {
            tokens.size == 1 || (tokens.size == 2 && tokens[0].isSymbol("+")) -> numberOf(false, token)
            tokens.size == 2 && tokens[0].isSymbol("-") -> numberOf(true, token)
            else -> null
        }
    }

    private fun numberOf(
        negative: Boolean,
        token: Token,
    ): SqliteDefault.Number {
        val unsigned = token.number ?: BigDecimal.ZERO
        val value = if (negative) unsigned.negate() else unsigned
        val literal = (if (negative) "-" else "") + token.text.lowercase()
        return SqliteDefault.Number(value, sqliteText(negative, token, value), literal)
    }

    /** The text SQLite stores for the number in a text column, or null where this cannot reproduce it. */
    private fun sqliteText(
        negative: Boolean,
        token: Token,
        value: BigDecimal,
    ): String? {
        val text = token.text
        val hex = text.length > 1 && (text[1] == 'x' || text[1] == 'X')
        return when {
            hex -> hexText(negative, text, value)
            text.all { it.isAsciiDigit() } -> value.toBigIntegerExact().takeIf { it.bitLength() < Long.SIZE_BITS }?.toString()
            else -> realText(negative, value)
        }
    }

    private fun hexText(
        negative: Boolean,
        text: String,
        value: BigDecimal,
    ): String? {
        if (text.length - 2 > MAX_HEX_DIGITS) return null
        val integer = value.toBigIntegerExact()
        return integer.takeIf { it.bitLength() < Long.SIZE_BITS }?.toString()
    }

    /** SQLite renders a real with 15 significant digits and keeps a `.0`; exponent forms are left to differ. */
    private fun realText(
        negative: Boolean,
        value: BigDecimal,
    ): String? {
        val double = value.toDouble()
        if (!double.isFinite()) return null
        if (double == 0.0) return if (negative) null else "0.0"
        val rounded = BigDecimal(double).round(MathContext(REAL_DIGITS, RoundingMode.HALF_EVEN)).stripTrailingZeros()
        val exponent = rounded.precision() - rounded.scale() - 1
        if (exponent < MIN_REAL_EXPONENT || exponent >= REAL_DIGITS) return null
        val plain = rounded.toPlainString()
        return if ('.' in plain) plain else "$plain.0"
    }

    /** Removes parentheses that enclose the whole text, repeatedly, in one pass over the tokens. */
    private fun stripOuterParentheses(tokens: List<Token>): List<Token> {
        val partner = IntArray(tokens.size) { -1 }
        val open = ArrayList<Int>()
        for ((index, token) in tokens.withIndex()) {
            if (token.isSymbol("(")) {
                open.add(index)
            } else if (token.isSymbol(")") && open.isNotEmpty()) {
                partner[open.removeAt(open.size - 1)] = index
            }
        }
        var low = 0
        var high = tokens.size - 1
        while (low < high && tokens[low].isSymbol("(") && partner[low] == high) {
            low++
            high--
        }
        return tokens.subList(low, high + 1)
    }

    /** The tokens of [text], or null if a quote is not closed. */
    private fun tokenize(text: String): List<Token>? {
        val tokens = ArrayList<Token>()
        var index = 0
        while (index < text.length) {
            val c = text[index]
            when {
                c.isWhitespace() -> {
                    index++
                }

                c == '\'' || c == '"' -> {
                    val quoted = readQuoted(text, index) ?: return null
                    tokens.add(stringToken(quoted.content))
                    index = quoted.end
                }

                c.isWordStart() -> {
                    val end = wordEnd(text, index)
                    val word = text.substring(index, end)
                    if (end < text.length && text[end] == '\'' && word.equals("X", ignoreCase = true)) {
                        val quoted = readQuoted(text, end) ?: return null
                        val hex = quoted.content.lowercase()
                        tokens.add(Token(Kind.BLOB, hex, "x'$hex'"))
                        index = quoted.end
                    } else {
                        tokens.add(Token(Kind.WORD, word, word.uppercase()))
                        index = end
                    }
                }

                c.isAsciiDigit() || (c == '.' && index + 1 < text.length && text[index + 1].isAsciiDigit()) -> {
                    val end = numberEnd(text, index)
                    tokens.add(numberToken(text.substring(index, end)))
                    index = end
                }

                else -> {
                    tokens.add(Token(Kind.SYMBOL, c.toString(), c.toString()))
                    index++
                }
            }
        }
        return tokens
    }

    private fun stringToken(content: String): Token = Token(Kind.STRING, content, "'" + content.replace("'", "''") + "'")

    private fun readQuoted(
        text: String,
        start: Int,
    ): Quoted? {
        val quote = text[start]
        val out = StringBuilder()
        var index = start + 1
        while (index < text.length) {
            val c = text[index]
            if (c != quote) {
                out.append(c)
                index++
            } else if (index + 1 < text.length && text[index + 1] == quote) {
                out.append(quote)
                index += 2
            } else {
                return Quoted(out.toString(), index + 1)
            }
        }
        return null
    }

    private fun wordEnd(
        text: String,
        start: Int,
    ): Int {
        var end = start
        while (end < text.length && (text[end].isWordStart() || text[end].isAsciiDigit() || text[end] == '$')) end++
        return end
    }

    private fun numberEnd(
        text: String,
        start: Int,
    ): Int {
        var end = start
        if (text[start] == '0' && start + 1 < text.length && (text[start + 1] == 'x' || text[start + 1] == 'X')) {
            end = start + 2
            while (end < text.length && text[end].digitToIntOrNull(HEX_RADIX) != null) end++
            return end
        }
        while (end < text.length && text[end].isAsciiDigit()) end++
        if (end < text.length && text[end] == '.') {
            end++
            while (end < text.length && text[end].isAsciiDigit()) end++
        }
        if (end < text.length && (text[end] == 'e' || text[end] == 'E')) {
            var exponent = end + 1
            if (exponent < text.length && (text[exponent] == '+' || text[exponent] == '-')) exponent++
            if (exponent < text.length && text[exponent].isAsciiDigit()) {
                while (exponent < text.length && text[exponent].isAsciiDigit()) exponent++
                end = exponent
            }
        }
        return end
    }

    /** A number token, or a symbol token with the text as it is when the number is too long or too large to compare. */
    private fun numberToken(text: String): Token {
        val value = if (text.length > MAX_NUMBER_CHARS) null else parseNumber(text)
        if (value == null) return Token(Kind.SYMBOL, text, text)
        val canonical = if (value.signum() == 0) "0" else value.stripTrailingZeros().toPlainString()
        return Token(Kind.NUMBER, text, canonical, value)
    }

    private fun parseNumber(text: String): BigDecimal? {
        val value =
            if (text.length > 1 && (text[1] == 'x' || text[1] == 'X')) {
                if (text.length == 2) return null
                val digits = BigInteger(text.substring(2), HEX_RADIX)
                BigDecimal(if (text.length - 2 <= MAX_HEX_DIGITS) digits.toLong().toBigInteger() else digits)
            } else {
                text.toBigDecimalOrNull() ?: return null
            }
        return value.takeIf { it.scale() in -MAX_NUMBER_SCALE..MAX_NUMBER_SCALE }
    }

    private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'

    private fun Char.isWordStart(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this == '_'
}
