package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestReporter
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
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

    private fun bestOfFive(
        database: Database,
        reporter: TestReporter,
        name: String,
    ): Duration {
        val registry = MigrationRegistry.build { for (version in 1..STARTUP_APPLIED) kotlin("$version", "migration $version") {} }
        val shift = Shift.configure(database, registry)
        assertEquals(STARTUP_APPLIED, shift.migrate().applied.size)
        repeat(WARM_UP_RUNS) { shift.migrate() }
        val samples =
            List(MEASURED_RUNS) {
                measureTime {
                    val result = shift.migrate()
                    assertTrue(result.applied.isEmpty(), "the run applied ${result.applied.size} migrations")
                    assertEquals(STARTUP_APPLIED, result.skipped.size)
                }
            }
        val best = samples.min()
        reporter.publishEntry("noOpMillis.$name.200", best.inWholeMilliseconds.toString())
        reporter.publishEntry("noOpSamples.$name.200", samples.joinToString())
        return best
    }

    // Measured about 1 ms (one transaction, no lock); the budget leaves room for a slow machine.
    @Test
    fun `a no-op run over 200 applied migrations stays within budget on H2`(reporter: TestReporter) {
        val best = bestOfFive(newDatabase(), reporter, "h2")
        assertTrue(best < 50.milliseconds, "best $best")
    }

    // Measured about 8 ms; SQLite no longer opens the lock file connection on a no-op run.
    @Test
    fun `a no-op run over 200 applied migrations stays within budget on SQLite`(
        reporter: TestReporter,
        @TempDir directory: Path,
    ) {
        val file = directory.resolve("noop.db").toString().replace('\\', '/')
        val database = Database.connect("jdbc:sqlite:$file", driver = "org.sqlite.JDBC")
        try {
            val best = bestOfFive(database, reporter, "sqlite")
            assertTrue(best < 50.milliseconds, "best $best")
        } finally {
            TransactionManager.closeAndUnregister(database)
        }
    }

    private companion object {
        const val STARTUP_APPLIED = 200
        const val MEASURED_RUNS = 5
        const val WARM_UP_RUNS = 3
    }
}
