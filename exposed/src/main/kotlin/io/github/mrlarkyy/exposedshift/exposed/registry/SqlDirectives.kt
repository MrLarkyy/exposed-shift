package io.github.mrlarkyy.exposedshift.exposed.registry

private const val DIRECTIVE_PREFIX = "shift:"
private const val NO_TRANSACTION = "no-transaction"
private const val COMMENT_MARK = "--"

/**
 * Reads the directives of a SQL migration file. A directive is a header line `-- shift:<name>`; the header is the
 * run of blank lines and `--` comment lines at the start of the file. The only known directive is
 * `no-transaction`, which makes the runner execute the file outside a transaction.
 *
 * The file text is never changed: it is executed and checksummed as read, so a directive is part of the checksum
 * only in a file that uses it. Untrusted text, so every limit below fails with an [IllegalArgumentException] that
 * names the resource and quotes at most [MAX_DIRECTIVE_LINE_CHARS] characters of the offending line.
 */
internal object SqlDirectives {
    /** Longest accepted directive line, without its line break. */
    const val MAX_DIRECTIVE_LINE_CHARS = 64

    /** A directive must start within this many characters of the file. */
    const val MAX_HEADER_CHARS = 4096

    /** A directive must be on one of this many first lines of the file. */
    const val MAX_HEADER_LINES = 32

    /**
     * Returns whether [sql] is to run inside a transaction, `false` if its header has `-- shift:no-transaction`.
     *
     * @param resource the resource path of the file, used in error messages.
     * @throws IllegalArgumentException if a `-- shift:` line is unknown, repeated, too long, too far into the header,
     *   after the header, or has no ASCII space, tab or control character after `--` (a non-ASCII space such as
     *   U+00A0 does not count, MySQL and MariaDB do not read it as ending the comment mark).
     */
    fun parse(
        sql: String,
        resource: String,
    ): Boolean {
        if (sql.indexOf(DIRECTIVE_PREFIX) < 0) return true
        var transactional = true
        var inHeader = true
        var lineNumber = 0
        var start = 0
        while (start <= sql.length) {
            val end = lineEnd(sql, start)
            val contentStart = skipWhitespace(sql, start, end)
            val comment = sql.startsWith(COMMENT_MARK, contentStart)
            if (inHeader && contentStart < end && !comment) inHeader = false
            if (comment) {
                val afterMark = contentStart + COMMENT_MARK.length
                val nameStart = skipWhitespace(sql, afterMark, end)
                if (sql.startsWith(DIRECTIVE_PREFIX, nameStart)) {
                    val line = sql.substring(start, minOf(end, start + MAX_DIRECTIVE_LINE_CHARS))
                    requireValid(nameStart > afterMark && sql[afterMark] <= ' ', resource, line) {
                        "has a directive without an ASCII space, tab or control character after \"--\", " +
                            "write \"-- $DIRECTIVE_PREFIX$NO_TRANSACTION\" because MySQL and MariaDB read \"--\" as a comment only before whitespace"
                    }
                    val name = sql.substring(nameStart + DIRECTIVE_PREFIX.length, end).trim()
                    requireValid(trimmedEnd(sql, start, end) - start <= MAX_DIRECTIVE_LINE_CHARS, resource, line) {
                        "has a directive line longer than $MAX_DIRECTIVE_LINE_CHARS characters"
                    }
                    requireValid(inHeader, resource, line) {
                        "has a directive after its first statement, directives belong in the leading comments"
                    }
                    requireValid(lineNumber < MAX_HEADER_LINES && start < MAX_HEADER_CHARS, resource, line) {
                        "has a directive beyond the first $MAX_HEADER_LINES lines or $MAX_HEADER_CHARS characters"
                    }
                    requireValid(name == NO_TRANSACTION, resource, line) {
                        "has an unknown directive, the only known one is \"-- $DIRECTIVE_PREFIX$NO_TRANSACTION\""
                    }
                    requireValid(transactional, resource, line) { "repeats the directive \"$NO_TRANSACTION\"" }
                    transactional = false
                }
            }
            start = nextLineStart(sql, end)
            lineNumber++
        }
        return transactional
    }

    private fun trimmedEnd(
        text: String,
        start: Int,
        end: Int,
    ): Int {
        var index = end
        while (index > start && text[index - 1].isWhitespace()) index--
        return index
    }

    private inline fun requireValid(
        condition: Boolean,
        resource: String,
        line: String,
        reason: () -> String,
    ) {
        require(condition) { "The SQL file ${resource.quotedForMessage()} ${reason()}: ${line.quotedForMessage()}" }
    }

    private fun lineEnd(
        text: String,
        from: Int,
    ): Int {
        var index = from
        while (index < text.length && text[index] != '\n' && text[index] != '\r') index++
        return index
    }

    private fun nextLineStart(
        text: String,
        end: Int,
    ): Int {
        if (end >= text.length) return text.length + 1
        return if (text[end] == '\r' && end + 1 < text.length && text[end + 1] == '\n') end + 2 else end + 1
    }

    private fun skipWhitespace(
        text: String,
        from: Int,
        end: Int,
    ): Int {
        var index = from
        while (index < end && text[index].isWhitespace()) index++
        return index
    }
}
