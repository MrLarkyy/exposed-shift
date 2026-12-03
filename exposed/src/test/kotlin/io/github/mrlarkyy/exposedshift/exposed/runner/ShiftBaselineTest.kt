package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.history.HistoryEntry
import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import io.github.mrlarkyy.exposedshift.core.migration.MigrationKind
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistory
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.history
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.v
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.versions
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ShiftBaselineTest {
    private val bodyRuns = AtomicInteger()

    private fun registry(vararg versions: String) =
        MigrationRegistry.build { versions.forEach { kotlin(it, "migration $it") { bodyRuns.incrementAndGet() } } }

    private fun run(
        database: Database,
        registry: MigrationRegistry,
        baseline: String? = null,
        description: String = "baseline",
    ) = Shift.configure(database, registry) { if (baseline != null) baseline(baseline, description) }.migrate()

    private fun append(
        database: Database,
        vararg entries: HistoryEntry,
    ) {
        val history = SchemaHistory()
        history.ensureCreated(database)
        transaction(database) { entries.forEach { history.append(it) } }
    }

    @Test
    fun `a baseline is recorded first and the migrations above it run`() {
        val database = newDatabase()
        val result = run(database, registry("1", "2", "3", "4"), baseline = "2")
        assertEquals(listOf("3", "4"), versions(result.applied))
        assertEquals(listOf("1", "2"), versions(result.ignoredBelowBaseline))
        assertTrue(result.baselineRecorded)
        assertEquals(v("2"), result.baseline?.version)
        assertEquals(2, bodyRuns.get())
        val rows = history(database)
        assertEquals(listOf(1, 2, 3), rows.map { it.installedRank })
        val row = rows[0]
        assertEquals(MigrationKind.BASELINE, row.migration.kind)
        assertEquals(v("2"), row.migration.version)
        assertEquals(MigrationChecksum.ofText("baseline\n2\nbaseline"), row.migration.checksum)
        assertEquals("baseline", row.migration.description)
        assertTrue(row.success)
    }

    @Test
    fun `a second run does nothing and reports the ignored migrations again`() {
        val database = newDatabase()
        val registry = registry("1", "2", "3")
        run(database, registry, baseline = "2")
        val result = run(database, registry, baseline = "2")
        assertTrue(result.applied.isEmpty())
        assertFalse(result.baselineRecorded)
        assertEquals(listOf("3"), versions(result.skipped))
        assertEquals(listOf("1", "2"), versions(result.ignoredBelowBaseline))
        assertEquals(2, history(database).size)
    }

    @Test
    fun `a recorded baseline is honoured without configuration`() {
        val database = newDatabase()
        val registry = registry("1", "2", "3")
        run(database, registry, baseline = "2")
        val result = run(database, registry)
        assertEquals(v("2"), result.baseline?.version)
        assertEquals(listOf("1", "2"), versions(result.ignoredBelowBaseline))
        assertFalse(result.baselineRecorded)
    }

    @Test
    fun `the same baseline version with another description is accepted`() {
        val database = newDatabase()
        val registry = registry("1", "2", "3")
        run(database, registry, baseline = "2", description = "first text")
        val result = run(database, registry, baseline = "2", description = "second text")
        assertEquals("first text", result.baseline?.description)
        assertEquals(2, history(database).size)
    }

    @Test
    fun `a baseline above every registered migration leaves nothing to run`() {
        val database = newDatabase()
        val result = run(database, registry("1", "2"), baseline = "9")
        assertTrue(result.applied.isEmpty())
        assertTrue(result.baselineRecorded)
        assertEquals(listOf("1", "2"), versions(result.ignoredBelowBaseline))
        assertEquals(0, bodyRuns.get())
    }

    @Test
    fun `a baseline is refused when migrations were applied and nothing is written`() {
        val database = newDatabase()
        val registry = registry("1", "2")
        run(database, registry)
        val before = history(database)
        val error = assertFailsWith<MigrationValidationException> { run(database, registry, baseline = "1") }
        assertNotNull(error.message)
        assertEquals(before, history(database))
    }

    @Test
    fun `a baseline that differs from the recorded one is refused`() {
        val database = newDatabase()
        val registry = registry("1", "2", "3")
        run(database, registry, baseline = "2")
        val before = history(database)
        assertFailsWith<MigrationValidationException> { run(database, registry, baseline = "3") }
        assertEquals(before, history(database))
    }

    @Test
    fun `a baseline row that is not the first is corrupt history`() {
        val database = newDatabase()
        append(
            database,
            HistoryTestSupport.entry(1, "1"),
            HistoryTestSupport.entry(2, "2", kind = MigrationKind.BASELINE),
        )
        assertFailsWith<MigrationValidationException> { run(database, registry("1", "2", "3")) }
    }

    @Test
    fun `two baseline rows are corrupt history`() {
        val database = newDatabase()
        append(
            database,
            HistoryTestSupport.entry(1, "1", kind = MigrationKind.BASELINE),
            HistoryTestSupport.entry(2, "2", kind = MigrationKind.BASELINE),
        )
        assertFailsWith<MigrationValidationException> { run(database, registry("1", "2", "3")) }
    }

    @Test
    fun `a stored baseline with an edited version column is refused`() {
        val database = newDatabase()
        run(database, registry("1", "2", "3"), baseline = "2")
        transaction(database) {
            exec("UPDATE schema_history SET version = '5' WHERE installed_rank = 1")
        }
        val error = assertFailsWith<MigrationValidationException> { run(database, registry("1", "2", "3", "4", "5")) }
        assertTrue("corrupt" in checkNotNull(error.message))
    }

    @Test
    fun `a stored baseline with a dotted version is honoured on the next run`() {
        val database = newDatabase()
        run(database, registry("1.0", "2.0"), baseline = "1.0")
        val second = run(database, registry("1.0", "2.0"))
        assertTrue(second.applied.isEmpty())
        assertEquals(v("1.0"), second.baseline?.version)
    }

    @Test
    fun `the baseline identity checksum is pinned`() {
        val migration = BaselineMigration.of(v("1.0"), "legacy schema")
        assertEquals(MigrationChecksum.ofText("baseline\n1.0\nlegacy schema"), migration.checksum)
    }
}
