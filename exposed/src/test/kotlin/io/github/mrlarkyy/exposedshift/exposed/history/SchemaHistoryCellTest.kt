package io.github.mrlarkyy.exposedshift.exposed.history

import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SchemaHistoryCellTest {
    private val columns =
        mapOf(
            "version" to "'1'",
            "description" to "'ok'",
            "kind" to "'SQL'",
            "checksum" to "'${MigrationChecksum.ofText("x")}'",
            "applied_by" to "'me'",
            "applied_at" to "1000",
            "execution_time_ms" to "1",
            "success" to "TRUE",
        )

    private fun nullableTable(appliedAtType: String = "BIGINT"): Database {
        val database = newDatabase()
        transaction(database) {
            exec(
                "CREATE TABLE schema_history (installed_rank INT NOT NULL PRIMARY KEY, version VARCHAR(64), " +
                    "description VARCHAR(200), kind VARCHAR(16), checksum VARCHAR(67), applied_by VARCHAR(100), " +
                    "applied_at $appliedAtType, execution_time_ms BIGINT, success BOOLEAN)",
            )
        }
        return database
    }

    private fun insert(
        database: Database,
        rank: Int,
        overrides: Map<String, String> = emptyMap(),
    ) {
        val values = columns + overrides
        val names = values.keys.joinToString()
        val literals = values.values.joinToString()
        transaction(database) {
            exec("INSERT INTO schema_history (installed_rank, $names) VALUES ($rank, $literals)")
        }
    }

    private fun insertMarker(
        database: Database,
        overrides: Map<String, String> = emptyMap(),
    ) = insert(
        database,
        0,
        mapOf(
            "version" to "'1'",
            "description" to "'exposed-shift history layout'",
            "kind" to "'LAYOUT'",
            "checksum" to "'v1:${"0".repeat(64)}'",
            "applied_by" to "'exposed-shift'",
        ) + overrides,
    )

    private fun readMessage(database: Database): String =
        assertFailsWith<IllegalStateException> { transaction(database) { SchemaHistory().readAll() } }.message.orEmpty()

    @Test
    fun `a NULL in any column of a row fails naming the table and the rank`() {
        for (column in columns.keys) {
            val database = nullableTable()
            insertMarker(database)
            insert(database, 7, mapOf(column to "NULL"))
            val message = readMessage(database)
            assertTrue(message.startsWith("History table schema_history, installed_rank 7: "), "$column: $message")
            assertTrue(message.contains(column), "$column: $message")
        }
    }

    @Test
    fun `a NULL in any column of the marker row fails naming the table and rank 0`() {
        for (column in columns.keys) {
            val database = nullableTable()
            insertMarker(database, mapOf(column to "NULL"))
            val message = readMessage(database)
            assertTrue(message.startsWith("History table schema_history, installed_rank 0: "), "$column: $message")
            val ensure =
                assertFailsWith<IllegalStateException> { SchemaHistory().ensureCreated(database) }.message.orEmpty()
            assertTrue(ensure.startsWith("History table schema_history, installed_rank 0: "), "$column: $ensure")
        }
    }

    @Test
    fun `a text value in a numeric column fails without echoing it`() {
        val database = nullableTable(appliedAtType = "VARCHAR(100)")
        insertMarker(database, mapOf("applied_at" to "'0'"))
        insert(database, 3, mapOf("applied_at" to "'SECRETTEXT'"))
        val message = readMessage(database)
        assertTrue(message.startsWith("History table schema_history, installed_rank 3: "), message)
        assertTrue(message.contains("applied_at"), message)
        assertFalse(message.contains("SECRETTEXT"), message)
    }

    @Test
    fun `a text value in the numeric column of the marker row fails naming rank 0`() {
        val database = nullableTable(appliedAtType = "VARCHAR(100)")
        insertMarker(database, mapOf("applied_at" to "'SECRETTEXT'"))
        val message = readMessage(database)
        assertTrue(message.startsWith("History table schema_history, installed_rank 0: "), message)
        assertFalse(message.contains("SECRETTEXT"), message)
    }
}
