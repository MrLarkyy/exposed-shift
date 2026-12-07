package io.github.mrlarkyy.exposedshift.exposed.scenario

import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import io.github.mrlarkyy.exposedshift.core.migration.MigrationKind
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.MigrationFailedException
import io.github.mrlarkyy.exposedshift.exposed.runner.MigrationValidationException
import io.github.mrlarkyy.exposedshift.exposed.runner.Shift
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftResult
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.history
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.registry
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.thingCount
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.thingsExist
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.v
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.versions
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val CONCURRENT_MIGRATIONS = 3
private const val BARRIER_TIMEOUT_SECONDS = 60L
private const val RUN_TIMEOUT_MINUTES = 5L
private const val HOLD_PAST_BUSY_TIMEOUT_SECONDS = 4L

/** A description with Latin-1, Cyrillic and CJK characters and a character outside the basic multilingual plane. */
private const val NON_ASCII_DESCRIPTION = "café Привет 日本語 😀"

/**
 * Runner behaviour every supported database must show: order, checksums, refusals, baseline, the history table,
 * concurrent runners and failed migrations. A subclass names the databases through [targets]; each scenario runs once
 * per target on a database [ScenarioTarget.open] returns, so scenarios never see each other's tables.
 *
 * The failure scenarios split by [ScenarioTarget.transactionalDdl]: on a [transactionalTargets] database a failed
 * migration is rolled back and retried by the next run; on a [nonTransactionalTargets] database a half-applied
 * migration stays recorded as failed, blocks the run and is repaired by hand.
 *
 * The scenarios use the resources `db/shift-run`, `db/shift-run-edited`, `db/shift-run-failing` (V2 fails on its
 * second statement, after an insert, and V3 must not run) and `db/shift-half-ddl` (a script that fails on a repeated `CREATE TABLE` after DDL that
 * stays on databases that commit DDL at once); their SQL files hold
 * several statements, so a target's connection must accept them.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class ShiftScenarios {
    /** The databases the scenarios run on. */
    abstract fun targets(): List<ScenarioTarget>

    /** The [targets] whose DDL is rolled back with the transaction. */
    fun transactionalTargets(): List<ScenarioTarget> = targets().filter { it.transactionalDdl }

    /** The [targets] whose DDL takes effect at once and stays after a failure. */
    fun nonTransactionalTargets(): List<ScenarioTarget> = targets().filterNot { it.transactionalDdl }

    private fun migrate(
        database: Database,
        registry: MigrationRegistry,
    ): ShiftResult = Shift.configure(database, registry).migrate()

    private fun mixedRegistry() =
        MigrationRegistry.build {
            sql("db/shift-run")
            kotlin("3", "add rows") { exec("INSERT INTO things (id, name) VALUES (2, 'second')") }
        }

    private fun baselineRun(
        database: Database,
        registry: MigrationRegistry,
        baseline: String? = null,
        description: String = "baseline",
    ): ShiftResult = Shift.configure(database, registry) { if (baseline != null) baseline(baseline, description) }.migrate()

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `an empty database gets SQL and Kotlin migrations in order with their checksums`(target: ScenarioTarget) {
        val database = target.open()
        val registry = mixedRegistry()
        val result = migrate(database, registry)
        assertEquals(listOf("1", "2", "3"), versions(result.applied))
        assertTrue(result.skipped.isEmpty())
        assertNull(result.baseline)
        assertFalse(result.baselineRecorded)
        val rows = history(database)
        assertEquals(listOf(1, 2, 3), rows.map { it.installedRank })
        assertEquals(listOf(MigrationKind.SQL, MigrationKind.SQL, MigrationKind.KOTLIN), rows.map { it.migration.kind })
        assertEquals(registry.migrationSet.migrations.map { it.checksum }, rows.map { it.migration.checksum })
        assertTrue(rows.all { it.success && it.appliedBy == "exposed-shift" })
        assertTrue(thingsExist(database))
        assertEquals(2, thingCount(database))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `a second run applies nothing and skips everything`(target: ScenarioTarget) {
        val database = target.open()
        val registry = mixedRegistry()
        migrate(database, registry)
        val result = migrate(database, registry)
        assertTrue(result.applied.isEmpty())
        assertEquals(listOf("1", "2", "3"), versions(result.skipped))
        assertEquals(3, history(database).size)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `a new migration is applied alone at the next rank`(target: ScenarioTarget) {
        val database = target.open()
        migrate(database, MigrationRegistry.build { sql("db/shift-run") })
        val result = migrate(database, mixedRegistry())
        assertEquals(listOf("3"), versions(result.applied))
        assertEquals(listOf("1", "2"), versions(result.skipped))
        assertEquals(3, history(database).last().installedRank)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `an edited SQL file is refused and nothing is applied`(target: ScenarioTarget) {
        val database = target.open()
        migrate(database, MigrationRegistry.build { sql("db/shift-run-edited") })
        val error =
            assertFailsWith<MigrationValidationException> {
                migrate(database, MigrationRegistry.build { sql("db/shift-run") })
            }
        assertEquals(v("1"), error.version)
        assertEquals(1, history(database).size)
        assertFalse(checkNotNull(error.message).contains("jdbc:"))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `a renamed description is refused`(target: ScenarioTarget) {
        val database = target.open()
        migrate(database, MigrationRegistry.build { kotlin("1", "first") {} })
        val renamed = MigrationRegistry.build { kotlin("1", "renamed") {} }
        val error = assertFailsWith<MigrationValidationException> { migrate(database, renamed) }
        assertEquals(v("1"), error.version)
        assertEquals(1, history(database).size)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `an applied version above the registry is a downgrade`(target: ScenarioTarget) {
        val database = target.open()
        migrate(database, registry("1", "2"))
        val error = assertFailsWith<MigrationValidationException> { migrate(database, registry("1")) }
        assertEquals(v("2"), error.version)
        assertEquals(2, history(database).size)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `an applied version missing below the highest is refused`(target: ScenarioTarget) {
        val database = target.open()
        migrate(database, registry("1", "2", "3"))
        val error = assertFailsWith<MigrationValidationException> { migrate(database, registry("1", "3")) }
        assertEquals(v("2"), error.version)
        assertEquals(3, history(database).size)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `a pending migration older than the highest applied is refused`(target: ScenarioTarget) {
        val database = target.open()
        migrate(database, registry("1", "3"))
        assertFailsWith<MigrationValidationException> { migrate(database, registry("1", "2", "3")) }
        assertEquals(2, history(database).size)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `a baseline is recorded first and the migrations above it run`(target: ScenarioTarget) {
        val database = target.open()
        val bodyRuns = AtomicInteger()
        val registry =
            MigrationRegistry.build {
                listOf("1", "2", "3", "4").forEach { version ->
                    kotlin(version, "migration $version") { bodyRuns.incrementAndGet() }
                }
            }
        val result = baselineRun(database, registry, baseline = "2")
        assertEquals(listOf("3", "4"), versions(result.applied))
        assertEquals(listOf("1", "2"), versions(result.ignoredBelowBaseline))
        assertTrue(result.baselineRecorded)
        assertEquals(v("2"), result.baseline?.version)
        assertEquals(2, bodyRuns.get())
        val rows = history(database)
        assertEquals(listOf(1, 2, 3), rows.map { it.installedRank })
        val row = rows.first()
        assertEquals(MigrationKind.BASELINE, row.migration.kind)
        assertEquals(v("2"), row.migration.version)
        assertEquals(MigrationChecksum.ofText("baseline\n2\nbaseline"), row.migration.checksum)
        assertTrue(row.success)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `a recorded baseline is honoured on the next run`(target: ScenarioTarget) {
        val database = target.open()
        val registry = registry("1", "2", "3")
        baselineRun(database, registry, baseline = "2")
        val again = baselineRun(database, registry, baseline = "2")
        assertTrue(again.applied.isEmpty())
        assertFalse(again.baselineRecorded)
        assertEquals(listOf("3"), versions(again.skipped))
        val withoutConfiguration = baselineRun(database, registry)
        assertEquals(v("2"), withoutConfiguration.baseline?.version)
        assertEquals(listOf("1", "2"), versions(withoutConfiguration.ignoredBelowBaseline))
        assertEquals(2, history(database).size)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `a baseline is refused after migrations were applied or when it differs from the recorded one`(target: ScenarioTarget) {
        val database = target.open()
        val registry = registry("1", "2", "3")
        migrate(database, registry)
        val applied = history(database)
        assertFailsWith<MigrationValidationException> { baselineRun(database, registry, baseline = "1") }
        assertEquals(applied, history(database))

        val other = target.open()
        baselineRun(other, registry, baseline = "2")
        val recorded = history(other)
        assertFailsWith<MigrationValidationException> { baselineRun(other, registry, baseline = "3") }
        assertEquals(recorded, history(other))
    }

    // Once on PostgreSQL 19 the lock connection failed with SQLState 08001: a client-side transport failure of the
    // unpooled test connections to the container port, not a server refusal. It did not recur in 200 runs each on
    // PostgreSQL 15 and 19 nor in 3200 connection opens per server; a failure now prints the class of its cause.
    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `two concurrent runners apply each migration exactly once`(target: ScenarioTarget) {
        assumeTrue(target.serialisedRunners, "${target.name} does not serialise concurrent runners")
        val database = target.open()
        val runs = List(CONCURRENT_MIGRATIONS) { AtomicInteger() }
        val barrier = CyclicBarrier(2)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val futures =
                List(2) {
                    pool.submit<ShiftResult> {
                        val registry =
                            MigrationRegistry.build {
                                runs.forEachIndexed { index, counter ->
                                    val version = index + 1
                                    kotlin("$version", "concurrent $version") {
                                        counter.incrementAndGet()
                                        exec("CREATE TABLE concurrent_$version (id INT)")
                                    }
                                }
                            }
                        val shift = Shift.configure(database, registry) { lockTimeout = Duration.ofMinutes(2) }
                        barrier.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                        shift.migrate()
                    }
                }
            val results = futures.map { it.get(RUN_TIMEOUT_MINUTES, TimeUnit.MINUTES) }
            assertEquals(listOf("1", "2", "3"), results.flatMap { versions(it.applied) }.sorted())
            assertEquals(List(CONCURRENT_MIGRATIONS) { 1 }, runs.map { it.get() })
            val rows = history(database)
            assertEquals((1..CONCURRENT_MIGRATIONS).toList(), rows.map { it.installedRank })
            assertTrue(rows.all { it.success })
        } finally {
            pool.shutdownNow()
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `two concurrent runners on an existing history apply each pending migration exactly once`(target: ScenarioTarget) {
        assumeTrue(target.serialisedRunners, "${target.name} does not serialise concurrent runners")
        val database = target.open()
        val runs = List(CONCURRENT_MIGRATIONS) { AtomicInteger() }

        fun registryUpTo(last: Int) =
            MigrationRegistry.build {
                for (version in 1..last) {
                    kotlin("$version", "concurrent $version") {
                        runs[version - 1].incrementAndGet()
                        exec("CREATE TABLE concurrent_$version (id INT)")
                    }
                }
            }
        migrate(database, registryUpTo(1))
        assertEquals(1, runs[0].get())
        val barrier = CyclicBarrier(2)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val futures =
                List(2) {
                    pool.submit<ShiftResult> {
                        val shift = Shift.configure(database, registryUpTo(CONCURRENT_MIGRATIONS)) { lockTimeout = Duration.ofMinutes(2) }
                        barrier.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                        shift.migrate()
                    }
                }
            val results = futures.map { it.get(RUN_TIMEOUT_MINUTES, TimeUnit.MINUTES) }
            assertEquals(listOf("2", "3"), results.flatMap { versions(it.applied) }.sorted())
            assertEquals(List(CONCURRENT_MIGRATIONS) { 1 }, runs.map { it.get() })
            val rows = history(database)
            assertEquals((1..CONCURRENT_MIGRATIONS).toList(), rows.map { it.installedRank })
            assertTrue(rows.all { it.success })
        } finally {
            pool.shutdownNow()
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `two instances with different history tables run at the same time or take turns`(target: ScenarioTarget) {
        assumeTrue(target.serialisedRunners, "${target.name} does not serialise concurrent runners")
        val database = target.open()
        val barrier = CyclicBarrier(2)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val futures =
                listOf("hist_a", "hist_b").map { historyTable ->
                    pool.submit<ShiftResult> {
                        val registry =
                            MigrationRegistry.build {
                                kotlin("1", "overlap $historyTable") {
                                    if (!target.historyTablesTakeTurns) barrier.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                                    exec("CREATE TABLE overlap_$historyTable (id INT)")
                                }
                            }
                        Shift
                            .configure(database, registry) {
                                this.historyTable = historyTable
                                lockTimeout = Duration.ofSeconds(if (target.historyTablesTakeTurns) 60 else 5)
                            }.migrate()
                    }
                }
            val results = futures.map { it.get(RUN_TIMEOUT_MINUTES, TimeUnit.MINUTES) }
            assertEquals(listOf(listOf("1"), listOf("1")), results.map { versions(it.applied) })
            for (historyTable in listOf("hist_a", "hist_b")) {
                val rows = history(database, HistoryTableName.of(historyTable))
                assertEquals(listOf(1), rows.map { it.installedRank })
                assertTrue(rows.all { it.success })
                assertTrue(tableExists(database, "overlap_$historyTable"))
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `a first run of another history table while a migration holds its write transaction waits or proceeds`(target: ScenarioTarget) {
        assumeTrue(target.serialisedRunners, "${target.name} does not serialise concurrent runners")
        val database = target.open()
        val written = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val holder =
                pool.submit<ShiftResult> {
                    val registry =
                        MigrationRegistry.build {
                            kotlin("1", "hold") {
                                exec("CREATE TABLE held (id INT)")
                                exec("INSERT INTO held (id) VALUES (1)")
                                written.countDown()
                                check(release.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS)) { "the holder was never released" }
                            }
                        }
                    Shift.configure(database, registry) { historyTable = "hist_a" }.migrate()
                }
            assertTrue(written.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            val other =
                pool.submit<ShiftResult> {
                    val registry = MigrationRegistry.build { kotlin("1", "other") { exec("CREATE TABLE other_run (id INT)") } }
                    Shift
                        .configure(database, registry) {
                            historyTable = "hist_b"
                            lockTimeout = Duration.ofSeconds(BARRIER_TIMEOUT_SECONDS)
                        }.migrate()
                }
            if (target.historyTablesTakeTurns) {
                // Longer than the SQLite driver's default busy timeout of 3 seconds: the run waits for the lock, it does not fail.
                assertFailsWith<TimeoutException> { other.get(HOLD_PAST_BUSY_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
                release.countDown()
            } else {
                assertEquals(listOf("1"), versions(other.get(RUN_TIMEOUT_MINUTES, TimeUnit.MINUTES).applied))
                release.countDown()
            }
            assertEquals(listOf("1"), versions(holder.get(RUN_TIMEOUT_MINUTES, TimeUnit.MINUTES).applied))
            assertEquals(listOf("1"), versions(other.get(RUN_TIMEOUT_MINUTES, TimeUnit.MINUTES).applied))
            for (historyTable in listOf("hist_a", "hist_b")) {
                assertTrue(history(database, HistoryTableName.of(historyTable)).all { it.success })
            }
            assertTrue(tableExists(database, "held"))
            assertTrue(tableExists(database, "other_run"))
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `a history table named like an SQL keyword is created, read, locked and rerun`(target: ScenarioTarget) {
        val database = target.open()
        val registry = registry("1", "2")
        val shift = Shift.configure(database, registry) { historyTable = "order" }
        val first = shift.migrate()
        assertEquals(listOf("1", "2"), versions(first.applied))
        val second = Shift.configure(database, registry) { historyTable = "order" }.migrate()
        assertTrue(second.applied.isEmpty())
        assertEquals(listOf("1", "2"), versions(second.skipped))
        assertEquals(listOf(1, 2), history(database, HistoryTableName.of("order")).map { it.installedRank })
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `a description with non-Latin-1 and four-byte characters round-trips and is accepted again`(target: ScenarioTarget) {
        val database = target.open()
        val registry = MigrationRegistry.build { kotlin("1", NON_ASCII_DESCRIPTION) {} }
        migrate(database, registry)
        assertEquals(listOf(NON_ASCII_DESCRIPTION), history(database).map { it.migration.description })
        val again = migrate(database, registry)
        assertTrue(again.applied.isEmpty())
        assertEquals(listOf("1"), versions(again.skipped))
    }

    private fun tableExists(
        database: Database,
        name: String,
    ): Boolean {
        require(name.all { it.isLetterOrDigit() || it == '_' }) { "The table name must be a plain identifier" }
        return try {
            transaction(database) { exec("SELECT 1 FROM $name WHERE 1 = 0") }
            true
        } catch (_: ExposedSQLException) {
            false
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("transactionalTargets")
    fun `a failing Kotlin migration is rolled back completely and retried by the next run`(target: ScenarioTarget) {
        val database = target.open()
        val runs = AtomicInteger()

        fun registry(failing: Boolean) =
            MigrationRegistry.build {
                kotlin("1", "first") {}
                kotlin("2", "creates a table then fails") {
                    runs.incrementAndGet()
                    exec("CREATE TABLE rolled_back (id INT)")
                    if (failing) error("body failed")
                }
            }
        assertFailsWith<MigrationFailedException> { migrate(database, registry(failing = true)) }
        assertFalse(tableExists(database, "rolled_back"))
        assertEquals(listOf(true), history(database).map { it.success })

        assertFailsWith<MigrationFailedException> { migrate(database, registry(failing = true)) }
        assertEquals(2, runs.get())
        migrate(database, registry(failing = false))
        assertEquals(listOf(true, true), history(database).map { it.success })
        assertEquals(listOf(1, 2), history(database).map { it.installedRank })
        assertTrue(tableExists(database, "rolled_back"))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("transactionalTargets")
    fun `a failing SQL script is rolled back with its rows and does not run later migrations`(target: ScenarioTarget) {
        val database = target.open()
        val registry = MigrationRegistry.build { sql("db/shift-run-failing") }
        val error = assertFailsWith<MigrationFailedException> { migrate(database, registry) }
        assertEquals(v("2"), error.migration.version)
        assertTrue("db/shift-run-failing/V2__broken_script.sql" in checkNotNull(error.message))
        assertEquals(0, thingCount(database))
        assertEquals(listOf(true), history(database).map { it.success })
        assertFalse(tableExists(database, "after_failure"))

        val again = assertFailsWith<MigrationFailedException> { migrate(database, registry) }
        assertEquals(v("2"), again.migration.version)
        assertEquals(0, thingCount(database))
        assertEquals(listOf(1), history(database).map { it.installedRank })
        assertFalse(tableExists(database, "after_failure"))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `a failing statement in the middle of a script is located by its line or not at all`(target: ScenarioTarget) {
        val database = target.open()
        val registry = MigrationRegistry.build { sql("db/shift-line-failing") }
        val error = assertFailsWith<MigrationFailedException> { migrate(database, registry) }
        assertEquals("V1__broken_third_statement.sql", error.fileName)
        val line = error.line
        // PostgreSQL and H2 name the statement in their message, MySQL and MariaDB run the script statement by
        // statement; SQLite reports nothing, and a wrong line is worse than none.
        if (target.name.startsWith("SQLite")) {
            assertTrue(line == null || line == 5, "${target.name}: line $line")
        } else {
            assertEquals(5, line, target.name)
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nonTransactionalTargets")
    fun `a half-applied SQL script stays failed, blocks the run and is repaired by hand`(target: ScenarioTarget) {
        val database = target.open()
        val registry = MigrationRegistry.build { sql("db/shift-half-ddl") }
        val error = assertFailsWith<MigrationFailedException> { migrate(database, registry) }
        assertEquals(v("2"), error.migration.version)
        assertTrue(tableExists(database, "half_b"))
        assertEquals(listOf(true, false), history(database).map { it.success })

        val refused = assertFailsWith<MigrationValidationException> { migrate(database, registry) }
        assertEquals(v("2"), refused.version)
        assertTrue("2" in checkNotNull(refused.message))
        assertEquals(listOf(true, false), history(database).map { it.success })

        // The script creates both tables, so repairing means removing everything it and its predecessor left behind.
        transaction(database) {
            exec("DROP TABLE half_b")
            exec("DROP TABLE half_a")
        }
        Shift.configure(database, registry).repair("2")
        val result = migrate(database, registry)
        assertEquals(listOf("2"), versions(result.applied))
        assertEquals(listOf(true, true), history(database).map { it.success })
        assertEquals(listOf(1, 2), history(database).map { it.installedRank })
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nonTransactionalTargets")
    fun `a half-applied Kotlin migration stays failed, blocks the run and is repaired by hand`(target: ScenarioTarget) {
        val database = target.open()
        val runs = AtomicInteger()

        fun registry(failing: Boolean) =
            MigrationRegistry.build {
                kotlin("1", "first") {}
                kotlin("2", "creates a table then fails") {
                    runs.incrementAndGet()
                    exec("CREATE TABLE half_kotlin (id INT)")
                    if (failing) exec("CREATE TABLE half_kotlin (id INT)")
                }
            }
        assertFailsWith<MigrationFailedException> { migrate(database, registry(failing = true)) }
        assertTrue(tableExists(database, "half_kotlin"))
        assertEquals(listOf(true, false), history(database).map { it.success })

        val refused = assertFailsWith<MigrationValidationException> { migrate(database, registry(failing = true)) }
        assertTrue("2" in checkNotNull(refused.message))
        assertEquals(1, runs.get())

        transaction(database) { exec("DROP TABLE half_kotlin") }
        Shift.configure(database, registry(failing = false)).repair("2")
        migrate(database, registry(failing = false))
        assertEquals(2, runs.get())
        assertEquals(listOf(true, true), history(database).map { it.success })
        assertEquals(listOf(1, 2), history(database).map { it.installedRank })
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `an SQL file with the no-transaction directive is applied and recorded with its file checksum`(target: ScenarioTarget) {
        val database = target.open()
        val registry = MigrationRegistry.build { sql("db/shift-no-tx") }
        val result = migrate(database, registry)
        assertEquals(listOf("1", "2"), versions(result.applied))
        val text =
            checkNotNull(javaClass.classLoader.getResourceAsStream("db/shift-no-tx/V2__insert_rows.sql")) { "missing resource" }
                .use { String(it.readBytes(), Charsets.UTF_8) }
        val rows = history(database)
        assertEquals(listOf(true, true), rows.map { it.success })
        assertEquals(MigrationChecksum.ofText(text), rows.last().migration.checksum)
        assertEquals(1, countRows(database, "no_tx_items"))
        assertTrue(migrate(database, registry).applied.isEmpty())
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `a failing no-transaction Kotlin migration keeps its first statement, blocks the run and is repaired by hand`(
        target: ScenarioTarget,
    ) {
        val database = target.open()
        val runs = AtomicInteger()

        fun registry(failing: Boolean) =
            MigrationRegistry.build {
                kotlin("1", "first") {}
                kotlinWithoutTransaction("2", "creates a table then fails") {
                    runs.incrementAndGet()
                    exec("CREATE TABLE no_tx_half (id INT)")
                    if (failing) error("body failed")
                }
            }
        val error = assertFailsWith<MigrationFailedException> { migrate(database, registry(failing = true)) }
        assertTrue("outside a transaction" in checkNotNull(error.message))
        assertTrue(tableExists(database, "no_tx_half"))
        assertEquals(listOf(true, false), history(database).map { it.success })

        val refused = assertFailsWith<MigrationValidationException> { migrate(database, registry(failing = true)) }
        assertTrue("2" in checkNotNull(refused.message))
        assertEquals(1, runs.get())

        transaction(database) { exec("DROP TABLE no_tx_half") }
        Shift.configure(database, registry(failing = false)).repair("2")
        migrate(database, registry(failing = false))
        assertEquals(2, runs.get())
        assertEquals(listOf(true, true), history(database).map { it.success })
        assertEquals(listOf(1, 2), history(database).map { it.installedRank })
    }

    private fun countRows(
        database: Database,
        table: String,
    ): Int {
        require(table.all { it.isLetterOrDigit() || it == '_' }) { "The table name must be a plain identifier" }
        return transaction(database) { exec("SELECT count(*) FROM $table") { rows -> if (rows.next()) rows.getInt(1) else 0 } } ?: 0
    }
}
