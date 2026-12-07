package io.github.mrlarkyy.exposedshift.exposed.lock

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class MysqlLockNameTest {
    @Test
    fun `a short plain name is readable`() {
        assertEquals("exposed_shift.app.schema_history", lockName("app", "schema_history"))
    }

    @Test
    fun `a qualified name pointing at the current database gives the name of the unqualified name`() {
        val qualified = HistoryTableName.of("app.schema_history")
        assertEquals(
            lockName("app", HistoryTableName.DEFAULT.table),
            lockName(checkNotNull(qualified.schema), qualified.table),
        )
        assertEquals("exposed_shift.app.schema_history", lockName(checkNotNull(qualified.schema), qualified.table))
        val other = HistoryTableName.of("audit.schema_history")
        assertNotEquals(lockName("app", "schema_history"), lockName(checkNotNull(other.schema), other.table))
    }

    @Test
    fun `a hashed name is pinned`() {
        assertEquals("exposed_shift#fe0ba69f67651ea18d2967925b8e28ec", lockName("caf${0xE9.toChar()}", "schema_history"))
    }

    @Test
    fun `a name of exactly 64 characters stays readable`() {
        val table = "t".repeat(64 - "exposed_shift.app.".length)
        val name = lockName("app", table)
        assertEquals(64, name.length)
        assertEquals("exposed_shift.app.$table", name)
    }

    @Test
    fun `a name of 65 characters is hashed`() {
        val name = lockName("app", "t".repeat(64 - "exposed_shift.app.".length + 1))
        assertTrue(name.startsWith("exposed_shift#"))
        assertEquals(46, name.length)
    }

    @Test
    fun `a long database and table give a hashed name within the limit`() {
        val name = lockName("d".repeat(64), "h".repeat(48))
        assertTrue(name.startsWith("exposed_shift#"))
        assertTrue(name.length <= 64)
    }

    @Test
    fun `the longest history table in the longest database stays within the limit`() {
        val name = lockName("d".repeat(64), "t".repeat(48))
        assertTrue(name.length <= 64)
        assertNotEquals(name, lockName("d".repeat(64), "t".repeat(47)))
    }

    @Test
    fun `names that differ only in case differ in the derivation and are equal ignoring case`() {
        val upper = lockName("App", "schema_history")
        val lower = lockName("app", "schema_history")
        assertNotEquals(upper, lower)
        assertEquals(upper.lowercase(), lower.lowercase())
    }

    @Test
    fun `a non-ASCII database gives a hashed name`() {
        val name = lockName("däta😀", "schema_history")
        assertTrue(name.startsWith("exposed_shift#"))
        assertEquals(46, name.length)
    }

    @Test
    fun `a name is deterministic and differs by database and table`() {
        val long = "x".repeat(70)
        assertEquals(lockName(long, "history"), lockName(long, "history"))
        assertNotEquals(lockName(long, "history"), lockName("y".repeat(70), "history"))
        assertNotEquals(lockName(long, "history"), lockName(long, "other"))
    }

    @Test
    fun `database and table cannot be shifted into each other when hashed`() {
        assertNotEquals(lockName("a.b", "c"), lockName("a", "b.c"))
    }
}
