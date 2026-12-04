package io.github.mrlarkyy.exposedshift.exposed.history

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class SchemaHistoryTableOptionsTest {
    private val options = "CHARACTER SET utf8mb4 COLLATE utf8mb4_bin"

    @Test
    fun `appends the options to the first statement only`() {
        val result = withTableOptions(listOf("CREATE TABLE IF NOT EXISTS t (a INT)", "CREATE INDEX i ON t (a)"), options)
        assertEquals(
            listOf("CREATE TABLE IF NOT EXISTS t (a INT) $options", "CREATE INDEX i ON t (a)"),
            result,
        )
    }

    @Test
    fun `accepts a single statement`() {
        assertEquals(listOf("CREATE TABLE t (a INT) $options"), withTableOptions(listOf("CREATE TABLE t (a INT)"), options))
    }

    @Test
    fun `refuses an empty list`() {
        assertFailsWith<IllegalStateException> { withTableOptions(emptyList(), options) }
    }

    @Test
    fun `refuses a first statement that is not a CREATE TABLE`() {
        assertFailsWith<IllegalStateException> { withTableOptions(listOf("ALTER TABLE t ADD a INT"), options) }
    }

    @Test
    fun `refuses a CREATE TABLE that does not end with a parenthesis`() {
        assertFailsWith<IllegalStateException> { withTableOptions(listOf("CREATE TABLE t (a INT) ENGINE = x"), options) }
    }

    @Test
    fun `the refusal does not contain the SQL text`() {
        val sql = "CREATE TABLE secret_table_name (a INT) ENGINE = x"
        val message = assertFailsWith<IllegalStateException> { withTableOptions(listOf(sql), options) }.message.orEmpty()
        assertFalse(message.contains("secret_table_name"))
    }
}
