package io.github.mrlarkyy.exposedshift.exposed.history

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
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
    fun `two concurrent first uses both succeed and leave one marker`() = race(200) { newDatabase() }

    @Test
    fun `concurrent first uses succeed without transaction retries`() =
        race(200) {
            val url = "jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1"
            Database.connect(
                getNewConnection = { DriverManager.getConnection(url) },
                databaseConfig = DatabaseConfig { defaultMaxAttempts = 1 },
            )
        }

    private fun race(
        rounds: Int,
        connect: () -> Database,
    ) {
        val table = SchemaHistoryTable(HistoryTableName.DEFAULT)
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(rounds) {
                val database = connect()
                val barrier = CyclicBarrier(2)
                val futures =
                    List(2) {
                        pool.submit {
                            barrier.await(10, TimeUnit.SECONDS)
                            SchemaHistory().ensureCreated(database)
                        }
                    }
                futures.forEach { it.get(30, TimeUnit.SECONDS) }
                assertEquals(1, transaction(database) { table.selectAll().count() })
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
