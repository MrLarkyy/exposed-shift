package io.github.mrlarkyy.exposedshift.exposed.history

import io.github.mrlarkyy.exposedshift.core.migration.MigrationKind
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.entry
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.SQLException
import java.time.temporal.ChronoUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SchemaHistoryTest {
    private val table = SchemaHistoryTable(HistoryTableName.DEFAULT)

    private fun rowCount(database: org.jetbrains.exposed.v1.jdbc.Database): Long = transaction(database) { table.selectAll().count() }

    @Test
    fun `creates the table with one layout marker and is idempotent`() {
        val database = newDatabase()
        SchemaHistory().ensureCreated(database)
        assertEquals(1, rowCount(database))
        transaction(database) {
            val marker = table.selectAll().single()
            assertEquals(0, marker[table.installedRank])
            assertEquals("1", marker[table.version])
            assertEquals("LAYOUT", marker[table.kind])
        }
        SchemaHistory().ensureCreated(database)
        val second = SchemaHistory()
        second.ensureCreated(database)
        assertEquals(1, rowCount(database))
    }

    @Test
    fun `a fresh table reads as empty`() {
        val database = newDatabase()
        val history = SchemaHistory()
        history.ensureCreated(database)
        assertEquals(emptyList(), transaction(database) { history.readAll() })
    }

    @Test
    fun `round-trips every column ordered by rank`() {
        val database = newDatabase()
        val history = SchemaHistory()
        history.ensureCreated(database)
        val entries =
            listOf(
                entry(3, "2024.10.01", MigrationKind.KOTLIN, success = false),
                entry(1, "1.2", MigrationKind.SQL),
                entry(2, "2", MigrationKind.KOTLIN),
            )
        transaction(database) { entries.forEach(history::append) }
        val read = transaction(database) { history.readAll() }
        assertEquals(listOf(1, 2, 3), read.map { it.installedRank })
        assertEquals(entries.sortedBy { it.installedRank }, read)
        assertEquals(entries[0].appliedAt.truncatedTo(ChronoUnit.MILLIS), read[2].appliedAt)
        assertEquals(false, read[2].success)
    }

    @Test
    fun `round-trips a baseline row`() {
        val database = newDatabase()
        val history = SchemaHistory()
        history.ensureCreated(database)
        val baseline = entry(1, "5", MigrationKind.BASELINE)
        transaction(database) { history.append(baseline) }
        assertEquals(listOf(baseline), transaction(database) { history.readAll() })
        transaction(database) { assertEquals("BASELINE", table.selectAll().single { it[table.installedRank] == 1 }[table.kind]) }
    }

    @Test
    fun `readIfReady fails with an SQLException for a missing table`() {
        val database = newDatabase()
        assertFailsWith<SQLException> { transaction(database) { SchemaHistory().readIfReady() } }
    }

    @Test
    fun `readIfReady is null for an empty table`() {
        val database = newDatabase()
        SchemaHistory().ensureCreated(database)
        transaction(database) { table.deleteWhere { installedRank eq 0 } }
        assertNull(transaction(database) { SchemaHistory().readIfReady() })
    }

    @Test
    fun `readIfReady is null when the first row is not the marker`() {
        val database = newDatabase()
        val history = SchemaHistory()
        history.ensureCreated(database)
        transaction(database) {
            table.deleteWhere { installedRank eq 0 }
            history.append(entry(1))
        }
        assertNull(transaction(database) { history.readIfReady() })
    }

    @Test
    fun `readIfReady returns the same entries as readAll`() {
        val database = newDatabase()
        val history = SchemaHistory()
        history.ensureCreated(database)
        assertEquals(emptyList(), transaction(database) { history.readIfReady() })
        transaction(database) { listOf(entry(1), entry(2, success = false), entry(3, "3.1")).forEach(history::append) }
        assertEquals(transaction(database) { history.readAll() }, transaction(database) { history.readIfReady() })
    }

    @Test
    fun `readIfReady fails like readAll on a newer marker`() {
        val database = newDatabase()
        val history = SchemaHistory()
        history.ensureCreated(database)
        transaction(database) { exec("UPDATE schema_history SET version = '2' WHERE installed_rank = 0") }
        val all = assertFailsWith<IllegalStateException> { transaction(database) { history.readAll() } }
        val ready = assertFailsWith<IllegalStateException> { transaction(database) { history.readIfReady() } }
        assertEquals(all.message, ready.message)
    }

    @Test
    fun `append outside a transaction fails`() {
        val database = newDatabase()
        val history = SchemaHistory()
        history.ensureCreated(database)
        assertFailsWith<IllegalStateException> { history.append(entry(1)) }
    }

    @Test
    fun `a rolled-back append leaves no row`() {
        val database = newDatabase()
        val history = SchemaHistory()
        history.ensureCreated(database)
        assertFailsWith<IllegalArgumentException> {
            transaction(database) {
                history.append(entry(1))
                throw IllegalArgumentException("migration failed")
            }
        }
        assertTrue(transaction(database) { history.readAll() }.isEmpty())
    }
}
