package io.github.mrlarkyy.exposedshift.testing

import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.testdb.TestDatabase
import io.github.mrlarkyy.exposedshift.exposed.testdb.TestDatabases
import io.github.mrlarkyy.exposedshift.exposed.testdb.TestServer
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.migration.jdbc.MigrationUtils
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Table names on PostgreSQL, MySQL and MariaDB: a declared table in another schema (another database on MySQL and
 * MariaDB) is compared there.
 */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ServerTableNamesIntegrationTest {
    private var ledgerOwner: Database? = null

    fun servers(): List<TestServer> = TestServer.all(TestDatabase.POSTGRESQL, TestDatabase.MYSQL, TestDatabase.MARIADB)

    fun pgServers(): List<TestServer> = TestServer.all(TestDatabase.POSTGRESQL)

    fun backtickServers(): List<TestServer> = TestServer.all(TestDatabase.MYSQL, TestDatabase.MARIADB)

    @AfterEach
    fun dropLedger() {
        val owner = ledgerOwner ?: return
        ledgerOwner = null
        transaction(owner) { exec("DROP DATABASE IF EXISTS ledger") }
    }

    private fun newDatabase(server: TestServer): Database {
        val database = TestDatabases.connectNewDatabase(server, "dr_" + UUID.randomUUID().toString().replace("-", ""))
        transaction(database) {
            if (server.database == TestDatabase.POSTGRESQL) {
                exec("CREATE SCHEMA ledger")
            } else {
                exec("CREATE DATABASE IF NOT EXISTS ledger")
                exec("DROP TABLE IF EXISTS ledger.entries")
            }
        }
        if (server.database != TestDatabase.POSTGRESQL) ledgerOwner = database
        return database
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("servers")
    fun `a table in another schema is compared there and not reported missing`(server: TestServer) {
        val database = newDatabase(server)
        transaction(database) { exec("CREATE TABLE ledger.entries (id INT NOT NULL, note VARCHAR(50) NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftLedgerItems))
        assertEquals(emptyList(), report.missingTables, report.toString())
        assertEquals(emptyList(), report.missingColumns, report.toString())
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("servers")
    fun `check refuses a declared table that already exists in another schema`(server: TestServer) {
        val database = newDatabase(server)
        transaction(database) { exec("CREATE TABLE ledger.entries (id INT NOT NULL, note VARCHAR(50) NOT NULL)") }
        val error = assertFailsWith<IllegalStateException> { SchemaDrift.check(database, noopRegistry(), listOf(DriftLedgerItems)) }
        assertTrue(error.message.orEmpty().contains("empty database"), error.message)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("servers")
    fun `check does not refuse an ignored declared table in another schema`(server: TestServer) {
        val database = newDatabase(server)
        transaction(database) { exec("CREATE TABLE ledger.entries (id INT NOT NULL, note VARCHAR(50) NOT NULL)") }
        val report = SchemaDrift.check(database, noopRegistry(), listOf(DriftLedgerItems)) { ignoreTables("entries") }
        assertEquals(emptyList(), report.missingTables, report.toString())
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("servers")
    fun `check does not refuse when the other schema lacks the declared table`(server: TestServer) {
        val database = newDatabase(server)
        val report = SchemaDrift.check(database, noopRegistry(), listOf(DriftLedgerItems))
        assertEquals(1, report.missingTables.size, report.toString())
    }

    private fun noopRegistry() = MigrationRegistry.build { kotlin("1", "noop") { } }

    @ParameterizedTest(name = "{0}")
    @MethodSource("servers")
    fun `a missing column of a table in another schema is reported`(server: TestServer) {
        val database = newDatabase(server)
        transaction(database) { exec("CREATE TABLE ledger.entries (id INT NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftLedgerItems))
        assertEquals(emptyList(), report.missingTables, report.toString())
        assertTrue(report.missingColumns.any { it.endsWith(".note", ignoreCase = true) }, report.toString())
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("servers")
    fun `a table that is not in the other schema is reported missing`(server: TestServer) {
        val database = newDatabase(server)
        transaction(database) { exec("CREATE TABLE entries (id INT NOT NULL, note VARCHAR(50) NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftLedgerItems))
        assertEquals(1, report.missingTables.size, report.toString())
        assertTrue(report.missingTables.single().endsWith("entries", ignoreCase = true), report.toString())
        assertTrue(report.unexpectedTables.any { it.endsWith("entries", ignoreCase = true) }, report.toString())
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("servers")
    fun `columns of a look-alike table are not read as columns of an underscore table`(server: TestServer) {
        val database = newDatabase(server)
        transaction(database) {
            exec("CREATE TABLE a_b (id INT NOT NULL)")
            exec("CREATE TABLE aXb (id INT NOT NULL, extra VARCHAR(50) NOT NULL)")
        }
        val report = SchemaDrift.compare(database, listOf(DriftUnderscore))
        assertTrue(report.missingColumns.any { it.endsWith(".note", ignoreCase = true) }, report.toString())
        assertTrue(report.unexpectedColumns.none { it.contains("extra", ignoreCase = true) }, report.toString())
        assertTrue(report.statements.none { it.contains("extra", ignoreCase = true) }, report.toString())
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("servers")
    fun `exposed reads the columns of a look-alike table as columns of an underscore table`(server: TestServer) {
        val database = newDatabase(server)
        val statements =
            transaction(database) {
                exec("CREATE TABLE a_b (id INT NOT NULL, note VARCHAR(50) NOT NULL)")
                exec("CREATE TABLE aXb (id INT NOT NULL, extra VARCHAR(50) NOT NULL)")
                MigrationUtils.statementsRequiredForDatabaseMigration(DriftUnderscore, withLogs = false)
            }
        assertTrue(
            statements.any { it.contains("DROP COLUMN", ignoreCase = true) && it.contains("extra", ignoreCase = true) },
            "Exposed ${System.getProperty("exposedShift.expectedExposedVersion")} changed the metadata read; " +
                "revisit LiveSchema.columns/dropsAbsentColumn and the README note. Statements: $statements",
        )
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("backtickServers")
    fun `exposed cannot read a table declared with backticks`(server: TestServer) {
        val database = newDatabase(server)
        val changed =
            "Exposed ${System.getProperty("exposedShift.expectedExposedVersion")} changed the metadata read; " +
                "revisit LiveSchema.columns/dropsAbsentColumn and the README note."
        val read = {
            transaction(database) {
                exec("CREATE TABLE `ticks` (id INT NOT NULL, note VARCHAR(50) NOT NULL)")
                MigrationUtils.statementsRequiredForDatabaseMigration(DriftBacktick, withLogs = false)
            }
        }
        if (server.database == TestDatabase.MARIADB) {
            assertFailsWith<IllegalStateException>(changed) { read() }
        } else {
            assertEquals(emptyList(), read(), changed)
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("pgServers")
    fun `a clean table with a dot in its quoted name is clean`(server: TestServer) {
        val database = newDatabase(server)
        transaction(database) { exec("CREATE TABLE \"my.table\" (id INT NOT NULL PRIMARY KEY, note VARCHAR(50) NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftDottedName))
        assertEquals(emptyList(), report.missingTables, report.toString())
        assertEquals(emptyList(), report.missingColumns, report.toString())
        assertEquals(emptyList(), report.unexpectedColumns, report.toString())
        assertEquals(emptyList(), report.unexpectedTables, report.toString())
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("pgServers")
    fun `a missing column of a table with a dot in its quoted name is reported`(server: TestServer) {
        val database = newDatabase(server)
        transaction(database) { exec("CREATE TABLE \"my.table\" (id INT NOT NULL PRIMARY KEY)") }
        val report = SchemaDrift.compare(database, listOf(DriftDottedName))
        assertEquals(emptyList(), report.missingTables, report.toString())
        assertTrue(report.missingColumns.any { it.endsWith(".note", ignoreCase = true) }, report.toString())
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("pgServers")
    fun `an absent table with a dot in its quoted name is reported missing under its declared name`(server: TestServer) {
        val report = SchemaDrift.compare(newDatabase(server), listOf(DriftDottedName))
        assertEquals(1, report.missingTables.size, report.toString())
        assertTrue(report.missingTables.single().contains("my.table"), report.toString())
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("backtickServers")
    fun `a clean table with a dot in its backtick name is clean`(server: TestServer) {
        val database = newDatabase(server)
        transaction(database) { exec("CREATE TABLE `my.table` (id INT NOT NULL, note VARCHAR(50) NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftBacktickDotted))
        assertEquals(emptyList(), report.missingTables, report.toString())
        assertEquals(emptyList(), report.missingColumns, report.toString())
        assertEquals(emptyList(), report.unexpectedColumns, report.toString())
        assertEquals(emptyList(), report.unexpectedTables, report.toString())
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("backtickServers")
    fun `a missing column of a table with a dot in its backtick name is reported`(server: TestServer) {
        val database = newDatabase(server)
        transaction(database) { exec("CREATE TABLE `my.table` (id INT NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftBacktickDotted))
        assertEquals(emptyList(), report.missingTables, report.toString())
        assertTrue(report.missingColumns.any { it.endsWith(".note", ignoreCase = true) }, report.toString())
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("backtickServers")
    fun `an absent table with a dot in its backtick name is reported missing under its declared name`(server: TestServer) {
        val report = SchemaDrift.compare(newDatabase(server), listOf(DriftBacktickDotted))
        assertEquals(1, report.missingTables.size, report.toString())
        assertTrue(report.missingTables.single().contains("my.table"), report.toString())
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("backtickServers")
    fun `a clean table declared with backticks is clean`(server: TestServer) {
        val database = newDatabase(server)
        transaction(database) { exec("CREATE TABLE `ticks` (id INT NOT NULL, note VARCHAR(50) NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftBacktick))
        assertEquals(emptyList(), report.missingTables, report.toString())
        assertEquals(emptyList(), report.missingColumns, report.toString())
        assertEquals(emptyList(), report.unexpectedColumns, report.toString())
        assertEquals(emptyList(), report.unexpectedTables, report.toString())
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("backtickServers")
    fun `a missing and an extra column of a table declared with backticks are reported`(server: TestServer) {
        val database = newDatabase(server)
        transaction(database) { exec("CREATE TABLE `ticks` (id INT NOT NULL, extra VARCHAR(50) NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftBacktick))
        assertTrue(report.missingColumns.any { it.endsWith(".note", ignoreCase = true) }, report.toString())
        assertTrue(report.unexpectedColumns.any { it.endsWith(".extra", ignoreCase = true) }, report.toString())
        assertEquals(emptyList(), report.missingTables, report.toString())
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("backtickServers")
    fun `a missing table declared with backticks is reported missing and named`(server: TestServer) {
        val database = newDatabase(server)
        val report = SchemaDrift.compare(database, listOf(DriftBacktick))
        assertEquals(1, report.missingTables.size, report.toString())
        assertTrue(report.missingTables.single().contains("ticks"), report.toString())
        val failure = assertFailsWith<AssertionError> { report.assertNoDrift() }
        assertTrue(failure.message.orEmpty().contains("ticks"), failure.toString())
    }
}
