package io.github.mrlarkyy.exposedshift.exposed.history

import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.DriverManager
import java.sql.SQLException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SchemaHistoryRetryTest {
    private fun flakyDatabase(failures: AtomicInteger): Database {
        val url = "jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1"
        val armed = AtomicInteger(0)
        val database =
            Database.connect(
                getNewConnection = {
                    if (armed.get() == 1 && failures.getAndDecrement() > 0) throw SQLException("simulated concurrent creation")
                    DriverManager.getConnection(url)
                },
                databaseConfig = DatabaseConfig { defaultMaxAttempts = 1 },
            )
        armed.set(1)
        return database
    }

    @Test
    fun `retries once after a failure of the first attempt`() {
        val database = flakyDatabase(AtomicInteger(1))
        SchemaHistory().ensureCreated(database)
        assertEquals(emptyList(), transaction(database) { SchemaHistory().readAll() })
    }

    @Test
    fun `fails when the retry fails too`() {
        val database = flakyDatabase(AtomicInteger(2))
        assertFailsWith<SQLException> { SchemaHistory().ensureCreated(database) }
    }
}
