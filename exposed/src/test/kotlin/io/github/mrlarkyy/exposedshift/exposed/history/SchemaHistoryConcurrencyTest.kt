package io.github.mrlarkyy.exposedshift.exposed.history

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals

class SchemaHistoryConcurrencyTest {
    @Test
    fun `two concurrent first uses both succeed and leave one marker`() {
        val table = SchemaHistoryTable(HistoryTableName.DEFAULT)
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(10) {
                val database = newDatabase()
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
