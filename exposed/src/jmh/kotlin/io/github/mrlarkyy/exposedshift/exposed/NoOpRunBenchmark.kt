package io.github.mrlarkyy.exposedshift.exposed

import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.Shift
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftResult
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.openjdk.jmh.annotations.Benchmark
import org.openjdk.jmh.annotations.BenchmarkMode
import org.openjdk.jmh.annotations.Level
import org.openjdk.jmh.annotations.Mode
import org.openjdk.jmh.annotations.OutputTimeUnit
import org.openjdk.jmh.annotations.Param
import org.openjdk.jmh.annotations.Scope
import org.openjdk.jmh.annotations.Setup
import org.openjdk.jmh.annotations.State
import org.openjdk.jmh.annotations.TearDown
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Measures `Shift.migrate` with nothing pending: lock, layout check, history read and checksum comparison. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
public open class NoOpRunBenchmark {
    @JvmField
    @Param("h2", "sqlite")
    public var dialect: String = ""

    @JvmField
    @Param("200")
    public var applied: Int = 0

    private var directory: Path? = null
    private var database: Database? = null
    private var shift: Shift? = null

    @Setup(Level.Trial)
    public fun prepare() {
        val temp = Files.createTempDirectory("shift-noop-bench")
        directory = temp
        val connected = connect(temp)
        database = connected
        val registry = MigrationRegistry.build { for (version in 1..applied) kotlin("$version", "migration $version") {} }
        val runner = Shift.configure(connected, registry)
        check(runner.migrate().applied.size == applied) { "the first run did not apply $applied migrations" }
        shift = runner
    }

    private fun connect(temp: Path): Database {
        if (dialect == "h2") {
            return Database.connect("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
        }
        check(dialect == "sqlite") { "Unknown benchmark dialect '$dialect'" }
        val file = temp.resolve("bench.db").toString().replace('\\', '/')
        return Database.connect("jdbc:sqlite:$file", driver = "org.sqlite.JDBC")
    }

    @TearDown(Level.Trial)
    public fun cleanUp() {
        database?.let { TransactionManager.closeAndUnregister(it) }
        directory?.toFile()?.deleteRecursively()
    }

    @Benchmark
    public fun migrate(): ShiftResult {
        val result = checkNotNull(shift) { "setup did not run" }.migrate()
        check(result.applied.isEmpty() && result.skipped.size == applied) { "the run was not a no-op" }
        return result
    }
}
