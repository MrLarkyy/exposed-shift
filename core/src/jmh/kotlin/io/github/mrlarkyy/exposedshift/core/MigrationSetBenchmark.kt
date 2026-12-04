package io.github.mrlarkyy.exposedshift.core

import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import io.github.mrlarkyy.exposedshift.core.migration.MigrationKind
import io.github.mrlarkyy.exposedshift.core.migration.MigrationSet
import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion
import org.openjdk.jmh.annotations.Benchmark
import org.openjdk.jmh.annotations.BenchmarkMode
import org.openjdk.jmh.annotations.Mode
import org.openjdk.jmh.annotations.OutputTimeUnit
import org.openjdk.jmh.annotations.Scope
import org.openjdk.jmh.annotations.Setup
import org.openjdk.jmh.annotations.State
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** Measures `MigrationSet.of` over 200 migrations given in shuffled order. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
public open class MigrationSetBenchmark {
    private var migrations: List<Migration> = emptyList()

    @Setup
    public fun prepare() {
        val checksum = MigrationChecksum.ofText("SELECT 1;")
        migrations =
            (1..COUNT)
                .map { Migration(MigrationVersion.parse("$it"), "migration $it", MigrationKind.SQL, checksum) }
                .shuffled(Random(SEED))
    }

    @Benchmark
    public fun of(): MigrationSet = MigrationSet.of(migrations)

    private companion object {
        const val COUNT = 200
        const val SEED = 25
    }
}
