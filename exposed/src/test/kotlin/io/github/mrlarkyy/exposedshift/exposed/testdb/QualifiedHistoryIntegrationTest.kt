package io.github.mrlarkyy.exposedshift.exposed.testdb

import io.github.mrlarkyy.exposedshift.exposed.dialect.MigrationDialects
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.lock.MigrationLock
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
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Proves a schema-qualified history table against real servers, each in the oldest and the newest supported version:
 * a PostgreSQL schema, or a second MySQL or MariaDB database, holds the history table while the migrations run in the
 * connection's own schema or database.
 */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class QualifiedHistoryIntegrationTest {
    fun servers(): List<TestServer> = TestServer.all(TestDatabase.POSTGRESQL, TestDatabase.MYSQL, TestDatabase.MARIADB)

    fun mysqlFamilyServers(): List<TestServer> = TestServer.all(TestDatabase.MYSQL, TestDatabase.MARIADB)

    /** A connection to a new database [current], an extra schema or database [other] and a fresh history table name. */
    private class Case(
        val database: Database,
        val current: String,
        val currentSchema: String,
        val other: String,
        val table: String,
    ) {
        val things = "things_$table"
        val qualified = "$other.$table"
        val equivalent = "$currentSchema.$table"

        fun shift(
            registry: MigrationRegistry,
            historyTable: String = qualified,
            timeout: Duration? = null,
        ): Shift =
            Shift.configure(database, registry) {
                this.historyTable = historyTable
                if (timeout != null) lockTimeout = timeout
            }

        fun lock(historyTable: String): MigrationLock =
            MigrationDialects.of(database).lockFactory.create(database, HistoryTableName.of(historyTable))

        fun history(historyTable: String = qualified) = ShiftTestSupport.history(database, HistoryTableName.of(historyTable))

        /** The schemas that hold a table named [name], lower case. */
        fun schemasOf(name: String): List<String> =
            transaction(database) {
                val found = mutableListOf<String>()
                exec("SELECT table_schema FROM information_schema.tables WHERE table_name = '$name'") { rows ->
                    while (rows.next()) found += rows.getString(1).lowercase()
                }
                found.sorted()
            }

        fun registry(vararg versions: String): MigrationRegistry =
            MigrationRegistry.build {
                versions.forEach { version ->
                    kotlin(version, "step $version") { exec("CREATE TABLE ${things}_$version (id INT)") }
                }
            }

        /** A fresh lock can be taken on [historyTable], so nothing held it back. */
        fun assertReleased(historyTable: String) {
            val lock = lock(historyTable)
            assertTrue(lock.acquire(200.milliseconds), "the lock of $historyTable was still held")
            lock.release()
        }
    }

    private fun case(
        server: TestServer,
        createOther: Boolean = true,
    ): Case {
        val suffix = java.lang.Long.toHexString(UUID.randomUUID().mostSignificantBits)
        val current = "shift_q_$suffix"
        val other = "shift_o_$suffix"
        val database = TestDatabases.connectNewDatabase(server, current)
        val postgres = server.database == TestDatabase.POSTGRESQL
        if (createOther) transaction(database) { exec(if (postgres) "CREATE SCHEMA $other" else "CREATE DATABASE $other") }
        return Case(database, current, if (postgres) "public" else current, other, "h_$suffix")
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("servers")
    fun `the history table lives in its schema, a rerun reads it without the lock and a new migration gets the next rank`(
        server: TestServer,
    ) {
        val case = case(server)
        case.shift(case.registry("1", "2")).migrate()
        assertEquals(listOf(case.other), case.schemasOf(case.table))
        assertEquals(listOf(case.currentSchema), case.schemasOf("${case.things}_1"))
        assertEquals(listOf(case.currentSchema), case.schemasOf("${case.things}_2"))
        assertEquals(listOf(1, 2), case.history().map { it.installedRank })

        val holder = case.lock(case.qualified)
        assertTrue(holder.acquire(5.seconds))
        try {
            val rerun = case.shift(case.registry("1", "2"), timeout = Duration.ofMillis(300)).migrate()
            assertTrue(rerun.applied.isEmpty())
        } finally {
            holder.release()
        }
        case.shift(case.registry("1", "2", "3")).migrate()
        assertEquals(listOf(1, 2, 3), case.history().map { it.installedRank })
        assertEquals(listOf(case.other), case.schemasOf(case.table))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("servers")
    fun `a tampered checksum in the qualified table is refused`(server: TestServer) {
        val case = case(server)
        case.shift(case.registry("1")).migrate()
        transaction(case.database) {
            exec(
                "UPDATE ${case.qualified} SET checksum = CONCAT(SUBSTRING(checksum, 1, 66), " +
                    "CASE WHEN SUBSTRING(checksum, 67, 1) = '0' THEN '1' ELSE '0' END)",
            )
        }
        assertFailsWith<MigrationValidationException> { case.shift(case.registry("1")).migrate() }
        assertFailsWith<MigrationValidationException> { case.shift(case.registry("1", "2")).migrate() }
        assertEquals(listOf(case.other), case.schemasOf(case.table))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("servers")
    fun `the lock is scoped by the qualifier`(server: TestServer) {
        val case = case(server)
        val registry = case.registry("1")
        val qualifiedHolder = case.lock(case.qualified)
        assertTrue(qualifiedHolder.acquire(5.seconds))
        try {
            assertFailsWith<MigrationLockException> { case.shift(registry, timeout = Duration.ofMillis(300)).migrate() }
            assertTrue(case.schemasOf(case.table).isEmpty(), "the history table must not be created without the lock")
        } finally {
            qualifiedHolder.release()
        }

        val unqualifiedHolder = case.lock(case.table)
        assertTrue(unqualifiedHolder.acquire(5.seconds))
        try {
            case.shift(registry, timeout = Duration.ofMillis(300)).migrate()
            assertEquals(listOf(case.other), case.schemasOf(case.table))
        } finally {
            unqualifiedHolder.release()
        }
        case.assertReleased(case.qualified)
        case.assertReleased(case.table)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("servers")
    fun `a qualifier naming the current schema is the unqualified table and the unqualified lock`(server: TestServer) {
        val case = case(server)
        val registry = case.registry("1")
        val holder = case.lock(case.table)
        assertTrue(holder.acquire(5.seconds))
        try {
            assertFailsWith<MigrationLockException> {
                case.shift(registry, case.equivalent, Duration.ofMillis(300)).migrate()
            }
        } finally {
            holder.release()
        }
        case.shift(registry, historyTable = case.table).migrate()
        assertEquals(listOf(case.currentSchema), case.schemasOf(case.table))

        val result = case.shift(registry, case.equivalent, Duration.ofMillis(300)).migrate()
        assertTrue(result.applied.isEmpty())
        assertEquals(listOf(1), case.history(case.equivalent).map { it.installedRank })
        assertEquals(listOf(case.currentSchema), case.schemasOf(case.table))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mysqlFamilyServers")
    fun `a failed migration leaves a failed row in the qualified table and repair removes it`(server: TestServer) {
        val case = case(server)
        val failing = MigrationRegistry.build { kotlin("1", "broken") { error("boom") } }
        assertFailsWith<MigrationFailedException> { case.shift(failing).migrate() }
        assertEquals(listOf(false), case.history().map { it.success })
        assertEquals(listOf(case.other), case.schemasOf(case.table))
        assertFailsWith<MigrationValidationException> { case.shift(failing).migrate() }

        case.shift(failing).repair("1")
        assertTrue(case.history().isEmpty())
        case.shift(case.registry("1")).migrate()
        assertEquals(listOf(true), case.history().map { it.success })
        case.assertReleased(case.qualified)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("servers")
    fun `a missing schema fails with a clear message and leaves no lock`(server: TestServer) {
        val case = case(server, createOther = false)
        val error = assertFailsWith<IllegalStateException> { case.shift(case.registry("1")).migrate() }
        val message = assertNotNull(error.message)
        assertTrue(case.qualified in message && case.other in message, message)
        assertFalse("jdbc:" in message, message)
        assertTrue(case.schemasOf("${case.things}_1").isEmpty())
        case.assertReleased(case.qualified)
    }
}
