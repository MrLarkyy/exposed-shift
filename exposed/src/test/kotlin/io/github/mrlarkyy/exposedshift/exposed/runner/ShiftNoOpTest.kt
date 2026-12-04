package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.history.HistoryEntry
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistory
import io.github.mrlarkyy.exposedshift.exposed.history.TableNameCache
import io.github.mrlarkyy.exposedshift.exposed.lock.InMemoryMigrationLock
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.history
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.versions
import org.h2.jdbcx.JdbcDataSource
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.Schema
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.exists
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import org.sqlite.SQLiteDataSource
import java.io.InterruptedIOException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.sql.Connection
import java.sql.DatabaseMetaData
import java.sql.SQLException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.sql.DataSource
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class ShiftNoOpTest {
    private class CountingDataSource(
        private val delegate: DataSource,
    ) : DataSource by delegate {
        val opened = AtomicInteger()
        val tableLookups = AtomicInteger()

        override fun getConnection(): Connection {
            opened.incrementAndGet()
            val connection = delegate.connection
            return Proxy.newProxyInstance(Connection::class.java.classLoader, arrayOf(Connection::class.java)) { _, method, args ->
                val result =
                    try {
                        method.invoke(connection, *(args ?: emptyArray()))
                    } catch (failure: InvocationTargetException) {
                        throw failure.targetException
                    }
                if (method.name == "getMetaData" && result is DatabaseMetaData) countTableLookups(result) else result
            } as Connection
        }

        private fun countTableLookups(metadata: DatabaseMetaData): DatabaseMetaData =
            Proxy.newProxyInstance(DatabaseMetaData::class.java.classLoader, arrayOf(DatabaseMetaData::class.java)) { _, method, args ->
                if (method.name == "getTables") tableLookups.incrementAndGet()
                try {
                    method.invoke(metadata, *(args ?: emptyArray()))
                } catch (failure: InvocationTargetException) {
                    throw failure.targetException
                }
            } as DatabaseMetaData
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
    fun `a run with nothing pending reads no database metadata`() {
        val source = CountingDataSource(h2DataSource())
        val database = Database.connect(source)
        try {
            val shift = Shift.configure(database, ShiftTestSupport.registry("1", "2"))
            shift.migrate()
            val before = source.tableLookups.get()
            shift.migrate()
            assertEquals(0, source.tableLookups.get() - before)
        } finally {
            TransactionManager.closeAndUnregister(database)
        }
    }

    @Test
    fun `a first run on an empty database takes the locked path after the probe fails`() {
        val database = newDatabase()
        val lock = InMemoryMigrationLock()
        val result = shift(database, ShiftTestSupport.registry("1", "2"), lock).migrate()
        assertEquals(listOf("1", "2"), versions(result.applied))
        assertEquals(1, lock.acquireCount)
        assertEquals(2, history(database).size)
    }

    @Test
    fun `a first run on an empty SQLite file takes the locked path after the probe fails`(
        @TempDir directory: Path,
    ) {
        val file = directory.resolve("first.db").toString().replace('\\', '/')
        val database = Database.connect(SQLiteDataSource().apply { url = "jdbc:sqlite:$file" })
        try {
            val lock = InMemoryMigrationLock()
            val result = shift(database, ShiftTestSupport.registry("1", "2"), lock).migrate()
            assertEquals(listOf("1", "2"), versions(result.applied))
            assertEquals(1, lock.acquireCount)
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
    fun `a run whose history table was dropped falls back to the locked path and recreates it`() {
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
    fun `many threads sharing one Database run no-op migrations while the locked path refreshes the table-name cache`() {
        val database = newDatabase()
        val lock = InMemoryMigrationLock()
        val shift = shift(database, ShiftTestSupport.registry("1", "2", "3"), lock)
        shift.migrate()
        val pool = Executors.newFixedThreadPool(THREADS + 1)
        val running = AtomicBoolean(true)
        try {
            val refresher =
                pool.submit {
                    while (running.get()) {
                        TableNameCache.reset(database)
                        transaction(database) { Table("schema_history").exists() }
                    }
                }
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
            running.set(false)
            refresher.get(60, TimeUnit.SECONDS)
        } finally {
            running.set(false)
            pool.shutdownNow()
        }
        assertEquals(1, lock.acquireCount)
    }

    private class FailingProbe(
        private val failure: () -> SQLException,
    ) {
        val prepared = AtomicInteger()

        @Volatile
        var armed = false

        fun wrap(delegate: DataSource): DataSource =
            object : DataSource by delegate {
                override fun getConnection(): Connection {
                    val connection = delegate.connection
                    return Proxy.newProxyInstance(Connection::class.java.classLoader, arrayOf(Connection::class.java)) { _, method, args ->
                        if (armed && method.name == "prepareStatement") {
                            prepared.incrementAndGet()
                            throw failure()
                        }
                        try {
                            method.invoke(connection, *(args ?: emptyArray()))
                        } catch (thrown: InvocationTargetException) {
                            throw thrown.targetException
                        }
                    } as Connection
                }
            }
    }

    private class Outcome(
        val failure: Throwable?,
        val interruptedAfter: Boolean,
        val seconds: Long,
    )

    private fun runWithHeldLock(
        probe: FailingProbe,
        source: JdbcDataSource,
    ): Outcome {
        val database = Database.connect(probe.wrap(source))
        try {
            val lock = InMemoryMigrationLock()
            val shift = shift(database, ShiftTestSupport.registry("1", "2"), lock)
            shift.migrate()
            assertTrue(lock.acquire(1.seconds))
            probe.armed = true
            val outcome = AtomicReference<Outcome>()
            val worker =
                thread {
                    val begin = System.nanoTime()
                    val thrown = runCatching { shift.migrate() }.exceptionOrNull()
                    val interrupted = Thread.currentThread().isInterrupted
                    val seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - begin)
                    outcome.set(Outcome(thrown, interrupted, seconds))
                }
            worker.join(20_000)
            lock.release()
            assertFalse(worker.isAlive)
            return outcome.get()
        } finally {
            TransactionManager.closeAndUnregister(database)
        }
    }

    @Test
    fun `an interrupt during the unlocked probe fails with a lock exception at once`() {
        val probe =
            FailingProbe {
                Thread.currentThread().interrupt()
                SQLException("probe failed", "08006")
            }
        val outcome = runWithHeldLock(probe, h2DataSource())
        assertIs<MigrationLockException>(outcome.failure, outcome.failure.toString())
        assertTrue(outcome.seconds < 5, "took ${outcome.seconds} s")
        assertTrue(outcome.interruptedAfter, "the interrupt flag must be kept")
        assertEquals(1, probe.prepared.get())
    }

    @Test
    fun `a driver that clears the interrupt while failing the probe keeps the flag`() {
        val probe = FailingProbe { SQLException("probe failed", "08006", InterruptedIOException("interrupted")) }
        val outcome = runWithHeldLock(probe, h2DataSource())
        assertIs<MigrationLockException>(outcome.failure, outcome.failure.toString())
        assertTrue(outcome.seconds < 5, "took ${outcome.seconds} s")
        assertTrue(outcome.interruptedAfter, "the interrupt flag must be set again")
    }

    @Test
    fun `a failed probe is not retried`() {
        val probe = FailingProbe { SQLException("probe failed", "08006") }
        val source = h2DataSource()
        val database = Database.connect(probe.wrap(source))
        try {
            val lock = InMemoryMigrationLock()
            val shift = shift(database, ShiftTestSupport.registry("1", "2"), lock) { lockTimeout = java.time.Duration.ofMillis(200) }
            shift.migrate()
            assertTrue(lock.acquire(1.seconds))
            probe.armed = true
            try {
                assertFailsWith<MigrationLockException> { shift.migrate() }
            } finally {
                lock.release()
            }
            assertEquals(1, probe.prepared.get())
        } finally {
            TransactionManager.closeAndUnregister(database)
        }
    }

    @Test
    fun `a history in another schema of the search path is not mistaken for the history of the current schema`() {
        val name = UUID.randomUUID()
        val plain = JdbcDataSource().apply { setURL("jdbc:h2:mem:$name;DB_CLOSE_DELAY=-1") }
        val tenant =
            JdbcDataSource().apply {
                setURL(
                    "jdbc:h2:mem:$name;DB_CLOSE_DELAY=-1;" +
                        "INIT=CREATE SCHEMA IF NOT EXISTS TENANT\\;SET SCHEMA TENANT\\;SET SCHEMA_SEARCH_PATH TENANT,PUBLIC",
                )
            }
        val first = Database.connect(plain)
        val second = Database.connect(tenant)
        try {
            val counter = AtomicInteger()
            val registry = MigrationRegistry.build { kotlin("1", "migration 1") { counter.incrementAndGet() } }
            assertEquals(listOf("1"), versions(shift(first, registry, InMemoryMigrationLock()).migrate().applied))
            val lock = InMemoryMigrationLock()
            val result = shift(second, registry, lock).migrate()
            assertEquals(listOf("1"), versions(result.applied))
            assertEquals(1, lock.acquireCount)
            assertEquals(2, counter.get())
            assertEquals(1, history(second).size)
        } finally {
            TransactionManager.closeAndUnregister(second)
            TransactionManager.closeAndUnregister(first)
        }
    }

    @Test
    fun `a run with nothing pending in a non-default schema takes no lock`() {
        val name = UUID.randomUUID()
        val tenant =
            JdbcDataSource().apply {
                setURL(
                    "jdbc:h2:mem:$name;DB_CLOSE_DELAY=-1;" +
                        "INIT=CREATE SCHEMA IF NOT EXISTS TENANT\\;SET SCHEMA TENANT\\;SET SCHEMA_SEARCH_PATH TENANT,PUBLIC",
                )
            }
        val database = Database.connect(tenant)
        try {
            val lock = InMemoryMigrationLock()
            val shift = shift(database, ShiftTestSupport.registry("1"), lock)
            shift.migrate()
            val result = shift.migrate()
            assertEquals(1, lock.acquireCount)
            assertEquals(listOf("1"), versions(result.skipped))
        } finally {
            TransactionManager.closeAndUnregister(database)
        }
    }

    @Test
    fun `a Database with a defaultSchema takes the lock`() {
        val database =
            Database.connect(h2DataSource(), databaseConfig = DatabaseConfig { defaultSchema = Schema("PUBLIC") })
        try {
            val lock = InMemoryMigrationLock()
            val shift = shift(database, ShiftTestSupport.registry("1"), lock)
            shift.migrate()
            val result = shift.migrate()
            assertEquals(2, lock.acquireCount)
            assertEquals(listOf("1"), versions(result.skipped))
        } finally {
            TransactionManager.closeAndUnregister(database)
        }
    }

    private companion object {
        const val THREADS = 8
        const val RUNS = 50
    }
}
