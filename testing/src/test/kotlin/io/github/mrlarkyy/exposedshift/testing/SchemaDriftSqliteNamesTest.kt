package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertTrue

class SchemaDriftSqliteNamesTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `columns of a look-alike table are not read as columns of an underscore table`() {
        val file = directory.resolve("names.db").toString().replace('\\', '/')
        val database = Database.connect("jdbc:sqlite:$file", driver = "org.sqlite.JDBC")
        transaction(database) {
            exec("CREATE TABLE a_b (id INT NOT NULL)")
            exec("CREATE TABLE aXb (id INT NOT NULL, extra VARCHAR(50) NOT NULL)")
        }
        val report = SchemaDrift.compare(database, listOf(DriftUnderscore))
        assertTrue(report.missingColumns.any { it.endsWith(".note", ignoreCase = true) }, report.toString())
        assertTrue(report.unexpectedColumns.none { it.contains("extra", ignoreCase = true) }, report.toString())
        assertTrue(report.statements.none { it.contains("extra", ignoreCase = true) }, report.toString())
    }

    private fun open(): Database {
        val file = directory.resolve("dotted.db").toString().replace('\\', '/')
        return Database.connect("jdbc:sqlite:$file", driver = "org.sqlite.JDBC")
    }

    @Test
    fun `a table with a dot in its quoted name is compared and clean`() {
        val database = open()
        transaction(database) { exec("CREATE TABLE \"my.table\" (id INT NOT NULL, note VARCHAR(50) NOT NULL, PRIMARY KEY (id))") }
        val report = SchemaDrift.compare(database, listOf(DriftDottedName))
        assertTrue(report.missingTables.isEmpty() && report.unexpectedTables.isEmpty(), report.toString())
        assertTrue(report.missingColumns.isEmpty() && report.unexpectedColumns.isEmpty(), report.toString())
    }

    @Test
    fun `a missing and an unexpected column of a table with a dot in its quoted name are reported`() {
        val database = open()
        transaction(database) { exec("CREATE TABLE \"my.table\" (id INT NOT NULL, extra VARCHAR(50) NOT NULL, PRIMARY KEY (id))") }
        val report = SchemaDrift.compare(database, listOf(DriftDottedName))
        assertTrue(report.missingTables.isEmpty(), report.toString())
        assertTrue(report.missingColumns.any { it.endsWith(".note", ignoreCase = true) }, report.toString())
        assertTrue(report.unexpectedColumns.any { it.endsWith(".extra", ignoreCase = true) }, report.toString())
    }

    @Test
    fun `a changed type of a column of a table with a dot in its quoted name is reported`() {
        val database = open()
        transaction(database) { exec("CREATE TABLE \"my.table\" (id INT NOT NULL, note INTEGER NOT NULL, PRIMARY KEY (id))") }
        val report = SchemaDrift.compare(database, listOf(DriftDottedName))
        assertTrue(report.changedTypes.any { it.contains("note", ignoreCase = true) }, report.toString())
    }

    @Test
    fun `a table with a double quote in its name is compared and clean`() {
        val database = open()
        transaction(database) { exec("CREATE TABLE \"a\"\"b\" (id INT NOT NULL, note VARCHAR(50) NOT NULL, PRIMARY KEY (id))") }
        val report = SchemaDrift.compare(database, listOf(DriftQuoteInName))
        assertTrue(report.missingTables.isEmpty() && report.unexpectedTables.isEmpty(), report.toString())
        assertTrue(report.missingColumns.isEmpty() && report.unexpectedColumns.isEmpty(), report.toString())
    }

    @Test
    fun `an absent table with a dot in its quoted name is reported missing`() {
        val report = SchemaDrift.compare(open(), listOf(DriftDottedName))
        assertTrue(report.missingTables.isNotEmpty(), report.toString())
    }
}
