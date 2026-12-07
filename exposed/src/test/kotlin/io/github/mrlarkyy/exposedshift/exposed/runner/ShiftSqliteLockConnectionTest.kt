package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.registry
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.DriverManager
import java.sql.SQLException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShiftSqliteLockConnectionTest {
    @TempDir
    lateinit var directory: Path

    private fun database(): Database {
        val file = directory.resolve("lock-connection.db").toString().replace('\\', '/')
        return Database.connect("jdbc:sqlite:$file", driver = "org.sqlite.JDBC")
    }

    @Test
    fun `the lock file is opened with the supplied function and its URL names the lock file`() {
        val database = database()
        val urls = ArrayList<String>()
        val opened = AtomicInteger()
        val result =
            Shift
                .configure(database, registry("1", "2")) {
                    sqliteLockConnection = { url ->
                        urls.add(url)
                        opened.incrementAndGet()
                        DriverManager.getConnection(url)
                    }
                }.migrate()
        assertEquals(2, result.applied.size)
        assertEquals(1, opened.get())
        assertTrue(urls.single().startsWith("jdbc:sqlite:") && urls.single().endsWith("lock-connection.db-shift.lock"))
    }

    @Test
    fun `a function that cannot open the file fails with the lock message and without the URL`() {
        val database = database()
        val shift =
            Shift.configure(database, registry("1")) {
                sqliteLockConnection = { throw SQLException("No suitable driver found for the lock file") }
            }
        val error = assertFailsWith<IllegalStateException> { shift.migrate() }
        assertTrue("could not be opened" in checkNotNull(error.message))
        assertFalse("jdbc:" in checkNotNull(error.message))
        assertTrue(shift.history().isEmpty())
    }

    @Test
    fun `the option is ignored on a database that is not SQLite`() {
        val database = Database.connect("jdbc:h2:mem:lockopt_${System.nanoTime()};DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
        var called = false
        val result =
            Shift
                .configure(database, registry("1")) {
                    sqliteLockConnection = { url: String ->
                        called = true
                        throw IllegalStateException("not used for $url")
                    }
                }.migrate()
        assertEquals(1, result.applied.size)
        assertFalse(called)
    }
}
