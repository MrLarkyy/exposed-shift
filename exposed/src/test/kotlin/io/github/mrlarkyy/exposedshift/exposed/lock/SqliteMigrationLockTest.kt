package io.github.mrlarkyy.exposedshift.exposed.lock

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class SqliteMigrationLockTest {
    @TempDir
    lateinit var directory: Path

    private fun connect(file: Path): Database = connect("jdbc:sqlite:$file")

    private fun connect(url: String): Database = Database.connect(url, driver = "org.sqlite.JDBC")

    private fun lock(database: Database): MigrationLock = SqliteMigrationLock.Factory.create(database, HistoryTableName.DEFAULT)

    private fun lockFile(file: Path): Path = file.resolveSibling("${file.fileName}-shift.lock")

    @Test
    fun `a second lock on the same file waits out its timeout until the first is released`() {
        val file = directory.resolve("app.db")
        val first = lock(connect(file))
        val second = lock(connect(file))
        assertTrue(first.acquire(1.seconds))
        val started = System.nanoTime()
        assertFalse(second.acquire(200.milliseconds))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)
        first.release()
        assertTrue(second.acquire(1.seconds))
        second.release()
    }

    @Test
    fun `ensureHeld is true while the lock is held and false before acquire and after release`() {
        val lock = lock(connect(directory.resolve("app.db")))
        assertFalse(lock.ensureHeld())
        assertTrue(lock.acquire(1.seconds))
        assertTrue(lock.ensureHeld())
        assertTrue(lock.ensureHeld())
        lock.release()
        assertFalse(lock.ensureHeld())
    }

    @Test
    fun `another runner stays excluded after a successful ensureHeld`() {
        val file = directory.resolve("app.db")
        val first = lock(connect(file))
        val other = lock(connect(file))
        assertTrue(first.acquire(1.seconds))
        assertTrue(first.ensureHeld())
        assertFalse(other.acquire(100.milliseconds))
        first.release()
    }

    @Test
    fun `ensureHeld is false when the lock connection is closed`() {
        val opened = mutableListOf<Connection>()
        val lock = recordingLock(connect(directory.resolve("app.db")), opened)
        assertTrue(lock.acquire(1.seconds))
        opened.single().close()
        assertFalse(lock.ensureHeld())
    }

    @Test
    fun `ensureHeld is false when the exclusive transaction is gone`() {
        val opened = mutableListOf<Connection>()
        val lock = recordingLock(connect(directory.resolve("app.db")), opened)
        assertTrue(lock.acquire(1.seconds))
        opened.single().createStatement().use { it.execute("ROLLBACK") }
        assertFalse(lock.ensureHeld())
        opened.single().close()
    }

    @Test
    fun `ensureHeld is false when another connection took the lock after the transaction was lost`() {
        val file = directory.resolve("app.db")
        val opened = mutableListOf<Connection>()
        val first = recordingLock(connect(file), opened)
        val other = lock(connect(file))
        assertTrue(first.acquire(1.seconds))
        opened.single().createStatement().use { it.execute("ROLLBACK") }
        assertTrue(other.acquire(1.seconds))
        assertFalse(first.ensureHeld())
        other.release()
        opened.single().close()
    }

    private fun tableLock(
        database: Database,
        table: String,
    ): MigrationLock = SqliteMigrationLock.Factory.create(database, HistoryTableName.of(table))

    @Test
    fun `locks of different history tables on one file are held at the same time in two lock files`() {
        val file = directory.resolve("app.db")
        val first = tableLock(connect(file), "orders_history")
        val second = tableLock(connect(file), "billing_history")
        assertTrue(first.acquire(1.seconds))
        assertTrue(second.acquire(1.seconds))
        assertTrue(directory.resolve("app.db-shift-orders_history.lock").exists())
        assertTrue(directory.resolve("app.db-shift-billing_history.lock").exists())
        first.release()
        second.release()
    }

    @Test
    fun `a second lock on the same non-default history table is not taken`() {
        val file = directory.resolve("app.db")
        val first = tableLock(connect(file), "orders_history")
        val second = tableLock(connect(file), "orders_history")
        assertTrue(first.acquire(1.seconds))
        assertFalse(second.acquire(200.milliseconds))
        first.release()
        assertTrue(second.acquire(1.seconds))
        second.release()
    }

    @Test
    fun `the lock of the default history table uses the old lock file and is blocked by a holder of it`() {
        val file = directory.resolve("app.db")
        val lock = lock(connect(file))
        DriverManager.getConnection("jdbc:sqlite:${lockFile(file)}").use { holder ->
            holder.createStatement().use { it.execute("BEGIN EXCLUSIVE") }
            assertFalse(lock.acquire(200.milliseconds))
            holder.createStatement().use { it.execute("ROLLBACK") }
        }
        assertTrue(lock.acquire(1.seconds))
        lock.release()
        assertTrue(lockFile(file).exists())
        assertEquals(listOf("app.db-shift.lock"), directory.listDirectoryEntries("*.lock").map { it.fileName.toString() })
    }

    private fun recordingLock(
        database: Database,
        opened: MutableList<Connection>,
    ): MigrationLock = SqliteMigrationLock(database) { url -> DriverManager.getConnection(url).also { opened.add(it) } }

    @Test
    fun `a lock connection that cannot be opened fails with a constant message and no driver cause`() {
        val driverError = SQLException("unable to open /secret/path/app.db-shift.lock", "08001")
        val lock = SqliteMigrationLock(connect(directory.resolve("app.db"))) { throw driverError }
        val error = assertFailsWith<IllegalStateException> { lock.acquire(1.seconds) }
        assertEquals("The SQLite migration lock file next to the database could not be opened (SQLState 08001)", error.message)
        assertEquals(null, error.cause)
        assertTrue(error.suppressed.isEmpty())
        assertFalse(lock.ensureHeld())
    }

    @Test
    fun `a lock connection that fails before the wait and on close throws lock failures without the driver errors`() {
        val lock =
            SqliteMigrationLock(connect(directory.resolve("app.db"))) { url ->
                DriverFailingConnection(DriverManager.getConnection(url), setOf("createStatement", "close")).connection
            }
        val error = assertFailsWith<IllegalStateException> { lock.acquire(1.seconds) }
        assertEquals(
            "The SQLite migration lock file next to the database could not be locked (SQLState ${DriverFailingConnection.SQL_STATE})",
            error.message,
        )
        assertEquals(
            listOf("The SQLite migration lock connection could not be closed (SQLState ${DriverFailingConnection.SQL_STATE})"),
            error.suppressed.map { it.message },
        )
        DriverFailingConnection.assertNoDriverDetail(error)
        assertFalse(lock.ensureHeld())
    }

    @Test
    fun `a database file lookup that fails on the driver throws lock failures without the driver errors`() {
        val real = DriverManager.getConnection("jdbc:sqlite:${directory.resolve("app.db")}")
        val lock = lock(DriverFailingConnection(real, setOf("createStatement", "close")).database())
        val error = assertFailsWith<IllegalStateException> { lock.acquire(1.seconds) }
        assertEquals(
            "The SQLite database file could not be read for the migration lock (SQLState ${DriverFailingConnection.SQL_STATE})",
            error.message,
        )
        assertEquals(
            listOf(
                "The SQLite connection used to find the database file could not be closed " +
                    "(SQLState ${DriverFailingConnection.SQL_STATE})",
            ),
            error.suppressed.map { it.message },
        )
        DriverFailingConnection.assertNoDriverDetail(error)
        assertFalse(lock.ensureHeld())
    }

    private fun closeFailingLock(file: Path): MigrationLock =
        SqliteMigrationLock(connect(file)) { url ->
            DriverFailingConnection(DriverManager.getConnection(url), setOf("close")).connection
        }

    @Test
    fun `a release whose lock connection fails to close throws a lock failure without the driver error`() {
        val lock = closeFailingLock(directory.resolve("app.db"))
        assertTrue(lock.acquire(1.seconds))
        val error = assertFailsWith<IllegalStateException> { lock.release() }
        assertEquals("The SQLite migration lock could not be released (SQLState ${DriverFailingConnection.SQL_STATE})", error.message)
        assertTrue(error.suppressed.isEmpty())
        DriverFailingConnection.assertNoDriverDetail(error)
        assertFalse(lock.ensureHeld())
    }

    @Test
    fun `a lock not taken in time whose connection fails to close throws a lock failure without the driver error`() {
        val file = directory.resolve("app.db")
        val holder = lock(connect(file))
        assertTrue(holder.acquire(1.seconds))
        val waiter = closeFailingLock(file)
        val error = assertFailsWith<IllegalStateException> { waiter.acquire(200.milliseconds) }
        assertEquals(
            "The SQLite migration lock connection could not be closed (SQLState ${DriverFailingConnection.SQL_STATE})",
            error.message,
        )
        assertTrue(error.suppressed.isEmpty())
        DriverFailingConnection.assertNoDriverDetail(error)
        holder.release()
    }

    @Test
    fun `a database file lookup whose connection fails to close throws a lock failure without the driver error`() {
        val real = DriverManager.getConnection("jdbc:sqlite:${directory.resolve("app.db")}")
        val lock = lock(DriverFailingConnection(real, setOf("close")).database())
        val error = assertFailsWith<IllegalStateException> { lock.acquire(1.seconds) }
        assertEquals(
            "The SQLite connection used to find the database file could not be closed (SQLState ${DriverFailingConnection.SQL_STATE})",
            error.message,
        )
        assertTrue(error.suppressed.isEmpty())
        DriverFailingConnection.assertNoDriverDetail(error)
        assertFalse(lock.ensureHeld())
    }

    @Test
    fun `ensureHeld of a database without a file is true while acquired`() {
        val lock = lock(connect("jdbc:sqlite::memory:"))
        assertTrue(lock.acquire(1.seconds))
        assertTrue(lock.ensureHeld())
        lock.release()
        assertFalse(lock.ensureHeld())
    }

    @Test
    fun `the lock file stays after release`() {
        val file = directory.resolve("app.db")
        val lock = lock(connect(file))
        assertTrue(lock.acquire(1.seconds))
        lock.release()
        assertTrue(lockFile(file).exists())
    }

    @Test
    fun `a path with spaces works`() {
        val folder = Files.createDirectory(directory.resolve("with space"))
        val file = folder.resolve("my app.db")
        val first = lock(connect(file))
        val second = lock(connect(file))
        assertTrue(first.acquire(1.seconds))
        assertFalse(second.acquire(100.milliseconds))
        first.release()
        assertTrue(lockFile(file).exists())
    }

    @Test
    fun `release with the interrupt flag set frees the lock and keeps the flag`() {
        val file = directory.resolve("app.db")
        val first = lock(connect(file))
        val second = lock(connect(file))
        assertTrue(first.acquire(1.seconds))
        Thread.currentThread().interrupt()
        try {
            first.release()
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
        assertTrue(second.acquire(1.seconds))
        second.release()
    }

    @Test
    fun `an interrupt during the wait throws and closes the lock connection`() {
        val file = directory.resolve("app.db")
        val holder = lock(connect(file))
        val waiter = lock(connect(file))
        assertTrue(holder.acquire(1.seconds))
        val failure = AtomicReference<Throwable>()
        val worker =
            thread {
                try {
                    waiter.acquire(30.seconds)
                } catch (error: Throwable) {
                    failure.set(error)
                }
            }
        Thread.sleep(300)
        worker.interrupt()
        worker.join(5_000)
        assertFalse(worker.isAlive)
        assertIs<InterruptedException>(failure.get())
        holder.release()
        val third = lock(connect(file))
        assertTrue(third.acquire(1.seconds))
        third.release()
        directory.listDirectoryEntries().forEach { Files.delete(it) }
    }

    @Test
    fun `a shared in-memory database is not guarded and creates no file`() {
        val url = "jdbc:sqlite:file:shift_${UUID.randomUUID()}?mode=memory&cache=shared"
        val first = lock(connect(url))
        val second = lock(connect(url))
        assertTrue(first.acquire(1.seconds))
        assertTrue(second.acquire(1.seconds))
        first.release()
        second.release()
        assertTrue(directory.listDirectoryEntries().isEmpty())
    }

    @Test
    fun `a private in-memory database is not guarded`() {
        val first = lock(connect("jdbc:sqlite::memory:"))
        val second = lock(connect("jdbc:sqlite::memory:"))
        assertTrue(first.acquire(1.seconds))
        assertTrue(second.acquire(1.seconds))
        first.release()
        second.release()
    }

    @Test
    fun `a lock held by another process excludes this one until that process is killed`() {
        val file = directory.resolve("app.db")
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val argFile = Files.createTempFile("shift-holder", ".args")
        val classPath = System.getProperty("java.class.path").replace("\\", "\\\\")
        Files.writeString(argFile, "-cp \"$classPath\"\n")
        val child =
            ProcessBuilder(
                java,
                "@$argFile",
                "io.github.mrlarkyy.exposedshift.exposed.lock.SqliteLockHolder",
                file.toString(),
            ).redirectErrorStream(true).start()
        var parent: MigrationLock? = null
        var parentHeld = false
        try {
            val lines = LinkedBlockingQueue<String>()
            val output = mutableListOf<String>()
            val reader = thread(isDaemon = true) { child.inputStream.bufferedReader().forEachLine { lines.put(it) } }
            val deadline = System.nanoTime() + 60_000_000_000L
            var held = false
            while (!held) {
                val remaining = (deadline - System.nanoTime()) / 1_000_000
                val line = lines.poll(minOf(maxOf(remaining, 1), 200), TimeUnit.MILLISECONDS)
                if (line != null) {
                    if (line == SqliteLockHolder.HELD_MARKER) held = true else output += line
                } else if (!child.isAlive && !reader.isAlive && lines.isEmpty()) {
                    break
                } else if (remaining <= 0) {
                    break
                }
            }
            assertTrue(held, "The holder process did not report the lock; its output: $output")
            parent = lock(connect(file))
            parentHeld = parent.acquire(300.milliseconds)
            assertFalse(parentHeld)
            child.destroyForcibly()
            assertTrue(child.waitFor(10, TimeUnit.SECONDS))
            parentHeld = parent.acquire(5.seconds)
            assertTrue(parentHeld)
        } finally {
            if (parentHeld) parent?.release()
            runCatching { child.outputStream.close() }
            child.destroyForcibly()
            child.waitFor(10, TimeUnit.SECONDS)
            Files.deleteIfExists(argFile)
        }
    }

    @Test
    fun `a lock file that cannot be opened fails without the path`() {
        val file = directory.resolve("app.db")
        val database = connect(file)
        Files.createDirectory(directory.resolve("app.db-shift.lock"))
        val failure = assertFailsWith<IllegalStateException> { lock(database).acquire(1.seconds) }
        assertFalse(failure.message.orEmpty().contains(directory.toString()), failure.message)
    }

    @Test
    fun `a lock that was never acquired can be released`() {
        lock(connect(directory.resolve("app.db"))).release()
        assertEquals(0, directory.listDirectoryEntries().size)
    }

    @Test
    fun `acquiring twice without a release is refused`() {
        val first = lock(connect(directory.resolve("app.db")))
        assertTrue(first.acquire(1.seconds))
        assertFailsWith<IllegalStateException> { first.acquire(1.seconds) }
        first.release()
    }
}
