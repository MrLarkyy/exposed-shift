package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.exposed.dialect.FailingStatement
import io.github.mrlarkyy.exposedshift.exposed.dialect.MysqlStatementSplitter
import io.github.mrlarkyy.exposedshift.exposed.dialect.ScriptLines
import io.github.mrlarkyy.exposedshift.exposed.dialect.ScriptSyntaxException
import java.sql.SQLException

private const val MAX_CHAIN = 16

// The PostgreSQL driver prints the label of the position in the language of the JVM ("Position", "Pozice", ...), so only
// the shape of the line is matched: an indented label, a colon and the number.
private val POSITION = Regex("""(?m)^[ \t]+\p{L}+: (\d+)[ \t]*$""")
private val QUOTED = Regex(""""([^"\n]+)"""")
private val NEAR_AT_LINE = Regex("""near '(.+?)' at line (\d+)""", RegexOption.DOT_MATCHES_ALL)
private val H2_STATEMENT = Regex("""SQL statement:\n(.*?) \[\d+-\d+]""", RegexOption.DOT_MATCHES_ALL)

/**
 * Finds the line of a SQL script where the statement that failed starts. A script goes to the driver as one text, so
 * the driver does not say which statement failed; the position the database reports in the message is mapped to the
 * statement that holds it. The result is `null` when the failure carries no position (SQLite, a runtime error of
 * MySQL or MariaDB, a failure that is not an SQL error) or when the position cannot be mapped to one statement.
 */
internal object SqlFailureLine {
    /** The 1-based line of the first token of the failing statement of [script], or `null`. */
    fun find(
        script: String,
        failure: Throwable,
    ): Int? {
        failingStatement(failure)?.let { marker ->
            if (marker.offset in script.indices) return lineOf(script, marker.offset)
        }
        val nearStart = messages(failure).firstNotNullOfOrNull { message -> NEAR_AT_LINE.find(message)?.let { nearStart(script, it) } }
        if (nearStart != null) return lineOf(script, nearStart)
        val offset = offsetOf(script, failure) ?: return null
        val starts = statementStarts(script)
        val start = starts.lastOrNull { it <= offset } ?: starts.firstOrNull() ?: return null
        return lineOf(script, start)
    }

    // A dialect that runs a script statement by statement says which one failed, which is exact.
    private fun failingStatement(failure: Throwable): FailingStatement? {
        var current: Throwable? = failure
        var depth = 0
        while (current != null && depth++ < MAX_CHAIN) {
            for (suppressed in current.suppressed) if (suppressed is FailingStatement) return suppressed
            current = current.cause?.takeIf { it !== current }
        }
        return null
    }

    private fun offsetOf(
        script: String,
        failure: Throwable,
    ): Int? {
        for (message in messages(failure)) {
            POSITION.find(message)?.let { match -> positionOffset(script, message, match.groupValues[1].toInt())?.let { return it } }
            H2_STATEMENT.find(message)?.let { match ->
                val text = match.groupValues[1].trim()
                val index = if (text.isEmpty()) -1 else script.indexOf(text)
                if (index >= 0 && script.indexOf(text, index + 1) < 0) return index
            }
        }
        return null
    }

    /**
     * The PostgreSQL driver splits a script into statements and reports the position inside the failing one, but with
     * `preferQueryMode=simple` it is a position in the whole script. For a script of several statements the position
     * is therefore read both ways and trusted only when the name the server quotes ("at or near ...") stands where it
     * points, in one statement only.
     */
    private fun positionOffset(
        script: String,
        message: String,
        position: Int,
    ): Int? {
        val at = (position - 1).coerceIn(0, script.length)
        val starts = statementStarts(script)
        if (starts.size <= 1) return at
        val token = QUOTED.find(message.substringBefore('\n'))?.groupValues?.get(1) ?: return null
        val candidates = HashSet<Int>()
        if (script.startsWith(token, at)) starts.lastOrNull { it <= at }?.let { candidates.add(it) }
        for (i in starts.indices) {
            val end = if (i + 1 < starts.size) starts[i + 1] else script.length
            val gap = starts[i] - (script.lastIndexOf(';', starts[i] - 1) + 1)
            var found = script.indexOf(token, starts[i])
            while (found in 0 until end) {
                if (at - (found - starts[i]) in 0..gap) candidates.add(starts[i])
                found = script.indexOf(token, found + 1)
            }
        }
        return candidates.singleOrNull()
    }

    /**
     * MySQL and MariaDB count the line from the start of the failing statement, not of the script, so the start of the
     * statement is what is looked for: the only one of a script of one statement, otherwise the one that holds the text
     * the server quotes, when that text occurs once in the script.
     */
    private fun nearStart(
        script: String,
        match: MatchResult,
    ): Int? {
        val statements =
            try {
                MysqlStatementSplitter.scan(script)
            } catch (_: ScriptSyntaxException) {
                return null
            }
        if (statements.size <= 1) return statements.firstOrNull()?.start
        val text = match.groupValues[1]
        val first = script.indexOf(text)
        if (first < 0 || script.indexOf(text, first + 1) >= 0) return null
        return statements.lastOrNull { it.start <= first }?.start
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

    private fun lineOf(
        script: String,
        offset: Int,
    ): Int = ScriptLines.lineOf(script, offset)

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
