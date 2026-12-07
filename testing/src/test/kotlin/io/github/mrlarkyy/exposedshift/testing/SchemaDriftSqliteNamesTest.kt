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
}
