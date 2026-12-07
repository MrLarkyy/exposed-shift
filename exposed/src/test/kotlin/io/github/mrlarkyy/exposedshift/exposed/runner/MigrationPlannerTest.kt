package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.history.HistoryEntry
import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import io.github.mrlarkyy.exposedshift.core.migration.MigrationKind
import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MigrationPlannerTest {
    private fun v(text: String) = MigrationVersion.parse(text)

    private fun registry(vararg versions: String) = MigrationRegistry.build { versions.forEach { kotlin(it, "migration $it") {} } }

    private fun row(
        rank: Int,
        migration: Migration,
        success: Boolean = true,
    ) = HistoryEntry(rank, migration, "tester", Instant.EPOCH, 1, success)

    private fun applied(
        registry: MigrationRegistry,
        rank: Int,
        version: String,
    ) = row(rank, registry.migration(version))

    private fun MigrationRegistry.migration(version: String): Migration = checkNotNull(entry(v(version))).migration

    private fun baselineRow(
        rank: Int,
        version: String,
        description: String = "baseline",
    ) = row(rank, BaselineMigration.of(v(version), description))

    private fun configured(
        version: String,
        description: String = "baseline",
    ) = BaselineMigration.of(v(version), description)

    private fun versions(migrations: List<Migration>) = migrations.map { it.version.toString() }

    private fun fails(
        registry: MigrationRegistry,
        history: List<HistoryEntry>,
        baseline: Migration? = null,
    ): MigrationValidationException = assertFailsWith<MigrationValidationException> { MigrationPlanner.plan(registry, history, baseline) }

    @Test
    fun `an empty history makes every migration pending in version order`() {
        val plan = MigrationPlanner.plan(registry("10", "2", "1.5"), emptyList(), null)
        assertEquals(listOf("1.5", "2", "10"), plan.pending.map { it.migration.version.toString() })
        assertEquals(1, plan.nextRank)
        assertTrue(plan.skipped.isEmpty())
        assertNull(plan.baseline)
        assertNull(plan.baselineToRecord)
    }

    @Test
    fun `an applied registry has nothing pending`() {
        val registry = registry("1", "2")
        val plan = MigrationPlanner.plan(registry, listOf(applied(registry, 1, "1"), applied(registry, 2, "2")), null)
        assertTrue(plan.pending.isEmpty())
        assertEquals(listOf("1", "2"), versions(plan.skipped))
        assertEquals(3, plan.nextRank)
    }

    @Test
    fun `only the migrations after the applied ones are pending`() {
        val registry = registry("1", "2", "3")
        val plan = MigrationPlanner.plan(registry, listOf(applied(registry, 1, "1")), null)
        assertEquals(listOf("2", "3"), plan.pending.map { it.migration.version.toString() })
        assertEquals(listOf("1"), versions(plan.skipped))
        assertEquals(2, plan.nextRank)
    }

    @Test
    fun `a changed checksum names the version, the description and both checksums`() {
        val registry = registry("1")
        val stored = Migration(v("1"), "migration 1", MigrationKind.KOTLIN, MigrationChecksum.ofText("other"))
        val error = fails(registry, listOf(row(1, stored)))
        assertEquals(v("1"), error.version)
        assertIs<MigrationValidationReason.ChecksumMismatch>(error.reason)
        val message = checkNotNull(error.message)
        assertTrue("\"migration 1\"" in message)
        assertTrue(stored.checksum.toString() in message)
        assertTrue(registry.migration("1").checksum.toString() in message)
    }

    @Test
    fun `a changed kind fails naming the version`() {
        val registry = registry("1")
        val registered = registry.migration("1")
        val stored = Migration(v("1"), registered.description, MigrationKind.SQL, registered.checksum)
        assertIs<MigrationValidationReason.KindChanged>(fails(registry, listOf(row(1, stored))).reason)
    }

    @Test
    fun `switching an applied migration between kotlin and kotlinWithoutTransaction fails in both directions`() {
        val inTransaction = MigrationRegistry.build { kotlin("1", "same") {} }
        val outside = MigrationRegistry.build { kotlinWithoutTransaction("1", "same") {} }
        assertEquals(v("1"), fails(outside, listOf(applied(inTransaction, 1, "1"))).version)
        assertEquals(v("1"), fails(inTransaction, listOf(applied(outside, 1, "1"))).version)
    }

    @Test
    fun `a changed description fails but a different Unicode normalisation is accepted`() {
        val registry = MigrationRegistry.build { kotlin("1", "café") {} }
        val registered = registry.migration("1")
        val decomposed = Migration(v("1"), "café", registered.kind, registered.checksum)
        assertTrue(MigrationPlanner.plan(registry, listOf(row(1, decomposed)), null).pending.isEmpty())
        val renamed = Migration(v("1"), "cafe", registered.kind, registered.checksum)
        val error = fails(registry, listOf(row(1, renamed)))
        assertEquals(v("1"), error.version)
        assertIs<MigrationValidationReason.DescriptionChanged>(error.reason)
    }

    @Test
    fun `an unknown applied version above the registered ones is a downgrade`() {
        val registry = registry("1", "2")
        val unknown = Migration(v("3"), "three", MigrationKind.SQL, MigrationChecksum.ofText("3"))
        val error = fails(registry, listOf(applied(registry, 1, "1"), row(2, unknown)))
        assertEquals(v("3"), error.version)
        assertIs<MigrationValidationReason.NewerApplied>(error.reason)
        assertTrue("downgrade" in checkNotNull(error.message))
    }

    @Test
    fun `an unknown applied version below the newest registered one is a missing migration`() {
        val registry = registry("1", "3")
        val unknown = Migration(v("2"), "two", MigrationKind.SQL, MigrationChecksum.ofText("2"))
        val error = fails(registry, listOf(applied(registry, 1, "1"), row(2, unknown)))
        assertEquals(v("2"), error.version)
        assertIs<MigrationValidationReason.MissingMigration>(error.reason)
        assertTrue("missing" in checkNotNull(error.message))
    }

    @Test
    fun `a pending migration older than the highest applied one fails naming both`() {
        val registry = registry("1", "2", "3")
        val error = fails(registry, listOf(applied(registry, 1, "1"), applied(registry, 2, "3")))
        assertEquals(v("2"), error.version)
        assertIs<MigrationValidationReason.OutOfOrder>(error.reason)
        val message = checkNotNull(error.message)
        assertTrue("2" in message && "3" in message)
    }

    @Test
    fun `a failed row refuses the run for a known and for an unknown version`() {
        val registry = registry("1", "2")
        val known = fails(registry, listOf(row(1, registry.migration("1"), success = false)))
        assertEquals(v("1"), known.version)
        assertIs<MigrationValidationReason.FailedMigration>(known.reason)
        val unknown = Migration(v("9"), "nine", MigrationKind.SQL, MigrationChecksum.ofText("9"))
        val unregistered = fails(registry, listOf(row(1, unknown, success = false)))
        assertEquals(v("9"), unregistered.version)
        assertTrue("Shift.repair(\"9\")" in checkNotNull(unregistered.message))
    }

    @Test
    fun `the first failed row by rank is the one reported`() {
        val registry = registry("1", "2", "3")
        val history =
            listOf(
                applied(registry, 1, "1"),
                row(2, registry.migration("2"), success = false),
                row(3, registry.migration("3"), success = false),
            )
        val error = fails(registry, history)
        assertEquals(v("2"), error.version)
        assertTrue("rank 2" in checkNotNull(error.message))
    }

    @Test
    fun `a failed baseline row is still reported as corrupt`() {
        val registry = registry("1", "2")
        val failedBaseline = HistoryEntry(1, BaselineMigration.of(v("1"), "baseline"), "tester", Instant.EPOCH, 1, false)
        val message = checkNotNull(fails(registry, listOf(failedBaseline)).message)
        assertTrue("corrupt" in message, message)
    }

    @Test
    fun `a version written as 1_0 in the history equals 1 in the registry`() {
        val registry = registry("1")
        val registered = registry.migration("1")
        val stored = Migration(v("1.0"), registered.description, registered.kind, registered.checksum)
        val plan = MigrationPlanner.plan(registry, listOf(row(1, stored)), null)
        assertTrue(plan.pending.isEmpty())
        assertEquals(1, plan.skipped.size)
    }

    @Test
    fun `a configured baseline on an empty history is recorded at rank 1`() {
        val registry = registry("1", "2", "3")
        val baseline = configured("2")
        val plan = MigrationPlanner.plan(registry, emptyList(), baseline)
        assertEquals(baseline, plan.baselineToRecord)
        assertEquals(baseline, plan.baseline)
        assertEquals(listOf("1", "2"), versions(plan.ignoredBelowBaseline))
        assertEquals(listOf("3"), plan.pending.map { it.migration.version.toString() })
        assertEquals(2, plan.nextRank)
    }

    @Test
    fun `a baseline above every registered migration leaves nothing pending`() {
        val plan = MigrationPlanner.plan(registry("1", "2"), emptyList(), configured("5"))
        assertTrue(plan.pending.isEmpty())
        assertEquals(listOf("1", "2"), versions(plan.ignoredBelowBaseline))
        assertEquals(configured("5"), plan.baselineToRecord)
    }

    @Test
    fun `a configured baseline is refused when the history has migration rows`() {
        val registry = registry("1", "2")
        val error = fails(registry, listOf(applied(registry, 1, "1")), configured("1"))
        assertEquals(v("1"), error.version)
        assertIs<MigrationValidationReason.BaselineConflict>(error.reason)
    }

    @Test
    fun `a configured baseline is refused when only a failed row exists`() {
        val registry = registry("1", "2")
        val error = fails(registry, listOf(row(1, registry.migration("1"), success = false)), configured("1"))
        assertTrue("did not finish" in checkNotNull(error.message))
    }

    @Test
    fun `a recorded baseline is refused when a different one is configured`() {
        val registry = registry("1", "2", "3")
        val error = fails(registry, listOf(baselineRow(1, "2")), configured("3"))
        val message = checkNotNull(error.message)
        assertTrue("2" in message && "3" in message)
    }

    @Test
    fun `the same baseline version is accepted and the stored row wins over a different description`() {
        val registry = registry("1", "2", "3")
        val stored = baselineRow(1, "2", "legacy")
        val plan = MigrationPlanner.plan(registry, listOf(stored), configured("2.0", "other"))
        assertEquals(stored.migration, plan.baseline)
        assertNull(plan.baselineToRecord)
        assertEquals(listOf("3"), plan.pending.map { it.migration.version.toString() })
        assertEquals(2, plan.nextRank)
    }

    @Test
    fun `a recorded baseline is honoured without configuration`() {
        val registry = registry("1", "2", "3")
        val plan = MigrationPlanner.plan(registry, listOf(baselineRow(1, "2")), null)
        assertEquals(listOf("1", "2"), versions(plan.ignoredBelowBaseline))
        assertEquals(listOf("3"), plan.pending.map { it.migration.version.toString() })
    }

    @Test
    fun `migrations at or below the baseline are not verified`() {
        val registry = registry("1", "2")
        val changed = Migration(v("1"), "changed", MigrationKind.SQL, MigrationChecksum.ofText("x"))
        val plan = MigrationPlanner.plan(registry, listOf(baselineRow(1, "2"), row(2, changed)), null)
        assertEquals(listOf("1", "2"), versions(plan.ignoredBelowBaseline))
    }

    @Test
    fun `a baseline row that is not the first row is corrupt history`() {
        val registry = registry("1", "2", "3")
        val error = fails(registry, listOf(applied(registry, 1, "1"), baselineRow(2, "2")))
        assertIs<MigrationValidationReason.CorruptHistory>(error.reason)
        assertTrue("corrupt" in checkNotNull(error.message))
    }

    @Test
    fun `two baseline rows are corrupt history`() {
        val registry = registry("1", "2", "3")
        val error = fails(registry, listOf(baselineRow(1, "1"), baselineRow(2, "2")))
        assertTrue("corrupt" in checkNotNull(error.message))
    }

    @Test
    fun `a baseline row marked as failed is corrupt history`() {
        val registry = registry("1")
        val failed = row(1, BaselineMigration.of(v("1"), "baseline"), success = false)
        assertTrue("corrupt" in checkNotNull(fails(registry, listOf(failed)).message))
    }

    @Test
    fun `a baseline row whose version was edited without its checksum is corrupt history`() {
        val registry = registry("1", "2", "3", "5")
        val original = BaselineMigration.of(v("2"), "baseline")
        val tampered = row(1, Migration(v("5"), original.description, original.kind, original.checksum))
        val error = fails(registry, listOf(tampered))
        val message = checkNotNull(error.message)
        assertTrue("corrupt" in message)
        assertTrue("5" in message)
    }

    @Test
    fun `an untouched recorded baseline with a dotted or dated version is honoured`() {
        val registry = registry("1.0", "2024.10.01", "2024.11.01")
        for (version in listOf("1.0", "2024.10.01")) {
            val stored = baselineRow(1, version, "legacy")
            val plan = MigrationPlanner.plan(registry, listOf(stored), null)
            assertEquals(stored.migration, plan.baseline)
        }
    }

    @Test
    fun `descriptions in messages are quoted and cut`() {
        val registry = registry("1")
        val hostile = "é".repeat(150)
        val stored = Migration(v("1"), hostile, MigrationKind.KOTLIN, registry.migration("1").checksum)
        val message = checkNotNull(fails(registry, listOf(row(1, stored))).message)
        assertTrue('é' !in message)
        assertTrue("...(150 chars)" in message)
    }
}
