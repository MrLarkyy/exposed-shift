package io.github.mrlarkyy.exposedshift.testing

import io.github.mrlarkyy.exposedshift.exposed.testdb.TestDatabase
import io.github.mrlarkyy.exposedshift.exposed.testdb.TestDatabases
import io.github.mrlarkyy.exposedshift.exposed.testdb.TestServer
import org.junit.jupiter.api.Tag
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The drift scenarios on the oldest and newest PostgreSQL, MySQL and MariaDB. Every scenario gets its own database;
 * MySQL and MariaDB databases accept several statements per call and store utf8mb4.
 */
@Tag("integration")
class ServerSchemaDriftIntegrationTest : DriftScenarios() {
    override fun targets(): List<DriftTarget> =
        TestServer.all(TestDatabase.POSTGRESQL, TestDatabase.MYSQL, TestDatabase.MARIADB).map { server ->
            val postgres = server.database == TestDatabase.POSTGRESQL
            val sqlDir = if (postgres) "drift-server/postgresql" else "drift-server/mysql"
            DriftTarget(server.toString(), sqlDir) {
                val name = "dr_" + UUID.randomUUID().toString().replace("-", "")
                TestDatabases.connectNewDatabase(server, name, charset = if (postgres) null else "utf8mb4")
            }
        }

    fun postgresServers(): List<TestServer> = TestServer.all(TestDatabase.POSTGRESQL)

    @ParameterizedTest(name = "{0}")
    @MethodSource("postgresServers")
    fun `identity columns written by hand are not reported against the serial columns Exposed expects`(server: TestServer) {
        val database = TestDatabases.connectNewDatabase(server, "dr_" + UUID.randomUUID().toString().replace("-", ""))
        val report = SchemaDrift.check(database, DriftSupport.registry("db/drift-match"), DriftSupport.tables)
        assertTrue(report.isClean, report.toString())
    }

    fun mysqlServers(): List<TestServer> = TestServer.all(TestDatabase.MYSQL, TestDatabase.MARIADB)

    private fun newName(): String = "dr_" + UUID.randomUUID().toString().replace("-", "")

    private fun checkPostgres(
        server: TestServer,
        set: String,
        configure: SchemaDriftOptions.() -> Unit = {},
    ): SchemaDriftReport =
        SchemaDrift.check(
            TestDatabases.connectNewDatabase(server, newName()),
            DriftSupport.registry("db/drift-server/postgresql/$set"),
            DriftSupport.tables,
            configure,
        )

    @ParameterizedTest(name = "{0}")
    @MethodSource("postgresServers")
    fun `a changed size is reported with its type on PostgreSQL`(server: TestServer) {
        val report = checkPostgres(server, "changed-size")
        assertTrue(report.statements.any { it.contains("title") && it.contains(" TYPE ") }, report.toString())
        assertTrue(report.statements.any { it.contains("price") && it.contains(" TYPE ") }, report.toString())
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("postgresServers")
    fun `ignoreColumnTypes removes the type part of a changed size on PostgreSQL`(server: TestServer) {
        val report = checkPostgres(server, "changed-size") { ignoreColumnTypes("items.title", "items.price") }
        assertEquals(1, report.statements.size, report.toString())
        val statement = report.statements.single()
        assertTrue(statement.contains("price") && statement.contains("SET NOT NULL"), report.toString())
        assertFalse(statement.contains(" TYPE "), report.toString())
        assertFalse(statement.contains("title"), report.toString())
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("postgresServers")
    fun `ignoreColumns hides a changed size on PostgreSQL`(server: TestServer) {
        val report =
            checkPostgres(server, "changed-size") {
                ignoreColumns("items.price", "items.title")
                ignoreColumnTypes("items.price", "items.title")
            }
        assertTrue(report.statements.isEmpty(), report.toString())
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("postgresServers")
    fun `a quoted column is matched by its name without quotes on PostgreSQL`(server: TestServer) {
        DriftSupport.assertQuotedColumnsMatch(TestDatabases.connectNewDatabase(server, newName()))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("postgresServers")
    fun `columns that differ only in case are both compared on PostgreSQL`(server: TestServer) {
        DriftSupport.assertCaseVariantsAreNotMerged(
            TestDatabases.connectNewDatabase(server, newName()),
            TestDatabases.connectNewDatabase(server, newName()),
        )
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("postgresServers")
    fun `a table without columns has every declared column missing on PostgreSQL`(server: TestServer) {
        DriftSupport.assertTableWithoutColumnsIsReported(TestDatabases.connectNewDatabase(server, newName()))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("postgresServers")
    fun `a quoted mixed-case column must match its live name exactly on PostgreSQL`(server: TestServer) {
        DriftSupport.assertCaseOfQuotedColumnsIsKept(
            TestDatabases.connectNewDatabase(server, newName()),
            TestDatabases.connectNewDatabase(server, newName()),
        )
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("postgresServers")
    fun `an unquoted column matches only its lower-case live name on PostgreSQL`(server: TestServer) {
        DriftSupport.assertUnquotedColumnMatchesOnlyItsFoldedName(
            TestDatabases.connectNewDatabase(server, newName()),
            TestDatabases.connectNewDatabase(server, newName()),
            TestDatabases.connectNewDatabase(server, newName()),
        )
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("postgresServers")
    fun `a live table that differs only in case fails naming the declared table on PostgreSQL`(server: TestServer) {
        DriftSupport.assertTableInAnotherCaseIsNamed(
            TestDatabases.connectNewDatabase(server, newName()),
            TestDatabases.connectNewDatabase(server, newName()),
            "Cased_Items",
        )
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("postgresServers")
    fun `a column with a dot in its name is its own column on PostgreSQL`(server: TestServer) {
        DriftSupport.assertDottedColumnsMatch(TestDatabases.connectNewDatabase(server, newName()))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mysqlServers")
    fun `a backtick-quoted column is matched by its name without quotes on MySQL and MariaDB`(server: TestServer) {
        DriftSupport.assertBacktickedColumnsMatch(TestDatabases.connectNewDatabase(server, newName(), charset = "utf8mb4"))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("postgresServers")
    fun `ignoreColumnTypes keeps a changed default on PostgreSQL`(server: TestServer) {
        val report = checkPostgres(server, "changed-default") { ignoreColumnTypes("items.qty") }
        assertEquals(1, report.statements.size, report.toString())
        val statement = report.statements.single()
        assertTrue(statement.contains("qty") && statement.contains("SET DEFAULT"), report.toString())
        assertFalse(statement.contains(" TYPE "), report.toString())
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mysqlServers")
    fun `ignoreColumnTypes has no effect on a changed size on MySQL and MariaDB`(server: TestServer) {
        val database = TestDatabases.connectNewDatabase(server, newName(), charset = "utf8mb4")
        val registry = DriftSupport.registry("db/drift-server/mysql/changed-size")
        val report = SchemaDrift.check(database, registry, DriftSupport.tables) { ignoreColumnTypes("items.title", "items.price") }
        assertTrue(report.statements.any { it.contains("title") && it.contains("MODIFY COLUMN") }, report.toString())
        assertTrue(report.statements.any { it.contains("price") && it.contains("MODIFY COLUMN") }, report.toString())
    }
}
