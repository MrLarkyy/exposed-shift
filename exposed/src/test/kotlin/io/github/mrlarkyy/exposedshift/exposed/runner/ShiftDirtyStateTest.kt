package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.history.HistoryEntry
import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.entry
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistory
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.history
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.v
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShiftDirtyStateTest {
    private fun failingAtTwo(runs: AtomicInteger = AtomicInteger()) =
        MigrationRegistry.build {
            kotlin("1", "first") {}
            kotlin("2", "broken") {
                runs.incrementAndGet()
                error("body failed")
            }
        }

    @Test
    fun `a successful migration on a non-transactional dialect ends as one successful row`() {
        val database = newDatabase()
        Shift.configure(database, MigrationRegistry.build { kotlin("1", "first") {} }).migrate()
        val rows = history(database)
        assertEquals(1, rows.size)
        assertTrue(rows.single().success)
        assertTrue(rows.single().executionTimeMillis >= 0)
    }

    @Test
    fun `a failure leaves a failed row and the next run is refused naming the migration`() {
        val database = newDatabase()
        val runs = AtomicInteger()
        assertFailsWith<MigrationFailedException> { Shift.configure(database, failingAtTwo(runs)).migrate() }
        assertEquals(listOf(true, false), history(database).map { it.success })
        assertEquals(listOf(1, 2), history(database).map { it.installedRank })

        val before = history(database)
        val error = assertFailsWith<MigrationValidationException> { Shift.configure(database, failingAtTwo(runs)).migrate() }
        val message = checkNotNull(error.message)
        assertEquals(v("2"), error.version)
        assertTrue("\"broken\"" in message && "rank 2" in message && "Shift.repair(\"2\")" in message, message)
        assertFalse("jdbc:" in message, message)
        assertEquals(1, runs.get())
        assertEquals(before, history(database))
    }

    @Test
    fun `a failed row of an unregistered version also refuses the run`() {
        val database = newDatabase()
        assertFailsWith<MigrationFailedException> { Shift.configure(database, failingAtTwo()).migrate() }
        val error =
            assertFailsWith<MigrationValidationException> {
                Shift.configure(database, MigrationRegistry.build { kotlin("1", "first") {} }).migrate()
            }
        assertEquals(v("2"), error.version)
        assertTrue("did not finish" in checkNotNull(error.message))
    }

    @Test
    fun `untrusted text of a failed row is escaped in the refusal`() {
        val database = newDatabase()
        val registry = MigrationRegistry.build { kotlin("1", "first") {} }
        val history = SchemaHistory()
        history.ensureCreated(database)
        val base = entry(1, version = "1", success = false)
        val migration = Migration(base.migration.version, "café \"q\" ${"d".repeat(150)}", base.migration.kind, base.migration.checksum)
        val hostile = HistoryEntry(1, migration, base.appliedBy, base.appliedAt, base.executionTimeMillis, false)
        transaction(database) { history.append(hostile) }
        val error = assertFailsWith<MigrationValidationException> { Shift.configure(database, registry).migrate() }
        val message = checkNotNull(error.message)
        assertTrue("caf\\u00e9" in message && "é" !in message, message)
        assertFalse("\"q\"" in message, message)
    }

    @Test
    fun `a pre-row that cannot be written means the migration did not start`() {
        val database = newDatabase()
        val runs = AtomicInteger()
        val registry =
            MigrationRegistry.build {
                kotlin("1", "occupies rank 2") {
                    SchemaHistory().append(entry(2, version = "9"))
                }
                kotlin("2", "never runs") { runs.incrementAndGet() }
            }
        val error = assertFailsWith<MigrationFailedException> { Shift.configure(database, registry).migrate() }
        assertEquals(v("2"), error.migration.version)
        assertTrue("NOT started" in checkNotNull(error.message))
        assertEquals(0, runs.get())
    }
}
