package io.github.mrlarkyy.exposedshift.exposed.runner

import java.sql.SQLException

private const val MAX_CHAIN = 16
private val POSITION = Regex("""Position: (\d+)""")
private val AT_LINE = Regex("""at line (\d+)""")
private val H2_STATEMENT = Regex("""SQL statement:\n(.*?) \[\d+-\d+]""", RegexOption.DOT_MATCHES_ALL)

/**
 * Finds the line of a SQL script where the statement that failed starts. A script goes to the driver as one text, so
 * the driver does not say which statement failed; the position the database reports in the message is mapped to the
 * statement that holds it. The result is `null` when the failure carries no position (SQLite, a runtime error of
 * MySQL or MariaDB, a failure that is not an SQL error).
 */
internal object SqlFailureLine {
    /** The 1-based line of the first token of the failing statement of [script], or `null`. */
    fun find(
        script: String,
        failure: Throwable,
    ): Int? {
        val offset = offsetOf(script, failure) ?: return null
        val starts = statementStarts(script)
        val start = starts.lastOrNull { it <= offset } ?: starts.firstOrNull() ?: return null
        return lineOf(script, start)
    }

    private fun offsetOf(
        script: String,
        failure: Throwable,
    ): Int? {
        for (message in messages(failure)) {
            POSITION.find(message)?.let { return (it.groupValues[1].toInt() - 1).coerceIn(0, script.length) }
            AT_LINE.find(message)?.let { return lineStart(script, it.groupValues[1].toInt()) }
            H2_STATEMENT.find(message)?.let { match ->
                val text = match.groupValues[1].trim()
                val index = if (text.isEmpty()) -1 else script.indexOf(text)
                if (index >= 0) return index
            }
        }
        return null
    }

    private fun messages(failure: Throwable): List<String> {
        val result = ArrayList<String>()
        var current: Throwable? = failure
        var depth = 0
        while (current != null && depth++ < MAX_CHAIN) {
            current.message?.let { result.add(it) }
            var next = (current as? SQLException)?.nextException
            var hops = 0
            while (next != null && hops++ < MAX_CHAIN) {
                next.message?.let { result.add(it) }
                next = next.nextException
            }
            current = current.cause?.takeIf { it !== current }
        }
        return result
    }

    private fun lineStart(
        script: String,
        line: Int,
    ): Int {
        var index = 0
        var current = 1
        while (current < line) {
            val newline = script.indexOf('\n', index)
            if (newline < 0) return script.length
            index = newline + 1
            current++
        }
        return index
    }

    private fun lineOf(
        script: String,
        offset: Int,
    ): Int {
        var line = 1
        for (i in 0 until offset.coerceAtMost(script.length)) if (script[i] == '\n') line++
        return line
    }

    /** The offsets of the first token of every statement; quotes, comments and dollar quoting hide a `;`. */
    internal fun statementStarts(script: String): List<Int> {
        val starts = ArrayList<Int>()
        var i = 0
        var atStart = true
        val n = script.length
        while (i < n) {
            val c = script[i]
            when {
                c.isWhitespace() -> {
                    i++
                }

                c == '-' && script.startsWith("--", i) -> {
                    i = script.indexOf('\n', i).let { if (it < 0) n else it + 1 }
                }

                c == '/' && script.startsWith("/*", i) -> {
                    i = script.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 }
                }

                else -> {
                    if (atStart) {
                        starts.add(i)
                        atStart = false
                    }
                    if (c == ';') atStart = true
                    i = nextAfterToken(script, i, c)
                }
            }
        }
        return starts
    }

    private fun nextAfterToken(
        script: String,
        index: Int,
        c: Char,
    ): Int =
        if (c == '\'' || c == '"' || c == '`') {
            skipQuoted(script, index, c)
        } else if (c == '$') {
            skipDollar(script, index)
        } else {
            index + 1
        }

    private fun skipQuoted(
        script: String,
        from: Int,
        quote: Char,
    ): Int {
        var i = from + 1
        while (i < script.length) {
            if (script[i] == quote) {
                if (i + 1 < script.length && script[i + 1] == quote) i += 2 else return i + 1
            } else {
                i++
            }
        }
        return script.length
    }

    private fun skipDollar(
        script: String,
        from: Int,
    ): Int {
        val end = script.indexOf('$', from + 1)
        if (end < 0) return from + 1
        val tag = script.substring(from, end + 1)
        if (tag.length > 2 && !tag.substring(1, tag.length - 1).all { it.isLetterOrDigit() || it == '_' }) return from + 1
        val close = script.indexOf(tag, end + 1)
        return if (close < 0) script.length else close + tag.length
    }
}
