package io.github.mrlarkyy.exposedshift.testing

import io.github.mrlarkyy.exposedshift.exposed.testdb.TestDatabase
import io.github.mrlarkyy.exposedshift.exposed.testdb.TestDatabases
import io.github.mrlarkyy.exposedshift.exposed.testdb.TestServer
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Tag
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Table names on PostgreSQL, MySQL and MariaDB: a declared table in another schema (another database on MySQL and
 * MariaDB) is compared there.
 */
@Tag("integration")
class ServerTableNamesIntegrationTest {
    fun servers(): List<TestServer> = TestServer.all(TestDatabase.POSTGRESQL, TestDatabase.MYSQL, TestDatabase.MARIADB)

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
    }
}
