package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.history.HistoryEntry
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistory
import io.github.mrlarkyy.exposedshift.exposed.lock.InMemoryMigrationLock
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.history
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.versions
import org.h2.jdbcx.JdbcDataSource
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import org.sqlite.SQLiteDataSource
import java.nio.file.Path
import java.sql.Connection
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShiftNoOpTest {
    private class CountingDataSource(
        private val delegate: DataSource,
    ) : DataSource by delegate {
        val opened = AtomicInteger()

        override fun getConnection(): Connection {
            opened.incrementAndGet()
            return delegate.connection
        }
    }

    private fun shift(
        database: Database,
        registry: MigrationRegistry,
        lock: InMemoryMigrationLock,
        configure: ShiftConfigBuilder.() -> Unit = {},
    ) = Shift.configure(database, registry) {
        lockFactory = lock.factory
        configure()
    }

    private fun h2DataSource(): JdbcDataSource = JdbcDataSource().apply { setURL("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1") }

    @Test
    fun `a run with nothing pending takes no lock`() {
        val database = newDatabase()
        val registry = ShiftTestSupport.registry("1", "2")
        val lock = InMemoryMigrationLock()
        val shift = shift(database, registry, lock)
        val first = shift.migrate()
        assertEquals(listOf("1", "2"), versions(first.applied))
        val second = shift.migrate()
        assertEquals(1, lock.acquireCount)
        assertEquals(1, lock.releaseCount)
        assertTrue(second.applied.isEmpty())
        assertEquals(listOf("1", "2"), versions(second.skipped))
        assertTrue(second.ignoredBelowBaseline.isEmpty())
        assertEquals(null, second.baseline)
        assertFalse(second.baselineRecorded)
    }

    @Test
    fun `a run with nothing pending opens one connection`() {
        val source = CountingDataSource(h2DataSource())
        val database = Database.connect(source)
        try {
            val shift = Shift.configure(database, ShiftTestSupport.registry("1", "2"))
            shift.migrate()
            val before = source.opened.get()
            val result = shift.migrate()
            assertEquals(1, source.opened.get() - before)
            assertEquals(listOf("1", "2"), versions(result.skipped))
        } finally {
            TransactionManager.closeAndUnregister(database)
        }
    }

    @Test
    fun `a run with nothing pending opens one connection and takes no lock on SQLite`(
        @TempDir directory: Path,
    ) {
        val file = directory.resolve("noop.db").toString().replace('\\', '/')
        val source = CountingDataSource(SQLiteDataSource().apply { url = "jdbc:sqlite:$file" })
        val database = Database.connect(source)
        try {
            val lock = InMemoryMigrationLock()
            val shift = shift(database, ShiftTestSupport.registry("1", "2"), lock)
            shift.migrate()
            val before = source.opened.get()
            val result = shift.migrate()
            assertEquals(1, source.opened.get() - before)
            assertEquals(1, lock.acquireCount)
            assertEquals(listOf("1", "2"), versions(result.skipped))
        } finally {
            TransactionManager.closeAndUnregister(database)
        }
    }

    @Test
    fun `a run with a recorded baseline and nothing pending takes no lock`() {
        val database = newDatabase()
        val registry = ShiftTestSupport.registry("1", "2")
        val lock = InMemoryMigrationLock()
        val shift = shift(database, registry, lock) { baseline("1", "created by hand") }
        val first = shift.migrate()
        assertTrue(first.baselineRecorded)
        assertEquals(listOf("2"), versions(first.applied))
        val second = shift.migrate()
        assertEquals(1, lock.acquireCount)
        assertTrue(second.applied.isEmpty())
        assertFalse(second.baselineRecorded)
        assertEquals("1", second.baseline?.version?.toString())
    }

    @Test
    fun `a due baseline takes the lock`() {
        val database = newDatabase()
        SchemaHistory().ensureCreated(database)
        val lock = InMemoryMigrationLock()
        val result = shift(database, ShiftTestSupport.registry("1", "2"), lock) { baseline("1", "created by hand") }.migrate()
        assertEquals(1, lock.acquireCount)
        assertTrue(result.baselineRecorded)
        assertEquals(listOf("2"), versions(result.applied))
    }

    @Test
    fun `a failed row takes the lock and fails with the dirty-state error`() {
        val database = newDatabase()
        val registry = ShiftTestSupport.registry("1")
        val failed = registry.migrationSet.migrations.single()
        SchemaHistory().ensureCreated(database)
        transaction(database) { SchemaHistory().append(HistoryEntry(1, failed, "other runner", Instant.now(), 0, false)) }
        val lock = InMemoryMigrationLock()
        val error = assertFailsWith<MigrationValidationException> { shift(database, registry, lock).migrate() }
        assertEquals(1, lock.acquireCount)
        assertEquals(1, lock.releaseCount)
        assertTrue(error.message.orEmpty().contains("failed"), error.message)
    }

    @Test
    fun `a checksum mismatch takes the lock and fails as before`() {
        val database = newDatabase()
        val lock = InMemoryMigrationLock()
        shift(database, MigrationRegistry.build { kotlin("1", "original") {} }, lock).migrate()
        val changed = MigrationRegistry.build { kotlin("1", "changed") {} }
        assertFailsWith<MigrationValidationException> { shift(database, changed, lock).migrate() }
        assertEquals(2, lock.acquireCount)
        assertEquals(1, history(database).size)
    }

    @Test
    fun `a run whose table was dropped behind a warm cache falls back to the locked path`() {
        val source = h2DataSource()
        val database = Database.connect(source)
        try {
            val counter = AtomicInteger()
            val registry = MigrationRegistry.build { kotlin("1", "migration 1") { counter.incrementAndGet() } }
            val lock = InMemoryMigrationLock()
            val shift = shift(database, registry, lock)
            shift.migrate()
            shift.migrate()
            assertEquals(1, lock.acquireCount)
            source.connection.use { connection -> connection.createStatement().use { it.execute("DROP TABLE schema_history") } }
            val result = shift.migrate()
            assertEquals(2, lock.acquireCount)
            assertEquals(listOf("1"), versions(result.applied))
            assertEquals(2, counter.get())
            assertEquals(1, history(database).size)
        } finally {
            TransactionManager.closeAndUnregister(database)
        }
    }

    @Test
    fun `many threads sharing one Database run no-op migrations without a lock`() {
        val database = newDatabase()
        val lock = InMemoryMigrationLock()
        val shift = shift(database, ShiftTestSupport.registry("1", "2", "3"), lock)
        shift.migrate()
        val pool = Executors.newFixedThreadPool(THREADS)
        try {
            val futures =
                List(THREADS) {
                    pool.submit<Int> {
                        var skipped = 0
                        repeat(RUNS) {
                            val result = shift.migrate()
                            assertTrue(result.applied.isEmpty())
                            skipped += result.skipped.size
                        }
                        skipped
                    }
                }
            futures.forEach { assertEquals(3 * RUNS, it.get(60, TimeUnit.SECONDS)) }
        } finally {
            pool.shutdownNow()
        }
        assertEquals(1, lock.acquireCount)
    }

    private companion object {
        const val THREADS = 8
        const val RUNS = 50
    }
}
