package io.github.mrlarkyy.exposedshift.exposed.testdb

import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.MigrationFailedException
import io.github.mrlarkyy.exposedshift.exposed.runner.MigrationLockException
import io.github.mrlarkyy.exposedshift.exposed.runner.MigrationValidationException
import io.github.mrlarkyy.exposedshift.exposed.runner.Shift
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.sql.SQLException
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Migrations that opt out of the transaction, on the oldest and newest PostgreSQL: the statements that refuse a
 * transaction block run, the lock stays held, and a failure leaves a failed history row.
 */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PostgresNoTransactionIntegrationTest {
    fun servers(): List<TestServer> = TestServer.all(TestDatabase.POSTGRESQL)

    private fun newDatabase(server: TestServer): Database =
        TestDatabases.connectNewDatabase(server, "nt_" + UUID.randomUUID().toString().replace("-", ""))

    private fun indexState(
        database: Database,
        name: String,
    ): List<Boolean> =
        transaction(database) {
            exec(
                "SELECT i.indisvalid FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid WHERE c.relname = '$name'",
            ) { rows -> generateSequence { if (rows.next()) rows.getBoolean(1) else null }.toList() }
        }.orEmpty()

    private fun statements(
        database: Database,
        sql: String,
    ) = transaction(database) { exec(sql) }

    @ParameterizedTest(name = "{0}")
    @MethodSource("servers")
    fun `a concurrent index is built by a migration that opts out of the transaction`(server: TestServer) {
        val database = newDatabase(server)
        val registry = MigrationRegistry.build { sql("db/shift-pg-no-tx") }
        val result = Shift.configure(database, registry).migrate()
        assertEquals(listOf("1", "2"), ShiftTestSupport.versions(result.applied))
        assertEquals(listOf(true, true), ShiftTestSupport.history(database).map { it.success })
        assertEquals(listOf(true), indexState(database, "pg_items_id"))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("servers")
    fun `a failed concurrent index leaves a failed row and an invalid index until the run is repaired`(server: TestServer) {
        val database = newDatabase(server)
        val registry = MigrationRegistry.build { sql("db/shift-pg-no-tx-failing") }
        val error = assertFailsWith<MigrationFailedException> { Shift.configure(database, registry).migrate() }
        assertEquals("2", error.migration.version.toString())
        val message = checkNotNull(error.message)
        assertTrue(message.contains("outside a transaction"), message)
        assertFalse(message.contains("jdbc:"), message)
        assertEquals(listOf(true, false), ShiftTestSupport.history(database).map { it.success })
        assertEquals(listOf(false), indexState(database, "pg_dups_id"))

        val blocked = assertFailsWith<MigrationValidationException> { Shift.configure(database, registry).migrate() }
        assertTrue(checkNotNull(blocked.message).contains("2"), blocked.message)

        statements(database, "DROP INDEX pg_dups_id")
        statements(database, "DELETE FROM pg_dups WHERE id = 1")
        Shift.configure(database, registry).repair("2")
        val result = Shift.configure(database, registry).migrate()
        assertEquals(listOf("2"), ShiftTestSupport.versions(result.applied))
        assertEquals(listOf(true, true), ShiftTestSupport.history(database).map { it.success })
        assertEquals(listOf(true), indexState(database, "pg_dups_id"))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("servers")
    fun `the migration lock stays held by another session while an opted-out body runs`(server: TestServer) {
        val database = newDatabase(server)
        val foreignLocks = AtomicLong(-1)
        val registry =
            MigrationRegistry.build {
                kotlin("1", "table") { exec("CREATE TABLE lock_items (id INT NOT NULL)") }
                kotlinWithoutTransaction("2", "index") {
                    val count =
                        exec(
                            "SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND granted " +
                                "AND pid <> pg_backend_pid() " +
                                "AND database = (SELECT oid FROM pg_database WHERE datname = current_database())",
                        ) { rows ->
                            rows.next()
                            rows.getLong(1)
                        }
                    foreignLocks.set(checkNotNull(count))
                    exec("CREATE INDEX CONCURRENTLY lock_items_id ON lock_items (id)")
                }
            }
        Shift.configure(database, registry).migrate()
        assertTrue(foreignLocks.get() >= 1, "the advisory lock of the runner was not visible: ${foreignLocks.get()}")
        assertEquals(listOf(true), indexState(database, "lock_items_id"))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("servers")
    fun `a second runner is refused while an opted-out body is still running`(server: TestServer) {
        val database = newDatabase(server)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val registry =
            MigrationRegistry.build {
                kotlinWithoutTransaction("1", "waits") {
                    started.countDown()
                    check(release.await(30, TimeUnit.SECONDS)) { "the test did not release the migration" }
                }
            }
        val executor = Executors.newSingleThreadExecutor()
        try {
            val first = executor.submit<List<String>> { ShiftTestSupport.versions(Shift.configure(database, registry).migrate().applied) }
            assertTrue(started.await(30, TimeUnit.SECONDS), "the first runner never reached the migration")
            assertFailsWith<MigrationLockException> {
                Shift.configure(database, registry) { lockTimeout = Duration.ofMillis(200) }.migrate()
            }
            release.countDown()
            assertEquals(listOf("1"), first.get(30, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
        assertEquals(listOf(true), ShiftTestSupport.history(database).map { it.success })
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("servers")
    fun `an opted-out file with two statements fails as one implicit transaction and stays failed`(server: TestServer) {
        val database = newDatabase(server)
        val registry = MigrationRegistry.build { sql("db/shift-pg-no-tx-two") }
        val error = assertFailsWith<MigrationFailedException> { Shift.configure(database, registry).migrate() }
        assertEquals("1", error.migration.version.toString())
        val states = generateSequence<Throwable>(error) { it.cause }.filterIsInstance<SQLException>().map { it.sqlState }.toList()
        assertTrue("25001" in states, states.toString())
        assertEquals(listOf(false), ShiftTestSupport.history(database).map { it.success })
        assertEquals(emptyList(), indexState(database, "pg_two_id"))
        val tables =
            transaction(database) {
                exec("SELECT count(*) FROM pg_class WHERE relname = 'pg_two'") { rows ->
                    rows.next()
                    rows.getLong(1)
                }
            }
        assertEquals(0L, tables)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("servers")
    fun `the documented kotlin example builds an index outside a transaction`(server: TestServer) {
        val database = newDatabase(server)
        val registry =
            MigrationRegistry.build {
                kotlin("1", "orders") { exec("CREATE TABLE orders (id INT NOT NULL, customer_id INT NOT NULL)") }
                // readme:no-transaction-kotlin
                kotlinWithoutTransaction("12", "index orders by customer") {
                    exec("CREATE INDEX CONCURRENTLY orders_customer_id ON orders (customer_id)")
                }
                // readme:end
            }
        val result = Shift.configure(database, registry).migrate()
        assertEquals(listOf("1", "12"), ShiftTestSupport.versions(result.applied))
        assertEquals(listOf(true), indexState(database, "orders_customer_id"))
    }
}
