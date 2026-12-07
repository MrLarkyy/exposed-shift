package io.github.mrlarkyy.exposedshift.exposed.testdb

import io.github.mrlarkyy.exposedshift.exposed.dialect.MigrationDialects
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistoryTable
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.MigrationFailedException
import io.github.mrlarkyy.exposedshift.exposed.runner.Shift
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport
import io.github.mrlarkyy.exposedshift.exposed.scenario.ScenarioTarget
import io.github.mrlarkyy.exposedshift.exposed.scenario.ShiftScenarios
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Tag
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The shared runner scenarios on the oldest and newest PostgreSQL, MySQL and MariaDB. Every scenario gets its own
 * database; MySQL and MariaDB databases store utf8mb4 and are opened without `allowMultiQueries`.
 */
@Tag("integration")
class ServerShiftScenariosIntegrationTest : ShiftScenarios() {
    override fun targets(): List<ScenarioTarget> =
        TestServer.all(TestDatabase.POSTGRESQL, TestDatabase.MYSQL, TestDatabase.MARIADB).map { server ->
            val postgres = server.database == TestDatabase.POSTGRESQL
            ScenarioTarget(server.toString(), transactionalDdl = postgres) {
                val name = "sc_" + UUID.randomUUID().toString().replace("-", "")
                TestDatabases.connectNewDatabase(server, name, charset = if (postgres) null else "utf8mb4")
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

    fun mariadbServers(): List<TestServer> = TestServer.all(TestDatabase.MARIADB)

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
    @MethodSource("postgresServers")
    fun `a history in another schema of the search path is not mistaken for the history of the current schema`(server: TestServer) {
        val name = newName()
        val database = TestDatabases.connectNewDatabase(server, name)
        val counter = AtomicInteger()
        val registry = MigrationRegistry.build { kotlin("1", "counted") { counter.incrementAndGet() } }
        assertEquals(listOf("1"), ShiftTestSupport.versions(Shift.configure(database, registry).migrate().applied))
        transaction(database) {
            exec("CREATE SCHEMA tenant")
            exec("ALTER DATABASE \"$name\" SET search_path = tenant, public")
        }
        val result = Shift.configure(database, registry).migrate()
        assertEquals(listOf("1"), ShiftTestSupport.versions(result.applied))
        assertEquals(2, counter.get())
        val tenantRows =
            transaction(database) {
                exec("SELECT count(*) FROM tenant.schema_history") { rows ->
                    rows.next()
                    rows.getInt(1)
                }
            }
        assertEquals(2, tenantRows, "the marker and migration 1")
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mysqlFamilyServers")
    fun `a script with several statements runs on a connection without allowMultiQueries`(server: TestServer) {
        val database = TestDatabases.connectNewDatabase(server, newName())
        val registry = MigrationRegistry.build { sql("db/shift-run") }
        assertEquals(listOf("1", "2"), ShiftTestSupport.versions(Shift.configure(database, registry).migrate().applied))
        assertTrue(ShiftTestSupport.thingsExist(database))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mysqlFamilyServers")
    fun `quotes, comments and executable comments do not end a statement early`(server: TestServer) {
        val database = TestDatabases.connectNewDatabase(server, newName())
        val registry = MigrationRegistry.build { sql("db/shift-mysql-quirks") }
        Shift.configure(database, registry).migrate()
        val notes =
            transaction(database) {
                exec("SELECT note FROM quirks ORDER BY id") { rows ->
                    generateSequence { if (rows.next()) rows.getString(1) else null }.toList()
                }
            }
        assertEquals(listOf("a;b", "it's", "back\\slash;", "dq;x"), notes)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mysqlFamilyServers")
    fun `a stored procedure with a body runs on a connection without allowMultiQueries`(server: TestServer) {
        val database = TestDatabases.connectNewDatabase(server, newName())
        val registry = MigrationRegistry.build { sql("db/shift-mysql-procedure") }
        assertEquals(listOf("1"), ShiftTestSupport.versions(Shift.configure(database, registry).migrate().applied))
        val procedures =
            transaction(database) {
                exec("SELECT routine_name FROM information_schema.routines WHERE routine_schema = DATABASE()") { rows ->
                    generateSequence { if (rows.next()) rows.getString(1).lowercase() else null }.toList()
                }
            }
        assertEquals(listOf("add_logged"), procedures)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mysqlFamilyServers")
    fun `stored programs created under the delimiter command are applied once`(server: TestServer) {
        val database = TestDatabases.connectNewDatabase(server, newName())
        val registry = MigrationRegistry.build { sql("db/shift-mysql-delimiter") }
        assertEquals(listOf("1"), ShiftTestSupport.versions(Shift.configure(database, registry).migrate().applied))
        val routines = names(database, "SELECT routine_name FROM information_schema.routines WHERE routine_schema = DATABASE()")
        assertEquals(listOf("add_delimited", "twice"), routines.sorted())
        assertEquals(
            listOf("delimited_audit"),
            names(database, "SELECT trigger_name FROM information_schema.triggers WHERE trigger_schema = DATABASE()"),
        )
        assertEquals(
            listOf("delimited_cleanup"),
            names(database, "SELECT event_name FROM information_schema.events WHERE event_schema = DATABASE()"),
        )
        assertEquals(listOf("inserted 1", "inserted 2"), names(database, "SELECT message FROM delimited_log ORDER BY id"))
        assertEquals(listOf("a;b // c", "two"), names(database, "SELECT note FROM delimited ORDER BY id"))
        assertEquals(emptyList(), Shift.configure(database, registry).migrate().applied)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mysqlFamilyServers")
    fun `a mysqldump style script with executable comments is applied`(server: TestServer) {
        val database = TestDatabases.connectNewDatabase(server, newName())
        val registry = MigrationRegistry.build { sql("db/shift-mysql-dump-delimiter") }
        assertEquals(listOf("1"), ShiftTestSupport.versions(Shift.configure(database, registry).migrate().applied))
        assertEquals(listOf("x;y"), names(database, "SELECT note FROM dumped WHERE id = 7"))
        val routines = names(database, "SELECT routine_name FROM information_schema.routines WHERE routine_schema = DATABASE()")
        assertEquals(listOf("dump_proc"), routines.map { it.lowercase() })
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mysqlFamilyServers")
    fun `a failing piece of a delimiter script is located exactly and the earlier pieces stay`(server: TestServer) {
        val database = TestDatabases.connectNewDatabase(server, newName())
        val registry = MigrationRegistry.build { sql("db/shift-mysql-delimiter-failing") }
        val error = assertFailsWith<MigrationFailedException> { Shift.configure(database, registry).migrate() }
        assertEquals("V1__failing.sql", error.fileName)
        assertEquals(5, error.line)
        val routines = names(database, "SELECT routine_name FROM information_schema.routines WHERE routine_schema = DATABASE()")
        assertEquals(listOf("keep_me"), routines)
        assertEquals(listOf(false), ShiftTestSupport.history(database).map { it.success }.takeLast(1))
        assertEquals(listOf("1"), Shift.configure(database, registry).failedVersions().map { it.toString() })
        Shift.configure(database, registry).repair("1")
        assertEquals(emptyList(), Shift.configure(database, registry).failedVersions().map { it.toString() })
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mysqlFamilyServers")
    fun `a malformed delimiter command fails before anything runs or is recorded`(server: TestServer) {
        val database = TestDatabases.connectNewDatabase(server, newName())
        val registry = MigrationRegistry.build { sql("db/shift-mysql-delimiter-malformed") }
        val error = assertFailsWith<MigrationFailedException> { Shift.configure(database, registry).migrate() }
        assertTrue("was NOT started" in error.message.orEmpty(), error.message)
        assertTrue("line 3" in error.message.orEmpty(), error.message)
        assertEquals("V1__malformed.sql", error.fileName)
        assertEquals(3, error.line)
        assertEquals(emptyList(), ShiftTestSupport.history(database).filter { !it.success })
        assertEquals(emptyList(), Shift.configure(database, registry).failedVersions().map { it.toString() })
        assertEquals(
            emptyList(),
            names(database, "SELECT table_name FROM information_schema.tables WHERE table_name = 'delimiter_malformed'"),
        )
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mariadbServers")
    fun `a compound block under a custom delimiter runs on MariaDB`(server: TestServer) {
        val database = TestDatabases.connectNewDatabase(server, newName())
        val registry = MigrationRegistry.build { sql("db/shift-mariadb-delimiter-compound") }
        assertEquals(listOf("1"), ShiftTestSupport.versions(Shift.configure(database, registry).migrate().applied))
        assertEquals(listOf("1", "2"), names(database, "SELECT id FROM delimiter_compound ORDER BY id"))
    }

    private fun names(
        database: Database,
        query: String,
    ): List<String> =
        transaction(database) {
            exec(query) { rows -> generateSequence { if (rows.next()) rows.getString(1) else null }.toList() }
        }.orEmpty()

    @ParameterizedTest(name = "{0}")
    @MethodSource("mariadbServers")
    fun `an anonymous compound block and an IF block run as one statement on MariaDB`(server: TestServer) {
        val database = TestDatabases.connectNewDatabase(server, newName())
        val registry = MigrationRegistry.build { sql("db/shift-mariadb-compound") }
        assertEquals(listOf("1", "2"), ShiftTestSupport.versions(Shift.configure(database, registry).migrate().applied))
        val rows =
            transaction(database) {
                exec("SELECT id FROM compound_if") { rows -> generateSequence { if (rows.next()) rows.getInt(1) else null }.toList() }
            }
        assertEquals(listOf(2), rows)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mysqlFamilyServers")
    fun `a new history table in a latin1 database stores a description outside latin1`(server: TestServer) {
        val description = "Привет 日本語 😀"
        val database = TestDatabases.connectNewDatabase(server, newName(), charset = "latin1")
        val bodyRuns = AtomicInteger()
        val registry = MigrationRegistry.build { kotlin("1", description) { bodyRuns.incrementAndGet() } }
        Shift.configure(database, registry).migrate()
        assertEquals(description, storedDescription(database))
        assertEquals(1, bodyRuns.get())
        assertEquals(listOf("utf8mb4_bin", "utf8mb4"), historyCharacterSet(database))
        Shift.configure(database, registry).migrate()
        assertEquals(1, bodyRuns.get(), "a second run must not apply the migration again")
        assertEquals(description, storedDescription(database))
    }

    private fun storedDescription(database: Database): String {
        val entry = ShiftTestSupport.history(database).single()
        return entry.migration.description
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mysqlFamilyServers")
    fun `an existing history table keeps its character set and its limitation`(server: TestServer) {
        val database = TestDatabases.connectNewDatabase(server, newName(), charset = "latin1")
        transaction(database) { SchemaUtils.create(SchemaHistoryTable(HistoryTableName.DEFAULT)) }
        val before = historyDefinition(database)
        val bodyRuns = AtomicInteger()
        val plain = MigrationRegistry.build { kotlin("1", "plain") { bodyRuns.incrementAndGet() } }
        Shift.configure(database, plain).migrate()
        assertEquals(1, bodyRuns.get())
        assertEquals(before, historyDefinition(database))
        assertTrue(checkNotNull(historyCharacterSet(database)[1]).startsWith("latin1"))

        val wide =
            MigrationRegistry.build {
                kotlin("1", "plain") { bodyRuns.incrementAndGet() }
                kotlin("2", "Привет 😀") { bodyRuns.incrementAndGet() }
            }
        val error = assertFailsWith<MigrationFailedException> { Shift.configure(database, wide).migrate() }
        assertFalse(checkNotNull(error.message).contains("jdbc:"))
        assertEquals(1, bodyRuns.get(), "the migration must not run when its history row cannot be written")
        assertEquals(listOf("1"), ShiftTestSupport.history(database).map { it.migration.version.toString() })
        assertEquals(before, historyDefinition(database))
    }

    private fun historyDefinition(database: Database): List<String> =
        transaction(database) {
            exec("SHOW CREATE TABLE schema_history") { rs ->
                check(rs.next()) { "SHOW CREATE TABLE returned no row" }
                listOf(rs.getString(2))
            }.orEmpty() + historyCharacterSet(database)
        }

    /** The table collation of `schema_history` and the character set of its `description` column. */
    private fun historyCharacterSet(database: Database): List<String> =
        transaction(database) {
            val collation =
                exec(
                    "SELECT TABLE_COLLATION FROM information_schema.TABLES " +
                        "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'schema_history'",
                ) { rs ->
                    check(rs.next()) { "schema_history is missing from information_schema.TABLES" }
                    rs.getString(1)
                }
            val characterSet =
                exec(
                    "SELECT CHARACTER_SET_NAME FROM information_schema.COLUMNS " +
                        "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'schema_history' " +
                        "AND COLUMN_NAME = 'description'",
                ) { rs ->
                    check(rs.next()) { "schema_history.description is missing from information_schema.COLUMNS" }
                    rs.getString(1)
                }
            listOf(checkNotNull(collation), checkNotNull(characterSet))
        }
}
