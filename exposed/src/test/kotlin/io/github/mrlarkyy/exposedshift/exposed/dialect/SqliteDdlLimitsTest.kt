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
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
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

    private fun assertCauseContains(
        error: Throwable,
        text: String,
    ) {
        val messages = generateSequence(error) { it.cause }.mapNotNull { it.message }.toList()
        assertTrue(messages.any { text in it }, "no cause message contains '$text': $messages")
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
    fun `a plain in-memory SQLite database migrates twice when every transaction gets the same connection`() {
        val connection = DriverManager.getConnection("jdbc:sqlite::memory:")
        val shared =
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Connection::class.java)) { _, method, args ->
                if (method.name == "close") {
                    null
                } else {
                    try {
                        method.invoke(connection, *(args ?: emptyArray()))
                    } catch (failure: InvocationTargetException) {
                        throw failure.targetException
                    }
                }
            } as Connection
        try {
            val database = Database.connect(getNewConnection = { shared })
            val first = migrate(database, "plain")
            assertTrue(first.applied.isNotEmpty())
            assertEquals(emptyList(), migrate(database, "plain").applied)
            assertEquals(first.applied.size, history(database).size)
        } finally {
            connection.close()
        }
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
        assertCauseContains(error, "FOREIGN KEY constraint failed")
        assertEquals("0", scalar(database, "SELECT count(*) FROM child"))
        assertEquals(listOf(true), history(database).map { it.success })
    }

    @Test
    fun `VACUUM in a migration fails the migration and leaves no history row`() {
        val database = fileDatabase()
        val error = assertFailsWith<MigrationFailedException> { migrate(database, "vacuum") }
        assertEquals("2", error.migration.version.toString())
        assertCauseContains(error, "cannot VACUUM from within a transaction")
        assertEquals(listOf(1), history(database).map { it.installedRank })
        assertEquals(listOf(true), history(database).map { it.success })
    }

    @Test
    fun `VACUUM in a migration with the no-transaction directive succeeds and is recorded`() {
        val database = fileDatabase()
        val result = migrate(database, "vacuum-no-tx")
        assertEquals(listOf("1", "2"), versions(result.applied))
        assertEquals(listOf(true, true), history(database).map { it.success })
    }
}
