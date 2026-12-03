package io.github.mrlarkyy.exposedshift.exposed.testdb

import io.github.mrlarkyy.exposedshift.exposed.dialect.MigrationDialects
import io.github.mrlarkyy.exposedshift.exposed.scenario.ScenarioTarget
import io.github.mrlarkyy.exposedshift.exposed.scenario.ShiftScenarios
import org.junit.jupiter.api.Tag
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.util.UUID
import kotlin.test.assertEquals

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
}
