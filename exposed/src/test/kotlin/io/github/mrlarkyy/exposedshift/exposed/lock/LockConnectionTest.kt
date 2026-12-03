package io.github.mrlarkyy.exposedshift.exposed.lock

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LockConnectionTest {
    @Test
    fun `a query hands back its result`() {
        val connection = LockConnection.open(newDatabase(), "H2", HistoryTableName.DEFAULT)
        try {
            val value =
                connection.query("SELECT CAST(? AS INT)", 7) { rows ->
                    rows.next()
                    rows.getInt(1)
                }
            assertEquals(7, value)
        } finally {
            connection.closeQuietly()
        }
    }

    @Test
    fun `a failing statement names dialect table and SQLState but not the driver message or the statement`() {
        val connection = LockConnection.open(newDatabase(), "H2", HistoryTableName.DEFAULT)
        try {
            val error =
                assertFailsWith<IllegalStateException> {
                    connection.query("SELECT secret_column FROM secret_table") { true }
                }
            val message = checkNotNull(error.message)
            assertTrue("H2" in message && "schema_history" in message && "SQLState" in message, message)
            assertFalse("secret" in message.lowercase(), message)
            assertEquals(null, error.cause)
        } finally {
            connection.abortQuietly()
        }
    }
}
