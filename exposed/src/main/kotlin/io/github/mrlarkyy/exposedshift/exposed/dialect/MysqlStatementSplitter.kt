package io.github.mrlarkyy.exposedshift.exposed.dialect

import io.github.mrlarkyy.exposedshift.exposed.registry.quotedForMessage

private const val NAME = """(?:`[^`]*`|'[^']*'|"[^"]*"|[^\s@`'"]+)"""
private const val DEFINER = """definer\s*=\s*$NAME(?:@$NAME)?\s+"""

private const val BLOCK_LABEL = """(?:[a-z_][\w$]*\s*:\s*)"""

// A statement whose body holds `;` the splitter cannot tell from the end of a statement: a stored program or a
// MariaDB compound statement (a block, a loop, IF or CASE), which may carry a label.
private val COMPOUND =
    Regex(
        """^(?:create\s+(?:or\s+replace\s+)?(?:$DEFINER)?(?:aggregate\s+)?(?:procedure|function|trigger|event|package)\b""" +
            """|alter\s+(?:$DEFINER)?event\b|$BLOCK_LABEL?(?:begin\s+not\s+atomic|loop|while|repeat|for)\b|if\b|case\b)""",
        RegexOption.IGNORE_CASE,
    )
private val EXECUTABLE_COMMENT_EDGE = Regex("""/\*M?!\d*|\*/""")
private const val DELIMITER_WORD = "DELIMITER"
private const val FORBIDDEN_DELIMITER_CHARS = "\\'\"`"
private val FORBIDDEN_DELIMITER_PARTS = listOf("#", "--", "/*")
private const val ROUTINE_PREFIX_CHARS = 240

/**
 * Splits a MySQL or MariaDB script into the statements the driver runs one by one, so the connection needs no
 * `allowMultiQueries`. A `;` ends a statement unless it stands in a string, a quoted name or a comment; `/*! ... */`
 * and `/*M! ... */` executable comments belong to the statement. A string escape is a backslash or a doubled quote
 * (a connection in the `NO_BACKSLASH_ESCAPES` mode would read a backslash differently).
 *
 * A script that uses the mysql client command `DELIMITER` is split exactly at the active delimiter, which is what
 * makes a stored program body with its own `;` one statement. The command must stand between two statements, as the
 * first token of a line (case does not matter); the rest of the line is the delimiter, 1 to [MAX_DELIMITER_CHARS]
 * characters without letters, digits, blanks, quotes, backslash or comment openers, and `DELIMITER ;` restores the
 * default (a lone `/` or `-` is refused). The command line ends at a line feed and belongs to no statement; the word
 * at any other statement start, or glued to its argument, is refused, as is a lone carriage return in the line. In
 * such a script a string, quoted name or comment that is never
 * closed, and more than [MAX_SCRIPT_STATEMENTS] pieces (statements and commands), are a [ScriptSyntaxException].
 *
 * Without the command, a script that creates a stored program (procedure, function, trigger, event or MariaDB
 * package), alters an event or is a MariaDB compound statement (a `BEGIN NOT ATOMIC` block, `IF`, `CASE` or a loop,
 * labelled or not) is not split: the body holds `;` the splitter cannot tell from the end of a statement, so it goes
 * to the database as one text. A script that holds only that one statement needs nothing more; one with other statements
 * as well needs `allowMultiQueries`, or the `DELIMITER` command, or the stored program in a file of its own.
 */
internal object MysqlStatementSplitter {
    /** The longest delimiter the mysql client accepts (its buffer holds 16 bytes with the terminator). */
    const val MAX_DELIMITER_CHARS = 15

    /** The most pieces (statements and `DELIMITER` commands) a script that uses the command may have. */
    const val MAX_SCRIPT_STATEMENTS = 100_000

    /**
     * The statements of [script] in order, or `null` when the script has to be sent as one text; a script that uses
     * `DELIMITER` is always split.
     *
     * @throws ScriptSyntaxException when the script uses `DELIMITER` and is malformed.
     */
    fun split(script: String): List<ScriptStatement>? {
        val scan = Scan(script).run()
        if (scan.usedDelimiter) return scan.statements
        return scan.statements.takeUnless { list -> list.any { isCompound(it.text) } }
    }

    /**
     * The pieces of [script] between delimiters, without a check of what they hold; a stored program without
     * `DELIMITER` breaks into several.
     *
     * @throws ScriptSyntaxException when the script uses `DELIMITER` and is malformed.
     */
    fun scan(script: String): List<ScriptStatement> = Scan(script).run().statements

    private class Scan(
        private val script: String,
    ) {
        val statements = ArrayList<ScriptStatement>()
        var usedDelimiter = false
        private val n = script.length
        private var delimiter = ";"
        private var pieces = 0
        private var overLimitAt = -1
        private var openAt = -1
        private var openWhat = ""

        fun run(): Scan {
            var start = -1
            var i = 0
            while (i < n) {
                val c = script[i]
                when {
                    c.isWhitespace() -> {
                        i++
                    }

                    start < 0 && c in "dD" && isDirective(i) -> {
                        i = directive(i)
                    }

                    atDelimiter(i, c) -> {
                        if (start >= 0) addStatement(start, i)
                        start = -1
                        i += delimiter.length
                    }

                    isLineComment(script, i) -> {
                        i = script.indexOf('\n', i).let { if (it < 0) n else it + 1 }
                    }

                    script.startsWith("/*", i) -> {
                        val executable = script.startsWith("/*!", i) || script.startsWith("/*M!", i)
                        if (start < 0 && executable) start = i
                        i = if (executable) executableCommentEnd(i) else plainCommentEnd(i)
                    }

                    else -> {
                        if (start < 0) start = i
                        i = if (c == '\'' || c == '"' || c == '`') quoted(i, c) else i + 1
                    }
                }
            }
            if (start >= 0) addStatement(start, n)
            if (usedDelimiter && openAt >= 0) fail(openAt, "this $openWhat is never closed")
            return this
        }

        private fun atDelimiter(
            index: Int,
            c: Char,
        ): Boolean = if (delimiter.length == 1) c == delimiter[0] else script.regionMatches(index, delimiter, 0, delimiter.length)

        private fun quoted(
            from: Int,
            quote: Char,
        ): Int {
            val end = skipQuoted(script, from, quote)
            if (end >= 0) return end
            markOpen(from, if (quote == '`') "quoted name" else "string")
            return n
        }

        // A plain comment ends at the first `*/`, whatever it holds, as on the server.
        private fun plainCommentEnd(from: Int): Int {
            val close = script.indexOf("*/", from + 2)
            if (close >= 0) return close + 2
            markOpen(from, "comment")
            return n
        }

        // The server reads the text of an executable comment as SQL, so a `*/` in a string does not end it.
        private fun executableCommentEnd(from: Int): Int {
            var j = from + 2
            while (j < n) {
                val c = script[j]
                when {
                    c == '*' && j + 1 < n && script[j + 1] == '/' -> {
                        return j + 2
                    }

                    c == '\'' || c == '"' || c == '`' -> {
                        j = quoted(j, c)
                    }

                    else -> {
                        j++
                    }
                }
            }
            if (openAt < from) markOpen(from, "comment")
            return n
        }

        private fun markOpen(
            index: Int,
            what: String,
        ) {
            openAt = index
            openWhat = what
        }

        private fun addStatement(
            start: Int,
            end: Int,
        ) {
            statements.add(ScriptStatement(start, script.substring(start, end).trimEnd()))
            countPiece(start)
        }

        private fun countPiece(offset: Int) {
            if (++pieces > MAX_SCRIPT_STATEMENTS && overLimitAt < 0) overLimitAt = offset
            if (usedDelimiter && overLimitAt >= 0) {
                fail(overLimitAt, "the script has more than $MAX_SCRIPT_STATEMENTS statements and DELIMITER commands")
            }
        }

        // No SQL statement starts with this word, so at a statement start it is the command or a refused misuse.
        private fun isDirective(index: Int): Boolean {
            if (!script.regionMatches(index, DELIMITER_WORD, 0, DELIMITER_WORD.length, ignoreCase = true)) return false
            val after = index + DELIMITER_WORD.length
            return after >= n || !(script[after].isLetterOrDigit() || script[after] == '_' || script[after] == '$')
        }

        private fun startsLine(index: Int): Boolean {
            var j = index - 1
            while (j >= 0 && script[j] != '\n' && script[j] != '\r') {
                if (!script[j].isWhitespace()) return false
                j--
            }
            return true
        }

        private fun directive(index: Int): Int {
            if (!startsLine(index)) fail(index, "DELIMITER must be the first word of its line, after the end of a statement")
            var end = index + DELIMITER_WORD.length
            if (end < n && !script[end].isWhitespace()) fail(index, "DELIMITER needs a blank and then the delimiter, as in DELIMITER //")
            while (end < n && script[end] != '\n') end++
            val argument = script.substring(index + DELIMITER_WORD.length, end).trim()
            problemWith(argument)?.let { fail(index, it) }
            delimiter = argument
            usedDelimiter = true
            countPiece(index)
            return end
        }

        private fun problemWith(argument: String): String? {
            val shown = argument.quotedForMessage()
            return when {
                argument.isEmpty() -> "DELIMITER needs the delimiter after it, for example DELIMITER //"
                '\r' in argument -> "the command line holds a lone carriage return; end lines with LF or CRLF"
                argument.any { it.isWhitespace() || it.isISOControl() } -> "the delimiter $shown holds a blank; it is one word"
                argument == "/" || argument == "-" -> "the delimiter $shown would cut every comment"
                argument.length > MAX_DELIMITER_CHARS -> "the delimiter $shown is longer than $MAX_DELIMITER_CHARS characters"
                argument.any { it.isLetterOrDigit() } -> "the delimiter $shown holds a letter or a digit"
                argument.any { it in FORBIDDEN_DELIMITER_CHARS } -> "the delimiter $shown holds a quote or a backslash"
                FORBIDDEN_DELIMITER_PARTS.any { it in argument } -> "the delimiter $shown holds the start of a comment"
                else -> null
            }
        }

        private fun fail(
            offset: Int,
            detail: String,
        ): Nothing = throw ScriptSyntaxException(ScriptLines.lineOf(script, offset), detail)
    }

    private fun isLineComment(
        script: String,
        index: Int,
    ): Boolean =
        script[index] == '#' ||
            (script.startsWith("--", index) && (index + 2 >= script.length || script[index + 2].isWhitespace()))

    // mysqldump writes a routine as /*!50003 CREATE*/ /*!50020 DEFINER=... */ /*!50003 PROCEDURE ...
    private fun isCompound(text: String): Boolean =
        COMPOUND.containsMatchIn(text.take(ROUTINE_PREFIX_CHARS).replace(EXECUTABLE_COMMENT_EDGE, " ").trimStart())

    // The index after the closing quote, or -1 when the quote is never closed.
    private fun skipQuoted(
        script: String,
        from: Int,
        quote: Char,
    ): Int {
        var i = from + 1
        while (i < script.length) {
            val c = script[i]
            if (c == '\\' && quote != '`') {
                i += 2
            } else if (c == quote) {
                if (i + 1 < script.length && script[i + 1] == quote) i += 2 else return i + 1
            } else {
                i++
            }
        }
        return -1
    }
}
