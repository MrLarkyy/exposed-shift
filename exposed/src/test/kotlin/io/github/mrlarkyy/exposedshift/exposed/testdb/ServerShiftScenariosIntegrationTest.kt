package io.github.mrlarkyy.exposedshift.exposed.testdb

import io.github.mrlarkyy.exposedshift.exposed.dialect.MigrationDialects
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.MigrationFailedException
import io.github.mrlarkyy.exposedshift.exposed.runner.Shift
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport
import io.github.mrlarkyy.exposedshift.exposed.scenario.ScenarioTarget
import io.github.mrlarkyy.exposedshift.exposed.scenario.ShiftScenarios
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Tag
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.sql.SQLException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The shared runner scenarios on the oldest and newest PostgreSQL, MySQL and MariaDB. Every scenario gets its own
 * database; MySQL and MariaDB databases accept several statements per call and store utf8mb4.
 */
@Tag("integration")
class ServerShiftScenariosIntegrationTest : ShiftScenarios() {
    override fun targets(): List<ScenarioTarget> =
        TestServer.all(TestDatabase.POSTGRESQL, TestDatabase.MYSQL, TestDatabase.MARIADB).map { server ->
            val postgres = server.database == TestDatabase.POSTGRESQL
            ScenarioTarget(server.toString(), transactionalDdl = postgres) {
                val name = "sc_" + UUID.randomUUID().toString().replace("-", "")
                if (postgres) {
                    TestDatabases.connectNewDatabase(server, name)
                } else {
                    TestDatabases.connectNewDatabase(server, name, allowMultiQueries = true, charset = "utf8mb4")
                }
            }
        }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `the declared transactional DDL matches the runner's view of the dialect`(target: ScenarioTarget) {
        val database = target.open()
        assertEquals(target.transactionalDdl, MigrationDialects.of(database).transactionalDdl)
    }

    fun postgresServers(): List<TestServer> = TestServer.all(TestDatabase.POSTGRESQL)

    fun mysqlFamilyServers(): List<TestServer> = TestServer.all(TestDatabase.MYSQL, TestDatabase.MARIADB)

    private fun newName() = "sc_" + UUID.randomUUID().toString().replace("-", "")

    @ParameterizedTest(name = "{0}")
    @MethodSource("postgresServers")
    fun `a statement that refuses a transaction block fails the migration and leaves nothing behind`(server: TestServer) {
        val database = TestDatabases.connectNewDatabase(server, newName())
        val registry =
            MigrationRegistry.build {
                kotlin("1", "table") { exec("CREATE TABLE indexed (id INT)") }
                kotlin("2", "concurrent index") { exec("CREATE INDEX CONCURRENTLY indexed_id ON indexed (id)") }
            }
        val error = assertFailsWith<MigrationFailedException> { Shift.configure(database, registry).migrate() }
        assertEquals("2", error.migration.version.toString())
        assertEquals(listOf(true), ShiftTestSupport.history(database).map { it.success })
        val indexes =
            transaction(database) {
                exec("SELECT indexname FROM pg_indexes WHERE indexname = 'indexed_id'") { rs ->
                    generateSequence { if (rs.next()) rs.getString(1) else null }.toList()
                }
            }
        assertEquals(emptyList(), indexes)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mysqlFamilyServers")
    fun `a script with several statements fails on a connection without allowMultiQueries and stays failed`(server: TestServer) {
        val database = TestDatabases.connectNewDatabase(server, newName())
        val registry = MigrationRegistry.build { sql("db/shift-run") }
        val error = assertFailsWith<MigrationFailedException> { Shift.configure(database, registry).migrate() }
        assertEquals("1", error.migration.version.toString())
        assertEquals(listOf(false), ShiftTestSupport.history(database).map { it.success })
        assertTrue(error.cause is SQLException)
        assertFalse(checkNotNull(error.message).contains("jdbc:"))
        assertFalse(ShiftTestSupport.thingsExist(database), "no statement of the file may have run")
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mysqlFamilyServers")
    fun `a description outside latin1 fails loudly in a latin1 database`(server: TestServer) {
        val database = TestDatabases.connectNewDatabase(server, newName(), charset = "latin1")
        val bodyRuns = AtomicInteger()
        val registry = MigrationRegistry.build { kotlin("1", "Привет 日本語 😀") { bodyRuns.incrementAndGet() } }
        val error = assertFailsWith<MigrationFailedException> { Shift.configure(database, registry).migrate() }
        assertFalse(checkNotNull(error.message).contains("jdbc:"))
        assertEquals(emptyList(), ShiftTestSupport.history(database))
        assertEquals(0, bodyRuns.get(), "the migration must not run when its history row cannot be written")
    }
}
