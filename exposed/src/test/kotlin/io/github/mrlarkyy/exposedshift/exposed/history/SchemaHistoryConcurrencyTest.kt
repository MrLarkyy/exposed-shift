package io.github.mrlarkyy.exposedshift.exposed.history

import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.DriverManager
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals

class SchemaHistoryConcurrencyTest {
    @Test
    fun `two concurrent first uses both succeed and leave one marker`() {
        race(200) { url ->
            Database.connect(url, driver = "org.h2.Driver")
        }
    }

    @Test
    fun `concurrent first uses succeed without transaction retries`() {
        race(200) { url ->
            Database.connect(
                getNewConnection = { DriverManager.getConnection(url) },
                databaseConfig = DatabaseConfig { defaultMaxAttempts = 1 },
            )
        }
    }

    /**
     * Each racing thread gets its own [Database] object for the same H2 database. Exposed caches table names
     * per [Database] object without synchronisation (`DatabaseDialectMetadata`), so two threads sharing one
     * object can fail with a NullPointerException during that object's lazy initialisation. That is a limit of
     * Exposed, not of the history table, and the processes this test models have one object each. The
     * shared-object case through [io.github.mrlarkyy.exposedshift.exposed.runner.Shift] is pinned separately
     * in `ShiftEmbeddedLockTest`. Every round shuts its H2 database down so rounds do not accumulate.
     */
    private fun race(
        rounds: Int,
        connect: (String) -> Database,
    ) {
        val table = SchemaHistoryTable(HistoryTableName.DEFAULT)
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(rounds) {
                val url = "jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1"
                val databases = List(2) { connect(url) }
                val barrier = CyclicBarrier(2)
                val futures =
                    databases.map { database ->
                        pool.submit {
                            barrier.await(10, TimeUnit.SECONDS)
                            SchemaHistory().ensureCreated(database)
                        }
                    }
                try {
                    futures.forEach { it.get(30, TimeUnit.SECONDS) }
                    assertEquals(1, transaction(databases.first()) { table.selectAll().count() })
                } finally {
                    DriverManager.getConnection(url).use { connection ->
                        connection.createStatement().use { it.execute("SHUTDOWN") }
                    }
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
