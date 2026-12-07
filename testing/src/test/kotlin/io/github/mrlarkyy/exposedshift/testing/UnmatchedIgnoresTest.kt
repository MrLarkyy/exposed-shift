package io.github.mrlarkyy.exposedshift.testing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UnmatchedIgnoresTest {
    private val declared = mapOf("items" to setOf("id", "qty"), "users" to setOf("id"))
    private val liveTables = setOf("items", "users", "leftover", "schema_history")
    private val liveColumns = mapOf("items" to setOf("id", "qty", "extra"), "users" to setOf("id"))

    private fun find(
        tables: Set<String> = emptySet(),
        columns: Set<Pair<String, String>> = emptySet(),
        types: Set<Pair<String, String>> = emptySet(),
    ): List<String> {
        val config =
            SchemaDriftConfig(
                historyTable = "schema_history",
                lockTable = "schema_history_lock",
                ignoredTables = tables + "schema_history",
                ignoredTableEntries = tables,
                ignoredColumns = columns,
                ignoredColumnTypes = types,
            )
        return UnmatchedIgnores.find(config, declared, liveTables, liveColumns)
    }

    @Test
    fun `a table matches when declared or live`() {
        assertEquals(emptyList(), find(tables = setOf("items", "leftover")))
        assertEquals(listOf("ignoreTables \"gone\""), find(tables = setOf("items", "gone")))
    }

    @Test
    fun `a column matches when declared or live`() {
        assertEquals(emptyList(), find(columns = setOf("items" to "qty", "items" to "extra")))
        assertEquals(listOf("ignoreColumns \"items.gone\""), find(columns = setOf("items" to "gone")))
        assertEquals(listOf("ignoreColumns \"gone.qty\""), find(columns = setOf("gone" to "qty")))
    }

    @Test
    fun `a column type matches only a declared column`() {
        assertEquals(emptyList(), find(types = setOf("items" to "qty")))
        assertEquals(
            listOf("ignoreColumnTypes \"items.extra\"", "ignoreColumnTypes \"gone.qty\""),
            find(types = setOf("items" to "extra", "gone" to "qty")),
        )
    }

    @Test
    fun `the history table is never reported`() {
        assertEquals(emptyList(), find())
    }

    @Test
    fun `entries come in option order`() {
        val found = find(tables = setOf("t"), columns = setOf("a" to "b"), types = setOf("c" to "d"))
        assertEquals(listOf("ignoreTables \"t\"", "ignoreColumns \"a.b\"", "ignoreColumnTypes \"c.d\""), found)
    }

    @Test
    fun `the message lists at most 20 entries`() {
        val entries = (1..25).map { "ignoreTables \"t$it\"" }
        val message = UnmatchedIgnores.message(entries)
        assertTrue(message.startsWith("SchemaDrift options match nothing, so they hide nothing; correct or remove them: "), message)
        assertTrue(message.contains("\"t20\""), message)
        assertTrue(!message.contains("\"t21\""), message)
        assertTrue(message.endsWith(", ... and 5 more"), message)
        assertTrue(!UnmatchedIgnores.message(entries.take(20)).contains("more"))
    }

    @Test
    fun `hostile entry text is escaped`() {
        val found = find(tables = setOf("a\"b\nc"))
        val entry = found.single().removePrefix("ignoreTables ")
        assertTrue(entry.startsWith("\"") && entry.endsWith("\""), entry)
        assertTrue(entry.substring(1, entry.length - 1).none { it == '"' || it == '\n' }, entry)
    }
}
