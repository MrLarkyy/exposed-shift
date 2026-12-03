package io.github.mrlarkyy.exposedshift.exposed.dialect

import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.MigrationFailedException
import io.github.mrlarkyy.exposedshift.exposed.runner.Shift
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.history
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.versions
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.Connection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What SQLite cannot do inside a migration, and what happens when a migration tries anyway. */
class SqliteDdlLimitsTest {
    @TempDir
    lateinit var directory: Path

    private fun fileDatabase(setup: (Connection) -> Unit = {}): Database =
        Database.connect(
            "jdbc:sqlite:${directory.resolve("app.db")}",
            driver = "org.sqlite.JDBC",
            setupConnection = setup,
        )

    private fun migrate(
        database: Database,
        resource: String,
    ) = Shift.configure(database, MigrationRegistry.build { sql("db/shift-sqlite-ddl/$resource") }).migrate()

    private fun scalar(
        database: Database,
        sql: String,
    ): String? =
        transaction(database) {
            exec(sql) { rows -> if (rows.next()) rows.getString(1) else null }
        }

    @Test
    fun `a plain in-memory SQLite URL fails the run without naming the URL`() {
        val database = Database.connect("jdbc:sqlite::memory:", driver = "org.sqlite.JDBC")
        val error = assertFailsWith<ExposedSQLException> { migrate(database, "plain") }
        val message = checkNotNull(error.message)
        assertTrue("schema_history" in message, message)
        assertFalse("jdbc:" in message, message)
        assertFalse(":memory:" in message, message)
    }

    @Test
    fun `a table rebuild in one migration changes a column type and keeps the rows`() {
        val database = fileDatabase()
        val result = migrate(database, "rebuild")
        assertEquals(listOf("1", "2"), versions(result.applied))
        assertEquals("integer", scalar(database, "SELECT typeof(amount) FROM ledger WHERE id = 2"))
        assertEquals("25", scalar(database, "SELECT amount FROM ledger WHERE id = 2"))
        assertEquals("2", scalar(database, "SELECT count(*) FROM ledger"))
        assertEquals(listOf(true, true), history(database).map { it.success })
    }

    @Test
    fun `PRAGMA foreign_keys inside a migration does not switch enforcement off`() {
        val database = fileDatabase { connection -> connection.createStatement().use { it.execute("PRAGMA foreign_keys = ON") } }
        val error = assertFailsWith<MigrationFailedException> { migrate(database, "pragma") }
        assertEquals("2", error.migration.version.toString())
        assertEquals("0", scalar(database, "SELECT count(*) FROM child"))
        assertEquals(listOf(true), history(database).map { it.success })
    }

    @Test
    fun `VACUUM in a migration fails the migration and leaves no history row`() {
        val database = fileDatabase()
        val error = assertFailsWith<MigrationFailedException> { migrate(database, "vacuum") }
        assertEquals("2", error.migration.version.toString())
        assertEquals(listOf(1), history(database).map { it.installedRank })
        assertEquals(listOf(true), history(database).map { it.success })
    }
}
