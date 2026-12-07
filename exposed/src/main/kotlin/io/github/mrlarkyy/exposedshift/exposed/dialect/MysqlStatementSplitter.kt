package io.github.mrlarkyy.exposedshift.exposed.dialect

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
private val DELIMITER_COMMAND = Regex("""^delimiter\b""", RegexOption.IGNORE_CASE)
private const val ROUTINE_PREFIX_CHARS = 240

/**
 * Splits a MySQL or MariaDB script into the statements the driver runs one by one, so the connection needs no
 * `allowMultiQueries`. A `;` ends a statement unless it stands in a string, a quoted name or a comment; `/*! ... */`
 * and `/*M! ... */` executable comments belong to the statement. A string escape is a backslash or a doubled quote
 * (a connection in the `NO_BACKSLASH_ESCAPES` mode would read a backslash differently).
 *
 * A script that creates a stored program (procedure, function, trigger, event or MariaDB package), alters an event
 * or is a MariaDB compound statement (a `BEGIN NOT ATOMIC` block, `IF`, `CASE` or a loop, labelled or not) is not
 * split: the body holds `;` the splitter cannot tell from the end of a statement, so it goes to the database as
 * one text. A script that holds only that one statement needs nothing more; one with other statements as well needs
 * `allowMultiQueries`, or the stored program in a file of its own. The mysql client command `DELIMITER` is not SQL
 * and is refused.
 */
internal object MysqlStatementSplitter {
    /**
     * The statements of [script] in order, or `null` when the script has to be sent as one text.
     *
     * @throws IllegalArgumentException when the script uses the `DELIMITER` command.
     */
    fun split(script: String): List<ScriptStatement>? {
        val statements = scan(script)
        for (statement in statements) {
            require(!DELIMITER_COMMAND.containsMatchIn(statement.text)) {
                "The DELIMITER command is a command of the mysql client, not SQL, so a migration cannot use it; " +
                    "put the procedure, function, trigger or event in a file of its own"
            }
        }
        return statements.takeUnless { list -> list.any { isCompound(it.text) } }
    }

    /** The pieces of [script] between semicolons, without a check of what they hold; a stored program breaks into several. */
    fun scan(script: String): List<ScriptStatement> {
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
        return statements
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
    ) = ScriptStatement(start, script.substring(start, end).trimEnd())

    // mysqldump writes a routine as /*!50003 CREATE*/ /*!50020 DEFINER=... */ /*!50003 PROCEDURE ...
    private fun isCompound(text: String): Boolean =
        COMPOUND.containsMatchIn(text.take(ROUTINE_PREFIX_CHARS).replace(EXECUTABLE_COMMENT_EDGE, " ").trimStart())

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
