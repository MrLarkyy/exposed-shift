package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.history.HistoryEntry
import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.core.migration.MigrationKind
import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.registry.RegisteredMigration
import io.github.mrlarkyy.exposedshift.exposed.registry.quotedForMessage
import java.text.Normalizer
import java.util.Collections

private const val LOAD_FACTOR_NUMERATOR = 4
private const val LOAD_FACTOR_DENOMINATOR = 3

/**
 * Compares the registered migrations with the history and decides what to run. It reads nothing and writes
 * nothing, so every rule is testable without a database.
 *
 * Rules: a failed row of a migration refuses the whole run, whatever its version, until it is repaired (the first
 * one by rank is reported); an applied migration must match its registered one in kind,
 * description (compared after Unicode NFC normalisation) and checksum; an applied version the registry does not
 * know fails as a downgrade (above the highest registered version) or as a missing migration; a pending
 * migration older than the highest applied one fails; a baseline must be the first and only baseline row, and
 * migrations at or below it are ignored.
 */
internal object MigrationPlanner {
    /**
     * Plans a run.
     *
     * @param history the rows of the history table ordered by rank, without the layout marker.
     * @param configuredBaseline the baseline from the configuration, or `null`.
     * @throws MigrationValidationException if the history and the registry disagree.
     */
    fun plan(
        registry: MigrationRegistry,
        history: List<HistoryEntry>,
        configuredBaseline: Migration?,
    ): MigrationPlan {
        failDirty(history)
        val baseline = resolveBaseline(history, configuredBaseline)
        val baselineVersion = baseline.effective?.version
        val applied = HashMap<MigrationVersion, HistoryEntry>(capacityFor(history.size))
        var highestApplied: MigrationVersion? = null
        var maxRank = 0
        for (entry in history) {
            if (entry.installedRank > maxRank) maxRank = entry.installedRank
            if (entry.migration.kind == MigrationKind.BASELINE || !entry.success) continue
            val version = entry.migration.version
            applied[version] = entry
            val registered = registry.entry(version)
            if (registered == null) {
                failUnknown(registry, entry)
            } else if (baselineVersion == null || version > baselineVersion) {
                verify(registered.migration, entry)
            }
            if (highestApplied == null || version > highestApplied) highestApplied = version
        }
        val pending = ArrayList<RegisteredMigration>()
        val skipped = ArrayList<Migration>()
        val ignored = ArrayList<Migration>()
        for (registered in registry.entries) {
            val version = registered.migration.version
            when {
                baselineVersion != null && version <= baselineVersion -> {
                    ignored.add(registered.migration)
                }

                applied.containsKey(version) -> {
                    skipped.add(registered.migration)
                }

                else -> {
                    if (highestApplied != null && version < highestApplied) failOutOfOrder(version, highestApplied)
                    pending.add(registered)
                }
            }
        }
        return MigrationPlan(
            pending = Collections.unmodifiableList(pending),
            skipped = Collections.unmodifiableList(skipped),
            ignoredBelowBaseline = Collections.unmodifiableList(ignored),
            baseline = baseline.effective,
            baselineToRecord = baseline.toRecord,
            nextRank = if (baseline.toRecord != null) 2 else maxRank + 1,
        )
    }

    private fun failDirty(history: List<HistoryEntry>) {
        val entry = history.firstOrNull { !it.success && it.migration.kind != MigrationKind.BASELINE } ?: return
        val migration = entry.migration
        fail(
            "Migration ${migration.version} ${migration.description.quotedForMessage()} did not finish: its history row " +
                "(rank ${entry.installedRank}, started ${entry.appliedAt} by ${entry.appliedBy.quotedForMessage()}) is still " +
                "marked as failed, and it may be partly applied. No migration runs until it is resolved: check the schema, " +
                "fix it by hand, then call Shift.repair(\"${migration.version}\") and run again",
            MigrationValidationReason.FailedMigration(migration.version),
        )
    }

    private class BaselineDecision(
        val effective: Migration?,
        val toRecord: Migration?,
    )

    private fun resolveBaseline(
        history: List<HistoryEntry>,
        configured: Migration?,
    ): BaselineDecision {
        var recorded: HistoryEntry? = null
        for (entry in history) {
            if (entry.migration.kind != MigrationKind.BASELINE) continue
            if (recorded != null) {
                fail(
                    "The history has more than one baseline row (ranks ${recorded.installedRank} and ${entry.installedRank}); " +
                        "the history is corrupt",
                    MigrationValidationReason.CorruptHistory(entry.migration.version),
                )
            }
            recorded = entry
        }
        if (recorded != null) return recordedBaseline(history, recorded, configured)
        if (configured == null) return BaselineDecision(null, null)
        if (history.isNotEmpty()) {
            fail(
                "Baseline ${configured.version} is configured, but the history already has migration rows; " +
                    "a baseline can only start an empty history",
                MigrationValidationReason.BaselineConflict(configured.version),
            )
        }
        return BaselineDecision(configured, configured)
    }

    private fun recordedBaseline(
        history: List<HistoryEntry>,
        recorded: HistoryEntry,
        configured: Migration?,
    ): BaselineDecision {
        val version = recorded.migration.version
        if (history[0] !== recorded) {
            fail(
                "The baseline row at rank ${recorded.installedRank} is not the first row of the history; the history is corrupt",
                MigrationValidationReason.CorruptHistory(version),
            )
        }
        if (!recorded.success) {
            fail(
                "The baseline row at rank ${recorded.installedRank} is marked as failed; the history is corrupt",
                MigrationValidationReason.CorruptHistory(version),
            )
        }
        if (configured != null && configured.version != version) {
            fail(
                "Baseline $version is recorded in the history, but baseline ${configured.version} is configured",
                MigrationValidationReason.BaselineConflict(version),
            )
        }
        if (recorded.migration.checksum != BaselineMigration.of(version, recorded.migration.description).checksum) {
            fail(
                "The baseline row at rank ${recorded.installedRank} has a checksum that does not match its version " +
                    "$version and description; the history is corrupt",
                MigrationValidationReason.CorruptHistory(version),
            )
        }
        return BaselineDecision(recorded.migration, null)
    }

    private fun verify(
        registered: Migration,
        entry: HistoryEntry,
    ) {
        val stored = entry.migration
        val version = registered.version
        if (stored.kind != registered.kind) {
            fail(
                "Migration $version was applied as ${stored.kind}, but is registered as ${registered.kind}",
                MigrationValidationReason.KindChanged(version),
            )
        }
        if (!sameDescription(stored.description, registered.description)) {
            fail(
                "The description of applied migration $version changed: applied ${stored.description.quotedForMessage()}, " +
                    "registered ${registered.description.quotedForMessage()}",
                MigrationValidationReason.DescriptionChanged(version),
            )
        }
        if (stored.checksum != registered.checksum) {
            fail(
                "Applied migration $version ${registered.description.quotedForMessage()} was changed after it was applied: " +
                    "applied checksum ${stored.checksum}, registered checksum ${registered.checksum}",
                MigrationValidationReason.ChecksumMismatch(version),
            )
        }
    }

    private fun sameDescription(
        stored: String,
        registered: String,
    ): Boolean =
        stored == registered ||
            Normalizer.normalize(stored, Normalizer.Form.NFC) == Normalizer.normalize(registered, Normalizer.Form.NFC)

    private fun failUnknown(
        registry: MigrationRegistry,
        entry: HistoryEntry,
    ): Nothing {
        val version = entry.migration.version
        val registered = registry.migrationSet.migrations
        val highest = if (registered.isEmpty()) null else registered[registered.size - 1].version
        if (highest == null || version > highest) {
            val newest = if (highest == null) "" else " $highest"
            fail(
                "The history has applied migration $version, newer than the newest registered migration$newest; " +
                    "the application is older than the database (downgrade)",
                MigrationValidationReason.NewerApplied(version),
            )
        }
        fail(
            "Applied migration $version is not registered; a migration is missing from the application",
            MigrationValidationReason.MissingMigration(version),
        )
    }

    private fun failOutOfOrder(
        pending: MigrationVersion,
        highestApplied: MigrationVersion,
    ): Nothing =
        fail(
            "Pending migration $pending is older than the highest applied migration $highestApplied; " +
                "migrations must be added in ascending version order",
            MigrationValidationReason.OutOfOrder(pending),
        )

    private fun capacityFor(size: Int): Int = size * LOAD_FACTOR_NUMERATOR / LOAD_FACTOR_DENOMINATOR + 1

    private fun fail(
        message: String,
        reason: MigrationValidationReason,
    ): Nothing = throw MigrationValidationException(message, reason)
}
