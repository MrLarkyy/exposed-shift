package io.github.mrlarkyy.exposedshift.testing

import io.github.mrlarkyy.exposedshift.exposed.testdb.TestDatabase
import io.github.mrlarkyy.exposedshift.exposed.testdb.TestDatabases
import io.github.mrlarkyy.exposedshift.exposed.testdb.TestServer
import org.junit.jupiter.api.Tag
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.util.UUID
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
            DriftTarget(server.toString(), sqlDir, reportsChangedDefault = true) {
                val name = "dr_" + UUID.randomUUID().toString().replace("-", "")
                if (postgres) {
                    TestDatabases.connectNewDatabase(server, name)
                } else {
                    TestDatabases.connectNewDatabase(server, name, allowMultiQueries = true, charset = "utf8mb4")
                }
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
}
