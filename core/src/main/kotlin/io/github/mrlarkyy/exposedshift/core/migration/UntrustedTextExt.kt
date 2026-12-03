package io.github.mrlarkyy.exposedshift.core.migration

private const val MAX_QUOTED_CHARS = 64
private const val FIRST_PRINTABLE = 0x20
private const val LAST_PRINTABLE = 0x7E
private const val HEX_DIGITS = "0123456789abcdef"

/**
 * Renders untrusted text for an error message: at most [MAX_QUOTED_CHARS] characters, everything outside
 * printable ASCII escaped as `\uXXXX`, wrapped in double quotes, with the original length when truncated.
 */
internal fun String.quotedForMessage(): String {
    val shown = if (length > MAX_QUOTED_CHARS) MAX_QUOTED_CHARS else length
    val out = StringBuilder(shown + 32)
    out.append('"')
    for (index in 0 until shown) {
        val c = this[index]
        if (c.code in FIRST_PRINTABLE..LAST_PRINTABLE && c != '"' && c != '\\') {
            out.append(c)
        } else {
            val code = c.code
            out.append("\\u")
            out.append(HEX_DIGITS[(code shr 12) and 0xF])
            out.append(HEX_DIGITS[(code shr 8) and 0xF])
            out.append(HEX_DIGITS[(code shr 4) and 0xF])
            out.append(HEX_DIGITS[code and 0xF])
        }
    }
    out.append('"')
    if (length > shown) out.append("... (").append(length).append(" chars)")
    return out.toString()
}
