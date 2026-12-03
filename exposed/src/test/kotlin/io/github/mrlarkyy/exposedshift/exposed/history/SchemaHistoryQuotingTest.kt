package io.github.mrlarkyy.exposedshift.exposed.history

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.entry
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SchemaHistoryQuotingTest {
    @Test
    fun `custom and keyword names create and round-trip`() {
        for (name in listOf("my_history", "order", "select", "user")) {
            val database = newDatabase()
            val history = SchemaHistory(HistoryTableName.of(name))
            history.ensureCreated(database)
            transaction(database) { history.append(entry(1)) }
            assertEquals(listOf(entry(1)), transaction(database) { history.readAll() }, name)
        }
    }

    @Test
    fun `the dialect quotes a keyword table name`() {
        val database = newDatabase()
        val identity = transaction(database) { identity(SchemaHistoryTable(HistoryTableName.of("order"))) }
        assertTrue(identity.length >= "order".length, identity)
        assertTrue(identity.contains("order", ignoreCase = true), identity)
        val quoted = identity.first() == '"' || identity.first() == '`'
        assertTrue(quoted, identity)
    }

    @Test
    fun `two repositories with different names are independent`() {
        val database = newDatabase()
        val first = SchemaHistory(HistoryTableName.of("first_history"))
        val second = SchemaHistory(HistoryTableName.of("second_history"))
        first.ensureCreated(database)
        second.ensureCreated(database)
        transaction(database) { first.append(entry(1)) }
        assertEquals(1, transaction(database) { first.readAll() }.size)
        assertEquals(0, transaction(database) { second.readAll() }.size)
    }
}
