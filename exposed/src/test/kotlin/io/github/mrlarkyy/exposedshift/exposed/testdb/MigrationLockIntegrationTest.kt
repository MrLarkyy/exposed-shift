package io.github.mrlarkyy.exposedshift.exposed.testdb

import io.github.mrlarkyy.exposedshift.exposed.dialect.MigrationDialects
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.lock.MigrationLock
import io.github.mrlarkyy.exposedshift.exposed.lock.advisoryKey
import io.github.mrlarkyy.exposedshift.exposed.lock.lockName
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.MigrationFailedException
import io.github.mrlarkyy.exposedshift.exposed.runner.MigrationLockException
import io.github.mrlarkyy.exposedshift.exposed.runner.Shift
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftResult
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.exists
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.sql.Connection
import java.sql.SQLException
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Proves the database locks against real servers. Every test names the databases it runs on with `@EnumSource`; a
 * database is added by giving [serverLock] its server-side view of the lock and by adding it to the sources.
 */
@Tag("integration")
class MigrationLockIntegrationTest {
    @TempDir
    lateinit var workDir: Path

    /** What a test needs to see of the lock on the server, which differs by database. */
    private interface ServerLock {
        /** Whether the server holds the lock of [historyTable]. */
        fun isHeld(
            database: Database,
            historyTable: String,
        ): Boolean

        /** Ends the session that holds the lock of [historyTable] and waits until the server dropped the lock. */
        fun killHolder(
            database: Database,
            historyTable: String,
        )
    }

    private object PostgresServerLock : ServerLock {
        override fun isHeld(
            database: Database,
            historyTable: String,
        ): Boolean {
            val (classId, objectId) = keyWords(database, historyTable)
            return transaction(database) {
                exec(
                    "SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND granted " +
                        "AND classid::bigint = $classId AND objid::bigint = $objectId AND objsubid = 1",
                ) { rows ->
                    rows.next()
                    rows.getLong(1)
                }
            } != 0L
        }

        override fun killHolder(
            database: Database,
            historyTable: String,
        ) {
            val (classId, objectId) = keyWords(database, historyTable)
            transaction(database) {
                exec(
                    "SELECT pg_terminate_backend(pid) FROM pg_locks WHERE locktype = 'advisory' AND granted " +
                        "AND classid::bigint = $classId AND objid::bigint = $objectId AND objsubid = 1",
                ) { rows -> while (rows.next()) rows.getBoolean(1) }
            }
            awaitUntil { !isHeld(database, historyTable) }
        }

        private fun keyWords(
            database: Database,
            historyTable: String,
        ): Pair<Long, Long> {
            val schema =
                transaction(database) {
                    exec("SELECT current_schema()") { rows ->
                        rows.next()
                        rows.getString(1)
                    }
                }
            val key = advisoryKey(checkNotNull(schema), historyTable)
            return (key ushr Int.SIZE_BITS) to (key and 0xFFFFFFFFL)
        }
    }

    private object MysqlServerLock : ServerLock {
        override fun isHeld(
            database: Database,
            historyTable: String,
        ): Boolean = holder(database, historyTable) != null

        override fun killHolder(
            database: Database,
            historyTable: String,
        ) {
            val connectionId = checkNotNull(holder(database, historyTable)) { "no session holds the lock of $historyTable" }
            transaction(database) { exec("KILL $connectionId") }
            awaitUntil { !isHeld(database, historyTable) }
        }

        /** The id of the session that holds the lock of [historyTable], or null when the lock is free. */
        private fun holder(
            database: Database,
            historyTable: String,
        ): Long? {
            val schema =
                transaction(database) {
                    exec("SELECT DATABASE()") { rows ->
                        rows.next()
                        rows.getString(1)
                    }
                }
            val name = lockName(checkNotNull(schema), historyTable)
            return transaction(database) {
                exec("SELECT IS_USED_LOCK('$name')") { rows ->
                    rows.next()
                    rows.getLong(1).takeUnless { rows.wasNull() }
                }
            }
        }
    }

    private fun serverLock(kind: TestDatabase): ServerLock =
        when (kind) {
            TestDatabase.POSTGRESQL -> PostgresServerLock
            TestDatabase.MYSQL, TestDatabase.MARIADB -> MysqlServerLock
            else -> error("no server-side lock view for $kind")
        }

    private class Case(
        val kind: TestDatabase,
        val database: Database,
        val historyTable: String,
        val server: ServerLock,
    ) {
        fun shift(
            registry: MigrationRegistry,
            timeout: Duration? = null,
            on: Database = database,
        ): Shift =
            Shift.configure(on, registry) {
                historyTable = this@Case.historyTable
                if (timeout != null) lockTimeout = timeout
            }

        fun lock(): MigrationLock = MigrationDialects.of(database).lockFactory.create(database, HistoryTableName.of(historyTable))

        fun historyExists(): Boolean = transaction(database) { Table(historyTable).exists() }

        fun history() = ShiftTestSupport.history(database, HistoryTableName.of(historyTable))

        /** A fresh lock can be taken, so nothing held it back, and the server shows no lock afterwards. */
        fun assertReleased() {
            val lock = lock()
            assertTrue(lock.acquire(200.milliseconds), "the lock was still held on ${kind.name}")
            lock.release()
            assertFalse(server.isHeld(database, historyTable), "the server still holds the lock on ${kind.name}")
        }
    }

    private fun case(kind: TestDatabase): Case = Case(kind, TestDatabases.connect(kind, workDir), "lock_${suffix()}", serverLock(kind))

    private fun suffix() = java.lang.Long.toHexString(UUID.randomUUID().mostSignificantBits)

    private fun sleepingRegistry(counters: List<AtomicInteger>) =
        MigrationRegistry.build {
            counters.forEachIndexed { index, counter ->
                kotlin((index + 1).toString(), "migration ${index + 1}") {
                    counter.incrementAndGet()
                    Thread.sleep(SLEEP_MILLIS)
                }
            }
        }

    @ParameterizedTest
    @EnumSource(value = TestDatabase::class, names = ["POSTGRESQL", "MYSQL", "MARIADB"])
    fun `two runners on one database apply each migration once`(kind: TestDatabase) {
        repeat(ROUNDS) {
            val case = case(kind)
            val counters = List(MIGRATIONS) { AtomicInteger() }
            val registry = sleepingRegistry(counters)
            val runners = listOf(case.database, TestDatabases.connect(kind, workDir))
            val barrier = CyclicBarrier(runners.size)
            val pool = Executors.newFixedThreadPool(runners.size)
            try {
                val futures =
                    runners.map { runner ->
                        pool.submit<ShiftResult> {
                            barrier.await()
                            case.shift(registry, on = runner).migrate()
                        }
                    }
                val results = futures.map { it.get(120, TimeUnit.SECONDS) }
                assertEquals(List(MIGRATIONS) { 1 }, counters.map { it.get() })
                assertEquals(MIGRATIONS, case.history().count { it.success })
                assertEquals(listOf(0, MIGRATIONS), results.map { it.applied.size }.sorted())
            } finally {
                pool.shutdownNow()
            }
            case.assertReleased()
        }
    }

    @ParameterizedTest
    @EnumSource(value = TestDatabase::class, names = ["POSTGRESQL", "MYSQL", "MARIADB"])
    fun `the lock is released after a successful run`(kind: TestDatabase) {
        val case = case(kind)
        case.shift(sleepingRegistry(listOf(AtomicInteger()))).migrate()
        case.assertReleased()
    }

    @ParameterizedTest
    @EnumSource(value = TestDatabase::class, names = ["POSTGRESQL", "MYSQL", "MARIADB"])
    fun `the lock is released after a failed migration`(kind: TestDatabase) {
        val case = case(kind)
        val registry = MigrationRegistry.build { kotlin("1", "failing") { error("boom") } }
        assertFailsWith<MigrationFailedException> { case.shift(registry).migrate() }
        case.assertReleased()
    }

    @ParameterizedTest
    @EnumSource(value = TestDatabase::class, names = ["POSTGRESQL", "MYSQL", "MARIADB"])
    fun `a run that cannot get the lock times out without touching the database and runs once the lock is free`(kind: TestDatabase) {
        val case = case(kind)
        val registry = sleepingRegistry(listOf(AtomicInteger()))
        val holder = case.lock()
        assertTrue(holder.acquire(5.seconds))
        try {
            val error = assertFailsWith<MigrationLockException> { case.shift(registry, Duration.ofMillis(500)).migrate() }
            assertEquals(Duration.ofMillis(500), error.timeout)
            assertFalse(case.historyExists(), "the history table must not be created without the lock")
        } finally {
            holder.release()
        }
        case.shift(registry, Duration.ofSeconds(5)).migrate()
        assertEquals(listOf(true), case.history().map { it.success })
    }

    @ParameterizedTest
    @EnumSource(value = TestDatabase::class, names = ["POSTGRESQL", "MYSQL", "MARIADB"])
    fun `a lock session that dies mid-run stops the run before the next migration`(kind: TestDatabase) {
        val case = case(kind)
        val second = AtomicInteger()
        val registry =
            MigrationRegistry.build {
                kotlin("1", "kills the lock session") { case.server.killHolder(case.database, case.historyTable) }
                kotlin("2", "must not run") { second.incrementAndGet() }
            }
        assertFailsWith<MigrationLockException> { case.shift(registry).migrate() }
        assertEquals(0, second.get())
        assertEquals(listOf(1), case.history().map { it.installedRank })
        case.assertReleased()
    }

    @ParameterizedTest
    @EnumSource(value = TestDatabase::class, names = ["MYSQL", "MARIADB"])
    fun `a long database and table name still get a working lock`(kind: TestDatabase) {
        val databaseName = ("shift_lock_${suffix()}_" + "d".repeat(60)).take(60)
        check(databaseName.length > 50) { "the database name must exceed 50 characters" }
        val tableName = ("lock_${suffix()}_" + "h".repeat(48)).take(48)
        check(tableName.length == 48) { "the table name must have 48 characters, not ${tableName.length}" }
        val case = Case(kind, TestDatabases.connectNewDatabase(kind, databaseName), tableName, serverLock(kind))
        assertTrue(lockName(databaseName, tableName).length <= 64)
        val counter = AtomicInteger()
        val registry = sleepingRegistry(listOf(counter))
        val holder = case.lock()
        assertTrue(holder.acquire(5.seconds))
        try {
            assertTrue(case.server.isHeld(case.database, case.historyTable))
            assertFailsWith<MigrationLockException> { case.shift(registry, Duration.ofMillis(300)).migrate() }
            assertEquals(0, counter.get())
        } finally {
            holder.release()
        }
        case.shift(registry, Duration.ofSeconds(5)).migrate()
        assertEquals(1, counter.get())
        case.assertReleased()
    }

    @ParameterizedTest
    @EnumSource(value = TestDatabase::class, names = ["POSTGRESQL", "MYSQL", "MARIADB"])
    fun `a pool of one connection fails the run within the pool timeout and leaves no lock behind`(kind: TestDatabase) {
        val case = case(kind)
        val pool = OneConnectionPool(case.database)
        try {
            val started = System.nanoTime()
            assertFails { case.shift(sleepingRegistry(listOf(AtomicInteger())), on = Database.connect(pool.dataSource)).migrate() }
            assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started) < 60, "the failure was not bounded")
            assertFalse(case.historyExists(), "no history table may exist after a run that never got a second connection")
            case.assertReleased()
        } finally {
            pool.shutdown()
        }
    }

    /** A pool that lends one real connection and fails a second request after a short wait, like a saturated pool. */
    private class OneConnectionPool(
        source: Database,
    ) {
        private val real = source.connector().connection as Connection
        private val free = Semaphore(1)

        val dataSource: DataSource =
            Proxy.newProxyInstance(DataSource::class.java.classLoader, arrayOf(DataSource::class.java)) { _, method, _ ->
                check(method.name == "getConnection") { "DataSource.${method.name} is not supported" }
                if (!free.tryAcquire(POOL_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) throw SQLException("pool timeout", "08001")
                lend()
            } as DataSource

        private fun lend(): Connection =
            Proxy.newProxyInstance(Connection::class.java.classLoader, arrayOf(Connection::class.java)) { _, method, args ->
                try {
                    if (method.name == "close") free.release() else method.invoke(real, *(args ?: emptyArray()))
                } catch (failure: InvocationTargetException) {
                    throw failure.targetException
                }
            } as Connection

        fun shutdown() = real.close()
    }

    private companion object {
        const val POOL_TIMEOUT_MILLIS = 300L
        const val ROUNDS = 5
        const val MIGRATIONS = 5
        const val SLEEP_MILLIS = 50L
    }
}

private fun awaitUntil(condition: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
    while (!condition()) {
        check(System.nanoTime() < deadline) { "the condition did not hold within 10 seconds" }
        Thread.sleep(25)
    }
}
