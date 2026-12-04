package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/**
 * Catches order-of-magnitude regressions of the start-up path with 200 migrations. The bounds are loose on purpose
 * so that the test is stable in every test lane; the tight budgets are the benchmark-tagged tests and the JMH
 * benchmarks.
 */
class StartupBudgetTest {
    private val count = 200
    private val bound = 2.seconds

    @Test
    fun `a no-op run over 200 applied migrations is far below the bound`() {
        val registry = MigrationRegistry.build { for (version in 1..count) kotlin("$version", "migration $version") {} }
        val shift = Shift.configure(newDatabase(), registry)
        assertEquals(count, shift.migrate().applied.size)
        val warmUp = shift.migrate()
        assertEquals(count, warmUp.skipped.size)
        val elapsed =
            measureTime {
                val result = shift.migrate()
                assertTrue(result.applied.isEmpty(), "the run applied ${result.applied.size} migrations")
                assertEquals(count, result.skipped.size)
            }
        assertTrue(elapsed < bound, "took $elapsed")
    }

    @Test
    fun `building a registry of 200 SQL and 200 Kotlin migrations is far below the bound`(
        @TempDir directory: Path,
    ) {
        val sqlDirectory = directory.resolve("db/startup").createDirectories()
        for (version in 1..count) sqlDirectory.resolve("V${version}__step.sql").writeText("SELECT 1;\n".repeat(26))
        URLClassLoader(arrayOf(directory.toUri().toURL()), null).use { classLoader ->
            fun build(): MigrationRegistry =
                MigrationRegistry.build {
                    sql("db/startup", classLoader = classLoader)
                    for (version in count + 1..2 * count) kotlin("$version", "migration $version") {}
                }
            assertEquals(2 * count, build().migrationSet.migrations.size)
            var size = 0
            val elapsed = measureTime { size = build().migrationSet.migrations.size }
            assertEquals(2 * count, size)
            assertTrue(elapsed < bound, "took $elapsed")
        }
    }
}
