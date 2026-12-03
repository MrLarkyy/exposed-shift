package io.github.mrlarkyy.exposedshift.exposed.history

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.entry
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SchemaHistoryFailedRowTest {
    private val history = SchemaHistory()

    private fun database(vararg success: Boolean): Database {
        val database = newDatabase()
        history.ensureCreated(database)
        transaction(database) { success.forEachIndexed { index, ok -> history.append(entry(index + 1, success = ok)) } }
        return database
    }

    private fun rows(database: Database) = transaction(database) { history.readAll() }

    @Test
    fun `markSucceeded turns the failed row into a success and stores the time`() {
        val database = database(true, false)
        transaction(database) { history.markSucceeded(2, 77) }
        assertEquals(listOf(true, true), rows(database).map { it.success })
        assertEquals(77L, rows(database)[1].executionTimeMillis)
    }

    @Test
    fun `markSucceeded and recordElapsed refuse a row that is not failed`() {
        val database = database(true, false)
        assertFailsWith<IllegalStateException> { transaction(database) { history.markSucceeded(1, 1) } }
        assertFailsWith<IllegalStateException> { transaction(database) { history.recordElapsed(1, 1) } }
        assertFailsWith<IllegalStateException> { transaction(database) { history.markSucceeded(9, 1) } }
    }

    @Test
    fun `recordElapsed keeps the row failed`() {
        val database = database(false)
        transaction(database) { history.recordElapsed(1, 55) }
        assertEquals(listOf(false), rows(database).map { it.success })
        assertEquals(55L, rows(database).single().executionTimeMillis)
    }

    @Test
    fun `deleteFailed removes only the named failed rows`() {
        val database = database(true, false, false)
        val deleted = transaction(database) { history.deleteFailed(listOf(1, 3)) }
        assertEquals(1, deleted)
        assertEquals(listOf(1, 2), rows(database).map { it.installedRank })
        assertEquals(0, transaction(database) { history.deleteFailed(emptyList()) })
    }
}
