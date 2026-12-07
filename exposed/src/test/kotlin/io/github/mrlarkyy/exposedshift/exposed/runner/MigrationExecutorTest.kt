package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.exposed.dialect.JdbcMigrationDialect
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistory
import io.github.mrlarkyy.exposedshift.exposed.lock.InMemoryMigrationLock
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.registry.RegisteredMigration
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.Things
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.history
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.thingCount
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.v
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.UUID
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

    private fun h2(transactionalDdl: Boolean) = JdbcMigrationDialect("H2", transactionalDdl, InMemoryMigrationLock().factory)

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

    private class Recorded(
        val database: Database,
        val events: MutableList<String>,
        val close: () -> Unit,
    )

    /** One shared H2 connection whose `setAutoCommit`, `commit` and `rollback` calls are recorded in order. */
    private fun recorded(failRestore: Boolean = false): Recorded {
        val connection = DriverManager.getConnection("jdbc:h2:mem:${UUID.randomUUID()}")
        val events = mutableListOf<String>()
        var restoreFailed = false
        val shared =
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Connection::class.java)) { _, method, args ->
                if (method.name == "close") return@newProxyInstance null
                if (method.name == "setAutoCommit") {
                    val switched = "autoCommit=true" in events
                    events += "autoCommit=${args[0]}"
                    if (failRestore && switched && args[0] == false && !restoreFailed) {
                        restoreFailed = true
                        throw SQLException("restore failed")
                    }
                }
                if (method.name == "commit" || method.name == "rollback") events += method.name
                try {
                    method.invoke(connection, *(args ?: emptyArray()))
                } catch (failure: InvocationTargetException) {
                    throw failure.targetException
                }
            } as Connection
        val database = Database.connect(getNewConnection = { shared })
        SchemaHistory().ensureCreated(database)
        events.clear()
        return Recorded(database, events) { connection.close() }
    }

    private fun autoCommitOf(tx: JdbcTransaction): Boolean = (tx.connection.connection as Connection).autoCommit

    /** The recorded events from the switch to autocommit on: the restore must follow before any commit or rollback. */
    private fun afterSwitch(events: List<String>): List<String> = events.dropWhile { it != "autoCommit=true" }

    @Test
    fun `an opted-out migration sees autocommit on and gets it restored before the commit`() {
        val recorded = recorded()
        try {
            val seen = mutableListOf<Boolean>()
            val registry = MigrationRegistry.build { kotlinWithoutTransaction("1", "plain") { seen += autoCommitOf(this) } }
            MigrationExecutor(recorded.database, SchemaHistory()).apply(registry.first(), 1, h2(transactionalDdl = true), "tester")
            assertEquals(listOf(true), seen)
            assertEquals("autoCommit=false", afterSwitch(recorded.events)[1])
            assertEquals(listOf(true), history(recorded.database).map { it.success })
        } finally {
            recorded.close()
        }
    }

    @Test
    fun `an opted-out migration that fails gets autocommit restored before the rollback and stays failed`() {
        val recorded = recorded()
        try {
            val registry = MigrationRegistry.build { kotlinWithoutTransaction("1", "fails") { throw SQLException("body failed") } }
            val dialect = h2(transactionalDdl = true)
            val executor = MigrationExecutor(recorded.database, SchemaHistory())
            val error = assertFailsWith<MigrationFailedException> { executor.apply(registry.first(), 1, dialect, "tester") }
            assertTrue("outside a transaction" in checkNotNull(error.message))
            assertTrue("Shift.repair(\"1\")" in checkNotNull(error.message))
            assertEquals("autoCommit=false", afterSwitch(recorded.events)[1])
            assertEquals(listOf(false), history(recorded.database).map { it.success })
        } finally {
            recorded.close()
        }
    }

    @Test
    fun `a failing autocommit restore is suppressed onto the failure of the body`() {
        val recorded = recorded(failRestore = true)
        try {
            val registry = MigrationRegistry.build { kotlinWithoutTransaction("1", "fails") { throw SQLException("body failed") } }
            val executor = MigrationExecutor(recorded.database, SchemaHistory())
            val dialect = h2(transactionalDdl = true)
            val error = assertFailsWith<MigrationFailedException> { executor.apply(registry.first(), 1, dialect, "tester") }
            assertEquals("body failed", error.cause?.message)
            assertTrue(checkNotNull(error.cause).suppressed.any { "restore failed" in it.message.orEmpty() })
            assertEquals(listOf(false), history(recorded.database).map { it.success })
        } finally {
            recorded.close()
        }
    }

    @Test
    fun `a failing autocommit restore after a successful body fails the migration and leaves the row failed`() {
        val recorded = recorded(failRestore = true)
        try {
            val registry = MigrationRegistry.build { kotlinWithoutTransaction("1", "fine") {} }
            val executor = MigrationExecutor(recorded.database, SchemaHistory())
            val dialect = h2(transactionalDdl = true)
            val error = assertFailsWith<MigrationFailedException> { executor.apply(registry.first(), 1, dialect, "tester") }
            assertTrue("restore failed" in error.cause?.message.orEmpty(), error.cause?.message)
            assertEquals(listOf(false), history(recorded.database).map { it.success })
        } finally {
            recorded.close()
        }
    }

    @Test
    fun `a transactional migration runs with autocommit off`() {
        val recorded = recorded()
        try {
            val seen = mutableListOf<Boolean>()
            val registry = MigrationRegistry.build { kotlin("1", "plain") { seen += autoCommitOf(this) } }
            MigrationExecutor(recorded.database, SchemaHistory()).apply(registry.first(), 1, h2(transactionalDdl = true), "tester")
            assertEquals(listOf(false), seen)
            assertTrue("autoCommit=true" !in recorded.events)
        } finally {
            recorded.close()
        }
    }
}
