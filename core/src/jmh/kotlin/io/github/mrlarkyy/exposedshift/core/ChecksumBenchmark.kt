package io.github.mrlarkyy.exposedshift.core

import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import org.openjdk.jmh.annotations.Benchmark
import org.openjdk.jmh.annotations.BenchmarkMode
import org.openjdk.jmh.annotations.Mode
import org.openjdk.jmh.annotations.OutputTimeUnit
import org.openjdk.jmh.annotations.Param
import org.openjdk.jmh.annotations.Scope
import org.openjdk.jmh.annotations.Setup
import org.openjdk.jmh.annotations.State
import java.util.concurrent.TimeUnit

/** Measures `MigrationChecksum.ofText` over SQL text with CRLF line ends and trailing spaces. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
public open class ChecksumBenchmark {
    @JvmField
    @Param("1024", "65536")
    public var bytes: Int = 0

    private var text: String = ""

    @Setup
    public fun prepare() {
        val line = "INSERT INTO t VALUES (1, 'some text');   \r\n"
        text = line.repeat(bytes / line.length + 1).take(bytes)
    }

    @Benchmark
    public fun ofText(): MigrationChecksum = MigrationChecksum.ofText(text)
}
