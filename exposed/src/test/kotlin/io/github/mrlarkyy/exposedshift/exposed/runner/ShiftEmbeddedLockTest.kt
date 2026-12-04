package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.lock.H2MigrationLock
import io.github.mrlarkyy.exposedshift.exposed.lock.MigrationLock
import io.github.mrlarkyy.exposedshift.exposed.lock.SqliteMigrationLock
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.history
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.versions
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.exists
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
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
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class ShiftEmbeddedLockTest {
    @TempDir
    lateinit var directory: Path

    private class Kind(
        val label: String,
        val dialectName: String,
        val driver: String,
        val url: String,
    ) {
        fun connect(): Database = Database.connect(url, driver = driver)

        fun lock(database: Database): MigrationLock =
            when (dialectName) {
                "SQLite" -> SqliteMigrationLock.Factory.create(database, HistoryTableName.DEFAULT)
                else -> H2MigrationLock.Factory.create(database, HistoryTableName.DEFAULT)
            }
    }

    private fun kinds(name: String = "race"): List<Kind> {
        val base = directory.toString().replace('\\', '/')
        return listOf(
            Kind("SQLite file", "SQLite", "org.sqlite.JDBC", "jdbc:sqlite:$base/$name.db"),
            Kind("H2 file", "H2", "org.h2.Driver", "jdbc:h2:file:$base/$name"),
            Kind("H2 memory", "H2", "org.h2.Driver", "jdbc:h2:mem:shift_${UUID.randomUUID()};DB_CLOSE_DELAY=-1"),
        )
    }

    private fun registry(
        counter: AtomicInteger,
        pause: Long = 300,
        failFirstRun: AtomicBoolean? = null,
    ): MigrationRegistry =
        MigrationRegistry.build {
            kotlin("1", "counted") {
                counter.incrementAndGet()
                Thread.sleep(pause)
                if (failFirstRun?.getAndSet(false) == true) error("boom")
            }
            sql("db/shift-embedded-lock")
        }

    private fun race(
        kind: Kind,
        registry: MigrationRegistry,
    ): List<ShiftResult> {
        val barrier = CyclicBarrier(2)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val futures =
                List(2) {
                    executor.submit<ShiftResult> {
                        val shift = Shift.configure(kind.connect(), registry)
                        barrier.await(30, TimeUnit.SECONDS)
                        shift.migrate()
                    }
                }
            return futures.map { it.get(60, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `two runners applying the same migrations apply each exactly once`() {
        kinds().forEach { kind ->
            val counter = AtomicInteger()
            val results = race(kind, registry(counter))
            assertEquals(1, counter.get(), kind.label)
            val outcomes = results.map { versions(it.applied) to versions(it.skipped) }
            assertTrue(listOf("1", "2") to emptyList<String>() in outcomes, "${kind.label}: $outcomes")
            assertTrue(emptyList<String>() to listOf("1", "2") in outcomes, "${kind.label}: $outcomes")
            val rows = history(kind.connect())
            assertEquals(listOf("1", "2"), rows.map { it.migration.version.toString() }, kind.label)
            assertTrue(rows.all { it.success }, kind.label)
        }
    }

    /**
     * One [Database] shared by two threads calling `migrate()`: Exposed's table-name cache is not synchronised, so
     * this is safe only while the migration lock keeps Exposed metadata access serial. A fresh database per round.
     */
    @Test
    fun `two threads sharing one Database apply each migration exactly once`() {
        repeat(20) { round ->
            kinds("shared$round").forEach { kind ->
                val label = "${kind.label} round $round"
                val counter = AtomicInteger()
                val database = kind.connect()
                val registry = registry(counter, pause = 20)
                val barrier = CyclicBarrier(2)
                val executor = Executors.newFixedThreadPool(2)
                try {
                    val futures =
                        List(2) {
                            executor.submit<ShiftResult> {
                                val shift = Shift.configure(database, registry)
                                barrier.await(30, TimeUnit.SECONDS)
                                shift.migrate()
                            }
                        }
                    val results = futures.map { it.get(60, TimeUnit.SECONDS) }
                    assertEquals(1, counter.get(), label)
                    val outcomes = results.map { versions(it.applied) to versions(it.skipped) }
                    assertTrue(listOf("1", "2") to emptyList<String>() in outcomes, "$label: $outcomes")
                    assertTrue(emptyList<String>() to listOf("1", "2") in outcomes, "$label: $outcomes")
                    val rows = history(database)
                    assertEquals(listOf("1", "2"), rows.map { it.migration.version.toString() }, label)
                    assertTrue(rows.all { it.success }, label)
                } finally {
                    executor.shutdownNow()
                    if (kind.dialectName == "H2") runCatching { transaction(database) { exec("SHUTDOWN") } }
                }
            }
        }
    }

    @Test
    fun `the lock is free after a successful run`() {
        kinds().forEach { kind ->
            val database = kind.connect()
            val counter = AtomicInteger()
            Shift.configure(database, registry(counter, pause = 0)).migrate()
            val started = System.nanoTime()
            val again =
                Shift
                    .configure(kind.connect(), registry(counter, pause = 0)) { lockTimeout = Duration.ofSeconds(20) }
                    .migrate()
            assertTrue(again.applied.isEmpty(), kind.label)
            assertTrue((System.nanoTime() - started) / 1_000_000 < 10_000, kind.label)
            val other = kind.lock(kind.connect())
            assertTrue(other.acquire(2.seconds), kind.label)
            other.release()
        }
    }

    @Test
    fun `the lock is free after a failing migration`() {
        kinds().forEach { kind ->
            val database = kind.connect()
            val counter = AtomicInteger()
            val failFirstRun = AtomicBoolean(true)
            val registry = registry(counter, pause = 0, failFirstRun = failFirstRun)
            val error = assertFailsWith<MigrationFailedException>(kind.label) { Shift.configure(database, registry).migrate() }
            assertEquals("1", error.migration.version.toString(), kind.label)
            val other = kind.lock(kind.connect())
            assertTrue(other.acquire(2.seconds), kind.label)
            other.release()
            val shift = Shift.configure(database, registry)
            if (kind.dialectName == "H2") shift.repair("1")
            val result = shift.migrate()
            assertEquals(listOf("1", "2"), versions(result.applied), kind.label)
            assertEquals(2, counter.get(), kind.label)
        }
    }

    @Test
    fun `a runner times out with a lock exception while the lock is held and leaves the history alone`() {
        kinds().forEach { kind ->
            val holder = kind.lock(kind.connect())
            assertTrue(holder.acquire(2.seconds), kind.label)
            try {
                val counter = AtomicInteger()
                val error =
                    assertFailsWith<MigrationLockException>(kind.label) {
                        Shift
                            .configure(kind.connect(), registry(counter, pause = 0)) { lockTimeout = Duration.ofMillis(300) }
                            .migrate()
                    }
                val message = checkNotNull(error.message)
                assertTrue(kind.dialectName in message, "${kind.label}: $message")
                assertFalse("jdbc:" in message, message)
                assertEquals(0, counter.get(), kind.label)
            } finally {
                holder.release()
            }
            assertFalse(
                transaction(kind.connect()) { Table("schema_history").exists() },
                "${kind.label}: the history table must not be created without the lock",
            )
        }
    }

    @Test
    fun `an interrupt while waiting for the lock fails the run with a lock exception`() {
        kinds().forEach { kind ->
            val holder = kind.lock(kind.connect())
            assertTrue(holder.acquire(2.seconds), kind.label)
            try {
                val counter = AtomicInteger()
                val failure = AtomicReference<Throwable>()
                val flagAfter = AtomicBoolean()
                val started = CountDownLatch(1)
                val shift = Shift.configure(kind.connect(), registry(counter, pause = 0)) { lockTimeout = Duration.ofMinutes(5) }
                val worker =
                    thread {
                        started.countDown()
                        try {
                            shift.migrate()
                        } catch (thrown: Throwable) {
                            failure.set(thrown)
                            flagAfter.set(Thread.currentThread().isInterrupted)
                        }
                    }
                assertTrue(started.await(10, TimeUnit.SECONDS))
                worker.interrupt()
                worker.join(20_000)
                assertFalse(worker.isAlive, kind.label)
                assertIs<MigrationLockException>(failure.get(), "${kind.label}: ${failure.get()}")
                assertIs<InterruptedException>(failure.get().cause, kind.label)
                assertTrue(flagAfter.get(), "${kind.label}: the interrupt flag must be set again")
                assertEquals(0, counter.get(), kind.label)
            } finally {
                holder.release()
            }
        }
    }
}
