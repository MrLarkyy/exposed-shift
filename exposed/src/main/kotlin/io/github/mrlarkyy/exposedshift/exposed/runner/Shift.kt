package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.history.HistoryEntry
import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.core.migration.MigrationKind
import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion
import io.github.mrlarkyy.exposedshift.exposed.dialect.MigrationDialect
import io.github.mrlarkyy.exposedshift.exposed.dialect.MigrationDialects
import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistory
import io.github.mrlarkyy.exposedshift.exposed.lock.withLock
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.Duration
import java.time.Instant
import java.util.Collections
import kotlin.time.toKotlinDuration

/**
 * Applies the migrations of a [MigrationRegistry] to a database, in version order, each in its own transaction.
 * On PostgreSQL and SQLite the history row is written in the migration's own transaction. On H2, MySQL and MariaDB, which commit
 * DDL at once, the row is written first with `success = false` and set to successful after the migration.
 *
 * [migrate] first checks the history against the registry: an applied migration must still have the same kind,
 * description and checksum, no applied version may be missing from or above the registry, and a new migration
 * must not be older than the newest applied one. Only then are the pending migrations run. The first failure
 * stops the run with a [MigrationFailedException]. On H2, MySQL and MariaDB it leaves a history row with
 * `success = false`; on PostgreSQL and SQLite the changes are rolled back and no row is left.
 *
 * Every run holds one migration lock from before it reads the history until after the last migration.
 * [ShiftConfigBuilder.lockTimeout] sets how long a run waits for the lock before it fails with a
 * [MigrationLockException]. SQLite locks a file `<database file>-shift.lock` next to the database, and H2 the table
 * `<historyTable>_lock`. The other dialect locks arrive one by one: until a dialect has its own, its lock guards
 * nothing and two runs on that database can still apply the same migration twice, so run [migrate] there from one
 * place at a time. H2, MySQL and MariaDB commit DDL at once, so a migration that fails half way may leave its
 * earlier changes, schema and data, partly applied.
 *
 * An instance is immutable and thread-safe: it holds no mutable state, and every [migrate] call creates and owns
 * its lock.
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
     * baseline (two baseline rows, a baseline that is not the first migration row, a failed baseline row, a baseline
     * row whose checksum does not match), or if the history holds a failed row of an earlier run that was not removed
     * with [repair]; nothing is changed then.
     * @throws MigrationFailedException if a migration fails.
     * @throws MigrationLockException if the lock is not acquired within the lock timeout, or the thread is
     * interrupted while it waits; nothing was read or changed then.
     */
    public fun migrate(): ShiftResult {
        check(TransactionManager.currentOrNull() == null) {
            "migrate() must not be called inside a transaction: it runs one transaction for each migration"
        }
        val start = System.nanoTime()
        val dialect = MigrationDialects.of(database)
        return locked(dialect) {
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
            ShiftResult(
                applied = Collections.unmodifiableList(applied),
                skipped = plan.skipped,
                ignoredBelowBaseline = plan.ignoredBelowBaseline,
                baseline = plan.baseline,
                baselineRecorded = plan.baselineToRecord != null,
                duration = Duration.ofNanos(System.nanoTime() - start),
            )
        }
    }

    /**
     * Removes the failed history rows of one migration version, so the next [migrate] runs that migration again
     * with the rank the failed row had. Use it after a failed migration blocked the runs and you have put the
     * schema right by hand.
     *
     * Only rows with `success = false` of the given version are removed, never a successful row, a baseline row or
     * a row of another version. `1.0` names the same version as `1`. The call takes the same lock as [migrate].
     * It never runs a migration and never creates the history table: without one there is nothing to repair.
     *
     * ```
     * shift.repair("2")
     * shift.migrate()
     * ```
     *
     * @param version the version of the failed migration, as in the error message of the refused run.
     * @throws IllegalArgumentException if [version] is not a valid version, or the history table is missing or has no
     * failed row for it; nothing was changed then.
     * @throws IllegalStateException if called inside an open transaction, the database system is not supported, or
     * the history table cannot be read.
     * @throws MigrationLockException if the lock is not acquired within the lock timeout, or the thread is
     * interrupted while it waits.
     */
    public fun repair(version: String) {
        check(TransactionManager.currentOrNull() == null) {
            "repair() must not be called inside a transaction: it runs its own"
        }
        val target = MigrationVersion.parse(version)
        val dialect = MigrationDialects.of(database)
        locked(dialect) {
            val noTable = "no failed row for version $target in ${config.historyTable}; nothing was changed"
            require(transaction(database) { history.exists() }) { noTable }
            val ranks =
                transaction(database) { history.readAll() }
                    .filter { !it.success && it.migration.kind != MigrationKind.BASELINE && it.migration.version == target }
                    .map { it.installedRank }
            require(ranks.isNotEmpty()) { noTable }
            transaction(database) {
                maxAttempts = 1
                history.deleteFailed(ranks)
            }
        }
    }

    /** Runs [block] under a lock created for this call; the lock is never shared between calls or threads. */
    private fun <T> locked(
        dialect: MigrationDialect,
        block: () -> T,
    ): T {
        val factory = config.lockFactory ?: dialect.lockFactory
        return factory
            .create(database, config.historyTable)
            .withLock(config.lockTimeout.toKotlinDuration(), dialect.name, config.historyTable, block)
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
         * @param block sets the history table, the `applied_by` text, the baseline and the lock timeout.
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
