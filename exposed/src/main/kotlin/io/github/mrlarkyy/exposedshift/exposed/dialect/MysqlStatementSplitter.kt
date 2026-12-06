package io.github.mrlarkyy.exposedshift.exposed.dialect

private val ROUTINE =
    Regex(
        """^create\s+(or\s+replace\s+)?(definer\s*=\s*\S+\s+)?(aggregate\s+)?(procedure|function|trigger|event)\b""",
        RegexOption.IGNORE_CASE,
    )
private val EXECUTABLE_COMMENT_EDGE = Regex("""/\*M?!\d*|\*/""")
private val DELIMITER_COMMAND = Regex("""^delimiter\b""", RegexOption.IGNORE_CASE)
private const val ROUTINE_PREFIX_CHARS = 240

/**
 * Splits a MySQL or MariaDB script into the statements the driver runs one by one, so the connection needs no
 * `allowMultiQueries`. A `;` ends a statement unless it stands in a string, a quoted name or a comment; `/*! ... */`
 * and `/*M! ... */` executable comments belong to the statement. A string escape is a backslash or a doubled quote
 * (a connection in the `NO_BACKSLASH_ESCAPES` mode would read a backslash differently).
 *
 * A script that creates a stored program (procedure, function, trigger or event) is not split: its body holds `;`
 * the splitter cannot tell from the end of a statement, so it goes to the database as one text, which needs
 * `allowMultiQueries` as before. The mysql client command `DELIMITER` is not SQL and is refused.
 */
internal object MysqlStatementSplitter {
    /** The statements of [script] in order, or `null` when the script has to be sent as one text. */
    fun split(script: String): List<ScriptStatement>? {
        val statements = ArrayList<ScriptStatement>()
        var start = -1
        var i = 0
        val n = script.length
        while (i < n) {
            val c = script[i]
            when {
                c.isWhitespace() -> {
                    i++
                }

                isLineComment(script, i) -> {
                    i = script.indexOf('\n', i).let { if (it < 0) n else it + 1 }
                }

                script.startsWith("/*", i) -> {
                    if (start < 0 && (script.startsWith("/*!", i) || script.startsWith("/*M!", i))) start = i
                    i = script.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 }
                }

                c == ';' -> {
                    if (start >= 0) statements.add(statementOf(script, start, i))
                    start = -1
                    i++
                }

                else -> {
                    if (start < 0) start = i
                    i = if (c == '\'' || c == '"' || c == '`') skipQuoted(script, i, c) else i + 1
                }
            }
        }
        if (start >= 0) statements.add(statementOf(script, start, n))
        return statements.takeUnless { list -> list.any { isRoutine(it.text) } }
    }

    private fun isLineComment(
        script: String,
        index: Int,
    ): Boolean =
        script[index] == '#' ||
            (script.startsWith("--", index) && (index + 2 >= script.length || script[index + 2].isWhitespace()))

    private fun statementOf(
        script: String,
        start: Int,
        end: Int,
    ): ScriptStatement {
        val text = script.substring(start, end).trimEnd()
        require(!DELIMITER_COMMAND.containsMatchIn(text)) {
            "The DELIMITER command is a command of the mysql client, not SQL, so a migration cannot use it; " +
                "put the procedure, function, trigger or event in a file of its own"
        }
        return ScriptStatement(start, text)
    }

    // mysqldump writes a routine as /*!50003 CREATE*/ /*!50020 DEFINER=... */ /*!50003 PROCEDURE ...
    private fun isRoutine(text: String): Boolean =
        ROUTINE.containsMatchIn(text.take(ROUTINE_PREFIX_CHARS).replace(EXECUTABLE_COMMENT_EDGE, " ").trimStart())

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
        return script.length
    }
}
