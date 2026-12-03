package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.history.HistoryEntry
import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.exposed.dialect.MigrationDialects
import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistory
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.Duration
import java.time.Instant
import java.util.Collections
import java.util.concurrent.TimeUnit

/**
 * Applies the migrations of a [MigrationRegistry] to a database, in version order, each in its own transaction
 * together with its row in the history table.
 *
 * [migrate] first checks the history against the registry: an applied migration must still have the same kind,
 * description and checksum, no applied version may be missing from or above the registry, and a new migration
 * must not be older than the newest applied one. Only then are the pending migrations run. The first failure
 * stops the run with a [MigrationFailedException] and leaves a history row with `success = false`.
 *
 * There is no lock yet: run [migrate] on one database from one place at a time. H2, MySQL and MariaDB commit DDL
 * at once, so a migration that fails half way may leave its earlier changes, schema and data, partly applied.
 *
 * An instance is immutable and thread-safe.
 *
 * ```
 * val registry = MigrationRegistry.build { sql("db/migration") }
 * val result = Shift.configure(database, registry).migrate()
 * println("Applied ${result.applied.size} migrations")
 * ```
 */
public class Shift private constructor(
    private val database: Database,
    private val registry: MigrationRegistry,
    private val config: ShiftConfig,
) {
    private val history = SchemaHistory(config.historyTable)
    private val executor = MigrationExecutor(database, history)

    /**
     * Brings the database up to date: creates the history table if it is missing, validates the history, records
     * the configured baseline if one is due and applies every pending migration.
     *
     * Call it outside a transaction: it runs its own, one for each migration.
     *
     * @return what the run did.
     * @throws IllegalStateException if called inside an open transaction, the database system is not supported, or the
     * history table cannot be read (a missing or unknown layout marker, invalid values, too many rows); the message
     * names the table, never the JDBC URL.
     * @throws MigrationValidationException if the history and the registry disagree, including an inconsistent
     * baseline (two baseline rows, a baseline that is not the first migration row, a failed baseline row, a baseline row whose checksum does not match); nothing
     * is changed then.
     * @throws MigrationFailedException if a migration fails.
     */
    public fun migrate(): ShiftResult {
        check(TransactionManager.currentOrNull() == null) {
            "migrate() must not be called inside a transaction: it runs one transaction for each migration"
        }
        val start = System.nanoTime()
        val dialect = MigrationDialects.of(database)
        history.ensureCreated(database)
        val entries = transaction(database) { history.readAll() }
        val plan = MigrationPlanner.plan(registry, entries, config.baseline)
        plan.baselineToRecord?.let { baseline ->
            transaction(database) {
                maxAttempts = 1
                history.append(HistoryEntry(1, baseline, config.appliedBy, Instant.now(), 0, true))
            }
        }
        val applied = ArrayList<Migration>(plan.pending.size)
        var rank = plan.nextRank
        for (registered in plan.pending) {
            executor.apply(registered, rank, dialect, config.appliedBy)
            applied.add(registered.migration)
            rank++
        }
        return ShiftResult(
            applied = Collections.unmodifiableList(applied),
            skipped = plan.skipped,
            ignoredBelowBaseline = plan.ignoredBelowBaseline,
            baseline = plan.baseline,
            baselineRecorded = plan.baselineToRecord != null,
            duration = Duration.ofNanos(System.nanoTime() - start),
        )
    }

    public companion object {
        /**
         * Creates a runner for [database] and [registry]. The settings are validated here, nothing touches the
         * database until [migrate].
         *
         * ```
         * val shift = Shift.configure(database, registry) { baseline("3") }
         * ```
         *
         * @param block sets the history table, the `applied_by` text and the baseline.
         * @throws IllegalArgumentException if a setting is invalid.
         */
        @JvmStatic
        public fun configure(
            database: Database,
            registry: MigrationRegistry,
            block: ShiftConfigBuilder.() -> Unit = {},
        ): Shift {
            val builder = ShiftConfigBuilder()
            builder.block()
            return Shift(database, registry, builder.seal())
        }
    }
}
