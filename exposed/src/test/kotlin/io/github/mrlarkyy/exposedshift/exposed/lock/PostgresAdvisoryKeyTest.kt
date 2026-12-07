package io.github.mrlarkyy.exposedshift.exposed.lock

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class PostgresAdvisoryKeyTest {
    @Test
    fun `the key of the default history table is pinned`() {
        assertEquals(-7759014626079853382L, advisoryKey("public", "schema_history"))
    }

    @Test
    fun `a qualified name pointing at the current schema gives the key of the unqualified name`() {
        val qualified = HistoryTableName.of("public.schema_history")
        val plain = HistoryTableName.DEFAULT
        assertEquals(advisoryKey("public", plain.table), advisoryKey(checkNotNull(qualified.schema), qualified.table))
        assertEquals(-7759014626079853382L, advisoryKey(checkNotNull(qualified.schema), qualified.table))
        val other = HistoryTableName.of("audit.schema_history")
        assertNotEquals(advisoryKey("public", plain.table), advisoryKey(checkNotNull(other.schema), other.table))
    }

    @Test
    fun `the key is deterministic`() {
        assertEquals(advisoryKey("app", "history"), advisoryKey("app", "history"))
    }

    @Test
    fun `the key differs by schema and by table`() {
        assertNotEquals(advisoryKey("public", "schema_history"), advisoryKey("other", "schema_history"))
        assertNotEquals(advisoryKey("public", "schema_history"), advisoryKey("public", "other_history"))
    }

    @Test
    fun `different history tables in one schema have different keys and equal inputs the same key`() {
        assertNotEquals(advisoryKey("public", "orders_history"), advisoryKey("public", "billing_history"))
        assertEquals(advisoryKey("public", "orders_history"), advisoryKey("public", "orders_history"))
    }

    @Test
    fun `schema and table cannot be shifted into each other`() {
        assertNotEquals(advisoryKey("ab", "c"), advisoryKey("a", "bc"))
    }
}
