package io.github.mrlarkyy.exposedshift.testing

import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SchemaDriftSqliteAttachedTest {
    @TempDir
    lateinit var directory: Path

    private val cleanItems =
        "CREATE TABLE attached.items (id INTEGER PRIMARY KEY, title VARCHAR(50) NOT NULL, qty INT NOT NULL DEFAULT 0)"

    private fun path(name: String): String = directory.resolve(name).toString().replace('\\', '/')

    private fun open(alias: String = "attached"): Database {
        val attached = path("attached.db")
        return Database.connect(
            "jdbc:sqlite:${path("main.db")}",
            driver = "org.sqlite.JDBC",
            setupConnection = { connection ->
                connection.createStatement().use { it.execute("ATTACH DATABASE '$attached' AS $alias") }
            },
        )
    }

    @Suppress("unused")
    private fun attachOnEveryConnection(): Database {
        // readme:attach-database
        val database =
            Database.connect(
                "jdbc:sqlite:main.db",
                driver = "org.sqlite.JDBC",
                setupConnection = { connection ->
                    connection.createStatement().use { it.execute("ATTACH DATABASE 'attached.db' AS attached") }
                },
            )
        // readme:end
        return database
    }

    private fun Database.run(vararg sql: String) = transaction(this) { sql.forEach { exec(it) } }

    private fun compare(
        database: Database,
        vararg tables: Table,
    ): SchemaDriftReport = SchemaDrift.compare(database, tables.toList())

    @Test
    fun `an attached table is found and clean`() {
        val database = open()
        database.run(cleanItems)
        val report = compare(database, DriftAttachedItems)
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `an attached table is compared with its own columns, not with a main table of the same name`() {
        val database = open()
        database.run(cleanItems, "CREATE TABLE main.items (id INTEGER PRIMARY KEY, other TEXT)")
        val report = compare(database, DriftAttachedItems)
        assertTrue(report.missingTables.isEmpty(), report.toString())
        assertTrue(report.missingColumns.isEmpty(), report.toString())
        assertTrue(report.unexpectedColumns.isEmpty(), report.toString())
        assertTrue(report.unexpectedTables.any { it.equals("items", ignoreCase = true) }, report.toString())
    }

    @Test
    fun `a missing and an unexpected column of an attached table are reported`() {
        val database = open()
        database.run("CREATE TABLE attached.items (id INTEGER PRIMARY KEY, title VARCHAR(50) NOT NULL, extra INT)")
        val report = compare(database, DriftAttachedItems)
        assertTrue(report.missingColumns.any { it.endsWith(".qty", ignoreCase = true) }, report.toString())
        assertTrue(report.unexpectedColumns.any { it.endsWith(".extra", ignoreCase = true) }, report.toString())
    }

    @Test
    fun `a changed default, type and nullability of an attached table are reported`() {
        val database = open()
        database.run("CREATE TABLE attached.items (id INTEGER PRIMARY KEY, title INTEGER, qty INT NOT NULL DEFAULT 5)")
        val report = compare(database, DriftAttachedItems)
        assertTrue(report.changedDefaults.any { it.contains("qty") }, report.toString())
        assertTrue(report.changedTypes.any { it.contains("title") }, report.toString())
        assertTrue(report.changedNullability.any { it.contains("title") }, report.toString())
    }

    @Test
    fun `an attached integer primary key is a rowid alias without type or nullability lines`() {
        val database = open()
        database.run(cleanItems)
        val report = compare(database, DriftAttachedItems)
        assertTrue(report.changedTypes.isEmpty() && report.changedNullability.isEmpty(), report.toString())
    }

    @Test
    fun `a table absent from the attached database is reported missing`() {
        val database = open()
        database.run("CREATE TABLE attached.other (id INTEGER PRIMARY KEY)")
        val report = compare(database, DriftAttachedItems)
        assertEquals(listOf("attached.items"), report.missingTables, report.toString())
    }

    @Test
    fun `a table of a schema that is not attached is reported missing`() {
        val report = compare(open(), DriftAttachedMissing)
        assertEquals(listOf("nowhere.items"), report.missingTables, report.toString())
    }

    @Test
    fun `a quoted table with a dot in an attached schema is compared`() {
        val database = open()
        database.run("CREATE TABLE attached.\"my.table\" (id INTEGER PRIMARY KEY, note INTEGER NOT NULL)")
        val report = compare(database, DriftAttachedDotted)
        assertTrue(report.missingTables.isEmpty(), report.toString())
        assertTrue(report.changedTypes.any { it.contains("note") }, report.toString())
    }

    @Test
    fun `the schema name is matched without regard to case`() {
        val database = open(alias = "Attached")
        database.run(cleanItems)
        val report = compare(database, DriftAttachedItems)
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `no statements are listed for an attached table`() {
        val database = open()
        database.run("CREATE TABLE attached.indexed (id INTEGER PRIMARY KEY, title VARCHAR(50) NOT NULL)")
        val report = compare(database, DriftAttachedIndexed)
        assertTrue(report.missingTables.isEmpty(), report.toString())
        assertTrue(report.statements.isEmpty(), report.toString())
    }

    @Test
    fun `an items table of main and one of the attached schema are compared separately`() {
        val database = open()
        database.run(cleanItems, "CREATE TABLE main.items (id INTEGER PRIMARY KEY, title VARCHAR(50) NOT NULL)")
        val report = compare(database, DriftMainItems, DriftAttachedItems)
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `a column missing from the attached items is not hidden by the main items`() {
        val database = open()
        database.run(
            "CREATE TABLE attached.items (id INTEGER PRIMARY KEY, title VARCHAR(50) NOT NULL)",
            "CREATE TABLE main.items (id INTEGER PRIMARY KEY, title VARCHAR(50) NOT NULL)",
        )
        val report = compare(database, DriftMainItems, DriftAttachedItems)
        assertEquals(1, report.missingColumns.size, report.toString())
        assertTrue(report.missingColumns.single().startsWith("attached.items."), report.toString())
        assertTrue(report.unexpectedTables.isEmpty(), report.toString())
    }

    @Test
    fun `an ignore entry names a table without its schema and applies to the table of that name in every schema`() {
        val database = open()
        database.run(
            "CREATE TABLE attached.items (id INTEGER PRIMARY KEY, title VARCHAR(50) NOT NULL, qty INT NOT NULL DEFAULT 0, extra INT)",
            "CREATE TABLE main.items (id INTEGER PRIMARY KEY, title VARCHAR(50) NOT NULL, extra INT)",
        )
        val tables = listOf(DriftMainItems, DriftAttachedItems)
        val report = SchemaDrift.compare(database, tables) { ignoreColumns("items.extra") }
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `an ignore entry for a live column of the attached items is accepted whatever the order of the tables`() {
        val database = open()
        database.run(
            "CREATE TABLE attached.items (id INTEGER PRIMARY KEY, title VARCHAR(50) NOT NULL, qty INT NOT NULL DEFAULT 0, extra INT)",
            "CREATE TABLE main.items (id INTEGER PRIMARY KEY, title VARCHAR(50) NOT NULL)",
        )
        val report =
            SchemaDrift.compare(database, listOf(DriftAttachedItems, DriftMainItems)) { ignoreColumns("items.extra") }
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `a migration that creates an attached table leaves no drift`() {
        val database = open()
        val registry =
            MigrationRegistry.build {
                kotlin("1", "create attached items") { exec(cleanItems) }
            }
        val report = SchemaDrift.check(database, registry, listOf(DriftAttachedItems))
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `check refuses an attached database that already has a declared table`() {
        val database = open()
        database.run(cleanItems)
        val registry = MigrationRegistry.build { kotlin("1", "noop") { } }
        val failure =
            assertFailsWith<IllegalStateException> {
                SchemaDrift.check(database, registry, listOf(DriftAttachedItems))
            }
        assertTrue(failure.message.orEmpty().contains("empty database"), failure.message)
    }

    @Test
    fun `check does not refuse an existing attached table that is ignored`() {
        val database = open()
        database.run(cleanItems)
        val registry = MigrationRegistry.build { kotlin("1", "noop") { } }
        val report = SchemaDrift.check(database, registry, listOf(DriftAttachedItems)) { ignoreTables("items") }
        assertTrue(report.isClean, report.toString())
    }
}
