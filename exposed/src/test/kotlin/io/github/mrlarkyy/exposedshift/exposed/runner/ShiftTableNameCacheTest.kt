package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistory
import io.github.mrlarkyy.exposedshift.exposed.history.TableNameCache
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.Things
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.exists
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * SQL migrations run as plain JDBC statements, past Exposed's per-[Database] table name cache, which the runner fills
 * when it finds an existing history table. These tests read table existence without clearing that cache themselves.
 */
class ShiftTableNameCacheTest {
    private object HalfB : Table("half_b")

    /** A database whose history table exists already, as on every run after the first. */
    private fun newH2(): Database {
        val database = Database.connect("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
        SchemaHistory().ensureCreated(database)
        return database
    }

    @Test
    fun `a table a migration created exists for the same Database after the run`() {
        val database = newH2()

        Shift.configure(database, MigrationRegistry.build { sql("db/shift-run") }).migrate()

        assertTrue(transaction(database) { Things.exists() })
    }

    @Test
    fun `a table a failed migration created before it failed exists for the same Database after the run`() {
        val database = newH2()

        assertFailsWith<MigrationFailedException> {
            Shift.configure(database, MigrationRegistry.build { sql("db/shift-half-ddl") }).migrate()
        }

        assertTrue(transaction(database) { HalfB.exists() })
    }

    @Test
    fun `instances with their own history tables run in parallel on one Database without losing a table`() {
        val database = newH2()
        val pool = Executors.newFixedThreadPool(THREADS)
        try {
            repeat(ROUNDS) { round ->
                val start = CountDownLatch(1)
                val tables = List(THREADS) { thread -> "stress_${round}_$thread" }
                val futures =
                    tables.map { table ->
                        pool.submit {
                            val registry =
                                MigrationRegistry.build {
                                    kotlin("1", "create $table") { exec("CREATE TABLE ${table}_data (id INT)") }
                                }
                            start.await()
                            Shift.configure(database, registry) { historyTable = table }.migrate()
                        }
                    }
                start.countDown()
                futures.forEach { it.get(STRESS_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
                TableNameCache.reset(database)
                transaction(database) {
                    tables.forEach { table ->
                        assertTrue(Table(table).exists(), "the history table $table is missing")
                        assertTrue(Table("${table}_data").exists(), "the table of $table is missing")
                    }
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `guarded excludes a second thread on one Database and not a thread on another`() {
        val database = newH2()
        val other = newH2()
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val secondEntered = AtomicBoolean(false)
        val pool = Executors.newFixedThreadPool(3)
        try {
            val holder =
                pool.submit {
                    TableNameCache.guarded(database) {
                        inside.countDown()
                        release.await(STRESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    }
                }
            assertTrue(inside.await(STRESS_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            val blocked = pool.submit { TableNameCache.guarded(database) { secondEntered.set(true) } }
            val free = pool.submit<Boolean> { TableNameCache.guarded(other) { true } }
            assertTrue(free.get(STRESS_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            assertFailsWith<TimeoutException> { blocked.get(BLOCK_MILLIS, TimeUnit.MILLISECONDS) }
            assertFalse(secondEntered.get())
            release.countDown()
            holder.get(STRESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            blocked.get(STRESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            assertTrue(secondEntered.get())
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun `migrate of a new history table and repair wait while another thread holds the cache guard`() {
        val database = newH2()
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(3)
        try {
            val holder =
                pool.submit {
                    TableNameCache.guarded(database) {
                        inside.countDown()
                        release.await(STRESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    }
                }
            assertTrue(inside.await(STRESS_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            val migrating =
                pool.submit<ShiftResult> {
                    val registry = MigrationRegistry.build { kotlin("1", "guarded") { exec("CREATE TABLE guarded_data (id INT)") } }
                    Shift.configure(database, registry) { historyTable = "guarded_history" }.migrate()
                }
            val repairing =
                pool.submit {
                    assertFailsWith<IllegalArgumentException> { Shift.configure(database, MigrationRegistry.build { }).repair("1") }
                }
            assertFailsWith<TimeoutException> { migrating.get(BLOCK_MILLIS, TimeUnit.MILLISECONDS) }
            assertFailsWith<TimeoutException> { repairing.get(BLOCK_MILLIS, TimeUnit.MILLISECONDS) }
            release.countDown()
            holder.get(STRESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            assertTrue(migrating.get(STRESS_TIMEOUT_SECONDS, TimeUnit.SECONDS).applied.isNotEmpty())
            repairing.get(STRESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    private companion object {
        const val THREADS = 8
        const val ROUNDS = 25
        const val STRESS_TIMEOUT_SECONDS = 60L
        const val BLOCK_MILLIS = 300L
    }
}
