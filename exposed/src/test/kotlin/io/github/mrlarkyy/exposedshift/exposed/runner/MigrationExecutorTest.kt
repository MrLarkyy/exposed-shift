package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.exposed.dialect.JdbcMigrationDialect
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistory
import io.github.mrlarkyy.exposedshift.exposed.lock.UnguardedMigrationLock
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.registry.RegisteredMigration
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.Things
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.history
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.thingCount
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.v
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MigrationExecutorTest {
    private fun prepared(): Pair<Database, MigrationExecutor> {
        val database = newDatabase()
        val history = SchemaHistory()
        history.ensureCreated(database)
        transaction(database) { exec("CREATE TABLE things (id INT PRIMARY KEY)") }
        return database to MigrationExecutor(database, history)
    }

    private fun h2(transactionalDdl: Boolean) = JdbcMigrationDialect("H2", transactionalDdl, UnguardedMigrationLock.Factory)

    private fun MigrationRegistry.first(): RegisteredMigration = checkNotNull(entry(v("1")))

    @Test
    fun `a transactional dialect rolls back a failing body and writes no row`() {
        val (database, executor) = prepared()
        val registry =
            MigrationRegistry.build {
                kotlin("1", "insert then fail") {
                    Things.insert { it[id] = 1 }
                    throw SQLException("body failed")
                }
            }
        val dialect = h2(transactionalDdl = true)
        val error = assertFailsWith<MigrationFailedException> { executor.apply(registry.first(), 1, dialect, "tester") }
        assertTrue("rolled back" in checkNotNull(error.message))
        assertEquals(0, thingCount(database))
        assertTrue(history(database).isEmpty())
    }

    @Test
    fun `a transactional dialect writes one successful row`() {
        val (database, executor) = prepared()
        val registry = MigrationRegistry.build { kotlin("1", "fine") {} }
        executor.apply(registry.first(), 1, h2(transactionalDdl = true), "tester")
        assertEquals(listOf(true), history(database).map { it.success })
    }

    @Test
    fun `a failure of the elapsed-time update is suppressed and the row stays failed`() {
        val database = newDatabase()
        val history = SchemaHistory()
        history.ensureCreated(database)
        val executor = MigrationExecutor(database, history)
        val registry =
            MigrationRegistry.build {
                kotlin("1", "drop history then fail") {
                    exec("DROP TABLE schema_history")
                    throw SQLException("body failed")
                }
            }
        val dialect = h2(transactionalDdl = false)
        val error = assertFailsWith<MigrationFailedException> { executor.apply(registry.first(), 1, dialect, "tester") }
        assertEquals("body failed", error.cause?.message)
        assertTrue(checkNotNull(error.cause).suppressed.isNotEmpty())
        assertTrue("Shift.repair(\"1\")" in checkNotNull(error.message))
    }

    @Test
    fun `an interrupt in a transactional migration restores the flag and leaves no row`() {
        val (database, executor) = prepared()
        val registry = MigrationRegistry.build { kotlin("1", "interrupted") { throw InterruptedException("stop") } }
        val dialect = h2(transactionalDdl = true)
        val error = assertFailsWith<MigrationFailedException> { executor.apply(registry.first(), 1, dialect, "tester") }
        assertTrue(error.cause is InterruptedException)
        assertTrue(Thread.interrupted(), "the interrupt flag must be set again")
        assertTrue(history(database).isEmpty())
    }

    @Test
    fun `an interrupt in a tracked migration restores the flag and leaves the failed row`() {
        val (database, executor) = prepared()
        val registry = MigrationRegistry.build { kotlin("1", "interrupted") { throw InterruptedException("stop") } }
        val dialect = h2(transactionalDdl = false)
        val error = assertFailsWith<MigrationFailedException> { executor.apply(registry.first(), 1, dialect, "tester") }
        assertTrue(error.cause is InterruptedException)
        assertTrue(Thread.interrupted(), "the interrupt flag must be set again")
        assertEquals(listOf(false), history(database).map { it.success })
    }
}
