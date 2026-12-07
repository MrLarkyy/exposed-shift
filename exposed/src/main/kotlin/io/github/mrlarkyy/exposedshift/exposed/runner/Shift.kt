package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.history.HistoryEntry
import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.core.migration.MigrationKind
import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion
import io.github.mrlarkyy.exposedshift.exposed.dialect.MigrationDialect
import io.github.mrlarkyy.exposedshift.exposed.dialect.MigrationDialects
import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistory
import io.github.mrlarkyy.exposedshift.exposed.history.TableNameCache
import io.github.mrlarkyy.exposedshift.exposed.lock.MigrationLockFactory
import io.github.mrlarkyy.exposedshift.exposed.lock.SqliteMigrationLock
import io.github.mrlarkyy.exposedshift.exposed.lock.lockLost
import io.github.mrlarkyy.exposedshift.exposed.lock.withLock
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.io.InterruptedIOException
import java.nio.channels.ClosedByInterruptException
import java.sql.Connection
import java.sql.SQLException
import java.time.Duration
import java.time.Instant
import java.util.Collections
import kotlin.time.toKotlinDuration

/**
 * Applies the migrations of a [MigrationRegistry] to a database, in version order, each in its own transaction
 * unless it opted out of the transaction. On PostgreSQL and SQLite the history row of a migration that did not opt out
 * is written in the migration's own transaction. On H2, MySQL and MariaDB, which commit DDL at once, and for every
 * migration that opted out, the row is written first with `success = false` and set to successful after the
 * migration.
 *
 * [migrate] first checks the history against the registry: an applied migration must still have the same kind,
 * description and checksum, no applied version may be missing from or above the registry, and a new migration
 * must not be older than the newest applied one. Only then are the pending migrations run. The first failure
 * stops the run with a [MigrationFailedException]. On H2, MySQL and MariaDB it leaves a history row with
 * `success = false`; on PostgreSQL and SQLite the changes are rolled back and no row is left. A migration that opted out
 * of the transaction (`-- shift:no-transaction` in an SQL file, or `kotlinWithoutTransaction`) is the exception: on
 * every database it commits statement by statement and a failure leaves a row with `success = false`.
 *
 * A [migrate] run that finds nothing to apply reads the history once without the lock and takes none. A run with
 * something to apply, a missing or empty history table, a due baseline or a failed row takes one migration lock,
 * then reads and checks the history again under it, and holds it until after the last migration. A run without a
 * lock does not wait for a run in progress whose migrations its registry does not know. On PostgreSQL and H2 the
 * unlocked read uses the history table of the connection's current schema; with no usable current schema, or on a
 * [Database] with a `defaultSchema`, a run always takes the lock. A schema-qualified history table (`schema.table`)
 * is read and locked in its own schema instead; its unlocked read does not depend on the current schema, and on H2 its
 * lock table `<table>_lock` is created in that schema. A current schema is not usable when it is missing,
 * quoted, mixed-case or otherwise not a plain identifier in the case the database folds to (lower case on PostgreSQL,
 * upper case on H2, so an H2 database with `DATABASE_TO_LOWER` always locks). [repair] always takes the lock.
 * [ShiftConfigBuilder.lockTimeout] sets how long a run waits for the lock before it fails with a
 * [MigrationLockException]. PostgreSQL, MySQL, MariaDB and H2 lock on an extra connection of their own, so the pool
 * needs one lock connection per running [migrate] or [repair] plus one for the run's transactions; H2 locks the row of
 * the table `<historyTable>_lock`. SQLite locks a file `<database file>-shift.lock` next to the database, one lock
 * for every history table because SQLite allows one writer per file, and an in-memory or temporary SQLite database
 * has no lock. Before
 * each migration the run checks that it still holds the lock and stops with a [MigrationLockException] if not. H2,
 * MySQL and MariaDB commit DDL at once, so a migration that fails half way may leave its earlier changes, schema and
 * data, partly applied.
 *
 * An instance is immutable and thread-safe: it holds no mutable state, and every [migrate] call creates and owns
 * its lock. One [Database] may be shared by threads that call [migrate]: the migration lock serialises their runs.
 * Where there is no lock (a private or temporary SQLite database, a shared-cache in-memory SQLite database), do not
 * call [migrate] from two threads at once: Exposed's table-name cache of a [Database] is not synchronised, and
 * nothing excludes the runs, so both may apply the same pending migration. Several instances with different history
 * tables on one [Database] are supported: on PostgreSQL, MySQL, MariaDB and H2 they take different locks and run
 * independently, on SQLite the runs on one file take turns. Shift serialises its own access to Exposed's table-name
 * cache of that [Database]. A run whose Kotlin migrations call Exposed's schema APIs (`SchemaUtils`,
 * `Table.exists()`) must not overlap with any other run on the same [Database]: the unsynchronised cache can then
 * give a wrong answer, and on H2, MySQL and MariaDB the failed run leaves a failed history row that needs [repair].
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
     * Call it outside a transaction: it runs its own, one for each migration that did not opt out of the
     * transaction.
     *
     * After migrations ran, also when one failed, the table names Exposed caches for [database] are cleared, so
     * `Table.exists()` and `SchemaUtils` on the same [Database] see the tables the migrations created.
     *
     * @return what the run did.
     * @throws IllegalStateException if called inside an open transaction, the database system is not supported, or the
     * history table cannot be read (a missing or unknown layout marker, invalid values, too many rows), the lock
     * connection cannot be opened (including an interrupt or a pool failure while it is obtained), a lock statement
     * fails, or the lock cannot be released after the migrations were applied (they stay applied); the message
     * names the table, never the JDBC URL. Also if the cached table names cannot be cleared after the migrations ran
     * (they stay applied). Also on SQLite when the history table name is schema-qualified, before any statement ran. Also on H2 when the
     * history table name is schema-qualified and its table part is a keyword that H2 folds differently (such as
     * `public.order`), before any statement ran.
     * @throws MigrationValidationException if the history and the registry disagree, including an inconsistent
     * baseline (two baseline rows, a baseline that is not the first migration row, a failed baseline row, a baseline
     * row whose checksum does not match), or if the history holds a failed row of an earlier run that was not removed
     * with [repair]; nothing is changed then.
     * @throws MigrationFailedException if a migration fails.
     * @throws MigrationLockException if the lock is not acquired within the lock timeout, or the thread is
     * interrupted while it waits; nothing was changed then. A run with nothing to apply takes no lock and never throws
     * it. On an unreachable database the unlocked read and then the lock connection each wait for the connect
     * timeout of the pool or driver, so a failing run takes about twice that time. Also thrown when the lock is lost during the run:
     * the check runs before the baseline row and before each migration, so a lock lost while a migration runs is
     * noticed after it finishes; the migrations applied so far stay applied.
     * @throws org.jetbrains.exposed.v1.exceptions.ExposedSQLException if a statement outside a migration fails, for
     * example reading the history table when it is missing because every connection of a plain in-memory SQLite
     * database is a new empty database. It is not a [ShiftException], so a handler for that type does not catch it.
     */
    public fun migrate(): ShiftResult {
        check(TransactionManager.currentOrNull() == null) {
            "migrate() must not be called inside a transaction: it runs one transaction for each migration"
        }
        val start = System.nanoTime()
        val dialect = MigrationDialects.of(database)
        requireSchemaSupport(dialect)
        noOpOrNull(start, dialect)?.let { return it }
        return locked(dialect) { held ->
            history.ensureCreated(database, dialect)
            val entries = transaction(database) { history.readAll() }
            val plan = MigrationPlanner.plan(registry, entries, config.baseline)
            plan.baselineToRecord?.let { baseline ->
                held()
                transaction(database) {
                    maxAttempts = 1
                    history.append(HistoryEntry(1, baseline, config.appliedBy, Instant.now(), 0, true))
                }
            }
            val applied = ArrayList<Migration>(plan.pending.size)
            if (plan.pending.isNotEmpty()) {
                TableNameCache.resetAfter(database) {
                    var rank = plan.nextRank
                    for (registered in plan.pending) {
                        held()
                        executor.apply(registered, rank, dialect, config.appliedBy)
                        applied.add(registered.migration)
                        rank++
                    }
                }
            }
            result(plan, applied, start)
        }
    }

    /**
     * The rows of the history table in the order they were written, read without the lock and without creating
     * anything: an empty list if the table does not exist yet.
     *
     * The layout marker row that exposed-shift writes first when it creates the table (`installed_rank` 0, version
     * `1`, description `exposed-shift history layout`) is not a migration and is never part of the result, so a
     * program counting applied migrations can count the entries. A baseline row is part of the result, with
     * [io.github.mrlarkyy.exposedshift.core.migration.MigrationKind.BASELINE].
     *
     * ```
     * val applied = shift.history().filter { it.success && it.migration.kind != MigrationKind.BASELINE }
     * ```
     *
     * @throws IllegalStateException if the table cannot be read: it has no valid layout marker, an invalid row, or
     * more rows than the limit.
     */
    public fun history(): List<HistoryEntry> =
        transaction(database) {
            maxAttempts = 1
            if (history.exists()) history.readIfReady().orEmpty() else emptyList()
        }

    /**
     * The versions of the migrations whose history row is marked as failed, in the order of their rows, without
     * repeats: the migrations that did not finish on a database that commits DDL at once (MySQL, MariaDB, H2) and
     * block every run until [repair]. Empty if there is none or the history table does not exist. It reads without
     * the lock.
     *
     * ```
     * val failed = shift.failedVersions()
     * if (failed.isNotEmpty()) log.error("repair needed for {}", failed)
     * ```
     *
     * @throws IllegalStateException as [history].
     */
    public fun failedVersions(): List<MigrationVersion> =
        history()
            .filter { !it.success && it.migration.kind != MigrationKind.BASELINE }
            .map { it.migration.version }
            .distinct()

    /**
     * The result of a run that found nothing to apply, read in one transaction without the lock, or `null` when the
     * run must take the lock: the history table is missing (the read is the only statement of its transaction and
     * fails), empty or without its marker, the plan has a pending migration or a due baseline, or the unlocked read
     * failed or disagrees with the registry. The unlocked read may
     * be stale (another runner may be writing), so it never decides a failure: the locked path reads again and
     * throws the authoritative error. A corrupt row is not a race and propagates.
     */
    private fun noOpOrNull(
        start: Long,
        dialect: MigrationDialect,
    ): ShiftResult? {
        if (Thread.currentThread().isInterrupted) return null
        if (database.config.defaultSchema != null) return null
        val plan =
            try {
                var failed: SQLException? = null
                val entries =
                    try {
                        transaction(database) {
                            maxAttempts = 1
                            try {
                                val qualifier = config.historyTable.schema
                                val schema =
                                    qualifier ?: if (dialect.qualifiedHistoryProbe) currentPlainSchema(dialect) else null
                                if (qualifier == null && dialect.qualifiedHistoryProbe && schema == null) {
                                    rollback()
                                    null
                                } else {
                                    history.readIfReady(schema)
                                }
                            } catch (failure: SQLException) {
                                // Caught here so that Exposed never reaches its retry sleep, which swallows an interrupt.
                                failed = failure
                                rollback()
                                null
                            }
                        }
                    } catch (failure: SQLException) {
                        failed = failure
                        null
                    }
                failed?.let { keepInterrupt(it) }
                if (entries == null) return null
                MigrationPlanner.plan(registry, entries, config.baseline)
            } catch (_: MigrationValidationException) {
                return null
            }
        if (plan.pending.isNotEmpty() || plan.baselineToRecord != null) return null
        return result(plan, emptyList(), start)
    }

    /**
     * The current schema of the connection of this transaction, read through plain JDBC so that no Exposed cache is
     * involved, or `null` when there is none or it is not a plain identifier in the case the database folds to.
     */
    private fun JdbcTransaction.currentPlainSchema(dialect: MigrationDialect): String? {
        val jdbc = connection.connection as? Connection ?: return null
        val schema = jdbc.schema ?: return null
        val folded = if (dialect.upperCaseIdentifiers) schema.uppercase() else schema.lowercase()
        val plain = schema == folded && PLAIN_IDENTIFIER.matches(schema)
        return if (plain) schema else null
    }

    private fun requireSchemaSupport(dialect: MigrationDialect) {
        check(dialect.historySchemas || config.historyTable.schema == null) {
            "${dialect.name} does not support a schema-qualified history table: ${config.historyTable} must not be qualified"
        }
    }

    /** A driver that fails a statement because of an interrupt may clear the flag; the locked path must still see it. */
    private fun keepInterrupt(failure: Throwable) {
        var cause: Throwable? = failure
        var depth = 0
        while (cause != null && depth < MAX_CAUSE_DEPTH) {
            if (cause is InterruptedException || cause is InterruptedIOException || cause is ClosedByInterruptException) {
                Thread.currentThread().interrupt()
                return
            }
            cause = cause.cause
            depth++
        }
    }

    private fun result(
        plan: MigrationPlan,
        applied: List<Migration>,
        start: Long,
    ): ShiftResult =
        ShiftResult(
            applied = Collections.unmodifiableList(applied),
            skipped = plan.skipped,
            ignoredBelowBaseline = plan.ignoredBelowBaseline,
            baseline = plan.baseline,
            baselineRecorded = plan.baselineToRecord != null,
            duration = Duration.ofNanos(System.nanoTime() - start),
        )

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
     * the history table cannot be read, the lock connection cannot be opened (including an interrupt or a pool failure
     * while it is obtained), a lock statement fails, or the lock cannot be released after the rows were removed.
     * Also on SQLite when the history table name is schema-qualified, before any statement ran. Also on H2 when the
     * history table name is schema-qualified and its table part is a keyword that H2 folds differently (such as
     * `public.order`), before any statement ran.
     * @throws MigrationLockException if the lock is not acquired within the lock timeout, or the thread is
     * interrupted while it waits, or when the lock is lost before the failed rows are removed.
     */
    public fun repair(version: String) {
        check(TransactionManager.currentOrNull() == null) {
            "repair() must not be called inside a transaction: it runs its own"
        }
        val target = MigrationVersion.parse(version)
        val dialect = MigrationDialects.of(database)
        requireSchemaSupport(dialect)
        locked(dialect) { held ->
            val noTable = "no failed row for version $target in ${config.historyTable}; nothing was changed"
            require(transaction(database) { history.exists() }) { noTable }
            val ranks =
                transaction(database) { history.readAll() }
                    .filter { !it.success && it.migration.kind != MigrationKind.BASELINE && it.migration.version == target }
                    .map { it.installedRank }
            require(ranks.isNotEmpty()) { noTable }
            held()
            transaction(database) {
                maxAttempts = 1
                history.deleteFailed(ranks)
            }
        }
    }

    private fun lockFactoryOf(dialect: MigrationDialect): MigrationLockFactory {
        val open = config.sqliteLockConnection
        if (open == null || dialect.lockFactory !== SqliteMigrationLock.Factory) return dialect.lockFactory
        return SqliteMigrationLock.factory(open)
    }

    /**
     * Runs [block] under a lock created for this call; the lock is never shared between calls or threads. The block
     * gets a check it calls before the baseline row, before each migration and before the failed rows are removed; it
     * throws [MigrationLockException] when the lock was lost.
     */
    private fun <T> locked(
        dialect: MigrationDialect,
        block: (held: () -> Unit) -> T,
    ): T {
        val factory = config.lockFactory ?: lockFactoryOf(dialect)
        val lock = factory.create(database, config.historyTable)
        val timeout = config.lockTimeout.toKotlinDuration()
        val held = {
            if (!lock.ensureHeld()) throw lockLost(dialect.name, config.historyTable, timeout)
        }
        return lock.withLock(timeout, dialect.name, config.historyTable) { block(held) }
    }

    public companion object {
        private const val MAX_CAUSE_DEPTH = 16
        private val PLAIN_IDENTIFIER = Regex("[A-Za-z_][A-Za-z0-9_]*")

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
