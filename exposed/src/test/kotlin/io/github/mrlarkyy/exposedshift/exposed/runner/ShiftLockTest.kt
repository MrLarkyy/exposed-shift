package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.history.HistoryEntry
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistory
import io.github.mrlarkyy.exposedshift.exposed.lock.InMemoryMigrationLock
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.history
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.versions
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.exists
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class ShiftLockTest {
    private fun shift(
        database: Database,
        registry: MigrationRegistry,
        lock: InMemoryMigrationLock,
    ) = Shift.configure(database, registry) { lockFactory = lock.factory }

    @Test
    fun `the history is read only after the lock is held`() {
        val database = newDatabase()
        val counter = AtomicInteger()
        val registry = MigrationRegistry.build { kotlin("1", "migration 1") { counter.incrementAndGet() } }
        val lock = InMemoryMigrationLock()
        lock.onAcquired = {
            val history = SchemaHistory(HistoryTableName.DEFAULT)
            history.ensureCreated(database)
            val migration = registry.migrationSet.migrations.single()
            transaction(database) { history.append(HistoryEntry(1, migration, "other runner", Instant.now(), 0, true)) }
        }
        val result = shift(database, registry, lock).migrate()
        assertEquals(0, counter.get())
        assertTrue(result.applied.isEmpty())
        assertEquals(listOf("1"), versions(result.skipped))
    }

    @Test
    fun `a run that sees a pending migration re-reads the history under the lock`() {
        val database = newDatabase()
        val counter = AtomicInteger()
        val registry =
            MigrationRegistry.build {
                kotlin("1", "migration 1") {}
                kotlin("2", "migration 2") { counter.incrementAndGet() }
            }
        val first = MigrationRegistry.build { kotlin("1", "migration 1") {} }
        shift(database, first, InMemoryMigrationLock()).migrate()
        val lock = InMemoryMigrationLock()
        lock.onAcquired = {
            val other = registry.migrationSet.migrations[1]
            transaction(database) { SchemaHistory().append(HistoryEntry(2, other, "other runner", Instant.now(), 0, true)) }
        }
        val result = shift(database, registry, lock).migrate()
        assertEquals(1, lock.acquireCount)
        assertEquals(0, counter.get())
        assertTrue(result.applied.isEmpty())
        assertEquals(listOf("1", "2"), versions(result.skipped))
    }

    @Test
    fun `a failed row of a run in progress does not fail a concurrent no-op run`() {
        val database = newDatabase()
        val registry = ShiftTestSupport.registry("1", "2")
        shift(database, ShiftTestSupport.registry("1"), InMemoryMigrationLock()).migrate()
        val lock = InMemoryMigrationLock()
        assertTrue(lock.acquire(1.seconds))
        val inFlight = registry.migrationSet.migrations[1]
        transaction(database) { SchemaHistory().append(HistoryEntry(2, inFlight, "other runner", Instant.now(), 0, false)) }
        val outcome = AtomicReference<Any>()
        val worker =
            thread {
                outcome.set(runCatching { shift(database, registry, lock).migrate() })
            }
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (worker.state != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) Thread.sleep(10)
            assertEquals(Thread.State.TIMED_WAITING, worker.state, "the run must wait for the lock")
            assertEquals(null, outcome.get())
            transaction(database) { SchemaHistory().markSucceeded(2, 1) }
        } finally {
            lock.release()
        }
        worker.join(10_000)
        val result = (outcome.get() as Result<*>).getOrThrow() as ShiftResult
        assertTrue(result.applied.isEmpty())
        assertEquals(listOf("1", "2"), versions(result.skipped))
        assertEquals(2, lock.acquireCount)
    }

    @Test
    fun `the lock is released after a failing migration and can be taken again`() {
        val database = newDatabase()
        val registry = MigrationRegistry.build { kotlin("1", "failing") { error("boom") } }
        val lock = InMemoryMigrationLock()
        assertFailsWith<MigrationFailedException> { shift(database, registry, lock).migrate() }
        assertEquals(1, lock.acquireCount)
        assertEquals(1, lock.releaseCount)
        assertFalse(lock.isHeld)
        assertTrue(lock.acquire(1.seconds))
        lock.release()
    }

    @Test
    fun `an interrupt during a migration fails the run and releases the lock`() {
        val database = newDatabase()
        val inBody = CountDownLatch(1)
        val neverOpened = CountDownLatch(1)
        val registry =
            MigrationRegistry.build {
                kotlin("1", "waiting") {
                    inBody.countDown()
                    neverOpened.await()
                }
            }
        val lock = InMemoryMigrationLock()
        val failure = AtomicReference<Throwable>()
        val flagAfter = AtomicBoolean()
        val worker =
            thread {
                try {
                    shift(database, registry, lock).migrate()
                } catch (thrown: Throwable) {
                    failure.set(thrown)
                    flagAfter.set(Thread.currentThread().isInterrupted)
                }
            }
        assertTrue(inBody.await(10, TimeUnit.SECONDS))
        worker.interrupt()
        worker.join(10_000)
        assertTrue(failure.get() is MigrationFailedException, failure.get().toString())
        assertTrue(flagAfter.get(), "the interrupt flag must be set again")
        assertEquals(listOf(false), history(database).map { it.success })
        assertEquals(1, lock.releaseCount)
        assertFalse(lock.isHeld)
    }

    @Test
    fun `an interrupt while waiting for a held lock fails with a lock exception`() {
        val database = newDatabase()
        val lock = InMemoryMigrationLock()
        assertTrue(lock.acquire(1.seconds))
        val failure = AtomicReference<Throwable>()
        val started = CountDownLatch(1)
        val worker =
            thread {
                started.countDown()
                try {
                    Shift.configure(database, ShiftTestSupport.registry("1")) { lockFactory = lock.factory }.migrate()
                } catch (thrown: Throwable) {
                    failure.set(thrown)
                }
            }
        started.await()
        worker.interrupt()
        worker.join(10_000)
        assertTrue(failure.get() is MigrationLockException, failure.get().toString())
        assertEquals(0, lock.releaseCount)
        assertTrue(lock.isHeld)
    }

    @Test
    fun `a timeout names the milliseconds and the dialect and leaves the history untouched`() {
        val database = newDatabase()
        val lock = InMemoryMigrationLock()
        assertTrue(lock.acquire(1.seconds))
        val error =
            assertFailsWith<MigrationLockException> {
                Shift
                    .configure(database, ShiftTestSupport.registry("1")) {
                        lockFactory = lock.factory
                        lockTimeout = Duration.ofMillis(50)
                    }.migrate()
            }
        val message = checkNotNull(error.message)
        assertTrue("50 ms" in message, message)
        assertTrue("H2" in message, message)
        assertFalse("jdbc:" in message, message)
        assertEquals(Duration.ofMillis(50), error.timeout)
        assertFalse(
            transaction(database) { Table("schema_history").exists() },
            "the history table must not be created before the lock is held",
        )
    }

    @Test
    fun `two concurrent runners apply every migration exactly once`() {
        repeat(ROUNDS) {
            val url = "jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1"
            val counters = List(MIGRATIONS) { AtomicInteger() }
            val registry =
                MigrationRegistry.build {
                    counters.forEachIndexed { index, counter ->
                        kotlin((index + 1).toString(), "migration ${index + 1}") {
                            counter.incrementAndGet()
                            Thread.sleep(SLEEP_MILLIS)
                        }
                    }
                }
            val lock = InMemoryMigrationLock()
            val databases = List(2) { Database.connect(url, driver = "org.h2.Driver") }
            val barrier = CyclicBarrier(2)
            val pool = Executors.newFixedThreadPool(2)
            try {
                val futures =
                    databases.map { database ->
                        pool.submit<ShiftResult> {
                            barrier.await()
                            shift(database, registry, lock).migrate()
                        }
                    }
                val results = futures.map { it.get(60, TimeUnit.SECONDS) }
                assertEquals(List(MIGRATIONS) { 1 }, counters.map { it.get() })
                assertEquals(MIGRATIONS, history(databases.first()).count { it.success })
                assertEquals(listOf(0, MIGRATIONS), results.map { it.applied.size }.sorted())
                assertEquals(listOf(0, MIGRATIONS), results.map { it.skipped.size }.sorted())
                assertEquals(2, lock.acquireCount)
                assertEquals(2, lock.releaseCount)
            } finally {
                pool.shutdownNow()
            }
        }
    }

    @Test
    fun `a lock lost after the first migration stops the run before the second`() {
        val database = newDatabase()
        val lock = InMemoryMigrationLock()
        val second = AtomicInteger()
        val registry =
            MigrationRegistry.build {
                kotlin("1", "migration 1") { lock.lost = true }
                kotlin("2", "migration 2") { second.incrementAndGet() }
            }
        val error = assertFailsWith<MigrationLockException> { shift(database, registry, lock).migrate() }
        val message = checkNotNull(error.message)
        assertTrue("lost" in message && "H2" in message, message)
        assertFalse("jdbc:" in message, message)
        assertEquals(0, second.get())
        assertEquals(listOf(1), history(database).map { it.installedRank })
        assertEquals(1, lock.releaseCount)
        assertFalse(lock.isHeld)
    }

    @Test
    fun `a lock that is lost before the baseline row is written leaves the history empty`() {
        val database = newDatabase()
        val lock = InMemoryMigrationLock()
        lock.onAcquired = { lock.lost = true }
        assertFailsWith<MigrationLockException> {
            Shift
                .configure(database, ShiftTestSupport.registry("1", "2")) {
                    lockFactory = lock.factory
                    baseline("1", "created by hand")
                }.migrate()
        }
        assertTrue(history(database).isEmpty())
        assertEquals(1, lock.releaseCount)
    }

    @Test
    fun `a lock that is lost before repair deletes the failed row keeps the row`() {
        val database = newDatabase()
        val registry = MigrationRegistry.build { kotlin("1", "failing") { error("boom") } }
        val lock = InMemoryMigrationLock()
        assertFailsWith<MigrationFailedException> { shift(database, registry, lock).migrate() }
        lock.lost = true
        assertFailsWith<MigrationLockException> { shift(database, registry, lock).repair("1") }
        assertEquals(listOf(false), history(database).map { it.success })
        assertFalse(lock.isHeld)
    }

    private companion object {
        const val ROUNDS = 20
        const val MIGRATIONS = 5
        const val SLEEP_MILLIS = 20L
    }
}
