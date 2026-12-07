package io.github.mrlarkyy.exposedshift.testing

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SqliteDefaultMatchTest {
    private fun matches(
        first: String,
        second: String,
        affinity: SqliteAffinity,
    ) = SqliteDefaultText.canonical(first).matches(SqliteDefaultText.canonical(second), affinity)

    @Test
    fun `a number text equals the number in a numeric column`() {
        for (affinity in listOf(SqliteAffinity.INTEGER, SqliteAffinity.REAL, SqliteAffinity.NUMERIC)) {
            assertTrue(matches("'0'", "0", affinity), "$affinity")
            assertTrue(matches("0", "'0.0'", affinity), "$affinity")
            assertFalse(matches("'0'", "1", affinity), "$affinity")
            assertFalse(matches("'abc'", "0", affinity), "$affinity")
        }
    }

    @Test
    fun `a number text differs from the number in a blob column`() {
        assertFalse(matches("'0'", "0", SqliteAffinity.BLOB))
    }

    @Test
    fun `a number equals text with the same literal in a text column`() {
        assertTrue(matches("1", "'1'", SqliteAffinity.TEXT))
        assertFalse(matches("1", "'1.0'", SqliteAffinity.TEXT))
        assertFalse(matches("1", "'2'", SqliteAffinity.TEXT))
    }
}
