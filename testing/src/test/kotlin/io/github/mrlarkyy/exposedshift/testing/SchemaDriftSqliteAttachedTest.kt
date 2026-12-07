package io.github.mrlarkyy.exposedshift.testing

import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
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
    fun `a migration that creates an attached table leaves no drift`() {
        val database = open()
        val registry =
            MigrationRegistry.build {
                kotlin("1", "create attached items") { exec(cleanItems) }
            }
        val report = SchemaDrift.check(database, registry, listOf(DriftAttachedItems))
        assertTrue(report.isClean, report.toString())
    }
}
