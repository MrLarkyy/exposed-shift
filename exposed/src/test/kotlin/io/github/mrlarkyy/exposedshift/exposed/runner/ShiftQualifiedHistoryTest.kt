package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import io.github.mrlarkyy.exposedshift.exposed.lock.InMemoryMigrationLock
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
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
    fun `an edited checksum in the qualified table is refused`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE SCHEMA app") }
        val shift = Shift.configure(database, ShiftTestSupport.registry("1")) { historyTable = "app.schema_history" }
        shift.migrate()
        transaction(database) {
            exec(
                "UPDATE app.schema_history SET checksum = SUBSTRING(checksum, 1, 66) || " +
                    "CASE WHEN SUBSTRING(checksum, 67, 1) = '0' THEN '1' ELSE '0' END",
            )
        }
        assertFailsWith<MigrationValidationException> { shift.migrate() }
        assertEquals(1, history(database, HistoryTableName.of("app.schema_history")).size)
    }

    @Test
    fun `a baseline is recorded in the qualified table`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE SCHEMA app") }
        val result =
            Shift
                .configure(database, ShiftTestSupport.registry("1", "2", "3")) {
                    historyTable = "app.schema_history"
                    baseline("2", "baseline")
                }.migrate()
        assertTrue(result.baselineRecorded)
        assertEquals(listOf("3"), versions(result.applied))
        assertEquals(listOf(1, 2), history(database, HistoryTableName.of("app.schema_history")).map { it.installedRank })
        assertEquals(listOf("schema_history", "schema_history_lock"), tablesIn(database, "APP").sorted())
        assertFalse(tablesIn(database, "PUBLIC").contains("schema_history"))
    }

    @Test
    fun `a schema named like a keyword holds the history table and its lock table`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE SCHEMA \"ORDER\"") }
        val shift = Shift.configure(database, ShiftTestSupport.registry("1")) { historyTable = "order.schema_history" }
        assertEquals(listOf("1"), versions(shift.migrate().applied))
        assertTrue(shift.migrate().applied.isEmpty())
        assertEquals(listOf("schema_history", "schema_history_lock"), tablesIn(database, "ORDER").sorted())
    }

    @Test
    fun `a failed migration is repaired in the qualified table`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE SCHEMA app") }
        val failing = MigrationRegistry.build { kotlin("1", "broken") { error("boom") } }
        val shift = Shift.configure(database, failing) { historyTable = "app.schema_history" }
        assertFailsWith<MigrationFailedException> { shift.migrate() }
        assertFailsWith<MigrationValidationException> { shift.migrate() }
        shift.repair("1")
        assertTrue(history(database, HistoryTableName.of("app.schema_history")).isEmpty())
        val fixed = Shift.configure(database, ShiftTestSupport.registry("1")) { historyTable = "app.schema_history" }
        assertEquals(listOf("1"), versions(fixed.migrate().applied))
    }

    @Test
    fun `a missing schema fails naming the table and the schema without the URL and leaves no lock`() {
        val database = newDatabase()
        val error =
            assertFailsWith<IllegalStateException> {
                Shift.configure(database, ShiftTestSupport.registry("1")) { historyTable = "nowhere.schema_history" }.migrate()
            }
        val message = assertNotNull(error.message)
        assertTrue(message.contains("nowhere.schema_history") && message.contains("nowhere"), message)
        assertFalse(message.contains("jdbc:"), message)
        transaction(database) { exec("CREATE SCHEMA nowhere") }
        val retry = Shift.configure(database, ShiftTestSupport.registry("1")) { historyTable = "nowhere.schema_history" }
        assertEquals(listOf("1"), versions(retry.migrate().applied))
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
    fun `a keyword history table on H2 is found again by a rerun without the lock`() {
        val database = newDatabase()
        val lock = InMemoryMigrationLock()
        val shift =
            Shift.configure(database, ShiftTestSupport.registry("1", "2")) {
                historyTable = "order"
                lockFactory = lock.factory
            }
        shift.migrate()
        assertTrue(shift.migrate().applied.isEmpty())
        assertEquals(1, lock.acquireCount)
        assertEquals(2, history(database, HistoryTableName.of("order")).size)
    }

    @Test
    fun `a qualified and an unqualified name of the same H2 table share the history and the lock table`() {
        val database = newDatabase()
        val registry = ShiftTestSupport.registry("1", "2")
        Shift.configure(database, registry) { historyTable = "audit_history" }.migrate()
        val lock = InMemoryMigrationLock()
        val result =
            Shift
                .configure(database, registry) {
                    historyTable = "public.audit_history"
                    lockFactory = lock.factory
                }.migrate()
        assertTrue(result.applied.isEmpty())
        assertEquals(0, lock.acquireCount)
        assertEquals(listOf("audit_history", "audit_history_lock"), tablesIn(database, "PUBLIC").sorted())
    }

    @Test
    fun `a qualified H2 name with a keyword table part is refused instead of splitting the history`() {
        val database = newDatabase()
        val registry = ShiftTestSupport.registry("1")
        Shift.configure(database, registry) { historyTable = "order" }.migrate()
        val refused =
            assertFailsWith<IllegalStateException> {
                Shift.configure(database, registry) { historyTable = "public.order" }.migrate()
            }
        val message = assertNotNull(refused.message)
        assertTrue(message.contains("public.order"), message)
        assertFalse(message.contains("jdbc:"), message)
        assertEquals(listOf("order", "order_lock"), tablesIn(database, "PUBLIC").sorted())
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
            assertTrue(message.contains("SQLite does not support a schema-qualified history table"), message)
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
