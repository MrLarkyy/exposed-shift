package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SchemaDriftSqliteTest {
    @TempDir
    lateinit var directory: Path

    private fun newDatabase(): Database =
        Database.connect("jdbc:sqlite:${directory.resolve("drift.db").toString().replace('\\', '/')}", driver = "org.sqlite.JDBC")

    private fun createSchema(
        database: Database,
        withQty: Boolean = true,
        qty: String = "qty INT DEFAULT 0 NOT NULL",
    ) {
        val statements =
            listOf(
                "CREATE TABLE users (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, email VARCHAR(100) NOT NULL)",
                "CREATE UNIQUE INDEX users_email_unique ON users (email)",
                "CREATE TABLE items (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, user_id INT NOT NULL, title VARCHAR(50) NOT NULL, " +
                    "body TEXT NULL, active BOOLEAN DEFAULT 1 NOT NULL, price DECIMAL(10, 2) NOT NULL" +
                    (if (withQty) ", $qty" else "") +
                    ", CONSTRAINT fk_items_user_id__id FOREIGN KEY (user_id) REFERENCES users(id))",
            )
        transaction(database) { statements.forEach { exec(it) } }
    }

    @Test
    fun `compare is clean for a matching schema, twice`() {
        val database = newDatabase()
        createSchema(database)
        val first = SchemaDrift.compare(database, DriftSupport.tables)
        assertTrue(first.isClean, first.toString())
        SchemaDrift.compare(database, DriftSupport.tables).assertNoDrift()
    }

    @Test
    fun `compare names a missing column`() {
        val database = newDatabase()
        createSchema(database, withQty = false)
        val report = SchemaDrift.compare(database, DriftSupport.tables)
        assertEquals(listOf("items.qty"), report.missingColumns.map { it.lowercase() }, report.toString())
    }

    @Test
    fun `a changed column default is reported with table and column`() {
        val database = newDatabase()
        createSchema(database, qty = "qty INT DEFAULT 1 NOT NULL")
        val report = SchemaDrift.compare(database, DriftSupport.tables)
        assertFalse(report.isClean)
        val text = report.toString()
        assertTrue(text.contains("Changed column defaults (1):"), text)
        assertTrue(text.contains("\"items.qty\": database \"1\", tables \"0\""), text)
    }

    @Test
    fun `check fails on a migration whose default differs`() {
        val report =
            SchemaDrift.check(newDatabase(), DriftSupport.registry("db/drift-changed-default-sqlite"), DriftSupport.tables)
        val error = assertFailsWith<AssertionError> { report.assertNoDrift() }
        assertTrue(error.message.orEmpty().contains("items.qty"), error.message)
    }

    @Test
    fun `ignoreColumns hides a changed default`() {
        val database = newDatabase()
        createSchema(database, qty = "qty INT DEFAULT 1 NOT NULL")
        val report = SchemaDrift.compare(database, DriftSupport.tables) { ignoreColumns("items.qty") }
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `a changed default is found whatever the case of the column name`() {
        val database = newDatabase()
        createSchema(database, qty = "QTY INT DEFAULT 1 NOT NULL")
        val report = SchemaDrift.compare(database, DriftSupport.tables)
        assertEquals(1, report.toString().lines().count { it.contains("database \"1\"") }, report.toString())
    }

    @Test
    fun `equal defaults written differently are clean`() {
        val database = newDatabase()
        transaction(database) {
            exec(
                "CREATE TABLE drift_defaults (" +
                    "id INTEGER NOT NULL, count INT DEFAULT (5) NOT NULL, ratio DECIMAL(10, 2) DEFAULT 1.5 NOT NULL, " +
                    "label VARCHAR(20) DEFAULT \"abc\" NOT NULL, quoted VARCHAR(20) DEFAULT \"it's\" NOT NULL, " +
                    "enabled BOOLEAN DEFAULT TRUE NOT NULL, disabled BOOLEAN DEFAULT (0) NOT NULL, " +
                    "delta BIGINT DEFAULT (-3) NOT NULL, blank VARCHAR(20) DEFAULT '' NOT NULL, maybe VARCHAR(20) NULL, " +
                    "client VARCHAR(20) NOT NULL, stamp VARCHAR(30) DEFAULT current_timestamp NOT NULL)",
            )
        }
        val report = SchemaDrift.compare(database, listOf(DriftDefaults))
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `a default on one side only is reported in both directions`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE TABLE one_sided (a INT DEFAULT 1 NOT NULL, b INT NOT NULL)") }
        val text = SchemaDrift.compare(database, listOf(DriftOneSided)).toString()
        assertTrue(text.contains("\"one_sided.a\": database \"1\", tables none"), text)
        assertTrue(text.contains("\"one_sided.b\": database none, tables \"2\""), text)
    }

    @Test
    fun `a database generated column keeps its live default and is skipped`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE TABLE drift_generated (g INT DEFAULT 1 NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftGenerated))
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `a changed default of a schema qualified table is reported`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE TABLE drift_qualified (q INT DEFAULT 1 NOT NULL)") }
        val text = SchemaDrift.compare(database, listOf(DriftQualified)).toString()
        assertTrue(text.contains("database \"1\", tables \"2\""), text)
    }

    @Test
    fun `check migrates and compares on SQLite`() {
        val report = SchemaDrift.check(newDatabase(), DriftSupport.registry("db/drift-match-sqlite"), DriftSupport.tables)
        assertTrue(report.isClean, report.toString())
    }
}
