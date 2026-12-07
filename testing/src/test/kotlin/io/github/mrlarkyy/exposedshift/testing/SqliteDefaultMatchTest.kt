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

    @Test
    fun `a number equals the text SQLite stores for it in a text column`() {
        val same =
            listOf("1.50" to "1.5", "0x10" to "16", "+1" to "1", "1e2" to "100.0", "007" to "7", "-0x10" to "-16", "0.5" to "0.5")
        for ((number, text) in same) {
            assertTrue(matches(number, "'$text'", SqliteAffinity.TEXT), "$number should equal '$text'")
            assertTrue(matches("'$text'", number, SqliteAffinity.TEXT), "'$text' should equal $number")
        }
        val different =
            listOf("1.50" to "1.50", "0x10" to "0x10", "+1" to "+1", "1e2" to "1e2", "1e2" to "100", "1.5" to "1.50", "1e20" to "1e20")
        for ((number, text) in different) {
            assertFalse(matches(number, "'$text'", SqliteAffinity.TEXT), "$number should differ from '$text'")
        }
    }

    @Test
    fun `a number that cannot be rendered like SQLite differs from every text`() {
        for (number in listOf("1e300", "1e-9", "9223372036854775808", "0x1FFFFFFFFFFFFFFFF")) {
            assertFalse(matches(number, "'$number'", SqliteAffinity.TEXT), number)
        }
    }

    @Test
    fun `two numbers compare by the stored text in a text column`() {
        for ((first, second) in listOf("1" to "1.0", "0" to "0.0", "1e2" to "100")) {
            assertFalse(matches(first, second, SqliteAffinity.TEXT), "$first vs $second")
            assertTrue(matches(first, second, SqliteAffinity.INTEGER), "$first vs $second")
        }
        assertTrue(matches("1.50", "1.5", SqliteAffinity.TEXT))
        assertTrue(matches("0x10", "16", SqliteAffinity.TEXT))
        assertTrue(matches("1e300", "1E300", SqliteAffinity.TEXT))
        assertFalse(matches("1e300", "2e300", SqliteAffinity.TEXT))
        assertFalse(matches("1e300", "1", SqliteAffinity.TEXT))
    }

    @Test
    fun `a hex literal wraps to a signed 64 bit value`() {
        assertTrue(matches("0xFFFFFFFFFFFFFFFF", "-1", SqliteAffinity.INTEGER))
        assertTrue(matches("0xFFFFFFFFFFFFFFFF", "-1", SqliteAffinity.TEXT))
        assertTrue(matches("-0xFFFFFFFFFFFFFFFF", "1", SqliteAffinity.INTEGER))
        assertFalse(matches("0xFFFFFFFFFFFFFFFF", "18446744073709551615", SqliteAffinity.INTEGER))
    }

    @Test
    fun `a vertical tab around text is space in a numeric column`() {
        assertTrue(matches("'\u000b16'", "16", SqliteAffinity.INTEGER))
        assertTrue(matches("'16\u000b'", "16", SqliteAffinity.NUMERIC))
    }

    @Test
    fun `numeric columns take only plain decimal text`() {
        for (affinity in listOf(SqliteAffinity.INTEGER, SqliteAffinity.REAL, SqliteAffinity.NUMERIC)) {
            assertTrue(matches("' 16 '", "16", affinity), "$affinity")
            assertTrue(matches("'-1'", "-1", affinity), "$affinity")
            assertTrue(matches("'+1.5e1'", "15", affinity), "$affinity")
            assertFalse(matches("'0x10'", "16", affinity), "$affinity")
            assertFalse(matches("'- 1'", "-1", affinity), "$affinity")
            assertFalse(matches("'1_0'", "10", affinity), "$affinity")
        }
    }

    @Test
    fun `an ANY column converts nothing`() {
        assertFalse(matches("'0'", "0", SqliteAffinity.ANY))
        assertFalse(matches("1", "'1'", SqliteAffinity.ANY))
        assertTrue(matches("0", "0.0", SqliteAffinity.ANY))
        assertTrue(matches("'a'", "\"a\"", SqliteAffinity.ANY))
    }
}
