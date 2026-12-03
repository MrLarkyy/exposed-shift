package io.github.mrlarkyy.exposedshift.core.migration

private const val MAX_RENDERED_CHARS = 20
private const val ESCAPE_LENGTH = 6
private const val FIRST_PRINTABLE = 0x20
private const val LAST_PRINTABLE = 0x7E
private const val HEX_DIGITS = "0123456789abcdef"

/**
 * Renders untrusted text for an error message: wrapped in double quotes, everything outside printable ASCII
 * escaped as `\uXXXX`, and cut so that the rendered text between the quotes has at most [maxChars]
 * characters (20 by default). An escape sequence is never split. A cut text is followed by `...(N chars)` with its
 * original length.
 */
internal fun String.quotedForMessage(maxChars: Int = MAX_RENDERED_CHARS): String {
    val out = StringBuilder(maxChars + 24)
    out.append('"')
    var rendered = 0
    var index = 0
    while (index < length) {
        val c = this[index]
        val printable = c.code in FIRST_PRINTABLE..LAST_PRINTABLE && c != '"' && c != '\\'
        val width = if (printable) 1 else ESCAPE_LENGTH
        if (rendered + width > maxChars) break
        if (printable) {
            out.append(c)
        } else {
            val code = c.code
            out.append("\\u")
            out.append(HEX_DIGITS[(code shr 12) and 0xF])
            out.append(HEX_DIGITS[(code shr 8) and 0xF])
            out.append(HEX_DIGITS[(code shr 4) and 0xF])
            out.append(HEX_DIGITS[code and 0xF])
        }
        rendered += width
        index++
    }
    out.append('"')
    if (index < length) out.append("...(").append(length).append(" chars)")
    return out.toString()
}
