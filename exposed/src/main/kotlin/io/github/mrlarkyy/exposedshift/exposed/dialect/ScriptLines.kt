package io.github.mrlarkyy.exposedshift.exposed.dialect

/** Line numbers of a script text, where `\n`, `\r\n` and a lone `\r` each end one line. */
internal object ScriptLines {
    /** The 1-based line that holds the character at [offset] of [script]; an offset past the end counts the whole text. */
    fun lineOf(
        script: String,
        offset: Int,
    ): Int {
        var line = 1
        val end = offset.coerceIn(0, script.length)
        for (i in 0 until end) {
            val c = script[i]
            if (c == '\n' || (c == '\r' && !(i + 1 < script.length && script[i + 1] == '\n'))) line++
        }
        return line
    }
}
