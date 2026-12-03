package io.github.mrlarkyy.exposedshift.exposed.dialect

import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.MigrationFailedException
import io.github.mrlarkyy.exposedshift.exposed.runner.Shift
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.history
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.versions
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.exists
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SqliteMigrationDialectTest {
    @TempDir
    lateinit var directory: Path

    private object FirstTable : Table("first_table") {
        val id = integer("id")
    }

    private object SecondTable : Table("second_table") {
        val id = integer("id")
    }

    private object BaseTable : Table("base_table") {
        val id = integer("id")
    }

    private object HalfTable : Table("half_table") {
        val id = integer("id")
    }

    private fun database(): Database = Database.connect("jdbc:sqlite:${directory.resolve("app.db")}", driver = "org.sqlite.JDBC")

    @Test
    fun `a script with several statements applies all of them`() {
        val database = database()
        val result = Shift.configure(database, MigrationRegistry.build { sql("db/shift-sqlite") }).migrate()
        assertEquals(listOf("1"), versions(result.applied))
        transaction(database) {
            assertTrue(FirstTable.exists())
            assertTrue(SecondTable.exists())
            assertEquals(1, SecondTable.selectAll().count())
        }
    }

    @Test
    fun `a script that fails in its second statement rolls back its first statement`() {
        val database = database()
        val registry = MigrationRegistry.build { sql("db/shift-sqlite-failing") }
        val error = assertFailsWith<MigrationFailedException> { Shift.configure(database, registry).migrate() }
        assertEquals("2", error.migration.version.toString())
        transaction(database) {
            assertTrue(BaseTable.exists())
            assertFalse(HalfTable.exists())
        }
        assertEquals(listOf(true), history(database).map { it.success })
    }

    @Test
    fun `the history validates on a second run`() {
        val database = database()
        val registry = MigrationRegistry.build { sql("db/shift-sqlite") }
        Shift.configure(database, registry).migrate()
        val second = Shift.configure(database, registry).migrate()
        assertTrue(second.applied.isEmpty())
        assertEquals(listOf("1"), versions(second.skipped))
        val rows = history(database)
        assertEquals(1, rows.size)
        assertTrue(rows.single().success)
        val expectedChecksums = registry.migrationSet.migrations.map { it.checksum }
        assertEquals(expectedChecksums, rows.map { it.migration.checksum })
        val appliedAt = rows.single().appliedAt
        assertTrue(appliedAt.toEpochMilli() > 0)
    }
}
