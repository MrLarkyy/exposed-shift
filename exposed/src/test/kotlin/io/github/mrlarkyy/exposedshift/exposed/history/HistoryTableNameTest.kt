package io.github.mrlarkyy.exposedshift.exposed.history

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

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

    @Test
    fun `an unqualified name has no schema`() {
        val name = HistoryTableName.of("schema_history")
        assertNull(name.schema)
        assertEquals("schema_history", name.table)
        assertEquals("schema_history", name.value)
        assertNull(HistoryTableName.DEFAULT.schema)
        assertEquals("schema_history", HistoryTableName.DEFAULT.table)
    }

    @Test
    fun `accepts qualified names`() {
        val name = HistoryTableName.of("audit.schema_history")
        assertEquals("audit", name.schema)
        assertEquals("schema_history", name.table)
        assertEquals("audit.schema_history", name.value)
        assertEquals("_a", HistoryTableName.of("_a.b").schema)
        HistoryTableName.of("s".repeat(63) + ".t")
        HistoryTableName.of("s".repeat(63) + "." + "t".repeat(48))
    }

    @Test
    fun `equality is by full text`() {
        assertEquals(HistoryTableName.of("a.b"), HistoryTableName.of("a.b"))
        assertEquals(HistoryTableName.of("a.b").hashCode(), HistoryTableName.of("a.b").hashCode())
        assertNotEquals(HistoryTableName.of("a.b"), HistoryTableName.of("b"))
    }

    @Test
    fun `rejects invalid qualified names without echoing them`() {
        val invalid =
            listOf(
                "s".repeat(64) + ".t",
                "s." + "t".repeat(49),
                ".tbl",
                "sch.",
                "abc.def.ghi",
                "abc..def",
                "\"abc\".def",
                "`abc`.def",
                "Abc.def",
                "abc .def",
                "ab;xy.def",
                "1abc.def",
                "abc.def;",
                "abc.1def",
                Char(0xE4).toString() + "bcd.def",
            )
        for (name in invalid) {
            val e = assertFailsWith<IllegalArgumentException> { HistoryTableName.of(name) }
            val message = e.message.orEmpty()
            assertFalse(message.contains(name), message)
            assertFalse(message.contains("def") || message.contains("abc"), message)
        }
    }

    @Test
    fun `qualified errors name the part`() {
        assertEquals("Invalid history table name: the name has more than one dot", failure("a.b.c"))
        assertEquals("Invalid history table name: the schema part is empty", failure(".b"))
        assertEquals("Invalid history table name: the table part is empty", failure("a."))
        assertEquals(
            "Invalid history table name: the character at position 1 of the table part is not allowed, " +
                "use lower-case letters, digits and underscores, not starting with a digit",
            failure("a.b-"),
        )
    }

    private fun failure(text: String): String? = assertFailsWith<IllegalArgumentException> { HistoryTableName.of(text) }.message
}
