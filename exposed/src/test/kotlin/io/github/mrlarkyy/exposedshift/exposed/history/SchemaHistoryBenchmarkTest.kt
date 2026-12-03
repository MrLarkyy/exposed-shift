package io.github.mrlarkyy.exposedshift.exposed.history

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.entry
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

@Tag("benchmark")
class SchemaHistoryBenchmarkTest {
    private fun filled(rows: Int): Pair<SchemaHistory, org.jetbrains.exposed.v1.jdbc.Database> {
        val database = newDatabase()
        val history = SchemaHistory()
        history.ensureCreated(database)
        transaction(database) { for (rank in 1..rows) history.append(entry(rank, "$rank")) }
        return history to database
    }

    private fun timedRead(
        history: SchemaHistory,
        database: org.jetbrains.exposed.v1.jdbc.Database,
        rows: Int,
    ) = measureTime { assertEquals(rows, transaction(database) { history.readAll() }.size) }

    @Test
    fun `reads 10000 rows within budget and scales linearly`() {
        val (small, smallDb) = filled(1_000)
        val (large, largeDb) = filled(10_000)
        timedRead(small, smallDb, 1_000)
        val smallTime = timedRead(small, smallDb, 1_000)
        val largeTime = timedRead(large, largeDb, 10_000)
        assertTrue(largeTime < 3.seconds, "took $largeTime")
        assertTrue(largeTime.inWholeMicroseconds < 25 * maxOf(smallTime.inWholeMicroseconds, 1_000), "small $smallTime large $largeTime")
    }
}
