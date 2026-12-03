package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestReporter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

@Tag("benchmark")
class ShiftNoOpBenchmarkTest {
    private fun noOpTime(applied: Int): Duration {
        val database = newDatabase()
        val registry = MigrationRegistry.build { for (version in 1..applied) kotlin("$version", "migration $version") {} }
        val shift = Shift.configure(database, registry)
        assertEquals(applied, shift.migrate().applied.size)
        repeat(WARM_UP_RUNS) { shift.migrate() }
        return measureTime { assertEquals(applied, shift.migrate().skipped.size) }
    }

    @Test
    fun `a run with nothing to apply is fast and scales linearly`(reporter: TestReporter) {
        val small = noOpTime(200)
        val large = noOpTime(2_000)
        reporter.publishEntry("noOpMillis.200", small.inWholeMilliseconds.toString())
        reporter.publishEntry("noOpMillis.2000", large.inWholeMilliseconds.toString())
        assertTrue(large < 1.seconds, "took $large")
        assertTrue(large.inWholeMicroseconds < 25 * maxOf(small.inWholeMicroseconds, 1_000), "small $small large $large")
    }

    private companion object {
        const val WARM_UP_RUNS = 3
    }
}
