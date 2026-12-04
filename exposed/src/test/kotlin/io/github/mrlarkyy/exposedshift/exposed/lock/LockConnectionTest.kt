package io.github.mrlarkyy.exposedshift.exposed.lock

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import org.jetbrains.exposed.v1.jdbc.Database
import java.net.ConnectException
import java.sql.SQLException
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
            assertFalse("cause" in message, message)
        } finally {
            connection.abortQuietly()
        }
    }

    @Test
    fun `an open failure names the SQLState and the cause class, not the driver message`() {
        val database =
            Database.connect(getNewConnection = {
                throw SQLException("host db.internal password=secret", "08001", ConnectException("refused"))
            })
        val error = assertFailsWith<IllegalStateException> { LockConnection.open(database, "PostgreSQL", HistoryTableName.DEFAULT) }
        val message = checkNotNull(error.message)
        assertTrue("08001" in message && "java.net.ConnectException" in message, message)
        assertFalse("db.internal" in message || "secret" in message || "refused" in message, message)
        assertEquals(null, error.cause)
    }

    @Test
    fun `an open failure without a cause names only the SQLState`() {
        val database = Database.connect(getNewConnection = { throw SQLException("host db.internal", "08001") })
        val error = assertFailsWith<IllegalStateException> { LockConnection.open(database, "PostgreSQL", HistoryTableName.DEFAULT) }
        val message = checkNotNull(error.message)
        assertTrue("08001" in message, message)
        assertFalse("cause" in message || "db.internal" in message, message)
    }
}
