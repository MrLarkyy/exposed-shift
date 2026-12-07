package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import io.github.mrlarkyy.exposedshift.exposed.lock.InMemoryMigrationLock
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.history
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.versions
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import org.sqlite.SQLiteDataSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ShiftQualifiedHistoryTest {
    private fun tablesIn(
        database: Database,
        schema: String,
    ): List<String> =
        transaction(database) {
            val names = mutableListOf<String>()
            exec("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = '$schema'") { rs ->
                while (rs.next()) names += rs.getString(1).lowercase()
            }
            names
        }

    @Test
    fun `an H2 run with a qualified table records its history in that schema and a rerun is a no-op without the lock`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE SCHEMA app") }
        val lock = InMemoryMigrationLock()
        val shift =
            Shift.configure(database, ShiftTestSupport.registry("1", "2")) {
                historyTable = "app.schema_history"
                lockFactory = lock.factory
            }
        val first = shift.migrate()
        assertEquals(listOf("1", "2"), versions(first.applied))
        assertEquals(listOf("schema_history"), tablesIn(database, "APP"))
        assertFalse(tablesIn(database, "PUBLIC").contains("schema_history"))
        val second = shift.migrate()
        assertTrue(second.applied.isEmpty())
        assertEquals(listOf("1", "2"), versions(second.skipped))
        assertEquals(1, lock.acquireCount)
        assertEquals(2, history(database, HistoryTableName.of("app.schema_history")).size)
    }

    @Test
    fun `a qualified table naming the current schema reads the history of an unqualified run without the lock`() {
        val database = newDatabase()
        val registry = ShiftTestSupport.registry("1", "2")
        Shift.configure(database, registry).migrate()
        val lock = InMemoryMigrationLock()
        val result =
            Shift
                .configure(database, registry) {
                    historyTable = "public.schema_history"
                    lockFactory = lock.factory
                }.migrate()
        assertTrue(result.applied.isEmpty())
        assertEquals(0, lock.acquireCount)
    }

    @Test
    fun `SQLite refuses a qualified history table in migrate and repair before any statement`(
        @TempDir directory: Path,
    ) {
        val file = directory.resolve("qualified.db").toString().replace('\\', '/')
        val database = Database.connect(SQLiteDataSource().apply { url = "jdbc:sqlite:$file" })
        try {
            val lock = InMemoryMigrationLock()
            val shift =
                Shift.configure(database, ShiftTestSupport.registry("1")) {
                    historyTable = "main.schema_history"
                    lockFactory = lock.factory
                }
            val migrate = assertFailsWith<IllegalStateException> { shift.migrate() }
            val message = assertNotNull(migrate.message)
            assertTrue(message.contains("SQLite has no schemas"), message)
            assertTrue(message.contains("main.schema_history"), message)
            assertFalse(message.contains("jdbc:"), message)
            assertFailsWith<IllegalStateException> { shift.repair("1") }
            assertEquals(0, lock.acquireCount)
            assertFalse(Files.exists(directory.resolve("qualified.db-shift.lock")))
            val anyTable = transaction(database) { exec("SELECT name FROM sqlite_master") { rs -> rs.next() } }
            assertEquals(false, anyTable)
        } finally {
            TransactionManager.closeAndUnregister(database)
        }
    }
}
