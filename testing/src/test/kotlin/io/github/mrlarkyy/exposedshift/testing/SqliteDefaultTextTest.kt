package io.github.mrlarkyy.exposedshift.testing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SqliteDefaultTextTest {
    private fun same(
        first: String?,
        second: String?,
        affinity: SqliteAffinity = SqliteAffinity.NUMERIC,
    ) = SqliteDefaultText.canonical(first).matches(SqliteDefaultText.canonical(second), affinity)

    @Test
    fun `equal defaults in different spellings match`() {
        val pairs =
            listOf(
                "'x'" to "\"x\"",
                "'it''s'" to "\"it's\"",
                "0" to "0.0",
                "0" to "+0",
                "0" to "-0",
                "0" to "0e0",
                "0" to "(0)",
                "0" to "((0))",
                "1" to "TRUE",
                "1" to "true",
                "1" to "(1)",
                "0" to "FALSE",
                "1.5" to "1.50",
                "1.5" to "15e-1",
                "0x10" to "16",
                "-1" to "(-1)",
                "CURRENT_TIMESTAMP" to "current_timestamp",
                "CURRENT_TIMESTAMP" to "(CURRENT_TIMESTAMP)",
                "NULL" to "null",
                "NULL" to null,
                "" to null,
                "X'ab'" to "x'AB'",
                "(1 + 1)" to "1+1",
                "lower( 'A' )" to "LOWER('A')",
                "abc" to "'abc'",
                "( 1 )" to "1",
            )
        for ((first, second) in pairs) {
            assertTrue(same(first, second), "$first should equal $second")
            assertTrue(same(second, first), "$second should equal $first")
        }
    }

    @Test
    fun `different defaults do not match`() {
        val pairs =
            listOf(
                "'x'" to "'X'",
                "1" to "2",
                "''" to "NULL",
                "'abc'" to "'abc '",
                "(1+1)" to "2",
                "(1) + (2)" to "1 + 2 )",
                "'NULL'" to "NULL",
                "X'ab'" to "X'ac'",
                "CURRENT_DATE" to "CURRENT_TIME",
            )
        for ((first, second) in pairs) assertFalse(same(first, second), "$first should differ from $second")
    }

    @Test
    fun `outer parentheses are removed only when they enclose the whole text`() {
        assertTrue(SqliteDefaultText.canonical("(1) + (2)") is SqliteDefault.Expression)
        assertTrue(SqliteDefaultText.canonical("((1) + (2))") is SqliteDefault.Expression)
        assertEquals(SqliteDefaultText.canonical("(1) + (2)"), SqliteDefaultText.canonical("((1) + (2))"))
        assertTrue(SqliteDefaultText.canonical("((0))") is SqliteDefault.Number)
        assertEquals(SqliteDefault.Text("(a)"), SqliteDefaultText.canonical("'(a)'"))
    }

    @Test
    fun `text that cannot be parsed is opaque and never throws`() {
        assertEquals(SqliteDefault.Opaque("'abc"), SqliteDefaultText.canonical("'abc"))
        assertEquals(SqliteDefault.Opaque("X'ab"), SqliteDefaultText.canonical("X'ab"))
        assertEquals(SqliteDefault.Opaque("()"), SqliteDefaultText.canonical("()"))
        assertTrue(same("'abc", "'abc"))
        assertFalse(same("'abc", "'abd"))
        listOf("((((", "))))", "0x", "1e", "1e999999999", "9".repeat(5000), "\u0000", "'\"").forEach {
            SqliteDefaultText.canonical(it)
        }
    }

    @Test
    fun `a very long text is read in one pass`() {
        val parentheses = "(".repeat(500_000) + "1" + ")".repeat(500_000)
        assertTrue(same(parentheses, "1"))
        val text = "'" + "a".repeat(1 shl 20) + "'"
        assertTrue(same(text, text))
        assertTrue(SqliteDefaultText.canonical("1+".repeat(500_000) + "1") is SqliteDefault.Expression)
    }
}
