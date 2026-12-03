package io.github.mrlarkyy.exposedshift.core.migration

import org.junit.jupiter.api.Tag
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

@Tag("benchmark")
class MigrationBenchmarkTest {
    private val budget = 2.seconds

    @Test
    fun `assembles 10000 shuffled migrations within budget`() {
        val checksum = MigrationChecksum.ofText("select 1;")
        val ordered =
            (1..10_000).map {
                Migration(MigrationVersion.parse("2024.$it"), "migration $it", MigrationKind.SQL, checksum)
            }
        val migrations = ordered.shuffled(Random(42))
        var size = 0
        val elapsed = measureTime { size = MigrationSet.of(migrations).migrations.size }
        assertEquals(10_000, size)
        assertTrue(elapsed < budget, "took $elapsed")
    }

    @Test
    fun `checksums 5 MiB of sql within budget`() {
        val line = "INSERT INTO t VALUES (1, 'some text');  \r\n"
        val content = line.repeat(5 * 1024 * 1024 / line.length)
        val elapsed = measureTime { MigrationChecksum.ofText(content) }
        assertTrue(elapsed < budget, "took $elapsed")
    }
}
