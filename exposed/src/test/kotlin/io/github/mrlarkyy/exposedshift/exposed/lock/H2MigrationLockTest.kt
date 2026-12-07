package io.github.mrlarkyy.exposedshift.exposed.lock

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistory
import org.h2.jdbcx.JdbcConnectionPool
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.net.ConnectException
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.SQLException
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class H2MigrationLockTest {
    @TempDir
    lateinit var directory: Path

    private fun fileUrl(): String = "jdbc:h2:file:${directory.resolve("lock-${UUID.randomUUID()}").toString().replace('\\', '/')}"

    private fun memoryUrl(): String = "jdbc:h2:mem:shift_${UUID.randomUUID()};DB_CLOSE_DELAY=-1"

    private fun forEachKind(body: (String) -> Unit) {
        body(fileUrl())
        body(memoryUrl())
    }

    private fun connect(url: String): Database = Database.connect(url, driver = "org.h2.Driver")

    private fun lock(
        database: Database,
        historyTable: HistoryTableName = HistoryTableName.DEFAULT,
    ): MigrationLock = H2MigrationLock.Factory.create(database, historyTable)

    private fun <T> query(
        connection: Connection,
        sql: String,
        read: (ResultSet) -> T,
    ): T =
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { rows ->
                assertTrue(rows.next(), sql)
                read(rows)
            }
        }

    private fun sessionCount(connection: Connection): Int =
        query(connection, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS") { it.getInt(1) }

    private fun lockTimeout(connection: Connection): Int = query(connection, "SELECT LOCK_TIMEOUT()") { it.getInt(1) }

    @Test
    fun `a second lock waits out its timeout until the first is released`() {
        forEachKind { url ->
            val first = lock(connect(url))
            val second = lock(connect(url))
            assertTrue(first.acquire(2.seconds))
            val started = System.nanoTime()
            assertFalse(second.acquire(300.milliseconds))
            assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)
            first.release()
            assertTrue(second.acquire(2.seconds))
            second.release()
        }
    }

    @Test
    fun `the lock table is created once and survives release`() {
        forEachKind { url ->
            val database = connect(url)
            repeat(2) {
                val lock = lock(database)
                assertTrue(lock.acquire(2.seconds))
                lock.release()
            }
            DriverManager.getConnection(url).use { observer ->
                val sql = "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE LOWER(TABLE_NAME) = 'schema_history_lock'"
                val tables = query(observer, sql) { it.getInt(1) }
                assertEquals(1, tables)
            }
        }
    }

    @Test
    fun `a custom history table gets its own lock table`() {
        forEachKind { url ->
            val database = connect(url)
            val lock = lock(database, HistoryTableName.of("my_history"))
            assertTrue(lock.acquire(2.seconds))
            lock.release()
            DriverManager.getConnection(url).use { observer ->
                val names = mutableListOf<String>()
                observer.createStatement().use { statement ->
                    statement.executeQuery("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = 'PUBLIC'").use { rows ->
                        while (rows.next()) names.add(rows.getString(1).lowercase())
                    }
                }
                assertEquals(listOf("my_history_lock"), names)
            }
        }
    }

    @Test
    fun `locks of different history tables are held at the same time and the same table excludes`() {
        forEachKind { url ->
            val orders = lock(connect(url), HistoryTableName.of("orders_history"))
            val billing = lock(connect(url), HistoryTableName.of("billing_history"))
            val ordersAgain = lock(connect(url), HistoryTableName.of("orders_history"))
            assertTrue(orders.acquire(2.seconds))
            assertTrue(billing.acquire(2.seconds))
            assertFalse(ordersAgain.acquire(300.milliseconds))
            orders.release()
            billing.release()
        }
    }

    @Test
    fun `a history table of 48 characters gets a working lock`() {
        forEachKind { url ->
            val table = HistoryTableName.of("h".repeat(48))
            val first = lock(connect(url), table)
            val second = lock(connect(url), table)
            assertTrue(first.acquire(2.seconds))
            assertFalse(second.acquire(300.milliseconds))
            first.release()
            assertTrue(second.acquire(2.seconds))
            second.release()
        }
    }

    private fun lowerCaseUrl(): String = memoryUrl() + ";DATABASE_TO_LOWER=TRUE"

    private fun takeAndRelease(
        database: Database,
        historyTable: String,
    ) {
        val lock = lock(database, HistoryTableName.of(historyTable))
        assertTrue(lock.acquire(2.seconds))
        lock.release()
    }

    @Test
    fun `on default H2 a history table named like an existing lock table is refused and the lock table keeps its row`() {
        val database = connect(memoryUrl())
        takeAndRelease(database, "orders")
        assertFailsWith<ExposedSQLException> { SchemaHistory(HistoryTableName.of("orders_lock")).ensureCreated(database) }
        assertEquals(1, rowCount(database, "\"orders_lock\""))
    }

    @Test
    fun `on default H2 a lock taken after a history table of that name uses its own table`() {
        val database = connect(memoryUrl())
        SchemaHistory(HistoryTableName.of("orders_lock")).ensureCreated(database)
        val historyRows = rowCount(database, "orders_lock")
        takeAndRelease(database, "orders")
        assertEquals(historyRows, rowCount(database, "orders_lock"))
        assertEquals(1, rowCount(database, "\"orders_lock\""))
    }

    private fun createSchema(
        url: String,
        quotedName: String,
    ) {
        DriverManager.getConnection(url).use { connection ->
            connection.createStatement().use { it.execute("CREATE SCHEMA $quotedName") }
        }
    }

    private fun lockTables(url: String): List<String> =
        DriverManager.getConnection(url).use { observer ->
            val names = mutableListOf<String>()
            observer.createStatement().use { statement ->
                statement
                    .executeQuery(
                        "SELECT TABLE_SCHEMA, TABLE_NAME FROM INFORMATION_SCHEMA.TABLES " +
                            "WHERE TABLE_SCHEMA NOT IN ('INFORMATION_SCHEMA') ORDER BY 1, 2",
                    ).use { rows ->
                        while (rows.next()) names.add("${rows.getString(1)}.${rows.getString(2)}")
                    }
            }
            names
        }

    @Test
    fun `a qualified history table gets its lock table in that schema`() {
        forEachKind { url ->
            createSchema(url, "APP")
            val lock = lock(connect(url), HistoryTableName.of("app.schema_history"))
            assertTrue(lock.acquire(2.seconds))
            lock.release()
            assertEquals(listOf("APP.schema_history_lock"), lockTables(url))
        }
    }

    @Test
    fun `a schema named like a keyword gets its lock table`() {
        forEachKind { url ->
            createSchema(url, "\"ORDER\"")
            val lock = lock(connect(url), HistoryTableName.of("order.schema_history"))
            assertTrue(lock.acquire(2.seconds))
            lock.release()
            assertEquals(listOf("ORDER.schema_history_lock"), lockTables(url))
        }
    }

    @Test
    fun `a qualifier naming the current schema excludes the unqualified lock`() {
        forEachKind { url ->
            val qualified = lock(connect(url), HistoryTableName.of("public.schema_history"))
            val plain = lock(connect(url))
            assertTrue(qualified.acquire(2.seconds))
            assertFalse(plain.acquire(300.milliseconds))
            qualified.release()
            assertTrue(plain.acquire(2.seconds))
            plain.release()
            assertEquals(listOf("PUBLIC.schema_history_lock"), lockTables(url))
        }
    }

    @Test
    fun `a qualified lock and an unqualified lock of another schema are held at the same time`() {
        forEachKind { url ->
            createSchema(url, "APP")
            val qualified = lock(connect(url), HistoryTableName.of("app.schema_history"))
            val plain = lock(connect(url))
            assertTrue(qualified.acquire(2.seconds))
            assertTrue(plain.acquire(2.seconds))
            qualified.release()
            plain.release()
        }
    }

    @Test
    fun `a qualified lock of a missing schema fails with the lock failure and holds nothing`() {
        val url = memoryUrl()
        val lock = lock(connect(url), HistoryTableName.of("missing.schema_history"))
        assertFailsWith<IllegalStateException> { lock.acquire(300.milliseconds) }
        assertEquals(emptyList(), lockTables(url))
    }

    @Test
    fun `with DATABASE_TO_LOWER a history table named like an existing lock table is refused`() {
        val database = connect(lowerCaseUrl())
        takeAndRelease(database, "orders")
        assertFailsWith<ExposedSQLException> { SchemaHistory(HistoryTableName.of("orders_lock")).ensureCreated(database) }
        assertEquals(1, rowCount(database, "orders_lock"))
    }

    @Test
    fun `with DATABASE_TO_LOWER a lock for a table named like an existing history table is refused`() {
        val database = connect(lowerCaseUrl())
        SchemaHistory(HistoryTableName.of("orders_lock")).ensureCreated(database)
        val historyRows = rowCount(database, "orders_lock")
        val failure = assertFailsWith<IllegalStateException> { takeAndRelease(database, "orders") }
        assertEquals("The H2 migration lock could not be taken (SQLState 42S22)", failure.message)
        assertEquals(historyRows, rowCount(database, "orders_lock"))
    }

    private fun rowCount(
        database: Database,
        table: String,
    ): Int = transaction(database) { exec("SELECT COUNT(*) FROM $table") { rows -> if (rows.next()) rows.getInt(1) else -1 } ?: -1 }

    @Test
    fun `two runners that acquire for the first time both succeed`() {
        forEachKind { url ->
            val barrier = CyclicBarrier(2)
            val failures = AtomicReference<Throwable>()
            val results = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
            val workers =
                List(2) {
                    thread {
                        try {
                            val lock = lock(connect(url))
                            barrier.await()
                            results.add(lock.acquire(10.seconds))
                            Thread.sleep(100)
                            lock.release()
                        } catch (error: Throwable) {
                            failures.compareAndSet(null, error)
                        }
                    }
                }
            workers.forEach { it.join(30_000) }
            assertNull(failures.get(), failures.get()?.toString())
            assertEquals(listOf(true, true), results.toList())
        }
    }

    @Test
    fun `a pooled session is given back with its lock timeout and auto-commit unchanged`() {
        forEachKind { url ->
            val pool = JdbcConnectionPool.create(url, "", "")
            try {
                val original = pool.connection.use { lockTimeout(it) }
                val lock = lock(Database.connect(pool))
                assertTrue(lock.acquire(2.seconds))
                lock.release()
                pool.connection.use { connection ->
                    assertEquals(original, lockTimeout(connection))
                    assertTrue(connection.autoCommit)
                }
            } finally {
                pool.dispose()
            }
        }
    }

    @Test
    fun `an interrupt during the wait throws and closes the lock session`() {
        forEachKind { url ->
            val holder = lock(connect(url))
            val waiter = lock(connect(url))
            assertTrue(holder.acquire(2.seconds))
            DriverManager.getConnection(url).use { observer ->
                val failure = AtomicReference<Throwable>()
                val worker =
                    thread {
                        try {
                            waiter.acquire(30.seconds)
                        } catch (error: Throwable) {
                            failure.set(error)
                        }
                    }
                Thread.sleep(500)
                val baseline = sessionCount(observer)
                worker.interrupt()
                worker.join(10_000)
                assertFalse(worker.isAlive)
                assertIs<InterruptedException>(failure.get())
                assertEquals(baseline, sessionCount(observer) + 1)
            }
            holder.release()
            val third = lock(connect(url))
            assertTrue(third.acquire(2.seconds))
            third.release()
        }
    }

    @Test
    fun `a timeout closes the lock session`() {
        forEachKind { url ->
            val holder = lock(connect(url))
            val waiter = lock(connect(url))
            assertTrue(holder.acquire(2.seconds))
            DriverManager.getConnection(url).use { observer ->
                val before = sessionCount(observer)
                assertFalse(waiter.acquire(200.milliseconds))
                assertEquals(before, sessionCount(observer))
            }
            holder.release()
        }
    }

    @Test
    fun `release with the interrupt flag set frees the lock and keeps the flag`() {
        forEachKind { url ->
            val first = lock(connect(url))
            val second = lock(connect(url))
            assertTrue(first.acquire(2.seconds))
            Thread.currentThread().interrupt()
            try {
                first.release()
                assertTrue(Thread.currentThread().isInterrupted)
            } finally {
                Thread.interrupted()
            }
            assertTrue(second.acquire(2.seconds))
            second.release()
        }
    }

    @Test
    fun `a holder whose session ends without a release frees the lock`() {
        forEachKind { url ->
            val sessions = java.util.concurrent.CopyOnWriteArrayList<Connection>()
            val holder = lock(Database.connect(getNewConnection = { DriverManager.getConnection(url).also { sessions.add(it) } }))
            val waiter = lock(connect(url))
            assertTrue(holder.acquire(2.seconds))
            assertFalse(waiter.acquire(300.milliseconds))
            sessions.forEach { it.close() }
            assertTrue(waiter.acquire(5.seconds))
            waiter.release()
        }
    }

    @Test
    fun `ensureHeld is true while the lock is held and false before acquire and after release`() {
        forEachKind { url ->
            val lock = lock(connect(url))
            assertFalse(lock.ensureHeld())
            assertTrue(lock.acquire(2.seconds))
            assertTrue(lock.ensureHeld())
            lock.release()
            assertFalse(lock.ensureHeld())
        }
    }

    @Test
    fun `ensureHeld is false once the lock session was closed`() {
        forEachKind { url ->
            val sessions = java.util.concurrent.CopyOnWriteArrayList<Connection>()
            val holder = lock(Database.connect(getNewConnection = { DriverManager.getConnection(url).also { sessions.add(it) } }))
            assertTrue(holder.acquire(2.seconds))
            sessions.forEach { it.close() }
            assertFalse(holder.ensureHeld())
            assertFailsWith<IllegalStateException> { holder.release() }
            assertFalse(holder.ensureHeld())
        }
    }

    private fun failingLock(
        url: String,
        failing: Set<String>,
    ): MigrationLock = lock(DriverFailingConnection(DriverManager.getConnection(url), failing).database())

    private fun assertLockFailure(
        message: String,
        error: IllegalStateException,
    ) {
        assertEquals("$message (SQLState ${DriverFailingConnection.SQL_STATE})", error.message)
        assertEquals(
            listOf("The H2 migration lock session could not be closed (SQLState ${DriverFailingConnection.SQL_STATE})"),
            error.suppressed.map { it.message },
        )
        DriverFailingConnection.assertNoDriverDetail(error)
    }

    @Test
    fun `a failure while deriving the lock table of a qualified name throws a lock failure without the driver errors`() {
        val database = DriverFailingConnection(DriverManager.getConnection(memoryUrl()), setOf("commit")).database()
        val lock = lock(database, HistoryTableName.of("public.schema_history"))
        val error = assertFailsWith<IllegalStateException> { lock.acquire(1.seconds) }
        assertTrue(error.message.orEmpty().startsWith("The H2 migration lock could not be taken (SQLState "), error.message)
        DriverFailingConnection.assertNoDriverDetail(error)
        assertFalse(lock.ensureHeld())
    }

    @Test
    fun `a qualified keyword table part is refused and a plain one shares the lock table of the unqualified name`() {
        val url = memoryUrl()
        val database = connect(url)
        val refused = assertFailsWith<IllegalStateException> { lock(database, HistoryTableName.of("public.order")).acquire(1.seconds) }
        assertTrue(refused.message.orEmpty().contains("public.order"), refused.message)
        val plain = lock(database, HistoryTableName.of("history"))
        assertTrue(plain.acquire(1.seconds))
        val qualified = lock(database, HistoryTableName.of("public.history"))
        assertFalse(qualified.acquire(300.milliseconds))
        plain.release()
        assertTrue(qualified.acquire(1.seconds))
        qualified.release()
    }

    @Test
    fun `a driver failure on the session settings and on close throws lock failures without the driver errors`() {
        val lock = failingLock(memoryUrl(), setOf("getAutoCommit", "close"))
        val error = assertFailsWith<IllegalStateException> { lock.acquire(1.seconds) }
        assertLockFailure("The H2 migration lock could not be taken", error)
        assertFalse(lock.ensureHeld())
    }

    @Test
    fun `a driver failure on the lock table and on every cleanup step throws lock failures without the driver errors`() {
        val lock = failingLock(memoryUrl(), setOf("createStatement", "rollback", "close"))
        val error = assertFailsWith<IllegalStateException> { lock.acquire(1.seconds) }
        assertLockFailure("The H2 migration lock table could not be prepared", error)
        assertFalse(lock.ensureHeld())
    }

    @Test
    fun `a rollback that fails after a busy lock row throws lock failures without the driver errors`() {
        val url = memoryUrl()
        val holder = lock(connect(url))
        assertTrue(holder.acquire(2.seconds))
        val waiter = failingLock(url, setOf("rollback", "close"))
        val error = assertFailsWith<IllegalStateException> { waiter.acquire(1.seconds) }
        assertLockFailure("The H2 migration lock could not be taken", error)
        holder.release()
    }

    @Test
    fun `a release whose rollback and close fail throws a lock failure without the driver errors`() {
        val lock = failingLock(memoryUrl(), setOf("rollback", "close"))
        assertTrue(lock.acquire(2.seconds))
        val error = assertFailsWith<IllegalStateException> { lock.release() }
        assertEquals("The H2 migration lock could not be released (SQLState ${DriverFailingConnection.SQL_STATE})", error.message)
        assertTrue(error.suppressed.isEmpty())
        DriverFailingConnection.assertNoDriverDetail(error)
        assertFalse(lock.ensureHeld())
    }

    @Test
    fun `a lock not taken in time whose session fails to close throws a lock failure without the driver errors`() {
        val url = memoryUrl()
        val holder = lock(connect(url))
        assertTrue(holder.acquire(2.seconds))
        val waiter = failingLock(url, setOf("close"))
        val error = assertFailsWith<IllegalStateException> { waiter.acquire(300.milliseconds) }
        assertEquals("The H2 migration lock session could not be closed (SQLState ${DriverFailingConnection.SQL_STATE})", error.message)
        assertTrue(error.suppressed.isEmpty())
        DriverFailingConnection.assertNoDriverDetail(error)
        holder.release()
    }

    @Test
    fun `a lock that was never acquired can be released`() {
        lock(connect(memoryUrl())).release()
    }

    @Test
    fun `acquiring twice without a release is refused`() {
        val first = lock(connect(memoryUrl()))
        assertTrue(first.acquire(2.seconds))
        assertFailsWith<IllegalStateException> { first.acquire(1.seconds) }
        first.release()
    }

    @Test
    fun `a failure to open the lock connection names the SQLState and the cause class, not the driver message`() {
        val database =
            Database.connect(getNewConnection = {
                throw SQLException("host db.internal password=secret", "08001", ConnectException("refused"))
            })
        val error = assertFailsWith<IllegalStateException> { lock(database).acquire(1.seconds) }
        val message = checkNotNull(error.message)
        assertTrue("08001" in message && "java.net.ConnectException" in message, message)
        assertFalse("db.internal" in message || "secret" in message || "refused" in message, message)
        assertNull(error.cause)
    }
}
