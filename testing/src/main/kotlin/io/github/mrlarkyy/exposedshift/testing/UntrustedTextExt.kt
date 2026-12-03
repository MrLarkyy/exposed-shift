package io.github.mrlarkyy.exposedshift.testing

private const val MAX_RENDERED_CHARS = 300
private const val MAX_STATEMENT_CHARS = 2000
private const val ESCAPE_LENGTH = 6
private const val FIRST_PRINTABLE = 0x20
private const val LAST_PRINTABLE = 0x7E
private const val HEX_DIGITS = "0123456789abcdef"

/**
 * Renders a statement of Exposed for a report: in double quotes, only control, format and line-separator characters
 * escaped as `\uXXXX`, so that the SQL stays readable, cut to at most 2000 rendered characters and followed by
 * `...(N chars)` with the original length if cut.
 */
internal fun String.quotedStatement(): String {
    val out = StringBuilder(minOf(length, MAX_STATEMENT_CHARS) + 24)
    out.append('"')
    var rendered = 0
    var index = 0
    while (index < length) {
        val c = this[index]
        val width = if (c.isUnsafeInStatement()) ESCAPE_LENGTH else 1
        if (rendered + width > MAX_STATEMENT_CHARS) break
        if (width == 1) out.append(c) else out.appendEscaped(c)
        rendered += width
        index++
    }
    out.append('"')
    if (index < length) out.append("...(").append(length).append(" chars)")
    return out.toString()
}

private fun Char.isUnsafeInStatement(): Boolean =
    when (Character.getType(this).toByte()) {
        Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> true
        else -> false
    }

private fun StringBuilder.appendEscaped(c: Char) {
    append("\\u")
    for (shift in intArrayOf(12, 8, 4, 0)) append(HEX_DIGITS[(c.code shr shift) and 0xF])
}

/**
 * Renders untrusted text, such as a table name read from the database, for a report: in double quotes, everything
 * outside printable ASCII escaped as `\uXXXX`, cut to at most 300 rendered characters and followed by
 * `...(N chars)` with the original length if cut. Same format as the helper of the `exposed` module, which is
 * internal there.
 */
internal fun String.quotedForMessage(): String {
    val out = StringBuilder(MAX_RENDERED_CHARS + 24)
    out.append('"')
    var rendered = 0
    var index = 0
    while (index < length) {
        val c = this[index]
        val printable = c.code in FIRST_PRINTABLE..LAST_PRINTABLE && c != '"' && c != '\\'
        val width = if (printable) 1 else ESCAPE_LENGTH
        if (rendered + width > MAX_RENDERED_CHARS) break
        if (printable) {
            out.append(c)
        } else {
            out.appendEscaped(c)
        }
        rendered += width
        index++
    }
    out.append('"')
    if (index < length) out.append("...(").append(length).append(" chars)")
    return out.toString()
}
