package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SchemaDriftNamesTest {
    private fun h2WithLedger(vararg statements: String) =
        DriftSupport.newH2().also { database ->
            transaction(database) {
                exec("CREATE SCHEMA ledger")
                statements.forEach { exec(it) }
            }
        }

    @Test
    fun `a table in another schema is compared there and not reported missing`() {
        val database = h2WithLedger("CREATE TABLE ledger.entries (id INT NOT NULL, note VARCHAR(50) NOT NULL)")
        val report = SchemaDrift.compare(database, listOf(DriftLedgerItems))
        assertEquals(emptyList(), report.missingTables, report.toString())
        assertEquals(emptyList(), report.missingColumns, report.toString())
    }

    @Test
    fun `a missing column of a table in another schema is reported`() {
        val database = h2WithLedger("CREATE TABLE ledger.entries (id INT NOT NULL)")
        val report = SchemaDrift.compare(database, listOf(DriftLedgerItems))
        assertEquals(emptyList(), report.missingTables, report.toString())
        assertTrue(report.missingColumns.any { it.endsWith(".NOTE", ignoreCase = true) }, report.toString())
    }

    @Test
    fun `a table that is not in the other schema is reported missing`() {
        val database = h2WithLedger("CREATE TABLE entries (id INT NOT NULL, note VARCHAR(50) NOT NULL)")
        val report = SchemaDrift.compare(database, listOf(DriftLedgerItems))
        assertEquals(1, report.missingTables.size, report.toString())
        assertTrue(report.missingTables.single().endsWith("ENTRIES", ignoreCase = true), report.toString())
        assertTrue(report.unexpectedTables.any { it.endsWith("entries", ignoreCase = true) }, report.toString())
    }

    @Test
    fun `tables of the same name in two schemas are told apart`() {
        val database =
            h2WithLedger(
                "CREATE TABLE ledger.entries (id INT NOT NULL, note VARCHAR(50) NOT NULL)",
                "CREATE TABLE entries (id INT NOT NULL, other VARCHAR(50) NOT NULL)",
            )
        val report = SchemaDrift.compare(database, listOf(DriftLedgerItems))
        assertEquals(emptyList(), report.missingTables, report.toString())
        assertEquals(emptyList(), report.missingColumns, report.toString())
        assertEquals(emptyList(), report.unexpectedColumns, report.toString())
        assertTrue(report.unexpectedTables.any { it.endsWith("entries", ignoreCase = true) }, report.toString())
    }

    @Test
    fun `columns of a look-alike table are not read as columns of an underscore table`() {
        val database = DriftSupport.newH2()
        transaction(database) {
            exec("CREATE TABLE a_b (id INT NOT NULL)")
            exec("CREATE TABLE aXb (id INT NOT NULL, extra VARCHAR(50) NOT NULL)")
        }
        val report = SchemaDrift.compare(database, listOf(DriftUnderscore))
        assertTrue(report.missingColumns.any { it.endsWith(".NOTE", ignoreCase = true) }, report.toString())
        assertTrue(report.unexpectedColumns.none { it.contains("extra", ignoreCase = true) }, report.toString())
        assertTrue(report.statements.none { it.contains("extra", ignoreCase = true) }, report.toString())
    }

    @Test
    fun `a look-alike table does not hide an underscore table that is missing`() {
        val database = DriftSupport.newH2()
        transaction(database) { exec("CREATE TABLE aXb (id INT NOT NULL, extra VARCHAR(50) NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftUnderscore, DriftLookalike))
        assertEquals(1, report.missingTables.size, report.toString())
        assertTrue(report.missingTables.single().equals("a_b", ignoreCase = true), report.toString())
    }

    @Test
    fun `a clean table with a dot in its quoted name is clean`() {
        val database = DriftSupport.newH2()
        transaction(database) { exec("CREATE TABLE \"my.table\" (id INT NOT NULL PRIMARY KEY, note VARCHAR(50) NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftDottedName))
        assertEquals(emptyList(), report.missingTables, report.toString())
        assertEquals(emptyList(), report.missingColumns, report.toString())
        assertEquals(emptyList(), report.unexpectedColumns, report.toString())
        assertEquals(emptyList(), report.unexpectedTables, report.toString())
    }

    @Test
    fun `a missing column of a table with a dot in its quoted name is reported`() {
        val database = DriftSupport.newH2()
        transaction(database) { exec("CREATE TABLE \"my.table\" (id INT NOT NULL PRIMARY KEY)") }
        val report = SchemaDrift.compare(database, listOf(DriftDottedName))
        assertEquals(emptyList(), report.missingTables, report.toString())
        assertTrue(report.missingColumns.any { it.endsWith(".note", ignoreCase = true) }, report.toString())
    }

    @Test
    fun `an absent table with a dot in its quoted name is reported missing under its declared name`() {
        val report = SchemaDrift.compare(DriftSupport.newH2(), listOf(DriftDottedName))
        assertEquals(1, report.missingTables.size, report.toString())
        assertTrue(report.missingTables.single().contains("my.table"), report.toString())
    }

    @Test
    fun `a live table and a live table with a dot do not hide each other`() {
        val database = DriftSupport.newH2()
        transaction(database) {
            exec("CREATE TABLE \"my.table\" (id INT NOT NULL PRIMARY KEY, note VARCHAR(50) NOT NULL)")
            exec("CREATE TABLE \"table\" (id INT NOT NULL)")
        }
        val report = SchemaDrift.compare(database, listOf(DriftDottedName))
        assertEquals(emptyList(), report.missingTables, report.toString())
        assertTrue(report.unexpectedTables.any { it.endsWith("table", ignoreCase = true) && !it.contains("my.") }, report.toString())
    }

    @Test
    fun `a clean table with a double quote in its name is clean`() {
        val database = DriftSupport.newH2()
        transaction(database) { exec("CREATE TABLE \"a\"\"b\" (id INT NOT NULL PRIMARY KEY, note VARCHAR(50) NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftQuoteInName))
        assertEquals(emptyList(), report.missingTables, report.toString())
        assertEquals(emptyList(), report.unexpectedTables, report.toString())
        assertEquals(emptyList(), report.missingColumns, report.toString())
    }

    @Test
    fun `a missing column of a table with a double quote in its name is reported`() {
        val database = DriftSupport.newH2()
        transaction(database) { exec("CREATE TABLE \"a\"\"b\" (id INT NOT NULL PRIMARY KEY)") }
        val report = SchemaDrift.compare(database, listOf(DriftQuoteInName))
        assertEquals(emptyList(), report.missingTables, report.toString())
        assertTrue(report.missingColumns.any { it.endsWith(".note", ignoreCase = true) }, report.toString())
    }

    @Test
    fun `a table name that starts with a dot is refused by ignoreTables`() {
        val database = DriftSupport.newH2()
        assertFailsWith<IllegalArgumentException> { SchemaDrift.compare(database, listOf(DriftQuoteInName)) { ignoreTables(".a") } }
    }

    @Test
    fun `a foreign key to a table with a dot in its quoted name is clean`() {
        val database = DriftSupport.newH2()
        transaction(database) { SchemaUtils.create(DriftDottedName, DriftDottedChild) }
        val report = SchemaDrift.compare(database, listOf(DriftDottedName, DriftDottedChild))
        assertEquals(emptyList(), report.missingTables, report.toString())
        assertEquals(emptyList(), report.missingColumns, report.toString())
        assertEquals(emptyList(), report.unexpectedTables, report.toString())
        assertEquals(emptyList(), report.statements, report.toString())
    }
}
