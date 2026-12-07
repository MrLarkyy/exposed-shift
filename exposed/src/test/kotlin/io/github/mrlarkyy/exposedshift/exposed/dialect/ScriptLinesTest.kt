package io.github.mrlarkyy.exposedshift.exposed.dialect

import kotlin.test.Test
import kotlin.test.assertEquals

class ScriptLinesTest {
    @Test
    fun `LF, CRLF and a lone CR each end one line`() {
        for (eol in listOf("\n", "\r\n", "\r")) {
            val script = "a${eol}b${eol}c"
            assertEquals(1, ScriptLines.lineOf(script, 0))
            assertEquals(2, ScriptLines.lineOf(script, script.indexOf('b')))
            assertEquals(3, ScriptLines.lineOf(script, script.indexOf('c')))
        }
    }

    @Test
    fun `a mixed script and an empty line count each break once`() {
        val script = "a\r\n\r\nb\n\rc\r"
        assertEquals(3, ScriptLines.lineOf(script, script.indexOf('b')))
        assertEquals(5, ScriptLines.lineOf(script, script.indexOf('c')))
        assertEquals(6, ScriptLines.lineOf(script, script.length))
    }

    @Test
    fun `an offset past the end or before the start is clamped`() {
        assertEquals(2, ScriptLines.lineOf("a\nb", 100))
        assertEquals(1, ScriptLines.lineOf("a\nb", -3))
    }
}
