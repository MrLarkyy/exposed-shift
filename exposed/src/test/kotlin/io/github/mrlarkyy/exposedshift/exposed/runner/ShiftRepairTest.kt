package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.entry
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistory
import io.github.mrlarkyy.exposedshift.exposed.lock.InMemoryMigrationLock
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.history
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.exists
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShiftRepairTest {
    private object HistoryTable : Table("schema_history")

    private val empty = MigrationRegistry.build { kotlin("1", "first") {} }

    private fun seed(
        database: Database,
        vararg rows: Pair<String, Boolean>,
    ) {
        val schemaHistory = SchemaHistory()
        schemaHistory.ensureCreated(database)
        transaction(database) {
            rows.forEachIndexed { index, (version, success) ->
                schemaHistory.append(entry(index + 1, version = version, success = success))
            }
        }
    }

    @Test
    fun `removes only the failed rows of the named version and never a successful row`() {
        val database = newDatabase()
        seed(database, "1" to true, "2" to false, "3" to false, "4" to true)
        Shift.configure(database, empty).repair("2")
        val rows = history(database)
        assertEquals(listOf(1, 3, 4), rows.map { it.installedRank })
        assertEquals(listOf(true, false, true), rows.map { it.success })
    }

    @Test
    fun `leaves a successful row of the same version alone`() {
        val database = newDatabase()
        seed(database, "1" to true, "2" to false)
        val error = assertFailsWith<IllegalArgumentException> { Shift.configure(database, empty).repair("1") }
        assertTrue("no failed row for version 1" in checkNotNull(error.message))
        assertEquals(listOf(1, 2), history(database).map { it.installedRank })
    }

    @Test
    fun `a version written with a trailing zero matches the failed row`() {
        val database = newDatabase()
        seed(database, "1" to false)
        Shift.configure(database, empty).repair("1.0")
        assertEquals(emptyList(), history(database))
    }

    @Test
    fun `fails and changes nothing when the version has no failed row`() {
        val database = newDatabase()
        seed(database, "1" to true, "2" to false)
        val before = history(database)
        val error = assertFailsWith<IllegalArgumentException> { Shift.configure(database, empty).repair("7") }
        val message = checkNotNull(error.message)
        assertTrue("no failed row for version 7 in schema_history; nothing was changed" in message, message)
        assertEquals(before, history(database))
    }

    @Test
    fun `without a history table it refuses and creates nothing`() {
        val database = newDatabase()
        val error = assertFailsWith<IllegalArgumentException> { Shift.configure(database, empty).repair("1") }
        val message = checkNotNull(error.message)
        assertTrue("no failed row for version 1 in schema_history; nothing was changed" in message, message)
        assertFalse(transaction(database) { HistoryTable.exists() })
    }

    @Test
    fun `an invalid version is rejected before the database is touched`() {
        val database = newDatabase()
        assertFailsWith<IllegalArgumentException> { Shift.configure(database, empty).repair("one") }
        assertFailsWith<IllegalArgumentException> { Shift.configure(database, empty).repair("") }
        assertFalse(transaction(database) { HistoryTable.exists() })
    }

    @Test
    fun `is refused inside a transaction`() {
        val database = newDatabase()
        val shift = Shift.configure(database, empty)
        assertFailsWith<IllegalStateException> { transaction(database) { shift.repair("1") } }
    }

    @Test
    fun `takes the migration lock once`() {
        val database = newDatabase()
        seed(database, "1" to false)
        val lock = InMemoryMigrationLock()
        Shift.configure(database, empty) { lockFactory = lock.factory }.repair("1")
        assertEquals(1, lock.acquireCount)
        assertEquals(1, lock.releaseCount)
        assertFalse(lock.isHeld)
    }

    @Test
    fun `releases the lock when nothing can be repaired`() {
        val database = newDatabase()
        val lock = InMemoryMigrationLock()
        assertFailsWith<IllegalArgumentException> { Shift.configure(database, empty) { lockFactory = lock.factory }.repair("1") }
        assertEquals(1, lock.acquireCount)
        assertEquals(1, lock.releaseCount)
    }

    @Test
    fun `after a repair the next run applies the migration again at the same rank`() {
        val database = newDatabase()
        val failing = AtomicBoolean(true)
        val registry =
            MigrationRegistry.build {
                kotlin("1", "first") {}
                kotlin("2", "flaky") { if (failing.get()) error("body failed") }
            }
        val shift = Shift.configure(database, registry)
        assertFailsWith<MigrationFailedException> { shift.migrate() }
        assertFailsWith<MigrationValidationException> { shift.migrate() }

        shift.repair("2")
        failing.set(false)
        val result = shift.migrate()

        assertEquals(listOf("2"), ShiftTestSupport.versions(result.applied))
        val rows = history(database)
        assertEquals(listOf(1, 2), rows.map { it.installedRank })
        assertEquals(listOf(true, true), rows.map { it.success })
    }
}
