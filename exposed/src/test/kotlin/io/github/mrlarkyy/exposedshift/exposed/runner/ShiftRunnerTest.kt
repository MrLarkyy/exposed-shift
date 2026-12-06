package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.migration.MigrationKind
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.Things
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.history
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.registry
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.thingCount
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.thingsExist
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.v
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.versions
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.SQLException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ShiftRunnerTest {
    private fun migrate(
        database: Database,
        registry: MigrationRegistry,
    ) = Shift.configure(database, registry).migrate()

    private fun mixedRegistry() =
        MigrationRegistry.build {
            sql("db/shift-run")
            kotlin("3", "add rows") { exec("INSERT INTO things (id, name) VALUES (2, 'second')") }
        }

    @Test
    fun `an empty database gets SQL and Kotlin migrations in order`() {
        val database = newDatabase()
        val registry = mixedRegistry()
        val result = migrate(database, registry)
        assertEquals(listOf("1", "2", "3"), versions(result.applied))
        assertTrue(result.skipped.isEmpty())
        assertNull(result.baseline)
        assertFalse(result.baselineRecorded)
        val rows = history(database)
        assertEquals(listOf(1, 2, 3), rows.map { it.installedRank })
        assertEquals(listOf(MigrationKind.SQL, MigrationKind.SQL, MigrationKind.KOTLIN), rows.map { it.migration.kind })
        assertEquals(registry.migrationSet.migrations.map { it.checksum }, rows.map { it.migration.checksum })
        assertTrue(rows.all { it.success && it.appliedBy == "exposed-shift" })
        assertTrue(thingsExist(database))
        assertEquals(2, thingCount(database))
    }

    @Test
    fun `a second run applies nothing and skips everything`() {
        val database = newDatabase()
        val registry = mixedRegistry()
        migrate(database, registry)
        val result = migrate(database, registry)
        assertTrue(result.applied.isEmpty())
        assertEquals(listOf("1", "2", "3"), versions(result.skipped))
        assertEquals(3, history(database).size)
    }

    @Test
    fun `a new migration is applied alone`() {
        val database = newDatabase()
        migrate(database, MigrationRegistry.build { sql("db/shift-run") })
        val result = migrate(database, mixedRegistry())
        assertEquals(listOf("3"), versions(result.applied))
        assertEquals(listOf("1", "2"), versions(result.skipped))
        assertEquals(3, history(database).last().installedRank)
    }

    @Test
    fun `an empty registry is a no-op`() {
        val database = newDatabase()
        val result = migrate(database, registry())
        assertTrue(result.applied.isEmpty() && result.skipped.isEmpty())
        assertTrue(history(database).isEmpty())
    }

    @Test
    fun `an edited SQL file is refused and nothing is applied`() {
        val database = newDatabase()
        migrate(database, MigrationRegistry.build { sql("db/shift-run-edited") })
        val error =
            assertFailsWith<MigrationValidationException> {
                migrate(database, MigrationRegistry.build { sql("db/shift-run") })
            }
        assertEquals(v("1"), error.version)
        assertIs<MigrationValidationReason.ChecksumMismatch>(error.reason)
        assertEquals(1, history(database).size)
        assertFalse(checkNotNull(error.message).contains("jdbc:"))
    }

    @Test
    fun `a renamed description is refused`() {
        val database = newDatabase()
        migrate(database, MigrationRegistry.build { kotlin("1", "first") {} })
        val renamed = MigrationRegistry.build { kotlin("1", "renamed") {} }
        val error = assertFailsWith<MigrationValidationException> { migrate(database, renamed) }
        assertEquals(v("1"), error.version)
        assertIs<MigrationValidationReason.DescriptionChanged>(error.reason)
    }

    @Test
    fun `an applied version above the registry is a downgrade`() {
        val database = newDatabase()
        migrate(database, registry("1", "2"))
        val error = assertFailsWith<MigrationValidationException> { migrate(database, registry("1")) }
        assertEquals(v("2"), error.version)
        assertIs<MigrationValidationReason.NewerApplied>(error.reason)
    }

    @Test
    fun `an applied version missing below the highest is refused`() {
        val database = newDatabase()
        migrate(database, registry("1", "2", "3"))
        val error = assertFailsWith<MigrationValidationException> { migrate(database, registry("1", "3")) }
        assertEquals(v("2"), error.version)
        assertIs<MigrationValidationReason.MissingMigration>(error.reason)
    }

    @Test
    fun `a pending migration older than the highest applied is refused`() {
        val database = newDatabase()
        migrate(database, registry("1", "3"))
        val error = assertFailsWith<MigrationValidationException> { migrate(database, registry("1", "2", "3")) }
        assertEquals(v("2"), error.version)
        assertIs<MigrationValidationReason.OutOfOrder>(error.reason)
        assertEquals(2, history(database).size)
    }

    private fun failingKotlin(runs: AtomicInteger) =
        MigrationRegistry.build {
            kotlin("1", "create things") { exec("CREATE TABLE things (id INT PRIMARY KEY)") }
            kotlin("2", "insert then fail") {
                runs.incrementAndGet()
                Things.insert { it[id] = 1 }
                throw SQLException("body failed")
            }
            kotlin("3", "after failure") { exec("CREATE TABLE after_failure (id INT)") }
        }

    @Test
    fun `a failing Kotlin body runs once, rolls back and leaves a failure row`() {
        val database = newDatabase()
        val runs = AtomicInteger()
        val error = assertFailsWith<MigrationFailedException> { migrate(database, failingKotlin(runs)) }
        assertEquals(1, runs.get())
        assertEquals(v("2"), error.migration.version)
        assertTrue(error.cause is SQLException)
        assertNull(error.fileName)
        assertNull(error.line)
        val message = checkNotNull(error.message)
        assertTrue("2" in message && "insert then fail" in message && "H2" in message && "KOTLIN" in message)
        assertTrue("may be partly applied" in message)
        assertFalse("jdbc:" in message)
        assertEquals(0, thingCount(database))
        val rows = history(database)
        assertEquals(listOf(true, false), rows.map { it.success })
        assertEquals(listOf(1, 2), rows.map { it.installedRank })
    }

    @Test
    fun `a failing SQL script is rolled back, stops the run and is refused by the next run`() {
        val database = newDatabase()
        val registry = MigrationRegistry.build { sql("db/shift-run-failing") }
        val error = assertFailsWith<MigrationFailedException> { migrate(database, registry) }
        assertEquals(v("2"), error.migration.version)
        assertTrue("db/shift-run-failing/V2__broken_script.sql" in checkNotNull(error.message))
        assertEquals("V2__broken_script.sql", error.fileName)
        assertEquals(2, error.line)
        assertTrue("statement at line 2" in checkNotNull(error.message))
        assertEquals(0, thingCount(database))
        assertEquals(listOf(true, false), history(database).map { it.success })
        val again = assertFailsWith<MigrationValidationException> { migrate(database, registry) }
        assertEquals(v("2"), again.version)
        assertIs<MigrationValidationReason.FailedMigration>(again.reason)
        assertEquals(listOf(true, false), history(database).map { it.success })
        assertEquals(listOf(1, 2), history(database).map { it.installedRank })
    }

    @Test
    fun `an Error from a body is reported as a failed migration with a failure row`() {
        val database = newDatabase()
        val registry =
            MigrationRegistry.build {
                kotlin("1", "not done yet") { TODO("later") }
            }
        val error = assertFailsWith<MigrationFailedException> { migrate(database, registry) }
        assertTrue(error.cause is NotImplementedError)
        assertEquals(v("1"), error.migration.version)
        assertEquals(listOf(false), history(database).map { it.success })
    }

    @Test
    fun `a VirtualMachineError from a body propagates untouched and leaves the started row failed`() {
        val database = newDatabase()
        val fatal = object : VirtualMachineError("fatal") {}
        val registry =
            MigrationRegistry.build {
                kotlin("1", "fatal") { throw fatal }
            }
        val thrown = assertFailsWith<VirtualMachineError> { migrate(database, registry) }
        assertSame(fatal, thrown)
        assertEquals(listOf(false), history(database).map { it.success })
    }

    @Test
    fun `a failure row that cannot be written is attached as a suppressed error`() {
        val database = newDatabase()
        val registry =
            MigrationRegistry.build {
                kotlin("1", "drop history then fail") {
                    exec("DROP TABLE schema_history")
                    throw SQLException("body failed")
                }
            }
        val error = assertFailsWith<MigrationFailedException> { migrate(database, registry) }
        assertEquals("body failed", error.cause?.message)
        assertTrue(checkNotNull(error.cause).suppressed.isNotEmpty())
    }

    @Test
    fun `a migration that failed once is refused by the next run until it is repaired`() {
        val database = newDatabase()
        val runs = AtomicInteger()
        val registry =
            MigrationRegistry.build {
                kotlin("1", "flaky") {
                    exec("CREATE TABLE IF NOT EXISTS flaky (id INT)")
                    if (runs.incrementAndGet() == 1) throw SQLException("first run fails")
                }
            }
        assertFailsWith<MigrationFailedException> { migrate(database, registry) }
        val error = assertFailsWith<MigrationValidationException> { migrate(database, registry) }
        assertEquals(v("1"), error.version)
        assertIs<MigrationValidationReason.FailedMigration>(error.reason)
        assertEquals(1, runs.get())
        assertEquals(listOf(false), history(database).map { it.success })
        assertEquals(listOf(v("1")), Shift.configure(database, registry).failedVersions())

        Shift.configure(database, registry).repair("1")
        val result = migrate(database, registry)
        assertEquals(listOf("1"), versions(result.applied))
        assertEquals(2, runs.get())
        assertEquals(listOf(true), history(database).map { it.success })
        assertEquals(listOf(1), history(database).map { it.installedRank })
        assertTrue(Shift.configure(database, registry).failedVersions().isEmpty())
    }

    @Test
    fun `history reads the applied rows without the layout marker and without creating anything`() {
        val database = newDatabase()
        val shift = Shift.configure(database, mixedRegistry())
        assertTrue(shift.history().isEmpty())
        assertTrue(shift.failedVersions().isEmpty())
        assertFalse(ShiftTestSupport.historyTableExists(database))
        shift.migrate()
        val rows = shift.history()
        assertEquals(listOf(1, 2, 3), rows.map { it.installedRank })
        assertEquals(listOf("1", "2", "3"), rows.map { it.migration.version.toString() })
        assertTrue(shift.failedVersions().isEmpty())
    }

    @Test
    fun `migrate inside a transaction is refused`() {
        val database = newDatabase()
        val shift = Shift.configure(database, registry("1"))
        assertFailsWith<IllegalStateException> { transaction(database) { shift.migrate() } }
    }
}
