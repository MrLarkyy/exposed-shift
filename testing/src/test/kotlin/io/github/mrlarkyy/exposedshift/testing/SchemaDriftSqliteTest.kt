package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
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
    fun `a changed column default is not reported`() {
        val database = newDatabase()
        createSchema(database, qty = "qty INT DEFAULT 1 NOT NULL")
        val report = SchemaDrift.compare(database, DriftSupport.tables)
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `check migrates and compares on SQLite`() {
        val report = SchemaDrift.check(newDatabase(), DriftSupport.registry("db/drift-match-sqlite"), DriftSupport.tables)
        assertTrue(report.isClean, report.toString())
    }
}
