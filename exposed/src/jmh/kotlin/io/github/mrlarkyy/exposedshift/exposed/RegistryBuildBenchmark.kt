package io.github.mrlarkyy.exposedshift.exposed

import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import org.openjdk.jmh.annotations.Benchmark
import org.openjdk.jmh.annotations.BenchmarkMode
import org.openjdk.jmh.annotations.Level
import org.openjdk.jmh.annotations.Mode
import org.openjdk.jmh.annotations.OutputTimeUnit
import org.openjdk.jmh.annotations.Scope
import org.openjdk.jmh.annotations.Setup
import org.openjdk.jmh.annotations.State
import org.openjdk.jmh.annotations.TearDown
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/** Measures `MigrationRegistry.build` with 200 SQL files from a class path directory and 200 Kotlin migrations. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
public open class RegistryBuildBenchmark {
    private var root: Path? = null
    private var classLoader: URLClassLoader? = null

    @Setup(Level.Trial)
    public fun prepare() {
        val temp = Files.createTempDirectory("shift-registry-bench")
        root = temp
        val directory = temp.resolve("db/bench").createDirectories()
        val content = "INSERT INTO t VALUES (1, 'some text');\n".repeat(26)
        for (index in 1..COUNT) directory.resolve("V${SQL_OFFSET + index}__step.sql").writeText(content)
        classLoader = URLClassLoader(arrayOf(temp.toUri().toURL()), null)
    }

    @TearDown(Level.Trial)
    public fun cleanUp() {
        classLoader?.close()
        root?.toFile()?.deleteRecursively()
    }

    @Benchmark
    public fun build(): MigrationRegistry {
        val loader = checkNotNull(classLoader) { "setup did not run" }
        return MigrationRegistry.build {
            sql("db/bench", classLoader = loader)
            for (version in 1..COUNT) kotlin("$version", "migration $version") {}
        }
    }

    private companion object {
        const val COUNT = 200
        const val SQL_OFFSET = 1_000
    }
}
