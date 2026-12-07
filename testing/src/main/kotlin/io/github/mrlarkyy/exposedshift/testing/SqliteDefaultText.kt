package io.github.mrlarkyy.exposedshift.testing

import java.math.BigDecimal
import java.math.BigInteger

private const val MAX_NUMBER_CHARS = 64
private const val MAX_NUMBER_SCALE = 400
private const val HEX_RADIX = 16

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

    /** The number [text] spells, or null if it is not a well-formed number literal with an optional sign. */
    fun numberOrNull(text: String): SqliteDefault.Number? {
        val tokens = tokenize(text.trim()) ?: return null
        return signedNumber(tokens)
    }

    private fun classify(tokens: List<Token>): SqliteDefault {
        signedNumber(tokens)?.let { return it }
        if (tokens.size > 1) return SqliteDefault.Expression(tokens.map { it.canonical })
        val token = tokens[0]
        return when (token.kind) {
            Kind.STRING -> SqliteDefault.Text(token.text)
            Kind.NUMBER -> SqliteDefault.Number(token.number ?: BigDecimal.ZERO, token.text)
            Kind.BLOB -> SqliteDefault.Blob(token.text)
            Kind.WORD -> word(token)
            Kind.SYMBOL -> SqliteDefault.Expression(listOf(token.canonical))
        }
    }

    private fun word(token: Token): SqliteDefault =
        when (val upper = token.canonical) {
            "NULL" -> SqliteDefault.Absent
            "TRUE" -> SqliteDefault.Number(BigDecimal.ONE, "1")
            "FALSE" -> SqliteDefault.Number(BigDecimal.ZERO, "0")
            "CURRENT_TIMESTAMP", "CURRENT_DATE", "CURRENT_TIME" -> SqliteDefault.Keyword(upper)
            else -> SqliteDefault.Text(token.text)
        }

    private fun signedNumber(tokens: List<Token>): SqliteDefault.Number? {
        val number = tokens.lastOrNull()?.takeIf { it.kind == Kind.NUMBER }?.number ?: return null
        return when {
            tokens.size == 1 -> SqliteDefault.Number(number, tokens[0].text)
            tokens.size == 2 && tokens[0].isSymbol("+") -> SqliteDefault.Number(number, "+" + tokens[1].text)
            tokens.size == 2 && tokens[0].isSymbol("-") -> SqliteDefault.Number(number.negate(), "-" + tokens[1].text)
            else -> null
        }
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
                BigDecimal(BigInteger(text.substring(2), HEX_RADIX))
            } else {
                text.toBigDecimalOrNull() ?: return null
            }
        return value.takeIf { it.scale() in -MAX_NUMBER_SCALE..MAX_NUMBER_SCALE }
    }

    private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'

    private fun Char.isWordStart(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this == '_'
}
