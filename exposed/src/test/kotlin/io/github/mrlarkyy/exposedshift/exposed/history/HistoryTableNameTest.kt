package io.github.mrlarkyy.exposedshift.exposed.history

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class HistoryTableNameTest {
    @Test
    fun `default is schema_history`() {
        assertEquals("schema_history", HistoryTableName.DEFAULT.value)
    }

    @Test
    fun `accepts 1 and 48 characters`() {
        HistoryTableName.of("a")
        HistoryTableName.of("_")
        HistoryTableName.of("a".repeat(48))
        HistoryTableName.of("my_history_2")
    }

    @Test
    fun `rejects invalid names without echoing them`() {
        val invalid =
            listOf(
                "",
                "a".repeat(49),
                "Upper",
                "1abc",
                "a.b",
                "a-b",
                "a b",
                "a\"b",
                "a`b",
                "caf" + Char(0xE9),
            )
        for (name in invalid) {
            val e = assertFailsWith<IllegalArgumentException> { HistoryTableName.of(name) }
            val message = e.message.orEmpty()
            if (name.length in 2..10) assertFalse(message.contains(name), message)
        }
        val e = assertFailsWith<IllegalArgumentException> { HistoryTableName.of("ab-c") }
        assertEquals(
            "Invalid history table name: the character at position 2 is not allowed, " +
                "use lower-case letters, digits and underscores, not starting with a digit",
            e.message,
        )
    }
}
