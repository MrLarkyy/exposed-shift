package io.github.mrlarkyy.exposedshift.exposed.history

import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SchemaHistoryValidationTest {
    private val goodChecksum = MigrationChecksum.ofText("x").toString()

    private fun tampered(withMarker: Boolean = true): Database {
        val database = newDatabase()
        transaction(database) {
            exec(
                "CREATE TABLE schema_history (installed_rank INT NOT NULL PRIMARY KEY, version VARCHAR(10000) NOT NULL, " +
                    "description VARCHAR(10000) NOT NULL, kind VARCHAR(10000) NOT NULL, checksum VARCHAR(10000) NOT NULL, " +
                    "applied_by VARCHAR(10000) NOT NULL, applied_at BIGINT NOT NULL, execution_time_ms BIGINT NOT NULL, " +
                    "success BOOLEAN NOT NULL)",
            )
        }
        if (withMarker) row(database, 0, "1", "exposed-shift history layout", "LAYOUT", "v1:" + "0".repeat(64), "exposed-shift")
        return database
    }

    private fun row(
        database: Database,
        rank: Int,
        version: String = "1",
        description: String = "ok",
        kind: String = "SQL",
        checksum: String = goodChecksum,
        appliedBy: String = "me",
        appliedAt: Long = 1000,
        time: Long = 1,
        success: Boolean = true,
    ) {
        transaction(database) {
            exec(
                "INSERT INTO schema_history VALUES ($rank, '$version', '$description', '$kind', '$checksum', " +
                    "'$appliedBy', $appliedAt, $time, $success)",
            )
        }
    }

    private fun readFailure(
        database: Database,
        maxRows: Int = 100,
    ): IllegalStateException {
        val history = SchemaHistory(maxRows = maxRows)
        return assertFailsWith<IllegalStateException> { transaction(database) { history.readAll() } }
    }

    private fun assertRejected(
        rank: Int,
        build: (Database) -> Unit,
    ) {
        val database = tampered()
        build(database)
        val message = readFailure(database).message.orEmpty()
        assertTrue(message.startsWith("History table schema_history, installed_rank $rank: "), message)
        assertTrue(message.length < 300, message)
    }

    @Test
    fun `rejects an unknown kind`() {
        assertRejected(1) { row(it, 1, kind = "PYTHON") }
    }

    @Test
    fun `rejects a negative rank`() {
        assertRejected(-1) { row(it, -1) }
    }

    @Test
    fun `rejects an oversized description`() {
        assertRejected(1) { row(it, 1, description = "d".repeat(201)) }
    }

    @Test
    fun `rejects an oversized applied-by`() {
        assertRejected(1) { row(it, 1, appliedBy = "a".repeat(101)) }
    }

    @Test
    fun `rejects an oversized version`() {
        assertRejected(1) { row(it, 1, version = "1".repeat(65)) }
    }

    @Test
    fun `does not echo an invalid version`() {
        val database = tampered()
        row(database, 1, version = "1.topsecret")
        val message = readFailure(database).message.orEmpty()
        assertTrue(message.endsWith("installed_rank 1: the version is invalid"), message)
        assertFalse("topsecret" in message)
        assertEquals(null, readFailure(database).cause)
    }

    @Test
    fun `does not echo an invalid checksum`() {
        val database = tampered()
        row(database, 1, checksum = "v1:" + "topsecret".padEnd(64, 'q'))
        val failure = readFailure(database)
        val message = failure.message.orEmpty()
        assertTrue(message.endsWith("installed_rank 1: the checksum is invalid"), message)
        assertFalse("topsecret" in message)
        assertEquals(null, failure.cause)
    }

    @Test
    fun `rejects a malformed checksum`() {
        assertRejected(1) { row(it, 1, checksum = "v1:zz") }
    }

    @Test
    fun `rejects a control character in the description`() {
        assertRejected(1) { row(it, 1, description = "a" + Char(7) + "b") }
    }

    @Test
    fun `rejects a negative execution time`() {
        assertRejected(1) { row(it, 1, time = -1) }
    }

    @Test
    fun `rejects a negative applied-at`() {
        assertRejected(1) { row(it, 1, appliedAt = -1) }
    }

    @Test
    fun `rejects two successful rows with an equal version`() {
        assertRejected(2) {
            row(it, 1, version = "1")
            row(it, 2, version = "1.0")
        }
    }

    @Test
    fun `accepts a failed row next to a successful one with the same version`() {
        val database = tampered()
        row(database, 1, version = "1", success = false)
        row(database, 2, version = "1")
        assertEquals(2, transaction(database) { SchemaHistory().readAll() }.size)
    }

    @Test
    fun `does not echo a raw unknown kind`() {
        val database = tampered()
        row(database, 1, kind = "SECRETKIND")
        assertFalse(readFailure(database).message.orEmpty().contains("SECRETKIND"))
    }

    @Test
    fun `refuses a newer layout`() {
        val database = newDatabase()
        SchemaHistory().ensureCreated(database)
        transaction(database) { exec("UPDATE schema_history SET version = '2' WHERE installed_rank = 0") }
        val ensure = assertFailsWith<IllegalStateException> { SchemaHistory().ensureCreated(database) }
        assertTrue(ensure.message.orEmpty().contains("has layout 2"), ensure.message)
        assertTrue(ensure.message.orEmpty().contains("upgrade exposed-shift"), ensure.message)
        val read = readFailure(database)
        assertTrue(read.message.orEmpty().contains("upgrade exposed-shift"), read.message)
    }

    @Test
    fun `reports a newer layout even when its marker row has other column types`() {
        val database = newDatabase()
        transaction(database) {
            exec(
                "CREATE TABLE schema_history (installed_rank INT NOT NULL PRIMARY KEY, version VARCHAR(100), " +
                    "description VARCHAR(100), kind VARCHAR(100), checksum VARCHAR(100), applied_by VARCHAR(100), " +
                    "applied_at VARCHAR(100), execution_time_ms BIGINT, success BOOLEAN)",
            )
            exec("INSERT INTO schema_history VALUES (0, '2', 'future', 'LAYOUT', NULL, NULL, 'not-a-number', NULL, NULL)")
        }
        val read = readFailure(database)
        assertTrue(read.message.orEmpty().contains("has layout 2"), read.message)
        assertTrue(read.message.orEmpty().contains("upgrade exposed-shift"), read.message)
        val ensure = assertFailsWith<IllegalStateException> { SchemaHistory().ensureCreated(database) }
        assertTrue(ensure.message.orEmpty().contains("upgrade exposed-shift"), ensure.message)
    }

    @Test
    fun `names only the table for a non-numeric installed rank`() {
        val database = newDatabase()
        transaction(database) {
            exec(
                "CREATE TABLE schema_history (installed_rank VARCHAR(100) NOT NULL PRIMARY KEY, version VARCHAR(100) NOT NULL, " +
                    "description VARCHAR(100) NOT NULL, kind VARCHAR(100) NOT NULL, checksum VARCHAR(100) NOT NULL, " +
                    "applied_by VARCHAR(100) NOT NULL, applied_at BIGINT NOT NULL, execution_time_ms BIGINT NOT NULL, " +
                    "success BOOLEAN NOT NULL)",
            )
            exec("INSERT INTO schema_history VALUES ('SECRETRANK', '1', 'x', 'LAYOUT', 'c', 'me', 1, 1, TRUE)")
        }
        val message = readFailure(database).message.orEmpty()
        assertTrue(message.contains("schema_history"), message)
        assertFalse(message.contains("SECRETRANK"), message)
        assertFalse(message.contains("installed_rank 0"), message)
    }

    @Test
    fun `rejects a non-numeric layout`() {
        val database = tampered(withMarker = false)
        row(database, 0, version = "x", kind = "LAYOUT")
        assertTrue(readFailure(database).message.orEmpty().contains("corrupt"))
        assertFailsWith<IllegalStateException> { SchemaHistory().ensureCreated(database) }
    }

    @Test
    fun `rejects rows without a marker`() {
        val database = tampered(withMarker = false)
        row(database, 1)
        assertTrue(readFailure(database).message.orEmpty().contains("marker"))
        val e = assertFailsWith<IllegalStateException> { SchemaHistory().ensureCreated(database) }
        assertTrue(e.message.orEmpty().contains("no layout marker"), e.message)
    }

    @Test
    fun `inserts the marker into an empty table`() {
        val database = tampered(withMarker = false)
        SchemaHistory().ensureCreated(database)
        assertEquals(emptyList(), transaction(database) { SchemaHistory().readAll() })
    }

    @Test
    fun `fails when there are more rows than the maximum`() {
        val database = tampered()
        for (rank in 1..4) row(database, rank, version = "$rank")
        val message = readFailure(database, maxRows = 3).message.orEmpty()
        assertTrue(message.contains("schema_history") && message.contains("more than 3"), message)
        assertEquals(4, transaction(database) { SchemaHistory(maxRows = 4).readAll() }.size)
    }
}
