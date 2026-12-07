package io.github.mrlarkyy.exposedshift.exposed.registry

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SqlDirectivesTest {
    private val resource = "db/x/V1__x.sql"

    private fun transactional(sql: String) = SqlDirectives.parse(sql, resource)

    private fun rejected(sql: String): String = assertFailsWith<IllegalArgumentException> { transactional(sql) }.message.orEmpty()

    @Test
    fun `a file without a directive is transactional`() {
        assertTrue(transactional(""))
        assertTrue(transactional("CREATE TABLE t (id INT);\n"))
        assertTrue(transactional("-- plain comment\nSELECT 1;\n"))
    }

    @Test
    fun `accepts the directive on the first line`() {
        assertFalse(transactional("-- shift:no-transaction\nSELECT 1;\n"))
        assertFalse(transactional("-- shift:no-transaction"))
    }

    @Test
    fun `accepts the directive after comments and blank lines`() {
        assertFalse(transactional("\n-- about this file\n\n   -- shift:no-transaction\nSELECT 1;\n"))
    }

    @Test
    fun `tolerates CRLF, CR, trailing spaces and extra whitespace`() {
        assertFalse(transactional("-- shift:no-transaction   \r\nSELECT 1;\r\n"))
        assertFalse(transactional("-- note\r-- shift:no-transaction\rSELECT 1;\r"))
        assertFalse(transactional("--\tshift:no-transaction\nSELECT 1;\n"))
        assertFalse(transactional("--   shift:  no-transaction\t\nSELECT 1;\n"))
    }

    @Test
    fun `rejects a directive without whitespace after the comment mark with a hint`() {
        val message = rejected("--shift:no-transaction\nSELECT 1;\n")
        assertTrue("without an ASCII space, tab or control character after \"--\"" in message, message)
        assertTrue("\"-- shift:no-transaction\"" in message, message)
        assertTrue("--shift:no-transaction" in message, message)
        assertTrue("without an ASCII space" in rejected("--shift:\nSELECT 1;\n"))
    }

    @Test
    fun `rejects a directive after a non-ASCII space following the comment mark`() {
        for (space in listOf(" ", " ", "　")) {
            assertTrue(
                "without an ASCII space" in rejected("--${space}shift:no-transaction\nSELECT 1;\n"),
                "U+%04X".format(space[0].code),
            )
        }
    }

    @Test
    fun `ignores the text shift in a statement`() {
        assertTrue(transactional("SELECT 'shift:x';\n"))
        assertTrue(transactional("SELECT 1; -- shift:no-transaction\n"))
        assertTrue(transactional("-- see shift:docs\nSELECT 1;\n"))
    }

    @Test
    fun `rejects an unknown directive naming the resource and the line`() {
        val message = rejected("-- shift:no-tx\nSELECT 1;\n")
        assertTrue("\"db/x/V1__x.sql\"" in message, message)
        assertTrue("unknown directive" in message, message)
        assertTrue("\"-- shift:no-tx\"" in message, message)
    }

    @Test
    fun `rejects a repeated directive`() {
        assertTrue("repeats" in rejected("-- shift:no-transaction\n-- shift:no-transaction\nSELECT 1;\n"))
    }

    @Test
    fun `rejects a directive line over the limit and quotes at most the limit`() {
        val line = "-- shift:no-transaction" + " ".repeat(10) + "x".repeat(100)
        val message = rejected("$line\nSELECT 1;\n")
        assertTrue("longer than ${SqlDirectives.MAX_DIRECTIVE_LINE_CHARS} characters" in message, message)
        assertFalse("x".repeat(SqlDirectives.MAX_DIRECTIVE_LINE_CHARS) in message, message)
    }

    @Test
    fun `accepts a directive line of exactly the limit with trailing spaces`() {
        val line = "-- shift:no-transaction"
        assertFalse(transactional(line + " ".repeat(SqlDirectives.MAX_DIRECTIVE_LINE_CHARS - line.length + 20) + "\nSELECT 1;\n"))
    }

    @Test
    fun `rejects a directive beyond the header lines`() {
        val atLimit = "-- c\n".repeat(SqlDirectives.MAX_HEADER_LINES - 1) + "-- shift:no-transaction\nSELECT 1;\n"
        assertFalse(transactional(atLimit))
        val past = "-- c\n".repeat(SqlDirectives.MAX_HEADER_LINES) + "-- shift:no-transaction\nSELECT 1;\n"
        assertTrue("beyond the first" in rejected(past))
    }

    @Test
    fun `rejects a directive beyond the header characters`() {
        val filler = "-- " + "c".repeat(SqlDirectives.MAX_HEADER_CHARS) + "\n"
        assertTrue("beyond the first" in rejected(filler + "-- shift:no-transaction\nSELECT 1;\n"))
    }

    @Test
    fun `rejects a directive after a statement`() {
        assertTrue("after its first statement" in rejected("SELECT 1;\n-- shift:no-transaction\n"))
    }

    @Test
    fun `rejects a directive after a block comment`() {
        assertTrue("after its first statement" in rejected("/* c */\n-- shift:no-transaction\nSELECT 1;\n"))
    }

    @Test
    fun `escapes control characters in the name`() {
        val message = rejected("-- shift:no-tx\u0001\u001b[31m\nSELECT 1;\n")
        assertTrue("\\u0001" in message, message)
        assertFalse('\u0001' in message || '\u001b' in message, message)
    }

    @Test
    fun `the limits are the documented ones`() {
        assertEquals(64, SqlDirectives.MAX_DIRECTIVE_LINE_CHARS)
        assertEquals(4096, SqlDirectives.MAX_HEADER_CHARS)
        assertEquals(32, SqlDirectives.MAX_HEADER_LINES)
    }
}
